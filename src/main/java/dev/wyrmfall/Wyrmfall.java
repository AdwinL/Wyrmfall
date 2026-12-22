package dev.wyrmfall;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import io.papermc.paper.registry.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.*;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.*;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.block.Block;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import java.io.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public final class Wyrmfall extends JavaPlugin implements Listener {
    enum Choice { NEED, GREED, PASS }
    static final class Drop {
        ItemStack item; NamedTextColor color; String result;
        final Map<UUID, Choice> votes = new HashMap<>();
    }
    static final class Window implements InventoryHolder {
        Inventory inv;
        public Inventory getInventory() { return inv; }
    }

    private final Map<UUID, Map<UUID, Double>> damage = new HashMap<>(); // dragon -> player -> damage
    private final List<Drop> drops = new ArrayList<>();
    private List<Map.Entry<UUID, Double>> meter = List.of();
    private int timeLeft;
    private LocalDateTime lastCheck;
    private long nextEvent;
    private final Set<UUID> enraged = new HashSet<>();
    private final Map<String, Long> totems = new LinkedHashMap<>(); // "world,x,y,z" -> ready-at millis
    private final Map<String, Encounter> encounters = new HashMap<>();
    private File totemFile;
    private File fragFile;
    private final List<EnderCrystal> crystals = new ArrayList<>();
    private YamlConfiguration fragData;
    static final class FragEditor implements InventoryHolder {
        Inventory inv; String type = "end";
        public Inventory getInventory() { return inv; }
    }
    static final class Encounter {
        Location totem; int wave; long started = System.currentTimeMillis();
        final List<Mob> mobs = new ArrayList<>();
    }
    private File lootFile;
    private YamlConfiguration lootData;
    private static final List<String> RARITIES = List.of("UNCOMMON", "RARE", "EPIC", "LEGENDARY");
    static final class Editor implements InventoryHolder {
        Inventory inv;
        public Inventory getInventory() { return inv; }
    }
    private final List<Mob> horde = new ArrayList<>();
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");
    private File pendingFile;
    private YamlConfiguration pending;

    @Override public void onEnable() {
        saveDefaultConfig();
        pendingFile = new File(getDataFolder(), "pending.yml");
        pending = YamlConfiguration.loadConfiguration(pendingFile);
        loadLoot();
        loadFragLoot();
        loadTotems();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 20, 20);
    }

    @Override public void onDisable() { encounters.values().forEach(en -> en.mobs.forEach(Entity::remove)); clearCrystals(); clearHorde(); if (timeLeft > 0) resolve(); }

    // ---------- dragon stats ----------
    @EventHandler public void onAdd(EntityAddToWorldEvent e) {
        if (!(e.getEntity() instanceof EnderDragon d)) return;
        getServer().getScheduler().runTask(this, () -> {
            var key = new NamespacedKey(this, "buffed");
            if (!d.isValid() || d.getPersistentDataContainer().has(key)) return;
            double hp = Math.min(getConfig().getDouble("dragon.health"), 1024);
            d.getAttribute(Attribute.MAX_HEALTH).setBaseValue(hp);
            d.setHealth(d.getAttribute(Attribute.MAX_HEALTH).getValue());
            d.customName(MiniMessage.miniMessage().deserialize(getConfig().getString("dragon.name")));
            d.getPersistentDataContainer().set(key, PersistentDataType.BOOLEAN, true);
        });
    }

    private static boolean fromDragon(Entity e) {
        return e instanceof EnderDragon || e instanceof EnderDragonPart || e instanceof DragonFireball
                || e instanceof AreaEffectCloud c && c.getSource() instanceof EnderDragon;
    }

    @EventHandler(ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        Entity victim = e.getEntity() instanceof EnderDragonPart p ? p.getParent() : e.getEntity();
        boolean storm = tagged(e.getDamager());
        if (storm && !(victim instanceof LivingEntity) ) { e.setCancelled(true); return; }
        if (storm && victim instanceof EnderDragon && !(e.getDamager() instanceof Projectile f && f.getShooter() instanceof Player)) {
            e.setCancelled(true);
            return;
        }
        if (storm && victim instanceof Player) e.setDamage(e.getDamage() * getConfig().getDouble("enrage.damage-multiplier", 1));
        if (victim instanceof Player target && e.getDamager().getPersistentDataContainer().has(new NamespacedKey(this, "horde"))) {
            effect(target, PotionEffectType.POISON, 5, 0);
            effect(target, PotionEffectType.BLINDNESS, 5, 0);
        }
        if (victim instanceof Player && !storm && fromDragon(e.getDamager())) {
            e.setDamage(e.getDamage() * getConfig().getDouble("dragon.damage-multiplier"));
        } else if (victim instanceof EnderDragon d) {
            Entity src = e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Entity s ? s : e.getDamager();
            e.setDamage(e.getDamage() * getConfig().getDouble("dragon.damage-taken"));
            if (src instanceof Player p)
                damage.computeIfAbsent(d.getUniqueId(), k -> new HashMap<>())
                      .merge(p.getUniqueId(), Math.min(e.getFinalDamage(), d.getHealth()), Double::sum);
            double left = d.getHealth() - e.getFinalDamage();
            if (left > 0 && left <= d.getAttribute(Attribute.MAX_HEALTH).getValue() * getConfig().getDouble("enrage.health-percent") / 100)
                enrage(d);
        }
    }

    // ---------- perch events ----------
    @EventHandler public void onPhase(EnderDragonChangePhaseEvent e) {
        if (e.getNewPhase() != EnderDragon.Phase.LAND_ON_PORTAL || System.currentTimeMillis() < nextEvent) return;
        if (ThreadLocalRandom.current().nextInt(100) >= getConfig().getInt("events.chance")) return;
        startRoll(e.getEntity());
    }

    private List<Player> fighters(EnderDragon d) {
        return damage.getOrDefault(d.getUniqueId(), Map.of()).keySet().stream().map(Bukkit::getPlayer)
                .filter(p -> p != null && !p.isDead() && p.getWorld().equals(d.getWorld())).toList();
    }

    private void startRoll(EnderDragon d) {
        if (fighters(d).isEmpty()) return;
        nextEvent = System.currentTimeMillis() + getConfig().getInt("events.cooldown-seconds") * 1000L;
        String[] names = {"WITHER CURSE", "ZOMBIE HORDE", "VOID GRAVITY", "LIGHTNING STORM", "HEAVY GRAVITY", "DRAGON'S MENDING",
                "VOID MIST", "BLESSING OF THE END", "ENDERMAN AMBUSH", "ENDER WARP"};
        NamedTextColor[] colors = {NamedTextColor.DARK_GRAY, NamedTextColor.DARK_GREEN, NamedTextColor.LIGHT_PURPLE, NamedTextColor.YELLOW,
                NamedTextColor.GRAY, NamedTextColor.RED, NamedTextColor.BLACK, NamedTextColor.AQUA, NamedTextColor.DARK_PURPLE, NamedTextColor.LIGHT_PURPLE};
        int pick = ThreadLocalRandom.current().nextInt(names.length);
        int[] step = {0};
        getServer().getScheduler().runTaskTimer(this, task -> {
            if (!d.isValid() || d.isDead()) { task.cancel(); return; }
            boolean last = step[0] >= 15;
            int shown = last ? pick : step[0] % names.length;
            for (Player p : fighters(d)) {
                p.showTitle(Title.title(text(names[shown], colors[shown]),
                        text(last ? "Fate has decided!" : "Rolling...", NamedTextColor.GRAY)));
                p.playSound(p.getLocation(), last ? Sound.ENTITY_ENDER_DRAGON_GROWL : Sound.UI_BUTTON_CLICK, 1f, 1f);
            }
            if (last) { task.cancel(); runEvent(d, pick); }
            step[0]++;
        }, 0, 4);
    }

    private void runEvent(EnderDragon d, int pick) {
        List<Player> players = fighters(d);
        World w = d.getWorld();
        var random = ThreadLocalRandom.current();
        switch (pick) {
            case 0 -> players.forEach(p -> effect(p, PotionEffectType.WITHER, 15, 0));
            case 1 -> spawnHorde(d);
            case 2 -> players.forEach(p -> {
                effect(p, PotionEffectType.LEVITATION, 3, 1);
                effect(p, PotionEffectType.SLOW_FALLING, 12, 0);
            });
            case 3 -> players.forEach(p -> {
                for (int i = 0; i < 3; i++)
                    getServer().getScheduler().runTaskLater(this, () ->
                            w.strikeLightning(p.getLocation().add(random.nextDouble(-4, 4), 0, random.nextDouble(-4, 4))), 20L * i);
            });
            case 4 -> players.forEach(p -> effect(p, PotionEffectType.SLOWNESS, 8, 1));
            case 5 -> {
                var max = d.getAttribute(Attribute.MAX_HEALTH).getValue();
                if (!enraged.contains(d.getUniqueId())) d.setHealth(Math.min(max, d.getHealth() + max * 0.03));
                players.forEach(p -> p.sendMessage(text("The dragon heals itself!", NamedTextColor.RED)));
            }
            case 6 -> players.forEach(p -> effect(p, PotionEffectType.DARKNESS, 10, 0));
            case 7 -> players.forEach(p -> {
                effect(p, PotionEffectType.REGENERATION, 10, 1);
                effect(p, PotionEffectType.SPEED, 10, 0);
            });
            case 8 -> {
                clearHorde();
                Player victim = players.get(random.nextInt(players.size()));
                for (int i = 0; i < 4; i++) {
                    double angle = Math.PI / 2 * i;
                    int x = (int) Math.round(victim.getX() + 5 * Math.cos(angle));
                    int z = (int) Math.round(victim.getZ() + 5 * Math.sin(angle));
                    int y = w.getHighestBlockYAt(x, z);
                    if (y <= w.getMinHeight()) continue;
                    horde.add(w.spawn(new Location(w, x + 0.5, y + 1, z + 0.5), Enderman.class, mob -> {
                        mob.setPersistent(false);
                        mob.setTarget(victim);
                    }));
                }
                getServer().getScheduler().runTaskLater(this, this::clearHorde, 20L * 30);
            }
            default -> {
                if (players.size() < 2) { players.forEach(p -> effect(p, PotionEffectType.SPEED, 8, 1)); return; }
                List<Location> spots = new ArrayList<>(players.stream().map(Player::getLocation).toList());
                Collections.rotate(spots, 1);
                for (int i = 0; i < players.size(); i++) players.get(i).teleport(spots.get(i));
            }
        }
    }

    private void spawnHorde(EnderDragon d) {
        clearHorde();
        World w = d.getWorld();
        int count = getConfig().getInt("events.zombies");
        for (int i = 0; i < count; i++) {
            double angle = 2 * Math.PI * i / count;
            int x = (int) Math.round(d.getLocation().getX() + 7 * Math.cos(angle));
            int z = (int) Math.round(d.getLocation().getZ() + 7 * Math.sin(angle));
            int y = w.getHighestBlockYAt(x, z);
            if (y <= w.getMinHeight()) continue; // over the void
            horde.add(w.spawn(new Location(w, x + 0.5, y + 1, z + 0.5), Zombie.class, mob -> {
                mob.setAdult();
                mob.setPersistent(false);
                mob.customName(text("Dragon Thrall", NamedTextColor.DARK_GREEN));
                mob.getPersistentDataContainer().set(new NamespacedKey(this, "horde"), PersistentDataType.BOOLEAN, true);
            }));
        }
        getServer().getScheduler().runTaskLater(this, this::clearHorde, 20L * 30);
    }

    private void clearHorde() {
        horde.forEach(Entity::remove);
        horde.clear();
    }

    private static void effect(Player p, PotionEffectType type, int seconds, int level) {
        p.addPotionEffect(new PotionEffect(type, seconds * 20, level));
    }

    // ---------- kill and loot ----------
    @EventHandler public void onDeath(EntityDeathEvent e) {
        if (!(e.getEntity() instanceof EnderDragon d)) return;
        clearHorde();
        clearCrystals();
        var hits = damage.remove(d.getUniqueId());
        if (hits == null) return;
        if (timeLeft > 0) resolve();
        meter = hits.entrySet().stream().sorted(Map.Entry.<UUID, Double>comparingByValue().reversed()).toList();
        rollLoot();
        meter.forEach(m -> give(m.getKey(), fragmentItem("dragon", getConfig().getInt("fragments.dragon-drop-amount"))));
        timeLeft = getConfig().getInt("roll-seconds");
        double total = meter.stream().mapToDouble(Map.Entry::getValue).sum();
        for (var entry : meter) {
            Player p = Bukkit.getPlayer(entry.getKey());
            if (p == null) continue;
            p.showTitle(Title.title(text("VICTORY", NamedTextColor.GOLD), text("The dragon has fallen", NamedTextColor.GRAY)));
            p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
            p.sendMessage(text("You received a Fragment of the Dragon!", NamedTextColor.GOLD));
            p.sendMessage(text("--- Damage Meter ---", NamedTextColor.GOLD));
            int rank = 1;
            for (var m : meter)
                p.sendMessage(text(rank++ + ". " + name(m.getKey()) + "  " + Math.round(m.getValue())
                        + " (" + Math.round(100 * m.getValue() / Math.max(1, total)) + "%)", NamedTextColor.YELLOW));
            getServer().getScheduler().runTaskLater(this, () -> open(p), 60);
        }
    }

    private static NamedTextColor color(String rarity) {
        return switch (rarity) {
            case "LEGENDARY" -> NamedTextColor.GOLD;
            case "EPIC" -> NamedTextColor.DARK_PURPLE;
            case "RARE" -> NamedTextColor.BLUE;
            default -> NamedTextColor.GREEN;
        };
    }

    // first run: turn the config.yml loot list into loot.yml
    private void loadLoot() {
        lootFile = new File(getDataFolder(), "loot.yml");
        lootData = YamlConfiguration.loadConfiguration(lootFile);
        if (lootFile.exists()) return;
        var enchants = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT);
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<?, ?> m : getConfig().getMapList("loot")) {
            String rarity = String.valueOf(m.get("rarity"));
            ItemStack item = icon(Material.valueOf((String) m.get("material")), text((String) m.get("name"), color(rarity)),
                    text(rarity, color(rarity)), text(m.get("lore") == null ? "" : (String) m.get("lore"), NamedTextColor.YELLOW));
            if (m.get("amount") instanceof Number n) item.setAmount(n.intValue());
            if (m.get("enchants") instanceof Map<?, ?> ench)
                ench.forEach((k, v) -> item.addUnsafeEnchantment(
                        enchants.get(NamespacedKey.minecraft((String) k)), ((Number) v).intValue()));
            list.add(entry(item, ((Number) m.get("chance")).intValue(), rarity));
        }
        saveLoot(list);
    }

    private static Map<String, Object> entry(ItemStack item, int chance, String rarity) {
        return new LinkedHashMap<>(Map.of("item", item, "chance", chance, "rarity", rarity));
    }

    private List<Map<String, Object>> lootList() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<?, ?> m : lootData.getMapList("items"))
            list.add(entry((ItemStack) m.get("item"), ((Number) m.get("chance")).intValue(), (String) m.get("rarity")));
        return list;
    }

    private void saveLoot(List<Map<String, Object>> list) {
        lootData.set("items", list);
        try { lootData.save(lootFile); } catch (IOException ex) { getLogger().warning(ex.getMessage()); }
    }

    private void rollLoot() {
        drops.clear();
        var table = lootList();
        Collections.shuffle(table);
        for (var m : table) {
            if (drops.size() >= Math.min(4, getConfig().getInt("max-drops"))) break;
            if (ThreadLocalRandom.current().nextInt(100) >= (int) m.get("chance")) continue;
            Drop drop = new Drop();
            drop.item = ((ItemStack) m.get("item")).clone();
            drop.color = color((String) m.get("rarity"));
            drops.add(drop);
        }
    }

    // ---------- fragments ----------
    private ItemStack fragmentItem(String type, int amount) {
        boolean dragon = type.equals("dragon");
        ItemStack item = icon(dragon ? Material.ECHO_SHARD : Material.AMETHYST_SHARD,
                text(dragon ? "Fragment of the Dragon" : "Fragment of the End", dragon ? NamedTextColor.GOLD : NamedTextColor.DARK_PURPLE),
                text("Type /fragment to open it", NamedTextColor.GRAY),
                text("Costs " + getConfig().getInt("fragments." + type + ".cost-levels") + " levels", NamedTextColor.GREEN));
        ItemMeta meta = item.getItemMeta();
        meta.setEnchantmentGlintOverride(true);
        meta.getPersistentDataContainer().set(new NamespacedKey(this, "fragment"), PersistentDataType.STRING, type);
        item.setItemMeta(meta);
        item.setAmount(amount);
        return item;
    }

    static final class FragmentMenu implements InventoryHolder {
        Inventory inv; boolean busy;
        public Inventory getInventory() { return inv; }
    }

    private boolean isFragment(ItemStack i, String type) {
        return i != null && i.hasItemMeta() && type.equals(
                i.getItemMeta().getPersistentDataContainer().get(new NamespacedKey(this, "fragment"), PersistentDataType.STRING));
    }

    private int countFragments(Player p, String type) {
        int n = 0;
        for (ItemStack i : p.getInventory().getContents()) if (isFragment(i, type)) n += i.getAmount();
        return n;
    }

    private void takeFragment(Player p, String type) {
        ItemStack[] c = p.getInventory().getContents();
        for (int k = 0; k < c.length; k++)
            if (isFragment(c[k], type)) {
                if (c[k].getAmount() <= 1) p.getInventory().setItem(k, null);
                else { c[k].setAmount(c[k].getAmount() - 1); p.getInventory().setItem(k, c[k]); }
                return;
            }
    }

    private void openFragment(Player p) {
        FragmentMenu menu = new FragmentMenu();
        menu.inv = Bukkit.createInventory(menu, 27, text("Fragments", NamedTextColor.LIGHT_PURPLE));
        drawFragments(menu.inv, p);
        p.openInventory(menu.inv);
    }

    private void drawFragments(Inventory inv, Player p) {
        ItemStack pane = icon(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "));
        for (int i = 0; i < 27; i++) inv.setItem(i, pane);
        inv.setItem(11, menuFragment("end", p));
        inv.setItem(15, menuFragment("dragon", p));
        inv.setItem(13, icon(Material.EXPERIENCE_BOTTLE, text("Your levels: " + p.getLevel(), NamedTextColor.GREEN)));
    }

    private ItemStack menuFragment(String type, Player p) {
        ItemStack item = fragmentItem(type, 1);
        ItemMeta meta = item.getItemMeta();
        meta.lore(List.of(text("You have: " + countFragments(p, type), NamedTextColor.YELLOW),
                text("Cost: " + getConfig().getInt("fragments." + type + ".cost-levels") + " levels", NamedTextColor.GREEN),
                text("Click to open", NamedTextColor.GRAY)));
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler public void onFragmentClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof FragmentMenu menu)) return;
        e.setCancelled(true);
        if (menu.busy || !(e.getWhoClicked() instanceof Player p)) return;
        if (e.getRawSlot() == 11) useFragment(p, menu, "end");
        else if (e.getRawSlot() == 15) useFragment(p, menu, "dragon");
    }

    private void useFragment(Player p, FragmentMenu menu, String type) {
        int cost = getConfig().getInt("fragments." + type + ".cost-levels");
        if (countFragments(p, type) == 0) { p.sendMessage(text("You have none of those.", NamedTextColor.RED)); return; }
        if (p.getLevel() < cost) { p.sendMessage(text("You need " + cost + " levels to open this.", NamedTextColor.RED)); return; }
        List<Map<String, Object>> rewards = fragRewards(type);
        if (rewards.isEmpty()) return;
        p.setLevel(p.getLevel() - cost);
        takeFragment(p, type);
        List<Map<String, Object>> picks = new ArrayList<>();
        for (int i = 0; i < getConfig().getInt("fragments." + type + ".rolls"); i++) picks.add(pick(rewards));
        menu.busy = true;
        int[] step = {0};
        getServer().getScheduler().runTaskTimer(this, task -> {
            if (step[0]++ < 12) {
                menu.inv.setItem(22, rewardIcon(rewards.get(ThreadLocalRandom.current().nextInt(rewards.size()))));
                p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.2f);
                return;
            }
            task.cancel();
            ItemStack shown = null;
            for (Map<String, Object> m : picks) {
                ItemStack icon = applyReward(p, m);
                if (shown == null) shown = icon;
            }
            menu.busy = false;
            drawFragments(menu.inv, p);
            menu.inv.setItem(22, shown);
            p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 0.8f);
        }, 0, 4);
    }

    private Map<String, Object> pick(List<Map<String, Object>> rewards) {
        int total = rewards.stream().mapToInt(m -> num(m.get("weight"), 1)).sum();
        int roll = ThreadLocalRandom.current().nextInt(Math.max(1, total));
        for (Map<String, Object> m : rewards) {
            roll -= num(m.get("weight"), 1);
            if (roll < 0) return m;
        }
        return rewards.get(0);
    }

    private ItemStack rewardIcon(Map<String, Object> m) {
        if (m.get("item") instanceof ItemStack it) return it.clone();
        return icon(Material.NETHER_STAR, text("Special reward", NamedTextColor.GOLD));
    }

    private ItemStack applyReward(Player p, Map<String, Object> m) {
        if (m.get("command") != null) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), ((String) m.get("command")).replace("%player%", p.getName()));
            p.sendMessage(text("You received a special reward!", NamedTextColor.GOLD));
            return rewardIcon(m);
        }
        ItemStack item = rewardIcon(m);
        give(p.getUniqueId(), item.clone());
        p.sendMessage(text("You received " + item.getAmount() + "x ", NamedTextColor.YELLOW).append(item.effectiveName()));
        return item;
    }

    // ---------- fragment loot storage and editor ----------
    private void loadFragLoot() {
        fragFile = new File(getDataFolder(), "fragloot.yml");
        fragData = YamlConfiguration.loadConfiguration(fragFile);
        if (fragFile.exists()) return;
        for (String type : List.of("end", "dragon")) {
            List<Map<String, Object>> list = new ArrayList<>();
            for (Map<?, ?> m : getConfig().getMapList("fragments." + type + ".rewards")) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("weight", num(m.get("weight"), 1));
                if (m.get("command") != null) e.put("command", m.get("command"));
                else e.put("item", new ItemStack(Material.valueOf((String) m.get("material")),
                        Math.max(1, (num(m.get("min"), 1) + num(m.get("max"), 1)) / 2)));
                list.add(e);
            }
            saveFrag(type, list);
        }
    }

    private List<Map<String, Object>> fragRewards(String type) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<?, ?> m : fragData.getMapList(type)) {
            Map<String, Object> e = new LinkedHashMap<>();
            m.forEach((k, v) -> e.put((String) k, v));
            list.add(e);
        }
        return list;
    }

    private void saveFrag(String type, List<Map<String, Object>> list) {
        fragData.set(type, list);
        try { fragData.save(fragFile); } catch (IOException ex) { getLogger().warning(ex.getMessage()); }
    }

    private void drawFragEditor(FragEditor ed) {
        Inventory inv = ed.inv;
        inv.clear();
        var list = fragRewards(ed.type);
        int total = list.stream().mapToInt(m -> num(m.get("weight"), 1)).sum();
        for (int i = 0; i < Math.min(45, list.size()); i++) {
            var m = list.get(i);
            ItemStack view = m.get("item") instanceof ItemStack it ? it.clone()
                    : icon(Material.NETHER_STAR, text("Command: " + m.get("command"), NamedTextColor.GOLD));
            ItemMeta meta = view.getItemMeta();
            List<Component> lore = new ArrayList<>(meta.hasLore() ? meta.lore() : List.of());
            int w = num(m.get("weight"), 1);
            lore.add(text("Weight: " + w + " (" + String.format("%.1f", 100.0 * w / Math.max(1, total)) + "%)", NamedTextColor.YELLOW));
            lore.add(text("Left/Right: weight +5/-5", NamedTextColor.GRAY));
            lore.add(text("Shift-click: double amount   Press Q: remove", NamedTextColor.GRAY));
            meta.lore(lore);
            view.setItemMeta(meta);
            inv.setItem(i, view);
        }
        boolean end = ed.type.equals("end");
        inv.setItem(45, icon(Material.AMETHYST_SHARD, text("End fragment rewards" + (end ? " (selected)" : ""), NamedTextColor.DARK_PURPLE)));
        inv.setItem(46, icon(Material.ECHO_SHARD, text("Dragon fragment rewards" + (end ? "" : " (selected)"), NamedTextColor.GOLD)));
        inv.setItem(49, icon(Material.BOOK, text("Click an item in your inventory to add it", NamedTextColor.AQUA)));
    }

    @EventHandler public void onFragEdit(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof FragEditor ed)) return;
        e.setCancelled(true);
        if (!e.getWhoClicked().hasPermission("wyrmfall.admin")) return;
        int slot = e.getRawSlot();
        if (slot == 45 || slot == 46) { ed.type = slot == 45 ? "end" : "dragon"; drawFragEditor(ed); return; }
        var list = fragRewards(ed.type);
        ItemStack clicked = e.getCurrentItem();
        if (slot >= 54) {
            if (clicked == null || clicked.getType().isAir()) return;
            if (list.size() >= 45) { e.getWhoClicked().sendMessage("Reward list is full (45)."); return; }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("item", clicked.clone());
            entry.put("weight", 10);
            list.add(entry);
        } else if (slot >= 0 && slot < Math.min(45, list.size())) {
            var m = list.get(slot);
            ClickType click = e.getClick();
            if (click == ClickType.DROP || click == ClickType.CONTROL_DROP) list.remove(slot);
            else if (click.isShiftClick()) {
                if (m.get("item") instanceof ItemStack it) {
                    int n = it.getAmount() * 2;
                    it.setAmount(n > it.getMaxStackSize() ? 1 : n);
                }
            } else if (click.isLeftClick()) m.put("weight", num(m.get("weight"), 1) + 5);
            else if (click.isRightClick()) m.put("weight", Math.max(1, num(m.get("weight"), 1) - 5));
        } else return;
        saveFrag(ed.type, list);
        drawFragEditor(ed);
    }

    private static int num(Object o, int def) { return o instanceof Number n ? n.intValue() : def; }

    // ---------- ruins and totems ----------
    private String key(Location l) { return l.getWorld().getName() + "," + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ(); }

    private void loadTotems() {
        totemFile = new File(getDataFolder(), "totems.yml");
        for (String line : YamlConfiguration.loadConfiguration(totemFile).getStringList("totems")) {
            String[] part = line.split("\\|");
            totems.put(part[0], Long.parseLong(part[1]));
        }
    }

    private void saveTotems() {
        YamlConfiguration data = new YamlConfiguration();
        data.set("totems", totems.entrySet().stream().map(t -> t.getKey() + "|" + t.getValue()).toList());
        try { data.save(totemFile); } catch (IOException ex) { getLogger().warning(ex.getMessage()); }
    }

    private boolean nearTotem(World w, int x, int z, int dist) {
        for (String k : totems.keySet()) {
            String[] part = k.split(",");
            if (part[0].equals(w.getName()) && Math.hypot(x - Integer.parseInt(part[1]), z - Integer.parseInt(part[3])) < dist) return true;
        }
        return false;
    }

    @EventHandler public void onChunk(ChunkLoadEvent e) {
        World w = e.getWorld();
        if (!e.isNewChunk() || w.getEnvironment() != World.Environment.NORMAL) return;
        if (ThreadLocalRandom.current().nextDouble() >= getConfig().getDouble("totem.chance-per-chunk")) return;
        int x = e.getChunk().getX() * 16 + 8, z = e.getChunk().getZ() * 16 + 8;
        Location spawn = w.getSpawnLocation();
        if (Math.hypot(x - spawn.getX(), z - spawn.getZ()) < 100 || nearTotem(w, x, z, getConfig().getInt("totem.min-distance"))) return;
        getServer().getScheduler().runTask(this, () -> buildRuin(new Location(w, x, 0, z), false));
    }

    private boolean buildRuin(Location c, boolean force) {
        World w = c.getWorld();
        int cx = c.getBlockX(), cz = c.getBlockZ();
        HeightMap hm = HeightMap.MOTION_BLOCKING_NO_LEAVES;
        int y = w.getHighestBlockYAt(cx, cz, hm);
        if (!force) {
            if (w.getBlockAt(cx, y, cz).isLiquid()) return false;
            for (int[] o : new int[][]{{5, 5}, {5, -5}, {-5, 5}, {-5, -5}}) {
                int h = w.getHighestBlockYAt(cx + o[0], cz + o[1], hm);
                if (Math.abs(h - y) > 4 || w.getBlockAt(cx + o[0], h, cz + o[1]).isLiquid()) return false;
            }
        }
        var random = ThreadLocalRandom.current();
        Material[] bricks = {Material.STONE_BRICKS, Material.MOSSY_STONE_BRICKS, Material.CRACKED_STONE_BRICKS,
                Material.COBBLESTONE, Material.MOSSY_COBBLESTONE};
        for (int dx = -6; dx <= 6; dx++)
            for (int dz = -6; dz <= 6; dz++) {
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist > 6) continue;
                for (int dy = 1; dy <= 7; dy++) w.getBlockAt(cx + dx, y + dy, cz + dz).setType(Material.AIR, false);
                if (dist > 3.5 && random.nextInt(100) < 35) continue; // broken edge
                for (int dy = -2; dy <= 0; dy++) {
                    Block b = w.getBlockAt(cx + dx, y + dy, cz + dz);
                    if (dy == 0 || !b.getType().isSolid()) b.setType(bricks[random.nextInt(bricks.length)], false);
                }
            }
        for (int[] o : new int[][]{{4, 4}, {4, -4}, {-4, 4}, {-4, -4}}) {
            int h = 2 + random.nextInt(4);
            for (int dy = 1; dy <= h; dy++) w.getBlockAt(cx + o[0], y + dy, cz + o[1]).setType(bricks[random.nextInt(3)], false);
        }
        w.getBlockAt(cx, y, cz).setType(Material.CHISELED_STONE_BRICKS, false);
        w.getBlockAt(cx, y + 1, cz).setType(Material.CRYING_OBSIDIAN, false);
        w.getBlockAt(cx, y + 2, cz).setType(Material.SOUL_LANTERN, false);
        totems.put(key(new Location(w, cx, y + 1, cz)), 0L);
        saveTotems();
        return true;
    }

    @EventHandler public void onTotemClick(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        String key = key(e.getClickedBlock().getLocation());
        if (!totems.containsKey(key)) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (encounters.containsKey(key)) { p.sendMessage(text("The totem is already awake!", NamedTextColor.RED)); return; }
        long left = totems.get(key) - System.currentTimeMillis();
        if (left > 0) { p.sendMessage(text("The totem is dormant for " + (left / 60000 + 1) + " more minute(s).", NamedTextColor.GRAY)); return; }
        Encounter en = new Encounter();
        en.totem = e.getClickedBlock().getLocation().add(0.5, 0, 0.5);
        encounters.put(key, en);
        for (Player n : en.totem.getWorld().getNearbyPlayers(en.totem, 40)) {
            n.showTitle(Title.title(text("THE TOTEM AWAKENS", NamedTextColor.DARK_RED), text("Defend the ruins!", NamedTextColor.GRAY)));
            n.playSound(n.getLocation(), Sound.BLOCK_END_PORTAL_SPAWN, 1f, 1f);
        }
    }

    private void tickTotems() {
        for (var it = encounters.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            Encounter en = entry.getValue();
            en.mobs.removeIf(m -> !m.isValid());
            var near = en.totem.getWorld().getNearbyPlayers(en.totem, 40).stream().filter(p -> !p.isDead()).toList();
            if (near.isEmpty() || System.currentTimeMillis() - en.started > getConfig().getInt("totem.timeout-seconds") * 1000L) {
                en.mobs.forEach(Entity::remove);
                it.remove();
                continue;
            }
            if (!en.mobs.isEmpty()) continue;
            if (en.wave >= getConfig().getInt("totem.waves")) {
                totems.put(entry.getKey(), System.currentTimeMillis() + getConfig().getInt("totem.cooldown-seconds") * 1000L);
                saveTotems();
                it.remove();
                near.forEach(n -> {
                    n.showTitle(Title.title(text("TOTEM CLEARED", NamedTextColor.GOLD), text("The ruins fall silent", NamedTextColor.GRAY)));
                    n.playSound(n.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
                });
            } else {
                en.wave++;
                spawnWave(en);
                near.forEach(n -> n.sendMessage(text("Wave " + en.wave + "/" + getConfig().getInt("totem.waves"), NamedTextColor.RED)));
            }
        }
    }

    private void spawnWave(Encounter en) {
        World w = en.totem.getWorld();
        var random = ThreadLocalRandom.current();
        boolean last = en.wave >= getConfig().getInt("totem.waves");
        int count = getConfig().getInt("totem.mobs-base") + 2 * (en.wave - 1);
        EntityType[] pool = {EntityType.ZOMBIE, EntityType.SKELETON, EntityType.HUSK, EntityType.STRAY, EntityType.SPIDER};
        for (int i = 0; i < count + (last ? 1 : 0); i++) {
            boolean boss = last && i == count;
            double angle = random.nextDouble(2 * Math.PI), r = 7 + random.nextDouble(3);
            int x = en.totem.getBlockX() + (int) Math.round(r * Math.cos(angle));
            int z = en.totem.getBlockZ() + (int) Math.round(r * Math.sin(angle));
            int y = w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1;
            if (Math.abs(y - en.totem.getBlockY()) > 6) y = en.totem.getBlockY() + 1;
            Entity spawned = w.spawnEntity(new Location(w, x + 0.5, y, z + 0.5), boss ? EntityType.VINDICATOR : pool[random.nextInt(pool.length)]);
            if (!(spawned instanceof Mob mob)) continue;
            var hp = mob.getAttribute(Attribute.MAX_HEALTH);
            hp.setBaseValue(hp.getBaseValue() * getConfig().getDouble(boss ? "totem.boss-health-multiplier" : "totem.health-multiplier"));
            mob.setHealth(hp.getValue());
            mob.customName(text(boss ? "Ruin Guardian" : "Cursed " + mob.getType().name().toLowerCase().replace('_', ' '),
                    boss ? NamedTextColor.GOLD : NamedTextColor.RED));
            mob.setRemoveWhenFarAway(false);
            mob.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, PotionEffect.INFINITE_DURATION, 0));
            mob.getPersistentDataContainer().set(new NamespacedKey(this, "totemmob"), PersistentDataType.BOOLEAN, true);
            if (boss) mob.getPersistentDataContainer().set(new NamespacedKey(this, "totemboss"), PersistentDataType.BOOLEAN, true);
            en.mobs.add(mob);
        }
    }

    @EventHandler public void onTotemMobDeath(EntityDeathEvent e) {
        var pdc = e.getEntity().getPersistentDataContainer();
        if (!pdc.has(new NamespacedKey(this, "totemmob"))) return;
        if (pdc.has(new NamespacedKey(this, "totemboss")))
            e.getDrops().add(fragmentItem("end", getConfig().getInt("totem.boss-fragments")));
        else if (ThreadLocalRandom.current().nextInt(100) < getConfig().getInt("totem.fragment-chance"))
            e.getDrops().add(fragmentItem("end", 1));
    }

    @EventHandler public void onTotemBreak(BlockBreakEvent e) {
        String key = key(e.getBlock().getLocation());
        if (!totems.containsKey(key)) return;
        if (!e.getPlayer().hasPermission("wyrmfall.admin")) { e.setCancelled(true); return; }
        totems.remove(key);
        saveTotems();
    }

    // ---------- loot editor ----------
    private void drawEditor(Inventory inv) {
        inv.clear();
        var list = lootList();
        for (int i = 0; i < Math.min(45, list.size()); i++) {
            var m = list.get(i);
            ItemStack view = ((ItemStack) m.get("item")).clone();
            ItemMeta meta = view.getItemMeta();
            List<Component> lore = new ArrayList<>(meta.hasLore() ? meta.lore() : List.of());
            lore.add(text("Chance: " + m.get("chance") + "%  Rarity: " + m.get("rarity"), color((String) m.get("rarity"))));
            lore.add(text("Left/Right: chance +5/-5", NamedTextColor.GRAY));
            lore.add(text("Shift-click: rarity   Press Q: remove", NamedTextColor.GRAY));
            meta.lore(lore);
            view.setItemMeta(meta);
            inv.setItem(i, view);
        }
        inv.setItem(49, icon(Material.BOOK, text("Click an item in your inventory to add it", NamedTextColor.AQUA)));
    }

    @EventHandler public void onEdit(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Editor ed)) return;
        e.setCancelled(true);
        if (!e.getWhoClicked().hasPermission("wyrmfall.admin")) return;
        var list = lootList();
        int slot = e.getRawSlot();
        ItemStack clicked = e.getCurrentItem();
        if (slot >= 54) {
            if (clicked == null || clicked.getType().isAir()) return;
            if (list.size() >= 45) { e.getWhoClicked().sendMessage("Loot table is full (45)."); return; }
            list.add(entry(clicked.clone(), 50, "RARE"));
        } else if (slot >= 0 && slot < Math.min(45, list.size())) {
            var m = list.get(slot);
            ClickType click = e.getClick();
            if (click == ClickType.DROP || click == ClickType.CONTROL_DROP) list.remove(slot);
            else if (click.isShiftClick()) m.put("rarity", RARITIES.get((RARITIES.indexOf(m.get("rarity")) + 1) % 4));
            else if (click.isLeftClick()) m.put("chance", Math.min(100, (int) m.get("chance") + 5));
            else if (click.isRightClick()) m.put("chance", Math.max(0, (int) m.get("chance") - 5));
        } else return;
        saveLoot(list);
        drawEditor(ed.inv);
    }

    // ---------- enrage ----------
    private boolean tagged(Entity e) {
        return e.getPersistentDataContainer().has(new NamespacedKey(this, "storm"));
    }

    private void enrage(EnderDragon d) {
        if (!enraged.add(d.getUniqueId())) return;
        for (Player p : d.getWorld().getPlayers()) {
            p.showTitle(Title.title(text("ENRAGED", NamedTextColor.DARK_RED), text("The sky is burning!", NamedTextColor.RED)));
            p.playSound(p.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 2f, 0.6f);
        }
        startEnrageExtras(d);
        getServer().getScheduler().runTaskTimer(this, task -> {
            if (!d.isValid() || d.isDead()) { enraged.remove(d.getUniqueId()); task.cancel(); return; }
            List<Player> targets = fighters(d);
            if (targets.isEmpty()) return;
            var random = ThreadLocalRandom.current();
            for (int i = 0; i < getConfig().getInt("enrage.fireballs-per-volley"); i++) {
                var dir = i % 4 == 0
                        ? targets.get(random.nextInt(targets.size())).getLocation().toVector().subtract(d.getLocation().toVector())
                        : new org.bukkit.util.Vector(random.nextDouble(-1, 1), random.nextDouble(-1, 0.3), random.nextDouble(-1, 1));
                if (dir.lengthSquared() < 0.01) continue;
                dir.normalize();
                Class<? extends Fireball> type = i % 4 == 1 ? DragonFireball.class : LargeFireball.class;
                Fireball ball = d.getWorld().spawn(d.getLocation().add(dir.clone().multiply(7)), type, f -> {
                    f.setShooter(d);
                    f.setDirection(dir);
                    f.setYield(2f);
                    f.setIsIncendiary(false);
                    f.setPersistent(false);
                    f.getPersistentDataContainer().set(new NamespacedKey(this, "storm"), PersistentDataType.BOOLEAN, true);
                });
                getServer().getScheduler().runTaskLater(this, ball::remove, 20L * 6);
            }
        }, 60, Math.max(2, getConfig().getInt("enrage.interval-ticks")));
    }

    private void startEnrageExtras(EnderDragon d) {
        spawnCrystals(d);
        int[] sec = {0}, empty = {0};
        getServer().getScheduler().runTaskTimer(this, task -> {
            if (!d.isValid() || d.isDead()) { clearCrystals(); task.cancel(); return; }
            sec[0]++;
            crystals.removeIf(c -> !c.isValid());
            double max = d.getAttribute(Attribute.MAX_HEALTH).getValue();
            if (!crystals.isEmpty()) {
                empty[0] = 0;
                crystals.forEach(c -> c.setBeamTarget(d.getLocation()));
                d.setHealth(Math.min(max, d.getHealth() + max * getConfig().getDouble("enrage.crystal-heal-percent") / 100 * crystals.size()));
            } else if (++empty[0] >= getConfig().getInt("enrage.crystal-respawn-seconds")) {
                empty[0] = 0;
                spawnCrystals(d);
            }
            if (sec[0] % Math.max(1, getConfig().getInt("enrage.meteor-interval-seconds")) == 0) meteorRain(d);
        }, 20, 20);
    }

    private void spawnCrystals(EnderDragon d) {
        World w = d.getWorld();
        var battle = w.getEnderDragonBattle();
        Location center = battle != null && battle.getEndPortalLocation() != null ? battle.getEndPortalLocation() : new Location(w, 0, 64, 0);
        int n = getConfig().getInt("enrage.crystals");
        for (int i = 0; i < n; i++) {
            double angle = 2 * Math.PI * i / n;
            int x = (int) Math.round(center.getX() + 12 * Math.cos(angle)), z = (int) Math.round(center.getZ() + 12 * Math.sin(angle));
            int y = w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING) + 1;
            crystals.add(w.spawn(new Location(w, x + 0.5, y, z + 0.5), EnderCrystal.class, cr -> {
                cr.setShowingBottom(false);
                cr.setPersistent(false);
                cr.getPersistentDataContainer().set(new NamespacedKey(this, "wyrmcrystal"), PersistentDataType.BOOLEAN, true);
            }));
        }
        for (Player p : fighters(d)) {
            p.sendMessage(text("Healing crystals appeared! Destroy them to stop the dragon from regenerating.", NamedTextColor.LIGHT_PURPLE));
            p.playSound(p.getLocation(), Sound.BLOCK_END_PORTAL_SPAWN, 0.6f, 1.4f);
        }
    }

    private void clearCrystals() {
        crystals.forEach(Entity::remove);
        crystals.clear();
    }

    @EventHandler public void onCrystalHit(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof EnderCrystal c) || !c.getPersistentDataContainer().has(new NamespacedKey(this, "wyrmcrystal"))) return;
        e.setCancelled(true); // only players can break them, and without an explosion
        if (!(e instanceof EntityDamageByEntityEvent de)) return;
        Entity src = de.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Entity sh ? sh : de.getDamager();
        if (!(src instanceof Player p)) return;
        Location at = c.getLocation();
        c.getWorld().spawnParticle(Particle.EXPLOSION, at, 3);
        c.getWorld().playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 1f, 1.3f);
        c.remove();
        crystals.remove(c);
        effect(p, PotionEffectType.STRENGTH, 10, 0);
        p.sendMessage(text("Crystal shattered! Strength for 10 seconds.", NamedTextColor.GREEN));
    }

    private void meteorRain(EnderDragon d) {
        World w = d.getWorld();
        var random = ThreadLocalRandom.current();
        var targets = new ArrayList<>(fighters(d));
        Collections.shuffle(targets);
        for (Player t : targets.subList(0, Math.min(targets.size(), getConfig().getInt("enrage.meteor-max")))) {
            Location spot = t.getLocation().add(random.nextDouble(-4, 4), 0, random.nextDouble(-4, 4));
            int[] ticks = {0};
            getServer().getScheduler().runTaskTimer(this, task -> {
                w.spawnParticle(Particle.FLAME, spot, 25, 1.5, 0.1, 1.5, 0.02); // warning circle
                if (++ticks[0] < 8) return;
                task.cancel();
                if (!d.isValid()) return;
                Fireball ball = w.spawn(spot.clone().add(0, 18, 0), LargeFireball.class, f -> {
                    f.setShooter(d);
                    f.setDirection(new org.bukkit.util.Vector(0, -1, 0));
                    f.setYield(2f);
                    f.setIsIncendiary(false);
                    f.setPersistent(false);
                    f.getPersistentDataContainer().set(new NamespacedKey(this, "storm"), PersistentDataType.BOOLEAN, true);
                });
                getServer().getScheduler().runTaskLater(this, ball::remove, 20L * 5);
            }, 0, 5);
        }
    }

    @EventHandler public void onExplode(EntityExplodeEvent e) {
        if (tagged(e.getEntity()) && !getConfig().getBoolean("enrage.break-blocks")) e.blockList().clear();
    }

    // ---------- window ----------
    private void open(Player p) {
        if (meter.stream().noneMatch(m -> m.getKey().equals(p.getUniqueId()))) return;
        Window w = new Window();
        w.inv = Bukkit.createInventory(w, 54, text("Dragon Loot", NamedTextColor.DARK_PURPLE));
        draw(w.inv, p.getUniqueId());
        p.openInventory(w.inv);
    }

    private void draw(Inventory inv, UUID viewer) {
        inv.clear();
        for (int i = 0; i < drops.size(); i++) {
            Drop d = drops.get(i);
            int row = i * 9;
            inv.setItem(row + 1, d.item);
            if (d.result != null) {
                inv.setItem(row + 5, icon(Material.NETHER_STAR, text(d.result, d.color)));
                continue;
            }
            Choice mine = d.votes.get(viewer);
            Material[] icons = {Material.DIAMOND, Material.GOLD_INGOT, Material.BARRIER};
            for (Choice c : Choice.values())
                inv.setItem(row + 3 + c.ordinal() * 2, icon(icons[c.ordinal()], text(c.name(), NamedTextColor.WHITE),
                        text(mine == c ? "Selected" : mine == null ? "Click to choose" : "Locked", NamedTextColor.GRAY)));
        }
        for (int i = 0; i < Math.min(8, meter.size()); i++) {
            var m = meter.get(i);
            ItemStack head = icon(Material.PLAYER_HEAD, text("#" + (i + 1) + " " + name(m.getKey()), NamedTextColor.YELLOW),
                    text(Math.round(m.getValue()) + " damage", NamedTextColor.GRAY));
            SkullMeta skull = (SkullMeta) head.getItemMeta();
            skull.setOwningPlayer(Bukkit.getOfflinePlayer(m.getKey()));
            head.setItemMeta(skull);
            inv.setItem(45 + i, head);
        }
        inv.setItem(53, icon(Material.CLOCK, text(timeLeft > 0 ? timeLeft + "s left" : "Rolls finished", NamedTextColor.AQUA)));
    }

    @EventHandler public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Window w)) return;
        e.setCancelled(true);
        int slot = e.getRawSlot(), col = slot % 9, i = slot / 9;
        if (slot < 0 || i >= drops.size() || timeLeft <= 0 || (col != 3 && col != 5 && col != 7)) return;
        UUID id = e.getWhoClicked().getUniqueId();
        if (meter.stream().noneMatch(m -> m.getKey().equals(id))) return;
        drops.get(i).votes.putIfAbsent(id, Choice.values()[(col - 3) / 2]);
        draw(w.inv, id);
        boolean done = meter.stream().filter(m -> Bukkit.getPlayer(m.getKey()) != null)
                .allMatch(m -> drops.stream().allMatch(d -> d.votes.containsKey(m.getKey())));
        if (done) getServer().getScheduler().runTask(this, () -> { if (timeLeft > 0) resolve(); });
    }

    @EventHandler public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Window || e.getView().getTopInventory().getHolder() instanceof Editor || e.getView().getTopInventory().getHolder() instanceof FragmentMenu || e.getView().getTopInventory().getHolder() instanceof FragEditor) e.setCancelled(true);
    }

    private void tick() {
        tickTotems();
        checkSchedule();
        if (timeLeft <= 0) return;
        if (--timeLeft == 0) resolve(); else refresh();
    }

    private void refresh() {
        for (Player p : Bukkit.getOnlinePlayers())
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Window w) draw(w.inv, p.getUniqueId());
    }

    private void resolve() {
        timeLeft = 0;
        for (Drop d : drops) {
            Choice best = d.votes.containsValue(Choice.NEED) ? Choice.NEED : Choice.GREED;
            UUID winner = null;
            int high = 0;
            for (var v : d.votes.entrySet()) {
                if (v.getValue() != best) continue;
                int roll = ThreadLocalRandom.current().nextInt(1, 101);
                announce(text(name(v.getKey()) + " rolls " + roll + " (" + best + ")", NamedTextColor.GRAY));
                if (roll > high) { high = roll; winner = v.getKey(); } // tie: first roller keeps it
            }
            d.result = winner == null ? "Everyone passed" : name(winner) + " won with " + high;
            announce(d.item.effectiveName().append(text(": " + d.result, d.color)));
            if (winner != null) give(winner, d.item.clone());
        }
        refresh();
    }

    // ---------- delivery ----------
    private void give(UUID id, ItemStack item) {
        Player p = Bukkit.getPlayer(id);
        if (p != null) {
            p.getInventory().addItem(item).values().forEach(left -> p.getWorld().dropItem(p.getLocation(), left));
            return;
        }
        List<ItemStack> list = pendingItems(id);
        list.add(item);
        pending.set(id.toString(), list);
        savePending();
    }

    @SuppressWarnings("unchecked")
    private List<ItemStack> pendingItems(UUID id) {
        return new ArrayList<>((List<ItemStack>) pending.getList(id.toString(), List.of()));
    }

    private void savePending() {
        try { pending.save(pendingFile); } catch (IOException ex) { getLogger().warning(ex.getMessage()); }
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        var items = pendingItems(id);
        if (items.isEmpty()) return;
        pending.set(id.toString(), null);
        savePending();
        items.forEach(i -> give(id, i));
    }

    // ---------- schedule ----------
    private ZoneId zone() {
        String z = getConfig().getString("schedule.timezone", "server");
        try { return z.equalsIgnoreCase("server") ? ZoneId.systemDefault() : ZoneId.of(z); }
        catch (DateTimeException ex) { return ZoneId.systemDefault(); }
    }

    private void checkSchedule() {
        LocalDateTime now = LocalDateTime.now(zone()).withSecond(0).withNano(0);
        if (now.equals(lastCheck)) return; // once per minute
        lastCheck = now;
        List<String> times = getConfig().getStringList("schedule.times");
        if (times.contains(now.format(HHMM))) spawnDragon();
        for (int min : getConfig().getIntegerList("schedule.warn-minutes"))
            if (times.contains(now.plusMinutes(min).format(HHMM)))
                Bukkit.broadcast(text("The Ender Dragon returns in " + min + " minute(s)!", NamedTextColor.LIGHT_PURPLE));
    }

    private boolean spawnDragon() {
        for (World w : Bukkit.getWorlds()) {
            var battle = w.getEnderDragonBattle();
            if (battle == null) continue;
            if (battle.getEndPortalLocation() != null)
                w.getChunkAt(battle.getEndPortalLocation()); // load the arena
            if (battle.getEnderDragon() == null && battle.initiateRespawn(List.of())) {
                Bukkit.broadcast(text("The Ender Dragon is awakening in The End!", NamedTextColor.DARK_PURPLE));
                return true;
            }
        }
        getLogger().info("Dragon not spawned: already alive, respawning, or no End arena ready.");
        return false;
    }

    // ---------- help ----------
    private record Help(String usage, String summary, String details, String example, boolean admin) {}
    private static final Map<String, Help> HELP = new LinkedHashMap<>();
    private static void h(String key, String usage, String summary, String details, String example, boolean admin) {
        HELP.put(key, new Help(usage, summary, details, example, admin));
    }
    static {
        h("fragment", "/fragment", "Open your fragments",
                "Opens the fragment menu. Click a fragment to spend XP levels and roll for a reward. Fragments of the End drop from totem monsters. Fragments of the Dragon are given to everyone who fights the Ender Dragon.", "/fragment", false);
        h("dloot", "/dloot", "Reopen the dragon loot window",
                "Reopens the Need/Greed/Pass window from the last dragon kill while rolls are still running. Only players who damaged the dragon can use it.", "/dloot", false);
        h("help", "/wyrmfall help [topic]", "Show this help",
                "Lists commands, or explains one command in detail. Use the topic guide for an overview of the whole plugin.", "/wyrmfall help add", false);
        h("add", "/wyrmfall add <HH:mm>", "Add a daily dragon spawn time",
                "Uses 24-hour time in the timezone set in config.yml (schedule.timezone). Players get warnings before the dragon spawns.", "/wyrmfall add 20:00", true);
        h("remove", "/wyrmfall remove <HH:mm>", "Remove a spawn time", "Removes a time that was added with add or listed in config.yml.", "/wyrmfall remove 20:00", true);
        h("list", "/wyrmfall list", "Show spawn times", "Shows all spawn times, the current time and the timezone in use.", "/wyrmfall list", true);
        h("spawn", "/wyrmfall spawn", "Respawn the dragon now",
                "Starts the dragon respawn sequence immediately. Only works when the dragon is dead and The End arena is ready.", "/wyrmfall spawn", true);
        h("event", "/wyrmfall event", "Roll a perch event for testing",
                "Triggers the random event roll on the current dragon. At least one player must have damaged the dragon first.", "/wyrmfall event", true);
        h("loot", "/wyrmfall loot", "Edit the dragon loot table",
                "Click an item in your own inventory to add it, with its custom data. Left-click an entry for +5% chance, right-click for -5%, shift-click to change rarity, press Q to remove it.", "/wyrmfall loot", true);
        h("fragloot", "/wyrmfall fragloot", "Edit fragment rewards",
                "Same as the loot editor but for fragment rewards, with tabs for End and Dragon. Left/right-click changes weight, shift-click doubles the amount, Q removes.", "/wyrmfall fragloot", true);
        h("totem", "/wyrmfall totem", "Build a ruin where you stand",
                "Builds a ruin with a totem at your position. Natural ruins only appear in newly generated chunks, so use this to test or place one by hand.", "/wyrmfall totem", true);
        h("give", "/wyrmfall give <end|dragon> [amount]", "Give yourself fragments", "Gives you Fragments of the End or the Dragon for testing.", "/wyrmfall give dragon 3", true);
        h("reload", "/wyrmfall reload", "Reload config.yml", "Reloads config.yml. Loot tables are saved in loot.yml and fragloot.yml and are edited in game.", "/wyrmfall reload", true);
    }

    private void help(CommandSender s, String topic) {
        boolean admin = s.hasPermission("wyrmfall.admin");
        if (topic.isEmpty()) {
            s.sendMessage(text("=== Wyrmfall Help ===", NamedTextColor.GOLD));
            s.sendMessage(text("Slay the dragon, roll for loot and delve into cursed ruins.", NamedTextColor.GRAY));
            s.sendMessage(text("Click a command to use it. /wyrmfall help <command> for details, /wyrmfall help guide for an overview.", NamedTextColor.YELLOW));
            HELP.forEach((k, v) -> {
                if (v.admin() && !admin) return;
                s.sendMessage(text(v.usage(), NamedTextColor.AQUA).append(text(" - " + v.summary(), NamedTextColor.GRAY))
                        .clickEvent(ClickEvent.suggestCommand(v.usage().split(" [<\\[]")[0])));
            });
        } else if (topic.equals("guide")) {
            s.sendMessage(text("=== Wyrmfall Guide ===", NamedTextColor.GOLD));
            for (String line : List.of(
                    "The dragon: its health, damage and loot come from config.yml. Everyone who damages it joins the loot roll.",
                    "Loot rolls: after the kill a window opens. Pick Need, Greed or Pass for each item. Need beats Greed, and the highest 1-100 roll wins.",
                    "Perch events: when the dragon lands, a random event rolls on screen and hits everyone in the fight.",
                    "Enrage: at " + getConfig().getInt("enrage.health-percent") + "% health the dragon rains fireballs and meteors. Meteors show a warning circle first. Healing crystals appear, so break them to stop its regeneration.",
                    "Totems: cursed ruins appear in new terrain. Right-click the totem to fight waves of monsters, which drop Fragments of the End.",
                    "Fragments: /fragment opens the menu. Opening one costs XP levels and gives a reward."))
                s.sendMessage(text(line, NamedTextColor.GRAY));
        } else {
            Help hp = HELP.get(topic);
            if (hp == null || (hp.admin() && !admin)) { s.sendMessage(text("No help for '" + topic + "'. Try /wyrmfall help", NamedTextColor.RED)); return; }
            s.sendMessage(text("=== " + hp.usage() + " ===", NamedTextColor.GOLD));
            s.sendMessage(text(hp.details(), NamedTextColor.GRAY));
            s.sendMessage(text("Example: ", NamedTextColor.YELLOW).append(text(hp.example(), NamedTextColor.AQUA)));
            s.sendMessage(text(hp.admin() ? "Requires: wyrmfall.admin (op)" : "Available to all players", NamedTextColor.DARK_GRAY));
        }
    }

    @Override public List<String> onTabComplete(CommandSender s, Command c, String alias, String[] args) {
        if (!c.getName().equals("wyrmfall")) return List.of();
        boolean admin = s.hasPermission("wyrmfall.admin");
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            options.add("help");
            if (admin) options.addAll(List.of("add", "remove", "list", "spawn", "event", "loot", "fragloot", "totem", "give", "reload"));
        } else if (args.length == 2 && args[0].equalsIgnoreCase("help")) {
            options.add("guide");
            HELP.forEach((k, v) -> { if (admin || !v.admin()) options.add(k); });
        } else if (args.length == 2 && admin && args[0].equalsIgnoreCase("give")) options.addAll(List.of("end", "dragon"));
        else if (args.length == 2 && admin && args[0].equalsIgnoreCase("remove")) options.addAll(getConfig().getStringList("schedule.times"));
        String last = args[args.length - 1].toLowerCase();
        return options.stream().filter(o -> o.startsWith(last)).toList();
    }

    // ---------- commands ----------
    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] args) {
        if (c.getName().equals("fragment")) {
            if (s instanceof Player p) openFragment(p);
            return true;
        }
        if (c.getName().equals("dloot")) {
            if (s instanceof Player p) {
                if (meter.stream().noneMatch(m -> m.getKey().equals(p.getUniqueId()))) p.sendMessage("No dragon loot for you right now.");
                else open(p);
            }
            return true;
        }
        String action = args.length > 0 ? args[0].toLowerCase() : "help";
        if (!action.equals("help") && !s.hasPermission("wyrmfall.admin")) {
            s.sendMessage(text("You do not have permission to do that. Try /wyrmfall help", NamedTextColor.RED));
            return true;
        }
        List<String> times = new ArrayList<>(getConfig().getStringList("schedule.times"));
        switch (action) {
            case "add", "remove" -> {
                if (args.length < 2) return false;
                String time;
                try { time = LocalTime.parse(args[1], HHMM).format(HHMM); }
                catch (DateTimeParseException ex) { s.sendMessage("Use 24-hour HH:mm, e.g. 20:00"); return true; }
                times.remove(time);
                if (action.equals("add")) times.add(time);
                Collections.sort(times);
                getConfig().set("schedule.times", times);
                saveConfig();
                s.sendMessage("Spawn times: " + times);
            }
            case "help" -> help(s, args.length > 1 ? args[1].toLowerCase() : "");
            case "list" -> s.sendMessage("Spawn times: " + times + " (now " + LocalTime.now(zone()).format(HHMM) + ", " + zone() + ")");
            case "spawn" -> s.sendMessage(spawnDragon() ? "Respawn started." : "Could not spawn (see console).");
            case "event" -> {
                for (World w : Bukkit.getWorlds())
                    for (EnderDragon d : w.getEntitiesByClass(EnderDragon.class)) startRoll(d);
                s.sendMessage("Event roll requested (players must have hit the dragon).");
            }
            case "loot" -> {
                if (s instanceof Player p) {
                    Editor ed = new Editor();
                    ed.inv = Bukkit.createInventory(ed, 54, text("Loot Editor", NamedTextColor.DARK_RED));
                    drawEditor(ed.inv);
                    p.openInventory(ed.inv);
                }
            }
            case "totem" -> {
                if (s instanceof Player p) { buildRuin(p.getLocation(), true); s.sendMessage("Ruin built here."); }
            }
            case "give" -> {
                if (s instanceof Player p && args.length > 1) {
                    int n = args.length > 2 ? Integer.parseInt(args[2]) : 1;
                    give(p.getUniqueId(), fragmentItem(args[1].equalsIgnoreCase("dragon") ? "dragon" : "end", n));
                } else return false;
            }
            case "fragloot" -> {
                if (s instanceof Player p) {
                    FragEditor ed = new FragEditor();
                    ed.inv = Bukkit.createInventory(ed, 54, text("Fragment Loot Editor", NamedTextColor.DARK_PURPLE));
                    drawFragEditor(ed);
                    p.openInventory(ed.inv);
                }
            }
            case "reload" -> { reloadConfig(); s.sendMessage("Config reloaded."); }
            default -> help(s, "");
        }
        return true;
    }

    // ---------- helpers ----------
    private void announce(Component msg) {
        meter.forEach(m -> { Player p = Bukkit.getPlayer(m.getKey()); if (p != null) p.sendMessage(msg); });
    }
    private static String name(UUID id) { return String.valueOf(Bukkit.getOfflinePlayer(id).getName()); }
    private static Component text(String s, NamedTextColor color) {
        return Component.text(s, color).decoration(TextDecoration.ITALIC, false);
    }
    private static ItemStack icon(Material type, Component name, Component... lore) {
        ItemStack item = new ItemStack(type);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(name);
        meta.lore(List.of(lore));
        item.setItemMeta(meta);
        return item;
    }
}

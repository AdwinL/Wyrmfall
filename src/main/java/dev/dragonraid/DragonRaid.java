package dev.dragonraid;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import io.papermc.paper.registry.*;
import net.kyori.adventure.text.Component;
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
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import java.io.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public final class DragonRaid extends JavaPlugin implements Listener {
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
    private final List<Zombie> horde = new ArrayList<>();
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");
    private File pendingFile;
    private YamlConfiguration pending;

    @Override public void onEnable() {
        saveDefaultConfig();
        pendingFile = new File(getDataFolder(), "pending.yml");
        pending = YamlConfiguration.loadConfiguration(pendingFile);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 20, 20);
    }

    @Override public void onDisable() { clearHorde(); if (timeLeft > 0) resolve(); }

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
        if (victim instanceof Player target && e.getDamager().getPersistentDataContainer().has(new NamespacedKey(this, "horde"))) {
            effect(target, PotionEffectType.POISON, 5, 0);
            effect(target, PotionEffectType.BLINDNESS, 5, 0);
        }
        if (victim instanceof Player && fromDragon(e.getDamager())) {
            e.setDamage(e.getDamage() * getConfig().getDouble("dragon.damage-multiplier"));
        } else if (victim instanceof EnderDragon d) {
            Entity src = e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Entity s ? s : e.getDamager();
            e.setDamage(e.getDamage() * getConfig().getDouble("dragon.damage-taken"));
            if (src instanceof Player p)
                damage.computeIfAbsent(d.getUniqueId(), k -> new HashMap<>())
                      .merge(p.getUniqueId(), Math.min(e.getFinalDamage(), d.getHealth()), Double::sum);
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
        String[] names = {"WITHER CURSE", "ZOMBIE HORDE", "VOID GRAVITY"};
        NamedTextColor[] colors = {NamedTextColor.DARK_GRAY, NamedTextColor.DARK_GREEN, NamedTextColor.LIGHT_PURPLE};
        int pick = ThreadLocalRandom.current().nextInt(names.length);
        int[] step = {0};
        getServer().getScheduler().runTaskTimer(this, task -> {
            if (!d.isValid() || d.isDead()) { task.cancel(); return; }
            boolean last = step[0] >= 15;
            int shown = last ? pick : step[0] % names.length;
            for (Player p : fighters(d)) {
                p.showTitle(Title.title(text(names[shown], colors[shown]),
                        text(last ? "The dragon's wrath!" : "Rolling...", NamedTextColor.GRAY)));
                p.playSound(p.getLocation(), last ? Sound.ENTITY_ENDER_DRAGON_GROWL : Sound.UI_BUTTON_CLICK, 1f, 1f);
            }
            if (last) { task.cancel(); runEvent(d, pick); }
            step[0]++;
        }, 0, 4);
    }

    private void runEvent(EnderDragon d, int pick) {
        List<Player> players = fighters(d);
        if (pick == 0) players.forEach(p -> effect(p, PotionEffectType.WITHER, 15, 0));
        else if (pick == 1) spawnHorde(d);
        else players.forEach(p -> {
            effect(p, PotionEffectType.LEVITATION, 3, 1);
            effect(p, PotionEffectType.SLOW_FALLING, 12, 0);
        });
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
        var hits = damage.remove(d.getUniqueId());
        if (hits == null) return;
        if (timeLeft > 0) resolve();
        meter = hits.entrySet().stream().sorted(Map.Entry.<UUID, Double>comparingByValue().reversed()).toList();
        rollLoot();
        timeLeft = getConfig().getInt("roll-seconds");
        double total = meter.stream().mapToDouble(Map.Entry::getValue).sum();
        for (var entry : meter) {
            Player p = Bukkit.getPlayer(entry.getKey());
            if (p == null) continue;
            p.showTitle(Title.title(text("VICTORY", NamedTextColor.GOLD), text("The dragon has fallen", NamedTextColor.GRAY)));
            p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
            p.sendMessage(text("--- Damage Meter ---", NamedTextColor.GOLD));
            int rank = 1;
            for (var m : meter)
                p.sendMessage(text(rank++ + ". " + name(m.getKey()) + "  " + Math.round(m.getValue())
                        + " (" + Math.round(100 * m.getValue() / Math.max(1, total)) + "%)", NamedTextColor.YELLOW));
            getServer().getScheduler().runTaskLater(this, () -> open(p), 60);
        }
    }

    private void rollLoot() {
        drops.clear();
        var table = new ArrayList<>(getConfig().getMapList("loot"));
        Collections.shuffle(table);
        var enchants = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT);
        for (Map<?, ?> m : table) {
            if (drops.size() >= Math.min(4, getConfig().getInt("max-drops"))) break;
            if (ThreadLocalRandom.current().nextDouble(100) >= ((Number) m.get("chance")).doubleValue()) continue;
            Drop drop = new Drop();
            String rarity = String.valueOf(m.get("rarity"));
            drop.color = switch (rarity) {
                case "LEGENDARY" -> NamedTextColor.GOLD;
                case "EPIC" -> NamedTextColor.DARK_PURPLE;
                case "RARE" -> NamedTextColor.BLUE;
                default -> NamedTextColor.GREEN;
            };
            int amount = m.get("amount") instanceof Number n ? n.intValue() : 1;
            drop.item = icon(Material.valueOf((String) m.get("material")), text((String) m.get("name"), drop.color),
                    text(rarity, drop.color), text(m.get("lore") == null ? "" : (String) m.get("lore"), NamedTextColor.YELLOW));
            drop.item.setAmount(amount);
            if (m.get("enchants") instanceof Map<?, ?> list)
                list.forEach((k, v) -> drop.item.addUnsafeEnchantment(
                        enchants.get(NamespacedKey.minecraft((String) k)), ((Number) v).intValue()));
            drops.add(drop);
        }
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
        if (e.getView().getTopInventory().getHolder() instanceof Window) e.setCancelled(true);
    }

    private void tick() {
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
            announce(d.item.getItemMeta().displayName().append(text(": " + d.result, d.color)));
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

    // ---------- commands ----------
    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] args) {
        if (c.getName().equals("dloot")) {
            if (s instanceof Player p) {
                if (meter.stream().noneMatch(m -> m.getKey().equals(p.getUniqueId()))) p.sendMessage("No dragon loot for you right now.");
                else open(p);
            }
            return true;
        }
        String action = args.length > 0 ? args[0].toLowerCase() : "list";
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
            case "list" -> s.sendMessage("Spawn times: " + times + " (now " + LocalTime.now(zone()).format(HHMM) + ", " + zone() + ")");
            case "spawn" -> s.sendMessage(spawnDragon() ? "Respawn started." : "Could not spawn (see console).");
            case "event" -> {
                for (World w : Bukkit.getWorlds())
                    for (EnderDragon d : w.getEntitiesByClass(EnderDragon.class)) startRoll(d);
                s.sendMessage("Event roll requested (players must have hit the dragon).");
            }
            case "reload" -> { reloadConfig(); s.sendMessage("Config reloaded."); }
            default -> { return false; }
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

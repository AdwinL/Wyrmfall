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
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.*;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.block.Block;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.generator.structure.GeneratedStructure;
import org.bukkit.util.BoundingBox;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import java.util.regex.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.GenericGameEvent;
import org.bukkit.block.data.type.SculkShrieker;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import java.io.*;
import java.time.*;
import java.time.format.*;
import java.time.temporal.TemporalAdjusters;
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
    private final Set<String> bossTotems = new HashSet<>();
    private static final String[] TIERS = {"", "Fine", "Superior", "Masterwork", "Legendary"};
    private static final NamedTextColor[] TIER_COLORS = {NamedTextColor.WHITE, NamedTextColor.GREEN, NamedTextColor.BLUE, NamedTextColor.DARK_PURPLE, NamedTextColor.GOLD};
    private boolean warnedApply;
    static final class JobMenu implements InventoryHolder {
        Inventory inv;
        public Inventory getInventory() { return inv; }
    }
    static final class FishGame {
        Player p; ItemStack catchItem; BukkitTask task; boolean over; Location spot; Map<String, Integer> rod = Map.of();
        int rounds, age, round, hits, perfects, zoneStart, zoneLen, pauseUntil, lastClick = -100, timeout;
        double pos, dir = 1, speed;
        int[] results = new int[5];
        String flash = ""; NamedTextColor flashColor = NamedTextColor.WHITE;
    }
    private final Map<UUID, FishGame> fishGames = new HashMap<>();
    private static final int BAR = 27;
    private long tourStart, tourEnd;
    private int lastTourKey = -1;
    private final Map<UUID, Double> tourScores = new HashMap<>();
    private net.kyori.adventure.bossbar.BossBar tourBar;
    private final Set<UUID> bossWardens = new HashSet<>();
    private final Map<UUID, net.kyori.adventure.bossbar.BossBar> wardenBars = new HashMap<>();
    private final Map<UUID, Set<Player>> wardenViewers = new HashMap<>();
    private final Map<String, Long> wardenReady = new HashMap<>();
    private final Set<UUID> enragedWardens = new HashSet<>();
    private final Map<UUID, Long> wardenNextEvent = new HashMap<>();
    private final Map<UUID, long[]> warnings = new HashMap<>(); // player -> {count, last shriek millis}
    private record Shriek(UUID player, long time, Location where) {}
    private final List<Shriek> shrieks = new ArrayList<>();
    private final Map<UUID, Long> cooldownNotice = new HashMap<>();
    private final Map<String, UUID> holos = new HashMap<>();
    private final Map<String, Component> holoText = new HashMap<>();
    private final Set<String> seenStructures = new HashSet<>();
    private final Map<String, Boolean> rolled = new HashMap<>();
    private final Map<UUID, Stats> stats = new HashMap<>();
    private File statsFile;
    private boolean statsDirty, warnedAE;
    private int statTick;
    static final class Stats {
        String name = "?"; int power, dragonKills, totems, bosses; double damage;
        int pity, fishCaught, tournamentWins, smithXp, anglerXp; double biggestFish;
        int dexClaimed; String title = "";
        final Map<String, double[]> dex = new HashMap<>();
        final Set<String> titlesSeen = new HashSet<>();
        int questsDone;
        final QuestProgress daily = new QuestProgress(), weekly = new QuestProgress();
    }
    record Power(int total, int offense, int defense, int enchants, int custom, int vanillaLevels, int customLevels) {}
    static final class Board implements InventoryHolder {
        Inventory inv; String cat = "power";
        public Inventory getInventory() { return inv; }
    }
    private static final String[][] CATS = {
            {"power", "Power Level", "NETHERITE_CHESTPLATE"}, {"dragon", "Dragon Kills", "DRAGON_HEAD"},
            {"damage", "Dragon Damage", "DIAMOND_SWORD"}, {"totems", "Totems Cleared", "CRYING_OBSIDIAN"},
            {"bosses", "Bosses Slain", "WITHER_SKELETON_SKULL"}};
    private static final Pattern ROMAN = Pattern.compile("^(.+?)\\s+(X|IX|IV|VIII|VII|VI|V|III|II|I)$");
    private YamlConfiguration fragData;
    static final class FragEditor implements InventoryHolder {
        Inventory inv; String type = "end";
        public Inventory getInventory() { return inv; }
    }
    static final class Encounter {
        Location totem; int wave; long started = System.currentTimeMillis();
        boolean boss; int players = 1; double power, scale = 1; Mob bossMob;
        String bossType = ""; int ticks, phase; boolean shielded;
        final List<Mob> adds = new ArrayList<>();
        net.kyori.adventure.bossbar.BossBar bar;
        final Set<Player> viewers = new HashSet<>();
        final List<Mob> mobs = new ArrayList<>();
    }
    private File lootFile;
    private YamlConfiguration lootData;
    private static final List<String> RARITIES = List.of("UNCOMMON", "RARE", "EPIC", "LEGENDARY");
    static final class Editor implements InventoryHolder {
        Inventory inv; String table = "items";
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
        seedWardenLoot();
        loadFragLoot();
        loadTotems();
        loadStats();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 20, 20);
    }

    @Override public void onDisable() { encounters.values().forEach(en -> en.mobs.forEach(Entity::remove)); clearCrystals(); new ArrayList<>(bossWardens).forEach(this::dropWardenBar); holos.values().forEach(id -> { Entity ent = Bukkit.getEntity(id); if (ent != null) ent.remove(); });
        clearHorde(); saveStats(); if (timeLeft > 0) resolve(); }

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
        {
            int t = 0;
            if (e.getDamager() instanceof Player pl && isWeapon(pl.getInventory().getItemInMainHand().getType())) t = tierOf(pl.getInventory().getItemInMainHand());
            else if (e.getDamager() instanceof Projectile pj) t = pj.getPersistentDataContainer().getOrDefault(nk("tier"), PersistentDataType.INTEGER, 0);
            if (t > 0 && getConfig().getBoolean("jobs.enabled", true))
                e.setDamage(e.getDamage() * (1 + t * getConfig().getDouble("tiers.damage-per-tier", 0.08)));
        }
        boolean storm = tagged(e.getDamager());
        if (storm && !(victim instanceof LivingEntity) ) { e.setCancelled(true); return; }
        if (storm && (victim instanceof EnderDragon || victim instanceof Warden) && !(e.getDamager() instanceof Projectile f && f.getShooter() instanceof Player)) {
            e.setCancelled(true);
            return;
        }
        if (storm && victim instanceof Player) e.setDamage(e.getDamage() * getConfig().getDouble("enrage.damage-multiplier", 1));
        if (victim instanceof Player target && e.getDamager().getPersistentDataContainer().has(new NamespacedKey(this, "horde"))) {
            effect(target, PotionEffectType.POISON, 5, 0);
            effect(target, PotionEffectType.BLINDNESS, 5, 0);
        }
        if (victim instanceof Player && e.getDamager() instanceof Warden ww && isBossWarden(ww))
            e.setDamage(e.getDamage() * getConfig().getDouble("warden.damage-multiplier") * Math.pow(
                    ww.getPersistentDataContainer().getOrDefault(new NamespacedKey(this, "wardenscale"), PersistentDataType.DOUBLE, 1.0),
                    getConfig().getDouble("scaling.damage-exponent")));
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
        } else if (victim instanceof Warden wd && isBossWarden(wd)) {
            Entity src = e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Entity s ? s : e.getDamager();
            e.setDamage(e.getDamage() * getConfig().getDouble("warden.damage-taken"));
            if (src instanceof Player p)
                damage.computeIfAbsent(wd.getUniqueId(), k -> new HashMap<>())
                      .merge(p.getUniqueId(), Math.min(e.getFinalDamage(), wd.getHealth()), Double::sum);
            double left = wd.getHealth() - e.getFinalDamage();
            if (left > 0 && left <= wd.getAttribute(Attribute.MAX_HEALTH).getValue() * getConfig().getDouble("warden.enrage-percent") / 100)
                enrageWarden(wd);
        }
    }

    // ---------- perch events ----------
    @EventHandler public void onPhase(EnderDragonChangePhaseEvent e) {
        if (e.getNewPhase() != EnderDragon.Phase.LAND_ON_PORTAL || System.currentTimeMillis() < nextEvent) return;
        if (ThreadLocalRandom.current().nextInt(100) >= getConfig().getInt("events.chance")) return;
        startRoll(e.getEntity());
    }

    private List<Player> fighters(LivingEntity d) {
        return damage.getOrDefault(d.getUniqueId(), Map.of()).keySet().stream().map(Bukkit::getPlayer)
                .filter(p -> p != null && !p.isDead() && p.getWorld().equals(d.getWorld())).toList();
    }

    private void startRoll(LivingEntity d) {
        if (fighters(d).isEmpty()) return;
        nextEvent = System.currentTimeMillis() + getConfig().getInt("events.cooldown-seconds") * 1000L;
        String[] names = {"WITHER CURSE", "ZOMBIE HORDE", "VOID GRAVITY", "LIGHTNING STORM", "HEAVY GRAVITY", "BOSS MENDING",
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

    private void runEvent(LivingEntity d, int pick) {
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
                players.forEach(p -> p.sendMessage(text("The boss heals itself!", NamedTextColor.RED)));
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

    private void spawnHorde(LivingEntity d) {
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
        rollLoot("items");
        meter.forEach(m -> give(m.getKey(), fragmentItem("dragon", getConfig().getInt("fragments.dragon-drop-amount"))));
        for (var m : meter) {
            Stats st = stat(m.getKey());
            st.name = name(m.getKey());
            st.dragonKills++;
            Player qPl = Bukkit.getPlayer(m.getKey());
            if (qPl != null) quest(qPl, "DRAGON", 1);
            st.damage += m.getValue();
        }
        statsDirty = true;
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
        saveLoot("items", list);
    }

    private static Map<String, Object> entry(ItemStack item, int chance, String rarity) {
        return new LinkedHashMap<>(Map.of("item", item, "chance", chance, "rarity", rarity));
    }

    private List<Map<String, Object>> lootList(String table) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<?, ?> m : lootData.getMapList(table))
            list.add(entry((ItemStack) m.get("item"), ((Number) m.get("chance")).intValue(), (String) m.get("rarity")));
        return list;
    }

    private void saveLoot(String table, List<Map<String, Object>> list) {
        lootData.set(table, list);
        try { lootData.save(lootFile); } catch (IOException ex) { getLogger().warning(ex.getMessage()); }
    }

    private void rollLoot(String tableName) {
        drops.clear();
        var table = lootList(tableName);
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

    // ---------- the Warden as a boss ----------
    private boolean isBossWarden(Warden w) {
        return w.getPersistentDataContainer().has(new NamespacedKey(this, "wardenboss"));
    }

    @EventHandler public void onWardenAdd(EntityAddToWorldEvent e) {
        if (!(e.getEntity() instanceof Warden w) || !getConfig().getBoolean("warden.boss", true)) return;
        getServer().getScheduler().runTask(this, () -> {
            if (!w.isValid()) return;
            NamespacedKey key = new NamespacedKey(this, "wardenboss");
            if (!w.getPersistentDataContainer().has(key)) buffWarden(w, key);
            bossWardens.add(w.getUniqueId());
        });
    }

    private void buffWarden(Warden w, NamespacedKey key) {
        double ref = getConfig().getDouble("scaling.reference-power");
        var near = w.getWorld().getNearbyPlayers(w.getLocation(), 64).stream().filter(p -> !p.isDead()).toList();
        double avg = near.stream().mapToInt(p -> power(p).total()).average().orElse(ref);
        double scale = Math.max(1, Math.min(getConfig().getDouble("scaling.max-scale"), avg / ref));
        double hp = Math.min(1024, getConfig().getDouble("warden.base-health") * Math.pow(scale, getConfig().getDouble("scaling.health-exponent"))
                * (1 + getConfig().getDouble("scaling.extra-player-health") * Math.max(0, near.size() - 1)));
        w.getAttribute(Attribute.MAX_HEALTH).setBaseValue(hp);
        w.setHealth(hp);
        w.customName(text("The Deep Warden [Power " + Math.round(scale * ref) + "]", NamedTextColor.DARK_AQUA));
        w.getPersistentDataContainer().set(key, PersistentDataType.BOOLEAN, true);
        w.getPersistentDataContainer().set(new NamespacedKey(this, "wardenscale"), PersistentDataType.DOUBLE, scale);
        for (Player p : near) {
            p.showTitle(Title.title(text("THE DEEP WARDEN AWAKENS", NamedTextColor.DARK_AQUA),
                    text("Threat " + Math.round(scale * ref) + "  |  Party power " + Math.round(avg), NamedTextColor.GRAY)));
            p.playSound(p.getLocation(), Sound.ENTITY_WARDEN_EMERGE, 1.5f, 1f);
        }
    }

    // ---------- warden enrage ----------
    private void enrageWarden(Warden w) {
        if (!enragedWardens.add(w.getUniqueId())) return;
        for (Player p : w.getWorld().getNearbyPlayers(w.getLocation(), 48)) {
            p.showTitle(Title.title(text("ENRAGED", NamedTextColor.DARK_RED), text("The Deep Warden is furious!", NamedTextColor.RED)));
            p.playSound(p.getLocation(), Sound.ENTITY_WARDEN_ROAR, 2f, 0.8f);
        }
        w.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, PotionEffect.INFINITE_DURATION, 0));
        int[] sec = {0};
        getServer().getScheduler().runTaskTimer(this, task -> {
            if (!w.isValid() || w.isDead()) { enragedWardens.remove(w.getUniqueId()); task.cancel(); return; }
            sec[0]++;
            if (sec[0] % Math.max(1, getConfig().getInt("enrage.meteor-interval-seconds")) == 0) meteorRain(w);
            if (sec[0] % Math.max(2, getConfig().getInt("warden.pulse-interval-seconds")) == 0) sonicPulse(w);
        }, 40, 20);
    }

    private void sonicPulse(Warden w) {
        double radius = getConfig().getDouble("warden.pulse-radius", 14);
        for (Player p : fighters(w))
            if (p.getLocation().distanceSquared(w.getLocation()) <= radius * radius)
                p.sendActionBar(text("The Warden gathers a sonic pulse - get away!", NamedTextColor.DARK_AQUA));
        w.getWorld().playSound(w.getLocation(), Sound.ENTITY_WARDEN_SONIC_CHARGE, 2f, 1f);
        getServer().getScheduler().runTaskLater(this, () -> {
            if (!w.isValid()) return;
            w.getWorld().playSound(w.getLocation(), Sound.ENTITY_WARDEN_SONIC_BOOM, 2f, 1f);
            w.getWorld().spawnParticle(Particle.SONIC_BOOM, w.getLocation().add(0, 1.5, 0), 1);
            for (Player p : fighters(w)) {
                if (p.getLocation().distanceSquared(w.getLocation()) > radius * radius) continue;
                p.damage(getConfig().getDouble("warden.pulse-damage", 4));
                var away = p.getLocation().toVector().subtract(w.getLocation().toVector()).setY(0);
                if (away.lengthSquared() > 0.01) p.setVelocity(away.normalize().multiply(1.2).setY(0.5));
                effect(p, PotionEffectType.DARKNESS, 4, 0);
            }
        }, 30L);
    }

    private void tickWardens() {
        for (UUID id : new ArrayList<>(bossWardens)) {
            if (!(Bukkit.getEntity(id) instanceof Warden w) || !w.isValid()) { dropWardenBar(id); continue; }
            double max = w.getAttribute(Attribute.MAX_HEALTH).getValue();
            float progress = (float) Math.max(0, Math.min(1, w.getHealth() / max));
            Component title = (w.customName() != null ? w.customName() : text("Warden", NamedTextColor.DARK_AQUA))
                    .append(text("  " + Math.round(w.getHealth()) + " / " + Math.round(max), NamedTextColor.WHITE));
            var color = progress > 0.5f ? net.kyori.adventure.bossbar.BossBar.Color.BLUE
                    : progress > 0.25f ? net.kyori.adventure.bossbar.BossBar.Color.YELLOW : net.kyori.adventure.bossbar.BossBar.Color.RED;
            var bar = wardenBars.computeIfAbsent(id, k ->
                    net.kyori.adventure.bossbar.BossBar.bossBar(title, progress, color, net.kyori.adventure.bossbar.BossBar.Overlay.NOTCHED_10));
            bar.name(title).progress(progress).color(color);
            var viewers = wardenViewers.computeIfAbsent(id, k -> new HashSet<>());
            var near = w.getWorld().getNearbyPlayers(w.getLocation(), 48);
            for (Player p : near) { p.showBossBar(bar); viewers.add(p); }
            viewers.removeIf(p -> {
                if (near.contains(p)) return false;
                p.hideBossBar(bar);
                return true;
            });
            if (!fighters(w).isEmpty()) {
                long now = System.currentTimeMillis();
                long gap = Math.max(10, getConfig().getInt("warden.event-interval-seconds")) * 1000L / (enragedWardens.contains(id) ? 2 : 1);
                long next = wardenNextEvent.computeIfAbsent(id, k -> now + gap);
                if (now >= next) { wardenNextEvent.put(id, now + gap); startRoll(w); }
            }
        }
    }

    private void dropWardenBar(UUID id) {
        bossWardens.remove(id);
        enragedWardens.remove(id);
        wardenNextEvent.remove(id);
        var bar = wardenBars.remove(id);
        var viewers = wardenViewers.remove(id);
        if (bar != null && viewers != null) viewers.forEach(p -> p.hideBossBar(bar));
    }

    @EventHandler public void onWardenDeath(EntityDeathEvent e) {
        if (!(e.getEntity() instanceof Warden w) || !isBossWarden(w)) return;
        dropWardenBar(w.getUniqueId());
        var hits = damage.remove(w.getUniqueId());
        if (hits == null || hits.isEmpty()) return;
        for (UUID id : hits.keySet()) {
            give(id, fragmentItem("end", getConfig().getInt("warden.fragments")));
            Player wq = Bukkit.getPlayer(id);
            if (wq != null) quest(wq, "WARDEN", 1);
            if (ThreadLocalRandom.current().nextInt(100) < getConfig().getInt("warden.dragon-fragment-chance"))
                give(id, fragmentItem("dragon", 1));
            Stats st = stat(id);
            st.name = name(id);
            st.bosses++;
        }
        statsDirty = true;
        startLootSession(hits, "warden", "WARDEN SLAIN", "The deep falls silent");
    }

    private void startLootSession(Map<UUID, Double> hits, String table, String title, String subtitle) {
        if (timeLeft > 0) resolve();
        meter = hits.entrySet().stream().sorted(Map.Entry.<UUID, Double>comparingByValue().reversed()).toList();
        rollLoot(table);
        timeLeft = drops.isEmpty() ? 0 : getConfig().getInt("roll-seconds");
        double total = meter.stream().mapToDouble(Map.Entry::getValue).sum();
        for (var entry : meter) {
            Player p = Bukkit.getPlayer(entry.getKey());
            if (p == null) continue;
            p.showTitle(Title.title(text(title, NamedTextColor.GOLD), text(subtitle, NamedTextColor.GRAY)));
            p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
            p.sendMessage(text("--- Damage Meter ---", NamedTextColor.GOLD));
            int rank = 1;
            for (var m : meter)
                p.sendMessage(text(rank++ + ". " + name(m.getKey()) + "  " + Math.round(m.getValue())
                        + " (" + Math.round(100 * m.getValue() / Math.max(1, total)) + "%)", NamedTextColor.YELLOW));
            if (timeLeft > 0) getServer().getScheduler().runTaskLater(this, () -> open(p), 60);
        }
    }

    // shrieker spam protection: one Warden per player per cooldown
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onWardenSpawn(CreatureSpawnEvent e) {
        if (!(e.getEntity() instanceof Warden)) return;
        var reason = e.getSpawnReason();
        if (reason == CreatureSpawnEvent.SpawnReason.COMMAND || reason == CreatureSpawnEvent.SpawnReason.CUSTOM
                || reason == CreatureSpawnEvent.SpawnReason.SPAWNER_EGG || reason == CreatureSpawnEvent.SpawnReason.EGG
                || reason == CreatureSpawnEvent.SpawnReason.DISPENSE_EGG) return;
        int cooldown = getConfig().getInt("warden.spawn-cooldown-seconds");
        Location at = e.getLocation();
        Player nearest = shriekOwner(at);
        if (nearest == null)
            nearest = at.getWorld().getNearbyPlayers(at, 64).stream()
                    .min(Comparator.comparingDouble(p -> p.getLocation().distanceSquared(at))).orElse(null);
        int total = getConfig().getInt("warden.warnings");
        if (total > 0 && nearest != null) {
            long[] w = warnings.get(nearest.getUniqueId());
            int have = w == null ? 0 : (int) w[0];
            if (have < total) { // the shrieker is not done warning this player yet
                if (getConfig().getBoolean("warden.log-spawns", true))
                    getLogger().info("Warden spawn, reason " + reason + ": held back, warning " + have + "/" + total);
                e.setCancelled(true);
                return;
            }
        }
        String key = nearest != null ? nearest.getUniqueId().toString() : "world:" + at.getWorld().getName();
        long now = System.currentTimeMillis(), ready = wardenReady.getOrDefault(key, 0L);
        boolean blocked = cooldown > 0 && now < ready;
        if (getConfig().getBoolean("warden.log-spawns", true))
            getLogger().info("Warden spawn, reason " + reason + " at " + at.getBlockX() + " " + at.getBlockY() + " " + at.getBlockZ()
                    + (blocked ? ": blocked by cooldown" : ": allowed"));
        if (blocked) {
            e.setCancelled(true);
            return;
        }
        wardenReady.put(key, now + cooldown * 1000L);
        if (nearest != null) warnings.remove(nearest.getUniqueId());
    }

    // ---------- shrieker warnings ----------
    @EventHandler public void onShriek(GenericGameEvent e) {
        int total = getConfig().getInt("warden.warnings");
        if (total <= 0 || !GameEvent.SHRIEK.equals(e.getEvent()) || !(e.getEntity() instanceof Player p)) return;
        Location at = e.getLocation();
        if (!(at.getBlock().getBlockData() instanceof SculkShrieker ss) || !ss.isCanSummon()) return;
        long cd = System.currentTimeMillis(), readyAt = wardenReady.getOrDefault(p.getUniqueId().toString(), 0L);
        if (getConfig().getInt("warden.spawn-cooldown-seconds") > 0 && cd < readyAt) {
            if (cd - cooldownNotice.getOrDefault(p.getUniqueId(), 0L) > 60000) { // one quiet note per minute at most
                cooldownNotice.put(p.getUniqueId(), cd);
                p.sendMessage(text("The sculk is quiet. The Warden is still recovering (" + ((readyAt - cd) / 60000 + 1) + " min).", NamedTextColor.GRAY));
            }
            return;
        }
        long now = System.currentTimeMillis();
        long[] w = warnings.computeIfAbsent(p.getUniqueId(), k -> new long[2]);
        if (now - w[1] > getConfig().getInt("warden.warning-reset-seconds") * 1000L) w[0] = 0;
        w[0] = Math.min(total, w[0] + 1);
        w[1] = now;
        shrieks.removeIf(sh -> now - sh.time() > 60000);
        shrieks.add(new Shriek(p.getUniqueId(), now, at));
        warn(p, at, (int) w[0], total);
    }

    private Player shriekOwner(Location at) {
        long now = System.currentTimeMillis();
        for (int i = shrieks.size() - 1; i >= 0; i--) {
            Shriek sh = shrieks.get(i);
            if (now - sh.time() < 60000 && at.getWorld().equals(sh.where().getWorld()) && sh.where().distanceSquared(at) < 24 * 24) {
                Player p = Bukkit.getPlayer(sh.player());
                if (p != null) return p;
            }
        }
        return null;
    }

    private void warn(Player p, Location at, int n, int total) {
        String[] lines = {"Something stirs beneath the sculk...", "The air grows heavy.", "Your strength begins to drain away.",
                "You can barely lift your weapon.", "IT HAS FOUND YOU."};
        double f = (double) n / total;
        boolean last = n >= total;
        NamedTextColor color = last ? NamedTextColor.DARK_RED : f > 0.6 ? NamedTextColor.RED : f > 0.3 ? NamedTextColor.GOLD : NamedTextColor.YELLOW;
        String line = lines[Math.max(0, Math.min(4, (int) Math.ceil(5.0 * n / total) - 1))];
        Component msg = Component.empty()
                .append(text("[Shrieker] ", color).decoration(TextDecoration.BOLD, true))
                .append(text("Warning " + n + "/" + total + " ", color))
                .append(text("(" + p.getName() + ") ", NamedTextColor.DARK_GRAY))
                .append(text(line, NamedTextColor.GRAY));
        Set<Player> area = new LinkedHashSet<>(at.getWorld().getNearbyPlayers(at, getConfig().getDouble("warden.warning-radius", 32)));
        area.add(p);
        int secs = 5 + 2 * n;
        for (Player q : area) {
            q.sendMessage(msg);
            q.playSound(q.getLocation(), Sound.ENTITY_WARDEN_HEARTBEAT, 1.5f, (float) (0.6 + 0.4 * f));
            if (!getConfig().getBoolean("warden.warning-effects", true)) continue;
            if (q.getGameMode() != GameMode.SURVIVAL && q.getGameMode() != GameMode.ADVENTURE) continue;
            effect(q, PotionEffectType.DARKNESS, 10, 0);
            if (n >= 2) effect(q, PotionEffectType.SLOWNESS, secs, last ? 1 : 0);
            if (n >= 3) effect(q, PotionEffectType.WEAKNESS, secs, 0);
            if (n >= 4) effect(q, PotionEffectType.MINING_FATIGUE, secs, 0);
        }
    }

    private void seedWardenLoot() {
        if (lootData.contains("warden")) return;
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(entry(seedItem(Material.ECHO_SHARD, "Echo of the Deep", "UNCOMMON", 4), 100, "UNCOMMON"));
        list.add(entry(seedItem(Material.SCULK_CATALYST, "Heart of the Sculk", "RARE", 2), 60, "RARE"));
        list.add(entry(seedItem(Material.ENCHANTED_GOLDEN_APPLE, "Deep Blessing", "EPIC", 1), 35, "EPIC"));
        list.add(entry(seedItem(Material.NETHERITE_UPGRADE_SMITHING_TEMPLATE, "Template of Silence", "LEGENDARY", 1), 20, "LEGENDARY"));
        saveLoot("warden", list);
    }

    private ItemStack seedItem(Material m, String name, String rarity, int amount) {
        ItemStack it = icon(m, text(name, color(rarity)), text(rarity, color(rarity)));
        it.setAmount(amount);
        return it;
    }

    // ---------- floating text above totems ----------
    private void tickHolograms() {
        if (!getConfig().getBoolean("totem.hologram", true)) return;
        for (String key : totems.keySet()) {
            String[] a = key.split(",");
            World w = Bukkit.getWorld(a[0]);
            if (w == null) continue;
            int x = Integer.parseInt(a[1]), y = Integer.parseInt(a[2]), z = Integer.parseInt(a[3]);
            if (!w.isChunkLoaded(x >> 4, z >> 4)) continue;
            Entity existing = holos.get(key) == null ? null : Bukkit.getEntity(holos.get(key));
            TextDisplay td = existing instanceof TextDisplay t && t.isValid() ? t : null;
            if (td == null) {
                td = w.spawn(new Location(w, x + 0.5, y + 2.7, z + 0.5), TextDisplay.class, d -> {
                    d.setPersistent(false); // recreated automatically, so it never duplicates
                    d.setBillboard(Display.Billboard.CENTER);
                    d.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
                    d.setShadowed(true);
                });
                holos.put(key, td.getUniqueId());
                holoText.remove(key);
            }
            Component label = holoLines(key);
            if (!label.equals(holoText.get(key))) { td.text(label); holoText.put(key, label); }
        }
    }

    private Component holoLines(String key) {
        boolean boss = bossTotems.contains(key);
        Component title = text(boss ? "BOSS TOTEM" : "Cursed Totem", boss ? NamedTextColor.GOLD : NamedTextColor.DARK_PURPLE)
                .decoration(TextDecoration.BOLD, true);
        Encounter en = encounters.get(key);
        long left = totems.get(key) - System.currentTimeMillis();
        Component status;
        if (en != null) status = text(boss ? "The boss is awake!" : "Wave " + en.wave + "/" + getConfig().getInt("totem.waves"), NamedTextColor.RED);
        else if (left > 0) status = text("Dormant: " + left / 60000 + "m " + left / 1000 % 60 + "s", NamedTextColor.GRAY);
        else status = text("Right-click to awaken", NamedTextColor.GREEN);
        return title.append(Component.newline()).append(status);
    }

    private void removeHolo(String key) {
        UUID id = holos.remove(key);
        holoText.remove(key);
        if (id != null) { Entity ent = Bukkit.getEntity(id); if (ent != null) ent.remove(); }
    }

    // ---------- power level ----------
    private static double attr(Player p, Attribute a, double def) {
        var i = p.getAttribute(a);
        return i == null ? def : i.getValue();
    }

    private Power power(Player p) {
        double dps = attr(p, Attribute.ATTACK_DAMAGE, 1) * attr(p, Attribute.ATTACK_SPEED, 4);
        double armor = attr(p, Attribute.ARMOR, 0), tough = attr(p, Attribute.ARMOR_TOUGHNESS, 0), hp = attr(p, Attribute.MAX_HEALTH, 20);
        int vanilla = 0, customLevels = 0;
        double customPts = 0;
        List<ItemStack> gear = new ArrayList<>(Arrays.asList(p.getInventory().getArmorContents()));
        gear.add(p.getInventory().getItemInMainHand());
        for (ItemStack it : gear) {
            if (it == null || it.getType().isAir()) continue;
            for (var en : it.getEnchantments().entrySet())
                if (!en.getKey().getKey().getKey().contains("curse")) vanilla += en.getValue();
            for (var ae : customEnchants(it).entrySet()) {
                customLevels += ae.getValue();
                customPts += ae.getValue() * getConfig().getDouble("power.ae-overrides." + ae.getKey(), getConfig().getDouble("power.ae-per-level"));
            }
        }
        int offense = (int) Math.round(dps * getConfig().getDouble("power.weight-damage") + tierOf(p.getInventory().getItemInMainHand()) * getConfig().getDouble("power.weight-tier", 20));
        int defense = (int) Math.round(armor * getConfig().getDouble("power.weight-armor") + tough * getConfig().getDouble("power.weight-toughness")
                + Math.max(0, hp - 20) * getConfig().getDouble("power.weight-health"));
        int ench = (int) Math.round(vanilla * getConfig().getDouble("power.weight-enchant-level"));
        int custom = (int) Math.round(customPts);
        return new Power(offense + defense + ench + custom, offense, defense, ench, custom, vanilla, customLevels);
    }

    // Advanced Enchantments: try its API by reflection, then fall back to reading the item lore
    private Map<String, Integer> customEnchants(ItemStack item) {
        Map<String, Integer> out = new HashMap<>();
        if (!Bukkit.getPluginManager().isPluginEnabled("AdvancedEnchantments")) return out;
        try {
            Class<?> api = Class.forName("net.advancedplugins.ae.api.AEAPI");
            Object r = api.getMethod("getEnchantmentsOnItem", ItemStack.class).invoke(null, item);
            if (r instanceof Map<?, ?> m) {
                m.forEach((k, v) -> out.put(String.valueOf(k).toLowerCase(), v instanceof Number n ? n.intValue() : 1));
                return out;
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            if (!warnedAE) { warnedAE = true; getLogger().warning("AdvancedEnchantments API not usable, reading item lore instead: " + ex); }
        }
        ItemMeta meta = item.getItemMeta();
        if (getConfig().getBoolean("power.lore-fallback") && meta != null && meta.hasLore())
            for (Component line : meta.lore()) {
                Matcher mt = ROMAN.matcher(PlainTextComponentSerializer.plainText().serialize(line).trim());
                if (mt.matches()) out.merge(mt.group(1).trim().toLowerCase(), roman(mt.group(2)), Integer::sum);
            }
        return out;
    }

    private static int roman(String r) {
        return switch (r) {
            case "I" -> 1; case "II" -> 2; case "III" -> 3; case "IV" -> 4; case "V" -> 5;
            case "VI" -> 6; case "VII" -> 7; case "VIII" -> 8; case "IX" -> 9; default -> 10;
        };
    }

    private void showPower(Player p) {
        Power pw = power(p);
        p.sendMessage(text("=== Your Power Level: " + pw.total() + " ===", NamedTextColor.GOLD));
        p.sendMessage(text("Offense (damage x attack speed): +" + pw.offense(), NamedTextColor.YELLOW));
        p.sendMessage(text("Defense (armor, toughness, health): +" + pw.defense(), NamedTextColor.YELLOW));
        p.sendMessage(text("Vanilla enchantments (" + pw.vanillaLevels() + " levels): +" + pw.enchants(), NamedTextColor.YELLOW));
        if (pw.customLevels() > 0 || Bukkit.getPluginManager().isPluginEnabled("AdvancedEnchantments"))
            p.sendMessage(text("Advanced Enchantments (" + pw.customLevels() + " levels): +" + pw.custom(), NamedTextColor.YELLOW));
        p.sendMessage(text("Totem bosses scale to the average power of nearby players.", NamedTextColor.GRAY));
    }

    private void setupEncounter(Encounter en, boolean boss) {
        en.boss = boss;
        var near = en.totem.getWorld().getNearbyPlayers(en.totem, 40).stream().filter(p -> !p.isDead()).toList();
        double ref = getConfig().getDouble("scaling.reference-power");
        en.players = Math.max(1, near.size());
        en.power = near.stream().mapToInt(p -> power(p).total()).average().orElse(ref);
        en.scale = Math.max(getConfig().getDouble("scaling.min-scale"), Math.min(getConfig().getDouble("scaling.max-scale"), en.power / ref));
    }

    private void tickStats() {
        statTick++;
        if (statTick % Math.max(5, getConfig().getInt("power.update-seconds")) == 0)
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) continue;
                Stats st = stat(p.getUniqueId());
                st.name = p.getName();
                int pw = power(p).total();
                if (pw > st.power) { st.power = pw; statsDirty = true; }
                checkTitles(p, st);
            }
        if (statTick % 60 == 0 && statsDirty) saveStats();
    }

    // ---------- stats and leaderboard ----------
    private Stats stat(UUID id) { return stats.computeIfAbsent(id, k -> new Stats()); }

    private void loadStats() {
        statsFile = new File(getDataFolder(), "stats.yml");
        YamlConfiguration y = YamlConfiguration.loadConfiguration(statsFile);
        for (String id : y.getKeys(false)) {
            ConfigurationSection sec = y.getConfigurationSection(id);
            if (sec == null) continue;
            Stats st = new Stats();
            st.name = sec.getString("name", "?");
            st.power = sec.getInt("power");
            st.dragonKills = sec.getInt("dragon");
            st.totems = sec.getInt("totems");
            st.bosses = sec.getInt("bosses");
            st.damage = sec.getDouble("damage");
            st.pity = sec.getInt("pity"); st.fishCaught = sec.getInt("caught"); st.tournamentWins = sec.getInt("wins");
            st.smithXp = sec.getInt("smith"); st.anglerXp = sec.getInt("angler"); st.biggestFish = sec.getDouble("biggest");
            st.questsDone = sec.getInt("qdone"); loadQ(st.daily, sec, "qd"); loadQ(st.weekly, sec, "qw");
            st.dexClaimed = sec.getInt("dexclaimed"); st.title = sec.getString("title", "");
            st.titlesSeen.addAll(sec.getStringList("seen"));
            ConfigurationSection dx = sec.getConfigurationSection("dex");
            if (dx != null) for (String k : dx.getKeys(false)) st.dex.put(k, new double[]{dx.getInt(k + ".count"), dx.getDouble(k + ".best")});
            stats.put(UUID.fromString(id), st);
        }
    }

    private void saveStats() {
        YamlConfiguration y = new YamlConfiguration();
        stats.forEach((id, st) -> {
            String b = id + ".";
            y.set(b + "name", st.name); y.set(b + "power", st.power); y.set(b + "dragon", st.dragonKills);
            y.set(b + "totems", st.totems); y.set(b + "bosses", st.bosses); y.set(b + "damage", st.damage);
            y.set(b + "pity", st.pity); y.set(b + "caught", st.fishCaught); y.set(b + "wins", st.tournamentWins);
            y.set(b + "smith", st.smithXp); y.set(b + "angler", st.anglerXp); y.set(b + "biggest", st.biggestFish);
            y.set(b + "qdone", st.questsDone); saveQ(y, b + "qd", st.daily); saveQ(y, b + "qw", st.weekly);
            y.set(b + "dexclaimed", st.dexClaimed); y.set(b + "title", st.title); y.set(b + "seen", new ArrayList<>(st.titlesSeen));
            st.dex.forEach((k, v) -> { y.set(b + "dex." + k + ".count", (int) v[0]); y.set(b + "dex." + k + ".best", v[1]); });
        });
        try { y.save(statsFile); } catch (IOException ex) { getLogger().warning(ex.getMessage()); }
        statsDirty = false;
    }

    private static double value(Stats st, String cat) {
        return switch (cat) {
            case "power" -> st.power; case "dragon" -> st.dragonKills; case "damage" -> st.damage;
            case "totems" -> st.totems; case "fish" -> st.biggestFish; case "caught" -> st.fishCaught; case "wins" -> st.tournamentWins; case "dex" -> st.dex.size(); case "quests" -> st.questsDone; default -> st.bosses;
        };
    }

    private void openBoard(Player p, String cat) {
        Board b = new Board();
        b.cat = cats().stream().anyMatch(c -> c[0].equals(cat)) ? cat : "power";
        b.inv = Bukkit.createInventory(b, 54, text("Wyrmfall Leaderboard", NamedTextColor.GOLD));
        drawBoard(b, p);
        p.openInventory(b.inv);
    }

    private void drawBoard(Board b, Player viewer) {
        Inventory inv = b.inv;
        inv.clear();
        var cl = cats();
        for (int i = 0; i < cl.size(); i++) {
            boolean on = cl.get(i)[0].equals(b.cat);
            inv.setItem(1 + i, icon(Material.valueOf(cl.get(i)[2]), text(cl.get(i)[1] + (on ? " (selected)" : ""), on ? NamedTextColor.GOLD : NamedTextColor.WHITE),
                    text("Click to view", NamedTextColor.GRAY)));
        }
        var rows = stats.entrySet().stream().filter(e -> value(e.getValue(), b.cat) > 0)
                .sorted((x, y) -> Double.compare(value(y.getValue(), b.cat), value(x.getValue(), b.cat))).toList();
        int[] slots = {11, 12, 13, 14, 15, 20, 21, 22, 23, 24};
        int rank = -1;
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).getKey().equals(viewer.getUniqueId())) rank = i + 1;
        for (int i = 0; i < Math.min(10, rows.size()); i++) {
            var e = rows.get(i);
            ItemStack head = icon(Material.PLAYER_HEAD, text("#" + (i + 1) + " " + e.getValue().name, i == 0 ? NamedTextColor.GOLD : NamedTextColor.YELLOW),
                    text(fmt(b.cat, value(e.getValue(), b.cat)), NamedTextColor.GRAY));
            SkullMeta sm = (SkullMeta) head.getItemMeta();
            sm.setOwningPlayer(Bukkit.getOfflinePlayer(e.getKey()));
            head.setItemMeta(sm);
            inv.setItem(slots[i], head);
        }
        Stats mine = stats.getOrDefault(viewer.getUniqueId(), new Stats());
        inv.setItem(49, icon(Material.COMPASS, text(rank > 0 ? "Your rank: #" + rank : "You are not ranked yet", NamedTextColor.AQUA),
                text("Your value: " + fmt(b.cat, value(mine, b.cat)), NamedTextColor.GRAY)));
    }

    @EventHandler public void onBoardClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Board b)) return;
        e.setCancelled(true);
        var cl = cats();
        int i = e.getRawSlot() - 1;
        if (i >= 0 && i < cl.size() && e.getWhoClicked() instanceof Player p) { b.cat = cl.get(i)[0]; drawBoard(b, p); }
    }

    private void finishEncounter(Encounter en, List<Player> near) {
        hideBar(en);
        for (Player n : near) {
            Stats st = stat(n.getUniqueId());
            st.name = n.getName();
            if (en.boss) st.bosses++; else st.totems++;
            quest(n, en.boss ? "BOSS_TOTEM" : "TOTEM_CLEAR", 1);
        }
        statsDirty = true;
    }

    private void updateBar(Encounter en, List<Player> near) {
        if (en.bossMob == null) return;
        double max = en.bossMob.getAttribute(Attribute.MAX_HEALTH).getValue();
        double hp = en.bossMob.isValid() ? en.bossMob.getHealth() : 0;
        float progress = (float) Math.max(0, Math.min(1, hp / max));
        Component base = en.bossMob.customName() != null ? en.bossMob.customName() : text("Boss", NamedTextColor.GOLD);
        Component title = base.append(text("  " + Math.round(hp) + " / " + Math.round(max), NamedTextColor.WHITE));
        var color = progress > 0.5f ? net.kyori.adventure.bossbar.BossBar.Color.PURPLE
                : progress > 0.25f ? net.kyori.adventure.bossbar.BossBar.Color.YELLOW : net.kyori.adventure.bossbar.BossBar.Color.RED;
        if (en.bar == null)
            en.bar = net.kyori.adventure.bossbar.BossBar.bossBar(title, progress, color, net.kyori.adventure.bossbar.BossBar.Overlay.NOTCHED_10);
        en.bar.name(title).progress(progress).color(color);
        for (Player p : near) { p.showBossBar(en.bar); en.viewers.add(p); }
        en.viewers.removeIf(p -> {
            if (near.contains(p)) return false;
            p.hideBossBar(en.bar);
            return true;
        });
    }

    private void hideBar(Encounter en) {
        if (en.bar != null) en.viewers.forEach(p -> p.hideBossBar(en.bar));
        en.viewers.clear();
    }

    // ---------- boss totems in vanilla structures ----------
    @EventHandler public void onChunkStructures(ChunkLoadEvent e) {
        if (!getConfig().getBoolean("boss-totem.enabled")) return;
        if (!getConfig().getBoolean("boss-totem.include-existing") && !e.isNewChunk()) return;
        ConfigurationSection chances = getConfig().getConfigurationSection("boss-totem.structures");
        if (chances == null) return;
        Chunk chunk = e.getChunk();
        NamespacedKey flag = new NamespacedKey(this, "scanned");
        if (chunk.getPersistentDataContainer().has(flag)) return;
        chunk.getPersistentDataContainer().set(flag, PersistentDataType.BOOLEAN, true);
        World w = e.getWorld();
        for (GeneratedStructure gs : chunk.getStructures()) {
            String id = gs.getStructure().getKey().toString();
            if (!chances.contains(id)) continue;
            BoundingBox box = gs.getBoundingBox();
            String sk = id + "@" + box.getMinX() + "," + box.getMinY() + "," + box.getMinZ();
            if (seenStructures.contains(sk)) continue;
            // the chance is rolled once per structure; placement is retried in every chunk of it until a spot is found
            if (!rolled.computeIfAbsent(sk, k -> ThreadLocalRandom.current().nextDouble(100) < chances.getDouble(id))) continue;
            getServer().getScheduler().runTask(this, () -> placeBossTotem(w, chunk, gs, sk));
        }
    }

    private static double totemDistance(Player p, String key) {
        String[] a = key.split(",");
        return Math.hypot(p.getX() - Integer.parseInt(a[1]), p.getZ() - Integer.parseInt(a[3]));
    }

    private boolean nearBoss(World w, double x, double z, int dist) {
        for (String k : bossTotems) {
            String[] part = k.split(",");
            if (part[0].equals(w.getName()) && Math.hypot(x - Integer.parseInt(part[1]), z - Integer.parseInt(part[3])) < dist) return true;
        }
        return false;
    }

    private void placeBossTotem(World w, Chunk chunk, GeneratedStructure gs, String sk) {
        if (seenStructures.contains(sk)) return;
        BoundingBox whole = gs.getBoundingBox();
        if (nearBoss(w, whole.getCenterX(), whole.getCenterZ(), getConfig().getInt("boss-totem.min-distance"))) { seenStructures.add(sk); return; }
        int cx0 = chunk.getX() * 16, cz0 = chunk.getZ() * 16;
        List<BoundingBox> boxes = new ArrayList<>();
        for (var pc : gs.getPieces()) {
            BoundingBox b = pc.getBoundingBox();
            if (b.getMaxX() > cx0 && b.getMinX() < cx0 + 16 && b.getMaxZ() > cz0 && b.getMinZ() < cz0 + 16) boxes.add(b);
        }
        Collections.shuffle(boxes);
        for (BoundingBox box : boxes.subList(0, Math.min(20, boxes.size()))) {
            Location spot = findSpot(w, box, cx0, cz0);
            if (spot == null) continue;
            buildBossTotem(w, spot.getBlockX(), spot.getBlockY(), spot.getBlockZ());
            seenStructures.add(sk);
            getLogger().info("Boss totem placed in " + gs.getStructure().getKey() + " at " + spot.getBlockX() + " " + spot.getBlockY() + " " + spot.getBlockZ());
            return;
        }
    }

    // a solid floor with open space above and around it, inside the box and inside this chunk
    private Location findSpot(World w, BoundingBox box, int cx0, int cz0) {
        int x0 = (int) Math.max(box.getMinX(), cx0 + 1), x1 = (int) Math.min(box.getMaxX() - 1, cx0 + 14);
        int z0 = (int) Math.max(box.getMinZ(), cz0 + 1), z1 = (int) Math.min(box.getMaxZ() - 1, cz0 + 14);
        if (x1 < x0 || z1 < z0) return null;
        int y0 = Math.max(w.getMinHeight() + 1, (int) box.getMinY()), y1 = Math.min(w.getMaxHeight() - 4, (int) box.getMaxY());
        var random = ThreadLocalRandom.current();
        for (int t = 0; t < 60; t++) {
            int x = random.nextInt(x0, x1 + 1), z = random.nextInt(z0, z1 + 1);
            for (int y = y0; y <= y1; y++)
                if (w.getBlockAt(x, y - 1, z).getType().isSolid() && openAbove(w, x, y, z)) return new Location(w, x, y, z);
        }
        return null;
    }

    private boolean openAbove(World w, int x, int y, int z) {
        for (int dy = 0; dy <= 2; dy++) if (!free(w.getBlockAt(x, y + dy, z))) return false;
        for (int dy = 0; dy <= 1; dy++)
            for (int[] o : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}})
                if (!free(w.getBlockAt(x + o[0], y + dy, z + o[1]))) return false;
        return true;
    }

    private static boolean free(Block b) { return b.isPassable() && !b.isLiquid(); }

    private void buildBossTotem(World w, int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) {
                Block f = w.getBlockAt(x + dx, y - 1, z + dz);
                if (dx == 0 && dz == 0) f.setType(Material.CHISELED_POLISHED_BLACKSTONE, false);
                else if (f.getType().isSolid()) f.setType(Material.POLISHED_BLACKSTONE_BRICKS, false);
            }
        w.getBlockAt(x, y, z).setType(Material.GILDED_BLACKSTONE, false);
        w.getBlockAt(x, y + 1, z).setType(Material.SOUL_LANTERN, false);
        String key = w.getName() + "," + x + "," + y + "," + z;
        totems.put(key, 0L);
        bossTotems.add(key);
        saveTotems();
    }

    private Location spawnSpot(Location totem) {
        World w = totem.getWorld();
        var random = ThreadLocalRandom.current();
        int tx = totem.getBlockX(), ty = totem.getBlockY(), tz = totem.getBlockZ();
        for (int t = 0; t < 25; t++) {
            double a = random.nextDouble(2 * Math.PI), r = 3 + random.nextDouble(5);
            int x = tx + (int) Math.round(r * Math.cos(a)), z = tz + (int) Math.round(r * Math.sin(a));
            for (int dy : new int[]{0, 1, -1, 2, -2, 3, -3}) {
                int y = ty + dy;
                if (w.getBlockAt(x, y - 1, z).getType().isSolid() && w.getBlockAt(x, y, z).isPassable() && w.getBlockAt(x, y + 1, z).isPassable())
                    return new Location(w, x + 0.5, y, z + 0.5);
            }
        }
        return totem.clone().add(0, 2, 0);
    }

    // ---------- boss totem bosses and their mechanics ----------
    private List<Player> around(Entity e, double r) {
        return new ArrayList<>(e.getWorld().getNearbyPlayers(e.getLocation(), r).stream()
                .filter(p -> !p.isDead() && (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE)).toList());
    }

    private static void ring(Location c, double r, Particle type) {
        for (int i = 0; i < 24; i++) {
            double a = 2 * Math.PI * i / 24;
            c.getWorld().spawnParticle(type, c.getX() + r * Math.cos(a), c.getY() + 0.2, c.getZ() + r * Math.sin(a), 1, 0, 0, 0, 0);
        }
    }

    private void bossMechanic(Encounter en) {
        Mob b = en.bossMob;
        en.ticks++;
        double dmg = getConfig().getDouble("boss-totem.mechanic-damage", 6) * Math.sqrt(en.scale);
        switch (en.bossType) {
            case "tyrant" -> { if (en.ticks % 8 == 0) slam(b, dmg); }
            case "caller" -> { if (en.ticks % 10 == 0) lightningBarrage(b, dmg); }
            case "reaper" -> { if (en.ticks % 6 == 0) soulDrain(b); }
            case "rampager" -> { if (en.ticks % 9 == 0) stampede(b); }
            case "king" -> shieldPhase(en);
            default -> { }
        }
    }

    private void slam(Mob b, double dmg) {
        Location c = b.getLocation().clone();
        b.getWorld().playSound(c, Sound.ENTITY_RAVAGER_ROAR, 1.5f, 0.7f);
        int[] t = {0};
        getServer().getScheduler().runTaskTimer(this, task -> {
            ring(c, 5, Particle.FLAME);
            if (++t[0] < 6) return;
            task.cancel();
            c.getWorld().playSound(c, Sound.ENTITY_GENERIC_EXPLODE, 1.5f, 0.8f);
            c.getWorld().spawnParticle(Particle.EXPLOSION, c, 6, 2, 0.2, 2);
            for (Player p : c.getWorld().getNearbyPlayers(c, 5)) {
                p.damage(dmg);
                p.setVelocity(new org.bukkit.util.Vector(0, 0.7, 0));
            }
        }, 0, 5);
    }

    private void lightningBarrage(Mob b, double dmg) {
        var random = ThreadLocalRandom.current();
        List<Player> targets = around(b, 30);
        Collections.shuffle(targets);
        for (Player t : targets.subList(0, Math.min(5, targets.size()))) {
            Location spot = t.getLocation().add(random.nextDouble(-2, 2), 0, random.nextDouble(-2, 2));
            int[] n = {0};
            getServer().getScheduler().runTaskTimer(this, task -> {
                ring(spot, 2.5, Particle.ELECTRIC_SPARK);
                if (++n[0] < 8) return;
                task.cancel();
                spot.getWorld().strikeLightningEffect(spot);
                for (Player p : spot.getWorld().getNearbyPlayers(spot, 2.5)) p.damage(dmg);
            }, 0, 5);
        }
    }

    private void soulDrain(Mob b) {
        int hit = 0;
        for (Player p : around(b, 7)) { effect(p, PotionEffectType.WITHER, 4, 0); hit++; }
        b.getWorld().spawnParticle(Particle.SOUL, b.getLocation().add(0, 1, 0), 40, 3, 0.5, 3, 0.02);
        b.getWorld().playSound(b.getLocation(), Sound.ENTITY_WITHER_AMBIENT, 1f, 0.7f);
        if (hit > 0) {
            double max = b.getAttribute(Attribute.MAX_HEALTH).getValue();
            b.setHealth(Math.min(max, b.getHealth() + max * 0.02 * hit));
        }
    }

    private void stampede(Mob b) {
        List<Player> targets = around(b, 30);
        if (targets.isEmpty()) return;
        Player t = targets.get(ThreadLocalRandom.current().nextInt(targets.size()));
        b.getWorld().playSound(b.getLocation(), Sound.ENTITY_RAVAGER_ROAR, 1.5f, 0.8f);
        t.sendActionBar(text("The Rampager charges at you!", NamedTextColor.RED));
        getServer().getScheduler().runTaskLater(this, () -> {
            if (!b.isValid() || !t.isOnline()) return;
            var dir = t.getLocation().toVector().subtract(b.getLocation().toVector()).setY(0);
            if (dir.lengthSquared() < 0.01) return;
            b.setVelocity(dir.normalize().multiply(1.6).setY(0.45));
        }, 20L);
    }

    private void shieldPhase(Encounter en) {
        Mob b = en.bossMob;
        if (en.shielded) {
            en.adds.removeIf(m -> !m.isValid());
            if (en.adds.isEmpty()) {
                en.shielded = false;
                b.setInvulnerable(false);
                around(b, 40).forEach(p -> p.sendMessage(text("The shield shatters! Strike now!", NamedTextColor.GREEN)));
            }
            return;
        }
        double frac = b.getHealth() / b.getAttribute(Attribute.MAX_HEALTH).getValue();
        double[] thresholds = {0.66, 0.33};
        if (en.phase < thresholds.length && frac <= thresholds[en.phase]) {
            en.phase++;
            en.shielded = true;
            b.setInvulnerable(true);
            int n = getConfig().getInt("boss-totem.shield-adds", 5) + 2 * (en.players - 1);
            for (int i = 0; i < n; i++) {
                Mob m = spawnAdd(en);
                if (m != null) en.adds.add(m);
            }
            around(b, 40).forEach(p -> p.sendMessage(text("The Hollow King raises a shield! Slay its thralls to break it.", NamedTextColor.RED)));
        }
    }

    private Mob spawnAdd(Encounter en) {
        World w = en.totem.getWorld();
        EntityType[] pool = {EntityType.ZOMBIE, EntityType.SKELETON, EntityType.HUSK, EntityType.STRAY, EntityType.SPIDER};
        if (!(w.spawnEntity(spawnSpot(en.totem), pool[ThreadLocalRandom.current().nextInt(pool.length)]) instanceof Mob mob)) return null;
        var hp = mob.getAttribute(Attribute.MAX_HEALTH);
        hp.setBaseValue(Math.min(1024, hp.getBaseValue() * getConfig().getDouble("totem.health-multiplier") * Math.sqrt(en.scale)));
        mob.setHealth(hp.getValue());
        mob.customName(text("Warden's thrall", NamedTextColor.RED));
        tagMob(mob);
        en.mobs.add(mob);
        return mob;
    }

    private void tagMob(Mob mob) {
        mob.setRemoveWhenFarAway(false);
        if (getConfig().getBoolean("totem.glow", true)) mob.setGlowing(true);
        mob.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, PotionEffect.INFINITE_DURATION, 0));
        mob.getPersistentDataContainer().set(new NamespacedKey(this, "totemmob"), PersistentDataType.BOOLEAN, true);
    }

    private void spawnBoss(Encounter en) {
        World w = en.totem.getWorld();
        var random = ThreadLocalRandom.current();
        double ref = getConfig().getDouble("scaling.reference-power");
        String[][] defs = {
                {"tyrant", "VINDICATOR", "Ruin Tyrant", "Watch the glowing circles on the ground. It slams them!"},
                {"caller", "EVOKER", "Storm Caller", "Lightning follows you. Keep moving when the sparks appear!"},
                {"reaper", "WITHER_SKELETON", "Soul Reaper", "Stay away from it. Its aura withers you and heals it!"},
                {"rampager", "RAVAGER", "Rampager", "It roars before it charges. Step aside!"},
                {"king", "HUSK", "Hollow King", "At low health it raises a shield. Slay its thralls to break it!"}};
        String[] def = defs[random.nextInt(defs.length)];
        en.bossType = def[0];
        if (w.spawnEntity(spawnSpot(en.totem), EntityType.valueOf(def[1])) instanceof Mob mob) {
            double hp = Math.min(1024, getConfig().getDouble("boss-totem.base-health") * Math.pow(en.scale, getConfig().getDouble("scaling.health-exponent"))
                    * (1 + getConfig().getDouble("scaling.extra-player-health") * (en.players - 1)));
            mob.getAttribute(Attribute.MAX_HEALTH).setBaseValue(hp);
            mob.setHealth(hp);
            var dmg = mob.getAttribute(Attribute.ATTACK_DAMAGE);
            if (dmg != null) dmg.setBaseValue(dmg.getBaseValue() * Math.pow(en.scale, getConfig().getDouble("scaling.damage-exponent")));
            mob.customName(text(def[2] + " [Power " + Math.round(en.scale * ref) + "]", NamedTextColor.GOLD));
            for (Player n : w.getNearbyPlayers(en.totem, 40)) n.sendMessage(text("[" + def[2] + "] ", NamedTextColor.GOLD).append(text(def[3], NamedTextColor.GRAY)));
            mob.setCustomNameVisible(true);
            mob.setGlowing(true);
            tagMob(mob);
            mob.getPersistentDataContainer().set(new NamespacedKey(this, "structureboss"), PersistentDataType.BOOLEAN, true);
            mob.getPersistentDataContainer().set(new NamespacedKey(this, "bosstype"), PersistentDataType.STRING, def[0]);
            en.mobs.add(mob);
            en.bossMob = mob;
        }
        int adds = getConfig().getInt("boss-totem.adds-base") + getConfig().getInt("boss-totem.adds-per-player") * (en.players - 1);
        EntityType[] pool = {EntityType.ZOMBIE, EntityType.SKELETON, EntityType.HUSK, EntityType.STRAY, EntityType.SPIDER};
        for (int i = 0; i < adds; i++)
            if (w.spawnEntity(spawnSpot(en.totem), pool[random.nextInt(pool.length)]) instanceof Mob mob) {
                var hp = mob.getAttribute(Attribute.MAX_HEALTH);
                hp.setBaseValue(Math.min(1024, hp.getBaseValue() * getConfig().getDouble("totem.health-multiplier") * Math.sqrt(en.scale)));
                mob.setHealth(hp.getValue());
                mob.customName(text("Warden's thrall", NamedTextColor.RED));
                tagMob(mob);
                en.mobs.add(mob);
            }
    }

    // ---------- jobs and weapon tiers ----------
    private NamespacedKey nk(String k) { return new NamespacedKey(this, k); }

    private static boolean isWeapon(Material m) {
        String n = m.name();
        return n.endsWith("_SWORD") || n.endsWith("_AXE") || n.endsWith("_SPEAR") || n.equals("BOW") || n.equals("CROSSBOW") || n.equals("TRIDENT") || n.equals("MACE");
    }

    private int tierOf(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return 0;
        return item.getItemMeta().getPersistentDataContainer().getOrDefault(nk("tier"), PersistentDataType.INTEGER, 0);
    }

    private int jobLevel(int xp) { return Math.min(getConfig().getInt("jobs.max-level", 50), (int) Math.sqrt(xp / 25.0)); }

    private void gainXp(Player p, Stats st, String job, int amount) {
        boolean smith = job.equals("smith");
        int before = jobLevel(smith ? st.smithXp : st.anglerXp);
        if (smith) st.smithXp += amount; else st.anglerXp += amount;
        int after = jobLevel(smith ? st.smithXp : st.anglerXp);
        statsDirty = true;
        if (after > before) {
            p.sendMessage(text((smith ? "Blacksmith" : "Angler") + " level " + after + "!", NamedTextColor.GOLD));
            p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1.2f);
        }
    }

    private double forgeChance(int level) {
        return Math.min(95, getConfig().getDouble("jobs.blacksmith.base-chance", 5) + getConfig().getDouble("jobs.blacksmith.per-level", 1.0) * level);
    }

    private int rollTier(int smithLevel) {
        double chance = forgeChance(smithLevel);
        int tier = 0;
        var random = ThreadLocalRandom.current();
        while (tier < 4 && random.nextDouble(100) < chance) { tier++; chance /= 2; }
        return tier;
    }

    private ItemStack applyTier(ItemStack item, int tier, Component baseName) {
        if (tier <= 0 && baseName == null) return item;
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(nk("tier"), PersistentDataType.INTEGER, tier);
        NamedTextColor c = TIER_COLORS[tier];
        Component base = baseName != null ? baseName : Component.translatable(item.getType().translationKey());
        meta.itemName((tier > 0 ? Component.text(TIERS[tier] + " ", c) : Component.empty()).append(base.colorIfAbsent(c)));
        if (tier > 0) {
            List<Component> lore = new ArrayList<>(meta.hasLore() ? meta.lore() : List.of());
            lore.add(0, text("Tier: " + TIERS[tier] + " (+" + Math.round(tier * getConfig().getDouble("tiers.damage-per-tier", 0.08) * 100) + "% damage)", c));
            meta.lore(lore);
        }
        if (tier >= 3) meta.setEnchantmentGlintOverride(true);
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler public void onCraft(CraftItemEvent e) {
        if (!getConfig().getBoolean("jobs.enabled", true) || !(e.getWhoClicked() instanceof Player p)) return;
        ItemStack result = e.getCurrentItem();
        if (result == null || !isWeapon(result.getType())) return;
        Stats st = stat(p.getUniqueId());
        st.name = p.getName();
        if (e.isShiftClick()) { shiftCraft(e, p, st, result); return; }
        int tier = rollTier(jobLevel(st.smithXp));
        if (tier > 0) {
            ItemStack forged = applyTier(result.clone(), tier, null);
            e.setCurrentItem(forged);
            p.sendMessage(text("Your skill as a blacksmith forged a ", NamedTextColor.YELLOW).append(forged.effectiveName()).append(text("!", NamedTextColor.YELLOW)));
            p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_USE, 1f, 1.4f);
        }
        gainXp(p, st, "smith", getConfig().getInt("jobs.blacksmith.xp-per-craft", 5) * (1 + tier));
        quest(p, "CRAFT", 1);
        if (tier > 0) quest(p, "FORGE", 1);
    }

    // Shift-click fires one craft event for the whole stack, so craft each weapon here and roll a tier for every one
    private void shiftCraft(CraftItemEvent e, Player p, Stats st, ItemStack result) {
        e.setCancelled(true);
        CraftingInventory inv = e.getInventory();
        ItemStack[] matrix = inv.getMatrix();
        boolean[] used = new boolean[matrix.length];
        for (int i = 0; i < matrix.length; i++) used[i] = matrix[i] != null && !matrix[i].getType().isAir();
        List<Component> forged = new ArrayList<>();
        int crafted = 0;
        while (crafted < 64 && p.getInventory().firstEmpty() != -1) {
            boolean ready = true;
            for (int i = 0; i < matrix.length; i++) if (used[i] && (matrix[i] == null || matrix[i].getType().isAir())) ready = false;
            if (!ready) break;
            for (int i = 0; i < matrix.length; i++) {
                if (!used[i]) continue;
                if (matrix[i].getAmount() <= 1) matrix[i] = null;
                else matrix[i].setAmount(matrix[i].getAmount() - 1);
            }
            int tier = rollTier(jobLevel(st.smithXp));
            ItemStack item = result.clone();
            item.setAmount(1);
            if (tier > 0) { item = applyTier(item, tier, null); forged.add(item.effectiveName()); }
            p.getInventory().addItem(item);
            gainXp(p, st, "smith", getConfig().getInt("jobs.blacksmith.xp-per-craft", 5) * (1 + tier));
            quest(p, "CRAFT", 1);
            if (tier > 0) quest(p, "FORGE", 1);
            crafted++;
        }
        inv.setMatrix(matrix);
        p.updateInventory();
        if (crafted == 0) { p.sendMessage(text("There is no room in your inventory.", NamedTextColor.RED)); return; }
        if (!forged.isEmpty()) {
            Component msg = text("Your skill as a blacksmith forged: ", NamedTextColor.YELLOW);
            for (int i = 0; i < forged.size(); i++) msg = msg.append(forged.get(i)).append(text(i < forged.size() - 1 ? ", " : "", NamedTextColor.YELLOW));
            p.sendMessage(msg);
            p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_USE, 1f, 1.4f);
        }
    }

    @EventHandler public void onShoot(EntityShootBowEvent e) {
        int t = tierOf(e.getBow());
        if (t > 0) e.getProjectile().getPersistentDataContainer().set(nk("tier"), PersistentDataType.INTEGER, t);
    }

    private void openJobs(Player p) {
        JobMenu m = new JobMenu();
        m.inv = Bukkit.createInventory(m, 27, text("Jobs", NamedTextColor.GOLD));
        Stats st = stat(p.getUniqueId());
        boolean fishing = getConfig().getBoolean("fishing.enabled", true);
        int bl = jobLevel(st.smithXp);
        m.inv.setItem(fishing ? 11 : 13, icon(Material.ANVIL, text("Blacksmith  Lv " + bl, NamedTextColor.GOLD),
                text("XP: " + st.smithXp + " / " + 25 * (bl + 1) * (bl + 1), NamedTextColor.GRAY),
                text("Crafting a weapon: " + String.format("%.1f", forgeChance(bl)) + "% chance of a higher tier", NamedTextColor.YELLOW),
                text("Fine, Superior, Masterwork, Legendary", NamedTextColor.DARK_GRAY)));
        if (fishing) {
            int al = jobLevel(st.anglerXp);
            m.inv.setItem(15, icon(Material.FISHING_ROD, text("Angler  Lv " + al, NamedTextColor.AQUA),
                    text("XP: " + st.anglerXp + " / " + 25 * (al + 1) * (al + 1), NamedTextColor.GRAY),
                    text("Fish size bonus: +" + String.format("%.1f", 1.2 * al) + "%", NamedTextColor.YELLOW),
                    text("Reeling zone: " + Math.min(5, 3 + al / Math.max(1, getConfig().getInt("fishing.zone-bonus-levels", 15))) + " slots", NamedTextColor.YELLOW)));
        }
        p.openInventory(m.inv);
    }

    @EventHandler public void onJobClick(InventoryClickEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof JobMenu) e.setCancelled(true);
    }

    // ---------- boss loot, bad-luck protection and Advanced Enchantments ----------
    private void enchant(ItemStack item, String name, int level) {
        var en = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT).get(NamespacedKey.minecraft(name));
        if (en != null) item.addUnsafeEnchantment(en, level);
    }

    private ItemStack applyAE(ItemStack item, String enchant, int level) {
        if (!Bukkit.getPluginManager().isPluginEnabled("AdvancedEnchantments")) return item;
        try {
            Class<?> api = Class.forName("net.advancedplugins.ae.api.AEAPI");
            Object r = api.getMethod("applyEnchant", String.class, int.class, ItemStack.class).invoke(null, enchant, level, item);
            return r instanceof ItemStack out ? out : item;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            if (!warnedApply) { warnedApply = true; getLogger().warning("Could not apply the Advanced Enchantments enchant '" + enchant + "': " + ex); }
            return item;
        }
    }

    private void bossLoot(Entity boss) {
        String type = boss.getPersistentDataContainer().get(nk("bosstype"), PersistentDataType.STRING);
        List<String> mats = type == null ? List.of() : getConfig().getStringList("boss-loot.items." + type);
        if (mats.isEmpty()) return;
        var random = ThreadLocalRandom.current();
        List<Integer> weights = getConfig().getIntegerList("boss-loot.tier-weights");
        int total = weights.stream().mapToInt(Integer::intValue).sum();
        for (Player p : boss.getWorld().getNearbyPlayers(boss.getLocation(), 40)) {
            Stats st = stat(p.getUniqueId());
            st.name = p.getName();
            st.pity++;
            int tier = 0, roll = random.nextInt(Math.max(1, total));
            for (int i = 0; i < weights.size(); i++) { roll -= weights.get(i); if (roll < 0) { tier = i; break; } }
            int pityKills = getConfig().getInt("boss-loot.pity-kills", 5);
            if (pityKills > 0 && st.pity >= pityKills && tier < 3) tier = 3;
            if (tier >= 3) st.pity = 0;
            statsDirty = true;
            Material m = Material.valueOf(mats.get(random.nextInt(mats.size())));
            ItemStack item = new ItemStack(m);
            String n = m.name();
            String main = n.endsWith("_SWORD") || n.endsWith("_AXE") ? "sharpness" : n.equals("BOW") ? "power" : n.equals("TRIDENT") ? "impaling"
                    : n.equals("MACE") ? "density" : n.equals("CROSSBOW") ? "quick_charge" : null;
            if (main != null) enchant(item, main, 1 + tier);
            if (tier >= 1) enchant(item, "unbreaking", Math.min(3, tier));
            if (tier >= 3) enchant(item, "mending", 1);
            String owner = getConfig().getString("boss-loot.names." + type, "Boss");
            item = applyTier(item, tier, Component.text(owner + " ").append(Component.translatable(m.translationKey())));
            for (String spec : getConfig().getStringList("boss-loot.ae-enchants." + type)) {
                String[] a = spec.split(":");
                if (a.length < 3 || random.nextInt(100) >= Integer.parseInt(a[2].trim())) continue;
                String[] lv = a[1].split("-");
                int min = Integer.parseInt(lv[0].trim()), max = Integer.parseInt(lv[lv.length - 1].trim());
                item = applyAE(item, a[0].trim(), min >= max ? min : random.nextInt(min, max + 1));
            }
            give(p.getUniqueId(), item.clone());
            p.sendMessage(text("Boss loot: ", NamedTextColor.GOLD).append(item.effectiveName()));
            p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 0.9f);
        }
    }

    private List<String[]> cats() {
        List<String[]> l = new ArrayList<>(Arrays.asList(CATS));
        if (getConfig().getBoolean("quests.enabled", true)) l.add(new String[]{"quests", "Quests Done", "WRITABLE_BOOK"});
        if (getConfig().getBoolean("fishing.enabled", true)) {
            l.add(new String[]{"fish", "Biggest Fish", "TROPICAL_FISH"});
            l.add(new String[]{"caught", "Fish Caught", "FISHING_ROD"});
            l.add(new String[]{"wins", "Tournament Wins", "NAUTILUS_SHELL"});
            l.add(new String[]{"dex", "Bestiary", "BOOK"});
        }
        return l;
    }

    private static String fmt(String cat, double v) { return cat.equals("fish") ? String.format("%.1f cm", v) : String.valueOf(Math.round(v)); }

    // ---------- fishing minigame ----------
    @EventHandler public void onFish(PlayerFishEvent e) {
        if (!getConfig().getBoolean("fishing.enabled", true) || e.getState() != PlayerFishEvent.State.CAUGHT_FISH) return;
        if (!(e.getCaught() instanceof Item it)) return;
        Player p = e.getPlayer();
        if (fishGames.containsKey(p.getUniqueId())) return;
        ItemStack base = it.getItemStack().clone();
        Location spot = e.getHook().getLocation().clone();
        ItemStack rodItem = p.getInventory().getItemInMainHand().getType() == Material.FISHING_ROD ? p.getInventory().getItemInMainHand() : p.getInventory().getItemInOffHand();
        Map<String, Integer> rod = rodItem.getType() == Material.FISHING_ROD ? customEnchants(rodItem) : Map.of();
        it.remove();
        e.setExpToDrop(0);
        getServer().getScheduler().runTask(this, () -> { if (p.isOnline()) startFishGame(p, base, spot, rod); });
    }

    private void startFishGame(Player p, ItemStack base, Location spot, Map<String, Integer> rod) {
        FishGame g = new FishGame();
        g.p = p;
        g.spot = spot;
        g.rod = rod;
        g.catchItem = base;
        g.rounds = Math.max(1, Math.min(5, getConfig().getInt("fishing.rounds", 3)));
        g.speed = 3.0 / Math.max(1, getConfig().getInt("fishing.speed-ticks", 3)); // bar slots per tick
        int size = Math.min(5, 3 + jobLevel(stat(p.getUniqueId()).anglerXp) / Math.max(1, getConfig().getInt("fishing.zone-bonus-levels", 15)));
        size = Math.min(6, size + (int) Math.round(((rod.getOrDefault("steadyhand", 0) + 1) / 2) * rodStrength()));
        g.zoneLen = size * 3;
        g.timeout = getConfig().getInt("fishing.timeout-seconds", 20) * 20;
        newZone(g);
        fishGames.put(p.getUniqueId(), g);
        p.playSound(p.getLocation(), Sound.ENTITY_FISHING_BOBBER_SPLASH, 1f, 1f);
        p.sendMessage(text("A fish is on the line! Right-click when the marker is over the green zone.", NamedTextColor.AQUA));
        g.task = getServer().getScheduler().runTaskTimer(this, () -> tickFish(g), 1L, 1L);
    }

    private void newZone(FishGame g) {
        g.zoneStart = ThreadLocalRandom.current().nextInt(0, BAR - g.zoneLen + 1);
        g.pos = 0;
        g.dir = 1;
    }

    private Component fishBar(FishGame g) {
        Component c = text("REEL ", NamedTextColor.AQUA).decoration(TextDecoration.BOLD, true);
        for (int i = 0; i < g.rounds; i++) {
            int r = g.results[i];
            c = c.append(r == 0 ? text(i == g.round ? "◆ " : "◇ ", i == g.round ? NamedTextColor.YELLOW : NamedTextColor.DARK_GRAY)
                    : r == 2 ? text("✖ ", NamedTextColor.RED) : text("✔ ", r == 3 ? NamedTextColor.GOLD : NamedTextColor.GREEN));
        }
        c = c.append(Component.text(" "));
        int marker = (int) Math.round(g.pos), mid = g.zoneStart + g.zoneLen / 2;
        for (int i = 0; i < BAR; i++) {
            boolean zone = i >= g.zoneStart && i < g.zoneStart + g.zoneLen;
            c = c.append(text("█", i == marker ? NamedTextColor.WHITE : zone ? (Math.abs(i - mid) <= 1 ? NamedTextColor.GOLD : NamedTextColor.GREEN) : NamedTextColor.DARK_GRAY));
        }
        return c.append(g.flash.isEmpty() ? text("  Right-click!", NamedTextColor.YELLOW) : text("  " + g.flash, g.flashColor));
    }

    private void tickFish(FishGame g) {
        if (g.over) return;
        if (!g.p.isOnline() || g.p.isDead()) { abortFish(g); return; }
        g.age++;
        if (g.age > g.timeout) {
            for (int i = g.round; i < g.rounds; i++) g.results[i] = 2;
            g.flash = "Too slow!";
            g.flashColor = NamedTextColor.RED;
            finishFish(g);
            return;
        }
        if (g.age >= g.pauseUntil) {
            g.flash = "";
            double v = g.speed * (g.round == g.rounds - 1 && g.rounds > 1 ? 1.6 : 1.0);
            g.pos += g.dir * v;
            if (g.pos > BAR - 1) { g.pos = 2 * (BAR - 1) - g.pos; g.dir = -1; }
            else if (g.pos < 0) { g.pos = -g.pos; g.dir = 1; }
        }
        g.p.sendActionBar(fishBar(g));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onFishReel(PlayerInteractEvent e) {
        FishGame g = fishGames.get(e.getPlayer().getUniqueId());
        if (g == null) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        e.setCancelled(true); // never cast a new line, open a chest or place a block while reeling
        if (g.over || g.age < 6 || g.age < g.pauseUntil || g.age - g.lastClick < 3) return;
        g.lastClick = g.age;
        int marker = (int) Math.round(g.pos);
        boolean hit = marker >= g.zoneStart && marker < g.zoneStart + g.zoneLen;
        boolean perfect = hit && Math.abs(marker - (g.zoneStart + g.zoneLen / 2)) <= 1;
        g.results[g.round] = hit ? (perfect ? 3 : 1) : 2;
        if (hit) { g.hits++; if (perfect) g.perfects++; }
        g.flash = perfect ? "PERFECT!" : hit ? "Hit!" : "Miss!";
        g.flashColor = perfect ? NamedTextColor.GOLD : hit ? NamedTextColor.GREEN : NamedTextColor.RED;
        g.p.playSound(g.p.getLocation(), hit ? Sound.ENTITY_EXPERIENCE_ORB_PICKUP : Sound.ENTITY_VILLAGER_NO, 1f, perfect ? 1.6f : 1f);
        g.round++;
        if (g.round >= g.rounds) { finishFish(g); return; }
        g.pauseUntil = g.age + 12;
        newZone(g);
        g.p.sendActionBar(fishBar(g));
    }

    @EventHandler public void onHookLaunch(ProjectileLaunchEvent e) {
        if (e.getEntity() instanceof FishHook h && h.getShooter() instanceof Player p && fishGames.containsKey(p.getUniqueId())) e.setCancelled(true);
    }

    @EventHandler public void onFishQuit(PlayerQuitEvent e) {
        FishGame g = fishGames.get(e.getPlayer().getUniqueId());
        if (g != null) abortFish(g);
    }

    private void abortFish(FishGame g) {
        g.over = true;
        if (g.task != null) g.task.cancel();
        fishGames.remove(g.p.getUniqueId(), g);
    }

    private void finishFish(FishGame g) {
        g.over = true;
        if (g.task != null) g.task.cancel();
        g.p.sendActionBar(fishBar(g));
        // keep swallowing right-clicks for a moment so the last click does not cast the line again
        getServer().getScheduler().runTaskLater(this, () -> fishGames.remove(g.p.getUniqueId(), g), 12L);
        completeCatch(g);
    }

    // ---------- fish species ----------
    record Fish(String id, String name, Material base, int rarity, double min, double max, String habitat, String time) {}
    private static final String[] FISH_RARITIES = {"Common", "Uncommon", "Rare", "Epic", "Legendary"};
    private static final NamedTextColor[] RARITY_COLORS = {NamedTextColor.WHITE, NamedTextColor.GREEN, NamedTextColor.BLUE, NamedTextColor.DARK_PURPLE, NamedTextColor.GOLD};
    private static final Map<String, String> HABITAT_NAMES = Map.ofEntries(
            Map.entry("ANY", "Anywhere"), Map.entry("FRESH", "Freshwater"), Map.entry("LAKE", "Lakes"), Map.entry("RIVER", "Rivers"),
            Map.entry("SWAMP", "Swamps"), Map.entry("JUNGLE", "Jungles"), Map.entry("COLD", "Cold biomes"), Map.entry("WARM", "Warm biomes"),
            Map.entry("SALT", "Any ocean"), Map.entry("OCEAN", "Shallow oceans"), Map.entry("DEEP", "Deep oceans"), Map.entry("CAVE", "Caves"));
    private static final Map<String, String> TIME_NAMES = Map.of("ANY", "Any time", "DAY", "Daytime", "NIGHT", "Night", "RAIN", "Rain");
    // name|item|rarity 0-4|min cm|max cm|habitat|time   (keep the order: the bestiary numbers follow it)
    private static final String FISH_DATA = """
            Silver Sprat|COD|0|6|14|ANY|ANY
            Driftfin|COD|0|12|30|ANY|ANY
            Sunscale|SALMON|0|20|45|ANY|DAY
            Puffling|PUFFERFISH|0|8|18|ANY|ANY
            Moonscale|SALMON|1|20|45|ANY|NIGHT
            Lantern Minnow|TROPICAL_FISH|1|6|14|ANY|NIGHT
            Dawnbass|COD|1|25|55|ANY|DAY
            Stormfin|SALMON|2|30|70|ANY|RAIN
            Whisperfin|COD|2|20|40|ANY|NIGHT
            Glimmer Carp|SALMON|2|40|85|ANY|ANY
            Thunder Eel|COD|3|60|140|ANY|RAIN
            Brown Trout|SALMON|0|25|60|FRESH|ANY
            Rainbow Trout|SALMON|0|25|65|FRESH|DAY
            Pond Bream|COD|0|15|35|FRESH|ANY
            Yellow Perch|COD|0|15|35|FRESH|ANY
            Bluegill|TROPICAL_FISH|0|8|20|FRESH|DAY
            Common Carp|COD|0|30|80|FRESH|ANY
            Northern Pike|COD|1|50|120|FRESH|ANY
            Zander|COD|1|40|90|FRESH|NIGHT
            Catfish|COD|1|60|150|FRESH|NIGHT
            Golden Tench|COD|2|30|60|FRESH|DAY
            Mirror Carp|SALMON|2|50|110|FRESH|ANY
            Ghost Pike|COD|3|90|190|FRESH|NIGHT
            Pearl Sturgeon|SALMON|4|150|300|FRESH|ANY
            Meadow Chub|COD|0|15|35|LAKE|DAY
            Lilypad Frogfish|TROPICAL_FISH|0|6|15|LAKE|ANY
            Forest Whitefish|SALMON|1|30|60|LAKE|ANY
            Mirror Pike|COD|1|45|100|LAKE|DAY
            Hollow Walleye|COD|2|45|90|LAKE|NIGHT
            Crystal Char|SALMON|2|35|70|LAKE|ANY
            Elder Sturgeon|SALMON|3|120|250|LAKE|ANY
            Lakewarden|COD|3|140|260|LAKE|NIGHT
            River Chub|COD|0|15|40|RIVER|ANY
            Stream Dace|COD|0|10|25|RIVER|DAY
            Pebble Loach|COD|0|8|18|RIVER|ANY
            River Salmon|SALMON|0|50|100|RIVER|ANY
            Current Eel|COD|1|50|110|RIVER|NIGHT
            Rapids Trout|SALMON|1|35|75|RIVER|DAY
            Mossback Gar|COD|2|80|170|RIVER|ANY
            Silverrun Salmon|SALMON|2|70|130|RIVER|DAY
            Whirlpool Ray|COD|3|90|180|RIVER|RAIN
            Kingfin|SALMON|3|110|200|RIVER|ANY
            Mud Loach|COD|0|10|25|SWAMP|ANY
            Bog Eel|COD|0|40|90|SWAMP|NIGHT
            Mangrove Snapper|SALMON|1|30|60|SWAMP|DAY
            Swamp Gar|COD|1|60|140|SWAMP|ANY
            Hag Catfish|COD|2|70|160|SWAMP|NIGHT
            Toadstool Puffer|PUFFERFISH|2|15|35|SWAMP|RAIN
            Marsh Leviathan|COD|4|200|380|SWAMP|NIGHT
            Rainbow Piranha|TROPICAL_FISH|0|8|20|JUNGLE|ANY
            Vine Tetra|TROPICAL_FISH|0|3|8|JUNGLE|ANY
            Canopy Cichlid|TROPICAL_FISH|1|10|25|JUNGLE|DAY
            Emerald Arowana|SALMON|1|60|110|JUNGLE|ANY
            Poison Dart Puffer|PUFFERFISH|2|10|25|JUNGLE|ANY
            Amazon Giant|COD|3|140|260|JUNGLE|NIGHT
            Jade Dragonfish|SALMON|4|120|220|JUNGLE|RAIN
            Frostfin|COD|0|12|30|COLD|ANY
            Snow Grayling|SALMON|0|25|50|COLD|DAY
            Arctic Char|SALMON|1|35|75|COLD|ANY
            Glacier Cod|COD|1|50|110|COLD|ANY
            Rime Pike|COD|2|60|130|COLD|NIGHT
            Snowdrift Puffer|PUFFERFISH|2|12|28|COLD|ANY
            Aurora Salmon|SALMON|3|80|150|COLD|NIGHT
            Frostwyrm Pike|COD|4|180|320|COLD|NIGHT
            Dune Tetra|TROPICAL_FISH|0|4|10|WARM|DAY
            Oasis Cichlid|TROPICAL_FISH|0|7|16|WARM|DAY
            Sandskipper|COD|1|20|45|WARM|DAY
            Mesa Redfin|SALMON|1|30|60|WARM|DAY
            Scorchscale|COD|2|50|100|WARM|DAY
            Mirage Ray|COD|3|90|170|WARM|ANY
            Sea Sprat|COD|0|8|18|SALT|ANY
            Herring|COD|0|15|35|SALT|ANY
            Mackerel|COD|0|25|45|SALT|DAY
            Sardine|COD|0|10|20|SALT|ANY
            Sea Bass|COD|1|40|90|SALT|ANY
            Tuna|SALMON|1|80|200|SALT|DAY
            Swordfin|SALMON|2|120|260|SALT|ANY
            Great Marlin|SALMON|3|200|400|SALT|DAY
            Coral Butterflyfish|TROPICAL_FISH|0|6|14|OCEAN|DAY
            Clownfin|TROPICAL_FISH|0|5|12|OCEAN|DAY
            Blue Tang|TROPICAL_FISH|1|10|25|OCEAN|DAY
            Lionfin|PUFFERFISH|1|15|35|OCEAN|ANY
            Harbor Skate|COD|1|40|90|OCEAN|ANY
            Pufferking|PUFFERFISH|2|25|50|OCEAN|ANY
            Reef Shark Pup|COD|2|90|180|OCEAN|NIGHT
            Sunken Moonfish|SALMON|3|150|300|OCEAN|NIGHT
            Lanternfish|COD|0|8|18|DEEP|ANY
            Deepwater Cod|COD|1|60|130|DEEP|ANY
            Gulper Eel|COD|1|70|150|DEEP|ANY
            Anglerfish|COD|2|50|110|DEEP|NIGHT
            Viperfish|COD|2|40|90|DEEP|ANY
            Abyssal Ray|COD|3|180|350|DEEP|ANY
            Ghostshark|COD|3|200|400|DEEP|NIGHT
            Abyssal Behemoth|COD|4|400|800|DEEP|NIGHT
            Blind Cavefish|COD|0|6|15|CAVE|ANY
            Glowfin Tetra|TROPICAL_FISH|1|5|12|CAVE|ANY
            Moss Salamanderfish|TROPICAL_FISH|1|8|20|CAVE|ANY
            Stalactite Eel|COD|2|50|120|CAVE|ANY
            Geode Puffer|PUFFERFISH|3|20|40|CAVE|ANY
            Sculk Lurker|COD|3|80|160|CAVE|ANY
            """;
    private static final List<Fish> FISH = parseFish();

    private static List<Fish> parseFish() {
        List<Fish> l = new ArrayList<>();
        for (String line : FISH_DATA.strip().split("\n")) {
            String[] a = line.trim().split("\\|");
            l.add(new Fish(a[0].toLowerCase().replace(' ', '_'), a[0], Material.valueOf(a[1]), Integer.parseInt(a[2]),
                    Double.parseDouble(a[3]), Double.parseDouble(a[4]), a[5], a[6]));
        }
        return List.copyOf(l);
    }

    private static boolean isFishItem(Material m) {
        return m == Material.COD || m == Material.SALMON || m == Material.TROPICAL_FISH || m == Material.PUFFERFISH;
    }

    private static String habitatAt(Location l) {
        if (l.getY() < 55 && l.getBlock().getLightFromSky() == 0) return "CAVE";
        String b = l.getWorld().getBiome(l).getKey().getKey();
        if (b.contains("ocean")) return b.contains("deep") ? "DEEP" : "OCEAN";
        if (b.contains("river")) return "RIVER";
        if (b.contains("swamp") || b.contains("mangrove")) return "SWAMP";
        if (b.contains("jungle") || b.contains("bamboo")) return "JUNGLE";
        if (b.contains("snow") || b.contains("frozen") || b.contains("ice") || b.contains("taiga") || b.contains("grove") || b.contains("peaks") || b.contains("cold")) return "COLD";
        if (b.contains("desert") || b.contains("savanna") || b.contains("badlands") || b.contains("mesa")) return "WARM";
        if (b.contains("lush") || b.contains("dripstone") || b.contains("deep_dark")) return "CAVE";
        if (b.contains("beach")) return "OCEAN";
        return "LAKE";
    }

    private static boolean habitatMatches(String want, String here) {
        return want.equals("ANY") || want.equals(here)
                || (want.equals("FRESH") && List.of("LAKE", "RIVER", "SWAMP", "JUNGLE").contains(here))
                || (want.equals("SALT") && List.of("OCEAN", "DEEP").contains(here));
    }

    private double rodStrength() { return getConfig().getDouble("fishing.rod-enchant-strength", 1.0); }

    private Fish pickFish(Location at, int hits, int perfects, int level, Map<String, Integer> rod) {
        World w = at.getWorld();
        String here = habitatAt(at);
        boolean night = w.getTime() >= 13000, rain = w.hasStorm();
        double luck = 1 + 0.25 * (hits - 1) + 0.15 * perfects + 0.02 * level + 0.15 * rod.getOrDefault("luckycast", 0) * rodStrength();
        double[] base = {60, 25, 10, 4, 1};
        List<Fish> pool = new ArrayList<>();
        List<Double> weights = new ArrayList<>();
        double total = 0;
        for (Fish f : FISH) {
            if (!habitatMatches(f.habitat(), here)) continue;
            if ((f.time().equals("DAY") && night) || (f.time().equals("NIGHT") && !night) || (f.time().equals("RAIN") && !rain)) continue;
            double wgt = base[f.rarity()] * (f.rarity() >= 2 ? luck : 1.0);
            if (!f.time().equals("ANY")) wgt *= 1 + 0.25 * rod.getOrDefault("tidewatcher", 0) * rodStrength();
            pool.add(f);
            weights.add(wgt);
            total += wgt;
        }
        if (pool.isEmpty()) return FISH.get(0);
        double roll = ThreadLocalRandom.current().nextDouble(total);
        for (int i = 0; i < pool.size(); i++) { roll -= weights.get(i); if (roll < 0) return pool.get(i); }
        return pool.get(0);
    }

    private ItemStack fishItem(Fish f, double len, String size, String who, boolean trophy) {
        NamedTextColor c = RARITY_COLORS[f.rarity()];
        ItemStack item = new ItemStack(f.base());
        ItemMeta meta = item.getItemMeta();
        meta.itemName(text((size.isEmpty() ? "" : size + " ") + f.name() + " (" + len + " cm)", c));
        meta.lore(List.of(text(FISH_RARITIES[f.rarity()] + " fish", c), text("Length: " + len + " cm", NamedTextColor.GRAY),
                text("Habitat: " + HABITAT_NAMES.getOrDefault(f.habitat(), f.habitat()), NamedTextColor.DARK_GRAY),
                text("Caught by " + who, NamedTextColor.DARK_GRAY)));
        meta.getPersistentDataContainer().set(nk("fishlen"), PersistentDataType.DOUBLE, len);
        meta.getPersistentDataContainer().set(nk("fishspecies"), PersistentDataType.STRING, f.id());
        if (trophy || f.rarity() >= 3) meta.setEnchantmentGlintOverride(true);
        item.setItemMeta(meta);
        return item;
    }

    private void completeCatch(FishGame g) {
        Player p = g.p;
        Stats st = stat(p.getUniqueId());
        st.name = p.getName();
        int lvl = jobLevel(st.anglerXp);
        var random = ThreadLocalRandom.current();
        if (g.hits == 0) {
            p.sendMessage(text("The fish got away!", NamedTextColor.GRAY));
            gainXp(p, st, "angler", 1);
            return;
        }
        int bonusXp = 0;
        if (!isFishItem(g.catchItem.getType())) {
            give(p.getUniqueId(), g.catchItem);
            p.sendMessage(text("You reeled in ", NamedTextColor.AQUA).append(g.catchItem.effectiveName()).append(text("!", NamedTextColor.AQUA)));
        } else {
            Fish f = pickFish(g.spot != null ? g.spot : p.getLocation(), g.hits, g.perfects, lvl, g.rod);
            String size = g.hits >= 3 ? "Prized" : g.hits == 2 ? "Fine" : "";
            double mult = 0.7 + 0.15 * g.hits + 0.05 * g.perfects + 0.012 * lvl + 0.03 * g.rod.getOrDefault("trophyhunter", 0) * rodStrength();
            boolean trophy = g.hits >= 3 && random.nextDouble(100) < 2 + 0.2 * lvl + 1.5 * g.rod.getOrDefault("trophyhunter", 0) * rodStrength();
            if (trophy) { mult *= 1.4; size = "Trophy"; }
            double len = Math.round((f.min() + random.nextDouble() * (f.max() - f.min())) * mult * 10) / 10.0;
            give(p.getUniqueId(), fishItem(f, len, size, p.getName(), trophy));
            boolean isNew = !st.dex.containsKey(f.id());
            double[] rec = st.dex.computeIfAbsent(f.id(), k -> new double[2]);
            rec[0]++;
            if (len > rec[1]) rec[1] = len;
            st.fishCaught++;
            if (len > st.biggestFish) st.biggestFish = len;
            p.sendMessage(text("You caught a " + (size.isEmpty() ? "" : size + " ") + f.name() + "! " + len + " cm  [" + FISH_RARITIES[f.rarity()] + "]", RARITY_COLORS[f.rarity()]));
            if (isNew) discovered(p, st, f);
            quest(p, "FISH_CATCH", 1);
            if (f.rarity() >= 2) quest(p, "FISH_RARE", 1);
            if (isNew) quest(p, "FISH_NEW", 1);
            if (g.perfects > 0) quest(p, "PERFECT", g.perfects);
            bonusXp = 3 * f.rarity();
            submitTournament(p, f, len, 1 + 0.03 * g.rod.getOrDefault("anglersgrace", 0) * rodStrength());
        }
        gainXp(p, st, "angler", (int) Math.round((10 * g.hits + 3 * g.perfects + bonusXp) * (1 + 0.1 * g.rod.getOrDefault("anglersgrace", 0) * rodStrength())));
        statsDirty = true;
    }

    // ---------- bestiary ----------
    private void discovered(Player p, Stats st, Fish f) {
        NamedTextColor c = RARITY_COLORS[f.rarity()];
        p.showTitle(Title.title(text("NEW SPECIES!", c), text(f.name() + "  -  " + FISH_RARITIES[f.rarity()], NamedTextColor.GRAY)));
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
        p.sendMessage(text("Bestiary: " + st.dex.size() + " / " + FISH.size() + " species discovered.", NamedTextColor.GOLD));
        if (f.rarity() == 4) Bukkit.broadcast(text(p.getName() + " discovered the legendary " + f.name() + "!", NamedTextColor.GOLD));
        gainXp(p, st, "angler", new int[]{5, 10, 25, 60, 150}[f.rarity()]);
        ConfigurationSection ms = getConfig().getConfigurationSection("bestiary.milestones");
        if (ms == null) return;
        int count = st.dex.size();
        List<Integer> marks = ms.getKeys(false).stream().map(Integer::parseInt).sorted().toList();
        for (int m : marks) {
            if (m > count || m <= st.dexClaimed) continue;
            st.dexClaimed = m;
            give(p.getUniqueId(), fragmentItem("end", ms.getInt(String.valueOf(m))));
            p.sendMessage(text("Bestiary milestone " + m + "! You received " + ms.getInt(String.valueOf(m)) + " Fragments of the End.", NamedTextColor.GOLD));
            if (m >= FISH.size()) {
                give(p.getUniqueId(), fragmentItem("dragon", getConfig().getInt("bestiary.complete-dragon-fragments", 3)));
                Bukkit.broadcast(text(p.getName() + " completed the fish bestiary!", NamedTextColor.GOLD));
            }
        }
    }

    static final class Dex implements InventoryHolder {
        Inventory inv; int page;
        public Inventory getInventory() { return inv; }
    }

    private void openDex(Player p, int page) {
        Dex d = new Dex();
        d.page = page;
        d.inv = Bukkit.createInventory(d, 54, text("Fish Bestiary", NamedTextColor.AQUA));
        drawDex(d, p);
        p.openInventory(d.inv);
    }

    private void drawDex(Dex d, Player p) {
        Stats st = stat(p.getUniqueId());
        int pages = (FISH.size() + 44) / 45;
        d.page = Math.max(0, Math.min(pages - 1, d.page));
        d.inv.clear();
        for (int i = 0; i < 45; i++) {
            int idx = d.page * 45 + i;
            if (idx >= FISH.size()) break;
            Fish f = FISH.get(idx);
            double[] rec = st.dex.get(f.id());
            if (rec == null)
                d.inv.setItem(i, icon(Material.GRAY_DYE, text("#" + (idx + 1) + "  ???", NamedTextColor.DARK_GRAY),
                        text("Habitat: " + HABITAT_NAMES.getOrDefault(f.habitat(), f.habitat()), NamedTextColor.GRAY),
                        text("Active: " + TIME_NAMES.getOrDefault(f.time(), f.time()), NamedTextColor.GRAY),
                        text("Not discovered yet", NamedTextColor.DARK_GRAY)));
            else
                d.inv.setItem(i, icon(f.base(), text("#" + (idx + 1) + "  " + f.name(), RARITY_COLORS[f.rarity()]),
                        text(FISH_RARITIES[f.rarity()], RARITY_COLORS[f.rarity()]),
                        text("Habitat: " + HABITAT_NAMES.getOrDefault(f.habitat(), f.habitat()), NamedTextColor.GRAY),
                        text("Active: " + TIME_NAMES.getOrDefault(f.time(), f.time()), NamedTextColor.GRAY),
                        text("Caught: " + (int) rec[0], NamedTextColor.YELLOW),
                        text("Best: " + rec[1] + " cm", NamedTextColor.YELLOW)));
        }
        ItemStack pane = icon(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "));
        for (int i = 45; i < 54; i++) d.inv.setItem(i, pane);
        if (d.page > 0) d.inv.setItem(45, icon(Material.ARROW, text("Previous page", NamedTextColor.YELLOW)));
        if (d.page < pages - 1) d.inv.setItem(53, icon(Material.ARROW, text("Next page", NamedTextColor.YELLOW)));
        d.inv.setItem(49, icon(Material.BOOK, text("Bestiary: " + st.dex.size() + " / " + FISH.size() + "  (" + (100 * st.dex.size() / FISH.size()) + "%)", NamedTextColor.GOLD),
                text("Page " + (d.page + 1) + " / " + pages, NamedTextColor.GRAY)));
    }

    @EventHandler public void onDexClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Dex d)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getRawSlot() == 45) { d.page--; drawDex(d, p); }
        else if (e.getRawSlot() == 53) { d.page++; drawDex(d, p); }
    }

    // ---------- titles ----------
    private record TitleDef(String id, String name, NamedTextColor color, String req, boolean fishing, java.util.function.Predicate<Stats> test) {}

    private final List<TitleDef> titleDefs = List.of(
            new TitleDef("wanderer", "Wanderer", NamedTextColor.GRAY, "Everyone starts here", false, st -> true),
            new TitleDef("delver", "Delver", NamedTextColor.GREEN, "Clear 3 totems", false, st -> st.totems >= 3),
            new TitleDef("raider", "Raider", NamedTextColor.YELLOW, "Slay 1 boss", false, st -> st.bosses >= 1),
            new TitleDef("bosshunter", "Boss Hunter", NamedTextColor.GOLD, "Slay 10 bosses", false, st -> st.bosses >= 10),
            new TitleDef("dragonslayer", "Dragonslayer", NamedTextColor.DARK_PURPLE, "Fight in 1 dragon kill", false, st -> st.dragonKills >= 1),
            new TitleDef("wyrmbane", "Wyrmbane", NamedTextColor.DARK_RED, "Fight in 5 dragon kills", false, st -> st.dragonKills >= 5),
            new TitleDef("smith", "Journeyman Smith", NamedTextColor.GRAY, "Reach Blacksmith level 10", false, st -> jobLevel(st.smithXp) >= 10),
            new TitleDef("mastersmith", "Master Smith", NamedTextColor.GOLD, "Reach Blacksmith level 25", false, st -> jobLevel(st.smithXp) >= 25),
            new TitleDef("veteran", "Veteran", NamedTextColor.GREEN, "Reach 150 power", false, st -> st.power >= 150),
            new TitleDef("champion", "Champion", NamedTextColor.GOLD, "Reach 300 power", false, st -> st.power >= 300),
            new TitleDef("questmaster", "Questmaster", NamedTextColor.GOLD, "Complete 100 quests", false, st -> st.questsDone >= 100),
            new TitleDef("angler", "Angler", NamedTextColor.AQUA, "Reach Angler level 5", true, st -> jobLevel(st.anglerXp) >= 5),
            new TitleDef("masterangler", "Master Angler", NamedTextColor.DARK_AQUA, "Reach Angler level 25", true, st -> jobLevel(st.anglerXp) >= 25),
            new TitleDef("collector", "Collector", NamedTextColor.GREEN, "Discover 25 fish species", true, st -> st.dex.size() >= 25),
            new TitleDef("naturalist", "Naturalist", NamedTextColor.BLUE, "Discover 50 fish species", true, st -> st.dex.size() >= 50),
            new TitleDef("ichthyologist", "Ichthyologist", NamedTextColor.DARK_PURPLE, "Discover 75 fish species", true, st -> st.dex.size() >= 75),
            new TitleDef("abyssmaster", "Abyss Master", NamedTextColor.GOLD, "Complete the fish bestiary", true, st -> st.dex.size() >= FISH.size()),
            new TitleDef("tourneychamp", "Tournament Champion", NamedTextColor.GOLD, "Win a fishing tournament", true, st -> st.tournamentWins >= 1),
            new TitleDef("grandchamp", "Grand Champion", NamedTextColor.RED, "Win 5 fishing tournaments", true, st -> st.tournamentWins >= 5));

    static final class TitleMenu implements InventoryHolder {
        Inventory inv;
        public Inventory getInventory() { return inv; }
    }

    private List<TitleDef> visibleTitles() {
        boolean fish = getConfig().getBoolean("fishing.enabled", true);
        return titleDefs.stream().filter(t -> fish || !t.fishing()).toList();
    }

    private void applyTitle(Player p) {
        Stats st = stat(p.getUniqueId());
        TitleDef t = !getConfig().getBoolean("titles.enabled", true) ? null
                : visibleTitles().stream().filter(d -> d.id().equals(st.title)).findFirst().orElse(null);
        if (t == null || !t.test().test(st)) { p.displayName(null); p.playerListName(null); return; }
        Component full = text("[" + t.name() + "] ", t.color()).append(text(p.getName(), NamedTextColor.WHITE));
        p.displayName(getConfig().getBoolean("titles.in-chat", true) ? full : null);
        p.playerListName(getConfig().getBoolean("titles.in-tab", true) ? full : null);
    }

    private void checkTitles(Player p, Stats st) {
        if (!getConfig().getBoolean("titles.enabled", true)) return;
        List<String> fresh = new ArrayList<>();
        for (TitleDef t : visibleTitles())
            if (t.test().test(st) && st.titlesSeen.add(t.id()) && !t.id().equals("wanderer")) fresh.add(t.name());
        if (fresh.isEmpty()) return;
        statsDirty = true;
        p.sendMessage(text("Title" + (fresh.size() > 1 ? "s" : "") + " unlocked: " + String.join(", ", fresh) + ". Use /title to equip.", NamedTextColor.GOLD));
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1.5f);
    }

    private void openTitles(Player p) {
        if (!getConfig().getBoolean("titles.enabled", true)) { p.sendMessage(text("Titles are turned off.", NamedTextColor.GRAY)); return; }
        TitleMenu m = new TitleMenu();
        m.inv = Bukkit.createInventory(m, 54, text("Titles", NamedTextColor.GOLD));
        drawTitles(m, p);
        p.openInventory(m.inv);
    }

    private void drawTitles(TitleMenu m, Player p) {
        Stats st = stat(p.getUniqueId());
        m.inv.clear();
        var list = visibleTitles();
        for (int i = 0; i < Math.min(45, list.size()); i++) {
            TitleDef t = list.get(i);
            boolean unlocked = t.test().test(st), on = t.id().equals(st.title);
            ItemStack it = unlocked
                    ? icon(Material.NAME_TAG, text("[" + t.name() + "]", t.color()), text(on ? "Equipped - click to remove" : "Click to equip", on ? NamedTextColor.GREEN : NamedTextColor.GRAY), text(t.req(), NamedTextColor.DARK_GRAY))
                    : icon(Material.GRAY_DYE, text("[" + t.name() + "]", NamedTextColor.DARK_GRAY), text("Locked", NamedTextColor.RED), text(t.req(), NamedTextColor.GRAY));
            if (on) { ItemMeta mm = it.getItemMeta(); mm.setEnchantmentGlintOverride(true); it.setItemMeta(mm); }
            m.inv.setItem(i, it);
        }
        m.inv.setItem(49, icon(Material.BARRIER, text("Remove title", NamedTextColor.RED)));
    }

    @EventHandler public void onTitleClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof TitleMenu m)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Stats st = stat(p.getUniqueId());
        var list = visibleTitles();
        int slot = e.getRawSlot();
        if (slot == 49) st.title = "";
        else if (slot >= 0 && slot < Math.min(45, list.size())) {
            TitleDef t = list.get(slot);
            if (!t.test().test(st)) { p.sendMessage(text("Locked: " + t.req(), NamedTextColor.RED)); return; }
            st.title = t.id().equals(st.title) ? "" : t.id();
        } else return;
        statsDirty = true;
        applyTitle(p);
        drawTitles(m, p);
    }

    // ---------- fishing tournament ----------
    private List<Map.Entry<UUID, Double>> tourRanking() {
        return tourScores.entrySet().stream().sorted(Map.Entry.<UUID, Double>comparingByValue().reversed()).toList();
    }

    private void submitTournament(Player p, Fish f, double len, double bonus) {
        double pts = Math.round((len / f.max() * 100 + new int[]{0, 5, 15, 30, 50}[f.rarity()]) * bonus * 10) / 10.0;
        if (tourEnd > 0 && !tourScores.containsKey(p.getUniqueId())) quest(p, "TOURNEY", 1);
        if (tourEnd <= 0 || pts <= tourScores.getOrDefault(p.getUniqueId(), 0.0)) return;
        tourScores.put(p.getUniqueId(), pts);
        p.sendMessage(text("Tournament entry: " + f.name() + " " + len + " cm = " + pts + " points", NamedTextColor.AQUA));
        if (tourRanking().get(0).getKey().equals(p.getUniqueId()))
            Bukkit.broadcast(text(p.getName() + " takes the tournament lead with " + pts + " points!", NamedTextColor.AQUA));
    }

    private void tickTournament() {
        boolean on = getConfig().getBoolean("fishing.enabled", true) && getConfig().getBoolean("fishing.tournament.enabled", true);
        long now = System.currentTimeMillis();
        if (tourEnd > 0) {
            if (!on) stopTournament();
            else if (now >= tourEnd) endTournament();
            else updateTourBar(now);
            return;
        }
        if (!on) return;
        LocalDateTime t = LocalDateTime.now(zone());
        int key = t.getHour() * 60 + t.getMinute();
        if (key == lastTourKey) return;
        lastTourKey = key;
        int every = Math.max(10, getConfig().getInt("fishing.tournament.interval-minutes", 60));
        if (key % every == 0) startTournament();
        else if ((key + 5) % every == 0) Bukkit.broadcast(text("A fishing tournament starts in 5 minutes! Grab your rod.", NamedTextColor.AQUA));
    }

    private void startTournament() {
        tourScores.clear();
        tourStart = System.currentTimeMillis();
        int minutes = getConfig().getInt("fishing.tournament.minutes", 15);
        tourEnd = tourStart + minutes * 60000L;
        tourBar = net.kyori.adventure.bossbar.BossBar.bossBar(text("Fishing Tournament", NamedTextColor.AQUA), 1f,
                net.kyori.adventure.bossbar.BossBar.Color.BLUE, net.kyori.adventure.bossbar.BossBar.Overlay.PROGRESS);
        Bukkit.broadcast(text("FISHING TOURNAMENT! Score the most points in " + minutes + " minutes. Rarer and bigger fish score more.", NamedTextColor.AQUA));
        for (Player p : Bukkit.getOnlinePlayers()) p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 0.6f);
    }

    private void updateTourBar(long now) {
        long left = Math.max(0, tourEnd - now);
        tourBar.progress((float) (left / (double) (tourEnd - tourStart)));
        var rank = tourRanking();
        String leader = rank.isEmpty() ? "no catches yet" : name(rank.get(0).getKey()) + " " + String.format("%.1f", rank.get(0).getValue()) + " pts";
        tourBar.name(text("Fishing Tournament  " + (left / 60000) + ":" + String.format("%02d", left / 1000 % 60) + "  |  " + leader, NamedTextColor.AQUA));
        for (Player p : Bukkit.getOnlinePlayers()) p.showBossBar(tourBar);
    }

    private void stopTournament() {
        if (tourBar != null) for (Player p : Bukkit.getOnlinePlayers()) p.hideBossBar(tourBar);
        tourEnd = 0;
        tourScores.clear();
    }

    private void endTournament() {
        var rank = tourRanking();
        if (tourBar != null) for (Player p : Bukkit.getOnlinePlayers()) p.hideBossBar(tourBar);
        tourEnd = 0;
        if (rank.isEmpty()) { Bukkit.broadcast(text("The fishing tournament ended with no catches.", NamedTextColor.AQUA)); return; }
        Bukkit.broadcast(text("=== Fishing Tournament Results ===", NamedTextColor.GOLD));
        List<Integer> rewards = getConfig().getIntegerList("fishing.tournament.rewards");
        for (int i = 0; i < Math.min(3, rank.size()); i++) {
            var en = rank.get(i);
            Bukkit.broadcast(text("#" + (i + 1) + " " + name(en.getKey()) + " - " + String.format("%.1f", en.getValue()) + " pts", NamedTextColor.YELLOW));
            int amount = i < rewards.size() ? rewards.get(i) : 0;
            if (amount > 0) give(en.getKey(), fragmentItem("end", amount));
            if (i == 0) {
                Stats st = stat(en.getKey());
                st.name = name(en.getKey());
                st.tournamentWins++;
                if (ThreadLocalRandom.current().nextInt(100) < getConfig().getInt("fishing.tournament.winner-dragon-fragment-chance", 25))
                    give(en.getKey(), fragmentItem("dragon", 1));
            }
        }
        statsDirty = true;
    }

    private void showTournament(CommandSender s) {
        if (!getConfig().getBoolean("fishing.enabled", true) || !getConfig().getBoolean("fishing.tournament.enabled", true)) {
            s.sendMessage(text("Fishing tournaments are turned off.", NamedTextColor.GRAY));
            return;
        }
        if (tourEnd > 0) {
            long left = Math.max(0, tourEnd - System.currentTimeMillis());
            s.sendMessage(text("Tournament running: " + (left / 60000) + ":" + String.format("%02d", left / 1000 % 60) + " left", NamedTextColor.AQUA));
            var rank = tourRanking();
            for (int i = 0; i < Math.min(5, rank.size()); i++)
                s.sendMessage(text("#" + (i + 1) + " " + name(rank.get(i).getKey()) + " - " + String.format("%.1f", rank.get(i).getValue()) + " pts", NamedTextColor.YELLOW));
            if (rank.isEmpty()) s.sendMessage(text("No catches yet. Be the first!", NamedTextColor.GRAY));
        } else {
            int every = Math.max(10, getConfig().getInt("fishing.tournament.interval-minutes", 60));
            LocalDateTime t = LocalDateTime.now(zone());
            int wait = (every - (t.getHour() * 60 + t.getMinute()) % every) % every;
            s.sendMessage(text("The next fishing tournament starts in " + (wait == 0 ? every : wait) + " minute(s).", NamedTextColor.AQUA));
        }
    }

    // ---------- daily and weekly quests ----------
    static final class QuestProgress {
        String key = ""; boolean bonus;
        final Map<String, Integer> prog = new HashMap<>();
        final Set<String> done = new HashSet<>();
        void reset(String k) { key = k; bonus = false; prog.clear(); done.clear(); }
    }
    static final class QuestMenu implements InventoryHolder {
        Inventory inv;
        public Inventory getInventory() { return inv; }
    }
    record QType(String id, String name, String desc, Material icon, int daily, int weekly, String feature) {}
    private static final List<QType> QTYPES = List.of(
            new QType("TOTEM_CLEAR", "Totem Delver", "Clear cursed totems", Material.CRYING_OBSIDIAN, 1, 5, ""),
            new QType("BOSS_TOTEM", "Boss Hunter", "Defeat boss totem bosses", Material.WITHER_SKELETON_SKULL, 1, 3, ""),
            new QType("TOTEM_MOBS", "Thrall Slayer", "Slay totem monsters", Material.IRON_SWORD, 20, 120, ""),
            new QType("WARDEN", "Deep Descent", "Slay the Deep Warden", Material.SCULK_SHRIEKER, 0, 1, ""),
            new QType("DRAGON", "Wyrmfall", "Fight the Ender Dragon", Material.DRAGON_HEAD, 0, 1, ""),
            new QType("FRAGMENTS", "Shard Seeker", "Open fragments", Material.AMETHYST_SHARD, 2, 8, ""),
            new QType("CRAFT", "Apprentice Smith", "Craft weapons", Material.CRAFTING_TABLE, 3, 15, "jobs"),
            new QType("FORGE", "Fine Forging", "Forge tiered weapons", Material.ANVIL, 1, 4, "jobs"),
            new QType("FISH_CATCH", "Daily Catch", "Catch fish", Material.COD, 8, 50, "fishing"),
            new QType("FISH_RARE", "Rare Find", "Catch Rare or better fish", Material.TROPICAL_FISH, 2, 12, "fishing"),
            new QType("FISH_NEW", "Naturalist", "Discover new fish species", Material.BOOK, 1, 5, "fishing"),
            new QType("PERFECT", "Steady Hands", "Land perfect reels", Material.FISHING_ROD, 3, 20, "fishing"),
            new QType("TOURNEY", "Contender", "Enter a fishing tournament", Material.NAUTILUS_SHELL, 1, 2, "tourney"));

    private boolean featureOn(String f) {
        return switch (f) {
            case "jobs" -> getConfig().getBoolean("jobs.enabled", true);
            case "fishing" -> getConfig().getBoolean("fishing.enabled", true);
            case "tourney" -> getConfig().getBoolean("fishing.enabled", true) && getConfig().getBoolean("fishing.tournament.enabled", true);
            default -> true;
        };
    }

    private DayOfWeek weekStart() {
        try { return DayOfWeek.valueOf(getConfig().getString("quests.week-starts", "MONDAY").toUpperCase()); }
        catch (IllegalArgumentException ex) { return DayOfWeek.MONDAY; }
    }

    private String periodKey(boolean weekly) {
        LocalDate today = LocalDate.now(zone());
        return (weekly ? today.with(TemporalAdjusters.previousOrSame(weekStart())) : today).toString();
    }

    // the same quests for everyone: the date picks them, so no storage is needed
    private List<QType> questTypes(boolean weekly) {
        List<QType> pool = new ArrayList<>(QTYPES.stream().filter(t -> (weekly ? t.weekly() : t.daily()) > 0 && featureOn(t.feature())).toList());
        Collections.shuffle(pool, new Random((periodKey(weekly) + (weekly ? "w" : "d")).hashCode()));
        int n = Math.max(1, Math.min(4, getConfig().getInt(weekly ? "quests.weekly.count" : "quests.daily.count", 3)));
        return pool.subList(0, Math.min(n, pool.size()));
    }

    private int goalOf(QType t, boolean weekly) {
        return (int) Math.max(1, Math.round((weekly ? t.weekly() : t.daily()) * getConfig().getDouble("quests.goal-multiplier", 1.0)));
    }

    private void rollQuests(Stats st) {
        String d = periodKey(false), w = periodKey(true);
        if (!d.equals(st.daily.key)) { st.daily.reset(d); statsDirty = true; }
        if (!w.equals(st.weekly.key)) { st.weekly.reset(w); statsDirty = true; }
    }

    private void quest(Player p, String type, int amount) {
        if (!getConfig().getBoolean("quests.enabled", true) || amount <= 0) return;
        Stats st = stat(p.getUniqueId());
        st.name = p.getName();
        rollQuests(st);
        questProgress(p, st, false, type, amount);
        questProgress(p, st, true, type, amount);
    }

    private void questProgress(Player p, Stats st, boolean weekly, String type, int amount) {
        QuestProgress qp = weekly ? st.weekly : st.daily;
        for (QType t : questTypes(weekly)) {
            if (!t.id().equals(type) || qp.done.contains(t.id())) continue;
            int goal = goalOf(t, weekly);
            int now = Math.min(goal, qp.prog.merge(t.id(), amount, Integer::sum));
            qp.prog.put(t.id(), now);
            statsDirty = true;
            if (now >= goal) completeQuest(p, st, weekly, t, qp);
            else if (goal > 1) p.sendActionBar(text((weekly ? "Weekly" : "Daily") + " quest: " + t.name() + " " + now + "/" + goal, weekly ? NamedTextColor.AQUA : NamedTextColor.YELLOW));
        }
    }

    private String rewardText(boolean weekly) {
        String per = weekly ? "quests.weekly." : "quests.daily.";
        return "+" + getConfig().getInt(per + "fragments", 1) + " Fragment(s) of the End, +" + getConfig().getInt(per + "exp", 100) + " XP";
    }

    private void completeQuest(Player p, Stats st, boolean weekly, QType t, QuestProgress qp) {
        qp.done.add(t.id());
        st.questsDone++;
        String per = weekly ? "quests.weekly." : "quests.daily.";
        int frag = getConfig().getInt(per + "fragments", 1), exp = getConfig().getInt(per + "exp", 100);
        if (frag > 0) give(p.getUniqueId(), fragmentItem("end", frag));
        if (exp > 0) p.giveExp(exp);
        p.sendMessage(text("[" + (weekly ? "Weekly" : "Daily") + " Quest] ", weekly ? NamedTextColor.AQUA : NamedTextColor.YELLOW)
                .append(text(t.name() + " complete!  ", NamedTextColor.GREEN)).append(text(rewardText(weekly), NamedTextColor.GRAY)));
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1.2f);
        if (!qp.bonus && questTypes(weekly).stream().allMatch(x -> qp.done.contains(x.id()))) {
            qp.bonus = true;
            int bf = getConfig().getInt(per + "bonus-fragments", 0), bd = weekly ? getConfig().getInt("quests.weekly.bonus-dragon-fragments", 0) : 0;
            if (bf > 0) give(p.getUniqueId(), fragmentItem("end", bf));
            if (bd > 0) give(p.getUniqueId(), fragmentItem("dragon", bd));
            p.sendMessage(text("All " + (weekly ? "weekly" : "daily") + " quests done! Bonus: +" + bf + " Fragment(s) of the End" + (bd > 0 ? ", +" + bd + " Fragment(s) of the Dragon" : ""), NamedTextColor.GOLD));
        }
        statsDirty = true;
    }

    private static void saveQ(YamlConfiguration y, String base, QuestProgress q) {
        y.set(base + ".key", q.key);
        y.set(base + ".bonus", q.bonus);
        y.set(base + ".done", new ArrayList<>(q.done));
        q.prog.forEach((k, v) -> y.set(base + ".prog." + k, v));
    }

    private static void loadQ(QuestProgress q, ConfigurationSection sec, String base) {
        q.key = sec.getString(base + ".key", "");
        q.bonus = sec.getBoolean(base + ".bonus");
        q.done.addAll(sec.getStringList(base + ".done"));
        ConfigurationSection pg = sec.getConfigurationSection(base + ".prog");
        if (pg != null) for (String k : pg.getKeys(false)) q.prog.put(k, pg.getInt(k));
    }

    private void questReminder(Player p) {
        if (!getConfig().getBoolean("quests.enabled", true)) return;
        Stats st = stat(p.getUniqueId());
        rollQuests(st);
        long left = questTypes(false).stream().filter(t -> !st.daily.done.contains(t.id())).count();
        if (left > 0) p.sendMessage(text("You have " + left + " unfinished daily quest(s). Type /quests", NamedTextColor.YELLOW));
    }

    private String resetIn(boolean weekly) {
        ZoneId z = zone();
        LocalDate today = LocalDate.now(z);
        LocalDateTime next = (weekly ? today.with(TemporalAdjusters.next(weekStart())) : today.plusDays(1)).atStartOfDay();
        Duration d = Duration.between(LocalDateTime.now(z), next);
        return d.toDays() > 0 ? d.toDays() + "d " + d.toHoursPart() + "h" : d.toHours() + "h " + d.toMinutesPart() + "m";
    }

    private static String progressBar(int now, int goal) {
        int filled = Math.min(10, (int) Math.round(10.0 * now / Math.max(1, goal)));
        return "[" + "█".repeat(filled) + "░".repeat(10 - filled) + "]";
    }

    private void openQuests(Player p) {
        if (!getConfig().getBoolean("quests.enabled", true)) { p.sendMessage(text("Quests are turned off.", NamedTextColor.GRAY)); return; }
        QuestMenu m = new QuestMenu();
        m.inv = Bukkit.createInventory(m, 27, text("Quests", NamedTextColor.GOLD));
        drawQuests(m.inv, p);
        p.openInventory(m.inv);
    }

    private void refreshQuests() {
        for (Player p : Bukkit.getOnlinePlayers())
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof QuestMenu m) drawQuests(m.inv, p);
    }

    private void drawQuests(Inventory inv, Player p) {
        Stats st = stat(p.getUniqueId());
        rollQuests(st);
        inv.clear();
        ItemStack pane = icon(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "));
        for (int i = 0; i < 27; i++) inv.setItem(i, pane);
        questRow(inv, st, false, 0);
        questRow(inv, st, true, 9);
        inv.setItem(22, icon(Material.BOOK, text("Quests completed: " + st.questsDone, NamedTextColor.YELLOW),
                text("Rewards are paid automatically.", NamedTextColor.GRAY)));
    }

    private void questRow(Inventory inv, Stats st, boolean weekly, int base) {
        QuestProgress qp = weekly ? st.weekly : st.daily;
        List<QType> list = questTypes(weekly);
        inv.setItem(base, icon(weekly ? Material.COMPASS : Material.CLOCK, text(weekly ? "Weekly quests" : "Daily quests", weekly ? NamedTextColor.AQUA : NamedTextColor.YELLOW),
                text("Resets in " + resetIn(weekly), NamedTextColor.GRAY)));
        for (int i = 0; i < list.size(); i++) {
            QType t = list.get(i);
            int goal = goalOf(t, weekly), prog = Math.min(goal, qp.prog.getOrDefault(t.id(), 0));
            boolean done = qp.done.contains(t.id());
            ItemStack it = icon(t.icon(), text(t.name(), done ? NamedTextColor.GREEN : NamedTextColor.YELLOW),
                    text(t.desc() + " (" + goal + ")", NamedTextColor.GRAY),
                    text(progressBar(prog, goal) + " " + prog + "/" + goal, done ? NamedTextColor.GREEN : NamedTextColor.WHITE),
                    text(done ? "Completed" : "Reward: " + rewardText(weekly), done ? NamedTextColor.GREEN : NamedTextColor.GOLD));
            if (done) { ItemMeta mm = it.getItemMeta(); mm.setEnchantmentGlintOverride(true); it.setItemMeta(mm); }
            inv.setItem(base + 2 + i, it);
        }
        String per = weekly ? "quests.weekly." : "quests.daily.";
        int bd = weekly ? getConfig().getInt("quests.weekly.bonus-dragon-fragments", 0) : 0;
        inv.setItem(base + 8, icon(qp.bonus ? Material.NETHER_STAR : Material.CHEST, text("All-clear bonus", qp.bonus ? NamedTextColor.GREEN : NamedTextColor.GOLD),
                text(qp.bonus ? "Claimed" : "Finish every quest in this row", NamedTextColor.GRAY),
                text("+" + getConfig().getInt(per + "bonus-fragments", 0) + " Fragment(s) of the End" + (bd > 0 ? ", +" + bd + " of the Dragon" : ""), NamedTextColor.YELLOW)));
    }

    @EventHandler public void onQuestClick(InventoryClickEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof QuestMenu) e.setCancelled(true);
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
        quest(p, "FRAGMENTS", 1);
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
            if (part.length > 2) bossTotems.add(part[0]);
        }
    }

    private void saveTotems() {
        YamlConfiguration data = new YamlConfiguration();
        data.set("totems", totems.entrySet().stream().map(t -> t.getKey() + "|" + t.getValue() + (bossTotems.contains(t.getKey()) ? "|boss" : "")).toList());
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
        setupEncounter(en, bossTotems.contains(key));
        for (Player n : en.totem.getWorld().getNearbyPlayers(en.totem, 40)) {
            n.showTitle(Title.title(text(en.boss ? "BOSS AWAKENS" : "THE TOTEM AWAKENS", NamedTextColor.DARK_RED), text("Threat " + Math.round(en.scale * getConfig().getDouble("scaling.reference-power")) + "  |  Party power " + Math.round(en.power), NamedTextColor.GRAY)));
            n.playSound(n.getLocation(), Sound.BLOCK_END_PORTAL_SPAWN, 1f, 1f);
        }
    }

    private void tickTotems() {
        for (var it = encounters.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            Encounter en = entry.getValue();
            en.mobs.removeIf(m -> !m.isValid());
            var near = en.totem.getWorld().getNearbyPlayers(en.totem, 40).stream().filter(p -> !p.isDead()).toList();
            updateBar(en, near);
            if (en.boss && en.bossMob != null && en.bossMob.isValid()) bossMechanic(en);
            if (near.isEmpty() || System.currentTimeMillis() - en.started > getConfig().getInt("totem.timeout-seconds") * 1000L) {
                en.mobs.forEach(Entity::remove);
                hideBar(en);
                it.remove();
                continue;
            }
            if (!en.mobs.isEmpty()) continue;
            if (en.wave >= (en.boss ? 1 : getConfig().getInt("totem.waves"))) {
                totems.put(entry.getKey(), System.currentTimeMillis() + getConfig().getInt(en.boss ? "boss-totem.cooldown-seconds" : "totem.cooldown-seconds") * 1000L);
                saveTotems();
                it.remove();
                finishEncounter(en, near);
                near.forEach(n -> {
                    n.showTitle(Title.title(text("TOTEM CLEARED", NamedTextColor.GOLD), text("The ruins fall silent", NamedTextColor.GRAY)));
                    n.playSound(n.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
                });
            } else {
                en.wave++;
                if (en.boss) spawnBoss(en);
                else {
                    spawnWave(en);
                    near.forEach(n -> n.sendMessage(text("Wave " + en.wave + "/" + getConfig().getInt("totem.waves"), NamedTextColor.RED)));
                }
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
            Entity spawned = w.spawnEntity(spawnSpot(en.totem), boss ? EntityType.VINDICATOR : pool[random.nextInt(pool.length)]);
            if (!(spawned instanceof Mob mob)) continue;
            var hp = mob.getAttribute(Attribute.MAX_HEALTH);
            hp.setBaseValue(Math.min(1024, hp.getBaseValue() * getConfig().getDouble(boss ? "totem.boss-health-multiplier" : "totem.health-multiplier") * Math.sqrt(en.scale)));
            mob.setHealth(hp.getValue());
            mob.customName(text(boss ? "Ruin Guardian" : "Cursed " + mob.getType().name().toLowerCase().replace('_', ' '),
                    boss ? NamedTextColor.GOLD : NamedTextColor.RED));
            mob.setRemoveWhenFarAway(false);
            if (getConfig().getBoolean("totem.glow", true)) mob.setGlowing(true);
            mob.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, PotionEffect.INFINITE_DURATION, 0));
            mob.getPersistentDataContainer().set(new NamespacedKey(this, "totemmob"), PersistentDataType.BOOLEAN, true);
            if (boss) mob.getPersistentDataContainer().set(new NamespacedKey(this, "totemboss"), PersistentDataType.BOOLEAN, true);
            if (boss) en.bossMob = mob;
            en.mobs.add(mob);
        }
    }

    @EventHandler public void onTotemMobDeath(EntityDeathEvent e) {
        var pdc = e.getEntity().getPersistentDataContainer();
        if (!pdc.has(new NamespacedKey(this, "totemmob"))) return;
        Player slayer = e.getEntity().getKiller();
        if (slayer != null) quest(slayer, "TOTEM_MOBS", 1);
        if (pdc.has(new NamespacedKey(this, "structureboss"))) {
            e.getDrops().add(fragmentItem("end", getConfig().getInt("boss-totem.fragments")));
            bossLoot(e.getEntity());
            if (ThreadLocalRandom.current().nextInt(100) < getConfig().getInt("boss-totem.dragon-fragment-chance"))
                e.getDrops().add(fragmentItem("dragon", 1));
            return;
        }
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
        bossTotems.remove(key);
        removeHolo(key);
        saveTotems();
    }

    // ---------- loot editor ----------
    private void drawEditor(Editor ed) {
        Inventory inv = ed.inv;
        inv.clear();
        var list = lootList(ed.table);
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
        boolean dragon = ed.table.equals("items");
        inv.setItem(45, icon(Material.DRAGON_HEAD, text("Dragon loot" + (dragon ? " (selected)" : ""), NamedTextColor.DARK_PURPLE)));
        inv.setItem(46, icon(Material.SCULK_SHRIEKER, text("Warden loot" + (dragon ? "" : " (selected)"), NamedTextColor.DARK_AQUA)));
        inv.setItem(49, icon(Material.BOOK, text("Click an item in your inventory to add it", NamedTextColor.AQUA)));
    }

    @EventHandler public void onEdit(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Editor ed)) return;
        e.setCancelled(true);
        if (!e.getWhoClicked().hasPermission("wyrmfall.admin")) return;
        int slot = e.getRawSlot();
        if (slot == 45 || slot == 46) { ed.table = slot == 45 ? "items" : "warden"; drawEditor(ed); return; }
        var list = lootList(ed.table);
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
        saveLoot(ed.table, list);
        drawEditor(ed);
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

    private void meteorRain(LivingEntity d) {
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
        w.inv = Bukkit.createInventory(w, 54, text("Boss Loot", NamedTextColor.DARK_PURPLE));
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
        if (e.getView().getTopInventory().getHolder() instanceof Window || e.getView().getTopInventory().getHolder() instanceof Editor || e.getView().getTopInventory().getHolder() instanceof FragmentMenu || e.getView().getTopInventory().getHolder() instanceof FragEditor || e.getView().getTopInventory().getHolder() instanceof Board || e.getView().getTopInventory().getHolder() instanceof JobMenu || e.getView().getTopInventory().getHolder() instanceof Dex || e.getView().getTopInventory().getHolder() instanceof TitleMenu || e.getView().getTopInventory().getHolder() instanceof QuestMenu) e.setCancelled(true);
    }

    private void tick() {
        tickTotems();
        tickHolograms();
        tickWardens();
        tickTournament();
        refreshQuests();
        tickStats();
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
        Player joined = e.getPlayer();
        applyTitle(joined);
        getServer().getScheduler().runTaskLater(this, () -> { if (joined.isOnline()) dragonReminder(joined); questReminder(joined); }, 60L);
        UUID id = e.getPlayer().getUniqueId();
        var items = pendingItems(id);
        if (items.isEmpty()) return;
        pending.set(id.toString(), null);
        savePending();
        items.forEach(i -> give(id, i));
    }

    // ---------- schedule ----------
    private void dragonReminder(Player p) {
        if (!getConfig().getBoolean("schedule.join-reminder", true)) return;
        for (World w : Bukkit.getWorlds()) {
            var battle = w.getEnderDragonBattle();
            if (battle != null && battle.getEnderDragon() != null) {
                p.sendMessage(text("The Ender Dragon is alive in The End right now!", NamedTextColor.DARK_PURPLE));
                return;
            }
        }
        ZoneId zone = zone();
        LocalDateTime now = LocalDateTime.now(zone), best = null;
        for (String t : getConfig().getStringList("schedule.times")) {
            try {
                LocalDateTime at = LocalDate.now(zone).atTime(LocalTime.parse(t, HHMM));
                if (!at.isAfter(now)) at = at.plusDays(1);
                if (best == null || at.isBefore(best)) best = at;
            } catch (DateTimeParseException ignored) { }
        }
        if (best == null) return;
        Duration left = Duration.between(now, best);
        p.sendMessage(text("The Ender Dragon respawns in " + left.toHours() + "h " + left.toMinutesPart() + "m ("
                + best.format(HHMM) + ", " + zone + ")", NamedTextColor.LIGHT_PURPLE));
    }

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
        h("power", "/power", "Show your power level",
                "Shows your power level, calculated from your damage, armor, health and enchantments, including Advanced Enchantments. Totem bosses scale to the power of the players nearby.", "/power", false);
        h("leaderboard", "/leaderboard [category]", "Open the leaderboard",
                "Opens the rankings. Categories: power, dragon, damage, totems, bosses. Click the icons at the top to switch.", "/leaderboard dragon", false);
        h("job", "/job", "Open your jobs",
                "Shows your Blacksmith and Angler levels. Blacksmith: crafting a weapon can forge it into a higher tier. Angler: better fishing results and a bigger reeling zone.", "/job", false);
        h("tournament", "/tournament", "Fishing tournament status",
                "Shows the running fishing tournament and its top catches, or when the next one starts. The best score wins fragments.", "/tournament", false);
        h("quests", "/quests", "Open your daily and weekly quests",
                "Shows today's daily quests and this week's weekly quests, with your progress and when they reset. Rewards are paid automatically the moment you finish a quest, and finishing every quest of a set gives a bonus.", "/quests", false);
        h("bestiary", "/bestiary", "Open the fish bestiary",
                "Lists all 100 fish species. Species you have not caught show a hint about where to find them. Discovering species gives Angler XP and milestone rewards.", "/bestiary", false);
        h("title", "/title", "Choose your title",
                "Opens the title list. Titles unlock from your jobs, fishing, bestiary, boss and dragon progress. The one you equip shows next to your name in chat and the tab list.", "/title", false);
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
                "Click an item in your own inventory to add it, with its custom data. Left-click an entry for +5% chance, right-click for -5%, shift-click to change rarity, press Q to remove it. Use the two buttons at the bottom to switch between dragon loot and warden loot.", "/wyrmfall loot", true);
        h("fragloot", "/wyrmfall fragloot", "Edit fragment rewards",
                "Same as the loot editor but for fragment rewards, with tabs for End and Dragon. Left/right-click changes weight, shift-click doubles the amount, Q removes.", "/wyrmfall fragloot", true);
        h("totem", "/wyrmfall totem", "Build a ruin where you stand",
                "Builds a ruin with a totem at your position. Natural ruins only appear in newly generated chunks, so use this to test or place one by hand.", "/wyrmfall totem", true);
        h("bosstotem", "/wyrmfall bosstotem", "Build a boss totem in front of you",
                "Builds a boss totem two blocks in front of you. Natural boss totems appear inside vanilla structures such as strongholds, pyramids and villages.", "/wyrmfall bosstotem", true);
        h("locate", "/wyrmfall locate", "List the nearest totems",
                "Lists the 5 nearest totems in your world with their coordinates and whether they are boss totems or ruin totems.", "/wyrmfall locate", true);
        h("tier", "/wyrmfall tier <0-4>", "Set the tier of your held weapon", "Sets the weapon tier of the item in your main hand for testing. 0 none, 4 Legendary.", "/wyrmfall tier 3", true);
        h("tournamentctl", "/wyrmfall tournament <start|stop>", "Start or stop a fishing tournament", "Starts a tournament right now, or stops the running one without rewards.", "/wyrmfall tournament start", true);
        h("questreset", "/wyrmfall questreset", "Reset your own quests", "Clears your quest progress so today's and this week's quests start over. For testing.", "/wyrmfall questreset", true);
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
                    "Fragments: /fragment opens the menu. Opening one costs XP levels and gives a reward.",
                    "Power level: /power shows yours. Totem monsters and bosses scale to the average power of the players nearby.",
                    "Boss totems: found inside vanilla structures. They hold a single scaled boss with a boss bar and drop better fragments. The boss is random: Ruin Tyrant (ground slams), Storm Caller (lightning), Soul Reaper (drains and heals), Rampager (charges) or Hollow King (shield phases). Totem monsters glow so you can tell them from normal mobs.",
                    "Leaderboard: /leaderboard ranks power, dragon kills, dragon damage, totems and bosses.",
                    "Warden: the Warden is a boss with a health bar, health that scales with player power, and its own loot. A shrieker gives several escalating warnings that weaken you before it summons one, and summons have a cooldown. Once awake it rolls random events like the dragon, and below 25% health it enrages with meteors and sonic pulses.",
                    "Jobs: /job shows your Blacksmith and Angler levels. Crafting weapons raises Blacksmith, and a higher level means a better chance to forge Fine, Superior, Masterwork or Legendary weapons that hit harder.",
                    "Boss loot: totem bosses drop their own weapons with a tier and Advanced Enchantments. A bad-luck counter guarantees a Masterwork or better every few kills.",
                    "Fishing: catching a fish starts a reeling minigame. Right-click when the marker on the action bar is over the green zone. A tournament runs every hour and the best score wins fragments.",
                    "Bestiary: /bestiary lists 100 fish species. Where and when you fish decides what you can catch, and discovering species earns rewards.",
                    "Titles: /title lets you equip a title you earned, shown next to your name in chat and the tab list.",
                    "Quests: /quests shows 3 daily and 3 weekly quests that are the same for everyone. Rewards are paid automatically, and clearing a whole set gives a bonus."))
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
            if (admin) options.addAll(List.of("add", "remove", "list", "spawn", "event", "loot", "fragloot", "totem", "bosstotem", "locate", "give", "tier", "tournament", "questreset", "reload"));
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
        if (c.getName().equals("quests")) {
            if (s instanceof Player p) openQuests(p);
            return true;
        }
        if (c.getName().equals("bestiary")) {
            if (!getConfig().getBoolean("fishing.enabled", true)) s.sendMessage(text("Fishing features are turned off.", NamedTextColor.GRAY));
            else if (s instanceof Player p) openDex(p, 0);
            return true;
        }
        if (c.getName().equals("title")) {
            if (s instanceof Player p) openTitles(p);
            return true;
        }
        if (c.getName().equals("job")) {
            if (s instanceof Player p) openJobs(p);
            return true;
        }
        if (c.getName().equals("tournament")) {
            showTournament(s);
            return true;
        }
        if (c.getName().equals("power")) {
            if (s instanceof Player p) showPower(p);
            return true;
        }
        if (c.getName().equals("leaderboard")) {
            if (s instanceof Player p) openBoard(p, args.length > 0 ? args[0].toLowerCase() : "power");
            return true;
        }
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
                for (World w : Bukkit.getWorlds()) {
                    for (EnderDragon d : w.getEntitiesByClass(EnderDragon.class)) startRoll(d);
                    for (Warden wd : w.getEntitiesByClass(Warden.class)) startRoll(wd);
                }
                s.sendMessage("Event roll requested (players must have hit the dragon).");
            }
            case "loot" -> {
                if (s instanceof Player p) {
                    Editor ed = new Editor();
                    ed.inv = Bukkit.createInventory(ed, 54, text("Loot Editor", NamedTextColor.DARK_RED));
                    drawEditor(ed);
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
            case "bosstotem" -> {
                if (s instanceof Player p) {
                    Location at = p.getLocation().add(p.getLocation().getDirection().setY(0).normalize().multiply(2));
                    buildBossTotem(p.getWorld(), at.getBlockX(), at.getBlockY(), at.getBlockZ());
                    s.sendMessage("Boss totem built.");
                }
            }
            case "locate" -> {
                if (s instanceof Player p) {
                    List<String> keys = totems.keySet().stream().filter(k -> k.startsWith(p.getWorld().getName() + ","))
                            .sorted(Comparator.comparingDouble(k -> totemDistance(p, k))).limit(5).toList();
                    if (keys.isEmpty()) s.sendMessage("No totems in this world yet.");
                    for (String k : keys) {
                        String[] a = k.split(",");
                        s.sendMessage((bossTotems.contains(k) ? "Boss totem" : "Ruin totem") + " at " + a[1] + " " + a[2] + " " + a[3]
                                + " (" + Math.round(totemDistance(p, k)) + " blocks away)");
                    }
                }
            }
            case "tier" -> {
                if (s instanceof Player p && args.length > 1) {
                    int t = Math.max(0, Math.min(4, Integer.parseInt(args[1])));
                    p.getInventory().setItemInMainHand(applyTier(p.getInventory().getItemInMainHand().clone(), t, null));
                    s.sendMessage("Tier set to " + t + ".");
                } else return false;
            }
            case "tournament" -> {
                if (args.length > 1 && args[1].equalsIgnoreCase("start")) { if (tourEnd == 0) startTournament(); }
                else if (args.length > 1 && args[1].equalsIgnoreCase("stop")) stopTournament();
                else return false;
            }
            case "questreset" -> {
                if (s instanceof Player p) {
                    Stats st = stat(p.getUniqueId());
                    st.daily.reset(""); st.weekly.reset("");
                    statsDirty = true;
                    s.sendMessage("Your quests were reset and re-rolled.");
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

package com.quake;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.GameMode;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.util.Vector;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

public class QuakePlugin extends JavaPlugin implements Listener {

    // ================= SETTINGS (change these numbers to tune the game) =================
    static final int MATCH_SECONDS = 300;          // match length: 5 minutes
    static final int READY_NEEDED = 5;             // players who must type /quake ready to start the countdown
    static final int COUNTDOWN_SECONDS = 30;       // countdown before the match starts
    static final int SPEED_LEVEL = 1;              // 0 = Speed I, 1 = Speed II, 2 = Speed III
    static final double ARROW_SPEED = 3.5;         // how fast arrows fly
    static final double ARROW_DAMAGE = 10.0;       // 20 = full health, so 10 = two hits to kill
    static final long SHOT_DELAY_MS = 1500;        // time between shots (1.5 seconds)
    static final long DASH_DELAY_MS = 1500;        // dash cooldown (1.5 seconds)
    static final double DASH_POWER = 1.8;          // how far the dash throws you
    static final boolean SNEAK_DASH = true;        // true = the sneak button also dashes (handy on phones)
    static final long SPAWN_PROTECTION_MS = 3000;  // safe time after respawn
    static final int ARENA_RADIUS = 40;            // arena size around world spawn
    static final int BOUNDARY_RADIUS = 150;        // go farther than this from world spawn and you are brought back
    static final int FEED_TICKS = 80;              // kill feed line stays 4 seconds (20 ticks = 1 sec)
    static final NamedTextColor KILLER_COLOR = NamedTextColor.BLACK;
    static final NamedTextColor VICTIM_COLOR = NamedTextColor.RED;
    // Kill burst picks random colors from this list
    static final Color[] BURST_COLORS = {
            Color.RED, Color.ORANGE, Color.YELLOW, Color.LIME, Color.AQUA, Color.FUCHSIA, Color.WHITE
    };
    // ====================================================================================

    enum State { LOBBY, COUNTDOWN, RUNNING }

    State state = State.LOBBY;
    int countdownLeft = COUNTDOWN_SECONDS;

    final Map<UUID, Integer> kills = new HashMap<>();
    final Map<UUID, Integer> streaks = new HashMap<>();   // kills in a row without dying
    final Map<UUID, Long> lastShot = new HashMap<>();
    final Map<UUID, Long> lastDash = new HashMap<>();
    final Map<UUID, Long> protectedUntil = new HashMap<>();
    final Set<UUID> arrows = new HashSet<>();
    final Set<UUID> ready = new HashSet<>();
    final Set<UUID> inMatch = new HashSet<>();
    final List<BossBar> feed = new ArrayList<>();
    final Random random = new Random();

    Scoreboard board;
    Objective objective;
    int timeLeft = MATCH_SECONDS;

    @Override
    public void onEnable() {
        board = Bukkit.getScoreboardManager().getNewScoreboard();
        objective = board.registerNewObjective("quake", Criteria.DUMMY, Component.text("QUAKE LOBBY"));
        objective.setDisplaySlot(DisplaySlot.SIDEBAR);

        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
        Bukkit.getScheduler().runTaskTimer(this, this::cooldownBars, 2L, 2L);

        for (Player p : Bukkit.getOnlinePlayers()) {
            toLobby(p);
        }
        updateBoard();
    }

    // ================= COMMANDS =================
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!cmd.getName().equalsIgnoreCase("quake")) {
            return false;
        }
        String sub = args.length > 0 ? args[0].toLowerCase() : "";
        boolean admin = sender.hasPermission("quake.admin");

        switch (sub) {
            case "ready": {
                if (!(sender instanceof Player p)) {
                    sender.sendMessage("Only players can use this.");
                    return true;
                }
                if (state == State.RUNNING) {
                    msg(p, "A match is running. Wait for the next one.", NamedTextColor.YELLOW);
                    return true;
                }
                if (!ready.add(p.getUniqueId())) {
                    msg(p, "You are already ready.", NamedTextColor.YELLOW);
                    return true;
                }
                if (state == State.COUNTDOWN) {
                    broadcast(p.getName() + " joined the match (" + ready.size() + " ready)", NamedTextColor.GREEN);
                } else {
                    broadcast(p.getName() + " is ready (" + ready.size() + "/" + READY_NEEDED + ")", NamedTextColor.GREEN);
                    if (ready.size() >= READY_NEEDED) {
                        startCountdown();
                    }
                }
                updateBoard();
                return true;
            }
            case "unready": {
                if (!(sender instanceof Player p)) {
                    sender.sendMessage("Only players can use this.");
                    return true;
                }
                if (!ready.remove(p.getUniqueId())) {
                    msg(p, "You were not ready.", NamedTextColor.YELLOW);
                    return true;
                }
                broadcast(p.getName() + " is not ready anymore (" + ready.size() + "/" + READY_NEEDED + ")", NamedTextColor.YELLOW);
                if (state == State.COUNTDOWN && ready.size() < READY_NEEDED) {
                    cancelCountdown();
                }
                updateBoard();
                return true;
            }
            case "start": {
                if (!admin) {
                    sender.sendMessage(Component.text("Only ops can do that.", NamedTextColor.RED));
                    return true;
                }
                if (state == State.RUNNING) {
                    sender.sendMessage(Component.text("A match is already running.", NamedTextColor.YELLOW));
                    return true;
                }
                if (Bukkit.getOnlinePlayers().isEmpty()) {
                    sender.sendMessage(Component.text("Nobody is online.", NamedTextColor.YELLOW));
                    return true;
                }
                startMatch(new ArrayList<>(Bukkit.getOnlinePlayers()));
                return true;
            }
            case "stop": {
                if (!admin) {
                    sender.sendMessage(Component.text("Only ops can do that.", NamedTextColor.RED));
                    return true;
                }
                if (state == State.RUNNING) {
                    endRound();
                } else if (state == State.COUNTDOWN) {
                    ready.clear();
                    cancelCountdown();
                } else {
                    sender.sendMessage(Component.text("Nothing to stop.", NamedTextColor.YELLOW));
                }
                return true;
            }
            case "setlobby": {
                if (!admin) {
                    sender.sendMessage(Component.text("Only ops can do that.", NamedTextColor.RED));
                    return true;
                }
                if (!(sender instanceof Player p)) {
                    sender.sendMessage("Only players can use this.");
                    return true;
                }
                Location l = p.getLocation();
                FileConfiguration cfg = getConfig();
                cfg.set("lobby.world", l.getWorld().getName());
                cfg.set("lobby.x", l.getX());
                cfg.set("lobby.y", l.getY());
                cfg.set("lobby.z", l.getZ());
                cfg.set("lobby.yaw", (double) l.getYaw());
                cfg.set("lobby.pitch", (double) l.getPitch());
                saveConfig();
                msg(p, "Lobby set to your position.", NamedTextColor.GREEN);
                return true;
            }
            default: {
                sender.sendMessage(Component.text("Commands: /quake ready, /quake unready", NamedTextColor.GOLD));
                if (admin) {
                    sender.sendMessage(Component.text("Ops: /quake start, /quake stop, /quake setlobby", NamedTextColor.GOLD));
                }
                return true;
            }
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            List<String> out = new ArrayList<>(List.of("ready", "unready"));
            if (sender.hasPermission("quake.admin")) {
                out.addAll(List.of("start", "stop", "setlobby"));
            }
            return out;
        }
        return List.of();
    }

    void msg(Player p, String text, NamedTextColor color) {
        p.sendMessage(Component.text(text, color));
    }

    void broadcast(String text, NamedTextColor color) {
        Bukkit.getServer().sendMessage(Component.text(text, color));
    }

    // ================= COUNTDOWN =================
    void startCountdown() {
        state = State.COUNTDOWN;
        countdownLeft = COUNTDOWN_SECONDS;
        broadcast("Match starts in " + COUNTDOWN_SECONDS + " seconds! Type /quake ready to join.", NamedTextColor.GOLD);
        showCountdown();
    }

    void cancelCountdown() {
        state = State.LOBBY;
        broadcast("Countdown cancelled: not enough ready players.", NamedTextColor.RED);
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.clearTitle();
        }
        updateBoard();
    }

    // Big number in the middle of every lobby player's screen
    void showCountdown() {
        NamedTextColor color = countdownLeft <= 5 ? NamedTextColor.RED : NamedTextColor.GOLD;
        Title.Times times = Title.Times.times(Duration.ZERO, Duration.ofMillis(1100), Duration.ZERO);
        Title title = Title.title(
                Component.text(String.valueOf(countdownLeft), color, TextDecoration.BOLD),
                Component.text("Match starting - type /quake ready to join", NamedTextColor.YELLOW),
                times);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (inMatch.contains(p.getUniqueId())) {
                continue;
            }
            p.showTitle(title);
            if (countdownLeft <= 5) {
                p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1f, 1f);
            }
        }
    }

    // ================= EVERY SECOND =================
    void tick() {
        Location lobby = lobbyLocation();

        if (state == State.COUNTDOWN) {
            countdownLeft--;
            if (countdownLeft <= 0) {
                List<Player> players = new ArrayList<>();
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (ready.contains(p.getUniqueId())) {
                        players.add(p);
                    }
                }
                if (players.isEmpty()) {
                    cancelCountdown();
                } else {
                    startMatch(players);
                }
            } else {
                showCountdown();
            }
        } else if (state == State.RUNNING) {
            timeLeft--;
            if (timeLeft <= 0) {
                endRound();
            }
        }

        if (state == State.RUNNING) {
            Location c = arenaCenter();
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (!inMatch.contains(p.getUniqueId())) {
                    continue;
                }
                Location l = p.getLocation();
                if (l.getWorld() != c.getWorld()
                        || Math.hypot(l.getX() - c.getX(), l.getZ() - c.getZ()) > BOUNDARY_RADIUS
                        || l.getY() < c.getY() - 60) {
                    respawn(p);
                }
            }
        }

        // Lobby players who fall out of the world go back to the lobby
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (inMatch.contains(p.getUniqueId())) {
                continue;
            }
            Location l = p.getLocation();
            if (l.getWorld() != lobby.getWorld() || l.getY() < lobby.getY() - 60) {
                p.teleport(lobby);
            }
        }
        updateBoard();
    }

    // Reload bar (experience bar) for the shot, action bar text for the dash
    void cooldownBars() {
        if (state != State.RUNNING) {
            return;
        }
        long now = System.currentTimeMillis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID id = p.getUniqueId();
            if (!inMatch.contains(id)) {
                continue;
            }
            keepHoeOnly(p);
            double shotDone = (now - lastShot.getOrDefault(id, 0L)) / (double) SHOT_DELAY_MS;
            p.setExp((float) Math.max(0.0, Math.min(1.0, shotDone)));

            long dashLeft = DASH_DELAY_MS - (now - lastDash.getOrDefault(id, 0L));
            if (dashLeft <= 0) {
                p.sendActionBar(Component.text("DASH READY", NamedTextColor.GREEN, TextDecoration.BOLD));
            } else {
                p.sendActionBar(Component.text(String.format(Locale.ROOT, "DASH %.1fs", dashLeft / 1000.0),
                        NamedTextColor.GRAY));
            }
        }
    }

    void updateBoard() {
        for (String entry : new ArrayList<>(board.getEntries())) {
            board.resetScores(entry);
        }
        if (state == State.RUNNING) {
            String time = String.format("%d:%02d", timeLeft / 60, timeLeft % 60);
            objective.displayName(Component.text("QUAKE  " + time, NamedTextColor.GOLD, TextDecoration.BOLD));
            int best = 0;
            for (UUID id : inMatch) {
                best = Math.max(best, kills.getOrDefault(id, 0));
            }
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (inMatch.contains(p.getUniqueId())) {
                    int score = kills.getOrDefault(p.getUniqueId(), 0);
                    objective.getScore(p.getName()).setScore(score);
                    // Leader glow: whoever has the most kills shines (ties all shine)
                    p.setGlowing(best > 0 && score == best);
                }
            }
        } else {
            objective.displayName(Component.text("QUAKE LOBBY", NamedTextColor.GOLD, TextDecoration.BOLD));
            objective.getScore("Ready: " + ready.size() + "/" + READY_NEEDED).setScore(2);
            objective.getScore("Online: " + Bukkit.getOnlinePlayers().size()).setScore(1);
            objective.getScore("Type /quake ready").setScore(0);
        }
    }

    // ================= MATCH START / END =================
    void startMatch(Collection<Player> players) {
        state = State.RUNNING;
        ready.clear();
        inMatch.clear();
        kills.clear();
        streaks.clear();
        lastShot.clear();
        lastDash.clear();
        timeLeft = MATCH_SECONDS;

        for (Player p : players) {
            inMatch.add(p.getUniqueId());
            kills.put(p.getUniqueId(), 0);
        }
        for (Player p : players) {
            p.clearTitle();
            setupMatchPlayer(p);
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!inMatch.contains(p.getUniqueId())) {
                msg(p, "A match has started. You will join the next one.", NamedTextColor.YELLOW);
            }
        }
        Bukkit.getServer().showTitle(Title.title(
                Component.text("GO!", NamedTextColor.GREEN, TextDecoration.BOLD),
                Component.text("Get the most kills", NamedTextColor.YELLOW)));
        updateBoard();
    }

    void endRound() {
        List<Player> players = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (inMatch.contains(p.getUniqueId())) {
                players.add(p);
            }
        }
        players.sort((a, b) -> kills.getOrDefault(b.getUniqueId(), 0) - kills.getOrDefault(a.getUniqueId(), 0));

        int best = players.isEmpty() ? 0 : kills.getOrDefault(players.get(0).getUniqueId(), 0);
        List<String> winners = new ArrayList<>();
        if (best > 0) {
            for (Player p : players) {
                if (kills.getOrDefault(p.getUniqueId(), 0) == best) {
                    winners.add(p.getName());
                }
            }
        }

        Component big;
        Component small;
        if (winners.isEmpty()) {
            big = Component.text("NO WINNER", NamedTextColor.GRAY, TextDecoration.BOLD);
            small = Component.text("Nobody got a kill", NamedTextColor.YELLOW);
        } else {
            big = Component.text("WINNER: " + String.join(", ", winners), NamedTextColor.GOLD, TextDecoration.BOLD);
            small = Component.text(best + " kills", NamedTextColor.YELLOW);
        }
        Bukkit.getServer().showTitle(Title.title(big, small));

        // Top 3 in chat
        Component top = Component.text("----- TOP 3 -----", NamedTextColor.GOLD, TextDecoration.BOLD);
        NamedTextColor[] medal = {NamedTextColor.GOLD, NamedTextColor.GRAY, NamedTextColor.RED};
        for (int i = 0; i < Math.min(3, players.size()); i++) {
            Player p = players.get(i);
            top = top.append(Component.newline())
                    .append(Component.text((i + 1) + ". " + p.getName() + " - "
                            + kills.getOrDefault(p.getUniqueId(), 0) + " kills", medal[i]));
        }
        Bukkit.getServer().sendMessage(top);

        returnToLobby();
    }

    void returnToLobby() {
        state = State.LOBBY;
        ready.clear();
        inMatch.clear();
        kills.clear();
        streaks.clear();
        for (BossBar b : feed) {
            Bukkit.getServer().hideBossBar(b);
        }
        feed.clear();
        for (Player p : Bukkit.getOnlinePlayers()) {
            toLobby(p);
        }
        updateBoard();
    }

    void checkEmptyMatch() {
        if (state == State.RUNNING && inMatch.isEmpty()) {
            returnToLobby();
        }
    }

    // ================= PLAYER SETUP =================
    void toLobby(Player p) {
        p.setGlowing(false);
        p.setScoreboard(board);
        p.setGameMode(GameMode.ADVENTURE);
        p.getInventory().clear();
        p.removePotionEffect(PotionEffectType.SPEED);
        p.setHealth(20);
        p.setFoodLevel(20);
        p.setFireTicks(0);
        p.setFallDistance(0);
        p.setExp(0);
        p.setLevel(0);
        p.setVelocity(new Vector(0, 0, 0));
        p.teleport(lobbyLocation());
    }

    void setupMatchPlayer(Player p) {
        kills.putIfAbsent(p.getUniqueId(), 0);
        p.setScoreboard(board);
        p.setGameMode(GameMode.ADVENTURE);
        p.getInventory().clear();
        p.getInventory().setItem(0, makeHoe());
        p.getInventory().setHeldItemSlot(0);
        p.setFoodLevel(20);
        p.setLevel(0);
        p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, PotionEffect.INFINITE_DURATION,
                SPEED_LEVEL, false, false, false));
        respawn(p);
    }

    ItemStack makeHoe() {
        ItemStack hoe = new ItemStack(Material.IRON_HOE);
        ItemMeta meta = hoe.getItemMeta();
        meta.displayName(Component.text("Quake Hoe", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
        meta.setUnbreakable(true);
        hoe.setItemMeta(meta);
        return hoe;
    }

    // Some maps hand out their own bow. In a match the hoe is the only weapon.
    void keepHoeOnly(Player p) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack item = inv.getItem(i);
            if (item != null && (item.getType() == Material.BOW || item.getType() == Material.CROSSBOW)) {
                inv.setItem(i, null);
            }
        }
        if (!isHoe(inv.getItem(0))) {
            inv.setItem(0, makeHoe());
            inv.setHeldItemSlot(0);
        }
    }

    boolean isHoe(ItemStack item) {
        return item != null && item.getType().name().endsWith("_HOE");
    }

    Location arenaCenter() {
        return Bukkit.getWorlds().get(0).getSpawnLocation();
    }

    // Lobby spot: set with /quake setlobby, otherwise the world spawn
    Location lobbyLocation() {
        FileConfiguration cfg = getConfig();
        String worldName = cfg.getString("lobby.world");
        if (worldName != null) {
            World w = Bukkit.getWorld(worldName);
            if (w != null) {
                return new Location(w, cfg.getDouble("lobby.x"), cfg.getDouble("lobby.y"), cfg.getDouble("lobby.z"),
                        (float) cfg.getDouble("lobby.yaw"), (float) cfg.getDouble("lobby.pitch"));
            }
        }
        Location c = arenaCenter();
        World w = c.getWorld();
        int y = w.getHighestBlockYAt(c.getBlockX(), c.getBlockZ()) + 1;
        return new Location(w, c.getBlockX() + 0.5, y, c.getBlockZ() + 0.5);
    }

    Location randomSpot() {
        Location c = arenaCenter();
        World w = c.getWorld();
        double angle = random.nextDouble() * Math.PI * 2;
        double dist = Math.sqrt(random.nextDouble()) * (ARENA_RADIUS - 5);
        int x = (int) Math.floor(c.getX() + Math.cos(angle) * dist);
        int z = (int) Math.floor(c.getZ() + Math.sin(angle) * dist);
        Block b = w.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        if (b.isLiquid()) {
            return null;
        }
        return new Location(w, x + 0.5, b.getY() + 1, z + 0.5);
    }

    // Picks the spot farthest from every other player, so nobody can camp a spawn.
    void respawn(Player p) {
        Location best = null;
        double bestDistance = -1;
        for (int i = 0; i < 12; i++) {
            Location spot = randomSpot();
            if (spot == null) {
                continue;
            }
            double nearest = 1000000;
            for (Player o : Bukkit.getOnlinePlayers()) {
                if (o.equals(p) || o.getWorld() != spot.getWorld() || !inMatch.contains(o.getUniqueId())) {
                    continue;
                }
                nearest = Math.min(nearest, o.getLocation().distance(spot));
            }
            if (nearest > bestDistance) {
                bestDistance = nearest;
                best = spot;
            }
        }
        if (best == null) {
            best = arenaCenter();
        }
        p.teleport(best);
        p.setVelocity(new Vector(0, 0, 0));
        p.setHealth(20);
        p.setFallDistance(0);
        p.setFireTicks(0);
        protectedUntil.put(p.getUniqueId(), System.currentTimeMillis() + SPAWN_PROTECTION_MS);
    }

    // ================= SHOOTING AND DASHING =================
    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player p = e.getPlayer();
        if (state != State.RUNNING || !inMatch.contains(p.getUniqueId())) {
            return;
        }
        if (!isHoe(p.getInventory().getItemInMainHand())) {
            return;
        }
        Action a = e.getAction();
        if (a == Action.LEFT_CLICK_AIR || a == Action.LEFT_CLICK_BLOCK) {
            e.setCancelled(true);
            shoot(p);
        } else if (a == Action.RIGHT_CLICK_AIR || a == Action.RIGHT_CLICK_BLOCK) {
            e.setCancelled(true);
            dash(p);
        }
    }

    // Sneak button = dash (phones have a sneak button on screen)
    @EventHandler
    public void onSneak(PlayerToggleSneakEvent e) {
        if (!SNEAK_DASH || !e.isSneaking()) {
            return;
        }
        Player p = e.getPlayer();
        if (state != State.RUNNING || !inMatch.contains(p.getUniqueId())) {
            return;
        }
        dash(p);
    }

    void shoot(Player p) {
        long now = System.currentTimeMillis();
        if (now - lastShot.getOrDefault(p.getUniqueId(), 0L) < SHOT_DELAY_MS) {
            return;
        }
        lastShot.put(p.getUniqueId(), now);
        p.setExp(0f);

        Vector dir = p.getEyeLocation().getDirection();
        Arrow arrow = p.launchProjectile(Arrow.class, dir.clone().multiply(ARROW_SPEED));
        arrow.setGravity(false);
        arrow.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
        arrows.add(arrow.getUniqueId());
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_ARROW_SHOOT, 1f, 1.5f);

        Bukkit.getScheduler().runTaskLater(this, () -> {
            arrows.remove(arrow.getUniqueId());
            arrow.remove();
        }, 60L);
    }

    void dash(Player p) {
        long now = System.currentTimeMillis();
        if (now - lastDash.getOrDefault(p.getUniqueId(), 0L) < DASH_DELAY_MS) {
            return;
        }
        lastDash.put(p.getUniqueId(), now);

        Vector v = p.getEyeLocation().getDirection().multiply(DASH_POWER);
        if (v.getY() < 0.4 && p.isOnGround()) {
            v.setY(0.4);
        }
        p.setVelocity(v);
        p.setFallDistance(0);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1f, 1f);
        p.getWorld().spawnParticle(Particle.CLOUD, p.getLocation(), 12, 0.3, 0.1, 0.3, 0.02);
    }

    // ================= DAMAGE AND KILLS =================
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player victim)) {
            return;
        }
        boolean playing = state == State.RUNNING && inMatch.contains(victim.getUniqueId());

        if (e.getCause() == EntityDamageEvent.DamageCause.VOID) {
            e.setCancelled(true);
            if (playing) {
                respawn(victim);
            } else {
                victim.teleport(lobbyLocation());
            }
            return;
        }
        if (playing
                && e instanceof EntityDamageByEntityEvent byEntity
                && byEntity.getDamager() instanceof Arrow arrow
                && arrows.contains(arrow.getUniqueId())) {
            e.setCancelled(true);
            arrows.remove(arrow.getUniqueId());
            arrow.remove();

            if (!(arrow.getShooter() instanceof Player shooter) || shooter.equals(victim)) {
                return;
            }
            if (protectedUntil.getOrDefault(victim.getUniqueId(), 0L) > System.currentTimeMillis()) {
                return;
            }
            double newHealth = victim.getHealth() - ARROW_DAMAGE;
            if (newHealth <= 0) {
                kill(shooter, victim);
            } else {
                victim.setHealth(newHealth);
                victim.getWorld().playSound(victim.getLocation(), Sound.ENTITY_PLAYER_HURT, 1f, 1f);
            }
            return;
        }
        // Everything else (falling, fists, explosions, fire, lobby) does no damage.
        e.setCancelled(true);
    }

    void kill(Player killer, Player victim) {
        kills.merge(killer.getUniqueId(), 1, Integer::sum);
        burst(victim.getLocation().add(0, 1, 0));
        addFeed(killer.getName(), victim.getName());
        countStreak(killer, victim);
        killer.playSound(killer.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1f);
        respawn(victim);
        updateBoard();
    }

    // Announces 3, 5, 7 and 10+ kills in a row, and who ended a streak.
    void countStreak(Player killer, Player victim) {
        Integer lost = streaks.remove(victim.getUniqueId());
        if (lost != null && lost >= 3) {
            broadcast(killer.getName() + " ended " + victim.getName() + "'s streak of " + lost + "!", NamedTextColor.AQUA);
        }

        int streak = streaks.merge(killer.getUniqueId(), 1, Integer::sum);
        String title;
        if (streak == 3) {
            title = "is on a KILLING SPREE";
        } else if (streak == 5) {
            title = "is on a RAMPAGE";
        } else if (streak == 7) {
            title = "is UNSTOPPABLE";
        } else if (streak >= 10) {
            title = "is GODLIKE";
        } else {
            return;
        }
        broadcast(killer.getName() + " " + title + "! (" + streak + " kills in a row)", NamedTextColor.GOLD);
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.playSound(p.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 0.4f, 1.4f);
        }
    }

    // Big firework rocket burst on the dead player, random bright colors.
    // Damage is cancelled by onDamage, so it is visual only.
    void burst(Location loc) {
        Color c1 = BURST_COLORS[random.nextInt(BURST_COLORS.length)];
        Color c2 = BURST_COLORS[random.nextInt(BURST_COLORS.length)];
        Firework fw = loc.getWorld().spawn(loc, Firework.class);
        FireworkMeta meta = fw.getFireworkMeta();
        meta.addEffect(FireworkEffect.builder()
                .with(FireworkEffect.Type.BALL_LARGE)
                .withColor(c1, c2)
                .withFade(Color.WHITE)
                .trail(true)
                .flicker(true)
                .build());
        meta.addEffect(FireworkEffect.builder()
                .with(FireworkEffect.Type.STAR)
                .withColor(c2)
                .build());
        meta.setPower(0);
        fw.setFireworkMeta(meta);
        fw.detonate();
    }

    // ================= KILL FEED (top middle, uses boss bars) =================
    void addFeed(String killer, String victim) {
        Component text = Component.text(killer, KILLER_COLOR, TextDecoration.BOLD)
                .append(Component.text("  >>  ", NamedTextColor.GRAY))
                .append(Component.text(victim, VICTIM_COLOR, TextDecoration.BOLD));
        BossBar bar = BossBar.bossBar(text, 0f, BossBar.Color.WHITE, BossBar.Overlay.PROGRESS);
        feed.add(bar);
        Bukkit.getServer().showBossBar(bar);
        if (feed.size() > 4) {
            BossBar old = feed.remove(0);
            Bukkit.getServer().hideBossBar(old);
        }
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (feed.remove(bar)) {
                Bukkit.getServer().hideBossBar(bar);
            }
        }, FEED_TICKS);
    }

    // ================= OTHER RULES =================
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        toLobby(p);
        if (state == State.RUNNING) {
            msg(p, "A match is running. You will join the next one. Type /quake ready when it ends.", NamedTextColor.YELLOW);
        } else {
            msg(p, "Welcome to Quake! Type /quake ready to join the next match.", NamedTextColor.GOLD);
        }
        updateBoard();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        kills.remove(id);
        streaks.remove(id);
        lastShot.remove(id);
        lastDash.remove(id);
        protectedUntil.remove(id);
        ready.remove(id);
        inMatch.remove(id);
        board.resetScores(p.getName());
        if (state == State.COUNTDOWN && ready.size() < READY_NEEDED) {
            cancelCountdown();
        }
        Bukkit.getScheduler().runTask(this, this::checkEmptyMatch);
    }

    @EventHandler
    public void onHit(ProjectileHitEvent e) {
        if (e.getEntity() instanceof Arrow a && arrows.contains(a.getUniqueId()) && e.getHitEntity() == null) {
            arrows.remove(a.getUniqueId());
            a.remove();
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        e.setKeepInventory(true);
        e.getDrops().clear();
        e.setDroppedExp(0);
    }

    @EventHandler
    public void onRespawnEvent(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(this, () -> {
            if (state == State.RUNNING && inMatch.contains(p.getUniqueId())) {
                setupMatchPlayer(p);
            } else {
                toLobby(p);
            }
        });
    }

    @EventHandler
    public void onFood(FoodLevelChangeEvent e) {
        e.setCancelled(true);
    }

    @EventHandler
    public void onBreak(BlockBreakEvent e) {
        e.setCancelled(true);
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent e) {
        e.setCancelled(true);
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        e.setCancelled(true);
    }

    @EventHandler
    public void onSwap(PlayerSwapHandItemsEvent e) {
        e.setCancelled(true);
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent e) {
        e.setCancelled(true);
    }

    @EventHandler
    public void onMobSpawn(CreatureSpawnEvent e) {
        if (e.getSpawnReason() == CreatureSpawnEvent.SpawnReason.NATURAL) {
            e.setCancelled(true);
        }
    }
}

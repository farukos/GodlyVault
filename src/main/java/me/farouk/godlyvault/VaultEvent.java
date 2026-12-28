package me.farouk.godlyvault;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.FaceAttachable;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;

import java.io.File;
import java.io.IOException;
import java.util.*;

public final class VaultEvent {
    public enum State { NONE, BUILDING, IDLE, RUNNING, UNDOING, DIRTY }

    public static final class Member {
        final Tier tier;
        String receipt = "free";
        boolean inside;          // has been teleported in
        boolean finished;
        int segment;             // checkpoint: the level you are in
        int best;                // furthest reached, for titles
        Location back;
        GameMode mode = GameMode.SURVIVAL;
        Member(Tier tier) { this.tier = tier; }
    }

    public record Cell(int x, int y, int z) {
        static Cell of(Block b) { return new Cell(b.getX(), b.getY(), b.getZ()); }
    }
    public record Button(Tier tier, int level, String kind) {}
    public record Node(Tier tier, Cell cell, Material material) {}

    private final GodlyVaultPlugin plugin;
    private final File stateFile, snapshotFile;
    private YamlConfiguration state = new YamlConfiguration();

    private State status = State.NONE;
    private boolean locked;
    private World world;
    private int ox, oy, oz;

    final Map<UUID, Member> members = new HashMap<>();
    final Set<UUID> teleporting = new HashSet<>();
    final Map<Cell, Button> buttons = new HashMap<>();
    final Map<Cell, Node> nodes = new HashMap<>();
    private final Set<Cell> mined = new HashSet<>();
    private final Set<String> pressed = new HashSet<>();   // "easy:1"
    private final Set<String> openGates = new HashSet<>(); // "easy:0"
    private final Map<String, Long> sealTimes = new HashMap<>();
    private BossBar bar;
    private long endsAt;
    private int ticks;

    VaultEvent(GodlyVaultPlugin plugin) {
        this.plugin = plugin;
        plugin.getDataFolder().mkdirs();
        stateFile = new File(plugin.getDataFolder(), "state.yml");
        snapshotFile = new File(plugin.getDataFolder(), "snapshot.bin.gz");
    }

    public State status() { return status; }
    public boolean built() { return status != State.NONE; }
    public boolean running() { return status == State.RUNNING; }
    public boolean locked() { return locked; }
    public void setLocked(boolean value) { locked = value; save(); }
    public World world() { return world; }

    public Member insideMember(Player p) {
        Member m = members.get(p.getUniqueId());
        return running() && m != null && m.inside ? m : null;
    }

    // ---------------------------------------------------------------- geometry

    public boolean inArena(Location l) {
        if (!built() || l.getWorld() != world) return false;
        int x = l.getBlockX() - ox, y = l.getBlockY() - oy, z = l.getBlockZ() - oz;
        return x >= 0 && x < Layout.SIZE_X && y >= 0 && y < Layout.SIZE_Y && z >= 0 && z < Layout.SIZE_Z;
    }

    public boolean inArena(Block b) { return inArena(b.getLocation()); }

    /** lane-local coordinates to a world block */
    private Block block(Tier tier, int x, int y, int z) {
        return world.getBlockAt(ox + 1 + tier.ordinal() * Layout.LANE_PITCH + x, oy + Layout.FLOOR_Y + y, oz + 1 + z);
    }

    public int localZ(Location l) { return l.getBlockZ() - oz - 1; }
    public double fallLine() { return oy + Layout.FLOOR_Y - 1.5; }
    public int platformFeet() { return oy + Layout.FLOOR_Y + 1; }

    public Location spawn(Tier tier, int segment) {
        String key = "spawns." + tier.key() + "." + segment;
        Location custom = readLocation(overrides().getString(key));
        if (custom != null) return custom;
        Location l = block(tier, 4, 1, Layout.SEG_Z[segment] + 1).getLocation().add(0.5, 0.05, 0.5);
        l.setYaw(0f); // facing +z, up the lane
        return l;
    }

    // ---------------------------------------------------------------- admin overrides

    private File overridesFile() { return new File(plugin.getDataFolder(), "overrides.yml"); }
    private YamlConfiguration overrides() { return YamlConfiguration.loadConfiguration(overridesFile()); }

    private void putOverride(String key, String value) throws IOException {
        YamlConfiguration y = overrides();
        y.set(key, value);
        y.save(overridesFile());
    }

    public boolean setSpawn(Tier tier, int level, Location l) throws IOException {
        if (!inArena(l)) return false;
        putOverride("spawns." + tier.key() + "." + Layout.LEVEL_SEG[level - 1], writeLocation(l));
        return true;
    }

    /** Re-binds a button ID to a button block the admin placed inside the arena. */
    public boolean setButton(String id, Block b) throws IOException {
        if (!inArena(b) || !Tag.BUTTONS.isTagged(b.getType())) return false;
        putOverride("buttons." + id.replace('.', '_'), b.getX() + "," + b.getY() + "," + b.getZ());
        indexArena();
        return true;
    }

    // ---------------------------------------------------------------- build / undo

    public String setOrigin(Location l) {
        if (status != State.NONE) return "A vault already exists. /undo it first.";
        state.set("origin", writeLocation(l));
        save();
        return "Origin set. The arena goes " + Layout.SIZE_X + " blocks +X, " + Layout.SIZE_Y + " up, "
                + Layout.SIZE_Z + " blocks +Z from here. Then run /gv build.";
    }

    public String build() {
        if (status != State.NONE) return "A vault already exists (" + status + "). /undo it first.";
        Location o = readLocation(state.getString("origin"));
        if (o == null) return "Run /gv setorigin first.";
        world = o.getWorld();
        ox = o.getBlockX(); oy = o.getBlockY(); oz = o.getBlockZ();
        if (oy < world.getMinHeight() || oy + Layout.SIZE_Y >= world.getMaxHeight()) return "Too close to the world height limit.";

        // Block states only are saved, so refuse anything that carries extra data we could not put back.
        forEachChunk((cx, cz) -> world.getChunkAt(cx, cz).load());
        status = State.IDLE; // lets inArena() work for the checks below
        String problem = null;
        for (int cx = ox >> 4; cx <= (ox + Layout.SIZE_X - 1) >> 4 && problem == null; cx++) {
            for (int cz = oz >> 4; cz <= (oz + Layout.SIZE_Z - 1) >> 4 && problem == null; cz++) {
                Chunk chunk = world.getChunkAt(cx, cz);
                for (var te : chunk.getTileEntities()) {
                    if (inArena(te.getLocation())) { problem = "block with data (" + te.getType() + ") at " + pretty(te.getLocation()); break; }
                }
                for (Entity e : chunk.getEntities()) {
                    if (problem == null && !(e instanceof Player) && !(e instanceof org.bukkit.entity.Item) && inArena(e.getLocation()))
                        problem = "entity (" + e.getType() + ") at " + pretty(e.getLocation());
                }
            }
        }
        status = State.NONE;
        if (problem != null) return "Not building: " + problem + ". Pick an empty area or move it.";

        try {
            Snapshot.capture(world, ox, oy, oz).save(snapshotFile);
        } catch (IOException e) {
            plugin.getLogger().severe("Snapshot failed: " + e);
            return "Could not write the snapshot, so nothing was changed.";
        }
        status = State.BUILDING;
        save();
        tickets(true);

        Map<Cell, BlockData> plan = new ArenaPlan().make();
        runBatched(Snapshot.volume(), i -> {
            int x = ox + Snapshot.dx(i), y = oy + Snapshot.dy(i), z = oz + Snapshot.dz(i);
            BlockData data = plan.get(new Cell(x, y, z));
            world.getBlockAt(x, y, z).setBlockData(data != null ? data : Material.AIR.createBlockData(), false);
        }, State.BUILDING, () -> {
            status = State.IDLE;
            indexArena();
            save();
            announce("§6The Godly Vault has risen. §7/gv join <easy|medium|hard>");
        });
        return "Snapshot saved. Building...";
    }

    public String undo() {
        if (status == State.NONE) return "There is nothing to undo.";
        if (status == State.UNDOING) return "Already restoring.";
        Snapshot snap;
        try {
            snap = Snapshot.load(snapshotFile);
        } catch (IOException | IllegalArgumentException e) {
            plugin.getLogger().severe("Snapshot unreadable: " + e);
            return "Snapshot is unreadable, refusing to touch the world. See console.";
        }
        release(!running()); // refunds only if it never started
        status = State.UNDOING;
        save();
        tickets(true);
        for (Player p : world.getPlayers()) if (inArena(p.getLocation())) eject(p);
        runBatched(Snapshot.volume(), i -> world.getBlockAt(ox + Snapshot.dx(i), oy + Snapshot.dy(i), oz + Snapshot.dz(i))
                .setBlockData(snap.at(i), false), State.UNDOING, () -> {
            for (int cx = ox >> 4; cx <= (ox + Layout.SIZE_X - 1) >> 4; cx++)
                for (int cz = oz >> 4; cz <= (oz + Layout.SIZE_Z - 1) >> 4; cz++)
                    for (Entity e : world.getChunkAt(cx, cz).getEntities())
                        if (!(e instanceof Player) && inArena(e.getLocation())) e.remove();
            tickets(false);
            status = State.NONE;
            buttons.clear(); nodes.clear(); mined.clear(); pressed.clear(); openGates.clear();
            locked = false;
            overridesFile().delete();
            snapshotFile.delete();
            save();
            announce("§eThe Godly Vault returns to the heavens. Terrain restored.");
        });
        return "Restoring terrain...";
    }

    private interface IndexJob { void run(int i); }
    private interface ChunkJob { void run(int cx, int cz); }

    /** 4000 blocks per tick. If the server stops midway, the snapshot stays and /undo still works. */
    private void runBatched(int total, IndexJob job, State phase, Runnable done) {
        final int[] next = {0};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (status != phase) { task.cancel(); return; }
            int end = Math.min(total, next[0] + 4000);
            while (next[0] < end) job.run(next[0]++);
            if (next[0] >= total) { task.cancel(); done.run(); }
        }, 1L, 1L);
    }

    private void forEachChunk(ChunkJob job) {
        for (int cx = ox >> 4; cx <= (ox + Layout.SIZE_X - 1) >> 4; cx++)
            for (int cz = oz >> 4; cz <= (oz + Layout.SIZE_Z - 1) >> 4; cz++) job.run(cx, cz);
    }

    private void tickets(boolean add) {
        forEachChunk((cx, cz) -> {
            if (add) world.addPluginChunkTicket(cx, cz, plugin);
            else world.removePluginChunkTicket(cx, cz, plugin);
        });
    }

    // ---------------------------------------------------------------- arena design

    private final class ArenaPlan {
        private final Map<Cell, BlockData> plan = new HashMap<>();

        private void put(Block b, Material m) { plan.put(Cell.of(b), m.createBlockData()); }

        Map<Cell, BlockData> make() {
            // shell: floor, ceiling, outer walls, end walls, lane dividers
            for (int x = 0; x < Layout.SIZE_X; x++) for (int y = 0; y < Layout.SIZE_Y; y++) for (int z = 0; z < Layout.SIZE_Z; z++) {
                boolean wall = x % Layout.LANE_PITCH == 0 || z == 0 || z == Layout.SIZE_Z - 1;
                Material m = null;
                if (y == 0) m = Material.CRYING_OBSIDIAN;
                else if (y == Layout.CEIL_Y) m = z % 6 == 3 && !wall ? Material.SEA_LANTERN : Material.BARRIER;
                else if (wall) m = y % 4 == 0 ? Material.GILDED_BLACKSTONE : Material.POLISHED_BLACKSTONE_BRICKS;
                if (m != null) put(world.getBlockAt(ox + x, oy + y, oz + z), m);
            }
            Material[] theme = {Material.QUARTZ_BLOCK, Material.MOSS_BLOCK, Material.POLISHED_DEEPSLATE,
                    Material.PACKED_ICE, Material.PURPUR_BLOCK};
            for (Tier tier : Tier.values()) {
                for (int level = 0; level < 5; level++) {
                    int z0 = Layout.SEG_Z[Layout.LEVEL_SEG[level]];
                    Layout.Pad[] pads = Layout.pads(tier, level);
                    for (int i = 0; i < pads.length; i++) {
                        Layout.Pad p = pads[i];
                        boolean platform = i == 0 || i == pads.length - 1;
                        for (int x = p.x0(); x <= p.x1(); x++) for (int z = p.z0(); z <= p.z1(); z++)
                            put(block(tier, x, p.dy(), z0 + z), platform ? Material.CHISELED_QUARTZ_BLOCK : theme[level]);
                    }
                    gate(tier, level, z0 + 23);
                }
                for (int seg : new int[]{3, 6})
                    for (int x = 0; x < Layout.LANE_W; x++) for (int z = 0; z < Layout.SEG_LEN[seg]; z++)
                        put(block(tier, x, 0, Layout.SEG_Z[seg] + z),
                                (x + z) % 2 == 0 ? Material.SMOOTH_QUARTZ : Material.AMETHYST_BLOCK);
                // secret hiding spots
                for (int y = 1; y <= 3; y++) put(block(tier, 1, y, 22), Material.QUARTZ_PILLAR);
                put(block(tier, 0, 0, Layout.SEG_Z[2] + 10), theme[2]);
                for (int y = 1; y <= 3; y++) put(block(tier, 7, y, Layout.SEG_Z[5] + 1), Material.QUARTZ_PILLAR);

                for (int level = 1; level <= 5; level++) {
                    button(tier, level, "l" + level);
                    if (tier == Tier.HARD && (level == 3 || level == 5)) {
                        button(tier, level, "seal-left");
                        button(tier, level, "seal-right");
                    }
                }
            }
            for (Node n : configuredNodes()) plan.put(n.cell(), n.material().createBlockData());
            return plan;
        }

        private void gate(Tier tier, int level, int z) {
            boolean vault = level == 2 || level == 4;
            for (int x = 0; x < Layout.LANE_W; x++)
                for (int y = -3; y < Layout.CEIL_Y - Layout.FLOOR_Y; y++)
                    put(block(tier, x, y, z), vault ? Material.GILDED_BLACKSTONE : Material.CHISELED_STONE_BRICKS);
            for (int x = 3; x <= 5; x++) for (int y = 1; y <= 3; y++)
                put(block(tier, x, y, z), vault ? Material.LODESTONE : Material.IRON_BLOCK);
        }

        private void button(Tier tier, int level, String key) {
            String[] s = plugin.getConfig().getString("buttons." + key, "").split(",");
            if (s.length != 4) return;
            Block b = block(tier, Integer.parseInt(s[0].trim()), Integer.parseInt(s[1].trim()),
                    Layout.SEG_Z[Layout.LEVEL_SEG[level - 1]] + Integer.parseInt(s[2].trim()));
            BlockData data = Material.POLISHED_BLACKSTONE_BUTTON.createBlockData();
            ((FaceAttachable) data).setAttachedFace(FaceAttachable.AttachedFace.WALL);
            ((Directional) data).setFacing(BlockFace.valueOf(s[3].trim()));
            plan.put(Cell.of(b), data);
        }
    }

    private List<Node> configuredNodes() {
        List<Node> out = new ArrayList<>();
        for (Tier tier : Tier.values()) {
            for (int seg = 0; seg < Layout.SEG_KEY.length; seg++) {
                for (String line : plugin.getConfig().getStringList("nodes." + Layout.SEG_KEY[seg])) {
                    String[] s = line.split(",");
                    Block b = block(tier, Integer.parseInt(s[0].trim()), Integer.parseInt(s[1].trim()),
                            Layout.SEG_Z[seg] + Integer.parseInt(s[2].trim()));
                    Material m = Material.valueOf(s[3].trim());
                    if (m != Material.EMERALD_BLOCK && m != Material.GOLD_BLOCK && m != Material.DIAMOND_BLOCK)
                        throw new IllegalArgumentException("Node must be emerald, gold or diamond: " + line);
                    out.add(new Node(tier, Cell.of(b), m));
                }
            }
        }
        return out;
    }

    /** Which blocks are buttons and nodes. */
    private void indexArena() {
        buttons.clear();
        nodes.clear();
        for (Node n : configuredNodes()) nodes.put(n.cell(), n);
        YamlConfiguration over = overrides();
        for (Tier tier : Tier.values()) {
            for (int level = 1; level <= 5; level++) {
                List<String> kinds = tier == Tier.HARD && (level == 3 || level == 5)
                        ? List.of("secret", "seal-left", "seal-right") : List.of("secret");
                for (String kind : kinds) {
                    String id = tier.key() + "_l" + level + "_" + kind;
                    String custom = over.getString("buttons." + id);
                    Cell cell;
                    if (custom != null) {
                        String[] s = custom.split(",");
                        cell = new Cell(Integer.parseInt(s[0]), Integer.parseInt(s[1]), Integer.parseInt(s[2]));
                    } else {
                        String key = kind.equals("secret") ? "l" + level : kind;
                        String[] s = plugin.getConfig().getString("buttons." + key, "0,0,0").split(",");
                        cell = Cell.of(block(tier, Integer.parseInt(s[0].trim()), Integer.parseInt(s[1].trim()),
                                Layout.SEG_Z[Layout.LEVEL_SEG[level - 1]] + Integer.parseInt(s[2].trim())));
                    }
                    buttons.put(cell, new Button(tier, level, kind));
                }
            }
        }
    }

    // ---------------------------------------------------------------- entry

    public String join(Player p, Tier tier) {
        if (status != State.IDLE) return "§cEntry is closed (" + status + ").";
        if (locked) return "§cThe vault is locked.";
        if (members.containsKey(p.getUniqueId())) return "§cYou already joined. /gv leave to change tier.";
        String receipt = Fees.charge(p, tier, plugin.getConfig());
        if (receipt == null) return "§cYou can't afford " + tier.label + "§c. Price: " + price(tier);
        Member m = new Member(tier);
        m.receipt = receipt;
        members.put(p.getUniqueId(), m);
        save();
        return "§aJoined " + tier.label + "§a. Wait for an admin to start.";
    }

    public String price(Tier tier) {
        String path = "prices." + tier.key() + ".";
        String type = plugin.getConfig().getString(path + "type", "xp");
        String unit = switch (type) {
            case "item" -> plugin.getConfig().getString(path + "material", "?");
            case "xp" -> "XP levels";
            default -> "coins";
        };
        return plugin.getConfig().getString(path + "amount") + " " + unit;
    }

    public String leave(Player p) {
        if (running()) return "§cThe gods do not allow leaving mid-event.";
        Member m = members.remove(p.getUniqueId());
        if (m == null) return "§cYou haven't joined.";
        Fees.refund(p, m.receipt);
        save();
        return "§eLeft and refunded.";
    }

    /** Admin adds someone for free. */
    public void addFree(Player p, Tier tier) {
        members.putIfAbsent(p.getUniqueId(), new Member(tier));
        save();
    }

    public String start() {
        if (status != State.IDLE) return "Can't start while " + status + ".";
        // offline sign-ups are dropped and refunded when they next join
        for (var it = members.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            if (Bukkit.getPlayer(e.getKey()) == null) {
                state.set("refunds." + e.getKey(), e.getValue().receipt);
                it.remove();
            }
        }
        if (members.isEmpty()) return "Nobody has joined.";
        resetPuzzles();
        status = State.RUNNING;
        int minutes = plugin.getConfig().getInt("duration-minutes", 20);
        endsAt = System.currentTimeMillis() + minutes * 60_000L;
        bar = Bukkit.createBossBar("§6§lGODLY VAULT", BarColor.YELLOW, BarStyle.SEGMENTED_10);

        members.forEach((id, m) -> {
            Player p = Bukkit.getPlayer(id);
            p.closeInventory();
            p.leaveVehicle();
            m.back = p.getLocation();
            m.mode = p.getGameMode();
            m.inside = true;
            for (PotionEffect effect : p.getActivePotionEffects()) p.removePotionEffect(effect.getType());
            p.setGameMode(GameMode.SURVIVAL);
            p.setFlying(false);
            p.setAllowFlight(false);
            p.setGliding(false);
            teleport(p, spawn(m.tier, 0));
            bar.addPlayer(p);
            p.sendTitle("§6§lTHE GODLY VAULT", m.tier.label + " §7path: " + Layout.LEVEL_NAME[0], 10, 60, 20);
            p.playSound(p.getLocation(), Sound.ENTITY_WITHER_SPAWN, 0.5f, 1.4f);
            world.strikeLightningEffect(p.getLocation().add(0, 3, 3));
        });
        save();
        return "Started with " + members.size() + " players.";
    }

    public String end() {
        if (!running()) return "No event is running.";
        release(false);
        announce("§6The Godly Vault has closed.");
        return "Released everyone.";
    }

    /** Sends everyone back and clears the roster. */
    private void release(boolean refund) {
        boolean wasRunning = running();
        if (wasRunning) status = State.IDLE; // first, so our teleports are not blocked
        members.forEach((id, m) -> {
            Player p = Bukkit.getPlayer(id);
            if (refund && !m.inside) {
                if (p != null) Fees.refund(p, m.receipt);
                else state.set("refunds." + id, m.receipt);
            }
            if (m.inside) {
                if (p != null && !p.isDead()) sendHome(p, m.back, m.mode);
                else {
                    state.set("returns." + id + ".to", writeLocation(m.back));
                    state.set("returns." + id + ".mode", m.mode.name());
                }
            }
        });
        members.clear();
        if (bar != null) { bar.removeAll(); bar = null; }
        if (wasRunning) resetPuzzles();
        save();
    }

    private void sendHome(Player p, Location to, GameMode mode) {
        teleport(p, to != null && to.getWorld() != null ? to : Bukkit.getWorlds().get(0).getSpawnLocation());
        p.setGameMode(mode);
        p.setFallDistance(0);
    }

    private void eject(Player p) {
        Location l = p.getLocation().clone();
        l.setY(world.getHighestBlockYAt(ox - 3, oz - 3) + 1);
        l.setX(ox - 2.5);
        l.setZ(oz - 2.5);
        teleport(p, l);
    }

    public void keepOut(Player p) { eject(p); p.sendMessage("§cThe vault is sealed to outsiders."); }

    public void onJoin(Player p) {
        UUID id = p.getUniqueId();
        String owed = state.getString("refunds." + id);
        if (owed != null) { Fees.refund(p, owed); state.set("refunds." + id, null); save(); }
        ConfigurationSection back = state.getConfigurationSection("returns." + id);
        if (back != null) {
            sendHome(p, readLocation(back.getString("to")), GameMode.valueOf(back.getString("mode", "SURVIVAL")));
            state.set("returns." + id, null);
            save();
            return;
        }
        Member m = insideMember(p);
        if (m != null) {
            bar.addPlayer(p);
            teleport(p, spawn(m.tier, m.segment));
        } else if (inArena(p.getLocation()) && !p.hasPermission("godlyvault.bypass")) {
            keepOut(p);
        }
    }

    public void teleport(Player p, Location to) {
        teleporting.add(p.getUniqueId());
        try {
            p.teleport(to);
        } finally {
            teleporting.remove(p.getUniqueId());
        }
    }

    public void respawnAtCheckpoint(Player p, Member m) {
        p.setFallDistance(0);
        p.setFireTicks(0);
        teleport(p, spawn(m.tier, m.segment));
        p.playSound(p.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 0.7f, 1.3f);
        world.spawnParticle(Particle.END_ROD, p.getLocation().add(0, 1, 0), 20, 0.3, 0.5, 0.3, 0.02);
    }

    // ---------------------------------------------------------------- tick, gates, buttons, nodes

    public void tick() {
        if (!running()) return;
        ticks++;
        long left = endsAt - System.currentTimeMillis();
        if (left <= 0) { end(); return; }
        int total = plugin.getConfig().getInt("duration-minutes", 20) * 60;
        bar.setProgress(Math.max(0, Math.min(1, left / 1000.0 / total)));
        bar.setTitle(String.format("§6§lGODLY VAULT §f%d:%02d", left / 60000, left / 1000 % 60));

        members.forEach((id, m) -> {
            Player p = Bukkit.getPlayer(id);
            if (p == null || !m.inside || p.isDead()) return;
            p.setFoodLevel(20);
            updateCheckpoint(p, m);
        });
        for (Tier tier : Tier.values()) {
            for (int level = 0; level < 5; level++) {
                if (openGates.contains(tier.key() + ":" + level)) continue;
                Location door = block(tier, 4, 2, Layout.SEG_Z[Layout.LEVEL_SEG[level]] + 23).getLocation().add(0.5, 0.5, 0.5);
                boolean vault = level == 2 || level == 4;
                if (vault && ticks % 4 == 0)
                    world.spawnParticle(Particle.TOTEM_OF_UNDYING, door.clone().add(0, 0, -0.8), 8, 1, 1, 0.1, 0.05);
                if (vault && (tier == Tier.HARD || !secretsDone(tier, level))) continue;
                if (enoughNear(tier, door)) open(tier, level);
            }
        }
    }

    private boolean enoughNear(Tier tier, Location door) {
        double radius = plugin.getConfig().getDouble("gate-radius", 4);
        int near = 0, total = 0;
        for (var e : members.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p == null || e.getValue().tier != tier) continue;
            total++;
            if (p.getLocation().distanceSquared(door) <= radius * radius) near++;
        }
        int required = plugin.getConfig().getInt("gate-players-required." + tier.key(), 1);
        return total > 0 && near >= Math.max(1, Math.min(required, total));
    }

    private void updateCheckpoint(Player p, Member m) {
        // only while standing at platform height, so falling never changes your level
        if (p.getLocation().getY() < platformFeet() - 0.1) return;
        int z = localZ(p.getLocation());
        int seg = Layout.SEG_Z.length - 1;
        while (seg > 0 && z < Layout.SEG_Z[seg]) seg--;
        m.segment = seg;
        if (seg <= m.best) return;
        m.best = seg;
        if (seg == 6) finish(p, m);
        else if (seg == 3) p.sendTitle("§6First Vault", "§7Claim the treasury", 5, 40, 10);
        else {
            int level = seg < 3 ? seg : seg - 1;
            p.sendTitle("§eLevel " + (level + 1), "§f" + Layout.LEVEL_NAME[level], 5, 40, 10);
            p.playSound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1f);
        }
    }

    private void finish(Player p, Member m) {
        if (m.finished) return;
        m.finished = true;
        announce("§6§l" + p.getName() + " §ehas reached the Godly Vault on " + m.tier.label + "§e!");
        p.sendTitle("§6§lASCENDED", "§7The vault is yours", 10, 70, 20);
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
        for (String cmd : plugin.getConfig().getStringList("finish-commands"))
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                    cmd.replace("%player%", p.getName()).replace("%tier%", m.tier.key()));
    }

    /** vault level index 2 needs secrets 1,2,3. Index 4 needs secrets 4,5. */
    private boolean secretsDone(Tier tier, int vaultLevel) {
        for (int n = vaultLevel == 2 ? 1 : 4; n <= vaultLevel + 1; n++)
            if (!pressed.contains(tier.key() + ":" + n)) return false;
        return true;
    }

    public void press(Player p, Member m, Button b) {
        if (b.tier() != m.tier) return;
        int vaultLevel = b.level() <= 3 ? 2 : 4;
        String key = m.tier.key() + ":" + b.level();
        if (b.kind().equals("secret")) {
            if (pressed.contains(key)) return;
            // Medium: secrets of each vault must be pressed in order
            if (m.tier == Tier.MEDIUM && b.level() != (vaultLevel == 2 ? 1 : 4)
                    && !pressed.contains(m.tier.key() + ":" + (b.level() - 1))) {
                for (int n = vaultLevel == 2 ? 1 : 4; n <= vaultLevel + 1; n++) pressed.remove(m.tier.key() + ":" + n);
                tellTier(m.tier, "§cWrong order. The seals of this vault reset.");
                p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 0.8f);
                return;
            }
            pressed.add(key);
            tellTier(m.tier, "§d" + p.getName() + " found the secret of level " + b.level() + "!");
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1f, 1.8f);
            world.spawnParticle(Particle.HAPPY_VILLAGER, p.getEyeLocation(), 25, 0.5, 0.5, 0.5);
            return;
        }
        if (openGates.contains(m.tier.key() + ":" + (b.level() - 1))) return;
        if (!secretsDone(m.tier, b.level() - 1)) {
            p.sendMessage("§cThe seal is dead. Some secrets are still hidden.");
            return;
        }
        long now = System.currentTimeMillis();
        sealTimes.put(m.tier.key() + ":" + b.level() + ":" + b.kind(), now);
        String other = b.kind().equals("seal-left") ? "seal-right" : "seal-left";
        Long otherTime = sealTimes.get(m.tier.key() + ":" + b.level() + ":" + other);
        if (otherTime != null && now - otherTime <= plugin.getConfig().getInt("seal-window-seconds", 8) * 1000L)
            open(m.tier, b.level() - 1);
        else p.sendMessage("§eOne seal awakens. Strike the other, quickly!");
    }

    private void open(Tier tier, int level) {
        openGates.add(tier.key() + ":" + level);
        int z = Layout.SEG_Z[Layout.LEVEL_SEG[level]] + 23;
        for (int x = 3; x <= 5; x++) for (int y = 1; y <= 3; y++) {
            Block b = block(tier, x, y, z);
            world.spawnParticle(Particle.END_ROD, b.getLocation().add(0.5, 0.5, 0.5), 6, 0.3, 0.3, 0.3, 0.05);
            b.setType(Material.AIR, false);
        }
        Location at = block(tier, 4, 2, z).getLocation();
        world.playSound(at, level == 2 || level == 4 ? Sound.BLOCK_BEACON_ACTIVATE : Sound.BLOCK_IRON_DOOR_OPEN, 2f, 0.8f);
        if (level == 2 || level == 4) {
            world.strikeLightningEffect(at);
            tellTier(tier, "§6§lThe vault door opens!");
        }
    }

    private void resetPuzzles() {
        pressed.clear();
        openGates.clear();
        sealTimes.clear();
        mined.clear();
        for (Tier tier : Tier.values()) for (int level = 0; level < 5; level++)
            for (int x = 3; x <= 5; x++) for (int y = 1; y <= 3; y++)
                block(tier, x, y, Layout.SEG_Z[Layout.LEVEL_SEG[level]] + 23)
                        .setType(level == 2 || level == 4 ? Material.LODESTONE : Material.IRON_BLOCK, false);
        nodes.forEach((c, n) -> world.getBlockAt(c.x(), c.y(), c.z()).setType(n.material(), false));
    }

    public String reset() {
        if (status != State.IDLE) return "Can only reset while idle.";
        resetPuzzles();
        return "Gates, buttons and nodes reset.";
    }

    public void mine(Player p, Node node) {
        mined.add(node.cell());
        for (String reward : plugin.getConfig().getStringList("node-rewards." + node.material().name())) {
            String[] s = reward.split(":");
            Fees.refund(p, "item:" + s[0] + ":" + s[1]); // same "give items, drop overflow" logic
        }
        p.playSound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1.5f);
        int cooldown = plugin.getConfig().getInt("node-cooldown-seconds." + node.tier().key(), -1);
        if (cooldown < 0) return;
        long run = endsAt;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (running() && endsAt == run && mined.remove(node.cell()))
                world.getBlockAt(node.cell().x(), node.cell().y(), node.cell().z()).setType(node.material(), false);
        }, cooldown * 20L);
    }

    // ---------------------------------------------------------------- persistence

    public void save() {
        state.set("status", status.name());
        state.set("locked", locked);
        state.set("members", null);
        members.forEach((id, m) -> {
            String k = "members." + id + ".";
            state.set(k + "tier", m.tier.name());
            state.set(k + "receipt", m.receipt);
            state.set(k + "inside", m.inside);
            state.set(k + "back", writeLocation(m.back));
            state.set(k + "mode", m.mode.name());
        });
        try {
            state.save(stateFile);
        } catch (IOException e) {
            plugin.getLogger().severe("Could not save state: " + e);
        }
    }

    /** A restart cancels a running event; players are returned when they log back in. */
    public void loadState() {
        state = YamlConfiguration.loadConfiguration(stateFile);
        State saved = State.valueOf(state.getString("status", "NONE"));
        locked = state.getBoolean("locked");
        if (saved == State.NONE) return;
        Location o = readLocation(state.getString("origin"));
        if (o == null) {
            plugin.getLogger().severe("The vault's world is not loaded. Disabling to keep state.yml and the snapshot safe.");
            throw new IllegalStateException("vault world missing");
        }
        world = o.getWorld();
        ox = o.getBlockX(); oy = o.getBlockY(); oz = o.getBlockZ();
        status = saved == State.BUILDING || saved == State.UNDOING || saved == State.DIRTY ? State.DIRTY : State.IDLE;
        tickets(true);
        ConfigurationSection section = state.getConfigurationSection("members");
        if (section != null) for (String id : section.getKeys(false)) {
            ConfigurationSection s = section.getConfigurationSection(id);
            Member m = new Member(Tier.valueOf(s.getString("tier")));
            m.receipt = s.getString("receipt", "free");
            m.inside = s.getBoolean("inside");
            m.back = readLocation(s.getString("back"));
            m.mode = GameMode.valueOf(s.getString("mode", "SURVIVAL"));
            members.put(UUID.fromString(id), m);
        }
        if (saved == State.RUNNING) release(false);
        if (status == State.DIRTY) plugin.getLogger().warning("Build/undo was interrupted. Run /undo.");
        else { indexArena(); resetPuzzles(); }
        save();
    }

    public void shutdown() {
        if (running()) release(false);
        else save();
    }

    static String writeLocation(Location l) {
        if (l == null || l.getWorld() == null) return null;
        return l.getWorld().getName() + ";" + l.getX() + ";" + l.getY() + ";" + l.getZ() + ";" + l.getYaw() + ";" + l.getPitch();
    }

    static Location readLocation(String s) {
        if (s == null) return null;
        String[] a = s.split(";");
        World w = Bukkit.getWorld(a[0]);
        return w == null ? null : new Location(w, Double.parseDouble(a[1]), Double.parseDouble(a[2]),
                Double.parseDouble(a[3]), Float.parseFloat(a[4]), Float.parseFloat(a[5]));
    }

    private static String pretty(Location l) { return l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ(); }

    private void announce(String msg) { Bukkit.broadcastMessage(msg); }

    private void tellTier(Tier tier, String msg) {
        members.forEach((id, m) -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null && m.tier == tier) p.sendMessage(msg);
        });
    }
}

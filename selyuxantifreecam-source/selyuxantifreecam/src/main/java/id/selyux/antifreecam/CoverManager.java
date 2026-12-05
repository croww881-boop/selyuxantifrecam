package id.selyux.antifreecam;

import com.github.retrooper.packetevents.protocol.world.states.type.StateType;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Biome;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Menyimpan aturan lapisan, state "chunk mana yang dibuka" per player, dan cache bioma laut.
 *
 * - Chunk yang dikirim ke player ditutup lewat rewrite packet (lihat ChunkPacketListener).
 * - Saat player turun, lapisan untuk chunk player dibuka lewat block-change packet.
 * - Saat player pindah chunk / naik, lapisan ditutup lagi.
 */
public final class CoverManager {

    public record Layer(int top, int bottom, Material material, BlockData data, int stateId, int revealAtY) {}

    public record WorldRule(Layer[] layers, boolean skipOcean, List<String> oceanTokens) {}

    /** masks: chunkKey -> bitmask lapisan yang sedang dibuka (bit i = layers[i]). */
    public record PState(UUID world, String worldName, int minY, boolean bypass, Map<Long, Integer> masks) {}

    private final SelyuxAntiFreecam plugin;
    private final Map<String, WorldRule> rules = new ConcurrentHashMap<>();
    private final Map<UUID, PState> states = new ConcurrentHashMap<>();
    private final Map<UUID, Map<Long, Short>> oceanCache = new ConcurrentHashMap<>();

    private volatile int radius = 0;
    private volatile int hysteresis = 2;

    public CoverManager(SelyuxAntiFreecam plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ config

    public void reload() {
        plugin.reloadConfig();
        FileConfiguration cfg = plugin.getConfig();

        radius = Math.max(0, cfg.getInt("reveal-radius-chunks", 0));
        hysteresis = Math.max(0, cfg.getInt("hysteresis", 2));
        boolean skipOcean = cfg.getBoolean("skip-ocean", true);
        List<String> tokens = new ArrayList<>();
        for (String t : cfg.getStringList("ocean-biome-contains")) tokens.add(t.toLowerCase(Locale.ROOT));
        if (tokens.isEmpty()) tokens.add("ocean");

        Layer[] defaults = parseLayers(cfg.getMapList("layers"));

        Map<String, WorldRule> next = new HashMap<>();
        ConfigurationSection worlds = cfg.getConfigurationSection("worlds");
        if (worlds != null) {
            for (String name : worlds.getKeys(false)) {
                ConfigurationSection s = worlds.getConfigurationSection(name);
                if (s == null || !s.getBoolean("enabled", true)) continue;
                Layer[] layers = s.isList("layers") ? parseLayers(s.getMapList("layers")) : defaults;
                if (layers.length == 0 || layers.length > 30) continue;
                next.put(name, new WorldRule(layers, s.getBoolean("skip-ocean", skipOcean), tokens));
            }
        }
        rules.clear();
        rules.putAll(next);
    }

    private Layer[] parseLayers(List<Map<?, ?>> list) {
        List<Layer> out = new ArrayList<>();
        for (Map<?, ?> m : list) {
            try {
                int a = ((Number) m.get("from-y")).intValue();
                int b = ((Number) m.get("to-y")).intValue();
                int reveal = ((Number) m.get("reveal-at-y")).intValue();
                Material mat = Material.matchMaterial(String.valueOf(m.get("block")));
                if (mat == null || !mat.isBlock()) {
                    plugin.getLogger().warning("Blok tidak valid: " + m.get("block"));
                    continue;
                }
                StateType st = StateTypes.getByName(mat.getKey().toString());
                if (st == null) st = StateTypes.getByName(mat.getKey().getKey());
                if (st == null) {
                    plugin.getLogger().warning("Blok tidak dikenal PacketEvents: " + mat);
                    continue;
                }
                int id = st.createBlockState().getGlobalId();
                out.add(new Layer(Math.max(a, b), Math.min(a, b), mat, mat.createBlockData(), id, reveal));
            } catch (Exception ex) {
                plugin.getLogger().warning("Entri layers tidak valid: " + m);
            }
        }
        return out.toArray(new Layer[0]);
    }

    // ------------------------------------------------------------ accessors

    public PState state(UUID id) {
        return states.get(id);
    }

    public WorldRule rule(String worldName) {
        return rules.get(worldName);
    }

    public void forget(UUID id) {
        states.remove(id);
    }

    public static long key(int cx, int cz) {
        return ((long) cz << 32) | (cx & 0xFFFFFFFFL);
    }

    private static int cx(long k) {
        return (int) k;
    }

    private static int cz(long k) {
        return (int) (k >> 32);
    }

    // ------------------------------------------------------------ ocean cache

    /** Dipanggil dari ChunkLoadEvent (region thread chunk tsb). 16 bit = grid bioma 4x4. */
    public void cacheOcean(Chunk c) {
        World w = c.getWorld();
        WorldRule rule = rules.get(w.getName());
        if (rule == null || !rule.skipOcean()) return;
        int mask = 0;
        int sea = w.getSeaLevel();
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                Biome b = w.getBiome((c.getX() << 4) + i * 4 + 2, sea, (c.getZ() << 4) + j * 4 + 2);
                String name = b.getKey().getKey().toLowerCase(Locale.ROOT);
                for (String t : rule.oceanTokens()) {
                    if (name.contains(t)) {
                        mask |= 1 << (i * 4 + j);
                        break;
                    }
                }
            }
        }
        oceanCache.computeIfAbsent(w.getUID(), u -> new ConcurrentHashMap<>())
                .put(key(c.getX(), c.getZ()), (short) mask);
    }

    public void dropOcean(Chunk c) {
        Map<Long, Short> m = oceanCache.get(c.getWorld().getUID());
        if (m != null) m.remove(key(c.getX(), c.getZ()));
    }

    public int oceanMask(UUID world, int cx, int cz) {
        Map<Long, Short> m = oceanCache.get(world);
        if (m == null) return 0;
        Short v = m.get(key(cx, cz));
        return v == null ? 0 : (v & 0xFFFF);
    }

    public static boolean isOceanColumn(int mask, int x, int z) {
        return ((mask >> (((x & 15) >> 2) * 4 + ((z & 15) >> 2))) & 1) != 0;
    }

    // --------------------------------------------------------------- position

    /** Dipanggil saat join / move / teleport / respawn / ganti world. */
    public void updatePosition(Player p, Location to) {
        World w = to.getWorld();
        if (w == null) return;
        UUID id = p.getUniqueId();
        WorldRule rule = rules.get(w.getName());
        boolean bypass = p.hasPermission("selyuxantifreecam.bypass");

        PState old = states.get(id);
        boolean same = old != null && old.world().equals(w.getUID());
        Map<Long, Integer> oldMasks = same ? old.masks() : Map.of();

        Map<Long, Integer> newMasks = new HashMap<>();
        if (rule != null && !bypass) {
            int pcx = to.getBlockX() >> 4;
            int pcz = to.getBlockZ() >> 4;
            int r = radius;
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    long k = key(pcx + dx, pcz + dz);
                    int nm = desiredMask(rule, to.getY(), oldMasks.getOrDefault(k, 0));
                    if (nm != 0) newMasks.put(k, nm);
                }
            }
        }

        if (same && newMasks.equals(oldMasks) && old.bypass() == bypass) return;

        // state dulu (task & packet listener membaca state ini)
        states.put(id, new PState(w.getUID(), w.getName(), w.getMinHeight(), bypass, Map.copyOf(newMasks)));
        if (rule == null || bypass) return;

        Set<Long> all = new HashSet<>(oldMasks.keySet());
        all.addAll(newMasks.keySet());
        for (long k : all) {
            int om = oldMasks.getOrDefault(k, 0);
            int nm = newMasks.getOrDefault(k, 0);
            int added = nm & ~om;
            int removed = om & ~nm;
            int cx = cx(k), cz = cz(k);
            if (added != 0) {
                Bukkit.getRegionScheduler().run(plugin, w, cx, cz, t -> send(p, w, cx, cz, rule, added, false));
            }
            if (removed != 0) {
                Bukkit.getRegionScheduler().run(plugin, w, cx, cz, t -> send(p, w, cx, cz, rule, removed, true));
            }
        }
    }

    private int desiredMask(WorldRule rule, double y, int oldMask) {
        Layer[] layers = rule.layers();
        int mask = 0;
        for (int i = 0; i < layers.length; i++) {
            int limit = layers[i].revealAtY() + (((oldMask >> i) & 1) != 0 ? hysteresis : 0);
            if (y <= limit) mask |= 1 << i;
        }
        return mask;
    }

    // ----------------------------------------------------------------- packets

    /** fake=true: tutup lapisan (kirim blok palsu). fake=false: buka (kirim blok asli). */
    private void send(Player p, World w, int cx, int cz, WorldRule rule, int bits, boolean fake) {
        if (!p.isOnline() || !w.isChunkLoaded(cx, cz)) return;

        PState st = states.get(p.getUniqueId());
        int cur = 0;
        if (st != null && w.getUID().equals(st.world())) {
            cur = st.masks().getOrDefault(key(cx, cz), 0);
        }
        bits = fake ? (bits & ~cur) : (bits & cur);
        if (bits == 0) return;

        List<BlockState> out = collect(w, cx, cz, rule, bits, fake);
        if (!out.isEmpty()) p.sendBlockChanges(out);
    }

    /** Hanya blok yang berbeda dari blok palsu yang perlu dikirim, baik untuk buka maupun tutup. */
    private List<BlockState> collect(World w, int cx, int cz, WorldRule rule, int bits, boolean fake) {
        List<BlockState> out = new ArrayList<>();
        Layer[] layers = rule.layers();
        int ocean = oceanMask(w.getUID(), cx, cz);
        int min = w.getMinHeight();
        int max = w.getMaxHeight() - 1;

        for (int i = 0; i < layers.length; i++) {
            if (((bits >> i) & 1) == 0) continue;
            Layer l = layers[i];
            int top = Math.min(l.top(), max);
            int bottom = Math.max(l.bottom(), min);
            for (int y = top; y >= bottom; y--) {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        if (isOceanColumn(ocean, x, z)) continue;
                        Block b = w.getBlockAt((cx << 4) + x, y, (cz << 4) + z);
                        if (b.getType() == l.material()) continue;
                        BlockState s = b.getState(false);
                        if (fake) s.setBlockData(l.data());
                        out.add(s);
                    }
                }
            }
        }
        return out;
    }
}

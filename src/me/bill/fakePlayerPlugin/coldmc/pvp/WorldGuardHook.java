package me.bill.fakePlayerPlugin.coldmc.pvp;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.protection.association.RegionAssociable;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.regions.RegionQuery;

/** WorldGuard's pvp flag, for bots. Only this class names WorldGuard; it loads only if WorldGuard is enabled. */
final class WorldGuardHook {
    private static final long CACHE_TTL_MS = 2000L;
    private static final int MAX_CACHE = 2048;

    private final RegionQuery query;
    private final Map<CellKey, Long> cache = new HashMap<>();

    private record CellKey(UUID world, int cx, int cy, int cz) {}

    private WorldGuardHook() { query = WorldGuard.getInstance().getPlatform().getRegionContainer().createQuery(); }

    static WorldGuardHook tryCreate() {
        if (!Bukkit.getPluginManager().isPluginEnabled("WorldGuard")) return null;
        try { return new WorldGuardHook(); } catch (Throwable t) { return null; }
    }

    /** False where a region denies pvp (unset counts as allowed, like WorldGuard itself). Cached per 2x2x2 cell for 2s. */
    boolean pvpAllowed(Location l) {
        if (l == null) return true;
        World w = l.getWorld();
        if (w == null) return true;
        long now = System.currentTimeMillis();
        CellKey key = new CellKey(w.getUID(), l.getBlockX() >> 1, l.getBlockY() >> 1, l.getBlockZ() >> 1);
        Long cached = cache.get(key);
        if (cached != null) {
            long ts = cached & ~1L;
            if (now - ts < CACHE_TTL_MS) return (cached & 1L) != 0L;
        }
        boolean allowed;
        try {
            // only an explicit deny counts: testState() would also read "unset" as not allowed
            allowed = query.queryState(BukkitAdapter.adapt(l), (RegionAssociable) null, Flags.PVP)
                    != com.sk89q.worldguard.protection.flags.StateFlag.State.DENY;
        } catch (Throwable t) {
            return true;
        }
        if (cache.size() >= MAX_CACHE) cache.clear();
        cache.put(key, (now & ~1L) | (allowed ? 1L : 0L));
        return allowed;
    }
}

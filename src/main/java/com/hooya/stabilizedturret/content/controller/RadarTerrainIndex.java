package com.hooya.stabilizedturret.content.controller;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.ChunkPos;

import java.util.BitSet;

/**
 * Server-thread index of live chunks, independent of whether a scanner was active
 * when they loaded. Never stores live chunks or levels. A 4096-block tile contains
 * 8x8 Anvil regions, each lazily allocated as a 32x32 bitset.
 */
final class RadarTerrainIndex {
    private final Long2ObjectOpenHashMap<Tile> tiles = new Long2ObjectOpenHashMap<>();
    private boolean initialized;

    private static final class Tile {
        final BitSet[] regions = new BitSet[64];
        int count;
    }

    static int index(int x, int z) { return (z & 31) * 32 + (x & 31); }
    private static int region(int x, int z) { return ((z >> 5) & 7) * 8 + ((x >> 5) & 7); }

    void update(int x, int z, boolean loaded) {
        long key = ChunkPos.asLong(x >> 8, z >> 8);
        Tile tile = tiles.get(key);
        if (loaded) {
            initialized = true;
            if (tile == null) tiles.put(key, tile = new Tile());
        } else if (tile == null) return;
        int slot = region(x, z);
        BitSet bits = tile.regions[slot];
        if (loaded) {
            if (bits == null) {
                tile.regions[slot] = bits = new BitSet(1024);
                tile.count++;
            }
            bits.set(index(x, z));
        } else if (bits != null) {
            bits.clear(index(x, z));
            if (bits.isEmpty()) {
                tile.regions[slot] = null;
                if (--tile.count == 0) tiles.remove(key);
            }
        }
    }

    boolean initialized() { return initialized; }

    /** Largest aligned square known free of live chunks, in log2(blocks). */
    int emptyScale(int x, int z) {
        Tile tile = tiles.get(ChunkPos.asLong(x >> 8, z >> 8));
        if (tile == null) return 12;
        BitSet region = tile.regions[region(x, z)];
        if (region == null) return 9;
        return region.get(index(x, z)) ? 0 : 4;
    }
}

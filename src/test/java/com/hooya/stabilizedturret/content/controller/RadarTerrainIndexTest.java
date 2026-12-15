package com.hooya.stabilizedturret.content.controller;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.SimpleBitStorage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RadarTerrainIndexTest {
    @Test
    void negativeChunksAndDuplicateEvents() {
        RadarTerrainIndex live = new RadarTerrainIndex();
        live.update(-1, -1, true);
        live.update(-1, -1, true);
        assertEquals(0, live.emptyScale(-1, -1));
        assertEquals(4, live.emptyScale(-32, -32));
        assertEquals(9, live.emptyScale(-33, -1));
        assertEquals(12, live.emptyScale(0, 0));
        live.update(-32, -1, true);
        live.update(-1, -1, false);
        assertEquals(4, live.emptyScale(-1, -1));
        live.update(-32, -1, false);
        assertEquals(12, live.emptyScale(-1, -1));
    }

    @Test
    void worldSurfaceIsOnlyAnUpperBound() {
        for (int height : new int[]{384, 2096}) {
            var tag = new CompoundTag();
            tag.putString("Status", "minecraft:full");
            tag.putInt("yPos", -4);
            var heights = new CompoundTag();
            var surface = new SimpleBitStorage(Integer.SIZE - Integer.numberOfLeadingZeros(height), 256);
            surface.set(255, height - 1);
            heights.putLongArray("WORLD_SURFACE", surface.getRaw());
            tag.put("Heightmaps", heights);
            assertEquals(height - 64, RadarVisibility.surfaceCeiling(tag, -64, height));
            assertEquals(Integer.MAX_VALUE, RadarVisibility.surfaceCeiling(tag, 0, height));
            tag.putString("Status", "minecraft:noise");
            assertEquals(Integer.MAX_VALUE, RadarVisibility.surfaceCeiling(tag, -64, height));
            tag.putString("Status", "minecraft:full");
            heights.putLongArray("WORLD_SURFACE", new long[1]);
            assertEquals(Integer.MAX_VALUE, RadarVisibility.surfaceCeiling(tag, -64, height));
        }
    }
}

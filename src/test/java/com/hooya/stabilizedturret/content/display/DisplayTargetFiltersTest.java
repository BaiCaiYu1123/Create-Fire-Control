package com.hooya.stabilizedturret.content.display;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DisplayTargetFiltersTest {
    @Test
    void migratesLegacyFiltersAndPreservesAnEmptySelection() {
        CompoundTag tag = new CompoundTag();
        assertEquals(DisplayTargetCategory.ALL, ConnectedDisplayBlockEntity.readScanTargetFilters(tag));
        tag.putBoolean("ScanLivingContacts", false);
        tag.putBoolean("ScanStructureContacts", false);
        assertEquals(DisplayTargetCategory.MISSILE.flag(), ConnectedDisplayBlockEntity.readScanTargetFilters(tag));
        tag.putInt("ScanTargetFilters", 0);
        assertEquals(0, ConnectedDisplayBlockEntity.readScanTargetFilters(tag));
    }

    @Test
    void savedContactsMatchOnlyTheirOwnFilter() {
        for (DisplayTargetCategory category : DisplayTargetCategory.values()) {
            boolean living = category.isEnabled(DisplayTargetCategory.LIVING);
            var restored = ConnectedDisplayBlockEntity.Contact.load(contact(living, category).save());
            assertEquals(category, restored.category());
            assertTrue(restored.matchesFilters(category.flag()));
            assertFalse(restored.matchesFilters(DisplayTargetCategory.ALL & ~category.flag()));
        }
    }

    @Test
    void legacyLivingContactsWaitForClassificationIfAnyLivingFilterIsOff() {
        CompoundTag tag = contact(true, DisplayTargetCategory.HOSTILE_MOB).save();
        tag.remove("TargetCategory");
        var restored = ConnectedDisplayBlockEntity.Contact.load(tag);
        assertTrue(restored.matchesFilters(DisplayTargetCategory.ALL));
        assertFalse(restored.matchesFilters(DisplayTargetCategory.ALL & ~DisplayTargetCategory.PLAYER.flag()));
    }

    private static ConnectedDisplayBlockEntity.Contact contact(boolean living, DisplayTargetCategory category) {
        var key = new ConnectedDisplayBlockEntity.TargetKey(UUID.randomUUID(), living);
        return new ConnectedDisplayBlockEntity.Contact(key, Set.of(), Vec3.ZERO, Vec3.ZERO,
                new AABB(0, 0, 0, 1, 1, 1), 1, 0, category);
    }
}

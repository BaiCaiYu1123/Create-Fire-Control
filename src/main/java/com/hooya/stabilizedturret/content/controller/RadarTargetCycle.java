package com.hooya.stabilizedturret.content.controller;

import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

final class RadarTargetCycle {
    static @Nullable UUID nearestToSight(List<StabilizerControllerBlockEntity.RadarContact> contacts,
                                         Vec3 origin, Vec3 direction) {
        return contacts.stream().max(Comparator.comparingDouble(contact ->
                        contact.center().subtract(origin).normalize().dot(direction)))
                .map(StabilizerControllerBlockEntity.RadarContact::subLevelId).orElse(null);
    }

    static @Nullable UUID next(List<StabilizerControllerBlockEntity.RadarContact> contacts,
                               @Nullable UUID current) {
        if (contacts.isEmpty()) return current;
        if (current != null) {
            for (int index = 0; index < contacts.size(); index++) {
                var contact = contacts.get(index);
                if (contact.subLevelId().equals(current) || contact.memberIds().contains(current)) {
                    return contacts.get((index + 1) % contacts.size()).subLevelId();
                }
            }
        }
        return contacts.get(0).subLevelId();
    }

    private RadarTargetCycle() {}
}

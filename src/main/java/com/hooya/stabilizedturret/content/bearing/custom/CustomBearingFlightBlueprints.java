package com.hooya.stabilizedturret.content.bearing.custom;

import ace.flight.block.CreativeFlightControlComputerBlockEntity;
import ace.flight.block.FlightControlComputerBlockEntity;
import ace.flight.physics.CreativeFlapConfig.Role;
import dev.rew1nd.sableschematicapi.api.blueprint.BlueprintBlockRef;
import dev.rew1nd.sableschematicapi.api.blueprint.BlueprintPlaceSession;
import dev.rew1nd.sableschematicapi.api.blueprint.BlueprintSaveSession;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.HashMap;
import java.util.Map;

/** Keeps the portable flight-computer link fields used by previously saved blueprints. */
final class CustomBearingFlightBlueprints {
    private CustomBearingFlightBlueprints() {}

    static Map<BlockPos, BlockEntity> findOwners(BlueprintPlaceSession session) {
        var owners = new HashMap<BlockPos, BlockEntity>();
        for (var placed : session.placedBlocks().blockEntities()) {
            var owner = placed.blockEntity();
            if (owner instanceof CreativeFlightControlComputerBlockEntity || owner instanceof FlightControlComputerBlockEntity) {
                owners.put(placed.storagePos(), owner);
            }
        }
        return owners;
    }

    static void saveOwner(BlueprintSaveSession session, CustomBearingEntity bearing, CompoundTag tag) {
        var pos = bearing.ownerOffset().map(bearing.cell()::offset).orElse(null);
        if (pos == null || !session.level().hasChunkAt(pos)) return;
        var owner = session.level().getBlockEntity(pos);
        if (owner instanceof CreativeFlightControlComputerBlockEntity creative) {
            Role role = creative.getDecorativeFlaps().attachmentRole(bearing.cell());
            if (role == null) return;
            tag.putString("Role", role.name());
        } else if (!(owner instanceof FlightControlComputerBlockEntity computer) || !computer.hasLinkedFlapBearingAt(bearing.cell())) {
            return;
        }
        session.blockRef(pos).ifPresent(ref -> {
            tag.putInt("OwnerFrame", ref.subLevelId());
            tag.putLong("OwnerCell", ref.localPos().asLong());
        });
    }

    static void restoreOwner(BlueprintPlaceSession session, Map<BlockPos, BlockEntity> owners,
                             CustomBearingEntity bearing, CompoundTag tag) {
        if (!tag.contains("OwnerFrame", Tag.TAG_INT) || !tag.contains("OwnerCell", Tag.TAG_LONG)) return;
        var ref = new BlueprintBlockRef(tag.getInt("OwnerFrame"), BlockPos.of(tag.getLong("OwnerCell")));
        BlockPos pos = session.mapBlock(ref);
        if (pos == null) return;
        var owner = owners.get(pos);
        if (owner == null || session.level().getBlockEntity(pos) != owner) return;
        if (owner instanceof CreativeFlightControlComputerBlockEntity creative && tag.contains("Role", Tag.TAG_STRING)) {
            creative.getDecorativeFlaps().restoreBlueprintAttachment(bearing.cell(), Role.valueOf(tag.getString("Role")));
        } else if (owner instanceof FlightControlComputerBlockEntity computer) {
            if (bearing.parent() == session.placedSubLevel(ref.subLevelId())) {
                computer.addFlapBearing(bearing.cell(), true);
                bearing.controller().setFCCFlapBearingLinked(bearing.cell(), pos);
            } else {
                computer.weldedEngines().flaps().restoreBlueprintAttachment(bearing.cell());
            }
        }
    }
}

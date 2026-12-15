package com.hooya.stabilizedturret.compat.schematic;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineLaunches;
import com.hooya.stabilizedturret.registry.ModBlocks;
import dev.rew1nd.sableschematicapi.api.blueprint.BlueprintBlockRef;
import dev.rew1nd.sableschematicapi.api.blueprint.BlueprintPlaceSession;
import dev.rew1nd.sableschematicapi.api.blueprint.BlueprintSaveSession;
import dev.rew1nd.sableschematicapi.api.blueprint.SableBlueprintEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashMap;
import java.util.Map;

/** Copies the world-saved rack links using blueprint-local coordinates for both endpoints. */
final class FoldingMagazineBlueprintEvent implements SableBlueprintEvent {
    @Override
    public ResourceLocation id() {
        return ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "folding_magazine_racks");
    }

    @Override
    public void onSaveAfterBlocks(BlueprintSaveSession session, CompoundTag extraData) {
        Map<BlockPos, BlueprintBlockRef> refs = new HashMap<>();
        for (var block : session.savedBlocks().blocks()) {
            if (canBeEndpoint(block.state())) refs.put(block.storagePos(), block.ref());
        }
        ListTag bindings = new ListTag();
        FoldingMagazineLaunches.forEachBindingWithin(session.level(), refs.keySet(), (door, rack) -> {
            CompoundTag entry = new CompoundTag();
            entry.put("Door", writeRef(refs.get(door)));
            entry.put("Rack", writeRef(refs.get(rack)));
            bindings.add(entry);
        });
        if (!bindings.isEmpty()) extraData.put("Bindings", bindings);
    }

    @Override
    public void onPlaceAfterBlocks(BlueprintPlaceSession session, CompoundTag extraData) {
        ListTag bindings = extraData.getList("Bindings", Tag.TAG_COMPOUND);
        if (bindings.isEmpty()) return;

        // Only link blocks that this placement actually created.
        Map<BlueprintBlockRef, BlockPos> placed = new HashMap<>();
        for (var block : session.placedBlocks().blocks()) {
            if (canBeEndpoint(block.state())) placed.put(block.ref(), block.storagePos());
        }
        for (int i = 0; i < bindings.size(); i++) {
            CompoundTag entry = bindings.getCompound(i);
            BlockPos door = placed.get(readRef(entry.getCompound("Door")));
            BlockPos rack = placed.get(readRef(entry.getCompound("Rack")));
            if (door != null && rack != null) FoldingMagazineLaunches.restoreBinding(session.level(), door, rack);
        }
    }

    private static boolean canBeEndpoint(BlockState state) {
        return state.is(ModBlocks.FOLDING_MAGAZINE.get()) || FoldingMagazineLaunches.supportsRack(state);
    }

    private static CompoundTag writeRef(BlueprintBlockRef ref) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("SubLevelId", ref.subLevelId());
        tag.putLong("LocalPos", ref.localPos().asLong());
        return tag;
    }

    private static BlueprintBlockRef readRef(CompoundTag tag) {
        if (!tag.contains("SubLevelId", Tag.TAG_INT) || !tag.contains("LocalPos", Tag.TAG_LONG)) return null;
        return new BlueprintBlockRef(tag.getInt("SubLevelId"), BlockPos.of(tag.getLong("LocalPos")));
    }
}

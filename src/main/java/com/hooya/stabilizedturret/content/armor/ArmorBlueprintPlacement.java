package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.Copypoly;
import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.level.BlockEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Stages the structural changes of a group edit with NeoForge's block snapshots. */
final class ArmorBlueprintPlacement {
    record Changes(Map<BlockPos, PolyBlockEntity> placed, Runnable publish) {}
    private record Removal(PolyBlockEntity block, BlockState replacement, List<ItemStack> refunds) {}
    private ArmorBlueprintPlacement() {}

    static Changes stage(ServerPlayer player, Map<BlockPos, PolyBlockEntity.PreparedDocument> documents,
                         Set<PolyBlockEntity> removing, Runnable revalidate, Runnable validateRetained) {
        if (documents.isEmpty() && removing.isEmpty()) return new Changes(Map.of(), () -> {});
        var level = player.serverLevel();
        if (level.captureBlockSnapshots || level.restoringBlockSnapshots || !level.capturedBlockSnapshots.isEmpty())
            throw new IllegalArgumentException("busy");

        var inventory = player.getInventory();
        var item = Copypoly.ITEM.get();
        int cost = documents.size();
        if (!player.isCreative() && inventory.countItem(item) < cost)
            throw new IllegalArgumentException("blueprint_inventory");

        var removals = removing.stream().map(block -> prepareRemoval(player,block)).toList();
        revalidate.run();
        var state = Copypoly.POLY.get().defaultBlockState();
        var placed = new LinkedHashMap<BlockPos, PolyBlockEntity>();
        var placements = new ArrayList<BlockSnapshot>();
        var deletions = new ArrayList<BlockSnapshot>();
        boolean committed = false;
        try {
            level.captureBlockSnapshots = true;
            try {
                for (var entry : documents.entrySet()) {
                    var pos = entry.getKey();
                    if (!level.isEmptyBlock(pos) || !level.setBlock(pos, state, Block.UPDATE_ALL)
                            || !(level.getBlockEntity(pos) instanceof PolyBlockEntity block))
                        throw new IllegalArgumentException("blueprint_space");
                    block.stageDocument(entry.getValue());
                    if (!level.isUnobstructed(state, pos, CollisionContext.empty()))
                        throw new IllegalArgumentException("blueprint_entity");
                    placed.put(pos, block);
                }
            } finally {
                level.captureBlockSnapshots = false;
                placements.addAll(level.capturedBlockSnapshots);
                level.capturedBlockSnapshots.clear();
            }

            boolean denied = placements.size() == 1
                ? EventHooks.onBlockPlace(player, placements.getFirst(), Direction.UP)
                : !placements.isEmpty() && EventHooks.onMultiBlockPlace(player, List.copyOf(placements), Direction.UP);
            if (denied) throw new IllegalArgumentException("permission");
            validateRetained.run();
            for (var entry : placed.entrySet()) {
                var block = entry.getValue();
                if (level.getBlockEntity(entry.getKey()) != block || block.isRemoved()
                        || block.document() != documents.get(entry.getKey()).document())
                    throw new IllegalArgumentException("changed");
                if (!level.isUnobstructed(state, entry.getKey(), CollisionContext.empty()))
                    throw new IllegalArgumentException("blueprint_entity");
            }

            level.captureBlockSnapshots = true;
            try {
                ArmorGroups.deferRemoval(removing, () -> {
                    for (var removal : removals) {
                        var pos = removal.block.getBlockPos();
                        if (level.getBlockEntity(pos) != removal.block
                                || !level.setBlock(pos, removal.replacement, Block.UPDATE_ALL | Block.UPDATE_MOVE_BY_PISTON)
                                || level.getBlockState(pos) != removal.replacement)
                            throw new IllegalArgumentException("changed");
                    }
                });
            } finally {
                level.captureBlockSnapshots = false;
                deletions.addAll(level.capturedBlockSnapshots);
                level.capturedBlockSnapshots.clear();
            }

            if (!player.isCreative() && cost > 0) {
                if (inventory.countItem(item) < cost) throw new IllegalArgumentException("blueprint_inventory");
                ContainerHelper.clearOrCountMatchingItems(inventory, stack -> stack.is(item), cost, false);
                inventory.setChanged();
            }
            committed = true;
        } finally {
            if (!committed) {
                level.restoringBlockSnapshots = true;
                try {
                    restore(deletions);
                    restore(placements);
                } finally {
                    level.restoringBlockSnapshots = false;
                }
            }
        }

        return new Changes(Map.copyOf(placed), () -> {
            for (var removal : removals)
                for (var stack : removal.refunds) inventory.placeItemBackInInventory(stack);
            for (var snapshot : deletions) {
                var pos = snapshot.getPos();
                level.markAndNotifyBlock(pos, level.getChunkAt(pos), snapshot.getState(), snapshot.getCurrentState(),
                    Block.UPDATE_ALL, Block.UPDATE_LIMIT);
            }
            for (var snapshot : placements) {
                var pos = snapshot.getPos();
                state.onPlace(level, pos, snapshot.getState(), false);
                level.markAndNotifyBlock(pos, level.getChunkAt(pos), snapshot.getState(), state, snapshot.getFlags(), Block.UPDATE_LIMIT);
            }
            player.inventoryMenu.broadcastChanges();
        });
    }

    private static Removal prepareRemoval(ServerPlayer player, PolyBlockEntity block) {
        var level = player.serverLevel();
        var pos = block.getBlockPos();
        var state = block.getBlockState();
        var replacement = state.getFluidState().createLegacyBlock();
        if (NeoForge.EVENT_BUS.post(new BlockEvent.BreakEvent(level,pos,state,player)).isCanceled())
            throw new IllegalArgumentException("permission");
        if (player.isCreative()) return new Removal(block,replacement,List.of());
        var refunds = new ArrayList<>(Block.getDrops(state,level,pos,block,player,ItemStack.EMPTY));
        if (!block.getConsumedItem().isEmpty()) refunds.add(block.getConsumedItem().copy());
        return new Removal(block,replacement,refunds);
    }

    private static void restore(List<BlockSnapshot> snapshots) {
        for (var snapshot : snapshots.reversed())
            snapshot.restore(Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);
    }
}

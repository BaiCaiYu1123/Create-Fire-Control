package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.Copypoly;
import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Stages new cells with NeoForge's placement snapshots before spending the player's blocks. */
final class ArmorBlueprintPlacement {
    private ArmorBlueprintPlacement() {}

    static Runnable place(ServerPlayer player, Map<BlockPos, PolyShape> documents, Runnable revalidate) {
        return place(player,documents,revalidate,false);
    }
    static Runnable place(ServerPlayer player, Map<BlockPos, PolyShape> documents, Runnable revalidate,boolean confirmed) {
        return place(player,documents,revalidate,confirmed,Map.of());
    }
    static Runnable place(ServerPlayer player, Map<BlockPos, PolyShape> documents, Runnable revalidate,boolean confirmed,
                          Map<BlockPos,List<Polyhedron.Box>> collision) {
        var level = player.serverLevel();
        if (level.captureBlockSnapshots || level.restoringBlockSnapshots || !level.capturedBlockSnapshots.isEmpty())
            throw new IllegalArgumentException("busy");

        var inventory = player.getInventory();
        var item = Copypoly.ITEM.get();
        int cost = documents.size();
        if (!player.isCreative() && inventory.countItem(item) < cost)
            throw new IllegalArgumentException("blueprint_inventory");

        var state = Copypoly.POLY.get().defaultBlockState();
        var placed = new LinkedHashMap<BlockPos, PolyBlockEntity>();
        List<BlockSnapshot> snapshots = List.of();
        boolean committed = false;
        try {
            level.captureBlockSnapshots = true;
            try {
                for (var entry : documents.entrySet()) {
                    var pos = entry.getKey();
                    if (!level.isEmptyBlock(pos) || !level.setBlock(pos, state, Block.UPDATE_ALL)
                            || !(level.getBlockEntity(pos) instanceof PolyBlockEntity block))
                        throw new IllegalArgumentException("blueprint_space");
                    block.stageDocument(entry.getValue(),confirmed,collision.get(pos));
                    if (!level.isUnobstructed(state, pos, CollisionContext.empty()))
                        throw new IllegalArgumentException("blueprint_entity");
                    placed.put(pos, block);
                }
            } finally {
                level.captureBlockSnapshots = false;
                snapshots = List.copyOf(level.capturedBlockSnapshots);
                level.capturedBlockSnapshots.clear();
            }

            boolean denied = snapshots.size() == 1
                ? EventHooks.onBlockPlace(player, snapshots.getFirst(), Direction.UP)
                : EventHooks.onMultiBlockPlace(player, snapshots, Direction.UP);
            if (denied) throw new IllegalArgumentException("permission");
            revalidate.run();
            for (var entry : placed.entrySet()) {
                var block = entry.getValue();
                if (level.getBlockEntity(entry.getKey()) != block || block.isRemoved()
                        || !block.document().equals(documents.get(entry.getKey())))
                    throw new IllegalArgumentException("changed");
                if (!level.isUnobstructed(state, entry.getKey(), CollisionContext.empty()))
                    throw new IllegalArgumentException("blueprint_entity");
            }
            if (!player.isCreative()) {
                if (inventory.countItem(item) < cost) throw new IllegalArgumentException("blueprint_inventory");
                ContainerHelper.clearOrCountMatchingItems(inventory, stack -> stack.is(item), cost, false);
                inventory.setChanged();
            }
            committed = true;
        } finally {
            if (!committed) {
                level.restoringBlockSnapshots = true;
                try {
                    for (var snapshot : snapshots.reversed())
                        snapshot.restore(Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);
                } finally {
                    level.restoringBlockSnapshots = false;
                }
            }
        }

        // Finalize the same notifications as BlockItem once the existing cells have also been updated.
        var accepted = snapshots;
        return () -> {
            for (var snapshot : accepted) {
                var pos = snapshot.getPos();
                state.onPlace(level, pos, snapshot.getState(), false);
                level.markAndNotifyBlock(pos, level.getChunkAt(pos), snapshot.getState(), state, snapshot.getFlags(), Block.UPDATE_LIMIT);
            }
            placed.values().forEach(PolyBlockEntity::publishGeometryChange);
            player.inventoryMenu.broadcastChanges();
        };
    }
}

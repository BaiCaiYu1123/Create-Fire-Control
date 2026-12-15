package com.hooya.stabilizedturret.content.magazine;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.copypoly.compat.PhysicsCompat;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class FoldingMagazinePhysics {
    private static final Map<ServerLevel, Updates> UPDATES = new WeakHashMap<>();

    private record Updates(Set<BlockPos> dirty, Set<BlockPos> moving, Set<SectionPos> sections) {
        Updates() {
            this(new LinkedHashSet<>(), new LinkedHashSet<>(), new LinkedHashSet<>());
        }
    }

    private FoldingMagazinePhysics() {}

    static void markDirty(ServerLevel level, BlockPos pos) {
        UPDATES.computeIfAbsent(level, ignored -> new Updates()).dirty.add(pos.immutable());
    }

    static void markSection(ServerLevel level, BlockPos pos) {
        UPDATES.computeIfAbsent(level, ignored -> new Updates()).sections.add(SectionPos.of(pos));
    }

    static void animate(ServerLevel level, BlockPos anchor) {
        if (Sable.HELPER.getContaining(level, anchor) != null) {
            UPDATES.computeIfAbsent(level, ignored -> new Updates()).moving.add(anchor.immutable());
        }
    }

    @SubscribeEvent
    public static void tick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        Updates updates = UPDATES.get(level);
        if (updates == null) return;
        for (SectionPos section : updates.sections) attachSection(level, section);
        updates.sections.clear();
        updates.moving.removeIf(anchor -> {
            var state = FoldingMagazineBlock.shapeState(level, anchor);
            if (!(state.getBlock() instanceof FoldingMagazineBlock)
                    || !(level.getBlockEntity(anchor) instanceof FoldingMagazineBlockEntity entity)) return true;
            var orientation = FoldingMagazineOrientation.of(state);
            updates.dirty.add(anchor);
            for (BlockPos cell : FoldingMagazineSpaceBlock.coveredCells(level, anchor, orientation)) {
                updates.dirty.add(orientation.offset(anchor, cell.getX(), cell.getY(), cell.getZ()));
            }
            return !entity.isMoving(level.getGameTime());
        });
        // Block-state edits already reach Sable. This also republishes changed shapes in cells with the same state.
        for (BlockPos pos : updates.dirty) {
            if (FoldingMagazineBlock.isMagazine(FoldingMagazineBlock.shapeState(level, pos))) {
                PhysicsCompat.shapeChanged(level, pos);
            }
        }
        updates.dirty.clear();
        if (updates.moving.isEmpty()) UPDATES.remove(level);
    }

    private static void attachSection(ServerLevel level, SectionPos pos) {
        var system = SubLevelPhysicsSystem.get(level);
        if (system == null || !(Sable.HELPER.getContaining(level, pos) instanceof ServerSubLevel body)
                || body.isRemoved() || body.getMassTracker().getCenterOfMass() == null) return;
        var chunk = level.getChunkSource().getChunkNow(pos.x(), pos.z());
        if (chunk == null) return;
        var section = chunk.getSection(chunk.getSectionIndex(pos.minBlockY()));
        if (!section.maybeHas(FoldingMagazineBlock::isMagazine)) return;
        // The ordinary block-change path uploads a new section without its body's ID.
        // Attach it after the plot and body have incorporated the new blocks.
        body.getPlot().updateBoundingBox();
        var pipeline = system.getPipeline();
        pipeline.onStatsChanged(body);
        pipeline.handleChunkSectionRemoval(pos.x(), pos.y(), pos.z());
        pipeline.handleChunkSectionAddition(section, pos.x(), pos.y(), pos.z(), true);
        system.getTicketManager().addTicketForSection(level, pos);
    }
}

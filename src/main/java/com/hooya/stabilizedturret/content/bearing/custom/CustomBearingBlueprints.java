package com.hooya.stabilizedturret.content.bearing.custom;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.BindingRef;
import com.hooya.stabilizedturret.content.controller.StabilizerControllerBlockEntity;
import com.hooya.stabilizedturret.content.display.ConnectedDisplayBlockEntity;
import com.mojang.logging.LogUtils;
import com.simibubi.create.content.contraptions.Contraption;
import dev.rew1nd.sableschematicapi.api.blueprint.BlueprintEntityPlaceContext;
import dev.rew1nd.sableschematicapi.api.blueprint.BlueprintEntitySaveContext;
import dev.rew1nd.sableschematicapi.api.blueprint.BlueprintPlaceSession;
import dev.rew1nd.sableschematicapi.api.blueprint.BlueprintSaveSession;
import dev.rew1nd.sableschematicapi.api.blueprint.SableBlueprintEntityMapper;
import dev.rew1nd.sableschematicapi.api.blueprint.SableBlueprintEvent;
import dev.rew1nd.sableschematicapi.api.blueprint.SableBlueprintEventRegistry;
import dev.rew1nd.sableschematicapi.api.blueprint.SableBlueprintMapperRegistry;
import dev.rew1nd.sableschematicapi.api.blueprint.SubLevelSaveFrame;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.companion.math.BoundingBox3i;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;

/** Photomancy owns the plot transforms; bearing attachments and their assembly origins are plot-local. */
final class CustomBearingBlueprints implements SableBlueprintEvent {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "custom_bearings");
    private static final ResourceLocation LEGACY_ID = ResourceLocation.fromNamespaceAndPath(CustomBearings.FLIGHT_CONTROL_MOD_ID, "custom_bearings");
    private static final String BEARINGS = "Bearings";
    private static final String SOURCE_BEARING = "SourceBearing";

    private record Mount(int parent, long cell) {
        static Mount read(CompoundTag bearing) {
            return new Mount(bearing.getInt("Parent"), bearing.getLong("Cell"));
        }
    }

    static void register() {
        SableBlueprintEventRegistry.register(new CustomBearingBlueprints());
        var handledByEvent = new SableBlueprintEntityMapper() {
            @Override public CompoundTag save(BlueprintEntitySaveContext context, CompoundTag tag) { return null; }
            @Override public CompoundTag beforeCreateEntity(BlueprintEntityPlaceContext context, CompoundTag tag) { return null; }
        };
        SableBlueprintMapperRegistry.register(CustomBearings.SURFACE.get(), handledByEvent);
        SableBlueprintMapperRegistry.register(CustomBearings.CONTRAPTION.get(), handledByEvent);
    }

    @Override public ResourceLocation id() { return ID; }

    @Override
    public void onSaveBeforeBlocks(BlueprintSaveSession session, CompoundTag data) {
        var frames = new ArrayList<>(session.frames());
        Map<UUID, ArrayList<ServerSubLevel>> children = new HashMap<>();
        for (var bearing : CustomBearings.loaded(session.level())) {
            if (bearing.parent() instanceof ServerSubLevel parent && bearing.physical() instanceof ServerSubLevel child) {
                children.computeIfAbsent(parent.getUniqueId(), ignored -> new ArrayList<>()).add(child);
            }
        }
        int nextId = frames.stream().mapToInt(SubLevelSaveFrame::blueprintId).max().orElse(-1) + 1;
        for (int i = 0; i < frames.size(); i++) {
            var attached = children.get(frames.get(i).sourceUuid());
            if (attached == null) continue;
            for (var child : attached) {
                if (session.blueprintId(child.getUniqueId()) != null) continue;
                var bounds = new BoundingBox3i(child.getPlot().getBoundingBox());
                if (bounds.volume() <= 0) continue;
                var origin = new BlockPos(bounds.minX(), bounds.minY(), bounds.minZ());
                var frame = new SubLevelSaveFrame(nextId++, child.getUniqueId(), child, bounds, origin, child.logicalPose());
                session.addFrame(frame);
                frames.add(frame);
            }
        }
    }

    @Override
    public void onSaveAfterBlocks(BlueprintSaveSession session, CompoundTag data) {
        var frames = new HashMap<UUID, SubLevelSaveFrame>();
        for (var frame : session.frames()) frames.put(frame.sourceUuid(), frame);
        var saved = new ListTag();
        for (var bearing : CustomBearings.loaded(session.level())) {
            var parent = bearing.parent();
            var frame = parent == null ? null : frames.get(parent.getUniqueId());
            if (frame != null) saved.add(saveBearing(session, frames, bearing, frame));
        }
        if (!saved.isEmpty()) data.put(BEARINGS, saved);
    }

    private static CompoundTag saveBearing(BlueprintSaveSession session, Map<UUID, SubLevelSaveFrame> frames,
                                           CustomBearingEntity bearing, SubLevelSaveFrame frame) {
        var tag = new CompoundTag();
        tag.putInt("Parent", frame.blueprintId());
        tag.putUUID(SOURCE_BEARING, bearing.getUUID());
        tag.putLong("Cell", bearing.cell().subtract(frame.blocksOrigin()).asLong());
        tag.putByte("Face", (byte) bearing.facing().get3DDataValue());
        tag.put("Settings", bearing.settings().save());
        tag.putLong("Root", bearing.assemblyRoot().subtract(frame.blocksOrigin()).asLong());
        tag.putFloat("Angle", bearing.currentAngle());
        if (bearing.physical() instanceof ServerSubLevel child) {
            var childFrame = frames.get(child.getUniqueId());
            if (childFrame != null) {
                tag.putInt("Child", childFrame.blueprintId());
                tag.putLong("ChildRoot", bearing.physicalRoot(child).subtract(childFrame.blocksOrigin()).asLong());
            }
        } else if (bearing.dynamic() instanceof CustomBearingContraption dynamic && dynamic.getContraption() != null) {
            var blocks = dynamic.getContraption().writeNBT(session.level().registryAccess(), false);
            blocks.remove("Anchor");
            blocks.remove("Stalled");
            // Keep the previous wrapper so existing blueprints use the same restore path.
            var saved = new CompoundTag();
            saved.put("Contraption", blocks);
            tag.put("Contraption", saved);
            tag.putFloat("Angle", dynamic.getAngle(1));
        }
        if (CustomBearings.flightControlInstalled()) CustomBearingFlightBlueprints.saveOwner(session, bearing, tag);
        return tag;
    }

    @Override
    public void onPlaceBeforeBlocks(BlueprintPlaceSession session, CompoundTag data) {
        // Route the manifests in the placement session before either handler restores entities.
        var extra = session.globalExtraData();
        var legacy = extra.getCompound(LEGACY_ID.toString());
        var legacyBearings = legacy.getList(BEARINGS, Tag.TAG_COMPOUND);
        if (legacyBearings.isEmpty()) return;

        // Flight Control's older handler shares the old key. Only Fire Control wrote SourceBearing there.
        boolean legacyHandlerPresent = SableBlueprintEventRegistry.events().stream().anyMatch(event -> LEGACY_ID.equals(event.id()));
        var bearings = data.getList(BEARINGS, Tag.TAG_COMPOUND);
        var mounts = new HashSet<Mount>();
        for (Tag entry : bearings) {
            var bearing = (CompoundTag) entry;
            if (bearing.contains("Cell", Tag.TAG_LONG)) mounts.add(Mount.read(bearing));
        }

        var remaining = new ListTag();
        for (Tag entry : legacyBearings) {
            var bearing = (CompoundTag) entry;
            if (!bearing.contains("Cell", Tag.TAG_LONG)) continue;
            if (legacyHandlerPresent && !bearing.hasUUID(SOURCE_BEARING)) {
                remaining.add(bearing);
            } else if (mounts.add(Mount.read(bearing))) {
                bearings.add(bearing);
            }
        }
        // A previously duplicated mount can have a record from each mod.
        remaining.removeIf(entry -> mounts.contains(Mount.read((CompoundTag) entry)));
        legacy.put(BEARINGS, remaining);
        if (!bearings.isEmpty()) {
            data.put(BEARINGS, bearings);
            extra.put(ID.toString(), data);
        }
    }

    @Override
    public void onPlaceAfterBlocks(BlueprintPlaceSession session, CompoundTag data) {
        var bearings = data.getList(BEARINGS, Tag.TAG_COMPOUND);
        if (bearings.isEmpty()) return;
        var owners = CustomBearings.flightControlInstalled()
                ? CustomBearingFlightBlueprints.findOwners(session) : Map.<BlockPos, BlockEntity>of();
        for (Tag entry : bearings) {
            try {
                placeBearing(session, owners, (CompoundTag) entry);
            } catch (RuntimeException failure) {
                LogUtils.getLogger().warn("Could not restore a custom bearing from a Sable blueprint", failure);
            }
        }
        for (var placed : session.placedBlocks().blockEntities()) {
            var host = placed.blockEntity();
            if (host instanceof StabilizerControllerBlockEntity controller) {
                for (var ref : controller.getAllFireControlBearingBindings()) restoreFireControlLink(session, host, ref);
            } else if (host instanceof ConnectedDisplayBlockEntity display) {
                for (var device : display.getDevices()) restoreFireControlLink(session, host, device.ref());
            }
        }
    }

    private static void restoreFireControlLink(BlueprintPlaceSession session, BlockEntity host, BindingRef ref) {
        var bearing = ref.resolveCustomBearing(session.level());
        if (bearing != null && session.subLevelUuidMap().containsValue(bearing.parentId())) bearing.fireControl().bind(host);
    }

    private static void placeBearing(BlueprintPlaceSession session, Map<BlockPos, BlockEntity> owners, CompoundTag tag) {
        var level = session.level();
        int frame = tag.getInt("Parent");
        var parent = session.placedSubLevel(frame);
        var origin = session.placedBlockOrigin(frame);
        if (parent == null || origin == null || !tag.contains("Cell", Tag.TAG_LONG)) return;
        BlockPos cell = origin.offset(BlockPos.of(tag.getLong("Cell")));
        Direction face = Direction.from3DDataValue(tag.getByte("Face"));
        if (CustomBearings.at(level, cell) != null || level.isOutsideBuildHeight(cell)) return;
        BlockPos support = cell.relative(face.getOpposite());
        if (Sable.HELPER.getContaining(level, support) != parent) return;
        ensureChunk(parent, support);
        if (Sable.HELPER.getContaining(level, cell) == parent) ensureChunk(parent, cell);
        var bearing = new CustomBearingEntity(CustomBearings.SURFACE.get(), level);
        if (tag.hasUUID(SOURCE_BEARING)) bearing.setUUID(session.allocateMappedUuid(tag.getUUID(SOURCE_BEARING)));
        bearing.mount(cell, face);
        bearing.setSettings(CustomBearingSettings.load(tag.getCompound("Settings")));
        BlockPos root = origin.offset(BlockPos.of(tag.getLong("Root")));
        if (!level.addFreshEntity(bearing)) return;
        if (bearing.settings().mode() == CustomBearingSettings.Mode.PHYSICAL && tag.contains("Child", Tag.TAG_INT)) {
            int childFrame = tag.getInt("Child");
            var child = session.placedSubLevel(childFrame);
            var childOrigin = session.placedBlockOrigin(childFrame);
            if (child != null && child != parent && childOrigin != null && tag.contains("ChildRoot", Tag.TAG_LONG)) {
                bearing.restorePhysicalAssembly(child, root, childOrigin.offset(BlockPos.of(tag.getLong("ChildRoot"))));
                bearing.setCurrentAngle(tag.getFloat("Angle"));
            }
        } else if (bearing.settings().mode() == CustomBearingSettings.Mode.DYNAMIC && tag.contains("Contraption", Tag.TAG_COMPOUND)) {
            var blocks = tag.getCompound("Contraption").getCompound("Contraption");
            var dynamic = placeContraption(parent, bearing, root, blocks, tag.getFloat("Angle"));
            if (dynamic != null) {
                bearing.setAssembly(dynamic.getUUID(), root, dynamic.getId());
                bearing.setCurrentAngle(dynamic.getAngle(1));
            }
        }
        if (!owners.isEmpty()) CustomBearingFlightBlueprints.restoreOwner(session, owners, bearing, tag);
    }

    @Nullable
    private static CustomBearingContraption placeContraption(ServerSubLevel parent, CustomBearingEntity bearing,
                                                            BlockPos root, CompoundTag savedBlocks, float angle) {
        if (savedBlocks.isEmpty() || !parent.getPlot().contains(new ChunkPos(root))) return null;
        var blocks = savedBlocks.copy();
        blocks.put("Anchor", NbtUtils.writeBlockPos(root));
        blocks.remove("Stalled");
        var structure = Contraption.fromNBT(bearing.level(), blocks, false);
        // Run Create's normal initialization against the new mount and reconstructed block data.
        var dynamic = CustomBearingContraption.create(bearing, structure, angle);
        if (!parent.getPlot().contains(dynamic.chunkPosition())) return null;
        ensureChunk(parent, dynamic.blockPosition());
        return bearing.level().addFreshEntity(dynamic) ? dynamic : null;
    }

    private static void ensureChunk(ServerSubLevel body, BlockPos pos) {
        var plot = body.getPlot();
        var chunk = new ChunkPos(pos);
        if (plot.getChunkHolder(plot.toLocal(chunk)) == null) plot.newEmptyChunk(chunk);
    }
}

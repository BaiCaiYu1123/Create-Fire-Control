package com.hooya.stabilizedturret.content.bearing.custom;

import dev.ryanhcode.sable.api.SubLevelHelper;
import dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.mixinterface.plot.SubLevelContainerHolder;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.plot.LevelPlot;
import dev.ryanhcode.sable.sublevel.storage.HoldingSubLevel;
import dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunkMap;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelStorage;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForgeMod;
import net.neoforged.neoforge.common.util.flag.FeatureFlagLoader;
import net.neoforged.neoforge.fluids.FluidType;
import net.neoforged.neoforge.registries.DeferredHolder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.joml.Vector2i;

import java.util.BitSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class CustomBearingMountTest {
    @BeforeAll
    static void bootstrap() {
        try (var flags = mockStatic(FeatureFlagLoader.class)) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
        }
    }

    @Test
    void legacyBearingMovesIntoTheSupportChunkAndKeepsItsAssemblyAndOwner() throws ReflectiveOperationException {
        BlockPos cell = new BlockPos(32, 70, 32);
        BlockPos support = cell.west();
        Level level = mock(Level.class, withSettings().extraInterfaces(SubLevelContainerHolder.class));
        var container = mock(SubLevelContainer.class);
        when(((SubLevelContainerHolder) level).sable$getPlotContainer()).thenReturn(container);

        UUID parentId = UUID.randomUUID();
        UUID assemblyId = UUID.randomUUID();
        var parent = mock(SubLevel.class);
        var pose = new Pose3d();
        when(parent.logicalPose()).thenReturn(pose);
        var plot = mock(LevelPlot.class);
        when(plot.getSubLevel()).thenReturn(parent);
        when(container.getPlot(support.getX() >> 4, support.getZ() >> 4)).thenReturn(plot);

        var bearing = createBearing(level);
        var mount = new CompoundTag();
        mount.putLong("Cell", cell.asLong());
        mount.putByte("Face", (byte) Direction.EAST.get3DDataValue());
        mount.putUUID("Parent", parentId);
        var assembly = new CompoundTag();
        assembly.putUUID("Id", assemblyId);
        assembly.putLong("Root", cell.east().asLong());
        var save = new CompoundTag();
        save.put("Mount", mount);
        save.put("Assembly", assembly);
        save.putLong("Owner", new BlockPos(0, 1, -3).asLong());
        bearing.readAdditionalSaveData(save);
        Vec3 legacy = new Vec3(430, 113, 3701);
        bearing.setPos(legacy);

        bearing.restoreStorageAnchor();
        assertEquals(legacy, bearing.position());

        when(container.getSubLevel(parentId)).thenReturn(parent);
        bearing.restoreStorageAnchor();
        assertEquals(support, bearing.blockPosition());
        assertEquals(cell, bearing.cell());
        assertTrue(bearing.assembled());

        Vec3 anchor = bearing.position();
        Vec3 oldCenter = bearing.worldCenter(1);
        pose.position().add(500, 0, -1200);
        bearing.restoreStorageAnchor();
        assertEquals(anchor, bearing.position());
        assertNotEquals(oldCenter, bearing.worldCenter(1));

        var migrated = new CompoundTag();
        bearing.addAdditionalSaveData(migrated);
        assertEquals(mount, migrated.getCompound("Mount"));
        assertEquals(assembly, migrated.getCompound("Assembly"));
        assertEquals(save.getLong("Owner"), migrated.getLong("Owner"));
    }

    @Test
    void savedPhysicalBearingsJoinTheSableChainInBothDirections() throws ReflectiveOperationException {
        Level level = mock(Level.class, withSettings().extraInterfaces(SubLevelContainerHolder.class));
        var container = mock(SubLevelContainer.class);
        when(((SubLevelContainerHolder) level).sable$getPlotContainer()).thenReturn(container);
        var parent = connectionBody(level, container);
        var child = connectionBody(level, container);
        var grandchild = connectionBody(level, container);
        var outer = createBearing(level);
        restorePhysicalConnection(outer, parent, child, BlockPos.ZERO);
        var inner = createBearing(level);
        restorePhysicalConnection(inner, child, grandchild, BlockPos.ZERO.above());

        assertEquals(Set.of(parent), Set.copyOf(SubLevelHelper.getConnectedChain(parent)));
        outer.setIndexed(true);
        inner.setIndexed(true);
        assertEquals(Set.of(parent, child, grandchild), Set.copyOf(SubLevelHelper.getConnectedChain(parent)));
        assertEquals(Set.of(parent, child, grandchild), Set.copyOf(SubLevelHelper.getConnectedChain(grandchild)));
        assertEquals(List.of(child), CustomBearingConnections.children(parent));
        assertEquals(List.of(grandchild), CustomBearingConnections.children(child));
        assertTrue(CustomBearingConnections.children(grandchild).isEmpty());

        when(container.getSubLevel(grandchild.getUniqueId())).thenReturn(null);
        assertTrue(CustomBearingConnections.children(child).isEmpty());
        assertEquals(Set.of(parent, child), Set.copyOf(SubLevelHelper.getConnectedChain(parent)));
        when(container.getSubLevel(grandchild.getUniqueId())).thenReturn(grandchild);
        assertEquals(Set.of(parent, child, grandchild), Set.copyOf(SubLevelHelper.getConnectedChain(parent)));

        SubLevel newParent = connectionBody(level, container);
        restorePhysicalConnection(outer, newParent, child, BlockPos.ZERO.north());
        assertTrue(CustomBearingConnections.children(parent).isEmpty());
        assertEquals(List.of(child), CustomBearingConnections.children(newParent));
        assertEquals(Set.of(parent), Set.copyOf(SubLevelHelper.getConnectedChain(parent)));
        assertEquals(Set.of(newParent, child, grandchild), Set.copyOf(SubLevelHelper.getConnectedChain(grandchild)));

        outer.clearAssembly();
        assertEquals(Set.of(child, grandchild), Set.copyOf(SubLevelHelper.getConnectedChain(grandchild)));
        inner.setSettings(inner.settings().withMode(CustomBearingSettings.Mode.DYNAMIC));
        assertEquals(Set.of(grandchild), Set.copyOf(SubLevelHelper.getConnectedChain(grandchild)));
        inner.setSettings(inner.settings().withMode(CustomBearingSettings.Mode.PHYSICAL));
        assertEquals(Set.of(child, grandchild), Set.copyOf(SubLevelHelper.getConnectedChain(grandchild)));
        inner.setIndexed(false);
        assertEquals(Set.of(grandchild), Set.copyOf(SubLevelHelper.getConnectedChain(grandchild)));
        outer.setIndexed(false);
    }

    private static SubLevel connectionBody(Level level, SubLevelContainer container) {
        var body = mock(SubLevel.class);
        var plot = mock(LevelPlot.class);
        var id = UUID.randomUUID();
        when(body.getLevel()).thenReturn(level);
        when(body.getUniqueId()).thenReturn(id);
        when(body.getPlot()).thenReturn(plot);
        when(container.getSubLevel(id)).thenReturn(body);
        when(plot.getBlockEntityActors()).thenReturn(List.of(new BlockEntitySubLevelActor() {
            @Override
            public Iterable<SubLevel> sable$getConnectionDependencies() {
                return CustomBearingConnections.dependencies(body);
            }
        }));
        return body;
    }

    private static void restorePhysicalConnection(CustomBearingEntity bearing, SubLevel parent, SubLevel child, BlockPos cell) {
        var mount = new CompoundTag();
        mount.putLong("Cell", cell.asLong());
        mount.putUUID("Parent", parent.getUniqueId());
        var assembly = new CompoundTag();
        assembly.putUUID("Id", child.getUniqueId());
        var save = new CompoundTag();
        save.put("Mount", mount);
        save.put("Assembly", assembly);
        save.put("Configuration", CustomBearingSettings.DEFAULT.withMode(CustomBearingSettings.Mode.PHYSICAL).save());
        bearing.readAdditionalSaveData(save);
    }

    @Test
    void sidewaysBearingIgnoresFrontAndBackAndUsesItsOwnVerticalNeighbors() throws ReflectiveOperationException {
        Level level = mock(Level.class);
        BlockPos cell = new BlockPos(5, 70, 6);
        var bearing = createBearing(level);
        bearing.mount(cell, Direction.EAST);
        var controller = mock(CustomBearingController.class, CALLS_REAL_METHODS);
        controller.bearing = bearing;
        controller.resetAssemblyControl();
        var drive = new CustomBearingSettings.Drive(-20, 20, 30);
        bearing.setSettings(bearing.settings().withDrive(drive));

        when(level.hasChunkAt(cell.west())).thenReturn(true);
        when(level.hasChunkAt(cell.east())).thenReturn(true);
        when(level.getSignal(cell.west(), Direction.WEST)).thenReturn(15);
        when(level.getSignal(cell.east(), Direction.EAST)).thenReturn(8);
        controller.sampleRedstone(level);
        assertFalse(controller.predictsFCCFlapWhenUnavailable());

        when(level.hasChunkAt(cell.above())).thenReturn(true);
        when(level.getSignal(cell.above(), Direction.UP)).thenReturn(10);
        controller.sampleRedstone(level);
        assertTrue(controller.predictsFCCFlapWhenUnavailable());
        assertEquals(drive.redstoneTarget(10), controller.getFCCFlapNativeTargetAngleDeg());

        when(level.hasChunkAt(cell.below())).thenReturn(true);
        when(level.getSignal(cell.below(), Direction.DOWN)).thenReturn(15);
        controller.sampleRedstone(level);
        assertEquals(drive.redstoneTarget(-5), controller.getFCCFlapNativeTargetAngleDeg());

        bearing.setSettings(CustomBearingSettings.DEFAULT);
        assertFalse(controller.predictsFCCFlapWhenUnavailable());
        controller.sampleRedstone(level);
        assertFalse(controller.predictsFCCFlapWhenUnavailable());
        assertEquals(0.0, controller.directDriveStep());
    }

    @Test
    void shaftStopOnlyReturnsTheWingBearingToItsRestAngle() throws ReflectiveOperationException {
        var level = mock(Level.class);
        var bearing = createBearing(level);
        var controller = mock(CustomBearingController.class, CALLS_REAL_METHODS);
        controller.bearing = bearing;
        controller.resetAssemblyControl();
        doReturn(false).when(controller).isFCCFlapBearingLinked();
        var shaftRpm = CustomBearingController.class.getDeclaredField("kineticRpm");
        shaftRpm.setAccessible(true);
        bearing.setSettings(bearing.settings().withAngle(7));
        bearing.setCurrentAngle(25);

        controller.sampleRedstone(level);
        shaftRpm.setDouble(controller, -30);
        assertEquals(-9.0, controller.directDriveStep());
        shaftRpm.setDouble(controller, 0);
        assertEquals(0.0, controller.directDriveStep());
        shaftRpm.setDouble(controller, Double.NaN);
        assertEquals(0.0, controller.directDriveStep());
        assertEquals(25.0, controller.getFCCFlapNativeTargetAngleDeg());

        var drive = new CustomBearingSettings.Drive(-35, 45, 12);
        bearing.setSettings(bearing.settings().withDrive(drive));
        shaftRpm.setDouble(controller, 30);
        assertEquals(45.0, controller.getFCCFlapTargetAngleDeg());
        shaftRpm.setDouble(controller, -30);
        assertEquals(-35.0, controller.getFCCFlapTargetAngleDeg());
        assertEquals(180.0, controller.getFCCFlapMaxAngularSpeedDegPerSecond());
        for (double rpm : new double[]{0, Double.NaN}) {
            shaftRpm.setDouble(controller, rpm);
            assertTrue(Double.isNaN(controller.directDriveStep()));
            double target = controller.getFCCFlapTargetAngleDeg();
            double speed = controller.getFCCFlapMaxAngularSpeedDegPerSecond();
            assertEquals(7.0, target);
            assertEquals(72.0, speed);
            assertEquals(21.4, drive.advance(25, target, speed), 1e-9);
        }
    }

    @Test
    void savedPhysicalPlotIsKeptWhileUnloadedAndClearedWhenVacated() throws ReflectiveOperationException {
        var level = mock(ServerLevel.class, withSettings().extraInterfaces(SubLevelContainerHolder.class));
        var container = mock(ServerSubLevelContainer.class);
        when(((SubLevelContainerHolder) level).sable$getPlotContainer()).thenReturn(container);
        when(container.getHoldingChunkMap()).thenReturn(mock(SubLevelHoldingChunkMap.class));
        when(container.getOrigin()).thenReturn(new Vector2i(500, 700));
        when(container.getLogSideLength()).thenReturn(4);
        var occupancy = new BitSet();
        occupancy.set(17);
        when(container.getIndex(1, 1)).thenReturn(17);
        when(container.getOccupancy()).thenReturn(occupancy);

        var bearing = createBearing(level);
        var id = UUID.randomUUID();
        var root = new BlockPos(0, 62, 0);
        bearing.setSettings(CustomBearingSettings.DEFAULT.withMode(CustomBearingSettings.Mode.PHYSICAL));
        bearing.setAssembly(id, root, 0);
        bearing.rememberPhysicalPlot(new ChunkPos(501, 701));
        bearing.setAssembly(id, root.east(), 0);
        bearing.setOwnerOffset(new BlockPos(6, 2, -1));
        var saved = new CompoundTag();
        bearing.addAdditionalSaveData(saved);
        var loaded = createBearing(level);
        loaded.readAdditionalSaveData(saved);

        assertEquals(new ChunkPos(501, 701), loaded.physicalPlot());
        assertEquals(root.east(), loaded.assemblyRoot());
        loaded.assembly.reconcilePhysical(level);
        assertTrue(loaded.assembled());

        occupancy.clear(17);
        loaded.assembly.reconcilePhysical(level);
        assertFalse(loaded.assembled());
        assertEquals(bearing.ownerOffset(), loaded.ownerOffset());
        assertEquals(bearing.revision() + 1, loaded.revision());
    }

    @Test
    void ordinaryDisassemblyClearsLegacyReferenceOnlyWhenItsBodyIsGone(@TempDir Path folder) throws Exception {
        var level = mock(ServerLevel.class, withSettings().extraInterfaces(SubLevelContainerHolder.class));
        var container = mock(ServerSubLevelContainer.class);
        var holding = mock(SubLevelHoldingChunkMap.class);
        when(((SubLevelContainerHolder) level).sable$getPlotContainer()).thenReturn(container);
        when(container.getHoldingChunkMap()).thenReturn(holding);
        var storage = mock(SubLevelStorage.class);
        when(holding.getStorage()).thenReturn(storage);
        when(storage.getFolder()).thenReturn(folder);
        var bearing = createBearing(level);
        var id = UUID.randomUUID();
        bearing.setSettings(CustomBearingSettings.DEFAULT.withMode(CustomBearingSettings.Mode.PHYSICAL));
        bearing.setAssembly(id, BlockPos.ZERO, 0);

        when(holding.getHoldingSubLevel(id)).thenReturn(mock(HoldingSubLevel.class));
        assertEquals(CustomBearingAssembly.Result.NOT_LOADED, bearing.assembly.disassemble(level, null));
        assertTrue(bearing.assembled());

        when(holding.getHoldingSubLevel(id)).thenReturn(null);
        var tag = new CompoundTag();
        tag.putUUID("uuid", id);
        var payload = new ByteArrayOutputStream();
        NbtIo.writeCompressed(tag, payload);
        var region = ByteBuffer.allocate(8192);
        region.putInt(0, (1 << 8) | 1);
        region.position(4096);
        region.putInt(payload.size() + 1).put((byte) 0).put(payload.toByteArray());
        var file = folder.resolve("r.0.0.0.slvls");
        Files.write(file, region.array());
        assertEquals(CustomBearingAssembly.Result.NOT_LOADED, bearing.assembly.disassemble(level, null));
        assertTrue(bearing.assembled());

        Files.delete(file);
        assertEquals(CustomBearingAssembly.Result.NONE, bearing.assembly.disassemble(level, null));
        assertFalse(bearing.assembled());
    }

    private static CustomBearingEntity createBearing(Level level) throws ReflectiveOperationException {
        // NeoForge's entity constructor reads the empty fluid type before the test has a mod registry.
        var field = DeferredHolder.class.getDeclaredField("holder");
        field.setAccessible(true);
        var empty = NeoForgeMod.EMPTY_TYPE;
        Object previous = field.get(empty);
        if (previous == null) field.set(empty, Holder.direct(mock(FluidType.class)));
        try {
            return new CustomBearingEntity(EntityType.PIG, level);
        } finally {
            field.set(empty, previous);
        }
    }
}

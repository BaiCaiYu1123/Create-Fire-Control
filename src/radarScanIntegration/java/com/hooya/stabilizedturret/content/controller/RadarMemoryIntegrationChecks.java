package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.FireControlSettings;
import com.hooya.stabilizedturret.content.iff.FireControlMissileOwnership;
import com.hooya.stabilizedturret.network.RadarSessionPayload;
import com.hooya.stabilizedturret.network.AircraftRadarControlPayload.Action;
import com.hooya.stabilizedturret.registry.ModBlocks;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import java.util.*;

/** Real production scans and payloads; ghosts must never become guidance/RWR contacts. */
public final class RadarMemoryIntegrationChecks {
    public static void check(ServerLevel level) throws Exception {
        long before = level.getGameTime(); boolean raycast = FireControlSettings.RADAR_RAYCAST.get();
        try {
            checkAircraftSearchWindow(level);
            checkWideAircraftSearch(level);
            checkAircraftScanRoll(level);
            checkAircraftRadarModes(level);
            checkAircraftMissileContacts(level);
            checkAircraftMissileIntercepts(level);
            FireControlSettings.RADAR_RAYCAST.set(true);
            for (boolean aircraft : new boolean[]{true,false}) check(level, aircraft);
            if (Boolean.getBoolean("create_fire_control.radarMemoryMotionChecks")) {
                RadarMotionMatrixChecks.check(level);
                RadarLateralMotionIntegrationChecks.check(level);
                RadarLongRangeIntegrationChecks.check(level);
                RadarStabilityIntegrationChecks.check(level);
            }
        } finally { FireControlSettings.RADAR_RAYCAST.set(raycast); time(level,before); }
    }

    private static void checkAircraftSearchWindow(ServerLevel level) throws Exception {
        FireControlSettings.RADAR_RAYCAST.set(false);
        Vec3 origin = new Vec3(800.5, 226.0, 704.5);
        Computer radar = new Computer(origin, true, Set.of());
        radar.setLevel(level);
        var scan = StabilizerControllerBlockEntity.class.getDeclaredMethod("updateRadarScan");
        var mode = StabilizerControllerBlockEntity.class.getDeclaredMethod("setAircraftRadarSearchMode", AircraftRadarMode.class);
        var lock = StabilizerControllerBlockEntity.class.getDeclaredMethod("toggleAircraftTrack");
        scan.setAccessible(true);
        mode.setAccessible(true);
        lock.setAccessible(true);
        require(radar.getAircraftRadarSector().angles().equals(new AircraftRadarAngles(240, 240, 70, 30)),
                "A new controller has 240-degree limits and uses the first 70-by-30 search preset");

        AircraftRadarAngles narrowed = new AircraftRadarAngles(120, 120, 50, 50);
        CompoundTag settings = radar.saveWithoutMetadata(level.registryAccess());
        settings.remove(AircraftRadarPresets.TAG);
        narrowed.save(settings);
        radar.loadWithComponents(settings, level.registryAccess());

        SubLevel tracked = RadarVisibilityIntegrationChecks.body(level, pointAt(origin, 80, 21, 22));
        SubLevel inShiftedWindow = RadarVisibilityIntegrationChecks.body(level, pointAt(origin, 100, 42, 43));
        SubLevel outsideLimit = RadarVisibilityIntegrationChecks.body(level, pointAt(origin, 100, 62, 43));
        var container = SubLevelContainer.getContainer(level);
        try {
            next(level); scan.invoke(radar);
            require(radar.getAircraftSelectedTargetId().equals(tracked.getUniqueId())
                            && radar.getRadarContact(inShiftedWindow.getUniqueId()) == null,
                    "The initial search window is centered");
            next(level); scan.invoke(radar);
            AircraftRadarSector shifted = radar.getAircraftRadarSector();
            require(shifted.angles().equals(narrowed)
                            && Math.abs(shifted.centerAzimuth() - 21) < 0.5
                            && Math.abs(shifted.centerElevation() - 22) < 0.5
                            && radar.getRadarContact(inShiftedWindow.getUniqueId()) != null
                            && radar.getRadarContact(outsideLimit.getUniqueId()) == null,
                    "The 50-degree window follows the selected target on both axes and discovers a new contact");
            require(shifted.equals(RadarSessionPayload.from(radar).aircraftSector()),
                    "The client receives the same window used for discovery");

            move(tracked, pointAt(origin, 80, 40, 40));
            for (int i = 0; i < 3; i++) { next(level); scan.invoke(radar); }
            var atLimit = radar.getAircraftRadarSector();
            require(tracked.getUniqueId().equals(radar.getAircraftSelectedTargetId())
                            && atLimit.centerAzimuth() == 35.0 && atLimit.centerElevation() == 35.0
                            && radar.getRadarContact(outsideLimit.getUniqueId()) == null,
                    "Following a target near the edge keeps the window inside the mechanical limits");

            UUID trackedId = tracked.getUniqueId();
            var outsideCenteredWindow = new AircraftRadarSector.Bearing(40, 40);
            require(atLimit.contains(outsideCenteredWindow)
                            && !new AircraftRadarSector(narrowed, 0, 0).contains(outsideCenteredWindow),
                    "The stationary target is only inside the shifted scan window");
            mode.invoke(radar, AircraftRadarMode.DOGFIGHT);
            next(level); scan.invoke(radar);
            mode.invoke(radar, AircraftRadarMode.HELMET);
            next(level); scan.invoke(radar);
            require(radar.getRadarContact(trackedId) == null, "The target is outside both capture modes");
            mode.invoke(radar, AircraftRadarMode.SEARCH);
            next(level); scan.invoke(radar);
            require(atLimit.equals(radar.getAircraftRadarSector())
                            && trackedId.equals(radar.getAircraftSelectedTargetId())
                            && radar.getRadarContact(trackedId) != null
                            && radar.getRadarContact(trackedId).velocity().lengthSqr() == 0.0,
                    "TWS rediscovers the unmoved target after cycling through both capture modes");

            lock.invoke(radar);
            next(level); scan.invoke(radar);
            require(radar.getAircraftRadarMode() == AircraftRadarMode.TRACK, "The resumed TWS target can be locked");
            lock.invoke(radar);
            require(radar.getAircraftRadarMode() == AircraftRadarMode.SEARCH
                            && atLimit.equals(radar.getAircraftRadarSector())
                            && radar.getRadarContact(trackedId) != null,
                    "Releasing TRK immediately rescans the previous TWS window");

            move(tracked, pointAt(origin, 80, 16, 17));
            for (int i = 0; i < 3; i++) { next(level); scan.invoke(radar); }
            AircraftRadarSector followed = radar.getAircraftRadarSector();
            require(tracked.getUniqueId().equals(radar.getAircraftSelectedTargetId())
                            && Math.abs(followed.centerAzimuth() - 16) < 0.5
                            && Math.abs(followed.centerElevation() - 17) < 0.5,
                    "The window follows the same target as it moves");

            AircraftRadarSector centered = new AircraftRadarSector(narrowed, 0, 0);
            move(tracked, pointAt(origin, 80, 70, 17));
            next(level); scan.invoke(radar);
            require(radar.getRadarContact(tracked.getUniqueId()) == null
                            && tracked.getUniqueId().equals(radar.getAircraftSelectedTargetId())
                            && centered.equals(radar.getAircraftRadarSector())
                            && centered.equals(RadarSessionPayload.from(radar).aircraftSector()),
                    "Loss of a live track recenters both axes immediately, while identity stays in memory");
            move(tracked, pointAt(origin, 80, -17, -18));
            next(level); scan.invoke(radar);
            require(radar.getRadarContact(tracked.getUniqueId()) != null,
                    "Discovery resumes in the centered window");
            next(level); scan.invoke(radar);
            var reacquired = radar.getAircraftRadarSector();
            require(Math.abs(reacquired.centerAzimuth() + 17) < 0.5
                            && Math.abs(reacquired.centerElevation() + 18) < 0.5,
                    "The window follows the reacquired target on both axes");

            container.removeSubLevel(tracked, SubLevelRemovalReason.REMOVED);
            next(level); scan.invoke(radar);
            require(radar.getRadarContact(tracked.getUniqueId()) == null, "A lost contact is removed from discovery");
            time(level, level.getGameTime() + RadarContactMemory.AIRCRAFT_TICKS); scan.invoke(radar);
            require(centered.equals(radar.getAircraftRadarSector()) && radar.getAircraftSelectedTargetId() == null,
                    "The window stays centered after target memory expires");
        } finally {
            if (!tracked.isRemoved()) container.removeSubLevel(tracked, SubLevelRemovalReason.REMOVED);
            container.removeSubLevel(inShiftedWindow, SubLevelRemovalReason.REMOVED);
            container.removeSubLevel(outsideLimit, SubLevelRemovalReason.REMOVED);
            RadarLockMemory.clear(radar);
        }

        CompoundTag oldTag = new CompoundTag();
        oldTag.putDouble("AircraftRadarHorizontalHalfAngle", 32.5);
        oldTag.putDouble("AircraftRadarVerticalAngle", 111.0);
        radar.loadWithComponents(oldTag, level.registryAccess());
        require(radar.getAircraftRadarCaptureAngles().equals(AircraftRadarCaptureAngles.DEFAULT),
                "Old saves default to 5-degree dogfight and 3-degree helmet capture");
        require(radar.getAircraftRadarKeys().equals(AircraftRadarKeys.DEFAULT), "Old saves retain the default R lock");
        require(radar.setAircraftRadarKey(Action.CYCLE_MODE, "mouse_3")
                        && radar.setAircraftRadarKey(Action.LOCK, ""),
                "Radar bindings accept mouse buttons and an explicit unbind");
        require(radar.getAircraftRadarSector().angles().equals(new AircraftRadarAngles(240, 240, 65, 111)),
                "Older saves migrate horizontal half-angles and keep stored search angles");

        CompoundTag newTag = radar.saveWithoutMetadata(level.registryAccess());
        newTag.putDouble("AircraftRadarMaxAzimuth", 48.5);
        newTag.putDouble("AircraftRadarMaxElevation", 29.25);
        newTag.putDouble("AircraftRadarSearchAzimuth", 78.0);
        newTag.putDouble("AircraftRadarSearchElevation", 44.5);
        new AircraftRadarCaptureAngles(8.25, 4.5).save(newTag);
        newTag.put(AircraftRadarPresets.TAG, new AircraftRadarPresets(List.of(new AircraftRadarPresets.Search(78, 44.5)),
                List.of(500.0, 148_000.0), 0, 1).save());
        radar.loadWithComponents(newTag, level.registryAccess());
        Computer restored = new Computer(origin, true, Set.of());
        restored.loadWithComponents(radar.saveWithoutMetadata(level.registryAccess()), level.registryAccess());
        restored.setLevel(level);
        var restoredKeys = new AircraftRadarKeys("", "", "mouse_3", "");
        require(restored.getAircraftRadarKeys().equals(restoredKeys)
                        && AircraftRadarKeys.load(restored.inputUiState()).equals(restoredKeys)
                        && RadarSessionPayload.from(restored).aircraftRadarKeys().equals(restoredKeys),
                "The saved keys reach both the configuration screen and the active radar session");
        Computer independent = new Computer(origin.add(32, 0, 0), true, Set.of());
        independent.setLevel(level);
        require(RadarSessionPayload.from(independent).aircraftRadarKeys().equals(AircraftRadarKeys.DEFAULT),
                "A different fire control computer keeps its own bindings");
        var restoredSector = restored.getAircraftRadarSector();
        require(restoredSector.angles().equals(new AircraftRadarAngles(48.5, 29.25, 78, 44.5))
                        && restored.getAircraftRadarRange() == 148_000.0
                        && restored.getAircraftRadarPresets().distanceIndex() == 1
                        && restored.getAircraftRadarCaptureAngles().equals(new AircraftRadarCaptureAngles(8.25, 4.5))
                        && restoredSector.centerAzimuth() == 0 && restoredSector.centerElevation() == 0
                        && !restoredSector.contains(new AircraftRadarSector.Bearing(25, 0))
                        && !restoredSector.contains(new AircraftRadarSector.Bearing(0, 15)),
                "All four settings survive saving and the effective search stays inside both limits");
        StabilizedTurret.LOGGER.info("AIRCRAFT RADAR LIMITS PASS: window movement, limits, TWS resumption with a stationary target, recentering and persistence");
    }

    private static void checkWideAircraftSearch(ServerLevel level) throws Exception {
        Vec3 origin = new Vec3(1000.5, 226.0, 904.5);
        Computer radar = new Computer(origin, true, Set.of());
        radar.setLevel(level);
        var scan = StabilizerControllerBlockEntity.class.getDeclaredMethod("updateRadarScan");
        scan.setAccessible(true);
        CompoundTag settings = radar.saveWithoutMetadata(level.registryAccess());
        settings.remove(AircraftRadarPresets.TAG);
        new AircraftRadarAngles(310, 300, 200, 190).save(settings);
        radar.loadWithComponents(settings, level.registryAccess());
        require(radar.getAircraftRadarSector().angles().equals(new AircraftRadarAngles(280, 280, 180, 180)),
                "Settings clamp both mechanical axes at 280 and both search axes at 180");

        SubLevel tracked = RadarVisibilityIntegrationChecks.body(level, pointAt(origin, 80, 75, 80));
        SubLevel outsideLimit = RadarVisibilityIntegrationChecks.body(level, pointAt(origin, 100, 145, 0));
        var container = SubLevelContainer.getContainer(level);
        try {
            next(level); scan.invoke(radar);
            require(tracked.getUniqueId().equals(radar.getAircraftSelectedTargetId()),
                    "The 180-degree window detects a contact at 75 degrees to the side");
            next(level); scan.invoke(radar);
            move(tracked, pointAt(origin, 80, 75, 90));
            next(level); scan.invoke(radar);
            require(radar.getRadarContact(tracked.getUniqueId()) != null,
                    "The contact directly above stays within the active elevation window");

            move(tracked, pointAt(origin, 80, 75, 100));
            for (int i = 0; i < 3; i++) { next(level); scan.invoke(radar); }
            var sector = radar.getAircraftRadarSector();
            require(tracked.getUniqueId().equals(radar.getAircraftSelectedTargetId())
                            && radar.getRadarContact(tracked.getUniqueId()) != null
                            && radar.getRadarContact(outsideLimit.getUniqueId()) == null
                            && sector.centerAzimuth() == 50.0 && sector.centerElevation() == 50.0,
                    "The tracked window follows above 90 degrees and stays within both mechanical limits");
        } finally {
            container.removeSubLevel(tracked, SubLevelRemovalReason.REMOVED);
            container.removeSubLevel(outsideLimit, SubLevelRemovalReason.REMOVED);
            RadarLockMemory.clear(radar);
        }
        StabilizedTurret.LOGGER.info("AIRCRAFT RADAR WIDE ANGLES PASS: 280-degree limits, 180-degree search and tracking over vertical");
    }

    private static void checkAircraftScanRoll(ServerLevel level) throws Exception {
        Vec3 origin = new Vec3(1200.5, 226.0, 1104.5);
        Computer radar = new Computer(origin, true, Set.of());
        radar.setLevel(level);
        double pitch = Math.toRadians(27.0);
        radar.forward = new Vec3(Math.cos(pitch), Math.sin(pitch), 0);
        Vec3 upright = new Vec3(-Math.sin(pitch), Math.cos(pitch), 0);

        var settings = radar.saveWithoutMetadata(level.registryAccess());
        settings.remove(AircraftRadarPresets.TAG);
        new AircraftRadarAngles(240, 240, 80, 16).save(settings);
        radar.loadWithComponents(settings, level.registryAccess());

        Vec3 localTarget = pointAt(Vec3.ZERO, 80, 26, 4);
        SubLevel tracked = RadarVisibilityIntegrationChecks.body(level, origin
                .add(radar.forward.scale(localTarget.x)).add(upright.scale(localTarget.y)).add(0, 0, localTarget.z));
        SubLevel belowScan = RadarVisibilityIntegrationChecks.body(level, pointAt(origin, 80, 26, 0));
        UUID trackedId = tracked.getUniqueId();
        var scan = StabilizerControllerBlockEntity.class.getDeclaredMethod("updateRadarScan");
        scan.setAccessible(true);
        var container = SubLevelContainer.getContainer(level);
        try {
            for (Vec3 bodyUp : List.of(new Vec3(0, 0, 1), new Vec3(0, 0, -1), upright.scale(-1), upright)) {
                radar.up = bodyUp;
                next(level);
                scan.invoke(radar);
                require(trackedId.equals(radar.getAircraftSelectedTargetId()) && radar.getRadarContact(trackedId) != null
                                && radar.getRadarContact(belowScan.getUniqueId()) == null,
                        "The narrow scan follows nose pitch and detects the same contact at body up " + bodyUp);
                next(level);
                scan.invoke(radar);
                AircraftRadarSector sector = radar.getAircraftRadarSector();
                require(Math.abs(sector.centerAzimuth() - 26) < 0.5 && Math.abs(sector.centerElevation() - 4) < 0.5,
                        "TWS keeps its horizon-relative center at body up " + bodyUp + ": " + sector);
            }
        } finally {
            container.removeSubLevel(tracked, SubLevelRemovalReason.REMOVED);
            container.removeSubLevel(belowScan, SubLevelRemovalReason.REMOVED);
            RadarLockMemory.clear(radar);
        }
        StabilizedTurret.LOGGER.info("AIRCRAFT RADAR ROLL PASS: pitched acquisition, level TWS at both banks and inverted");
    }

    private static void checkAircraftRadarModes(ServerLevel level) throws Exception {
        Vec3 origin = new Vec3(1600.5, 226.0, 1504.5);
        Computer radar = new Computer(origin, true, Set.of());
        radar.setLevel(level);
        AircraftRadarPresets defaults = radar.getAircraftRadarPresets();
        require(defaults.searches().equals(List.of(new AircraftRadarPresets.Search(70, 30),
                        new AircraftRadarPresets.Search(70, 15), new AircraftRadarPresets.Search(30, 15)))
                        && defaults.distances().equals(List.of(19_000.0, 37_000.0, 74_000.0, 148_000.0))
                        && defaults.nextSearch().nextSearch().nextSearch().equals(defaults)
                        && defaults.nextDistance().nextDistance().nextDistance().nextDistance().equals(defaults),
                "Default presets exist and both controls wrap independently");
        var limits = radar.saveWithoutMetadata(level.registryAccess());
        new AircraftRadarAngles(240, 60, 70, 30).save(limits);
        radar.loadWithComponents(limits, level.registryAccess());
        Class<StabilizerControllerBlockEntity> type = StabilizerControllerBlockEntity.class;
        var scan = type.getDeclaredMethod("updateRadarScan");
        var mode = type.getDeclaredMethod("setAircraftRadarSearchMode", AircraftRadarMode.class);
        var lock = type.getDeclaredMethod("toggleAircraftTrack");
        scan.setAccessible(true);
        mode.setAccessible(true);
        lock.setAccessible(true);
        SubLevel target = RadarVisibilityIntegrationChecks.body(level, pointAt(origin, 500, 0, 0));
        SubLevel other = RadarVisibilityIntegrationChecks.body(level, pointAt(origin, 600, 12, 0));
        UUID id = target.getUniqueId();
        try {
            next(level); scan.invoke(radar);
            require(radar.getRadarContacts().size() == 2, "BVR discovers both contacts");
            lock.invoke(radar);
            next(level); scan.invoke(radar);
            require(radar.getAircraftRadarMode() == AircraftRadarMode.TRACK && radar.getRadarContacts().size() == 1
                            && id.equals(radar.getRadarLockedSubLevelId()), "BVR lock stops search and tracks the selected contact");
            move(target, pointAt(origin, 600, 105, 0));
            next(level); scan.invoke(radar);
            require(radar.getAircraftRadarMode() == AircraftRadarMode.TRACK && radar.getRadarContact(id) != null,
                    "Single target tracking follows outside the scan preset, inside mechanical travel");
            move(target, pointAt(origin, 20_000, 0, 0));
            next(level); scan.invoke(radar);
            require(radar.getAircraftRadarMode() == AircraftRadarMode.SEARCH && radar.getRadarLockedSubLevelId() == null
                            && radar.getRadarContact(other.getUniqueId()) != null, "Distance loss restores BVR search");

            mode.invoke(radar, AircraftRadarMode.DOGFIGHT);
            next(level); scan.invoke(radar);
            require(radar.getAircraftRadarMode() == AircraftRadarMode.DOGFIGHT, "Dogfight waits for a contact in its beam");
            move(target, pointAt(origin, 500, 1, 0));
            next(level); scan.invoke(radar);
            require(id.equals(radar.getRadarLockedSubLevelId()) && radar.getAircraftRadarMode() == AircraftRadarMode.TRACK,
                    "Dogfight locks automatically on entry");
            lock.invoke(radar);
            next(level); scan.invoke(radar);
            require(radar.getAircraftRadarMode() == AircraftRadarMode.DOGFIGHT && radar.getRadarLockedSubLevelId() == null,
                    "Manual release does not immediately relock the same dogfight contact");
            move(target, pointAt(origin, 500, 7, 0));
            next(level); scan.invoke(radar);
            move(target, pointAt(origin, 500, 1, 0));
            next(level); scan.invoke(radar);
            require(radar.getAircraftRadarMode() == AircraftRadarMode.TRACK, "Dogfight can lock again after the target reenters");
            move(target, pointAt(origin, 500, 105, 0));
            next(level); scan.invoke(radar);
            require(id.equals(radar.getRadarLockedSubLevelId()), "Dogfight track holds beyond the cue within mechanical travel");
            move(target, pointAt(origin, 500, 125, 0));
            next(level); scan.invoke(radar);
            require(radar.getAircraftRadarMode() == AircraftRadarMode.DOGFIGHT
                            && RadarSessionPayload.from(radar).lockedTarget() == null,
                    "Dogfight track drops just outside the azimuth limit");
            move(target, pointAt(origin, 500, 180, 0));
            next(level); scan.invoke(radar);
            require(radar.getRadarContact(id) == null && radar.getAircraftGuidanceTargetId() == null,
                    "A target behind the aircraft cannot keep a dogfight track");

            mode.invoke(radar, AircraftRadarMode.HELMET);
            move(target, pointAt(origin, 500, 1, 0));
            next(level); scan.invoke(radar);
            require(id.equals(radar.getAircraftSelectedTargetId()) && radar.getRadarLockedSubLevelId() == null,
                    "Helmet sight requires a manual lock");
            lock.invoke(radar);
            var acquired = RadarSessionPayload.from(radar);
            require(acquired.aircraftRadarMode() == AircraftRadarMode.TRACK && id.equals(acquired.lockedTarget())
                            && acquired.aircraftHelmetSearchStart() == AircraftRadarMode.NO_HELMET_SEARCH,
                    "Helmet switches to track on the press, even in the same tick as a regular scan");
            move(target, pointAt(origin, 500, 0, 29));
            next(level); scan.invoke(radar);
            require(id.equals(radar.getRadarLockedSubLevelId()), "Helmet track holds inside the elevation limit");
            move(target, pointAt(origin, 500, 0, 31));
            next(level); scan.invoke(radar);
            require(radar.getAircraftRadarMode() == AircraftRadarMode.HELMET
                            && RadarSessionPayload.from(radar).lockedTarget() == null,
                    "Helmet track drops just outside the elevation limit");
            move(target, pointAt(origin, 500, 1, 0));
            lock.invoke(radar);
            require(id.equals(radar.getRadarLockedSubLevelId()), "Helmet can immediately relock inside mechanical travel");
            move(target, pointAt(origin, 20_000, 0, 0));
            next(level); scan.invoke(radar);
            require(radar.getAircraftRadarMode() == AircraftRadarMode.HELMET && radar.getRadarLockedSubLevelId() == null,
                    "Leaving the fixed capture range restores helmet mode");

            move(target, pointAt(origin, 500, 1, 0));
            next(level); scan.invoke(radar);
            require(id.equals(radar.getAircraftSelectedTargetId()), "Helmet sees the target before the press");
            move(target, pointAt(origin, 500, 12, 0));
            lock.invoke(radar);
            var empty = RadarSessionPayload.from(radar);
            require(empty.aircraftRadarMode() == AircraftRadarMode.HELMET && empty.lockedTarget() == null
                            && empty.aircraftHelmetSearchStart() == level.getGameTime(),
                    "The press uses current bounds and starts the visible sweep when the box is empty");
            move(target, pointAt(origin, 500, 1, 0));
            next(level); scan.invoke(radar);
            require(id.equals(radar.getRadarLockedSubLevelId()), "A target entering the active sweep locks before it ends");
            lock.invoke(radar);
            move(target, pointAt(origin, 500, 12, 0));
            lock.invoke(radar);
            time(level, radar.getAircraftHelmetSearchStart() + AircraftRadarMode.CAPTURE_SWEEP_TICKS);
            scan.invoke(radar);
            require(radar.getRadarLockedSubLevelId() == null
                            && radar.getAircraftHelmetSearchStart() == AircraftRadarMode.NO_HELMET_SEARCH,
                    "A sweep with an empty box returns to the idle cue");

            CompoundTag settings = radar.saveWithoutMetadata(level.registryAccess());
            var searchPresets = new AircraftRadarPresets(defaults.searches(), defaults.distances(), 0, 1);
            settings.put(AircraftRadarPresets.TAG, searchPresets.save());
            radar.loadWithComponents(settings, level.registryAccess());
            move(target, pointAt(origin, 20_000, 0, 0));
            next(level); lock.invoke(radar);
            require(RadarSessionPayload.from(radar).range() == 19_000.0 && radar.getRadarLockedSubLevelId() == null,
                    "Helmet cannot capture outside 19 km when the search preset is longer");
            mode.invoke(radar, AircraftRadarMode.DOGFIGHT);
            next(level); scan.invoke(radar);
            require(RadarSessionPayload.from(radar).range() == 19_000.0 && radar.getRadarLockedSubLevelId() == null,
                    "Dogfight cannot capture outside 19 km when the search preset is longer");
            move(target, origin.add(500, 20, 20));
            radar.up = new Vec3(0, 1, 1);
            next(level); scan.invoke(radar);
            require(radar.getRadarLockedSubLevelId() == null, "The old corner is outside the rolled dogfight box");
            radar.up = new Vec3(0, 1, 0);
            next(level); scan.invoke(radar);
            require(id.equals(radar.getRadarLockedSubLevelId()), "Rolling back brings the target inside the dogfight box");
            lock.invoke(radar);
            mode.invoke(radar, AircraftRadarMode.SEARCH);
            require(RadarSessionPayload.from(radar).range() == 37_000.0, "Leaving capture modes restores the search preset");

            checkCaptureWindow(origin, radar.forward);
        } finally {
            var container = SubLevelContainer.getContainer(level);
            container.removeSubLevel(target, SubLevelRemovalReason.REMOVED);
            container.removeSubLevel(other, SubLevelRemovalReason.REMOVED);
            RadarLockMemory.clear(radar);
        }
        StabilizedTurret.LOGGER.info("AIRCRAFT RADAR MODES PASS: presets, rolled camera frames, fixed range, immediate helmet capture and TRK PD limits");
    }

    private static void checkCaptureWindow(Vec3 origin, Vec3 forward) {
        Vec3 camera = origin.add(0, 12, 0);
        Vec3 target = camera.add(100, 4, 4);
        Vec3 up = new Vec3(0, 1, 0);
        Vec3 bankedUp = new Vec3(0, 1, 1);
        var unrolled = AircraftRadarSector.CaptureWindow.of(camera, forward, up, 5);
        var rolled = AircraftRadarSector.CaptureWindow.of(camera, forward, bankedUp, 5);
        var atRadar = AircraftRadarSector.CaptureWindow.of(origin, forward, up, 5);
        require(unrolled.contains(target) && !rolled.contains(target) && !atRadar.contains(target),
                "The rolled square rejects the old corner and capture uses the camera position");
        Vec3 headDirection = new Vec3(-1, 0, 1);
        var helmet = AircraftRadarSector.CaptureWindow.of(camera, headDirection, bankedUp, 3);
        require(helmet.contains(camera.add(headDirection.scale(100))) && !helmet.contains(camera.add(forward.scale(100))),
                "The helmet square follows the player's view away from the nose");
    }

    private static void checkAircraftMissileContacts(ServerLevel level) throws Exception {
        FireControlSettings.RADAR_RAYCAST.set(false);
        Vec3 origin = new Vec3(1800.5, 226.0, 1700.5);
        UUID carrier = UUID.randomUUID();
        Computer radar = new Computer(origin, true, Set.of(carrier));
        radar.setLevel(level);
        var type = StabilizerControllerBlockEntity.class;
        var scan = type.getDeclaredMethod("updateRadarScan");
        var mode = type.getDeclaredMethod("setAircraftRadarSearchMode", AircraftRadarMode.class);
        var lock = type.getDeclaredMethod("toggleAircraftTrack");
        var selected = type.getDeclaredField("aircraftSelectedTargetId");
        scan.setAccessible(true);
        mode.setAccessible(true);
        lock.setAccessible(true);
        selected.setAccessible(true);
        SubLevel structure = RadarVisibilityIntegrationChecks.body(level, pointAt(origin, 300, 22, 0));
        try {
            for (boolean mathematical : new boolean[]{false, true}) {
                Vec3 velocity = new Vec3(5, 1, 2);
                Entity external = radarMissile(level, origin.add(450, 0, 0), velocity, mathematical, null, null);
                Entity own = radarMissile(level, origin.add(150, 0, 0), velocity, mathematical, radar, null);
                Entity sameCarrier = radarMissile(level, origin.add(200, 0, 0), velocity, mathematical, null, carrier);
                UUID id = external.getUUID();
                try {
                    mode.invoke(radar, AircraftRadarMode.SEARCH);
                    next(level); scan.invoke(radar);
                    require(radar.getRadarContact(own.getUUID()) == null && radar.getRadarContact(sameCarrier.getUUID()) == null,
                            "Missiles launched by the radar or its carrier are hidden without IFF");
                    require(structure.getUniqueId().equals(radar.getAircraftSelectedTargetId()), "The closest structure is initially selected");
                    UUID nextId = RadarTargetCycle.next(radar.getRadarContacts(), radar.getAircraftSelectedTargetId());
                    require(id.equals(nextId), "The same target cycle advances from a structure to the managed missile");
                    require(RadarTargetCycle.next(radar.getRadarContacts(), id).equals(structure.getUniqueId()),
                            "The same target cycle wraps from the managed missile to a structure");
                    var packet = RadarSessionPayload.from(radar);
                    var contact = packet.contacts().stream().filter(candidate -> id.equals(candidate.id())).findFirst().orElseThrow();
                    require(contact.missile()
                                    && new Vec3(contact.velocityX(), contact.velocityY(), contact.velocityZ()).equals(velocity),
                            "The HUD contact has the missile marker and its world-space heading vector");

                    selected.set(radar, nextId);
                    lock.invoke(radar);
                    next(level); scan.invoke(radar);
                    require(id.equals(radar.getRadarLockedSubLevelId()), "Search mode locks the selected managed missile");
                    Vec3 updatedPosition = origin.add(453, 0, 0);
                    Vec3 updatedVelocity = new Vec3(-3, 1, 4);
                    loadRadarMissileChunk(level, updatedPosition);
                    external.setPos(updatedPosition);
                    external.setDeltaMovement(updatedVelocity);
                    next(level); scan.invoke(radar);
                    var track = radar.getRadarContact(id);
                    require(track != null && id.equals(radar.getRadarLockedSubLevelId())
                                    && track.velocity().equals(updatedVelocity)
                                    && track.center().distanceTo(external.getBoundingBox().getCenter()) < 1e-8,
                            "Track refreshes the managed missile's current bounds and heading");

                    lock.invoke(radar);
                    mode.invoke(radar, AircraftRadarMode.DOGFIGHT);
                    next(level); scan.invoke(radar);
                    require(id.equals(radar.getRadarLockedSubLevelId()), "Dogfight locks the managed missile past the excluded launches");
                    lock.invoke(radar);
                    mode.invoke(radar, AircraftRadarMode.HELMET);
                    next(level); scan.invoke(radar);
                    lock.invoke(radar);
                    require(id.equals(radar.getRadarLockedSubLevelId()), "Helmet locks the managed missile past the excluded launches");

                    external.discard();
                    next(level); scan.invoke(radar);
                    require(radar.getRadarLockedSubLevelId() == null && radar.getRadarContact(id) == null
                                    && radar.getRadarContact(own.getUUID()) == null
                                    && radar.getRadarContact(sameCarrier.getUUID()) == null,
                            "A removed missile drops its lock without acquiring an excluded launch");
                } finally {
                    external.discard();
                    own.discard();
                    sameCarrier.discard();
                }
            }
        } finally {
            SubLevelContainer.getContainer(level).removeSubLevel(structure, SubLevelRemovalReason.REMOVED);
        }
    }

    private static void checkAircraftMissileIntercepts(ServerLevel level) throws Exception {
        var restore = MianbaoAircraftGuidanceHandler.class.getDeclaredMethod("restoreGuidance", Entity.class,
                StabilizerControllerBlockEntity.class, MianbaoAircraftCompat.WeaponType.class);
        restore.setAccessible(true);
        for (boolean missileMath : new boolean[]{false, true}) {
            for (boolean targetMath : new boolean[]{false, true}) {
                checkMissileIntercept(level, restore, missileMath, targetMath, 0, 0, 0, false, "missile-direct");
                checkMissileIntercept(level, restore, missileMath, targetMath, 3, 4, 0, false, "missile-proximity");
            }
        }
        checkMissileIntercept(level, restore, false, false, 0, 0, 0, true, "missile-direct");
        checkMissileIntercept(level, restore, false, true, 6, 4, 0, false, null);
        checkMissileIntercept(level, restore, true, false, 0, 4, 1, false, null);
    }

    private static void checkMissileIntercept(ServerLevel level, java.lang.reflect.Method restore,
                                              boolean missileMath, boolean targetMath, double offset,
                                              double fuse, double safety, boolean nativeImpact, String cause) throws Exception {
        Vec3 center = new Vec3(2024.5, 226.0, 2024.5);
        Entity missile = radarMissile(level, center.add(-6, 0, 0), new Vec3(12, 0, 0), missileMath, null, null);
        Entity target = radarMissile(level, center.add(0, offset, -6), new Vec3(0, 0, 12), targetMath, null, null);
        try {
            var data = missile.getPersistentData();
            data.putUUID("CreateFireControlAircraftRadarTarget", target.getUUID());
            data.putDouble("CreateFireControlAircraftFuse", fuse);
            data.putDouble("CreateFireControlAircraftSafetySeconds", safety);
            MissileFuseSafety.launched(missile);
            restore.invoke(null, missile, null, MianbaoAircraftCompat.WeaponType.FAR);
            if (nativeImpact) {
                var event = new ProjectileImpactEvent((Projectile) missile, new EntityHitResult(target));
                MianbaoAircraftGuidanceHandler.onProjectileImpact(event);
                require(event.isCanceled(), "The direct missile hit replaces vanilla projectile damage");
            } else {
                MianbaoAircraftGuidanceHandler.beforeTick(null);
                missile.setPos(center.add(6, 0, 0));
                target.setPos(center.add(0, offset, 6));
                MianbaoAircraftGuidanceHandler.onMissileFuzes(null);
            }
            if (cause == null) {
                require(!target.isRemoved() && !missile.isRemoved(), "A near miss or unarmed shot leaves both missiles active");
            } else {
                require(target.isRemoved() && missile.isRemoved()
                                && target.getPersistentData().getBoolean("CreateFireControlIntercepted")
                                && cause.equals(data.getString(MianbaoMissileDetonation.CAUSE_TAG)),
                        "The " + cause + " immediately removes both trajectories (interceptor math="
                                + missileMath + ", target math=" + targetMath + ")");
                require(RadarMissileTarget.find(level, target.getUUID()) == null,
                        "The intercepted missile is immediately gone from live target lookup");
            }
        } finally {
            target.discard();
            missile.discard();
        }
    }

    private static Entity radarMissile(ServerLevel level, Vec3 position, Vec3 velocity, boolean mathematical,
                                       StabilizerControllerBlockEntity owner, UUID carrier) throws Exception {
        var id = ResourceLocation.fromNamespaceAndPath(MianbaoAircraftCompat.MOD_ID, "farmissile_1tanshe");
        Entity missile = BuiltInRegistries.ENTITY_TYPE.get(id).create(level);
        require(missile != null, "Native air-to-air missile type is available");
        missile.setPos(position);
        missile.setDeltaMovement(velocity);
        loadRadarMissileChunk(level, position);
        if (owner != null) FireControlMissileOwnership.markController(missile, owner);
        if (carrier != null) AircraftCarrierCollision.setBodies(missile, Set.of(carrier));
        var data = missile.getPersistentData();
        data.putBoolean("CreateFireControlAircraftGuided", true);
        data.putString(GuidedMissileMode.ROUTE, mathematical ? "math" : "entity");
        data.putInt(GuidedMissileMode.ROUTE_POLICY_TAG, GuidedMissileMode.DEFAULT_POLICY_VERSION);
        level.addFreshEntity(missile);
        require(mathematical ? MathematicalMissileManager.contains(missile) && level.getEntity(missile.getUUID()) == null
                        : level.getEntity(missile.getUUID()) == missile,
                "Missile uses the requested trajectory mode");
        missile.setPos(position);
        missile.setDeltaMovement(velocity);
        return missile;
    }

    private static void loadRadarMissileChunk(ServerLevel level, Vec3 position) throws ReflectiveOperationException {
        var chunk = level.getChunk(BlockPos.containing(position)).getPos();
        var entityManager = ServerLevel.class.getDeclaredField("entityManager");
        entityManager.setAccessible(true);
        ((PersistentEntitySectionManager<?>) entityManager.get(level)).updateChunkStatus(chunk, FullChunkStatus.ENTITY_TICKING);
    }

    private static Vec3 pointAt(Vec3 origin, double range, double azimuth, double elevation) {
        double yaw = Math.toRadians(azimuth);
        double pitch = Math.toRadians(elevation);
        double planar = range * Math.cos(pitch);
        return origin.add(planar * Math.cos(yaw), range * Math.sin(pitch), planar * Math.sin(yaw));
    }

    private static void move(SubLevel target, Vec3 position) {
        target.logicalPose().position().set(position.x, position.y, position.z);
        target.updateBoundingBox();
        target.forceUpdateGlobalBounds();
    }

    private static void check(ServerLevel level, boolean aircraft) throws Exception {
        Vec3 origin = new Vec3(320.5,200.75,aircraft?320.5:640.5), point=origin.add(48,0,0);
        for(int x=20;x<=24;x++) level.getChunk(x,BlockPos.containing(origin).getZ()>>4);
        var body=RadarVisibilityIntegrationChecks.body(level,point); UUID id=body.getUniqueId();
        var radar=new Computer(origin,aircraft,Set.of()); radar.setLevel(level);
        var receiver=new Computer(point,true,Set.of(id)); receiver.setLevel(level);
        var scan=StabilizerControllerBlockEntity.class.getDeclaredMethod("updateRadarScan"); scan.setAccessible(true);
        var lock=StabilizerControllerBlockEntity.class.getDeclaredMethod("setRadarLockedTarget",UUID.class); lock.setAccessible(true);
        BlockPos wall=BlockPos.containing(origin.add(8,0,0));
        ControllerTracker.add(radar);
        try {
            level.setBlockAndUpdate(wall,Blocks.AIR.defaultBlockState());
            next(level); scan.invoke(radar); lock.invoke(radar,id); long seen=level.getGameTime();
            require(radar.getRadarContact(id)!=null && warned(receiver),"confirmed radar contact illuminates RWR");
            level.setBlockAndUpdate(wall,Blocks.STONE.defaultBlockState()); next(level); scan.invoke(radar);
            require(radar.getRadarContacts().isEmpty() && radar.getRadarLockedSubLevelId()==null
                    && radar.getRadarLockedSubLevel()==null && radar.getAircraftGuidanceTargetId()==null,"occlusion removes every real target entry immediately after detection");
            require(id.equals(RadarLockMemory.displayLock(radar)),"display lock intent survives a temporary wall");
            var payload=RadarSessionPayload.from(radar);
            require(id.equals(payload.lockedTarget()) && payload.contacts().isEmpty(),"payload carries display identity without leaking hidden positions");
            require(!warned(receiver),"remembered frame is not RWR illumination");
            if(aircraft) require(id.equals(radar.getAircraftSelectedTargetId()),"selected aircraft identity survives temporary occlusion");
            next(level); scan.invoke(radar); require(id.equals(RadarLockMemory.displayLock(radar)),"repeated blocked scans do not erase intent early");
            level.setBlockAndUpdate(wall,Blocks.AIR.defaultBlockState()); next(level); scan.invoke(radar);
            require(id.equals(radar.getRadarLockedSubLevelId()) && warned(receiver),"real reacquisition restores same lock and RWR");
            seen=level.getGameTime(); level.setBlockAndUpdate(wall,Blocks.STONE.defaultBlockState()); next(level); scan.invoke(radar);
            int hold=aircraft?60:40;
            time(level,seen+hold-2); scan.invoke(radar);
            require(id.equals(RadarLockMemory.displayLock(radar)) && !warned(receiver),"memory lasts up to exact deadline without illumination");
            time(level,seen+hold); scan.invoke(radar);
            require(RadarLockMemory.displayLock(radar)==null,"memory expires at 3/2 seconds from last real detection");
            level.setBlockAndUpdate(wall,Blocks.AIR.defaultBlockState()); next(level); scan.invoke(radar);
            require(radar.getRadarContact(id)!=null && radar.getRadarLockedSubLevelId()==null,"expired intent does not silently relock");
            lock.invoke(radar,id); level.setBlockAndUpdate(wall,Blocks.STONE.defaultBlockState()); next(level); scan.invoke(radar);
            lock.invoke(radar,new Object[]{null}); level.setBlockAndUpdate(wall,Blocks.AIR.defaultBlockState()); next(level); scan.invoke(radar);
            require(radar.getRadarLockedSubLevelId()==null,"manual cancel prevents automatic restoration");
            lock.invoke(radar,id); radar.active=false; next(level); scan.invoke(radar);
            require(RadarLockMemory.displayLock(radar)==null && radar.getRadarContacts().isEmpty(),"radar off clears memory immediately");
            StabilizedTurret.LOGGER.info("RADAR MEMORY PASS: aircraft={} hold={} ticks, same-target recovery, exact expiry, manual cancel, power off, zero ghost contacts/positions/guidance/RWR",aircraft,hold);
        } finally {
            level.setBlockAndUpdate(wall,Blocks.AIR.defaultBlockState()); ControllerTracker.remove(radar); RadarLockMemory.clear(radar);
            SubLevelContainer.getContainer(level).removeSubLevel(body,SubLevelRemovalReason.REMOVED);
        }
    }
    private static boolean warned(Computer receiver){return RwrThreatCollector.collect(receiver).stream().anyMatch(t->t.type()==RwrThreat.Type.AAA||t.type()==RwrThreat.Type.RFL);}
    private static void time(ServerLevel level,long time){level.getServer().getWorldData().overworldData().setGameTime(time);}
    private static void next(ServerLevel level){time(level,level.getGameTime()+6);}
    private static void require(boolean b,String message){if(!b)throw new AssertionError(message);}
    private static final class Computer extends StabilizerControllerBlockEntity {
        final Vec3 origin; final boolean aircraft; final Set<UUID> own; boolean active=true;
        Vec3 forward = new Vec3(1, 0, 0);
        Vec3 up = new Vec3(0, 1, 0);
        Computer(Vec3 origin,boolean aircraft,Set<UUID> own){super(BlockPos.containing(origin),ModBlocks.STABILIZER_CONTROLLER.get().defaultBlockState());this.origin=origin;this.aircraft=aircraft;this.own=own;}
        @Override public boolean isRadarActive(){return active;}
        @Override public boolean isAircraftRadarMode(){return aircraft;}
        @Override public boolean isAircraftRadarActive(){return aircraft;}
        @Override public Vec3 getRadarOrigin(){return origin;}
        @Override public Vec3 getAircraftRadarForward(){return forward;}
        @Override public Vec3 getAircraftRadarUp(){return up;}
        @Override public Set<UUID> getOwnControlledSubLevelIds(){return own;}
    }
}

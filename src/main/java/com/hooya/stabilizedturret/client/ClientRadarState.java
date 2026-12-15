package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.content.controller.AircraftRadarAngles;
import com.hooya.stabilizedturret.content.controller.AircraftRadarMode;
import com.hooya.stabilizedturret.content.controller.AircraftRadarKeys;
import com.hooya.stabilizedturret.content.controller.AircraftRadarSector;
import com.hooya.stabilizedturret.content.controller.MianbaoAircraftGuidanceHandler.RadarMissileTrack;
import com.hooya.stabilizedturret.network.RadarSessionPayload;
import com.hooya.stabilizedturret.network.TargetLockTelemetry;
import net.minecraft.Util;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

public final class ClientRadarState {
    private static final double RADAR_TICK_NANOS = 50_000_000.0;
    private static final double SCAN_MARK_DEPTH_RESPONSE_NANOS = 100_000_000.0;
    private static boolean active;
    private static double range = 3000.0;
    private static double depression = 0.0;
    private static double elevation = 75.0;
    private static double hudScale = 70.0;
    private static double hudX = 1.0;
    private static double hudY = 3.0;
    private static Vec3 origin = Vec3.ZERO;
    private static float sweepDegrees;
    private static UUID lockedTarget;
    private static UUID selectedTarget;
    private static boolean aircraftMode;
    private static AircraftRadarMode aircraftRadarMode = AircraftRadarMode.SEARCH;
    private static AircraftRadarKeys aircraftRadarKeys = AircraftRadarKeys.DEFAULT;
    private static long aircraftHelmetSearchStart = AircraftRadarMode.NO_HELMET_SEARCH;
    private static Vec3 forward = new Vec3(0,0,-1), up = new Vec3(0,1,0), ownVelocity = Vec3.ZERO;
    private static AircraftRadarSector aircraftSector = new AircraftRadarSector(AircraftRadarAngles.DEFAULT, 0.0, 0.0);
    private static AircraftRadarSector scanSlewStart = aircraftSector;
    private static long scanSlewStartedAt;
    private static double scanMarkInverseDepth;
    private static double scanMarkRequestedInverseDepth;
    private static long scanMarkDepthUpdatedAt;
    private static int selectedAircraftWeapon, farAmmo, mediumAmmo, closeAmmo;
    private static int airToGroundDirectAmmo, airToGroundTopAttackAmmo, laserGuidedAmmo, rocketAmmo;
    private static int opticalGuidedAmmo, micaEmAmmo, aim120dAmmo;
    private static double aircraftHudScale=50, aircraftHudX=98, aircraftHudY=50;
    private static double rwrRange=2000, rwrScale=100;
    private static List<Threat> threats = List.of();
    private static List<Contact> contacts = List.of();
    private static Set<UUID> interferedTargets = Set.of();
    private static List<Contact> interferenceMarkers = List.of();
    private static List<RadarMissileTrack> missileTracks = List.of();

    public static void accept(RadarSessionPayload payload) {
        boolean sessionChanged = !payload.active() || active != payload.active() || aircraftMode != payload.aircraftMode()
                || aircraftRadarMode != payload.aircraftRadarMode();
        if (sessionChanged) ClientRadarMemory.clear();
        if (sessionChanged || range != payload.range()) scanMarkInverseDepth = 0.0;
        updateAircraftSector(payload);
        active = payload.active();
        range = payload.range();
        depression = payload.depression();
        elevation = payload.elevation();
        hudScale = payload.hudScale();
        hudX = payload.hudX();
        hudY = payload.hudY();
        origin = new Vec3(payload.originX(), payload.originY(), payload.originZ());
        sweepDegrees = payload.sweepDegrees();
        lockedTarget = payload.lockedTarget();
        selectedTarget = payload.selectedTarget();
        aircraftMode = payload.aircraftMode();
        aircraftRadarMode = payload.aircraftRadarMode();
        aircraftRadarKeys = payload.aircraftRadarKeys();
        aircraftHelmetSearchStart = payload.aircraftHelmetSearchStart();
        forward = new Vec3(payload.forwardX(), payload.forwardY(), payload.forwardZ());
        up = new Vec3(payload.upX(), payload.upY(), payload.upZ());
        ownVelocity = new Vec3(payload.ownVelocityX(), payload.ownVelocityY(), payload.ownVelocityZ());
        selectedAircraftWeapon = payload.selectedAircraftWeapon();
        farAmmo = payload.farAmmo(); mediumAmmo = payload.mediumAmmo(); closeAmmo = payload.closeAmmo();
        airToGroundDirectAmmo = payload.airToGroundDirectAmmo();
        airToGroundTopAttackAmmo = payload.airToGroundTopAttackAmmo();
        laserGuidedAmmo = payload.laserGuidedAmmo();
        rocketAmmo = payload.rocketAmmo();
        opticalGuidedAmmo = payload.opticalGuidedAmmo();
        micaEmAmmo = payload.micaEmAmmo();
        aim120dAmmo = payload.aim120dAmmo();
        aircraftHudScale=payload.aircraftHudScale(); aircraftHudX=payload.aircraftHudX(); aircraftHudY=payload.aircraftHudY();
        rwrRange = payload.rwrRange();
        rwrScale = payload.rwrScale();
        missileTracks = payload.missileTracks();
        threats = payload.threats().stream().map(threat -> new Threat(
                threat.id(), threat.type(),
                new Vec3(threat.x(), threat.y(), threat.z()), threat.incoming())).toList();
        contacts = payload.contacts().stream().map(ClientRadarState::contact).toList();
        interferedTargets = payload.chaffContacts().stream().map(RadarSessionPayload.ChaffContact::id)
                .collect(Collectors.toUnmodifiableSet());
        interferenceMarkers = payload.chaffContacts().stream().map(RadarSessionPayload.ChaffContact::marker)
                .filter(Objects::nonNull).map(ClientRadarState::contact).toList();
        if (!interferedTargets.isEmpty()) ClientRadarMemory.forgetController(interferedTargets);
    }

    private static Contact contact(RadarSessionPayload.Contact c) {
        return new Contact(c.id(), new Vec3(c.x(), c.y(), c.z()),
                new Vec3(c.velocityX(), c.velocityY(), c.velocityZ()),
                new AABB(c.minX(), c.minY(), c.minZ(), c.maxX(), c.maxY(), c.maxZ()), c.missile(), c.telemetry());
    }

    public static boolean isActive() { return active; }
    public static double getRange() { return range; }
    public static double getDepression() { return depression; }
    public static double getElevation() { return elevation; }
    public static double getHudScale() { return hudScale; }
    public static double getHudX() { return hudX; }
    public static double getHudY() { return hudY; }
    public static Vec3 getOrigin() { return origin; }
    public static float getSweepDegrees() { return sweepDegrees; }
    public static UUID getLockedTarget() { return visibleTarget(lockedTarget); }
    public static UUID getSelectedTarget() { return visibleTarget(selectedTarget); }
    public static boolean isAircraftMode() { return aircraftMode; }
    public static AircraftRadarMode getAircraftRadarMode() { return aircraftRadarMode; }
    static AircraftRadarKeys getAircraftRadarKeys() { return aircraftRadarKeys; }
    static long getAircraftHelmetSearchStart() { return aircraftHelmetSearchStart; }
    public static Vec3 getForward() { return forward; }
    public static Vec3 getUp() { return up; }
    public static Vec3 getOwnVelocity() { return ownVelocity; }
    public static AircraftRadarSector getAircraftSector() { return aircraftSector; }

    private static void updateAircraftSector(RadarSessionPayload payload) {
        AircraftRadarSector next = payload.aircraftSector();
        double move = Math.hypot(next.centerAzimuth() - aircraftSector.centerAzimuth(),
                next.centerElevation() - aircraftSector.centerElevation());
        boolean continuousSearch = active && payload.active() && aircraftMode && payload.aircraftMode()
                && aircraftRadarMode == AircraftRadarMode.SEARCH && payload.aircraftRadarMode() == AircraftRadarMode.SEARCH
                && payload.selectedTarget() == null && next.angles().equals(aircraftSector.angles());
        if (!continuousSearch || move > AircraftRadarSector.MANUAL_SLEW_DEGREES_PER_TICK + 1.0e-6) {
            scanSlewStart = next;
        } else if (move > 0.0) {
            long now = Util.getNanos();
            scanSlewStart = displayedAircraftSector(now);
            scanSlewStartedAt = now;
        }
        aircraftSector = next;
    }

    static AircraftRadarSector displayedAircraftSector() {
        return displayedAircraftSector(Util.getNanos());
    }

    private static AircraftRadarSector displayedAircraftSector(long now) {
        double progress = (now - scanSlewStartedAt) / RADAR_TICK_NANOS;
        if (progress >= 1.0 || scanSlewStart.equals(aircraftSector)) return aircraftSector;
        return new AircraftRadarSector(aircraftSector.angles(),
                Mth.lerp(progress, scanSlewStart.centerAzimuth(), aircraftSector.centerAzimuth()),
                Mth.lerp(progress, scanSlewStart.centerElevation(), aircraftSector.centerElevation()));
    }

    static double displayedScanMarkDistance(@Nullable Contact target, long now) {
        double distance = target == null ? 0.0 : origin.distanceTo(target.center());
        double requestedDepth = distance > 1.0e-4 ? 1.0 / Math.min(range, distance) : 0.0;
        if (scanMarkInverseDepth == 0.0) {
            scanMarkInverseDepth = requestedDepth > 0.0 ? requestedDepth : 1.0 / range;
        } else if (requestedDepth > 0.0 && scanMarkRequestedInverseDepth > 0.0) {
            // Interpolating reciprocal distance keeps the parallax transition responsive at long ranges.
            double elapsed = now - scanMarkDepthUpdatedAt;
            double blend = -Math.expm1(-elapsed / SCAN_MARK_DEPTH_RESPONSE_NANOS);
            scanMarkInverseDepth = Mth.lerp(blend, scanMarkInverseDepth, scanMarkRequestedInverseDepth);
        }
        // A new contact starts from the displayed slice, which is also held after deselection.
        scanMarkRequestedInverseDepth = requestedDepth;
        scanMarkDepthUpdatedAt = now;
        return 1.0 / scanMarkInverseDepth;
    }

    /** Legacy radar HUD integrations use the current scan dimensions. */
    public static double getAircraftHorizontalHalfAngle() { return aircraftSector.angles().searchHalfWidth(); }
    public static double getAircraftVerticalAngle() { return aircraftSector.angles().searchHalfHeight() * 2.0; }
    public static int getSelectedAircraftWeapon() { return selectedAircraftWeapon; }
    public static int getFarAmmo() { return farAmmo; }
    public static int getMediumAmmo() { return mediumAmmo; }
    public static int getCloseAmmo() { return closeAmmo; }
    public static int getAirToGroundDirectAmmo() { return airToGroundDirectAmmo; }
    public static int getAirToGroundTopAttackAmmo() { return airToGroundTopAttackAmmo; }
    public static int getLaserGuidedAmmo() { return laserGuidedAmmo; }
    public static int getRocketAmmo() { return rocketAmmo; }
    public static int getOpticalGuidedAmmo() { return opticalGuidedAmmo; }
    public static int getMicaEmAmmo() { return micaEmAmmo; }
    public static int getAim120dAmmo() { return aim120dAmmo; }
    public static double getAircraftHudScale() { return aircraftHudScale; }
    public static double getAircraftHudX() { return aircraftHudX; }
    public static double getAircraftHudY() { return aircraftHudY; }
    public static double getRwrRange() { return rwrRange; }
    public static double getRwrScale() { return rwrScale; }
    public static List<Threat> getThreats() { return ClientRadarVisibility.rwr(origin, threats); }
    public static List<Contact> getContacts() {
        List<Contact> displayed = ClientRadarMemory.controller(origin, ClientRadarVisibility.controller(origin, contacts));
        if (interferenceMarkers.isEmpty()) return displayed;
        List<Contact> combined = new ArrayList<>(displayed);
        combined.addAll(interferenceMarkers);
        return List.copyOf(combined);
    }

    static boolean isInterfered(UUID id) { return id != null && interferedTargets.contains(id); }
    static List<RadarMissileTrack> getMissileTracks() { return missileTracks; }

    static Contact getLockedContact() {
        if (lockedTarget == null) return null;
        return getContacts().stream().filter(contact -> lockedTarget.equals(contact.id())).findFirst().orElse(null);
    }

    private static UUID visibleTarget(UUID id) {
        return id != null && getContacts().stream().anyMatch(contact -> id.equals(contact.id())) ? id : null;
    }

    public record Threat(UUID id, RadarSessionPayload.ThreatType type,
                         Vec3 position, boolean incoming) {
    }

    public record Contact(UUID id, Vec3 center, Vec3 velocity, AABB bounds,
                          boolean missile, TargetLockTelemetry telemetry) {
    }

    private ClientRadarState() {
    }
}

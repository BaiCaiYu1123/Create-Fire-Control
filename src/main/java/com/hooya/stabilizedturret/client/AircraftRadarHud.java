package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.ActiveRadarSeeker;
import com.hooya.stabilizedturret.content.controller.AircraftRadarAngles;
import com.hooya.stabilizedturret.content.controller.AircraftRadarMode;
import com.hooya.stabilizedturret.content.controller.AircraftRadarSector;
import com.hooya.stabilizedturret.content.controller.MianbaoAircraftGuidanceHandler.RadarMissileTrack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.DoubleFunction;

final class AircraftRadarHud {
    // Design coordinates are physical pixels at the default size on 2560×1440.
    private static final int HEIGHT = 480;
    // Leave room for a full-size signed angle with two decimal places.
    private static final int PLOT_LEFT = 136;
    private static final int PLOT_TOP = 52;
    private static final int PLOT_WIDTH = 415;
    private static final int PLOT_HEIGHT = 405;
    private static final int PLOT_RIGHT = PLOT_LEFT + PLOT_WIDTH;
    private static final int WIDTH = PLOT_RIGHT + 40;
    private static final int PLOT_BOTTOM = PLOT_TOP + PLOT_HEIGHT;
    private static final float CENTER_X = PLOT_LEFT + PLOT_WIDTH / 2.0F;
    private static final float CENTER_Y = PLOT_TOP + PLOT_HEIGHT / 2.0F;
    private static final double MIN_TICKS_PER_PASS = 4.0;
    private static final double MAX_TICKS_PER_PASS = 8.0;
    static final double MIN_CONTACT_PLOT_MOTION = 0.0001;
    private static final int RANGE_GRID_DIVISIONS = 4;
    private static final double AZIMUTH_GRID_STEP = 15.0;
    private static final double AZIMUTH_GRID_HALF_STROKE = 0.5;

    private static final double DEFAULT_SCALE_SETTING = 50.0;
    private static final double MAXIMUM_SCALE_SETTING = 180.0;
    private static final double DEFAULT_HORIZONTAL_SETTING = 98.0;
    private static final double DEFAULT_VERTICAL_SETTING = 50.0;
    private static final double REFERENCE_HEIGHT = 1440.0;
    private static final double RIGHT_MARGIN_FRACTION = 136.0 / REFERENCE_HEIGHT;
    private static final double CENTER_Y_FRACTION = 875.5 / REFERENCE_HEIGHT;
    private static final double AZIMUTH_MARK_HALF_ANGLE = 1.4;
    private static final double ELEVATION_MARK_HALF_ANGLE = 1.45;
    private static final float SCAN_AZIMUTH_MARK_LENGTH = 76.0F;
    private static final float SCAN_ELEVATION_MARK_LENGTH = 95.0F;
    private static final float SCAN_MARK_WIDTH = 5.0F;
    private static final float SCAN_MARK_INSET = 48.0F;

    // Shared by the aircraft scope and the RWR.
    static final int BACKGROUND = 0x99000000;
    static final int GRID = 0x85FFFFFF;
    static final int GRID_RIGHT = 0xADFFFFFF;
    static final int WHITE = 0xFFFFFFFF;
    private static final int SWEEP = 0x66FFFFFF;
    private static final int RULER = 0x73FFFFFF;
    private static final int HIGHLIGHT = 0x92FFFFFF;
    private static final int SCAN_MARK = 0x4D000000;
    private static final int RADAR_INK = 0xFF010101;
    private static final int TRACK_TICK = 0x6BFFFFFF;
    private static final float MISSILE_DOT_RADIUS = 3.0F;
    private static final float MISSILE_TARGET_RING_RADIUS = 14.0F;
    private static final float MISSILE_LINK_WIDTH = 2.5F;
    private static final float MISSILE_LINK_DASH = 13.0F;
    private static final float MISSILE_LINK_GAP = 5.0F;
    private static final ResourceLocation LABEL_ATLAS = ResourceLocation.fromNamespaceAndPath(
            StabilizedTurret.MOD_ID, "textures/gui/aircraft_radar_labels.png");
    // JetBrains Mono NL. The atlas has outlined and solid white rows.
    private static final String LABEL_GLYPHS = "0123456789.-°x*TWSkmACDHKMPR";
    private static final int LABEL_ADVANCE = 15;
    private static final int LABEL_CELL_WIDTH = 19;
    private static final int LABEL_CELL_HEIGHT = 28;
    private static final int LABEL_INSET = 2;
    private static final int LABEL_BASELINE = 22;

    private AircraftRadarHud() {}

    static TargetLockFrame.MotionIndicator renderLive(RenderGuiEvent.Post event, Minecraft minecraft, float partialTick,
                                                     AircraftRadarMode mode, @Nullable ClientRadarState.Contact frameContact) {
        GuiGraphics graphics = event.getGuiGraphics();
        var window = minecraft.getWindow();
        double width = window.getWidth() / window.getGuiScale();
        double height = window.getHeight() / window.getGuiScale();
        Placement placement = Placement.fit(0, 0, width, height, height / REFERENCE_HEIGHT,
                ClientRadarState.getAircraftHudScale(), ClientRadarState.getAircraftHudX(), ClientRadarState.getAircraftHudY());
        double range = ClientRadarState.getRange();
        AircraftRadarSector sector = ClientRadarState.getAircraftSector();
        double time = minecraft.level == null ? 0.0 : minecraft.level.getGameTime() + partialTick;
        RadarPose radar = RadarPose.current();
        List<PlotMissile> missiles = projectMissiles(radar, range, sector, partialTick);
        if (mode != AircraftRadarMode.SEARCH) {
            AcquisitionSight sight = mode.isAcquisition() && !ClientWeaponViewState.isActive()
                    ? acquisitionSight(event, minecraft, partialTick, mode, radar, sector.angles()) : null;
            if (sight != null) sector = sight.sector();
            PlotContact target = frameContact == null ? null
                    : projectContact(frameContact, true, radar, range, sector, partialTick);
            boolean helmet = mode == AircraftRadarMode.HELMET;
            long helmetStart = ClientRadarState.getAircraftHelmetSearchStart();
            boolean helmetSearching = helmet && helmetStart != AircraftRadarMode.NO_HELMET_SEARCH;
            double cycle = time / AircraftRadarMode.CAPTURE_SWEEP_TICKS;
            double phase = helmetSearching
                    ? Math.clamp((time - helmetStart) / AircraftRadarMode.CAPTURE_SWEEP_TICKS, 0.0, 1.0)
                    : cycle - Math.floor(cycle);
            drawModePanel(graphics, placement, mode, range, sector, target, missiles, phase, helmetSearching);
            if (sight != null && (helmet || phase < 0.5)) {
                drawAcquisitionCue(graphics, sight, !helmet || helmetSearching);
            }
            return contactIndicator(frameContact, target);
        }
        List<PlotContact> contacts = projectContacts(radar, range, sector, partialTick);
        PlotContact selection = contacts.stream().filter(PlotContact::selected).findFirst().orElse(null);
        ScanWindow scan = ScanWindow.atTime(range, ClientRadarState.displayedAircraftSector(), time);
        if (!minecraft.options.getCameraType().isFirstPerson() && minecraft.gameRenderer.getMainCamera().isDetached()
                && !ClientAimState.isOpticalView() && !ClientWeaponViewState.isActive()
                && radar.frame().forward().lengthSqr() > 0.0) {
            drawScanMarks(graphics, minecraft, partialTick, radar, scan, frameContact);
        }
        render(graphics, placement, scan, contacts, selection, missiles);
        return contactIndicator(frameContact, selection);
    }

    private static TargetLockFrame.MotionIndicator contactIndicator(@Nullable ClientRadarState.Contact contact,
                                                                    @Nullable PlotContact plot) {
        if (contact == null || plot == null) return TargetLockFrame.MotionIndicator.HIDDEN;
        return TargetLockFrame.radarMotionIndicator(contact.telemetry().velocity(), plot.dx(), plot.dy());
    }

    private static AcquisitionSight acquisitionSight(RenderGuiEvent.Post event, Minecraft minecraft, float partialTick,
                                                      AircraftRadarMode mode, RadarPose radar, AircraftRadarAngles angles) {
        var camera = RadarHudRenderer.cameraProjection(minecraft, event.getGuiGraphics().guiHeight(), partialTick);
        Vec3 direction = radar.frame().forward();
        if (mode == AircraftRadarMode.HELMET) {
            var flightSight = MouseFlightSeekerCompat.radarSightOffset(event);
            direction = flightSight == null ? camera.forward() : camera.direction(flightSight);
        }
        RadarKeyHandler.updateSight(camera.position(), direction);
        double angle = angles.searchAzimuth();
        var sector = AircraftRadarSector.acquisitionPlot(angles, radar.frame(), direction, angle);
        var window = AircraftRadarSector.CaptureWindow.of(camera.position(), direction, ClientRadarState.getUp(), angle);
        return new AcquisitionSight(camera, window, sector);
    }

    private static void drawAcquisitionCue(GuiGraphics graphics, AcquisitionSight sight, boolean searching) {
        var corners = new RadarHudRenderer.ProjectedOffset[]{
                sight.project(-1, 1), sight.project(1, 1), sight.project(1, -1), sight.project(-1, -1)
        };
        for (var corner : corners) if (corner == null) return;

        float stroke = graphics.guiHeight() / 300.0F;
        float pointRadius = graphics.guiHeight() / 420.0F;
        graphics.pose().pushPose();
        graphics.pose().translate(graphics.guiWidth() * 0.5, graphics.guiHeight() * 0.5, 0);
        try {
            for (int i = 0; i < corners.length; i++) {
                var corner = corners[i];
                if (searching) {
                    drawAcquisitionCornerEdge(graphics, corner, corners[i ^ 1], stroke);
                    drawAcquisitionCornerEdge(graphics, corner, corners[3 - i], stroke);
                } else {
                    float x = (float) corner.x(), y = (float) corner.y();
                    quad(graphics, x, y - pointRadius, x + pointRadius, y,
                            x, y + pointRadius, x - pointRadius, y, RADAR_INK);
                }
            }
            graphics.flush();
        } finally {
            graphics.pose().popPose();
        }
    }

    private static void drawAcquisitionCornerEdge(GuiGraphics graphics, RadarHudRenderer.ProjectedOffset corner,
                                                   RadarHudRenderer.ProjectedOffset adjacent, float stroke) {
        double endX = Mth.lerp(0.17, corner.x(), adjacent.x());
        double endY = Mth.lerp(0.17, corner.y(), adjacent.y());
        line(graphics, (float) corner.x(), (float) corner.y(), (float) endX, (float) endY, stroke, RADAR_INK);
    }

    private static void drawModePanel(GuiGraphics graphics, Placement placement,
                                      AircraftRadarMode mode, double range, AircraftRadarSector sector,
                                      PlotContact target, List<PlotMissile> missiles,
                                      double phase, boolean helmetSearching) {
        boolean tracking = mode == AircraftRadarMode.TRACK;
        Component title = Component.translatable(
                "screen.create_fire_control.aircraft_radar.mode." + mode.name().toLowerCase(Locale.ROOT));
        graphics.pose().pushPose();
        graphics.pose().translate(placement.left(), placement.top(), 0);
        graphics.pose().scale(placement.scale(), placement.scale(), 1);
        try {
            rect(graphics, PLOT_LEFT, PLOT_TOP, PLOT_RIGHT, PLOT_BOTTOM, BACKGROUND);
            drawModeTitle(graphics, title.getString());
            drawRangeLabels(graphics, range);
            var angles = sector.angles();
            if (tracking) {
                drawTrackGrid(graphics, angles);
                drawTrackContacts(graphics, placement, angles, target, missiles);
            } else {
                drawAcquisitionWindow(graphics, mode, sector, phase, helmetSearching);
            }
            graphics.flush();
        } finally {
            graphics.pose().popPose();
        }
    }

    private static void drawAcquisitionWindow(GuiGraphics graphics, AircraftRadarMode mode,
                                               AircraftRadarSector sector, double phase, boolean helmetSearching) {
        AircraftRadarAngles angles = sector.angles();
        boolean automatic = mode == AircraftRadarMode.DOGFIGHT;
        String scan = number(angles.searchAzimuth()) + "°x" + number(angles.searchElevation()) + "°";
        label(graphics, automatic ? scan + "*" : scan, PLOT_LEFT + 4, PLOT_TOP - 6, true);
        drawAzimuthLimits(graphics, angles.maxAzimuth(), PLOT_TOP + 24);
        rightLabel(graphics, number(angles.maxAzimuth()) + "°", PLOT_LEFT - 3, PLOT_TOP + 24, true);
        drawElevationAxis(graphics, angles.maxElevation(), PLOT_LEFT - 14);
        drawElevationMarker(graphics, sector.centerElevation(), angles.maxElevation());

        double halfAngle = angles.searchHalfWidth();
        float left = azimuthX(sector.centerAzimuth() - halfAngle, angles.maxAzimuth());
        float right = azimuthX(sector.centerAzimuth() + halfAngle, angles.maxAzimuth());
        if (automatic) rect(graphics, left, PLOT_TOP, right, PLOT_BOTTOM, 0x3BFFFFFF);
        if (automatic || helmetSearching) {
            float width = Math.min(3.0F, (right - left) / 3.0F);
            float progress = (float) (1.0 - Math.abs(2.0 * phase - 1.0));
            float x = Mth.lerp(progress, left, right - width);
            rect(graphics, x, PLOT_TOP, x + width, PLOT_BOTTOM, SWEEP);
        }
        verticalGridLine(graphics, left, GRID);
        verticalGridLine(graphics, right, GRID);
        drawRangeGrid(graphics, left, right, 0.75F, GRID_RIGHT, false);
    }

    private static void drawTrackGrid(GuiGraphics graphics, AircraftRadarAngles angles) {
        double maxAzimuth = angles.maxAzimuth();
        double azimuthLimit = maxAzimuth * 0.5;
        drawAzimuthGrid(graphics, 0.0, azimuthLimit, maxAzimuth);
        rect(graphics, PLOT_RIGHT - 1, PLOT_TOP, PLOT_RIGHT, PLOT_BOTTOM, GRID_RIGHT);
        rect(graphics, PLOT_LEFT, PLOT_BOTTOM - 1, PLOT_RIGHT, PLOT_BOTTOM, GRID_RIGHT);
        drawRangeGrid(graphics, PLOT_LEFT, PLOT_RIGHT, 0.5F, GRID, true);

        drawScaleLabel(graphics, "0°", CENTER_X, PLOT_TOP - 3, 0.5F, 1);
        drawElevationAxis(graphics, angles.maxElevation(), PLOT_LEFT - 3);
    }

    private static void drawAzimuthLimits(GuiGraphics graphics, double span, float baseline) {
        String bearingLimit = number(span * 0.5) + "°";
        label(graphics, "-" + bearingLimit, PLOT_LEFT + 2, baseline, true);
        rightLabel(graphics, bearingLimit, PLOT_RIGHT - 1, baseline, true);
    }

    private static void drawElevationAxis(GuiGraphics graphics, double span, float limitLabelRight) {
        drawElevationTicks(graphics, span);
        drawElevationLimitLabels(graphics, span, limitLabelRight);
        rightLabel(graphics, "0°", PLOT_LEFT - 14, CENTER_Y + 5, true);
    }

    private static void drawElevationLimitLabels(GuiGraphics graphics, double span, float labelRight) {
        double limit = span * 0.5;
        String elevation = number(limit) + "°";
        rightLabel(graphics, elevation, labelRight, elevationY(limit, span) - 2, true);
        rightLabel(graphics, "-" + elevation, labelRight, elevationY(-limit, span) + 20, true);
    }

    private static void drawScaleLabel(GuiGraphics graphics, String text, float x, float baseline,
                                       float alignment, float scale) {
        graphics.pose().pushPose();
        graphics.pose().translate(x, baseline, 0);
        graphics.pose().scale(scale, scale, 1);
        label(graphics, text, -alignment * text.length() * LABEL_ADVANCE, 0, true);
        graphics.pose().popPose();
    }

    private static void drawElevationMarker(GuiGraphics graphics, double elevation, double span) {
        float marker = elevationY(elevation, span);
        rect(graphics, PLOT_LEFT - 11, marker - 1.5F, PLOT_LEFT, marker + 1.5F, TRACK_TICK);
    }

    private static void drawTrackContacts(GuiGraphics graphics, Placement placement, AircraftRadarAngles angles,
                                          @Nullable PlotContact target, List<PlotMissile> missiles) {
        if (target != null) drawElevationMarker(graphics, target.elevation(), angles.maxElevation());
        enablePlotScissor(graphics, placement);
        try {
            if (target != null) {
                float x = target.x(), y = target.y();
                rect(graphics, PLOT_RIGHT - 23, y - 1.5F, PLOT_RIGHT, y + 1.5F, TRACK_TICK);
                for (float dash = y + 12; dash < PLOT_BOTTOM; dash += 15) {
                    rect(graphics, x - 1, dash, x + 1, Math.min(dash + 9, PLOT_BOTTOM), WHITE);
                }
                rect(graphics, x - 5, PLOT_BOTTOM - 2, x + 5, PLOT_BOTTOM, WHITE);
                drawContact(graphics, target);
                drawSelection(graphics, x, y, 13, target.color());
            }
            drawMissiles(graphics, missiles, target == null ? List.of() : List.of(target));
            graphics.flush();
        } finally {
            graphics.disableScissor();
        }
    }

    static void renderPreview(GuiGraphics graphics, int left, int top, int width, int height,
                              double hudScale, double hudX, double hudY,
                              double range, AircraftRadarAngles angles) {
        double defaultScale = height * 0.64 / HEIGHT;
        Placement placement = Placement.fit(left, top, width, height, defaultScale, hudScale, hudX, hudY);
        double time = Util.getMillis() / 50.0;
        double phasePerTick = Math.PI / 120.0;
        double phase = time * phasePerTick;
        double travelAzimuth = angles.searchHalfWidth() * 0.64;
        double azimuth = travelAzimuth * Math.sin(phase);
        double elevation = angles.searchHalfHeight() * 0.5 * Math.sin(phase);
        double maxAzimuth = angles.maxAzimuth();
        float travelX = azimuthX(travelAzimuth, maxAzimuth) - CENTER_X;
        float travelY = PLOT_HEIGHT * 0.16F;
        PlotContact selection = new PlotContact(azimuthX(azimuth, maxAzimuth),
                rangeY(range * 0.40, range) + travelY * (float) Math.cos(phase),
                travelX * Math.cos(phase) * phasePerTick, -travelY * Math.sin(phase) * phasePerTick,
                elevation, false, true, WHITE, null, Vec3.ZERO);
        List<PlotContact> contacts = List.of(
                new PlotContact(azimuthX(-angles.searchHalfWidth() * 0.68, maxAzimuth), rangeY(range * 0.78, range),
                        -0.5, -1.0, 0.0, true, false, WHITE, null, Vec3.ZERO),
                selection);
        ScanWindow scan = ScanWindow.atTime(range, new AircraftRadarSector(angles, azimuth, elevation), time);
        render(graphics, placement, scan, contacts, selection, List.of());
    }

    private static List<PlotContact> projectContacts(RadarPose radar, double range, AircraftRadarSector sector,
                                                     float partialTick) {
        UUID selected = ClientRadarState.getSelectedTarget();

        List<PlotContact> plotted = new ArrayList<>();
        for (ClientRadarState.Contact contact : ClientRadarState.getContacts()) {
            PlotContact projected = projectContact(contact, contact.id().equals(selected), radar, range, sector, partialTick);
            if (projected != null) plotted.add(projected);
        }
        return plotted;
    }

    private static PlotContact projectContact(ClientRadarState.Contact contact, boolean selected, RadarPose radar,
                                              double range, AircraftRadarSector sector, float partialTick) {
        Vec3 velocity = contact.velocity();
        Vec3 delta = contact.center().subtract(radar.origin()).add(velocity.scale(partialTick));
        double distance = delta.length();
        if (distance > range) return null;
        AircraftRadarSector.Bearing bearing = sector.resolveBearing(radar.frame().bearing(delta));
        if (!sector.withinMechanicalLimits(bearing)) return null;

        double maxAzimuth = sector.angles().maxAzimuth();
        Vec3 nextDelta = delta.add(velocity);
        double nextAzimuth = sector.resolveBearing(radar.frame().bearing(nextDelta)).azimuth();
        double dx = azimuthX(Mth.wrapDegrees(nextAzimuth - bearing.azimuth()), maxAzimuth) - CENTER_X;
        double dy = rangeY(nextDelta.length(), range) - rangeY(distance, range);
        int color = ClientRadarMemory.controllerColor(contact.id(), WHITE);
        return new PlotContact(azimuthX(bearing.azimuth(), maxAzimuth), rangeY(distance, range),
                dx, dy, bearing.elevation(), contact.missile(), selected, color, contact.id(), delta);
    }

    private static List<PlotMissile> projectMissiles(RadarPose radar, double range, AircraftRadarSector sector,
                                                    float partialTick) {
        List<RadarMissileTrack> tracks = ClientRadarState.getMissileTracks();
        if (tracks.isEmpty()) return List.of();
        List<PlotMissile> missiles = new ArrayList<>(tracks.size());
        for (RadarMissileTrack track : tracks) {
            Vec3 delta = track.position().subtract(radar.origin()).add(track.velocity().scale(partialTick));
            double distance = delta.length();
            if (!Double.isFinite(distance) || distance > range) continue;
            var bearing = sector.resolveBearing(radar.frame().bearing(delta));
            if (Math.abs(bearing.azimuth()) > sector.angles().maxAzimuth() * 0.5) continue;
            missiles.add(new PlotMissile(track, azimuthX(bearing.azimuth(), sector.angles().maxAzimuth()),
                    rangeY(distance, range), delta));
        }
        return missiles;
    }

    private static void drawScanMarks(GuiGraphics graphics, Minecraft minecraft, float partialTick,
                                      RadarPose radar, ScanWindow scan, @Nullable ClientRadarState.Contact frameContact) {
        int width = graphics.guiWidth();
        int height = graphics.guiHeight();
        var camera = RadarHudRenderer.cameraProjection(minecraft, height, partialTick);
        float scale = (float) (height / REFERENCE_HEIGHT);
        float stroke = SCAN_MARK_WIDTH * scale;
        float feather = Math.min(stroke * 0.5F, (float) (1.0 / minecraft.getWindow().getGuiScale()));
        AircraftRadarSector sector = scan.sector();
        double azimuth = sector.centerAzimuth() + scan.sweep().azimuth();
        double elevation = sector.centerElevation() + scan.sweep().elevation();
        double border = SCAN_MARK_INSET * scale;
        double halfWidth = width / 2 - border;
        double halfHeight = height / 2 - border;
        double projectionDistance = ClientRadarState.displayedScanMarkDistance(frameContact, Util.getNanos());
        double right = visibleAngle(camera, halfWidth, halfHeight, sector.centerAzimuth(),
                sector.angles().searchHalfWidth(), angle -> radar.point(projectionDistance, angle, elevation));
        double top = visibleAngle(camera, halfWidth, halfHeight, sector.centerElevation(),
                sector.angles().searchHalfHeight(), angle -> radar.point(projectionDistance, azimuth, angle));
        graphics.pose().pushPose();
        graphics.pose().translate(width / 2, height / 2, 0.0);
        try {
            // Each marker slides on one edge of the scan volume, in the radar's frame of reference.
            drawScanMark(graphics, camera, radar.point(projectionDistance, azimuth - AZIMUTH_MARK_HALF_ANGLE, top),
                    radar.point(projectionDistance, azimuth + AZIMUTH_MARK_HALF_ANGLE, top),
                    SCAN_AZIMUTH_MARK_LENGTH * scale, stroke, feather);
            drawScanMark(graphics, camera, radar.point(projectionDistance, right, elevation - ELEVATION_MARK_HALF_ANGLE),
                    radar.point(projectionDistance, right, elevation + ELEVATION_MARK_HALF_ANGLE),
                    SCAN_ELEVATION_MARK_LENGTH * scale, stroke, feather);
        } finally {
            graphics.pose().popPose();
        }
    }

    private static double visibleAngle(RadarHudRenderer.CameraProjection camera, double halfWidth, double halfHeight,
                                       double center, double halfAngle, DoubleFunction<Vec3> pointAtAngle) {
        double edge = center + halfAngle;
        if (insideView(camera.project(pointAtAngle.apply(edge)), halfWidth, halfHeight)
                || !insideView(camera.project(pointAtAngle.apply(center)), halfWidth, halfHeight)) {
            return edge;
        }
        // Place the marker at the visible edge of its row or column when the scan volume exceeds the camera view.
        double inside = center;
        double outside = edge;
        for (int step = 0; step < 12; step++) {
            double angle = (inside + outside) * 0.5;
            if (insideView(camera.project(pointAtAngle.apply(angle)), halfWidth, halfHeight)) {
                inside = angle;
            } else {
                outside = angle;
            }
        }
        return inside;
    }

    private static boolean insideView(RadarHudRenderer.ProjectedOffset point, double halfWidth, double halfHeight) {
        return point != null && Math.abs(point.x()) <= halfWidth && Math.abs(point.y()) <= halfHeight;
    }

    private static void drawScanMark(GuiGraphics graphics, RadarHudRenderer.CameraProjection camera,
                                     Vec3 start, Vec3 end, float length, float stroke, float feather) {
        var a = camera.project(start);
        var b = camera.project(end);
        if (a == null || b == null) return;

        double dx = b.x() - a.x();
        double dy = b.y() - a.y();
        double projectedLength = Math.hypot(dx, dy);
        if (projectedLength < 1.0e-3) return;

        // Projection places and orients the mark. Its screen length includes the round caps.
        double halfScale = (length - stroke) / (2.0 * projectedLength);
        double halfX = dx * halfScale;
        double halfY = dy * halfScale;
        double x = (a.x() + b.x()) * 0.5;
        double y = (a.y() + b.y()) * 0.5;
        line(graphics, (float) (x - halfX), (float) (y - halfY), (float) (x + halfX), (float) (y + halfY),
                stroke, SCAN_MARK, feather);
    }

    private static void render(GuiGraphics graphics, Placement placement,
                               ScanWindow scan, List<PlotContact> contacts, PlotContact selection,
                               List<PlotMissile> missiles) {
        AircraftRadarSector sector = scan.sector();
        AircraftRadarAngles angles = sector.angles();
        graphics.pose().pushPose();
        graphics.pose().translate(placement.left(), placement.top(), 0.0F);
        graphics.pose().scale(placement.scale(), placement.scale(), 1.0F);
        try {
            rect(graphics, PLOT_LEFT, PLOT_TOP, PLOT_RIGHT, PLOT_BOTTOM, BACKGROUND);
            drawSearchWindow(graphics, scan);
            drawElevationRuler(graphics, sector, scan.sweep().elevation());
            drawFilterStrip(graphics);
            graphics.flush();

            drawContacts(graphics, placement, contacts, selection, missiles);
            drawLabels(graphics, scan.range(), angles);
            graphics.flush();
        } finally {
            graphics.pose().popPose();
        }
    }

    private static void drawSearchWindow(GuiGraphics graphics, ScanWindow scan) {
        AircraftRadarSector sector = scan.sector();
        double halfWidth = sector.angles().searchHalfWidth();
        double leftAzimuth = sector.centerAzimuth() - halfWidth;
        double rightAzimuth = sector.centerAzimuth() + halfWidth;
        double maxAzimuth = sector.angles().maxAzimuth();
        float left = azimuthX(leftAzimuth, maxAzimuth);
        float right = azimuthX(rightAzimuth, maxAzimuth);
        drawAzimuthGrid(graphics, sector.centerAzimuth(), halfWidth, maxAzimuth);
        verticalGridLine(graphics, left, GRID);
        verticalGridLine(graphics, right, GRID_RIGHT);
        drawRangeGrid(graphics, left, right, 1.0F, GRID, false);
        rect(graphics, left, PLOT_BOTTOM - 1, right, PLOT_BOTTOM, GRID);

        float x = azimuthX(sector.centerAzimuth() + scan.sweep().azimuth(), maxAzimuth);
        // Keep the full-width beam inside the current scan window as it turns.
        float sweepLeft = Mth.clamp(x - 4.5F, left, Math.max(left, right - 9.0F));
        rect(graphics, sweepLeft, PLOT_TOP, Math.min(right, sweepLeft + 9.0F), PLOT_BOTTOM, SWEEP);
    }

    private static void verticalGridLine(GuiGraphics graphics, float x, int color) {
        float start = Math.round(x) - 1;
        rect(graphics, Math.max(PLOT_LEFT, start), PLOT_TOP, Math.min(PLOT_RIGHT, start + 2), PLOT_BOTTOM, color);
    }

    private static void drawAzimuthGrid(GuiGraphics graphics, double center, double halfWidth, double span) {
        double first = -(Math.ceil(halfWidth / AZIMUTH_GRID_STEP) - 1) * AZIMUTH_GRID_STEP;
        for (double offset = first; offset < halfWidth; offset += AZIMUTH_GRID_STEP) {
            float start = azimuthX(center + Math.max(-halfWidth, offset - AZIMUTH_GRID_HALF_STROKE), span);
            float end = azimuthX(center + Math.min(halfWidth, offset + AZIMUTH_GRID_HALF_STROKE), span);
            rect(graphics, start, PLOT_TOP, end, PLOT_BOTTOM, offset == 0.0 ? GRID_RIGHT : GRID);
        }
    }

    private static void drawElevationRuler(GuiGraphics graphics, AircraftRadarSector sector, double rowElevation) {
        double elevationCenter = sector.centerElevation();
        double halfHeight = sector.angles().searchHalfHeight();
        double maxElevation = sector.angles().maxElevation();
        float upper = elevationY(elevationCenter + halfHeight, maxElevation);
        float lower = elevationY(elevationCenter - halfHeight, maxElevation);
        float left = PLOT_LEFT;
        float bracketX = left - 21.0F;
        float bracketEnd = left - 0.5F;
        line(graphics, bracketX, upper, bracketEnd, upper, 5, RULER);
        line(graphics, bracketX, upper, bracketX, lower, 5, RULER);
        line(graphics, bracketX, lower, bracketEnd, lower, 5, RULER);
        drawElevationTicks(graphics, maxElevation);
        float current = elevationY(elevationCenter + rowElevation, maxElevation);
        line(graphics, left, current, left + 12, current, 5, RULER);
        rect(graphics, left - 23, PLOT_BOTTOM - 22, left - 5, PLOT_BOTTOM - 14, WHITE);
    }

    private static void drawElevationTicks(GuiGraphics graphics, double maxElevation) {
        double limit = maxElevation * 0.5;
        float upperLimit = elevationY(limit, maxElevation);
        float lowerLimit = elevationY(-limit, maxElevation);
        line(graphics, PLOT_LEFT, upperLimit, PLOT_LEFT + 21, upperLimit, 5, RULER);
        line(graphics, PLOT_LEFT, lowerLimit, PLOT_LEFT + 21, lowerLimit, 5, RULER);
        line(graphics, PLOT_LEFT, CENTER_Y, PLOT_LEFT + 12, CENTER_Y, 5, RULER);
    }

    private static void enablePlotScissor(GuiGraphics graphics, Placement placement) {
        graphics.enableScissor(
                (int) Math.floor(placement.left() + PLOT_LEFT * placement.scale()),
                (int) Math.floor(placement.top() + PLOT_TOP * placement.scale()),
                (int) Math.ceil(placement.left() + PLOT_RIGHT * placement.scale()),
                (int) Math.ceil(placement.top() + PLOT_BOTTOM * placement.scale()));
    }

    private static void drawContacts(GuiGraphics graphics, Placement placement,
                                     List<PlotContact> contacts, PlotContact selection, List<PlotMissile> missiles) {
        enablePlotScissor(graphics, placement);
        try {
            for (PlotContact contact : contacts) {
                if (contact != selection && (!contact.missile() || missiles.stream()
                        .noneMatch(missile -> missile.track().id().equals(contact.id())))) drawContact(graphics, contact);
            }
            if (selection != null) {
                drawContact(graphics, selection);
                drawSelection(graphics, selection.x(), selection.y(), 17.75F,
                        ClientRadarMemory.controllerColor(selection.id(), HIGHLIGHT));
                rect(graphics, PLOT_RIGHT - 84, selection.y() - 2.5F, PLOT_RIGHT, selection.y() + 2.5F, RULER);
            }
            drawMissiles(graphics, missiles, contacts);
            graphics.flush();
        } finally {
            graphics.disableScissor();
        }
    }

    private static void drawMissiles(GuiGraphics graphics, List<PlotMissile> missiles, List<PlotContact> contacts) {
        for (PlotMissile missile : missiles) {
            for (PlotContact target : contacts) {
                if (!missile.track().target().equals(target.id())) continue;
                drawMissileLink(graphics, missile, target);
                break;
            }
        }
        for (PlotMissile missile : missiles) {
            disk(graphics, missile.x(), missile.y(), MISSILE_DOT_RADIUS, WHITE);
        }
    }

    private static void drawMissileLink(GuiGraphics graphics, PlotMissile missile, PlotContact target) {
        boolean tracking = missile.track().seekerLocked();
        if (!tracking) ring(graphics, target.x(), target.y(), MISSILE_TARGET_RING_RADIUS, 1.8F, WHITE);

        float dx = target.x() - missile.x(), dy = target.y() - missile.y();
        float length = Mth.sqrt(dx * dx + dy * dy);
        float start = MISSILE_DOT_RADIUS - MISSILE_LINK_WIDTH * 0.5F;
        if (length <= start) return;

        float ux = dx / length, uy = dy / length;
        double distance = missile.delta().distanceTo(target.delta());
        if (tracking || distance <= ActiveRadarSeeker.RANGE) {
            drawMissileLinkSegment(graphics, missile, ux, uy, start, length);
            return;
        }

        float end = length - MISSILE_TARGET_RING_RADIUS - 2.0F;
        if (end <= start) return;
        float solidTo = Mth.clamp(length * (float) (ActiveRadarSeeker.RANGE / distance), start, end);
        if (solidTo > start) drawMissileLinkSegment(graphics, missile, ux, uy, start, solidTo);

        float firstDash = solidTo + MISSILE_LINK_GAP;
        for (float dashEnd = end; dashEnd > firstDash; dashEnd -= MISSILE_LINK_DASH + MISSILE_LINK_GAP) {
            drawMissileLinkSegment(graphics, missile, ux, uy, Math.max(dashEnd - MISSILE_LINK_DASH, firstDash), dashEnd);
        }
    }

    private static void drawMissileLinkSegment(GuiGraphics graphics, PlotMissile missile, float ux, float uy,
                                               float from, float to) {
        float x1 = missile.x() + ux * from, y1 = missile.y() + uy * from;
        float x2 = missile.x() + ux * to, y2 = missile.y() + uy * to;
        float nx = -uy * MISSILE_LINK_WIDTH * 0.5F;
        float ny = ux * MISSILE_LINK_WIDTH * 0.5F;
        quad(graphics, x1 - nx, y1 - ny, x2 - nx, y2 - ny, x2 + nx, y2 + ny, x1 + nx, y1 + ny, WHITE);
    }

    private static void drawContact(GuiGraphics graphics, PlotContact contact) {
        graphics.pose().pushPose();
        graphics.pose().translate(contact.x(), contact.y(), 0.0F);
        int color = contact.color();
        if (Math.hypot(contact.dx(), contact.dy()) > MIN_CONTACT_PLOT_MOTION) {
            graphics.pose().mulPose(Axis.ZP.rotation((float) Math.atan2(contact.dx(), -contact.dy())));
            line(graphics, 0, -32.0F, 0, -18.0F, 2.8F, color);
        }
        if (contact.missile()) {
            quad(graphics, 0, -6, 3.5F, 0, 0, 6, -3.5F, 0, color);
        } else {
            drawAircraft(graphics, color);
        }
        graphics.pose().popPose();
    }

    private static void drawAircraft(GuiGraphics graphics, int color) {
        triangle(graphics, 0, -8.0F, 1.45F, -4, -1.45F, -4, color);
        rect(graphics, -1.45F, -4, 1.45F, 6.5F, color);
        quad(graphics, -6.3F, 2, -1.45F, -3.2F, 1.45F, -3.2F, 6.3F, 2, color);
        quad(graphics, -3.9F, 6.0F, -1.45F, 2.8F, 1.45F, 2.8F, 3.9F, 6.0F, color);
    }

    private static void drawSelection(GuiGraphics graphics, float x, float y, float offset, int color) {
        line(graphics, x - offset, y - 10.5F, x - offset, y + 10.5F, 3, color);
        line(graphics, x + offset, y - 10.5F, x + offset, y + 10.5F, 3, color);
    }

    private static void drawLabels(GuiGraphics graphics, double range, AircraftRadarAngles angles) {
        float headerY = PLOT_TOP - 6;
        drawModeTitle(graphics, "TWS");
        String search = number(angles.searchHalfWidth() * 2.0) + "°x" + number(angles.searchHalfHeight() * 2.0) + "°*";
        label(graphics, search, PLOT_LEFT + 2, headerY, true);
        drawRangeLabels(graphics, range);

        float topY = PLOT_TOP + 25;
        double azimuthLimit = angles.maxAzimuth() * 0.5;
        rightLabel(graphics, number(angles.maxAzimuth()) + "°", PLOT_LEFT - 1, topY - 1, true);
        String rightLimit = number(azimuthLimit) + "°";
        label(graphics, "-" + rightLimit, PLOT_LEFT + 5, topY, false);
        rightLabel(graphics, rightLimit, PLOT_RIGHT - 6, topY, false);
        drawElevationLimitLabels(graphics, angles.maxElevation(), PLOT_LEFT - 3);
    }

    private static void drawRangeLabels(GuiGraphics graphics, double range) {
        boolean kilometres = range >= 1000.0;
        rightLabel(graphics, rangeLabel(range, kilometres), PLOT_RIGHT - 1, PLOT_TOP - 6, true);
        rightLabel(graphics, rangeLabel(0.0, kilometres), PLOT_RIGHT - 1, PLOT_BOTTOM + 20, true);
    }

    private static void drawModeTitle(GuiGraphics graphics, String title) {
        float center = CENTER_X - 30.0F;
        label(graphics, title, center - title.length() * LABEL_ADVANCE * 0.5F, PLOT_TOP - 30.5F, true);
    }

    private static String rangeLabel(double distance, boolean kilometres) {
        return number(kilometres ? distance / 1000.0 : distance) + (kilometres ? " km" : " m");
    }

    private static String number(double value) {
        double rounded = Math.round(value * 100.0) / 100.0;
        return rounded == Math.rint(rounded) ? Long.toString((long) rounded) : Double.toString(rounded);
    }

    private static void rightLabel(GuiGraphics graphics, String text, float right, float baseline, boolean outline) {
        label(graphics, text, right - text.length() * LABEL_ADVANCE, baseline, outline);
    }

    private static void label(GuiGraphics graphics, String text, float left, float baseline, boolean outline) {
        Matrix4f pose = graphics.pose().last().pose();
        VertexConsumer vertices = graphics.bufferSource().getBuffer(RenderType.text(LABEL_ATLAS));
        float top = baseline - LABEL_BASELINE;
        float bottom = top + LABEL_CELL_HEIGHT;
        float v0 = outline ? 0.0F : 0.5F;
        float v1 = v0 + 0.5F;
        for (int i = 0; i < text.length(); i++) {
            int glyph = LABEL_GLYPHS.indexOf(text.charAt(i));
            if (glyph < 0) continue;
            float x0 = left + i * LABEL_ADVANCE - LABEL_INSET;
            float x1 = x0 + LABEL_CELL_WIDTH;
            float u0 = glyph / (float) LABEL_GLYPHS.length();
            float u1 = (glyph + 1) / (float) LABEL_GLYPHS.length();
            vertices.addVertex(pose, x0, top, 0).setColor(WHITE).setUv(u0, v0).setLight(LightTexture.FULL_BRIGHT);
            vertices.addVertex(pose, x0, bottom, 0).setColor(WHITE).setUv(u0, v1).setLight(LightTexture.FULL_BRIGHT);
            vertices.addVertex(pose, x1, bottom, 0).setColor(WHITE).setUv(u1, v1).setLight(LightTexture.FULL_BRIGHT);
            vertices.addVertex(pose, x1, top, 0).setColor(WHITE).setUv(u1, v0).setLight(LightTexture.FULL_BRIGHT);
        }
    }

    private static void drawFilterStrip(GuiGraphics graphics) {
        float left = PLOT_RIGHT + 2;
        float top = PLOT_TOP + 79;
        for (int row = 0; row < 7; row++) {
            float y = top + row * 48;
            rect(graphics, left, y, left + 36, y + 36, row < 4 ? 0x38000000 : 0x28000000);
            graphics.pose().pushPose();
            graphics.pose().translate(left + 18, y + 18, 0.0F);
            switch (row) {
                case 0 -> drawFilterControls(graphics);
                case 1 -> {
                    graphics.pose().scale(1.6F, 1.75F, 1);
                    drawAircraft(graphics, 0x99000000);
                }
                case 2 -> drawRotorcraft(graphics);
                case 3 -> drawOrdnance(graphics);
                default -> drawSizeFilter(graphics, 4.5F + (row - 4) * 2.0F);
            }
            graphics.pose().popPose();
        }
    }

    private static void drawFilterControls(GuiGraphics graphics) {
        int color = 0x99000000;
        for (int row = 0; row < 3; row++) {
            float y = (row - 1) * 8.0F;
            float x = row == 1 ? 7.0F : -6.0F;
            line(graphics, -11, y, x - 3.0F, y, 1.5F, color);
            line(graphics, x + 3.0F, y, 11, y, 1.5F, color);
            ring(graphics, x, y, 3.2F, 1.35F, color);
        }
    }

    private static void drawRotorcraft(GuiGraphics graphics) {
        int color = 0x76000000;
        line(graphics, -10, -10, 10, 10, 1.8F, color);
        line(graphics, 10, -10, -10, 10, 1.8F, color);
        rect(graphics, -1.6F, -2, 1.6F, 12, color);
        disk(graphics, 0, -5.0F, 3.1F, color);
    }

    private static void drawOrdnance(GuiGraphics graphics) {
        int color = 0x99000000;
        triangle(graphics, 0, -15, 1.6F, -11, -1.6F, -11, color);
        rect(graphics, -1.6F, -11, 1.6F, 15, color);
        quad(graphics, -4, 3, -1.6F, -3, 1.6F, -3, 4, 3, color);
        quad(graphics, -4, 15, -1.6F, 9, 1.6F, 9, 4, 15, color);
    }

    private static void drawSizeFilter(GuiGraphics graphics, float radius) {
        int color = 0x43000000;
        disk(graphics, 0, 0, radius, color);
        line(graphics, -radius * 0.58F, radius * 0.58F, -11, 11, 2.0F, color);
    }

    private static void line(GuiGraphics graphics, float x1, float y1, float x2, float y2, float width, int color) {
        line(graphics, x1, y1, x2, y2, width, color, 0.0F);
    }

    static void line(GuiGraphics graphics, float x1, float y1, float x2, float y2, float width, int color,
                     float feather) {
        float length = Mth.sqrt(Mth.square(x2 - x1) + Mth.square(y2 - y1));
        float radius = (width - feather) * 0.5F;
        if (length < 0.001F) {
            disk(graphics, x1, y1, radius, color);
            return;
        }
        float dx = (x2 - x1) / length;
        float dy = (y2 - y1) / length;
        float nx = -dy * radius;
        float ny = dx * radius;
        quad(graphics, x1 - nx, y1 - ny, x2 - nx, y2 - ny, x2 + nx, y2 + ny, x1 + nx, y1 + ny, color);
        if (feather > 0.0F) {
            float outerX = -dy * (radius + feather);
            float outerY = dx * (radius + feather);
            fade(graphics, x2 - nx, y2 - ny, x1 - nx, y1 - ny,
                    x1 - outerX, y1 - outerY, x2 - outerX, y2 - outerY, color);
            fade(graphics, x1 + nx, y1 + ny, x2 + nx, y2 + ny,
                    x2 + outerX, y2 + outerY, x1 + outerX, y1 + outerY, color);
        }
        cap(graphics, x1, y1, radius, Mth.atan2(-dy, -dx), color, feather);
        cap(graphics, x2, y2, radius, Mth.atan2(dy, dx), color, feather);
    }

    private static void cap(GuiGraphics graphics, float x, float y, float radius, double angle, int color,
                            float feather) {
        double start = angle - Math.PI / 2;
        for (int side = 0; side < 6; side++) {
            double a = start + side * Math.PI / 6;
            double b = a + Math.PI / 6;
            float ax = (float) Math.cos(a), ay = (float) Math.sin(a);
            float bx = (float) Math.cos(b), by = (float) Math.sin(b);
            triangle(graphics, x, y, x + radius * ax, y + radius * ay, x + radius * bx, y + radius * by, color);
            if (feather > 0.0F) {
                float outer = radius + feather;
                fade(graphics, x + radius * bx, y + radius * by, x + radius * ax, y + radius * ay,
                        x + outer * ax, y + outer * ay, x + outer * bx, y + outer * by, color);
            }
        }
    }

    private static void disk(GuiGraphics graphics, float x, float y, float radius, int color) {
        cap(graphics, x, y, radius, 0.0, color, 0.0F);
        cap(graphics, x, y, radius, Math.PI, color, 0.0F);
    }

    private static void ring(GuiGraphics graphics, float x, float y, float radius, float width, int color) {
        for (int side = 0; side < 12; side++) {
            double a = side * Math.PI / 6;
            double b = a + Math.PI / 6;
            float ax = (float) Math.cos(a), ay = (float) Math.sin(a);
            float bx = (float) Math.cos(b), by = (float) Math.sin(b);
            float inner = radius - width;
            quad(graphics, x + ax * radius, y + ay * radius, x + bx * radius, y + by * radius,
                    x + bx * inner, y + by * inner, x + ax * inner, y + ay * inner, color);
        }
    }

    private static void triangle(GuiGraphics graphics, float ax, float ay, float bx, float by,
                                 float cx, float cy, int color) {
        quad(graphics, ax, ay, bx, by, cx, cy, cx, cy, color);
    }

    private static void rect(GuiGraphics graphics, float left, float top, float right, float bottom, int color) {
        quad(graphics, left, top, right, top, right, bottom, left, bottom, color);
    }

    private static void quad(GuiGraphics graphics, float ax, float ay, float bx, float by,
                             float cx, float cy, float dx, float dy, int color) {
        quad(graphics, ax, ay, bx, by, cx, cy, dx, dy, color, color);
    }

    private static void fade(GuiGraphics graphics, float ax, float ay, float bx, float by,
                             float cx, float cy, float dx, float dy, int color) {
        quad(graphics, ax, ay, bx, by, cx, cy, dx, dy, color, color & 0x00FFFFFF);
    }

    static void quad(GuiGraphics graphics, float ax, float ay, float bx, float by,
                     float cx, float cy, float dx, float dy, int inner, int outer) {
        Matrix4f pose = graphics.pose().last().pose();
        VertexConsumer vertices = graphics.bufferSource().getBuffer(RenderType.gui());
        vertices.addVertex(pose, ax, ay, 0).setColor(inner);
        vertices.addVertex(pose, dx, dy, 0).setColor(outer);
        vertices.addVertex(pose, cx, cy, 0).setColor(outer);
        vertices.addVertex(pose, bx, by, 0).setColor(inner);
    }

    private static float azimuthX(double azimuth, double maxAzimuth) {
        return CENTER_X + PLOT_WIDTH * (float) (azimuth / maxAzimuth);
    }

    private static float elevationY(double angle, double maxElevation) {
        return CENTER_Y - PLOT_HEIGHT * (float) (angle / (2.0 * maxElevation));
    }

    private static float rangeY(double distance, double range) {
        return PLOT_BOTTOM - PLOT_HEIGHT * (float) (distance / range);
    }

    private static void drawRangeGrid(GuiGraphics graphics, float left, float right,
                                      float halfStroke, int color, boolean rightTicks) {
        for (int division = 1; division < RANGE_GRID_DIVISIONS; division++) {
            float y = Mth.lerp((float) division / RANGE_GRID_DIVISIONS, PLOT_BOTTOM, PLOT_TOP);
            rect(graphics, left, y - halfStroke, right, y + halfStroke, color);
            if (rightTicks) rect(graphics, right - 9, y - 1, right, y + 1, GRID_RIGHT);
        }
    }

    // Contact discovery covers the configured volume. This sweep drives the presentation of each scan row.
    private static Sweep sweep(double time, double halfAngle, double verticalAngle) {
        double fraction = (halfAngle * 2.0 - AircraftRadarAngles.MIN_AZIMUTH)
                / (AircraftRadarAngles.MAX_SEARCH - AircraftRadarAngles.MIN_AZIMUTH);
        double passes = time / Mth.lerp(fraction, MIN_TICKS_PER_PASS, MAX_TICKS_PER_PASS);
        long pass = (long) passes;
        double progress = passes - pass;
        double azimuth = Mth.lerp((pass & 1L) == 0L ? progress : 1.0 - progress, -halfAngle, halfAngle);

        int rows = Mth.clamp((int) Math.ceil(verticalAngle / 5.0), 2, 6);
        int cycleLength = 2 * (rows - 1);
        int step = (int) (pass % cycleLength);
        int row = Math.min(step, cycleLength - step);
        double elevation = verticalAngle * ((row + 0.5) / rows - 0.5);
        return new Sweep(azimuth, elevation);
    }

    private record Sweep(double azimuth, double elevation) {}

    private record ScanWindow(double range, AircraftRadarSector sector, Sweep sweep) {
        private static ScanWindow atTime(double range, AircraftRadarSector sector, double time) {
            AircraftRadarAngles angles = sector.angles();
            return new ScanWindow(range, sector,
                    AircraftRadarHud.sweep(time, angles.searchHalfWidth(), angles.searchHalfHeight() * 2.0));
        }
    }

    private record RadarPose(Vec3 origin, AircraftRadarSector.Frame frame) {
        private static RadarPose current() {
            return new RadarPose(ClientRadarState.getOrigin(),
                    AircraftRadarSector.Frame.horizonAligned(ClientRadarState.getForward()));
        }

        private Vec3 point(double range, double azimuth, double elevation) {
            return origin.add(frame.direction(azimuth, elevation).scale(range));
        }
    }

    private record AcquisitionSight(RadarHudRenderer.CameraProjection camera, AircraftRadarSector.CaptureWindow window,
                                    AircraftRadarSector sector) {
        private RadarHudRenderer.ProjectedOffset project(int horizontal, int vertical) {
            return camera.project(window.corner(horizontal, vertical));
        }
    }

    private record PlotContact(float x, float y, double dx, double dy, double elevation,
                               boolean missile, boolean selected, int color, @Nullable UUID id, Vec3 delta) {}

    private record PlotMissile(RadarMissileTrack track, float x, float y, Vec3 delta) {}

    private record Placement(float left, float top, float scale) {
        static Placement fit(int left, int top, double width, double height, double preferredDefaultScale,
                             double size, double horizontal, double vertical) {
            int padding = 2;
            double usableWidth = width - 2.0 * padding;
            double usableHeight = height - 2.0 * padding;
            double fitScale = Math.min(usableWidth / WIDTH, usableHeight / HEIGHT);
            double defaultScale = Math.min(preferredDefaultScale, fitScale * 0.72);
            // Leave travel for both position controls even at the largest size.
            double scale = size <= DEFAULT_SCALE_SETTING ? defaultScale * size / DEFAULT_SCALE_SETTING
                    : Mth.lerp((size - DEFAULT_SCALE_SETTING) / (MAXIMUM_SCALE_SETTING - DEFAULT_SCALE_SETTING),
                            defaultScale, fitScale * 0.9);
            double defaultLeft = width - height * RIGHT_MARGIN_FRACTION - PLOT_RIGHT * defaultScale;
            double defaultTop = height * CENTER_Y_FRACTION - CENTER_Y * defaultScale;
            double xAnchor = (defaultLeft - padding) / (usableWidth - WIDTH * defaultScale);
            double yAnchor = (defaultTop - padding) / (usableHeight - HEIGHT * defaultScale);
            double x = left + padding + offset(horizontal, DEFAULT_HORIZONTAL_SETTING, xAnchor) * (usableWidth - WIDTH * scale);
            double y = top + padding + offset(vertical, DEFAULT_VERTICAL_SETTING, yAnchor) * (usableHeight - HEIGHT * scale);
            return new Placement((float) x, (float) y, (float) scale);
        }

        private static double offset(double setting, double defaultSetting, double anchor) {
            double base = Mth.clamp(anchor, 0.0, 1.0);
            if (setting <= defaultSetting) {
                return Mth.lerp(setting / defaultSetting, 0.0, base);
            }
            return Mth.lerp((setting - defaultSetting) / (100.0 - defaultSetting), base, 1.0);
        }
    }
}

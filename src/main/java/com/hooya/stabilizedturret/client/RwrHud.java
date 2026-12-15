package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.network.RadarSessionPayload.ThreatType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

import java.util.List;

import static com.hooya.stabilizedturret.client.AircraftRadarHud.*;

/** Aircraft warning display. All drawing coordinates are relative to the centre of a 400-unit dial. */
final class RwrHud {
    private static final float RADIUS = 200;
    private static final float INNER = 150;
    private static final float HUB = 20;
    private static final float LABEL_CLEARANCE = 34;
    private static final int SEGMENTS = 144;
    private static final float[] COS = new float[SEGMENTS + 1], SIN = new float[SEGMENTS + 1];
    // Outlined JetBrains Mono NL, one row per label. Independent of Minecraft font packs.
    private static final ResourceLocation LABELS = ResourceLocation.fromNamespaceAndPath(
            StabilizedTurret.MOD_ID, "textures/gui/rwr_labels.png");

    static {
        for (int i = 0; i <= SEGMENTS; i++) {
            double angle = i * Math.PI * 2 / SEGMENTS;
            COS[i] = (float) Math.cos(angle);
            SIN[i] = (float) Math.sin(angle);
        }
    }

    private RwrHud() {}

    record Layout(float cx, float cy, float diameter) {
        // Framebuffer pixels keep the dial round and independent of the rounded GUI dimensions.
        static Layout fit(int width, int height, double percent, double flightInfoBottom) {
            float padding = Math.max(2, Math.round(height * 0.004F));
            double requested = height * 0.28 * Math.clamp(percent, 40, 180) / 100;
            // The warning box extends to 1.25 radii to the right of the dial centre.
            float diameter = (float) Math.max(1, Math.min(requested, (width - 2 * padding) / 1.125));
            float radius = diameter / 2;
            float cy = (float) Math.max(height * 0.53, flightInfoBottom + padding + radius);
            return new Layout(padding + radius, Math.min(cy, height - radius - padding), diameter);
        }
    }

    static void render(GuiGraphics graphics, Minecraft minecraft, int infoBottom) {
        var threats = ClientRadarState.getThreats();
        if (threats.isEmpty()) return;

        var window = minecraft.getWindow();
        double guiScale = window.getGuiScale();
        var layout = Layout.fit(window.getWidth(), window.getHeight(), ClientRadarState.getRwrScale(), infoBottom * guiScale);
        boolean flash = minecraft.level == null || ((minecraft.level.getGameTime() / 5L) & 1L) == 0L;
        var pose = graphics.pose();
        pose.pushPose();
        try {
            pose.translate(layout.cx / guiScale, layout.cy / guiScale, 0);
            float pixel = 2 * RADIUS / layout.diameter;
            float scale = (float) (1 / (guiScale * pixel));
            pose.scale(scale, scale, 1);
            drawDial(graphics, pixel);
            drawContacts(graphics, threats, pixel, flash);
            graphics.flush();
        } finally {
            pose.popPose();
        }
    }

    private static void drawDial(GuiGraphics g, float pixel) {
        band(g, 0, RADIUS, BACKGROUND, BACKGROUND);
        ring(g, RADIUS, GRID_RIGHT, pixel);
        ring(g, INNER, GRID, pixel);
        ring(g, HUB, GRID_RIGHT, pixel);
        float stroke = Math.max(1.8F, pixel);
        for (int tick = 0; tick < 12; tick++) {
            int index = tick * SEGMENTS / 12;
            float x = COS[index], y = SIN[index];
            float start = RADIUS - (tick % 3 == 0 ? 20 : 12);
            line(g, x * start, y * start, x * RADIUS, y * RADIUS, stroke, GRID_RIGHT, pixel);
            line(g, x * (INNER - 10), y * (INNER - 10), x * INNER, y * INNER, stroke, GRID, pixel);
        }
        line(g, -15, 0, 15, 0, stroke, GRID_RIGHT, pixel);
        line(g, 0, -15, 0, 15, stroke, GRID_RIGHT, pixel);
    }

    private static void ring(GuiGraphics g, float radius, int color, float pixel) {
        // Fade over one physical pixel on each side, even at high GUI scales.
        float halfCore = Math.max(0, (2 - pixel) / 2);
        int clear = color & 0x00FFFFFF;
        band(g, radius - halfCore - pixel, radius - halfCore, clear, color);
        if (halfCore > 0) band(g, radius - halfCore, radius + halfCore, color, color);
        band(g, radius + halfCore, radius + halfCore + pixel, color, clear);
    }

    private static void band(GuiGraphics g, float inner, float outer, int inside, int outside) {
        int step = outer < 50 ? 4 : 1;
        for (int a = 0, b = step; b <= SEGMENTS; a = b, b += step) {
            quad(g, COS[b] * inner, SIN[b] * inner, COS[a] * inner, SIN[a] * inner,
                    COS[a] * outer, SIN[a] * outer, COS[b] * outer, SIN[b] * outer, inside, outside);
        }
    }

    private static void drawContacts(GuiGraphics g, List<ClientRadarState.Threat> threats, float pixel, boolean flash) {
        Vec3 up = ClientRadarState.getUp();
        if (up.lengthSqr() < 1.0e-8) up = new Vec3(0.0, 1.0, 0.0);
        else up = up.normalize();
        Vec3 forward = ClientRadarState.getForward();
        forward = forward.subtract(up.scale(forward.dot(up)));
        if (forward.lengthSqr() < 1.0e-8) forward = new Vec3(0.0, 0.0, -1.0);
        else forward = forward.normalize();
        Vec3 right = forward.cross(up);
        if (right.lengthSqr() < 1.0e-8) right = new Vec3(1.0, 0.0, 0.0);
        else right = right.normalize();

        Vec3 origin = ClientRadarState.getOrigin();
        double range = Math.max(1, ClientRadarState.getRwrRange());
        Marker[] markers = new Marker[threats.size()];
        boolean warning = false;
        for (int i = 0; i < threats.size(); i++) {
            var threat = threats.get(i);
            Vec3 delta = threat.position().subtract(origin);
            double bearing = Math.atan2(delta.dot(right), delta.dot(forward));
            var marker = Marker.at(threat.type(), bearing, delta.length() / range);
            markers[i] = marker;
            if (threat.type() == ThreatType.MSL && threat.incoming()) {
                warning = true;
                if (flash) drawApproach(g, marker, pixel);
            }
        }
        if (warning) {
            g.fill(108, -202, 250, -168, BACKGROUND);
            int color = flash ? WHITE : GRID;
            float width = Math.max(pixel, 2);
            line(g, 108, -202, 250, -202, width, color, pixel);
            line(g, 108, -168, 250, -168, width, color, pixel);
            line(g, 108, -202, 108, -168, width, color, pixel);
            line(g, 250, -202, 250, -168, width, color, pixel);
        }
        // Draw lettering last so no line crosses the text.
        for (var marker : markers) label(g, marker.x, marker.y, marker.row);
        if (warning) label(g, 179, -185, 3);
    }

    record Marker(float x, float y, int row) {
        static Marker at(ThreatType type, double bearing, double fraction) {
            double limit = INNER - LABEL_CLEARANCE - 4;
            double r = Math.clamp(fraction * limit, HUB + LABEL_CLEARANCE + 4, limit);
            int row = switch (type) {
                case AAA -> 0;
                case RFL -> 1;
                case MSL -> 2;
            };
            return new Marker((float) (Math.sin(bearing) * r), (float) (-Math.cos(bearing) * r), row);
        }
    }

    private static void drawApproach(GuiGraphics g, Marker marker, float pixel) {
        float distance = (float) Math.hypot(marker.x, marker.y);
        float dx = marker.x / distance, dy = marker.y / distance;
        // Keep the flashing chevron in the outer annulus, clear of the steady labels.
        float width = Math.max(2.5F, pixel);
        for (int side = -1; side <= 1; side += 2) {
            float x = dx * 183 - side * dy * 9, y = dy * 183 + side * dx * 9;
            line(g, dx * 162, dy * 162, x, y, width, WHITE, pixel);
            line(g, x, y, dx * 178, dy * 178, width, WHITE, pixel);
        }
    }

    private static void label(GuiGraphics g, float x, float y, int row) {
        var pose = g.pose().last().pose();
        var vertices = g.bufferSource().getBuffer(RenderType.text(LABELS));
        float top = row * 0.25F, bottom = top + 0.25F;
        vertices.addVertex(pose, x - 72, y - 18, 0).setColor(WHITE).setUv(0, top).setLight(LightTexture.FULL_BRIGHT);
        vertices.addVertex(pose, x - 72, y + 18, 0).setColor(WHITE).setUv(0, bottom).setLight(LightTexture.FULL_BRIGHT);
        vertices.addVertex(pose, x + 72, y + 18, 0).setColor(WHITE).setUv(1, bottom).setLight(LightTexture.FULL_BRIGHT);
        vertices.addVertex(pose, x + 72, y - 18, 0).setColor(WHITE).setUv(1, top).setLight(LightTexture.FULL_BRIGHT);
    }
}

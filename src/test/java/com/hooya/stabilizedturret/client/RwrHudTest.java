package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.network.RadarSessionPayload.ThreatType;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mockStatic;

class RwrHudTest {
    @Test
    void emptyWarningListSkipsTheEntireDial() {
        try (var radar = mockStatic(ClientRadarState.class)) {
            radar.when(ClientRadarState::getThreats).thenReturn(List.of());
            // No window, pose stack or graphics context should be needed while idle.
            assertDoesNotThrow(() -> RwrHud.render(null, null, 0));
            radar.verify(ClientRadarState::getThreats);
        }
    }

    @Test
    void defaultSizeTracksFramebufferHeight() {
        var reference = RwrHud.Layout.fit(2560, 1440, 100, 92);
        assertEquals(403.2, reference.diameter(), 0.01);
        assertEquals(207.6, reference.cx(), 0.01);
        assertEquals(763.2, reference.cy(), 0.01);
        for (int width : new int[]{1920, 2560, 3440, 5120}) {
            for (int guiScale = 1; guiScale <= 6; guiScale++) {
                assertEquals(reference, RwrHud.Layout.fit(width, 1440, 100, 92 * guiScale));
            }
        }
    }

    @Test
    void scaleLimitsLeaveRoomForFlightTextAndWarning() {
        var small = RwrHud.Layout.fit(1920, 1080, 40, 0);
        assertEquals(120.96, small.diameter(), 0.01);
        assertEquals(small, RwrHud.Layout.fit(1920, 1080, 0, 0));
        for (int width : new int[]{320, 854, 1920}) {
            int height = Math.max(240, width * 9 / 16);
            int flightBottom = 92 * (height / 240);
            var large = RwrHud.Layout.fit(width, height, 180, flightBottom);
            assertEquals(large, RwrHud.Layout.fit(width, height, 300, flightBottom));
            float radius = large.diameter() / 2;
            assertTrue(large.cx() - radius > 0);
            assertTrue(large.cx() + radius * 1.25 < width);
            assertTrue(large.cy() - radius * 1.01 > flightBottom);
            assertTrue(large.cy() + radius < height);
        }
    }

    @Test
    void labelBoundsClearCentreAndInnerRing() {
        for (var type : ThreatType.values()) {
            var top = RwrHud.Marker.at(type, 0, 0);
            var right = RwrHud.Marker.at(type, Math.PI / 2, 2);
            assertEquals(0, top.x(), 1e-5);
            assertTrue(top.y() + 34 < -20);
            assertEquals(0, right.y(), 1e-5);
            assertTrue(right.x() + 34 < 150);
            assertEquals(right, RwrHud.Marker.at(type, Math.PI / 2, 1));
        }
    }

    @Test
    void atlasContainsAllLabelsAndMissileBanner() throws IOException {
        assertEquals(0, RwrHud.Marker.at(ThreatType.AAA, 0, 0).row());
        assertEquals(1, RwrHud.Marker.at(ThreatType.RFL, 0, 0).row());
        assertEquals(2, RwrHud.Marker.at(ThreatType.MSL, 0, 0).row());
        try (var stream = getClass().getResourceAsStream("/assets/create_fire_control/textures/gui/rwr_labels.png")) {
            assertNotNull(stream);
            var image = ImageIO.read(stream);
            assertEquals(image.getWidth(), image.getHeight());
            int height = image.getHeight() / 4;
            for (int row = 0; row < 4; row++) {
                int ink = 0;
                for (int x = 0; x < image.getWidth(); x++) {
                    assertEquals(0, image.getRGB(x, row * height) >>> 24);
                    for (int y = row * height; y < (row + 1) * height; y++) {
                        if (image.getRGB(x, y) == 0xFFFFFFFF) ink++;
                    }
                }
                assertTrue(ink > 0, "Missing white text in row " + row);
            }
        }
    }
}

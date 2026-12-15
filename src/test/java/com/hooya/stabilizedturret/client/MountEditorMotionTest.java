package com.hooya.stabilizedturret.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MountEditorMotionTest {
    @Test void dragStepsUseTenthsAndAreSymmetric() {
        for (int sign : new int[]{1, -1}) {
            assertEquals(0, MountEditorMotion.offset(.49 * sign, false));
            assertEquals(10 * sign, MountEditorMotion.offset(.5 * sign, false));
            assertEquals(sign, MountEditorMotion.offset(.1 * sign, true));
            assertEquals(0, MountEditorMotion.angle(2.49 * sign, false));
            assertEquals(50 * sign, MountEditorMotion.angle(2.5 * sign, false));
            assertEquals(10 * sign, MountEditorMotion.angle(1 * sign, true));
            assertEquals(230 * sign, MountEditorMotion.angle(22.7 * sign, true));
        }
    }
}

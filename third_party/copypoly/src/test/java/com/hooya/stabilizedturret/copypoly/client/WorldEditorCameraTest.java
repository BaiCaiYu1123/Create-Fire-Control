// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// CopyPoly 1.9.1; see third_party/copypoly/LICENSE.

package com.hooya.stabilizedturret.copypoly.client;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorldEditorCameraTest {
    private static void near(Vec3 expected,Vec3 actual) {assertTrue(expected.distanceTo(actual)<1e-6,()->expected+" != "+actual);}
    @Test void fliesAlongViewDirectionAndUsesWorldVerticalForElevation() {
        near(new Vec3(0,0,.2),WorldEditorCamera.step(0,0,1,0,0,.2));
        near(new Vec3(-.2,0,0),WorldEditorCamera.step(90,0,1,0,0,.2));
        near(new Vec3(0,.2,0),WorldEditorCamera.step(0,-90,1,0,0,.2));
        near(new Vec3(-.2,0,0),WorldEditorCamera.step(0,0,0,1,0,.2));
        near(new Vec3(0,-.2,0),WorldEditorCamera.step(123,27,0,0,-1,.2));
    }
    @Test void diagonalFlightKeepsConstantSpeedAndNeutralInputStopsImmediately() {
        assertEquals(.2,WorldEditorCamera.step(145,20,1,1,1,.2).length(),1e-7);
        near(Vec3.ZERO,WorldEditorCamera.step(145,20,0,0,0,.2));
        var slow=WorldEditorCamera.step(145,20,1,0,0,.2);
        near(slow.scale(3),WorldEditorCamera.step(145,20,1,0,0,.6));
        near(slow.scale(-1),WorldEditorCamera.step(145,20,-1,0,0,.2));
    }

    @Test void scrollingChangesSpeedWithinBoundsForThisEditorOnly() {
        var camera=new WorldEditorCamera();
        assertEquals(100,camera.speedPercent());
        camera.adjustSpeed(.5);
        camera.adjustSpeed(.5);
        assertEquals(125,camera.speedPercent());
        camera.adjustSpeed(-2);
        assertEquals(80,camera.speedPercent());
        camera.adjustSpeed(-100);
        assertEquals(10,camera.speedPercent());
        camera.adjustSpeed(100);
        assertEquals(300,camera.speedPercent());
        assertEquals(100,new WorldEditorCamera().speedPercent());
        camera.resetSpeed();
        assertEquals(100,camera.speedPercent());
    }
}

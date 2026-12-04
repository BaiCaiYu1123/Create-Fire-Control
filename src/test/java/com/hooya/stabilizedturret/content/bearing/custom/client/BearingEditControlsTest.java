package com.hooya.stabilizedturret.content.bearing.custom.client;

import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.HandleMode;
import static org.junit.jupiter.api.Assertions.assertEquals;

class BearingEditControlsTest {
    @Test
    void moveAndRotateShortcutsKeepTheCurrentTarget() {
        assertEquals(HandleMode.ROTATION, HandleMode.OFFSET.forOperation(false));
        assertEquals(HandleMode.OFFSET, HandleMode.ROTATION.forOperation(true));
        assertEquals(HandleMode.AXIS_DIRECTION, HandleMode.PIVOT.forOperation(false));
        assertEquals(HandleMode.PIVOT, HandleMode.AXIS_DIRECTION.forOperation(true));
    }

    @Test
    void undoRestoresWholeEditsIncludingTheAxisFollowSwitch() {
        var start = CustomBearingSettings.DEFAULT;
        var moved = start.withPosition(new Vec3(.5, 0, 0), Vec3.ZERO);
        var follows = moved.withRotateAxisWithStructure(true);
        var history = new BearingEditControls.EditHistory();
        history.record(start, moved);
        history.record(moved, moved);
        history.record(moved, follows);
        assertEquals(moved, history.undo(follows));
        assertEquals(start, history.undo(moved));
        assertEquals(start, history.undo(start));
    }

    @Test
    void translationSnapsToModelPixelsAndKeepsLegacyFractionOnShiftSwitch() {
        double legacy = 2.05 / 16;
        var snap = new BearingEditControls.DragSnap(legacy, true, false);
        assertEquals(legacy - 1.0 / 16, snap.sample(-1.15 / 16, false), 1e-9);
        assertEquals(legacy - 1.0 / 16, snap.sample(-1.15 / 16, true), 1e-9);
        assertEquals(legacy - 1.1 / 16, snap.sample(-1.26 / 16, true), 1e-9);
        assertEquals(legacy - .1 / 16, snap.sample(-.26 / 16, false), 1e-9);
    }

    @Test
    void rotationUsesFiveDegreeStepsAndOneDegreeWithShift() {
        var snap = new BearingEditControls.DragSnap(0, false, false);
        assertEquals(10, snap.sample(9.3, false));
        assertEquals(10, snap.sample(9.3, true));
        assertEquals(9, snap.sample(8.2, true));
        assertEquals(4, snap.sample(3.2, false));
    }

    @Test
    void angularDragAccumulatesThroughTheHalfTurn() {
        var normal = new Vec3(0, 0, 1);
        var before = new Vec3(-Math.cos(.1), Math.sin(.1), 0);
        var after = new Vec3(-Math.cos(.1), -Math.sin(.1), 0);
        assertEquals(175 + Math.toDegrees(.2), BearingEditControls.accumulatedAngle(175, before, after, normal), 1e-9);
    }
}

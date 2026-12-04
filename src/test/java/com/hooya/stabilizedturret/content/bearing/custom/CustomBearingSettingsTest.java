package com.hooya.stabilizedturret.content.bearing.custom;

import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomBearingSettingsTest {
    @Test
    void allMountsKeepTheModelBottomOnTheClickedFace() {
        for (Direction facing : Direction.values()) {
            Vec3 expected = Vec3.atLowerCornerOf(facing.getOpposite().getNormal()).scale(.5);
            Vec3 bottom = CustomBearingSettings.rotate(new Vec3(0, -.5, 0), CustomBearingSettings.mountingRotation(facing));
            assertVector(expected, bottom);
            assertVector(Vec3.atLowerCornerOf(facing.getNormal()), CustomBearingSettings.DEFAULT.axis(facing));
        }
    }

    @Test
    void redstoneInputsArePerpendicularToEveryMountingDirection() {
        for (Direction facing : Direction.Plane.HORIZONTAL) {
            assertEquals(Direction.UP, CustomBearingSettings.positiveRedstoneSide(facing));
        }
        assertEquals(Direction.NORTH, CustomBearingSettings.positiveRedstoneSide(Direction.UP));
        assertEquals(Direction.SOUTH, CustomBearingSettings.positiveRedstoneSide(Direction.DOWN));
    }

    @Test
    void translatingTheStructureAlsoTranslatesItsCustomPivot() {
        Vec3 pivot = new Vec3(.3, .4, .5);
        Vec3 shift = new Vec3(-1.3, .25, 2.2);
        Vec3 point = new Vec3(-2, 1, 3);
        var unshifted = new CustomBearingSettings(CustomBearingSettings.Mode.DYNAMIC, false, Vec3.ZERO, pivot, 17, 31, 64);
        var shifted = new CustomBearingSettings(CustomBearingSettings.Mode.PHYSICAL, false, shift, pivot, 17, 31, 64);
        Direction face = Direction.SOUTH;
        var rotation = shifted.rotation(face, shifted.angle());

        assertVector(unshifted.pivot(face).add(shift), shifted.pivot(face));
        assertVector(unshifted.transform(point, face, rotation).add(shift), shifted.transform(point, face, rotation));
        assertVector(shifted.pivot(face), shifted.transform(shifted.restPivot(face), face, rotation));
        assertVector(shifted.axis(face), CustomBearingSettings.rotate(shifted.axis(face), rotation));
    }

    @Test
    void savedConfigurationSanitizesOffsetsAndAngles() {
        var settings = new CustomBearingSettings(CustomBearingSettings.Mode.PHYSICAL, true,
                new Vec3(Double.NaN, 1e300, -1e300), new Vec3(.125, .225, .025), 0, -199, Double.POSITIVE_INFINITY)
                .withDrive(new CustomBearingSettings.Drive(-180, 180, 30)).withAngle(200);
        var loaded = CustomBearingSettings.load(settings.save());
        assertEquals(settings, loaded);
        assertVector(new Vec3(0, 32, -32), loaded.offset());
        assertEquals(180.0, loaded.angle());
        assertEquals(-180.0, loaded.yaw());
        assertEquals(0.0, loaded.tilt());
    }

    @Test
    void structureAndAxisRotateSeparatelyUnlessFollowingIsEnabled() {
        var settings = CustomBearingSettings.DEFAULT.withAxisAngles(-27, -43, 18).withRestAngles(new Vec3(23, -19, 67));
        var delta = new Quaterniond().rotationXYZ(.21, -.52, .72);
        double motorAngle = 49;
        for (Direction face : Direction.values()) {
            var expected = settings.structureRotation(face, motorAngle).premul(delta);
            var independent = settings.rotateStructure(face, motorAngle, delta);
            assertRotation(settings.axisRotation(face), independent.axisRotation(face));
            assertRotation(expected, independent.structureRotation(face, motorAngle));

            var following = settings.withRotateAxisWithStructure(true).rotateStructure(face, motorAngle, delta);
            assertRotation(settings.axisRotation(face).premul(delta), following.axisRotation(face));
            assertRotation(expected, following.structureRotation(face, motorAngle));

            var editedAxis = settings.withAxisRotation(face, settings.axisRotation(face).premul(delta));
            assertEquals(settings.restAngles(), editedAxis.restAngles());
            assertRotation(settings.axisRotation(face).premul(delta), editedAxis.axisRotation(face));
            assertVector(editedAxis.axis(face), CustomBearingSettings.rotate(new Vec3(0, 1, 0), editedAxis.axisRotation(face)));
        }
    }

    @Test
    void rotationFieldsKeepTheirOrientationAtEulerSingularities() {
        for (double middle : new double[]{-180, -90, 0, 90, 180}) {
            var settings = CustomBearingSettings.DEFAULT.withRestAngles(new Vec3(23, middle, 67))
                    .withAxisAngles(37, middle, 11);
            var rest = settings.restRotation();
            assertRotation(rest, settings.withRestAngles(CustomBearingSettings.eulerAngles(rest)).restRotation());

            Direction face = Direction.WEST;
            var axisFrame = settings.axisRotation(face);
            assertRotation(axisFrame, CustomBearingSettings.DEFAULT.withAxisRotation(face, axisFrame).axisRotation(face));
        }
    }

    @Test
    void driveAndEditorFramesRoundTripAndOldSavesKeepTheirLimitPreference() {
        var defaults = CustomBearingSettings.load(new CompoundTag()).drive();
        assertFalse(defaults.wingBearingMode());
        assertEquals(-20.0, defaults.negativeLimit());
        assertEquals(20.0, defaults.positiveLimit());
        assertEquals(defaults, CustomBearingSettings.DEFAULT.drive());
        var legacy = new CompoundTag();
        legacy.putDouble("Angle", 68);
        var loaded = CustomBearingSettings.load(legacy);
        assertEquals(defaults, loaded.drive());
        assertEquals(68.0, loaded.angle());
        legacy.putDouble("PositiveLimit", 55);
        var previouslyConfigured = CustomBearingSettings.load(legacy);
        assertEquals(55.0, previouslyConfigured.drive().positiveLimit());
        assertFalse(previouslyConfigured.drive().wingBearingMode());
        assertEquals(68.0, previouslyConfigured.angle());
        legacy.putBoolean("LimitsEnabled", true);
        var previouslyLimited = CustomBearingSettings.load(legacy);
        assertTrue(previouslyLimited.drive().wingBearingMode());
        assertEquals(55.0, previouslyLimited.angle());
        legacy.putBoolean("WingBearingMode", false);
        assertFalse(CustomBearingSettings.load(legacy).drive().wingBearingMode());
        var drive = new CustomBearingSettings.Drive(-20, 45, 12);
        var settings = loaded.withDrive(drive).withRestAngles(new Vec3(5, -10, 21)).withAxisAngles(16, 8, 20)
                .withRotateAxisWithStructure(true);
        assertEquals(45.0, settings.angle());
        assertEquals(settings, CustomBearingSettings.load(settings.save()));
        assertEquals(-20.0, drive.redstoneTarget(-15));
        assertEquals(15.0, drive.redstoneTarget(5));
        assertEquals(0.0, drive.redstoneTarget(0));
        assertEquals(20.0, defaults.redstoneTarget(15));
        assertEquals(-20.0, defaults.redstoneTarget(-15));

        var wideDrive = new CustomBearingSettings.Drive(-20, 180, 30);
        var stoppedAtPositiveLimit = settings.withDrive(wideDrive).withAngle(180);
        assertEquals(stoppedAtPositiveLimit, CustomBearingSettings.load(stoppedAtPositiveLimit.withDrive(defaults).save())
                .withDrive(wideDrive));
    }

    @Test
    void motorApproachesSignedLimitsWithoutTakingTheShortcutAcrossTheSeam() {
        var drive = new CustomBearingSettings.Drive(-175, 165, 30);
        assertEquals(-156.0, drive.advance(-165, 180, drive.rpm() * 6));
        assertEquals(156.0, drive.advance(165, -180, drive.rpm() * 6));
        assertEquals(-175.0, drive.advance(-171, -180, drive.rpm() * 6));
        assertEquals(15.0, drive.advance(15, 90, 0));
        assertEquals(-175.0, CustomBearingSettings.Drive.DEFAULT.advance(179, -175, 180));
    }

    private static void assertRotation(Quaterniondc expected, Quaterniondc actual) {
        for (var basis : new Vec3[]{new Vec3(1, 0, 0), new Vec3(0, 1, 0), new Vec3(0, 0, 1)}) {
            assertVector(CustomBearingSettings.rotate(basis, expected), CustomBearingSettings.rotate(basis, actual));
        }
    }

    private static void assertVector(Vec3 expected, Vec3 actual) {
        assertEquals(expected.x, actual.x, 1e-9);
        assertEquals(expected.y, actual.y, 1e-9);
        assertEquals(expected.z, actual.z, 1e-9);
    }
}

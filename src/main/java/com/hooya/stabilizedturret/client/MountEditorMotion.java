package com.hooya.stabilizedturret.client;

/** Quantize the entire displacement since mouse-down, never each mouse event separately. */
final class MountEditorMotion {
    private MountEditorMotion() {}

    static int offset(double pixels, boolean fine) {
        return snap(pixels * 10, fine ? 1 : 10);
    }

    static int angle(double degrees, boolean fine) {
        return snap(degrees * 10, fine ? 10 : 50);
    }

    private static int snap(double value, int step) {
        return (int) Math.copySign(Math.round(Math.abs(value) / step) * step, value);
    }
}

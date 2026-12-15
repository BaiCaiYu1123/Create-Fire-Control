package com.hooya.stabilizedturret.client.renderer;

import com.hooya.stabilizedturret.content.loader.MzAmmo;
import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Vector3f;

/** Regression check against stretching shorter MW models along the rack. */
public final class MzRoundModelChecks {
    public static void check() {
        checkVariant(false);
        checkVariant(true);
    }

    private static void checkVariant(boolean updated) {
        for (var ammo : MzAmmo.TYPES) {
            if (ammo == MzAmmo.STANDARD) continue; // Original GeckoLib geometry.
            PoseStack pose = new PoseStack();
            MzLoaderRenderer.fitRound(pose, ammo, updated);
            var matrix = pose.last().pose();
            var x = matrix.transformDirection(new Vector3f(1, 0, 0));
            var y = matrix.transformDirection(new Vector3f(0, 1, 0));
            var z = matrix.transformDirection(new Vector3f(0, 0, -1));
            if (z.y <= 0 || Math.abs(x.length() - z.length()) > 1e-5
                    || Math.abs(y.length() - z.length()) > 1e-5) {
                throw new AssertionError("Distorted or reversed MZ model " + ammo);
            }
        }
    }
}

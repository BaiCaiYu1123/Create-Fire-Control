// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.geometry;

import net.minecraft.world.phys.Vec3;

import java.util.List;

/** A surface plane in block units, with the area of its most stable triangle. */
public record SurfacePlane(List<Vec3> corners, Vec3 normal, double area) {
    public static final double PIXEL_ROUNDING = 2.0 / (16 * Polyhedron.PIXEL_SCALE);

    public static SurfacePlane of(List<Vec3> corners) {
        return of(corners,null);
    }

    public static SurfacePlane of(List<Vec3> corners, Vec3 suppliedNormal) {
        var origin = corners.getFirst();
        var best = Vec3.ZERO;
        for (int i=1; i+1<corners.size(); i++) {
            var cross = corners.get(i).subtract(origin).cross(corners.get(i+1).subtract(origin));
            if (cross.lengthSqr()>best.lengthSqr()) best=cross;
        }
        double area = best.length();
        var normal = suppliedNormal!=null ? suppliedNormal : area>0 ? best.scale(1/area) : Vec3.ZERO;
        return new SurfacePlane(corners,normal,area);
    }

    public boolean coplanar(SurfacePlane other, double tolerance) {
        return coplanar(other, tolerance, 1-1e-4);
    }

    public boolean coplanar(SurfacePlane other, double tolerance, double minNormalCosine) {
        if (area==0 || other.area==0 || normal.dot(other.normal)<minNormalCosine) return false;
        // A narrow triangle can have an unstable normal after its points are snapped to the pixel lattice.
        var reference = area>=other.area ? this : other;
        var candidate = area>=other.area ? other : this;
        var origin = reference.corners.getFirst();
        for (var point : candidate.corners) {
            if (Math.abs(reference.normal.dot(point.subtract(origin)))>tolerance) return false;
        }
        return true;
    }
}

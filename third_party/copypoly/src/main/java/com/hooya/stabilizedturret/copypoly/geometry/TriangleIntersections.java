// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.geometry;

import java.math.BigInteger;
import java.util.List;
import java.util.function.LongBinaryOperator;

import static com.hooya.stabilizedturret.copypoly.geometry.Polyhedron.*;

/** Triangle intersection on the integer lattice, including coplanar contact. */
final class TriangleIntersections {
    static final class Face {
        final Triangle triangle;
        final Point[] corners;
        final int[] min = new int[3], max = new int[3];
        final Plane plane;
        final int drop, winding;

        Face(List<Point> points, Triangle triangle) {
            this(points, triangle, trianglePlane(points.get(triangle.a()),points.get(triangle.b()),points.get(triangle.c())));
        }

        Face(List<Point> points, Triangle triangle, Plane plane) {
            this.triangle = triangle;
            this.plane = plane;
            corners = new Point[]{points.get(triangle.a()),points.get(triangle.b()),points.get(triangle.c())};
            for (int i = 0; i < 3; i++) {
                int a = corners[0].tick(i), b = corners[1].tick(i), c = corners[2].tick(i);
                min[i] = Math.min(a,Math.min(b,c));
                max[i] = Math.max(a,Math.max(b,c));
            }
            drop = dominant(plane);
            winding = Long.signum(turn(corners[0],corners[1],corners[2],drop));
        }

        private boolean corner(Point p) {
            return p.equals(corners[0]) || p.equals(corners[1]) || p.equals(corners[2]);
        }

        private long edgeSide(int edge, Point p) {
            return winding*turn(corners[edge],corners[(edge+1)%3],p,drop);
        }

        private boolean containsInPlane(Point p) {
            return edgeSide(0,p)>=0 && edgeSide(1,p)>=0 && edgeSide(2,p)>=0;
        }

        private boolean containsIntersection(Point a, Point b, LongBinaryOperator interpolate) {
            for (int i = 0; i < 3; i++) {
                long first = edgeSide(i,a), second = edgeSide(i,b);
                if (first>=0 && second>=0) continue;
                if (first<=0 && second<=0 || interpolate.applyAsLong(first,second)<0) return false;
            }
            return true;
        }
    }

    static boolean crosses(Face first, Face second) {
        for (int i = 0; i < 3; i++)
            if (first.max[i] < second.min[i] || second.max[i] < first.min[i]) return false;
        if (first.triangle.uses(second.triangle.a()) && first.triangle.uses(second.triangle.b())
                && first.triangle.uses(second.triangle.c())) return true;
        return edgesCross(first,second) || edgesCross(second,first);
    }

    private static boolean edgesCross(Face source, Face target) {
        int[] side = new int[3];
        for (int i = 0; i < 3; i++) side[i] = target.plane.side(source.corners[i]);
        if (side[0]==side[1] && side[1]==side[2] && side[0]!=0) return false;
        int[] ids = source.triangle.indices();
        for (int i = 0; i < 3; i++) {
            int j = (i+1)%3;
            var a = source.corners[i];
            var b = source.corners[j];
            if (side[i]==0 && side[j]==0) {
                if (target.corner(a) && target.corner(b)) {
                    // A common geometric edge must also be stitched by vertex ID.
                    if (!target.triangle.uses(ids[i]) || !target.triangle.uses(ids[j])) return true;
                } else if (coplanarOverlap(a,b,target)) return true;
            } else if (side[i]==0) {
                if (!target.corner(a) && target.containsInPlane(a)) return true;
            } else if (side[j]==0) {
                if (!target.corner(b) && target.containsInPlane(b)) return true;
            } else if (side[i]!=side[j] && crossesPlane(a,b,target)) return true;
        }
        return false;
    }

    private static boolean crossesPlane(Point a, Point b, Face face) {
        // Evaluate each projected edge equation at the rational intersection.
        // The common denominator is positive, so only the numerator's sign matters.
        try {
            long wa = Math.absExact(face.plane.sideValueLong(b));
            long wb = Math.absExact(face.plane.sideValueLong(a));
            return face.containsIntersection(a,b,(u,v) -> Math.addExact(Math.multiplyExact(wa,u),Math.multiplyExact(wb,v)));
        } catch (ArithmeticException overflow) {
            BigInteger wa = face.plane.sideValue(b.tx(),b.ty(),b.tz()).abs();
            BigInteger wb = face.plane.sideValue(a.tx(),a.ty(),a.tz()).abs();
            return face.containsIntersection(a,b,(u,v) -> wa.multiply(BigInteger.valueOf(u))
                .add(wb.multiply(BigInteger.valueOf(v))).signum());
        }
    }

    private static boolean coplanarOverlap(Point a, Point b, Face face) {
        if (!face.corner(a) && face.containsInPlane(a) || !face.corner(b) && face.containsInPlane(b)) return true;
        for (int i = 0; i < 3; i++) {
            var c = face.corners[i];
            var d = face.corners[(i+1)%3];
            long tc = turn(a,b,c,face.drop), td = turn(a,b,d,face.drop);
            if (tc==0 && !c.equals(a) && !c.equals(b) && between(a,b,c,face.drop)) return true;
            if (opposite(tc,td) && opposite(turn(c,d,a,face.drop),turn(c,d,b,face.drop))) return true;
        }
        return false;
    }

    private static boolean opposite(long a, long b) {
        return a<0 && b>0 || a>0 && b<0;
    }

    private static boolean between(Point a, Point b, Point p, int drop) {
        for (int axis : new int[]{(drop+1)%3,(drop+2)%3})
            if (p.tick(axis)<Math.min(a.tick(axis),b.tick(axis)) || p.tick(axis)>Math.max(a.tick(axis),b.tick(axis))) return false;
        return true;
    }

    static long turn(Point a, Point b, Point c, int drop) {
        int u = (drop+1)%3, v = (drop+2)%3;
        long bu = b.tick(u)-a.tick(u), bv = b.tick(v)-a.tick(v);
        long cu = c.tick(u)-a.tick(u), cv = c.tick(v)-a.tick(v);
        return bu*cv-bv*cu;
    }

    private TriangleIntersections() {}
}

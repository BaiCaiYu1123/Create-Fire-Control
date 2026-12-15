package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.geometry.MeshOpenings;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Clips on the vertex lattice, retaining fractions until a cell's vertices are written. */
final class ArmorGroupGridClip {
    static final int BLOCK_TICKS = 16 * Polyhedron.PIXEL_SCALE;

    record Corner(BigInteger tx, BigInteger ty, BigInteger tz, BigInteger denominator)
            implements MeshOpenings.Position, Comparable<Corner> {
        Corner(Polyhedron.Point point) {
            this(BigInteger.valueOf(point.tx()), BigInteger.valueOf(point.ty()),
                BigInteger.valueOf(point.tz()), BigInteger.ONE);
        }

        private BigInteger numerator(int axis) {
            return switch (axis) {
                case 0 -> tx;
                case 1 -> ty;
                default -> tz;
            };
        }

        BigInteger distance(int axis, int plane) {
            return numerator(axis).subtract(denominator.multiply(BigInteger.valueOf(plane)));
        }

        private double pixel(int axis) {
            return numerator(axis).doubleValue() / denominator.doubleValue() / Polyhedron.PIXEL_SCALE;
        }

        @Override public double x() { return pixel(0); }
        @Override public double y() { return pixel(1); }
        @Override public double z() { return pixel(2); }

        @Override public int compareTo(Corner other) {
            for (int axis=0; axis<3; axis++) {
                int comparison = delta(other,this,axis).signum();
                if (comparison!=0) return comparison;
            }
            return 0;
        }

        Vec3 position() { return new Vec3(x(), y(), z()); }

        Polyhedron.Point inCell(BlockPos offset) {
            return ShapeBounds.BLOCK.pointTicks(round(tx)-plane(offset,0), round(ty)-plane(offset,1),
                round(tz)-plane(offset,2));
        }

        private int round(BigInteger numerator) {
            if (denominator.equals(BigInteger.ONE)) return numerator.intValueExact();
            // Group coordinates are nonnegative. An exact half tick goes toward the larger coordinate.
            return numerator.shiftLeft(1).add(denominator).divide(denominator.shiftLeft(1)).intValueExact();
        }
    }

    static int plane(BlockPos offset, int axis) {
        return (axis == 0 ? offset.getX() : axis == 1 ? offset.getY() : offset.getZ()) * BLOCK_TICKS;
    }

    static List<Corner> clipCell(List<Corner> polygon, BlockPos offset) {
        for (int axis=0; axis<3 && polygon.size()>=3; axis++) {
            int low = plane(offset,axis);
            polygon = clipPlane(polygon,axis,low,true);
            polygon = clipPlane(polygon,axis,low+BLOCK_TICKS,false);
        }
        return polygon.size()<3 ? List.of() : polygon;
    }

    static List<Corner> clipPlane(List<Corner> polygon, int axis, int plane, boolean lower) {
        return clip(polygon, point -> point.distance(axis,plane), lower);
    }

    static List<Corner> clip(List<Corner> polygon, Function<Corner,BigInteger> distance, boolean positive) {
        if (polygon.isEmpty()) return polygon;
        var result = new ArrayList<Corner>();
        var previous = polygon.getLast();
        var before = distance.apply(previous);
        for (var next : polygon) {
            var after = distance.apply(next);
            if (before.signum()*after.signum()<0) result.add(intersection(previous,next,before,after));
            if (positive ? after.signum()>=0 : after.signum()<=0) result.add(next);
            previous = next;
            before = after;
        }
        return result;
    }

    static Corner intersection(Corner first, Corner second, BigInteger firstDistance, BigInteger secondDistance) {
        // Each signed distance is a numerator with its corner's denominator. Both distances have opposite signs.
        var a = secondDistance.abs();
        var b = firstDistance.abs();
        var x = first.tx.multiply(a).add(second.tx.multiply(b));
        var y = first.ty.multiply(a).add(second.ty.multiply(b));
        var z = first.tz.multiply(a).add(second.tz.multiply(b));
        var weight = first.denominator.multiply(a).add(second.denominator.multiply(b));
        var divisor = weight.gcd(x).gcd(y).gcd(z);
        return new Corner(x.divide(divisor), y.divide(divisor), z.divide(divisor), weight.divide(divisor));
    }

    static BigInteger edgeSide(Corner a, Corner b, Corner p, int axis) {
        int u = (axis+1)%3, v = (axis+2)%3;
        return delta(a,b,u).multiply(delta(a,p,v)).subtract(delta(a,b,v).multiply(delta(a,p,u)));
    }

    private static BigInteger delta(Corner start, Corner end, int axis) {
        return end.numerator(axis).multiply(start.denominator).subtract(start.numerator(axis).multiply(end.denominator));
    }

    static int winding(List<Corner> polygon, int axis) {
        for (int i=1; i+1<polygon.size(); i++) {
            int side = edgeSide(polygon.getFirst(),polygon.get(i),polygon.get(i+1),axis).signum();
            if (side!=0) return side;
        }
        return 0;
    }

    private ArmorGroupGridClip() {}
}

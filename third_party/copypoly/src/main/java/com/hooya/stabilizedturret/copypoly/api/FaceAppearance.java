// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.api;

import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;

/** A block texture and three UV coordinates in the texture's 0–16 coordinate space. */
public record FaceAppearance(ResourceLocation material, Uv first, Uv second, Uv third) {
    public static final int MAX_MATERIAL_LENGTH = 128;

    public FaceAppearance {
        if (material != null && material.toString().length() > MAX_MATERIAL_LENGTH)
            throw new IllegalArgumentException("face_material");
        if (first==null || second==null || third==null)
            throw new IllegalArgumentException("face_uv");
    }

    public record Uv(double u, double v) {
        public Uv {
            if (!Double.isFinite(u) || !Double.isFinite(v) || u < 0 || u > 16 || v < 0 || v > 16)
                throw new IllegalArgumentException("face_uv");
            u = Math.round(u * 1000) / 1000.0;
            v = Math.round(v * 1000) / 1000.0;
        }

        static Uv clamped(double u, double v) {
            return new Uv(Math.clamp(u, 0, 16), Math.clamp(v, 0, 16));
        }
    }

    /** Canonical vertex order lets winding changes retain the UV at each vertex. */
    public static Polyhedron.Triangle key(Polyhedron.Triangle face) {
        int[] ids = face.indices();
        Arrays.sort(ids);
        return new Polyhedron.Triangle(ids[0], ids[1], ids[2]);
    }

    public Uv at(Polyhedron.Triangle key, int vertex) {
        if (vertex == key.a()) return first;
        if (vertex == key.b()) return second;
        if (vertex == key.c()) return third;
        throw new IllegalArgumentException("face_uv");
    }

    public FaceAppearance map(UnaryOperator<Uv> transform) {
        return new FaceAppearance(material, transform.apply(first), transform.apply(second), transform.apply(third));
    }

    public FaceAppearance withMaterial(ResourceLocation block) {
        return new FaceAppearance(block, first, second, third);
    }

    // A cut point can round by half a 0.001-pixel tick on each axis. A full tick
    // away is already a distinct sheet, even if both faces have the same winding.
    static final double PLANE_EPS=Math.sqrt(3)/32000 + 1e-9;

    public record Surface(Vec3 a, Vec3 b, Vec3 c, FaceAppearance appearance) {
        public Vec3 normal() { return unit(b.subtract(a).cross(c.subtract(a))); }

        List<Vec3> corners() { return List.of(a,b,c); }

        public boolean intersects(AABB bounds) {
            return bounds.intersects(Math.min(a.x,Math.min(b.x,c.x)),Math.min(a.y,Math.min(b.y,c.y)),
                Math.min(a.z,Math.min(b.z,c.z)),Math.max(a.x,Math.max(b.x,c.x)),Math.max(a.y,Math.max(b.y,c.y)),
                Math.max(a.z,Math.max(b.z,c.z)));
        }

        List<Vec3> clipTo(List<Vec3> polygon, Vec3 targetNormal) {
            var normal=normal();
            if (Math.abs(targetNormal.dot(normal))<.999) return List.of();
            var corners=corners();
            for (int edge=0;edge<3;edge++) {
                var start=corners.get(edge);
                var inward=normal.cross(corners.get((edge+1)%3).subtract(start));
                polygon=split(polygon,start,inward).inside;
                if (polygon.size()<3) return List.of();
            }
            return onPaintPlane(polygon,normal) ? polygon : List.of();
        }

        private boolean onPaintPlane(List<Vec3> polygon, Vec3 normal) {
            return area(polygon)>1e-16 && polygon.stream().allMatch(p -> Math.abs(p.subtract(a).dot(normal))<=PLANE_EPS);
        }

        public Uv uv(Vec3 point) {
            return uv(point,false);
        }

        public Uv projectedUv(Vec3 point) {
            return uv(point,true);
        }

        Uv uv(Vec3 point, boolean extend) {
            var uv=coordinates(point,extend);
            return uv==null?null:Uv.clamped(uv.u,uv.v);
        }

        private Coordinates coordinates(Vec3 point, boolean extend) {
            var ab = b.subtract(a);
            var ac = c.subtract(a);
            var p = point.subtract(a);
            var normal=ab.cross(ac);
            double det=normal.lengthSqr();
            // Material tiles can be much smaller than their supporting mesh triangle.
            if (!(det>0)) return null;
            double y=p.cross(ac).dot(normal)/det;
            double z=ab.cross(p).dot(normal)/det;
            double x = 1 - y - z;
            // Clipping the graph to a cell rounds positions to the same 0.001-pixel lattice.
            if (!extend && (p.subtract(ab.scale(y)).subtract(ac.scale(z)).lengthSqr() > PLANE_EPS*PLANE_EPS
                    || x < -1e-3 || y < -1e-3 || z < -1e-3)) return null;
            var style = appearance;
            return new Coordinates(x * style.first.u + y * style.second.u + z * style.third.u,
                    x * style.first.v + y * style.second.v + z * style.third.v);
        }

        public FaceAppearance sample(Vec3 first, Vec3 second, Vec3 third, Vec3 normal) {
            if (Math.abs(normal.dot(normal())) < .999) return null;
            var aUv = uv(first);
            var bUv = uv(second);
            var cUv = uv(third);
            return aUv == null || bUv == null || cUv == null ? null : new FaceAppearance(appearance.material, aUv, bUv, cUv);
        }

        private List<Vec3> overlap(List<Vec3> polygon) {
            var normal=normal();
            if (normal.lengthSqr()==0 || polygon.stream().anyMatch(p -> Math.abs(p.subtract(a).dot(normal))>PLANE_EPS))
                return List.of();
            var corners=corners();
            for (int edge=0;edge<3;edge++) {
                var start=corners.get(edge);
                var inward=normal.cross(corners.get((edge+1)%3).subtract(start));
                polygon=clip(polygon,start,inward);
                if (polygon.size()<3) return List.of();
            }
            return polygon;
        }

        boolean overlaps(Vec3 first,Vec3 second,Vec3 third) {
            return area(overlap(List.of(first,second,third)))>AREA_EPS;
        }

        boolean sameMapping(Surface other) {
            if (Math.abs(normal().dot(other.normal()))<.99999
                    || other.corners().stream().anyMatch(p -> Math.abs(p.subtract(a).dot(normal()))>PLANE_EPS)) return false;
            return agreesWith(other,corners()) && agreesWith(other,other.corners());
        }

        private boolean agreesWith(Surface other,List<Vec3> points) {
            if (!Objects.equals(appearance.material,other.appearance.material)) return false;
            for (var point : points) {
                var first=coordinates(point,true);
                var second=other.coordinates(point,true);
                // UVs are saved to 0.001 pixels. Compare before clamping to catch seams at the texture edge.
                if (first==null || second==null || Math.abs(first.u-second.u)>.0011
                        || Math.abs(first.v-second.v)>.0011) return false;
            }
            return true;
        }

        private void subtractFrom(List<Vec3> polygon,List<List<Vec3>> remainder) {
            if (area(overlap(polygon))<=AREA_EPS) {
                remainder.add(polygon);
                return;
            }
            var corners=corners();
            var normal=normal();
            for (int edge=0;edge<3 && polygon.size()>=3;edge++) {
                var start=corners.get(edge);
                var inward=normal.cross(corners.get((edge+1)%3).subtract(start));
                var outside=clip(polygon,start,inward.scale(-1));
                if (area(outside)>AREA_EPS) remainder.add(outside);
                polygon=clip(polygon,start,inward);
            }
        }
    }

    private record Coordinates(double u,double v) {}
    private static final double AREA_EPS=1e-11;

    private static Vec3 unit(Vec3 vector) {
        double length=vector.length();
        return length==0?Vec3.ZERO:vector.scale(1/length);
    }

    private static List<Vec3> clip(List<Vec3> polygon,Vec3 start,Vec3 inward) {
        var clipped=new ArrayList<Vec3>();
        var previous=polygon.getLast();
        double p=previous.subtract(start).dot(inward);
        for (var next : polygon) {
            double n=next.subtract(start).dot(inward);
            if (p*n<0) clipped.add(previous.lerp(next,p/(p-n)));
            if (n>=0) clipped.add(next);
            previous=next;
            p=n;
        }
        return clipped;
    }

    private static double area(List<Vec3> polygon) {
        double area=0;
        for (int i=1;i+1<polygon.size();i++) {
            var origin=polygon.getFirst();
            area+=polygon.get(i).subtract(origin).cross(polygon.get(i+1).subtract(origin)).length()/2;
        }
        return area;
    }

    public record Fragment(List<Vec3> vertices, Surface paint) {}

    static AABB paintBounds(List<Vec3> polygon) {
        var first=polygon.getFirst();
        double minX=first.x,minY=first.y,minZ=first.z,maxX=first.x,maxY=first.y,maxZ=first.z;
        for (var point : polygon) {
            minX=Math.min(minX,point.x); minY=Math.min(minY,point.y); minZ=Math.min(minZ,point.z);
            maxX=Math.max(maxX,point.x); maxY=Math.max(maxY,point.y); maxZ=Math.max(maxZ,point.z);
        }
        return new AABB(minX,minY,minZ,maxX,maxY,maxZ).inflate(1e-4);
    }

    private record Unpainted(List<Vec3> vertices,AABB bounds) {
        Unpainted(List<Vec3> vertices) { this(vertices,paintBounds(vertices)); }
    }

    /**
     * Cover the original polygon with material fragments. A split puts the same
     * intersection into both halves, and the unpainted remainder is kept.
     */
    public static List<Fragment> partition(List<Vec3> polygon, Vec3 normal, List<Surface> styles) {
        if (styles.isEmpty()) return List.of(new Fragment(polygon,null));
        var bounds=paintBounds(polygon);
        var result=new ArrayList<Fragment>();
        List<Unpainted> remaining=List.of(new Unpainted(polygon,bounds));
        for (var paint : styles.reversed()) {
            if (!paint.intersects(bounds)) continue;
            var paintNormal=paint.normal();
            if (Math.abs(normal.dot(paintNormal))<.999) continue;
            var corners=paint.corners();
            var next=new ArrayList<Unpainted>();
            for (var piece : remaining) {
                if (!paint.intersects(piece.bounds)) {
                    next.add(piece);
                    continue;
                }
                List<Vec3> inside=piece.vertices;
                var outside=new ArrayList<List<Vec3>>();
                for (int i=0; i<3 && inside.size()>=3; i++) {
                    var start=corners.get(i);
                    var inward=paintNormal.cross(corners.get((i+1)%3).subtract(start));
                    var clipped=split(inside,start,inward);
                    if (clipped.outside.size()>=3) outside.add(clipped.outside);
                    inside=clipped.inside;
                }
                if (!paint.onPaintPlane(inside,paintNormal)) {
                    next.add(piece);
                } else {
                    result.add(new Fragment(inside,paint));
                    for (var outer : outside) next.add(new Unpainted(outer));
                }
            }
            remaining=next;
            if (remaining.isEmpty()) break;
        }
        for (var piece : remaining) result.add(new Fragment(piece.vertices,null));
        return result;
    }

    private record Halves(List<Vec3> inside, List<Vec3> outside) {}

    private static Halves split(List<Vec3> polygon, Vec3 start, Vec3 inward) {
        var inside=new ArrayList<Vec3>();
        var outside=new ArrayList<Vec3>();
        var previous=polygon.getLast();
        double before=boundaryDistance(previous,start,inward);
        for (var point : polygon) {
            double after=boundaryDistance(point,start,inward);
            if (before<0 && after>0 || before>0 && after<0) {
                var shared=before<0 ? previous.lerp(point,-before/(after-before))
                    : point.lerp(previous,-after/(before-after));
                inside.add(shared);
                outside.add(shared);
            }
            if (after>=0) inside.add(point);
            if (after<=0) outside.add(point);
            previous=point;
            before=after;
        }
        // A polygon lying on the clipping line belongs to the inside only.
        return new Halves(inside, inside.size()==polygon.size() && inside.equals(outside) ? List.of() : outside);
    }

    private static double boundaryDistance(Vec3 point, Vec3 start, Vec3 inward) {
        double distance=point.subtract(start).dot(inward);
        return Math.abs(distance)<1e-12*inward.length() ? 0 : distance;
    }

    public static FaceAppearance sample(List<Surface> source, Vec3 first, Vec3 second, Vec3 third) {
        var normal = unit(second.subtract(first).cross(third.subtract(first)));
        for (var face : source) {
            var result = face.sample(first, second, third, normal);
            if (result != null) return result;
        }
        return sampleContinuous(source,first,second,third);
    }

    /** Require full coverage with one material and UV mapping, even across different triangulations. */
    static FaceAppearance sampleContinuous(List<Surface> source,Vec3 first,Vec3 second,Vec3 third) {
        var triangle=List.of(first,second,third);
        if (area(triangle)<=AREA_EPS) return null;
        var overlaps=source.stream().filter(face -> area(face.overlap(triangle))>AREA_EPS).toList();
        if (overlaps.isEmpty()) return null;
        var a=cornerUv(overlaps,first);var b=cornerUv(overlaps,second);var c=cornerUv(overlaps,third);
        if (a==null || b==null || c==null) return null;
        var style=new FaceAppearance(overlaps.getFirst().appearance.material,a,b,c);
        var target=new Surface(first,second,third,style);
        List<List<Vec3>> remaining=List.of(triangle);
        for (var face : overlaps) {
            if (!target.agreesWith(face,face.overlap(triangle))) return null;
            if (remaining.isEmpty()) continue;
            var next=new ArrayList<List<Vec3>>();
            for (var polygon : remaining) face.subtractFrom(polygon,next);
            remaining=next;
        }
        return remaining.isEmpty()?style:null;
    }

    private static Uv cornerUv(List<Surface> source,Vec3 point) {
        for (var face : source) {
            var uv=face.uv(point);
            if (uv!=null) return uv;
        }
        return null;
    }
}

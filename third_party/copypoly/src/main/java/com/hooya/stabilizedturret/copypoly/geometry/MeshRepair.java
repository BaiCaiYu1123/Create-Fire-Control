// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.geometry;

import java.util.*;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import static com.hooya.stabilizedturret.copypoly.geometry.Polyhedron.*;

/** Repairs connectivity using the exact existing coordinates. Never caps an opening or moves a point. */
public final class MeshRepair {
    private MeshRepair() {}
    private record V(double x,double y,double z) {
        V add(V p){return new V(x+p.x,y+p.y,z+p.z);}
        V sub(V p){return new V(x-p.x,y-p.y,z-p.z);}
        V mul(double n){return new V(x*n,y*n,z*n);}
        double dot(V p){return x*p.x+y*p.y+z*p.z;}
        V cross(V p){return new V(y*p.z-z*p.y,z*p.x-x*p.z,x*p.y-y*p.x);}
    }
    private static V v(Point p){return new V(p.x(),p.y(),p.z());}
    private static List<Integer> key(Triangle t){return Arrays.stream(t.indices()).sorted().boxed().toList();}
    private static Plane plane(List<Point> points,Triangle t){
        var p=Polyhedron.trianglePlane(points.get(t.a()),points.get(t.b()),points.get(t.c()));
        return p.x()<0||p.x()==0&&p.y()<0||p.x()==0&&p.y()==0&&p.z()<0
            ?p.reversed():p;
    }
    private static boolean drawable(List<Point> points,Triangle t){
        if(t.a()==t.b()||t.b()==t.c()||t.a()==t.c())return false;
        try{plane(points,t);return true;}catch(IllegalArgumentException collapsed){return false;}
    }
    public static List<Triangle> repair(List<Point> points,List<Triangle> source) {
        var ids=new LinkedHashMap<Point,Integer>();int[] weld=new int[points.size()];
        for(int i=0;i<points.size();i++){int first=i;weld[i]=ids.computeIfAbsent(points.get(i),p->first);}
        var groups=new LinkedHashMap<List<Integer>,List<Triangle>>();
        for(var t:source){
            var next=new Triangle(weld[t.a()],weld[t.b()],weld[t.c()]);
            if(drawable(points,next))groups.computeIfAbsent(key(next),k->new ArrayList<>()).add(next);
        }
        var unique=groups.values().stream().map(List::getFirst).toList();
        try {
            return repairSurface(points,unique);
        } catch (IllegalArgumentException unfinished) {
            // A closed shell may have coincident internal faces left over from joining cells.
        }
        var cleaned=new ArrayList<Triangle>();
        for(var group:groups.values()){
            var t=group.getFirst();
            boolean opposite=group.stream().anyMatch(other->!sameDirection(t,other));
            // Opposing coincident faces between two occupied cells are internal to their union.
            if(opposite&&internal(points,unique,t))continue;
            cleaned.add(t);
        }
        if(cleaned.size()==unique.size())throw new IllegalArgumentException("mesh");
        return repairSurface(points,cleaned);
    }

    private static List<Triangle> repairSurface(List<Point> points,List<Triangle> source) {
        var used=new TreeSet<Integer>();
        for(var face:source)for(int id:face.indices())used.add(id);
        try {
            return closeSurface(points,source,used);
        } catch (IllegalArgumentException unfinished) {
            var merged=planarUnion(points,source);
            if(merged.equals(source))throw unfinished;
            return closeSurface(points,merged,used);
        }
    }

    private static List<Triangle> closeSurface(List<Point> points,List<Triangle> source,Set<Integer> used) {
        var split=new LinkedHashMap<List<Integer>,Triangle>();
        for(var t:source){
            var ring=new ArrayList<Integer>();int[] corners=t.indices();
            for(int edge=0;edge<3;edge++){
                int a=corners[edge],b=corners[(edge+1)%3];
                var along=new TreeMap<Long,Integer>();along.put(0L,a);
                for(int id:used){long distance=along(points.get(a),points.get(b),points.get(id));
                    if(id!=a&&id!=b&&distance>0)along.put(distance,id);}
                ring.addAll(along.values());
            }
            var faces=ring.size()==3?List.of(t):Polyhedron.triangulatePolygon(points,ring);
            for(var face:faces)split.putIfAbsent(key(face),face);
        }
        var result=new ArrayList<>(split.values());
        // Retain existing controls inside a flat patch, so later vertex edits still deform that patch.
        var active=new HashSet<Integer>();for(var t:result)for(int id:t.indices())active.add(id);
        for(int id:used)if(!active.contains(id))for(int i=0;i<result.size();i++){
            var t=result.get(i);
            if(strictlyInside(points,t,points.get(id))){
                result.set(i,new Triangle(t.a(),t.b(),id));result.add(new Triangle(t.b(),t.c(),id));
                result.add(new Triangle(t.c(),t.a(),id));active.add(id);break;
            }
        }
        // This also preserves the orientation of nested cavity shells.
        var oriented=MeshGeometry.orient(points,result);
        MeshGeometry.validate(points,oriented);
        return oriented;
    }
    private record UV(long u,long v) {}
    private static UV project(Point p,int drop){return drop==0?new UV(p.ty(),p.tz()):drop==1?new UV(p.tx(),p.tz()):new UV(p.tx(),p.ty());}
    /** Union coplanar coverage, preserving holes and rejecting boundaries requiring new coordinates. */
    private static ArrayList<Triangle> planarUnion(List<Point> points,List<Triangle> source){
        var patches=new LinkedHashMap<Plane,List<Triangle>>();
        for(var t:source)patches.computeIfAbsent(plane(points,t),p->new ArrayList<>()).add(t);
        var output=new ArrayList<Triangle>();
        for(var entry:patches.entrySet()){
            var patch=entry.getValue();if(patch.size()==1){output.addAll(patch);continue;}
            int drop=Polyhedron.dominant(entry.getKey());var ids=new HashMap<UV,Integer>();var area=new Area();
            boolean overlap=false;
            for(var t:patch){
                for(int id:t.indices())ids.putIfAbsent(project(points.get(id),drop),id);
                var triangleArea=triangleArea(points,t,drop);
                if(!overlap){
                    var intersection=new Area(triangleArea);
                    intersection.intersect(area);
                    overlap=!intersection.isEmpty();
                }
                area.add(triangleArea);
            }
            if(!overlap){output.addAll(patch);continue;}
            var loops=new ArrayList<List<Integer>>();var ring=new ArrayList<Integer>();boolean exact=true;
            var coordinates=new double[6];
            for(var iterator=area.getPathIterator(null);!iterator.isDone();iterator.next()){
                int kind=iterator.currentSegment(coordinates);
                if(kind==PathIterator.SEG_CLOSE){if(ring.size()>=3)loops.add(List.copyOf(ring));ring.clear();continue;}
                if(kind!=PathIterator.SEG_MOVETO&&kind!=PathIterator.SEG_LINETO){exact=false;break;}
                long u=Math.round(coordinates[0]),v=Math.round(coordinates[1]);
                Integer id=ids.get(new UV(u,v));
                if(id==null||Math.abs(coordinates[0]-u)>1e-7||Math.abs(coordinates[1]-v)>1e-7){exact=false;break;}
                if(kind==PathIterator.SEG_MOVETO)ring.clear();
                if(ring.isEmpty()||ring.getLast()!=id)ring.add(id);
            }
            if(!exact||loops.isEmpty()){output.addAll(patch);continue;}
            var faces=MeshOpenings.triangulateLoops(points,loops);
            // Do not accept a partial triangulation or an altered outline.
            var check=new Area();
            for(var t:faces)check.add(triangleArea(points,t,drop));
            check.exclusiveOr(area);
            if(check.isEmpty())output.addAll(faces);else output.addAll(patch);
        }
        return output;
    }
    private static Area triangleArea(List<Point> points,Triangle triangle,int drop){
        var a=project(points.get(triangle.a()),drop);
        var b=project(points.get(triangle.b()),drop);
        var c=project(points.get(triangle.c()),drop);
        var path=new Path2D.Double();
        path.moveTo(a.u,a.v);path.lineTo(b.u,b.v);path.lineTo(c.u,c.v);path.closePath();
        return new Area(path);
    }
    private static boolean strictlyInside(List<Point> points,Triangle t,Point point){
        if(plane(points,t).side(point)!=0)return false;
        V a=v(points.get(t.a())),b=v(points.get(t.b())),c=v(points.get(t.c())),p=v(point);
        V n=b.sub(a).cross(c.sub(a));
        return b.sub(a).cross(p.sub(a)).dot(n)>1e-12&&c.sub(b).cross(p.sub(b)).dot(n)>1e-12
            &&a.sub(c).cross(p.sub(c)).dot(n)>1e-12;
    }
    private static boolean sameDirection(Triangle a,Triangle b){
        int[] x=a.indices(),y=b.indices();
        for(int i=0;i<3;i++)if(y[i]==x[0])return y[(i+1)%3]==x[1];
        return false;
    }
    /** Positive squared-distance parameter for a point strictly inside an edge, or -1. */
    private static long along(Point a,Point b,Point p){
        long x=b.tx()-a.tx(),y=b.ty()-a.ty(),z=b.tz()-a.tz();
        long u=p.tx()-a.tx(),v=p.ty()-a.ty(),w=p.tz()-a.tz();
        if(y*w-z*v!=0||z*u-x*w!=0||x*v-y*u!=0)return -1;
        long dot=x*u+y*v+z*w,length=x*x+y*y+z*z;
        return dot>0&&dot<length?dot:-1;
    }
    private static boolean internal(List<Point> points,List<Triangle> faces,Triangle triangle){
        V a=v(points.get(triangle.a())),b=v(points.get(triangle.b())),c=v(points.get(triangle.c()));
        V n=b.sub(a).cross(c.sub(a));n=n.mul(.0001/Math.sqrt(n.dot(n)));
        V center=a.add(b).add(c).mul(1.0/3);Plane ignored=plane(points,triangle);
        return inside(points,faces,center.add(n),ignored)&&inside(points,faces,center.sub(n),ignored);
    }
    private static boolean inside(List<Point> points,List<Triangle> faces,V origin,Plane ignored){
        int votes=0;
        for(V direction:List.of(new V(1,.371,.529),new V(.233,1,.617),new V(.417,.329,1))){
            var hits=new TreeSet<Double>();
            for(var face:faces){
                if(plane(points,face).equals(ignored))continue;
                V a=v(points.get(face.a())),e1=v(points.get(face.b())).sub(a),e2=v(points.get(face.c())).sub(a);
                V p=direction.cross(e2);double det=e1.dot(p);if(Math.abs(det)<1e-12)continue;
                V from=origin.sub(a);double u=from.dot(p)/det;if(u< -1e-9||u>1+1e-9)continue;
                V q=from.cross(e1);double w=direction.dot(q)/det;if(w< -1e-9||u+w>1+1e-9)continue;
                double distance=e2.dot(q)/det;
                if(distance>1e-8){var near=hits.floor(distance+1e-8);if(near==null||Math.abs(near-distance)>1e-8)hits.add(distance);}
            }
            if(hits.size()%2==1)votes++;
        }
        return votes>=2;
    }
}

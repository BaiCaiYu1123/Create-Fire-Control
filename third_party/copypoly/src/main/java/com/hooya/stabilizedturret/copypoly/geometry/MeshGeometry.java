// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// CopyPoly 1.9.1; see third_party/copypoly/LICENSE.

package com.hooya.stabilizedturret.copypoly.geometry;

import java.util.*;
import static com.hooya.stabilizedturret.copypoly.geometry.Polyhedron.*;

/** Closed triangle surfaces, with no dependency on game/client/native classes. */
final class MeshGeometry {
    private static final double EPS=1e-8;
    private record V(double x,double y,double z) {
        V add(V b){return new V(x+b.x,y+b.y,z+b.z);}
        V sub(V b){return new V(x-b.x,y-b.y,z-b.z);}
        V mul(double n){return new V(x*n,y*n,z*n);}
        double dot(V b){return x*b.x+y*b.y+z*b.z;}
        V cross(V b){return new V(y*b.z-z*b.y,z*b.x-x*b.z,x*b.y-y*b.x);}
        double length(){return Math.sqrt(dot(this));}
    }
    private static V v(Point p){return new V(p.x(),p.y(),p.z());}
    private static long edge(int a,int b){return (long)Math.min(a,b)<<32|Math.max(a,b)&0xffffffffL;}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("mesh");}

    static List<Triangle> triangulateHull(Polyhedron hull,List<Point> ordered) {
        List<Triangle> result=new ArrayList<>();
        for(var face:hull.faces())for(int i=1;i<face.vertices().size()-1;i++)
            result.add(new Triangle(ordered.indexOf(face.vertices().getFirst()),ordered.indexOf(face.vertices().get(i)),ordered.indexOf(face.vertices().get(i+1))));
        return result;
    }
    static double signedVolume(List<Point> points,List<Triangle> triangles) {
        double volume=0;
        for(var t:triangles)volume+=v(points.get(t.a())).dot(v(points.get(t.b())).cross(v(points.get(t.c()))))/6;
        return volume;
    }
    static List<Face> surfaceFaces(List<Point> points,List<Triangle> triangles) {
        List<Face> faces=new ArrayList<>();
        for(var t:triangles) {
            for(int id:t.indices())if(id<0 || id>=points.size())throw invalid();
            var a=points.get(t.a());var b=points.get(t.b());var c=points.get(t.c());
            faces.add(new Face(Polyhedron.trianglePlane(a,b,c),List.of(a,b,c)));
        }
        return List.copyOf(faces);
    }
    /** Repair winding and duplicate triangles for collision only; the saved/display topology is untouched. */
    static List<Face> collisionFaces(List<Point> points,List<Triangle> triangles) {
        var ids=new LinkedHashMap<Point,Integer>();int[] remap=new int[points.size()];
        for(int i=0;i<points.size();i++)remap[i]=ids.computeIfAbsent(points.get(i),p->ids.size());
        var welded=List.copyOf(ids.keySet());var unique=new LinkedHashMap<List<Integer>,Triangle>();
        for(var t:triangles){
            var face=new Triangle(remap[t.a()],remap[t.b()],remap[t.c()]);
            unique.putIfAbsent(Arrays.stream(face.indices()).sorted().boxed().toList(),face);
        }
        var faces=List.copyOf(unique.values());
        try { faces=orient(welded,faces); }
        catch(IllegalArgumentException open) { /* Open surfaces still receive two-sided contact voxels. */ }
        return surfaceFaces(welded,faces);
    }

    private static Map<Long,List<Integer>> incidents(List<Triangle> triangles) {
        Map<Long,List<Integer>> edges=new HashMap<>();
        for(int i=0;i<triangles.size();i++){int[] p=triangles.get(i).indices();for(int j=0;j<3;j++)edges.computeIfAbsent(edge(p[j],p[(j+1)%3]),k->new ArrayList<>()).add(i);}
        return edges;
    }
    private static List<List<Integer>> components(List<Triangle> triangles,Map<Long,List<Integer>> edges) {
        Set<Integer> seen=new HashSet<>();List<List<Integer>> result=new ArrayList<>();
        for(int start=0;start<triangles.size();start++)if(!seen.contains(start)) {
            List<Integer> component=new ArrayList<>();var queue=new ArrayDeque<Integer>();queue.add(start);
            while(!queue.isEmpty()) {
                int i=queue.remove();if(!seen.add(i))continue;component.add(i);int[] p=triangles.get(i).indices();
                for(int j=0;j<3;j++)queue.addAll(edges.get(edge(p[j],p[(j+1)%3])));
            }
            result.add(component);
        }
        return result;
    }
    private static int direction(Triangle t,long e) {
        int[] p=t.indices();for(int i=0;i<3;i++)if(edge(p[i],p[(i+1)%3])==e)return p[i]<p[(i+1)%3]?1:-1;throw invalid();
    }
    static List<Triangle> orient(List<Point> points,List<Triangle> input) {
        surfaceFaces(points,input);var edges=incidents(input);
        if(input.size()<4 || edges.values().stream().anyMatch(l->l.size()!=2))throw invalid();
        List<Triangle> result=new ArrayList<>(input);Map<Integer,Boolean> flipped=new HashMap<>();
        var shells=components(input,edges);
        for(var shell:shells) {
            var queue=new ArrayDeque<Integer>();queue.add(shell.getFirst());flipped.put(shell.getFirst(),false);
            while(!queue.isEmpty()) {
                int i=queue.remove();int[] p=input.get(i).indices();
                for(int j=0;j<3;j++) {
                    long e=edge(p[j],p[(j+1)%3]);
                    for(int other:edges.get(e))if(other!=i) {
                        boolean flip=flipped.get(i)^(direction(input.get(i),e)==direction(input.get(other),e));
                        if(flipped.containsKey(other)){if(flipped.get(other)!=flip)throw invalid();}
                        else{flipped.put(other,flip);queue.add(other);}
                    }
                }
            }
            for(int i:shell)if(flipped.get(i))result.set(i,result.get(i).reversed());
            if(signedVolume(points,shell.stream().map(result::get).toList())<0)for(int i:shell)result.set(i,result.get(i).reversed());
        }
        // Nested closed shells describe cavities; an island inside a cavity is solid again.
        List<Face> faces=surfaceFaces(points,result);
        for(var shell:shells)if(nestingDepth(points,result,faces,shell,shells)%2==1)for(int i:shell)result.set(i,result.get(i).reversed());
        return List.copyOf(result);
    }
    private static int nestingDepth(List<Point> points,List<Triangle> triangles,List<Face> faces,List<Integer> shell,List<List<Integer>> shells) {
        var t=triangles.get(shell.getFirst());V sample=v(points.get(t.a())).add(v(points.get(t.b()))).add(v(points.get(t.c()))).mul(1/3.0);
        int depth=0;for(var other:shells)if(other!=shell && contains(other.stream().map(faces::get).toList(),sample.x,sample.y,sample.z))depth++;return depth;
    }
    static List<Triangle> polygon(List<Point> points,List<Integer> boundary) {
        if(boundary.size()<3)throw new IllegalArgumentException("face_polygon");
        for(int id:boundary)if(id<0 || id>=points.size())throw invalid();
        if(boundary.stream().map(points::get).distinct().count()!=boundary.size())throw new IllegalArgumentException("face_polygon");
        var plane = polygonPlane(points,boundary);
        if (plane==null) throw new IllegalArgumentException("face_polygon");
        for (int id : boundary) if (plane.side(points.get(id))!=0) throw new IllegalArgumentException("face_nonplanar");
        int drop = Polyhedron.dominant(plane);
        var first = points.get(boundary.getFirst());
        long area = 0;
        for (int i = 1; i+1 < boundary.size(); i++)
            area += TriangleIntersections.turn(first,points.get(boundary.get(i)),points.get(boundary.get(i+1)),drop);
        int sign = Long.signum(area);
        if (sign==0) throw new IllegalArgumentException("face_polygon");
        List<Integer> ring=new ArrayList<>(boundary);
        List<Triangle> result=new ArrayList<>();
        while(ring.size()>3) {
            boolean clipped=false;
            for(int i=0;i<ring.size();i++) {
                int a=ring.get((i+ring.size()-1)%ring.size()),b=ring.get(i),c=ring.get((i+1)%ring.size());
                Point av=points.get(a),bv=points.get(b),cv=points.get(c);
                if(sign*TriangleIntersections.turn(av,bv,cv,drop)<=0)continue;
                boolean inside=false;
                for(int other:ring)if(other!=a && other!=b && other!=c) {
                    Point p=points.get(other);
                    if (sign*TriangleIntersections.turn(av,bv,p,drop)>=0 && sign*TriangleIntersections.turn(bv,cv,p,drop)>=0
                            && sign*TriangleIntersections.turn(cv,av,p,drop)>=0) {inside=true;break;}
                }
                if(!inside){result.add(new Triangle(a,b,c));ring.remove(i);clipped=true;break;}
            }
            if(!clipped)throw new IllegalArgumentException("face_polygon");
        }
        result.add(new Triangle(ring.get(0),ring.get(1),ring.get(2)));
        // Reject bow-ties and overlapping ears rather than silently constructing a different polygon.
        surfaceFaces(points,result);
        for(int i=0;i<result.size();i++)for(int j=i+1;j<result.size();j++)if(crosses(points,result.get(i),result.get(j)))throw new IllegalArgumentException("face_polygon");
        return List.copyOf(result);
    }

    static Plane polygonPlane(List<Point> points, List<Integer> ring) {
        var a = points.get(ring.getFirst());
        for (int i = 1; i+1 < ring.size(); i++) {
            var b = points.get(ring.get(i));
            var c = points.get(ring.get(i+1));
            if (TriangleIntersections.turn(a,b,c,0)!=0 || TriangleIntersections.turn(a,b,c,1)!=0
                    || TriangleIntersections.turn(a,b,c,2)!=0) return trianglePlane(a,b,c);
        }
        return null;
    }

    static List<Face> validate(List<Point> points,List<Triangle> triangles) {
        if(points.size()<4 || triangles.size()<4)throw invalid();
        Map<Long,List<Integer>> incidents=new HashMap<>();Map<Long,Integer> directions=new HashMap<>();
        Set<List<Integer>> unique=new HashSet<>();List<Face> faces=new ArrayList<>();
        var indexed = new ArrayList<TriangleIntersections.Face>(triangles.size());
        for(int i=0;i<triangles.size();i++) {
            var t=triangles.get(i);int[] ids=t.indices();
            for(int id:ids)if(id<0 || id>=points.size())throw invalid();
            if(t.a()==t.b() || t.b()==t.c() || t.a()==t.c())throw invalid();
            var sorted=Arrays.stream(ids).sorted().boxed().toList();if(!unique.add(sorted))throw invalid();
            var a=points.get(t.a());var b=points.get(t.b());var c=points.get(t.c());
            var plane = trianglePlane(a,b,c);
            faces.add(new Face(plane,List.of(a,b,c)));
            indexed.add(new TriangleIntersections.Face(points,t,plane));
            for(int j=0;j<3;j++) {
                int from=ids[j],to=ids[(j+1)%3];long key=edge(from,to);
                incidents.computeIfAbsent(key,k->new ArrayList<>()).add(i);
                directions.merge(key,from<to?1:-1,Integer::sum);
            }
        }
        if(incidents.values().stream().anyMatch(l->l.size()!=2) || directions.values().stream().anyMatch(n->n!=0))throw invalid();
        var shells=components(triangles,incidents);
        for(var shell:shells) {
            double volume=signedVolume(points,shell.stream().map(triangles::get).toList());
            int depth=nestingDepth(points,triangles,faces,shell,shells);
            if((depth%2==0?volume:-volume)<=EPS)throw invalid();
        }
        // Several closed face fans can meet at one vertex. Edges and intersections determine validity.
        indexed.sort(Comparator.comparingInt(face -> face.min[0]));
        for (int i = 0; i < indexed.size(); i++) for (int j = i+1; j < indexed.size(); j++) {
            var a = indexed.get(i);
            var b = indexed.get(j);
            if (b.min[0]>a.max[0]) break;
            if (TriangleIntersections.crosses(a,b)) throw invalid();
        }
        return List.copyOf(faces);
    }

    private static boolean inTriangle(V p,V a,V b,V c) {
        V n=b.sub(a).cross(c.sub(a));double length=n.length();
        if(length<EPS || Math.abs(p.sub(a).dot(n))>EPS*length)return false;
        double tolerance=-EPS*length;
        return b.sub(a).cross(p.sub(a)).dot(n)>=tolerance && c.sub(b).cross(p.sub(b)).dot(n)>=tolerance && a.sub(c).cross(p.sub(c)).dot(n)>=tolerance;
    }
    private static int dominant(V v){return Math.abs(v.x)>=Math.abs(v.y) && Math.abs(v.x)>=Math.abs(v.z)?0:Math.abs(v.y)>=Math.abs(v.z)?1:2;}
    private static double cross2(V a,V b,int drop){return drop==0?a.y*b.z-a.z*b.y:drop==1?a.x*b.z-a.z*b.x:a.x*b.y-a.y*b.x;}
    static boolean crosses(List<Point> points,Triangle one,Triangle two) {
        return TriangleIntersections.crosses(new TriangleIntersections.Face(points,one),new TriangleIntersections.Face(points,two));
    }

    static boolean contains(List<Face> faces,double x,double y,double z) {
        V point=new V(x,y,z);double winding=0;
        for(var face:faces) {
            V a=v(face.vertices().get(0)),b=v(face.vertices().get(1)),c=v(face.vertices().get(2));
            if(inTriangle(point,a,b,c))return true;
            a=a.sub(point);b=b.sub(point);c=c.sub(point);
            double la=a.length(),lb=b.length(),lc=c.length();
            winding+=2*Math.atan2(a.dot(b.cross(c)),la*lb*lc+a.dot(b)*lc+b.dot(c)*la+c.dot(a)*lb);
        }
        return Math.abs(winding)>2*Math.PI;
    }
    private record CellSpan(double center, double half) {}

    private static CellSpan[] cellSpans(double min, double max, int n, double step, boolean surfaceContact) {
        var spans = new CellSpan[n];
        for (int i = 0; i < n; i++) {
            double lo = Math.max(i * step, min), hi = Math.min((i + 1) * step, max);
            if (lo < hi) spans[i] = new CellSpan((lo + hi) / 2, (hi - lo) / 2 + (surfaceContact ? EPS : -EPS));
        }
        return spans;
    }

    private record Projection(V axis, double min, double max) {
        boolean separates(CellSpan x, CellSpan y, CellSpan z) {
            double center = axis.x * x.center + axis.y * y.center + axis.z * z.center;
            double radius = Math.abs(axis.x) * x.half + Math.abs(axis.y) * y.half + Math.abs(axis.z) * z.half;
            return min - center > radius || max - center < -radius;
        }
    }

    private static List<Projection> triangleProjections(V a, V b, V c, V normal) {
        var axes = List.of(new V(1,0,0), new V(0,1,0), new V(0,0,1));
        var tests = new ArrayList<>(axes);
        tests.add(normal);
        for (var edge : List.of(b.sub(a), c.sub(b), a.sub(c))) {
            for (var axis : axes) tests.add(edge.cross(axis));
        }
        var projections = new ArrayList<Projection>(tests.size());
        for (var axis : tests) {
            if (axis.dot(axis) < 1e-20) continue;
            double p = a.dot(axis), q = b.dot(axis), r = c.dot(axis);
            projections.add(new Projection(axis, Math.min(p, Math.min(q,r)), Math.max(p, Math.max(q,r))));
        }
        return projections;
    }

    private static boolean triangleOverlaps(List<Projection> projections, CellSpan x, CellSpan y, CellSpan z) {
        for (var projection : projections) if (projection.separates(x,y,z)) return false;
        return true;
    }

    /** Surface hits use the same inset voxel and triangle SAT as before. Winding is sampled by column span. */
    static boolean[][][] voxelOccupancy(List<Face> faces, Box bounds, int n) {
        return voxelOccupancy(faces,bounds,n,0,0,0);
    }

    static boolean[][][] voxelOccupancy(List<Face> faces, Box bounds, int n, double ox, double oy, double oz) {
        return voxelOccupancy(faces,bounds,n,ox,oy,oz,false);
    }

    static boolean[][][] voxelOccupancy(List<Face> faces, Box bounds, int n, double ox, double oy, double oz,
                                        boolean surfaceContact) {
        double step = 16.0 / n;
        var xs = cellSpans(bounds.x0(), bounds.x1(), n, step, surfaceContact);
        var ys = cellSpans(bounds.y0(), bounds.y1(), n, step, surfaceContact);
        var zs = cellSpans(bounds.z0(), bounds.z1(), n, step, surfaceContact);
        var occupied = new boolean[n][n][n];
        var possibleCrossing = new boolean[n][n][n];

        for (var face : faces) {
            V offset=new V(ox,oy,oz);
            V a = v(face.vertices().get(0)).sub(offset), b = v(face.vertices().get(1)).sub(offset), c = v(face.vertices().get(2)).sub(offset);
            V normal = b.sub(a).cross(c.sub(b));
            var projections = triangleProjections(a,b,c,normal);
            double normalLength = normal.length();
            double minX = Math.min(a.x, Math.min(b.x,c.x)), maxX = Math.max(a.x, Math.max(b.x,c.x));
            double minY = Math.min(a.y, Math.min(b.y,c.y)), maxY = Math.max(a.y, Math.max(b.y,c.y));
            double minZ = Math.min(a.z, Math.min(b.z,c.z)), maxZ = Math.max(a.z, Math.max(b.z,c.z));
            // Include the near-edge tolerance used by contains(), even for very narrow triangles.
            double padding = EPS * (1 + 2 * Math.max(maxX-minX, Math.max(maxY-minY, maxZ-minZ)) / normalLength);
            double lowX = minX-padding, highX = maxX+padding;
            double lowY = minY-padding, highY = maxY+padding;
            double lowZ = minZ-padding, highZ = maxZ+padding;
            int firstX = Math.max(0, (int)Math.floor(lowX / step)), lastX = Math.min(n-1, (int)Math.floor(highX / step));
            int firstY = Math.max(0, (int)Math.floor(lowY / step)), lastY = Math.min(n-1, (int)Math.floor(highY / step));
            int firstZ = Math.max(0, (int)Math.floor(lowZ / step)), lastZ = Math.min(n-1, (int)Math.floor(highZ / step));
            double tolerance = EPS * normalLength;

            for (int y = firstY; y <= lastY; y++) for (int z = firstZ; z <= lastZ; z++) {
                var cy = ys[y];
                var cz = zs[z];
                if (cy == null || cz == null) continue;
                for (int x = firstX; x <= lastX; x++) {
                    if (xs[x] != null && !occupied[x][y][z] && triangleOverlaps(projections,xs[x],cy,cz))
                        occupied[x][y][z] = true;
                }

                // A face on the shared grid plane can separate two cells even when neither inset SAT hits.
                // The face AABB and plane conservatively bound where a center-to-center segment can cross.
                if (cy.center < lowY || cy.center > highY || cz.center < lowZ || cz.center > highZ) continue;
                double row = normal.y * (cy.center - a.y) + normal.z * (cz.center - a.z);
                for (int x = Math.max(1, firstX); x <= Math.min(n-1, lastX+1); x++) {
                    var before = xs[x-1];
                    var after = xs[x];
                    if (before == null || after == null || before.center > highX || after.center < lowX
                            || possibleCrossing[x][y][z]) continue;
                    double from = normal.x * (before.center - a.x) + row;
                    double to = normal.x * (after.center - a.x) + row;
                    if (Math.min(from,to) <= tolerance && Math.max(from,to) >= -tolerance)
                        possibleCrossing[x][y][z] = true;
                }
            }
        }

        for (int y = 0; y < n; y++) for (int z = 0; z < n; z++) {
            if (ys[y] == null || zs[z] == null) continue;
            boolean known = false, inside = false;
            for (int x = 0; x < n; x++) {
                if (xs[x] == null) continue;
                if (possibleCrossing[x][y][z]) known = false;
                if (occupied[x][y][z]) continue;
                if (!known) {
                    inside = contains(faces, xs[x].center+ox, ys[y].center+oy, zs[z].center+oz);
                    known = true;
                }
                occupied[x][y][z] = inside;
            }
        }
        return occupied;
    }

    private record Closest(V point,double a,double b,double c) {}
    private static Closest closest(V p,V a,V b,V c) {
        // Voronoi regions of a triangle, retaining barycentrics for an edge split.
        V ab=b.sub(a),ac=c.sub(a),ap=p.sub(a);double d1=ab.dot(ap),d2=ac.dot(ap);
        if(d1<=0 && d2<=0)return new Closest(a,1,0,0);
        V bp=p.sub(b);double d3=ab.dot(bp),d4=ac.dot(bp);
        if(d3>=0 && d4<=d3)return new Closest(b,0,1,0);
        double vc=d1*d4-d3*d2;if(vc<=0 && d1>=0 && d3<=0){double t=d1/(d1-d3);return new Closest(a.add(ab.mul(t)),1-t,t,0);}
        V cp=p.sub(c);double d5=ab.dot(cp),d6=ac.dot(cp);
        if(d6>=0 && d5<=d6)return new Closest(c,0,0,1);
        double vb=d5*d2-d1*d6;if(vb<=0 && d2>=0 && d6<=0){double t=d2/(d2-d6);return new Closest(a.add(ac.mul(t)),1-t,0,t);}
        double va=d3*d6-d5*d4;if(va<=0 && d4-d3>=0 && d5-d6>=0){double t=(d4-d3)/((d4-d3)+(d5-d6));return new Closest(b.add(c.sub(b).mul(t)),0,1-t,t);}
        double inv=1/(va+vb+vc),v=vb*inv,w=vc*inv;return new Closest(a.add(ab.mul(v)).add(ac.mul(w)),1-v-w,v,w);
    }
    static List<Triangle> attachUnused(List<Point> points,List<Triangle> initial) {
        List<Triangle> faces=new ArrayList<>(initial);
        for(int index=0;index<points.size();index++) {
            final int vertex=index;
            if(faces.stream().anyMatch(t->t.uses(vertex)))continue;
            if(faces.stream().flatMapToInt(t->Arrays.stream(t.indices())).anyMatch(i->points.get(i).equals(points.get(vertex))))continue;
            int best=-1;double distance=Double.POSITIVE_INFINITY;Closest location=null;
            for(int i=0;i<faces.size();i++) {
                var t=faces.get(i);var hit=closest(v(points.get(index)),v(points.get(t.a())),v(points.get(t.b())),v(points.get(t.c())));
                double d=hit.point.sub(v(points.get(index))).length();
                if(d<distance-EPS){distance=d;best=i;location=hit;}
            }
            if(best<0)throw invalid();
            var selected=faces.get(best);int from=-1,to=-1;
            if(location.a<EPS){from=selected.b();to=selected.c();}
            else if(location.b<EPS){from=selected.c();to=selected.a();}
            else if(location.c<EPS){from=selected.a();to=selected.b();}
            if(from>=0) {
                List<Triangle> changed=new ArrayList<>();
                for(var t:faces) {
                    if(!t.uses(from) || !t.uses(to)){changed.add(t);continue;}
                    int[] ids=t.indices();
                    for(int j=0;j<3;j++)if(edge(ids[j],ids[(j+1)%3])==edge(from,to)) {
                        changed.add(new Triangle(ids[j],index,ids[(j+2)%3]));changed.add(new Triangle(index,ids[(j+1)%3],ids[(j+2)%3]));break;
                    }
                }
                faces=changed;
            } else {
                faces.remove(best);faces.add(new Triangle(selected.a(),selected.b(),index));faces.add(new Triangle(selected.b(),selected.c(),index));faces.add(new Triangle(selected.c(),selected.a(),index));
            }
        }
        return List.copyOf(faces);
    }
    static Polyhedron removeVertex(List<Point> vertices,List<Triangle> triangles,int index,ShapeBounds bounds) {
        if(index<0 || index>=vertices.size())throw invalid();
        List<Triangle> result=new ArrayList<>();Map<Integer,Integer> next=new LinkedHashMap<>();
        for(var t:triangles) {
            if(!t.uses(index)){result.add(t);continue;}
            int[] ids=t.indices();for(int j=0;j<3;j++)if(ids[j]==index)next.put(ids[(j+1)%3],ids[(j+2)%3]);
        }
        if(!next.isEmpty()) {
            List<Integer> ring=new ArrayList<>();int start=next.keySet().iterator().next(),current=start;
            do{if(ring.contains(current) || !next.containsKey(current))throw invalid();ring.add(current);current=next.get(current);}while(current!=start);
            if(ring.size()!=next.size())throw invalid();
            // Ear clipping on the dominant projection of the hole boundary.
            V normal=new V(0,0,0);for(int i=0;i<ring.size();i++)normal=normal.add(v(vertices.get(ring.get(i))).cross(v(vertices.get(ring.get((i+1)%ring.size())))));
            int drop=dominant(normal);double sign=0;
            for(int i=0;i<ring.size();i++)sign+=cross2(v(vertices.get(ring.get(i))),v(vertices.get(ring.get((i+1)%ring.size()))),drop);
            sign=Math.signum(sign);if(sign==0)throw invalid();
            while(ring.size()>3) {
                boolean clipped=false;
                for(int i=0;i<ring.size();i++) {
                    int a=ring.get((i+ring.size()-1)%ring.size()),b=ring.get(i),c=ring.get((i+1)%ring.size());
                    V av=v(vertices.get(a)),bv=v(vertices.get(b)),cv=v(vertices.get(c));
                    if(sign*cross2(bv.sub(av),cv.sub(av),drop)<=EPS)continue;
                    boolean inside=false;
                    for(int other:ring)if(other!=a && other!=b && other!=c) {
                        V p=v(vertices.get(other));
                        if(sign*cross2(bv.sub(av),p.sub(av),drop)>=-EPS && sign*cross2(cv.sub(bv),p.sub(bv),drop)>=-EPS && sign*cross2(av.sub(cv),p.sub(cv),drop)>=-EPS){inside=true;break;}
                    }
                    if(!inside){result.add(new Triangle(a,b,c));ring.remove(i);clipped=true;break;}
                }
                if(!clipped)throw invalid();
            }
            result.add(new Triangle(ring.get(0),ring.get(1),ring.get(2)));
        }
        List<Point> points=new ArrayList<>(vertices);points.remove(index);
        return Polyhedron.mesh(points,result.stream().map(t->new Triangle(t.a()>index?t.a()-1:t.a(),t.b()>index?t.b()-1:t.b(),t.c()>index?t.c()-1:t.c())).toList(),bounds);
    }
}

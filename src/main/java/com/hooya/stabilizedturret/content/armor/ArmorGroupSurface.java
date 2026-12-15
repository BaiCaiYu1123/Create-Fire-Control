package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.api.VertexType;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.hooya.stabilizedturret.content.armor.ArmorGroupGridClip.*;

/** Clips the visible surface and samples collision against the entire confirmed group. */
final class ArmorGroupSurface {
    static final String TAG="FireControlGroupSurface";
    record Cell(PolyShape document, List<Polyhedron.Box> collision, Set<Polyhedron.Triangle> caps) {
        boolean hasSurface() { return !document.baseFaces().isEmpty() || !collision.isEmpty(); }
        boolean empty() { return !hasSurface() && document.editableVertexCount() == 0; }
    }
    private record ClippedSurface(PolyShape document, Set<Polyhedron.Triangle> caps) {}
    private record Cut(Vec3 start,Vec3 end) {
        boolean contains(Vec3 point) {return ArmorGroupGeometry.onCut(point,start,end);}
    }

    static Map<BlockPos,Cell> cut(PolyShape shape,List<BlockPos> offsets){
        var geometry=shape.uncheckedGeometry();
        var cells=Set.copyOf(offsets);
        requireControlsInLayout(shape,cells);
        var documents=new LinkedHashMap<BlockPos,ClippedSurface>();
        var covered=new double[geometry.triangles().size()];
        var points=geometry.points().stream().map(Corner::new).toList();
        var boundary = new ArmorGroupBoundary(geometry,points);
        var strokes=shape.materialStrokes(Vec3.ZERO);
        var paint=shape.materials().empty() ? List.<FaceAppearance.Surface>of() : shape.appearanceSurfaces(Vec3.ZERO);
        for (var offset : offsets) {
            var cell=surfaceCell(shape,geometry.triangles(),points,offset,cells,covered,boundary.forCell(offset,cells));
            if (!shape.materials().empty())
                cell=new ClippedSurface(cell.document.withProjectedMaterials(strokes,paint,Vec3.atLowerCornerOf(offset)),cell.caps);
            documents.put(offset,cell);
        }
        for (int i=0;i<covered.length;i++) {
            var triangle=geometry.triangles().get(i);
            double total=area(corners(points,triangle));
            if (uncovered(total,covered[i]))
                throw new IllegalArgumentException("multi_outside");
        }
        var result=new LinkedHashMap<BlockPos,Cell>();
        for(var offset:documents.keySet()){
            Vec3 origin=Vec3.atLowerCornerOf(offset).scale(16);
            var clipped = documents.get(offset);
            result.put(offset, new Cell(clipped.document, geometry.collisionBoxesAt(origin.x,origin.y,origin.z), clipped.caps));
        }
        return Map.copyOf(result);
    }

    static List<List<Vec3>> outsideFaces(Polyhedron geometry, List<BlockPos> offsets) {
        var cells = Set.copyOf(offsets);
        var outside = new ArrayList<List<Vec3>>();
        var points = geometry.points().stream().map(Corner::new).toList();
        for (var triangle : geometry.triangles()) {
            var polygon = corners(points,triangle);
            double covered = 0;
            for (var cell : offsets) {
                if (!ownedByNeighbor(polygon,cell,cells)) covered+=area(clipCell(polygon,cell));
            }
            if (uncovered(area(polygon),covered))
                outside.add(polygon.stream().map(point -> point.position().scale(1/16.0)).toList());
        }
        return List.copyOf(outside);
    }

    private static boolean uncovered(double total,double covered) {
        return Math.abs(total-covered)>Math.max(1e-9,total*1e-12);
    }

    static void requireControlsInLayout(PolyShape shape, Set<BlockPos> cells) {
        for (var vertex : shape.vertices()) {
            if (vertex.type().editable() && !insideLayout(vertex.position(),cells))
                throw new IllegalArgumentException("multi_outside");
        }
    }

    static boolean insideLayout(Polyhedron.Point point,Set<BlockPos> cells) {
        int x=point.tx()/BLOCK_TICKS, y=point.ty()/BLOCK_TICKS, z=point.tz()/BLOCK_TICKS;
        int x0=point.tx()%BLOCK_TICKS==0?x-1:x, y0=point.ty()%BLOCK_TICKS==0?y-1:y, z0=point.tz()%BLOCK_TICKS==0?z-1:z;
        for (int i=x0;i<=x;i++) for (int j=y0;j<=y;j++) for (int k=z0;k<=z;k++)
            if (cells.contains(new BlockPos(i,j,k))) return true;
        return false;
    }
    static PolyShape surfaceCell(PolyShape shape,Polyhedron geometry,BlockPos offset,Set<BlockPos> cells) {
        var document=surfaceCell(shape,geometry.triangles(),geometry.points().stream().map(Corner::new).toList(),
            offset,cells,null,List.of()).document;
        return shape.materials().empty() ? document : document.withProjectedMaterials(shape.materialStrokes(Vec3.ZERO),
            shape.appearanceSurfaces(Vec3.ZERO),Vec3.atLowerCornerOf(offset));
    }

    private static ClippedSurface surfaceCell(PolyShape shape,List<Polyhedron.Triangle> triangles,List<Corner> points,
                                              BlockPos offset,Set<BlockPos> cells,double[] covered,List<List<Corner>> caps) {
        var builder=PolyShape.builder();
        var vertices=new LinkedHashMap<Polyhedron.Point,Integer>();
        var faces=new ArrayList<Polyhedron.Triangle>();
        var uniqueFaces=new HashSet<Polyhedron.Triangle>();
        Set<Polyhedron.Triangle> generated = new LinkedHashSet<>();
        var original=new LinkedHashMap<Polyhedron.Point,VertexType>();
        // Keep the original controls, including unused vertices in a completely open draft.
        for(var vertex:shape.vertices()){
            var position=vertex.position();
            int x=position.tx()-plane(offset,0), y=position.ty()-plane(offset,1), z=position.tz()-plane(offset,2);
            if(x<0||x>BLOCK_TICKS||y<0||y>BLOCK_TICKS||z<0||z>BLOCK_TICKS)continue;
            original.merge(ShapeBounds.BLOCK.pointTicks(x,y,z),vertex.type(),ArmorGroupSurface::preferredType);
        }
        var cuts=shape.connections().stream().filter(edge -> shape.isDrawnEdge(edge.source(),edge.target()))
            .map(edge -> new Cut(position(shape.vertex(edge.source()).position()),position(shape.vertex(edge.target()).position())))
            .toList();
        var guides=new LinkedHashSet<PolyShape.Connection>();
        int sourceCount = triangles.size();
        for(int index=0;index<sourceCount+caps.size();index++){
            List<Corner> polygon;
            FaceAppearance.Surface paint = null;
            boolean countedInNeighbor = false;
            if (index < sourceCount) {
                var triangle = triangles.get(index);
                polygon = corners(points,triangle);
                countedInNeighbor = ownedByNeighbor(polygon,offset,cells);
                if (countedInNeighbor && covered == null) continue;
                if (shape.materials().empty()) paint = sourcePaint(shape,triangle,polygon);
                if (countedInNeighbor) polygon = polygon.reversed();
            } else {
                polygon = caps.get(index-sourceCount);
            }
            polygon=clipCell(polygon,offset);
            if (covered!=null && index<sourceCount && !countedInNeighbor) covered[index]+=area(polygon);
            var distinct=new LinkedHashMap<Polyhedron.Point,Corner>();
            for(var point:polygon){
                distinct.putIfAbsent(point.inCell(offset),point);
            }
            if(distinct.size()<3)continue;
            var corners=new ArrayList<>(distinct.keySet());
            for(int i=1;i+1<corners.size();i++){
                var first=corners.getFirst();var second=corners.get(i);var third=corners.get(i+1);
                try {
                    Polyhedron.trianglePlane(first,second,third);
                } catch (IllegalArgumentException collapsed) {
                    continue;
                }
                int a=vertices.computeIfAbsent(first,p -> builder.addVertex(original.getOrDefault(p,VertexType.CUT),p));
                int b=vertices.computeIfAbsent(second,p -> builder.addVertex(original.getOrDefault(p,VertexType.CUT),p));
                int c=vertices.computeIfAbsent(third,p -> builder.addVertex(original.getOrDefault(p,VertexType.CUT),p));
                var face=new Polyhedron.Triangle(a,b,c);
                var key = FaceAppearance.key(face);
                if (!uniqueFaces.add(key)) continue;
                if (index >= sourceCount) generated.add(key);
                faces.add(face);
                var originalCorners=List.of(distinct.get(first),distinct.get(second),distinct.get(third));
                if (paint!=null) builder.paint(face,clippedPaint(paint,originalCorners.get(0),originalCorners.get(1),originalCorners.get(2)));
                int[] ids=face.indices();
                for(int edge=0;edge<3 && !cuts.isEmpty();edge++){
                    int next=(edge+1)%3;
                    var start=originalCorners.get(edge).position();var end=originalCorners.get(next).position();
                    if(cuts.stream().anyMatch(cut -> cut.contains(start)&&cut.contains(end)))
                        guides.add(new PolyShape.Connection(Math.min(ids[edge],ids[next]),Math.max(ids[edge],ids[next])));
                }
            }
        }
        original.forEach((point,type) -> vertices.computeIfAbsent(point,key -> builder.addVertex(type,key)));
        builder.meshFaces(faces);
        for(var guide:guides)builder.guide(guide.source(),guide.target());
        return new ClippedSurface(builder.build(), Set.copyOf(generated));
    }

    static List<Corner> corners(List<Corner> points,Polyhedron.Triangle triangle) {
        return List.of(points.get(triangle.a()),points.get(triangle.b()),points.get(triangle.c()));
    }

    static void storeCaps(PolyBlockEntity block, Set<Polyhedron.Triangle> caps) {
        int[] corners = new int[caps.size() * 3];
        int index = 0;
        for (var cap : caps) {
            corners[index++] = cap.a();
            corners[index++] = cap.b();
            corners[index++] = cap.c();
        }
        block.getPersistentData().putIntArray(PolyBlockEntity.GROUP_CAPS_TAG, corners);
    }

    static boolean migrateLegacyCaps(PolyBlockEntity block) {
        if (block.getPersistentData().contains(PolyBlockEntity.GROUP_CAPS_TAG)) return false;
        var caps = legacyCaps(block);
        if (caps.isEmpty()) return false;
        storeCaps(block, caps);
        return true;
    }

    static ArmorMesh withoutInternalCaps(PolyBlockEntity block, ArmorDamage damage, BlockPos offset, Set<BlockPos> layout) {
        if (!damage.usesBaseGeometry() || !block.poly().renderBothSides()) return damage.meshWithoutHoles(block.poly());
        var document = block.document();
        var data = block.getPersistentData();
        var caps = new HashSet<Polyhedron.Triangle>();
        if (data.contains(PolyBlockEntity.GROUP_CAPS_TAG)) {
            var corners = data.getIntArray(PolyBlockEntity.GROUP_CAPS_TAG);
            for (int i = 0; i + 2 < corners.length; i += 3) {
                caps.add(new Polyhedron.Triangle(corners[i], corners[i + 1], corners[i + 2]));
            }
        } else {
            caps.addAll(legacyCaps(block));
        }
        if (caps.isEmpty()) return damage.meshWithoutHoles(block.poly());
        var vertices = document.vertices();
        var indices = new LinkedHashMap<Integer, Integer>();
        for (int i = 0; i < vertices.size(); i++) indices.put(vertices.get(i).id(), i);
        var points = vertices.stream().map(PolyShape.Vertex::position).toList();
        var faces = new ArrayList<Polyhedron.Triangle>();
        for (var face : document.baseFaces()) {
            int a = indices.get(face.a()), b = indices.get(face.b()), c = indices.get(face.c());
            if (caps.contains(FaceAppearance.key(face)) && sharedBoundary(points.get(a), points.get(b), points.get(c), offset, layout)) continue;
            faces.add(new Polyhedron.Triangle(a, b, c));
        }
        return ArmorMesh.of(Polyhedron.surface(points, faces));
    }

    private static Set<Polyhedron.Triangle> legacyCaps(PolyBlockEntity block) {
        var data = block.getPersistentData().getCompound(TAG);
        if (!data.getBoolean("SavedBoundaryFaces")) return Set.of();
        try {
            var saved = ArmorGroupDraft.read(data);
            var revision = saved.revisions().get(block.getBlockPos());
            if (revision == null || revision != block.revision()) return Set.of();
            var offset = block.getBlockPos().subtract(saved.origin());
            var layout = new LinkedHashSet<BlockPos>();
            saved.revisions().keySet().forEach(pos -> layout.add(pos.subtract(saved.origin())));
            var geometry = saved.document().uncheckedGeometry();
            var originals = legacyBoundaryFaces(geometry,offset,layout);
            var boundary = new LinkedHashMap<Set<Polyhedron.Point>,Polyhedron.Triangle>();
            var document = block.document();
            for (var face : document.baseFaces()) {
                var a = document.vertex(face.a()).position();
                var b = document.vertex(face.b()).position();
                var c = document.vertex(face.c()).position();
                if (!a.equals(b) && !b.equals(c) && !c.equals(a) && sharedBoundary(a,b,c,offset,layout))
                    boundary.put(Set.of(a,b,c),FaceAppearance.key(face));
            }
            if (!boundary.keySet().containsAll(originals)) return Set.of();
            boundary.keySet().removeAll(originals);
            return Set.copyOf(boundary.values());
        } catch (IllegalArgumentException malformed) {
            return Set.of();
        }
    }

    /** Older snapshots mark the presence of caps without recording their face IDs. */
    private static Set<Set<Polyhedron.Point>> legacyBoundaryFaces(Polyhedron geometry, BlockPos offset, Set<BlockPos> layout) {
        var original = new HashSet<Set<Polyhedron.Point>>();
        var points = geometry.points().stream().map(Corner::new).toList();
        var origin = Vec3.atLowerCornerOf(offset).scale(16);
        for (var face : geometry.triangles()) {
            var corners = corners(points,face);
            var polygon = corners.stream().map(Corner::position).toList();
            if (ownedByNeighbor(corners,offset,layout)) polygon = polygon.reversed();
            for (var axis : Direction.Axis.values()) {
                double low = origin.get(axis);
                polygon = legacyClip(polygon,axis,low,true);
                polygon = legacyClip(polygon,axis,low+16,false);
            }
            var clipped = polygon.stream().map(p -> p.subtract(origin)).map(p -> ShapeBounds.BLOCK.point(
                legacyPixel(p.x),legacyPixel(p.y),legacyPixel(p.z))).distinct().toList();
            for (int i=1; i+1<clipped.size(); i++) {
                var a = clipped.getFirst();
                var b = clipped.get(i);
                var c = clipped.get(i+1);
                if (!sharedBoundary(a,b,c,offset,layout)) continue;
                try {
                    Polyhedron.trianglePlane(a,b,c);
                } catch (IllegalArgumentException collapsed) {
                    continue;
                }
                original.add(Set.of(a,b,c));
            }
        }
        return original;
    }

    private static double legacyPixel(double pixel) {
        return ArmorGroupGeometry.pixel(Math.clamp(pixel,0,16)/16);
    }

    private static List<Vec3> legacyClip(List<Vec3> polygon, Direction.Axis axis, double limit, boolean lower) {
        if (polygon.isEmpty()) return polygon;
        var result = new ArrayList<Vec3>();
        var previous = polygon.getLast();
        double before = previous.get(axis)-limit;
        for (var point : polygon) {
            double after = point.get(axis)-limit;
            if (before*after<0) result.add(previous.lerp(point,before/(before-after)));
            if (lower ? after>=0 : after<=0) result.add(point);
            previous = point;
            before = after;
        }
        return result;
    }

    private static boolean sharedBoundary(Polyhedron.Point a, Polyhedron.Point b, Polyhedron.Point c,
                                          BlockPos offset, Set<BlockPos> layout) {
        for (var side : Direction.values()) {
            int axis = side.getAxis().ordinal();
            int plane = side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? BLOCK_TICKS : 0;
            if (a.tick(axis) == plane && b.tick(axis) == plane && c.tick(axis) == plane
                    && layout.contains(offset.relative(side))) return true;
        }
        return false;
    }

    private static VertexType preferredType(VertexType first,VertexType second) {
        if (first==VertexType.CUSTOM || second==VertexType.CUSTOM) return VertexType.CUSTOM;
        return first.editable()?first:second;
    }

    private static double area(List<Corner> polygon) {
        if (polygon.size()<3) return 0;
        var first=polygon.getFirst().position();
        double area=0;
        for (int i=1;i+1<polygon.size();i++)
            area+=polygon.get(i).position().subtract(first).cross(polygon.get(i+1).position().subtract(first)).length()/2;
        return area;
    }

    static FaceAppearance.Surface sourcePaint(PolyShape shape,Polyhedron.Triangle triangle,List<Corner> corners) {
        if (!shape.hasFaceAppearances()) return null;
        var face=FaceAppearance.key(new Polyhedron.Triangle(shape.vertices().get(triangle.a()).id(),
            shape.vertices().get(triangle.b()).id(),shape.vertices().get(triangle.c()).id()));
        var paint=shape.legacyAppearance(face);
        if (paint==null) return null;
        return new FaceAppearance.Surface(corners.get(0).position().scale(1/16.0),corners.get(1).position().scale(1/16.0),
            corners.get(2).position().scale(1/16.0),new FaceAppearance(paint.material(),
                paint.at(face,shape.vertices().get(triangle.a()).id()),paint.at(face,shape.vertices().get(triangle.b()).id()),
                paint.at(face,shape.vertices().get(triangle.c()).id())));
    }

    static FaceAppearance clippedPaint(FaceAppearance.Surface source, Corner a, Corner b, Corner c) {
        var first=source.uv(a.position().scale(1/16.0));
        var second=source.uv(b.position().scale(1/16.0));
        var third=source.uv(c.position().scale(1/16.0));
        if (first==null || second==null || third==null) throw new IllegalArgumentException("face_uv");
        return new FaceAppearance(source.appearance().material(),first,second,third);
    }

    private static boolean ownedByNeighbor(List<Corner> triangle,BlockPos offset,Set<BlockPos> cells) {
        for (int axis=0;axis<3;axis++) {
            int low=plane(offset,axis);
            int side=triangle.getFirst().distance(axis,low).signum()==0?-1:1;
            int boundary=side<0 ? low : low+BLOCK_TICKS;
            if (triangle.get(0).distance(axis,boundary).signum()!=0 || triangle.get(1).distance(axis,boundary).signum()!=0
                    || triangle.get(2).distance(axis,boundary).signum()!=0) continue;
            // Count the original area in one cell. The saved documents both get a copy.
            if (side*winding(triangle,axis)<0
                    && cells.contains(offset.offset(axis==0?side:0,axis==1?side:0,axis==2?side:0))) return true;
        }
        return false;
    }

    private static Vec3 position(Polyhedron.Point point){return new Vec3(point.x(),point.y(),point.z());}
    private ArmorGroupSurface(){}
}

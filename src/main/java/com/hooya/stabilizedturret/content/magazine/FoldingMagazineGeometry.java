package com.hooya.stabilizedturret.content.magazine;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.armor.ArmorMesh;
import com.hooya.stabilizedturret.content.armor.ArmorMeshOutline;
import it.unimi.dsi.fastutil.doubles.DoubleAVLTreeSet;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import it.unimi.dsi.fastutil.doubles.DoubleLists;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Shared Blockbench geometry for rendering, ray selection and contact shapes. */
public final class FoldingMagazineGeometry {
    public static final int DEFAULT_WIDTH = 40;
    public static final int MIN_WIDTH = 16;
    public static final int MAX_WIDTH = 48;
    public static final int MIN_COLUMN = -3;
    public static final int MAX_COLUMN = 2;
    public static final int MAX_HEIGHT = 1;
    private static final int DEFAULT_FIXED_WIDTH = 4;
    private static final int MIN_MOVING_WIDTH = 4;
    private static final int MIN_FIXED_WIDTH = 1;
    public static final Dimensions DEFAULT_DIMENSIONS = new Dimensions(DEFAULT_WIDTH, DEFAULT_FIXED_WIDTH * 10);
    private static final int VOXELS = 32;
    private static final double FIXED_EDGE_X = 1;
    private static final double HINGE_X = FIXED_EDGE_X - DEFAULT_FIXED_WIDTH / 16.0;
    private static final double EPS = 1e-7;
    private static final DoubleList UNIT = DoubleList.of(0, 1);
    private static final DoubleList GRID = DoubleLists.unmodifiable(DoubleList.of(
            java.util.stream.IntStream.rangeClosed(0, VOXELS).mapToDouble(i -> (double) i / VOXELS).toArray()));

    public enum Part { SINGLE, FRONT, MIDDLE, BACK }

    // Tenths preserve the original uniform scaling for existing blocks at every integer total width.
    public record Dimensions(int width, int fixedTenths) {
        public Dimensions {
            width = Math.clamp(width, MIN_WIDTH, MAX_WIDTH);
            fixedTenths = Math.clamp(fixedTenths, MIN_FIXED_WIDTH * 10, (width - MIN_MOVING_WIDTH) * 10);
        }

        static Dimensions uniform(int width) {
            return new Dimensions(width, width * DEFAULT_FIXED_WIDTH * 10 / DEFAULT_WIDTH);
        }

        Dimensions resizeTotal(int step) {
            int minimum = Math.max(MIN_WIDTH, (fixedTenths + 9) / 10 + MIN_MOVING_WIDTH);
            return new Dimensions(Math.max(minimum, width + step), fixedTenths);
        }

        Dimensions resizeFixed(int step) {
            var resized = new Dimensions(width, fixedTenths + step * 10);
            return resized.fixedTenths - fixedTenths == step * 10 ? resized : this;
        }
    }

    public record Vertex(Vec3 position, double u, double v) {
        public Vertex interpolate(Vertex other, double t) {
            return new Vertex(position.lerp(other.position, t), u + (other.u - u) * t, v + (other.v - v) * t);
        }
    }
    public record Face(int bone, List<Vertex> vertices, Vec3 normal) {}
    private record Model(Motion motion, List<List<Face>> pieces) {}
    private record Piece(List<Face> faces, int clipNormalX) {}
    private record Hinge(Vec3 pivot, double angle) {}
    private record Motion(int duration, Hinge outer, Hinge inner) {}
    private record Size(Part part, Dimensions dimensions) {}
    private record Frame(Size size, int tick) {}
    private record Cell(BlockPos position, FoldingMagazineOrientation orientation) {}
    record Target(BlockPos anchor, FoldingMagazineOrientation orientation, Pose pose) {}

    private static final Map<Part, Model> MODELS = new EnumMap<>(Part.class);
    static {
        for (var part : Part.values()) MODELS.put(part, load(part));
    }
    public static final int DURATION = MODELS.get(Part.SINGLE).motion.duration;
    private static final LinkedHashMap<Size, List<Piece>> SCALED = new LinkedHashMap<>(128, .75f, true);
    private static final LinkedHashMap<Size, Long> SWEEP = new LinkedHashMap<>(128, .75f, true);
    private static final LinkedHashMap<Frame, Pose> POSES = new LinkedHashMap<>(128, .75f, true);
    private static final LinkedHashMap<List<VoxelShape>, VoxelShape> COLLISION_UNIONS = new LinkedHashMap<>(128, .75f, true);

    private FoldingMagazineGeometry() {}

    private static Model load(Part part) {
        String path = "/assets/" + StabilizedTurret.MOD_ID + "/folding_magazine/" + part.name().toLowerCase(Locale.ROOT) + ".json";
        try (var reader = new InputStreamReader(Objects.requireNonNull(FoldingMagazineGeometry.class.getResourceAsStream(path), path), StandardCharsets.UTF_8)) {
            JsonArray data = JsonParser.parseReader(reader).getAsJsonArray();
            JsonArray motion = data.get(0).getAsJsonArray();
            var pieces = new ArrayList<List<Face>>();
            for (JsonElement entry : data.get(1).getAsJsonArray()) {
                var piece = entry.getAsJsonArray();
                int bone = piece.get(0).getAsInt();
                var faces = new ArrayList<Face>();
                Vec3 center = Vec3.ZERO;
                int count = 0;
                for (JsonElement polygon : piece.get(1).getAsJsonArray()) {
                    var vertices = new ArrayList<Vertex>();
                    for (JsonElement vertex : polygon.getAsJsonArray()) {
                        JsonArray row = vertex.getAsJsonArray();
                        Vec3 position = world(vector(row));
                        vertices.add(new Vertex(position, row.get(3).getAsDouble(), row.get(4).getAsDouble()));
                        center = center.add(position);
                        count++;
                    }
                    faces.add(face(bone, vertices));
                }
                center = center.scale(1.0 / count);
                var oriented = new ArrayList<Face>();
                for (Face face : faces) {
                    if (face.normal.dot(face.vertices.getFirst().position.subtract(center)) < 0) {
                        face = face(bone, face.vertices.reversed());
                    }
                    oriented.add(face);
                }
                pieces.add(List.copyOf(oriented));
            }
            return new Model(new Motion(motion.get(0).getAsInt(), hinge(motion.get(1)), hinge(motion.get(2))), List.copyOf(pieces));
        } catch (IOException e) {
            throw new IllegalStateException("Could not read folding magazine geometry " + path, e);
        }
    }

    private static Hinge hinge(JsonElement element) {
        var row = element.getAsJsonArray();
        return new Hinge(world(vector(row.get(0).getAsJsonArray())), Math.toRadians(-row.get(1).getAsDouble()));
    }

    private static Vec3 vector(JsonArray row) {
        return new Vec3(row.get(0).getAsDouble(), row.get(1).getAsDouble(), row.get(2).getAsDouble());
    }

    // The free model is mounted with its fold facing up from the floor.
    private static Vec3 world(Vec3 source) {
        return new Vec3((source.x - 8) / 16, (1 - source.y) / 16, (source.z + 8) / 16);
    }

    private static Face face(int bone, List<Vertex> vertices) {
        Vec3 a = vertices.get(0).position, b = vertices.get(1).position, c = vertices.get(2).position;
        return new Face(bone, List.copyOf(vertices), b.subtract(a).cross(c.subtract(a)).normalize());
    }

    private record Resize(Dimensions dimensions) {
        private double hingeX() {
            return FIXED_EDGE_X - dimensions.fixedTenths / 160.0;
        }

        private boolean uniform() {
            return dimensions.width * DEFAULT_FIXED_WIDTH * 10 == dimensions.fixedTenths * DEFAULT_WIDTH;
        }

        private double scale(boolean fixed) {
            double fixedPixels = dimensions.fixedTenths / 10.0;
            return fixed ? fixedPixels / DEFAULT_FIXED_WIDTH : (dimensions.width - fixedPixels) / (DEFAULT_WIDTH - DEFAULT_FIXED_WIDTH);
        }

        private Vec3 point(Vec3 point, double scale) {
            return new Vec3(hingeX() + (point.x - HINGE_X) * scale, point.y, point.z);
        }

        private Vec3 point(Vec3 point) {
            return point(point, scale(point.x >= HINGE_X));
        }
    }

    public static List<Face> faces(Part part, Dimensions dimensions) {
        return pieces(part, dimensions).stream().flatMap(piece -> piece.faces.stream()).toList();
    }

    private static synchronized List<Piece> pieces(Part part, Dimensions dimensions) {
        var result = SCALED.computeIfAbsent(new Size(part, dimensions), FoldingMagazineGeometry::resizePieces);
        if (SCALED.size() > 128) SCALED.pollFirstEntry();
        return result;
    }

    private static List<Piece> resizePieces(Size size) {
        var model = MODELS.get(size.part);
        if (size.dimensions.equals(DEFAULT_DIMENSIONS)) {
            return model.pieces.stream().map(faces -> new Piece(faces, 0)).toList();
        }
        var resize = new Resize(size.dimensions);
        var result = new ArrayList<Piece>();
        for (List<Face> piece : model.pieces) {
            if (resize.uniform()) {
                result.add(new Piece(piece.stream().map(face -> widenFace(face, face.vertices, resize, resize.scale(true))).toList(), 0));
                continue;
            }
            boolean fixed = piece.stream().flatMap(face -> face.vertices.stream()).anyMatch(vertex -> vertex.position.x > HINGE_X);
            boolean moving = piece.stream().flatMap(face -> face.vertices.stream()).anyMatch(vertex -> vertex.position.x < HINGE_X);
            if (fixed && moving) {
                // A fixed trim piece can straddle the hinge. Keep the cut internal to its collision volume.
                result.add(resizeSlice(piece, resize, true));
                result.add(resizeSlice(piece, resize, false));
            } else {
                double scale = resize.scale(fixed);
                result.add(new Piece(piece.stream().map(face -> widenFace(face, face.vertices, resize, scale)).toList(), 0));
            }
        }
        return List.copyOf(result);
    }

    private static Piece resizeSlice(List<Face> piece, Resize resize, boolean fixed) {
        var faces = new ArrayList<Face>();
        double scale = resize.scale(fixed);
        for (Face face : piece) {
            List<Vertex> clipped = new ArrayList<>();
            Vertex last = face.vertices.getLast();
            double a = last.position.x - HINGE_X;
            for (Vertex next : face.vertices) {
                double b = next.position.x - HINGE_X;
                if (a * b < 0) clipped.add(last.interpolate(next, a / (a - b)));
                if (fixed ? b >= 0 : b <= 0) clipped.add(next);
                last = next;
                a = b;
            }
            if (clipped.size() >= 3) faces.add(widenFace(face, clipped, resize, scale));
        }
        return new Piece(List.copyOf(faces), fixed ? -1 : 1);
    }

    private static Face widenFace(Face face, List<Vertex> vertices, Resize resize, double scale) {
        Vertex a = face.vertices.getFirst(), b = face.vertices.get(1), c = face.vertices.get(2);
        Vec3 normal = new Vec3(face.normal.x / scale, face.normal.y, face.normal.z).normalize();
        Vec3 across = new Vec3(1, 0, 0).cross(face.normal).normalize();
        if (across.lengthSqr() == 0) return new Face(face.bone, vertices.stream()
                .map(v -> new Vertex(resize.point(v.position, scale), v.u, v.v)).toList(), normal);
        Vec3 along = across.cross(face.normal), stretchedAlong = across.cross(normal);
        double textureOriginX = resize.uniform() ? FIXED_EDGE_X : HINGE_X;
        Vec3 reference = a.position.add(along.scale((textureOriginX - a.position.x) / along.x));
        Vec3 newReference = resize.point(reference, scale);
        Vec3 ab = b.position.subtract(a.position), ac = c.position.subtract(a.position);
        double aa = ab.dot(ab), bb = ac.dot(ac), mix = ab.dot(ac), determinant = aa * bb - mix * mix;

        // Transfer the UVs between orthonormal bases on the original and resized face.
        // The resize can change the face's angle, but distances in texture space stay the same.
        var resized = new ArrayList<Vertex>(vertices.size());
        for (Vertex vertex : vertices) {
            Vec3 position = resize.point(vertex.position, scale);
            Vec3 delta = position.subtract(newReference);
            Vec3 original = reference.subtract(a.position).add(along.scale(delta.dot(stretchedAlong)))
                    .add(across.scale(delta.dot(across)));
            double t = (original.dot(ab) * bb - original.dot(ac) * mix) / determinant;
            double s = (original.dot(ac) * aa - original.dot(ab) * mix) / determinant;
            resized.add(new Vertex(position, a.u + t * (b.u - a.u) + s * (c.u - a.u), a.v + t * (b.v - a.v) + s * (c.v - a.v)));
        }
        return new Face(face.bone, List.copyOf(resized), normal);
    }

    public static final class Transform {
        private final Vec3 outer, inner;
        private final double outerCos, outerSin, innerCos, innerSin;

        public Transform(Part part, Dimensions dimensions, double progress) {
            Motion motion = MODELS.get(part).motion;
            var resize = new Resize(dimensions);
            outer = resize.point(motion.outer.pivot);
            inner = resize.point(motion.inner.pivot);
            outerCos = Math.cos(motion.outer.angle * progress);
            outerSin = Math.sin(motion.outer.angle * progress);
            innerCos = Math.cos(motion.inner.angle * progress);
            innerSin = Math.sin(motion.inner.angle * progress);
        }

        public Vec3 point(int bone, Vec3 point) {
            if (bone == 2) point = rotate(point, inner, innerCos, innerSin);
            return bone == 0 ? point : rotate(point, outer, outerCos, outerSin);
        }

        public Vec3 normal(int bone, Vec3 normal) {
            if (bone == 2) normal = rotate(normal, Vec3.ZERO, innerCos, innerSin);
            return bone == 0 ? normal : rotate(normal, Vec3.ZERO, outerCos, outerSin);
        }

        private static Vec3 rotate(Vec3 point, Vec3 pivot, double c, double s) {
            double x = point.x - pivot.x, y = point.y - pivot.y;
            return new Vec3(pivot.x + x * c - y * s, pivot.y + x * s + y * c, point.z);
        }
    }

    static synchronized long sweep(Part part, Dimensions dimensions) {
        long result = SWEEP.computeIfAbsent(new Size(part, dimensions), FoldingMagazineGeometry::buildSweep);
        if (SWEEP.size() > 128) SWEEP.pollFirstEntry();
        return result;
    }

    static long cellBit(int x, int y, int z) {
        int columns = MAX_COLUMN - MIN_COLUMN + 1;
        return 1L << (((z + 1) * (MAX_HEIGHT + 1) + y) * columns + x - MIN_COLUMN);
    }

    private static long buildSweep(Size size) {
        var model = pieces(size.part, size.dimensions);
        var verticesByPiece = model.stream().map(piece -> piece.faces.stream()
                .flatMap(face -> face.vertices.stream()).map(Vertex::position).distinct().toList()).toList();
        long mask = 0;
        // Sample between simulation ticks so the visible motion also stays inside the reserved cells.
        int samples = DURATION * 4;
        for (int i = 0; i <= samples; i++) {
            var transform = new Transform(size.part, size.dimensions, (double) i / samples);
            for (int p = 0; p < verticesByPiece.size(); p++) {
                int bone = model.get(p).faces.getFirst().bone;
                var vertices = verticesByPiece.get(p);
                Vec3 first = transform.point(bone, vertices.getFirst());
                AABB box = new AABB(first, first);
                for (Vec3 vertex : vertices) {
                    Vec3 point = transform.point(bone, vertex);
                    box = box.minmax(new AABB(point, point));
                }
                for (int z = -1; z <= 1; z++) {
                    for (int y = 0; y <= MAX_HEIGHT; y++) {
                        for (int x = MIN_COLUMN; x <= MAX_COLUMN; x++) {
                            if (box.intersects(x + EPS, y + EPS, z + EPS, x + 1 - EPS, y + 1 - EPS, z + 1 - EPS)) {
                                mask |= cellBit(x, y, z);
                            }
                        }
                    }
                }
            }
        }
        return mask;
    }

    static synchronized Pose pose(Part part, Dimensions dimensions, int tick) {
        Frame frame = new Frame(new Size(part, dimensions), tick);
        Pose result = POSES.get(frame);
        if (result == null) {
            result = new Pose(part, dimensions, tick);
            POSES.put(frame, result);
            if (POSES.size() > 128) POSES.pollFirstEntry();
        }
        return result;
    }

    static final class Pose {
        private final List<Solid> solids;
        private final ArmorMesh mesh;
        private final Map<Cell, VoxelShape> collisions = new HashMap<>();
        private List<ArmorMeshOutline.Line> outline;

        Pose(Part part, Dimensions dimensions, int tick) {
            Transform transform = new Transform(part, dimensions, (double) tick / DURATION);
            var surfaces = new ArrayList<ArmorMesh.Face>();
            var volumes = new ArrayList<Solid>();
            for (Piece piece : pieces(part, dimensions)) {
                var faces = piece.faces.stream()
                        .map(face -> new ArmorMesh.Face(face.vertices.stream().map(v -> transform.point(face.bone, v.position)).toList(),
                                transform.normal(face.bone, face.normal))).toList();
                surfaces.addAll(faces);
                volumes.add(new Solid(faces, piece.clipNormalX, piece.faces.getFirst().bone, transform));
            }
            solids = List.copyOf(volumes);
            mesh = new ArmorMesh(surfaces);
        }

        synchronized List<ArmorMeshOutline.Line> outline() {
            if (outline == null) outline = ArmorMeshOutline.build(mesh);
            return outline;
        }

        synchronized VoxelShape collision(BlockPos local, FoldingMagazineOrientation orientation) {
            return collisions.computeIfAbsent(new Cell(local, orientation), cell -> voxelize(cell.position, cell.orientation));
        }

        private VoxelShape voxelize(BlockPos cell, FoldingMagazineOrientation orientation) {
            var voxels = new BitSetDiscreteVoxelShape(VOXELS, VOXELS, VOXELS);
            Direction right = orientation.right(), up = orientation.mount(), back = orientation.forward().getOpposite();
            int ox = right.getStepX() + up.getStepX() + back.getStepX() < 0 ? VOXELS - 1 : 0;
            int oy = right.getStepY() + up.getStepY() + back.getStepY() < 0 ? VOXELS - 1 : 0;
            int oz = right.getStepZ() + up.getStepZ() + back.getStepZ() < 0 ? VOXELS - 1 : 0;
            Vec3 origin = Vec3.atLowerCornerOf(cell);
            for (Solid solid : solids) {
                AABB box = solid.bounds.move(origin.reverse());
                for (int x = low(box.minX); x < high(box.maxX); x++) {
                    for (int y = low(box.minY); y < high(box.maxY); y++) {
                        for (int z = low(box.minZ); z < high(box.maxZ); z++) {
                            double px = origin.x + (x + .5) / VOXELS;
                            double py = origin.y + (y + .5) / VOXELS;
                            double pz = origin.z + (z + .5) / VOXELS;
                            if (!solid.contains(px, py, pz)) continue;
                            voxels.fill(ox + x * right.getStepX() + y * up.getStepX() + z * back.getStepX(),
                                    oy + x * right.getStepY() + y * up.getStepY() + z * back.getStepY(),
                                    oz + x * right.getStepZ() + y * up.getStepZ() + z * back.getStepZ());
                        }
                    }
                }
            }
            if (voxels.isEmpty()) return Shapes.empty();
            return compact(new GridShape(voxels, GRID, GRID, GRID));
        }
    }

    static synchronized VoxelShape collisionUnion(List<VoxelShape> slices) {
        VoxelShape merged = COLLISION_UNIONS.computeIfAbsent(slices, key -> {
            VoxelShape union = key.getFirst();
            for (int i = 1; i < key.size(); i++) {
                union = Shapes.joinUnoptimized(union, key.get(i), BooleanOp.OR);
            }
            return compact(union);
        });
        if (COLLISION_UNIONS.size() > 128) COLLISION_UNIONS.pollFirstEntry();
        return merged;
    }

    private static VoxelShape compact(VoxelShape source) {
        // Keep the exact occupied volume but discard grid planes that never bound a collision box.
        // Sable walks the grid for every entity collision query, including the empty cells.
        List<AABB> boxes = source.toAabbs();
        var xCuts = new DoubleAVLTreeSet();
        var yCuts = new DoubleAVLTreeSet();
        var zCuts = new DoubleAVLTreeSet();
        for (AABB box : boxes) {
            xCuts.add(box.minX);
            xCuts.add(box.maxX);
            yCuts.add(box.minY);
            yCuts.add(box.maxY);
            zCuts.add(box.minZ);
            zCuts.add(box.maxZ);
        }
        DoubleList xs = DoubleList.of(xCuts.toDoubleArray());
        DoubleList ys = DoubleList.of(yCuts.toDoubleArray());
        DoubleList zs = DoubleList.of(zCuts.toDoubleArray());
        var voxels = new BitSetDiscreteVoxelShape(xs.size() - 1, ys.size() - 1, zs.size() - 1);
        for (AABB box : boxes) {
            int maxX = xs.indexOf(box.maxX), maxY = ys.indexOf(box.maxY), maxZ = zs.indexOf(box.maxZ);
            for (int x = xs.indexOf(box.minX); x < maxX; x++) {
                for (int y = ys.indexOf(box.minY); y < maxY; y++) {
                    for (int z = zs.indexOf(box.minZ); z < maxZ; z++) {
                        voxels.fill(x, y, z);
                    }
                }
            }
        }
        return new GridShape(voxels, xs, ys, zs);
    }

    private static int low(double value) { return Math.clamp((int) Math.floor(value * VOXELS + EPS), 0, VOXELS); }
    private static int high(double value) { return Math.clamp((int) Math.ceil(value * VOXELS - EPS), 0, VOXELS); }

    private static final class Solid {
        private final AABB bounds;
        private final double[] planes;

        Solid(List<ArmorMesh.Face> faces, int clipNormalX, int bone, Transform transform) {
            Vec3 first = faces.getFirst().vertices().getFirst();
            AABB box = new AABB(first, first);
            planes = new double[(faces.size() + (clipNormalX == 0 ? 0 : 1)) * 4];
            int i = 0;
            for (var face : faces) {
                for (Vec3 vertex : face.vertices()) box = box.minmax(new AABB(vertex, vertex));
                Vec3 n = face.normal();
                planes[i++] = n.x;
                planes[i++] = n.y;
                planes[i++] = n.z;
                planes[i++] = n.dot(face.vertices().getFirst()) + EPS;
            }
            if (clipNormalX != 0) {
                Vec3 n = transform.normal(bone, new Vec3(clipNormalX, 0, 0));
                planes[i++] = n.x;
                planes[i++] = n.y;
                planes[i++] = n.z;
                planes[i] = n.dot(transform.point(bone, transform.outer)) + EPS;
            }
            bounds = box;
        }

        boolean contains(double x, double y, double z) {
            for (int i = 0; i < planes.length; i += 4) {
                if (planes[i] * x + planes[i + 1] * y + planes[i + 2] * z > planes[i + 3]) return false;
            }
            return true;
        }
    }

    private static final class GridShape extends VoxelShape {
        private final DoubleList x, y, z;

        GridShape(BitSetDiscreteVoxelShape voxels, DoubleList x, DoubleList y, DoubleList z) {
            super(voxels);
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public DoubleList getCoords(Direction.Axis axis) {
            return switch (axis) {
                case X -> x;
                case Y -> y;
                case Z -> z;
            };
        }
    }

    static final class Selection extends VoxelShape {
        private final BlockPos cell;
        private final List<Target> targets;

        Selection(BlockPos cell, List<Target> targets) {
            super(BitSetDiscreteVoxelShape.withFilledBounds(1, 1, 1, 0, 0, 0, 1, 1, 1));
            this.cell = cell.immutable();
            this.targets = targets;
        }

        @Override public DoubleList getCoords(Direction.Axis axis) { return UNIT; }

        @Override public BlockHitResult clip(Vec3 from, Vec3 to, BlockPos cell) {
            var hit = trace(from, to);
            return hit == null ? null : hit.withPosition(cell);
        }

        BlockHitResult trace(Vec3 from, Vec3 to) {
            AABB bounds = new AABB(cell).inflate(EPS);
            BlockHitResult closest = null;
            double fraction = Double.POSITIVE_INFINITY;
            for (Target target : targets) {
                Vec3 anchor = Vec3.atLowerCornerOf(target.anchor);
                var hit = target.pose.mesh.clip(target.orientation.localPoint(from.subtract(anchor)),
                        target.orientation.localPoint(to.subtract(anchor)));
                if (hit == null || hit.fraction() >= fraction) continue;
                Vec3 point = from.lerp(to, hit.fraction());
                if (!bounds.contains(point)) continue;
                Vec3 normal = target.orientation.vector(hit.normal());
                closest = new BlockHitResult(point, Direction.getNearest(normal.x, normal.y, normal.z), target.anchor, false);
                fraction = hit.fraction();
            }
            return closest;
        }

        @Override public void forAllEdges(Shapes.DoubleLineConsumer consumer) {
            for (Target target : targets) {
                Vec3 offset = Vec3.atLowerCornerOf(target.anchor.subtract(cell));
                for (var edge : target.pose.outline()) {
                    Vec3 a = target.orientation.point(edge.a()).add(offset), b = target.orientation.point(edge.b()).add(offset);
                    consumer.consume(a.x, a.y, a.z, b.x, b.y, b.z);
                }
            }
        }
    }
}

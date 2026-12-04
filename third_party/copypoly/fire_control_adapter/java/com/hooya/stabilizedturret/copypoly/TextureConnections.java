// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly;

import com.hooya.stabilizedturret.content.armor.ArmorMesh;
import com.hooya.stabilizedturret.content.armor.PolyArmorAccess;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.TextureSurface;
import com.hooya.stabilizedturret.copypoly.geometry.TextureSurface.Join;
import com.hooya.stabilizedturret.copypoly.geometry.TextureSurface.Patch;
import com.hooya.stabilizedturret.copypoly.geometry.TextureSurface.Range;
import com.simibubi.create.content.decoration.copycat.FilteredBlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.model.data.ModelData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.WeakHashMap;

/** Presents only geometrically connected neighbors to the copied material's model. */
public final class TextureConnections {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final Map<Polyhedron,TextureSurface> HULLS = new WeakHashMap<>();
    private static final Map<ArmorMesh,TextureSurface> DAMAGE = new IdentityHashMap<>();
    private static final Map<AABB,TextureSurface> BOXES = Collections.synchronizedMap(new LinkedHashMap<>(64,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<AABB,TextureSurface> entry) { return size()>64; }
    });
    private static final Cell NO_SURFACE = new Cell(TextureSurface.EMPTY,null,false);

    public record Cell(TextureSurface surface, BlockState material, boolean enabled) {}
    public record Context(int neighbors, int front) {
        public static final Context ISOLATED = new Context(0,0);
        public boolean connects(BlockPos offset) { return (neighbors & bit(offset))!=0; }
        private boolean visible(BlockPos offset) { return ((neighbors|front) & bit(offset))!=0; }
    }
    public record Region(Context context, Range u, Range v) {
        public static final Region ISOLATED = new Region(Context.ISOLATED,Range.UNIT,Range.UNIT);
    }

    private TextureConnections() {}

    public static Direction direction(Polyhedron.Plane plane) {
        return switch (Polyhedron.dominant(plane)) {
            case 0 -> plane.x()>0 ? Direction.EAST : Direction.WEST;
            case 1 -> plane.y()>0 ? Direction.UP : Direction.DOWN;
            default -> plane.z()>0 ? Direction.SOUTH : Direction.NORTH;
        };
    }

    public static TextureSurface surface(Polyhedron poly, ArmorMesh damage) {
        if (damage!=null) {
            synchronized (DAMAGE) {
                var cached = DAMAGE.get(damage);
                if (cached!=null) return cached;
            }
            var built = new TextureSurface(damage.faces().stream().map(face -> new TextureSurface.Face(
                damageDirection(face.normal()),face.normal(),face.vertices())).toList());
            synchronized (DAMAGE) {
                if (DAMAGE.size()>=64) DAMAGE.clear();
                return DAMAGE.computeIfAbsent(damage, ignored -> built);
            }
        }
        synchronized (HULLS) {
            var cached = HULLS.get(poly);
            if (cached!=null) return cached;
        }
        var built = new TextureSurface(poly.faces().stream().map(face -> {
            var plane = face.plane();
            var normal = new Vec3(plane.x(),plane.y(),plane.z()).normalize();
            var vertices = face.vertices().stream().map(p -> new Vec3(p.x()/16,p.y()/16,p.z()/16)).toList();
            return new TextureSurface.Face(direction(plane),normal,vertices);
        }).toList(),poly.renderBothSides());
        synchronized (HULLS) {
            return HULLS.computeIfAbsent(poly, ignored -> built);
        }
    }

    private static Direction damageDirection(Vec3 normal) {
        // Use the same tie order as Polyhedron.dominant for 45-degree faces after an impact.
        double x = Math.abs(normal.x), y = Math.abs(normal.y), z = Math.abs(normal.z);
        double tolerance = 1e-8;
        if (y>=x-tolerance && y>=z-tolerance) return normal.y>0 ? Direction.UP : Direction.DOWN;
        if (x>=z-tolerance) return normal.x>0 ? Direction.EAST : Direction.WEST;
        return normal.z>0 ? Direction.SOUTH : Direction.NORTH;
    }

    public static Cell polyCell(ModelData data) {
        var poly = data.get(PolyBlockEntity.GEOMETRY);
        var settings = data.get(PolyBlockEntity.TEXTURE_SETTINGS);
        if (poly==null || settings==null || !settings.enabled()) return NO_SURFACE;
        var geometry = surface(poly,data.get(PolyArmorAccess.MESH));
        return new Cell(geometry,settings.material(),true);
    }

    private static Cell read(BlockAndTintGetter world, BlockPos pos) {
        var state = world.getBlockState(pos);
        if (state.getBlock() instanceof PolyBlock) {
            var data = world.getModelData(pos);
            if (data.has(PolyBlockEntity.TEXTURE_SETTINGS)) return polyCell(data);
            // Dedicated servers have no model snapshot or client-side CopycatModel.
            if (!(world.getBlockEntity(pos) instanceof PolyBlockEntity entity) || !entity.connectedTextures()) return NO_SURFACE;
            var poly = entity.visualGeometry();
            var damage = entity instanceof PolyArmorAccess armor ? armor.fireControl$armorDamage() : null;
            var mesh = damage!=null && damage.damaged() ? damage.renderMesh(poly) : null;
            return new Cell(surface(poly,mesh),entity.getMaterial(),true);
        }
        if (state.isAir()) return NO_SURFACE;
        var shape = state.getShape(world,pos);
        if (shape.isEmpty()) return NO_SURFACE;
        var boxes = shape.toAabbs();
        // A single box supplies the edges of full blocks and shaped blocks such as Create's panels.
        if (boxes.size()!=1) return NO_SURFACE;
        var box = boxes.getFirst();
        if (box.minX<0 || box.minY<0 || box.minZ<0 || box.maxX>1 || box.maxY>1 || box.maxZ>1)
            return NO_SURFACE;
        return new Cell(BOXES.computeIfAbsent(box,TextureSurface::box),null,true);
    }

    public static boolean connects(BlockAndTintGetter world, BlockPos from, BlockPos to, Direction face) {
        return connectedCell(world,from,to,face).enabled();
    }

    /** Used when a neighboring material queries this block's appearance. */
    static Cell connectedCell(BlockAndTintGetter world, BlockPos from, BlockPos to, Direction face) {
        if (from==null || to==null) return NO_SURFACE;
        var offset = to.subtract(from);
        if (bit(offset)==0 || face!=null && offset.get(face.getAxis())!=0) return NO_SURFACE;
        var source = read(world,from);
        if (!source.enabled()) return NO_SURFACE;
        if (from.equals(to)) {
            var hasFace = source.surface().patches().stream().anyMatch(patch -> face==null || patch.direction()==face);
            return hasFace ? source : NO_SURFACE;
        }
        var vicinity = new Neighborhood(world,from,source,Map.of());
        boolean matched = false;
        for (var patch : source.surface().patches()) {
            if (face!=null && patch.direction()!=face) continue;
            boolean connected = vicinity.context(patch).connects(offset);
            if (face==null && connected) return vicinity.cell(offset);
            if (face!=null && !connected) return NO_SURFACE;
            matched |= connected;
        }
        return matched ? vicinity.cell(offset) : NO_SURFACE;
    }

    public static final class Neighborhood {
        private record Edge(Direction side, BlockPos offset, Cell cell, Join join) {}
        private record Corner(int edges, int neighbor, int front) {}
        private record Neighbors(Direction projection, int front, List<Edge> edges, List<Corner> corners) {
            Context at(double u, double v, boolean allowPartial) {
                int connected = 0;
                int occluders = front;
                for (var edge : edges) {
                    double along = edge.side().getAxis()==TextureSurface.uAxis(projection) ? v : u;
                    if (!(allowPartial ? edge.join().connectsAt(along) : edge.join().complete())) continue;
                    connected |= bit(edge.offset());
                    if (front!=0 && edge.join().outerAt(along)) occluders |= bit(edge.offset().relative(projection));
                }
                for (var corner : corners) {
                    if ((connected & corner.edges())!=corner.edges()) continue;
                    connected |= corner.neighbor();
                    occluders |= corner.front();
                }
                return new Context(connected,occluders);
            }
        }
        private final BlockAndTintGetter world;
        private final BlockPos pos;
        private final Cell origin;
        private final Map<BlockPos,Cell> overrides;
        private final Map<BlockPos,Cell> cells = new HashMap<>();

        public Neighborhood(BlockAndTintGetter world, BlockPos pos, Cell origin, Map<BlockPos,Cell> overrides) {
            this.world = world;
            this.pos = pos.immutable();
            this.origin = origin;
            this.overrides = overrides;
            cells.put(BlockPos.ZERO,origin);
        }

        private Cell cell(BlockPos offset) {
            return cells.computeIfAbsent(offset, key -> {
                var target = pos.offset(key);
                var changed = overrides.get(target);
                return changed!=null ? changed : read(world,target);
            });
        }

        /** Block appearance can only publish one answer for the whole material face. */
        public Context context(Patch patch) {
            if (!origin.enabled()) return Context.ISOLATED;
            return neighbors(patch).at(.5,.5,false);
        }

        public List<Region> regions(Patch patch) {
            if (!origin.enabled()) return List.of(Region.ISOLATED);
            var neighbors = neighbors(patch);
            var u = bands(neighbors.edges(),TextureSurface.vAxis(patch.direction()));
            var v = bands(neighbors.edges(),TextureSurface.uAxis(patch.direction()));
            var result = new ArrayList<Region>(u.size()*v.size());
            for (var column : u) for (var row : v) {
                var context = neighbors.at(column.midpoint(),row.midpoint(),true);
                result.add(new Region(context,column,row));
            }
            return result;
        }

        private static List<Range> bands(List<Edge> edges, Direction.Axis edgeAxis) {
            var cuts = new TreeSet<Double>();
            for (var edge : edges) {
                if (edge.side().getAxis()!=edgeAxis || edge.join().complete()) continue;
                for (var range : edge.join().coverage()) {
                    if (range.start()>0) cuts.add(range.start());
                    if (range.end()<1) cuts.add(range.end());
                }
            }
            if (cuts.isEmpty()) return List.of(Range.UNIT);
            var bands = new ArrayList<Range>(cuts.size()+1);
            double start = 0;
            for (double cut : cuts) {
                bands.add(new Range(start,cut));
                start = cut;
            }
            bands.add(new Range(start,1));
            return bands;
        }

        private Neighbors neighbors(Patch patch) {
            Direction face = patch.direction();
            var edges = new ArrayList<Edge>(4);
            int front = patch.outerFace() ? bit(BlockPos.ZERO.relative(face)) : 0;
            for (var side : DIRECTIONS) {
                if (side.getAxis()==face.getAxis() || !patch.touches(side)) continue;
                var offset = BlockPos.ZERO.relative(side);
                var cell = cell(offset);
                if (!cell.enabled()) continue;
                var join = origin.surface().join(patch,side,face,cell.surface());
                if (!join.coverage().isEmpty()) edges.add(new Edge(side,offset,cell,join));
            }
            var corners = new ArrayList<Corner>(4);
            for (int i=0;i<edges.size();i++) {
                var first = edges.get(i);
                for (int j=i+1;j<edges.size();j++) {
                    var second = edges.get(j);
                    var corner = corner(first,second,face,patch.outerFace());
                    if (corner!=null) corners.add(corner);
                }
            }
            return new Neighbors(face,front,edges,corners);
        }

        private Corner corner(Edge first, Edge second, Direction face, boolean outer) {
            var a = first.side();
            var b = second.side();
            if (a.getAxis()==b.getAxis()) return null;
            var firstPatch = first.join().atCorner(b);
            var secondPatch = second.join().atCorner(a);
            if (firstPatch==null || secondPatch==null) return null;
            var offset = first.offset().offset(second.offset());
            var diagonal = cell(offset);
            if (!diagonal.enabled()) return null;
            var across = first.cell().surface().join(firstPatch,b,face,diagonal.surface()).atCorner(a.getOpposite());
            if (across==null || second.cell().surface().join(secondPatch,a,face,diagonal.surface()).atCorner(b.getOpposite())!=across)
                return null;
            int front = outer && across.outerFace() ? bit(offset.relative(face)) : 0;
            return new Corner(bit(first.offset()) | bit(second.offset()),bit(offset),front);
        }

        public BlockAndTintGetter view(Context context, BlockState material) {
            return new FilteredBlockAndTintGetter(world, p -> p.equals(pos)
                    || context.visible(p.subtract(pos))) {
                private BlockState copiedState(BlockPos target) {
                    if (target.equals(pos)) return material;
                    var offset = target.subtract(pos);
                    return context.connects(offset) ? cell(offset).material() : null;
                }

                @Override public BlockState getBlockState(BlockPos target) {
                    var copied = copiedState(target);
                    return copied!=null ? copied : super.getBlockState(target);
                }

                @Override public BlockEntity getBlockEntity(BlockPos target) {
                    return copiedState(target)!=null ? null : super.getBlockEntity(target);
                }

                @Override public ModelData getModelData(BlockPos target) {
                    return copiedState(target)!=null ? ModelData.EMPTY : super.getModelData(target);
                }
            };
        }
    }

    private static int bit(BlockPos offset) {
        int x = offset.getX(), y = offset.getY(), z = offset.getZ();
        if (Math.abs(x)>1 || Math.abs(y)>1 || Math.abs(z)>1) return 0;
        return 1 << ((y+1)*9+(z+1)*3+x+1);
    }
}

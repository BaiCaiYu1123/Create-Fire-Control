package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.config.FireControlSettings;
import com.hooya.stabilizedturret.copypoly.Copypoly;
import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import com.hooya.stabilizedturret.copypoly.PolyMenu;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import com.hooya.stabilizedturret.copypoly.geometry.SurfacePlane;
import com.hooya.stabilizedturret.registry.PolyArmorMenus;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** A snapshot of the selected cells and their revisions, owned by the player's active menu. */
public final class ArmorGroupMenu extends PolyMenu {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final int MAX_BLOCKS = ShapeBounds.MAX_BLOCK_SPAN;

    public record Member(BlockPos pos, int revision, boolean vacant) {}
    public record LayoutPreview(List<BlockPos> removing, List<List<Vec3>> outsideFaces, String error) {}

    private record CellEdit(PolyBlockEntity.PreparedDocument document, Set<Polyhedron.Triangle> caps) {}
    private record MaterialEdit(PolyShape document, SurfaceMaterials editedMeshMaterials) {}

    private record Grid(BlockPos origin, ShapeBounds bounds) {
        static Grid from(List<Member> members) {
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (var entry : members) {
                BlockPos pos = entry.pos;
                minX = Math.min(minX, pos.getX());
                minY = Math.min(minY, pos.getY());
                minZ = Math.min(minZ, pos.getZ());
                maxX = Math.max(maxX, pos.getX());
                maxY = Math.max(maxY, pos.getY());
                maxZ = Math.max(maxZ, pos.getZ());
            }
            return new Grid(new BlockPos(minX,minY,minZ),
                new ShapeBounds((maxX-minX+1)*16,(maxY-minY+1)*16,(maxZ-minZ+1)*16));
        }
    }

    private record Snapshot(BlockPos anchor, List<Member> members, Grid grid, PolyShape shape,
                            boolean blueprintLayout, PolyShape importedDraft) {
        int anchorRevision() {
            return members.stream().filter(m -> m.pos.equals(anchor)).findFirst().orElseThrow().revision;
        }

        static Snapshot read(RegistryFriendlyByteBuf buf) {
            BlockPos anchor = buf.readBlockPos();
            boolean placement = buf.readBoolean();
            int count = buf.readVarInt();
            if (count < (placement ? 1 : 2) || count > MAX_BLOCKS) throw invalid("multi_limit");
            var members = new ArrayList<Member>();
            for (int i = 0; i < count; i++) members.add(new Member(buf.readBlockPos(), buf.readVarInt(),
                placement && buf.readBoolean()));
            var grid = new Grid(buf.readBlockPos(), new ShapeBounds(buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));
            ArmorGroupGeometry.requireBlueprintLayout(grid.bounds, members.stream().map(m -> m.pos.subtract(grid.origin)).toList());
            var shape = PolyShape.fromPacked(buf.readVarIntArray(PolyShape.maxPacked(grid.bounds)),grid.bounds);
            var importedDraft = placement && buf.readBoolean()
                ? PolyShape.fromPacked(buf.readVarIntArray(PolyShape.maxPacked(grid.bounds)), grid.bounds) : null;
            return new Snapshot(anchor, List.copyOf(members), grid, shape, placement, importedDraft);
        }

        void write(RegistryFriendlyByteBuf buf) {
            buf.writeBlockPos(anchor);
            buf.writeBoolean(blueprintLayout);
            buf.writeVarInt(members.size());
            for (var member : members) {
                buf.writeBlockPos(member.pos);
                buf.writeVarInt(member.revision);
                if (blueprintLayout) buf.writeBoolean(member.vacant);
            }
            buf.writeBlockPos(grid.origin);
            buf.writeVarInt(grid.bounds.x());
            buf.writeVarInt(grid.bounds.y());
            buf.writeVarInt(grid.bounds.z());
            buf.writeVarIntArray(shape.packed());
            if (blueprintLayout) {
                buf.writeBoolean(importedDraft != null);
                if (importedDraft != null) buf.writeVarIntArray(importedDraft.packed());
            }
        }
    }

    private final Snapshot snapshot;
    private final PolyShape editorMesh;
    private final Level level;
    private final Map<BlockPos,PolyBlockEntity> targets;
    private final UUID groupId;
    private final boolean restoreLegacyBoundary;
    private long lastEdit = Long.MIN_VALUE / 2;

    public ArmorGroupMenu(int id, Inventory inv, RegistryFriendlyByteBuf buf) {
        this(id,inv,Snapshot.read(buf),Map.of(),null,false);
    }

    private ArmorGroupMenu(int id, Inventory inv, Snapshot snapshot, Map<BlockPos,PolyBlockEntity> targets, UUID groupId,
                           boolean restoreLegacyBoundary) {
        super(PolyArmorMenus.GROUP_EDITOR.get(),id,inv,snapshot.anchor,snapshot.shape,snapshot.anchorRevision());
        this.snapshot = snapshot;
        this.editorMesh=snapshot.shape.normalizeDrawnEdges();
        this.targets = Map.copyOf(targets);
        this.level = inv.player.level();
        this.groupId = groupId;
        this.restoreLegacyBoundary = restoreLegacyBoundary;
    }

    public BlockPos origin() { return snapshot.grid.origin; }
    public List<Member> members() { return snapshot.members; }
    public PolyShape importedDraft() { return snapshot.importedDraft; }
    public int vertexLimit() {
        var initial = importedDraft() == null ? document : importedDraft();
        return FireControlSettings.armorGroupVertexLimit(members().size(), initial.editableVertexCount());
    }

    public String vertexLimitError(PolyShape shape) {
        if (!snapshot.blueprintLayout && shape.sameMesh(editorMesh)) return "";
        return vertexLimitError(shape, vertexLimit());
    }

    private static String vertexLimitError(PolyShape shape, int limit) {
        if (shape.editableVertexCount() > limit) return "vertex_limit";
        return ArmorGroupVertexLimits.fitsCells(shape) ? "" : "cell_vertex_limit";
    }

    public static void open(ServerPlayer player, BlockPos pos, int revision) {
        var anchor = requireAnchor(player, pos, revision);
        var id = ArmorGroups.groupOf(player.serverLevel(), anchor);
        if (id == null) throw invalid("multi_single");

        var group = ArmorGroups.members(player, id, pos);
        if (group.size() < 2) throw invalid("multi_single");
        var saved = ArmorGroups.draft(player.serverLevel(), id, group);
        var snapshot = saved == null ? savedLegacySurface(pos, group) : savedSurface(pos, group, saved);
        boolean restoreBoundary = saved == null && snapshot != null
            && !anchor.getPersistentData().getCompound(ArmorGroupSurface.TAG).getBoolean("SavedBoundaryFaces");
        if (snapshot == null) snapshot = buildSnapshot(pos, List.copyOf(group.keySet()), group, null, null);
        if (!present(player, snapshot, group, id, restoreBoundary)) throw invalid("permission");
    }

    private static Snapshot savedLegacySurface(BlockPos anchor, Map<BlockPos, PolyBlockEntity> group) {
        var data = group.get(anchor).getPersistentData().getCompound(ArmorGroupSurface.TAG);
        if (data.isEmpty()) return null;
        try {
            var saved = ArmorGroupDraft.read(data);
            return saved.matches(group) ? savedSurface(anchor, group, saved) : null;
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static Snapshot savedSurface(BlockPos anchor, Map<BlockPos, PolyBlockEntity> group, ArmorGroupDraft saved) {
        var members = group.keySet().stream().sorted(ArmorGroupGeometry.CELL_ORDER)
            .map(pos -> new Member(pos,group.get(pos).revision(),false)).toList();
        return new Snapshot(anchor,members,new Grid(saved.origin(),saved.document().bounds()),saved.document(),false,null);
    }

    public static void openBlueprint(ServerPlayer player, BlockPos pos, int revision, BlockPos alignment, PolyShape draft,
                                     List<BlockPos> layout) {
        requireAnchor(player, pos, revision);
        var bounds = draft.bounds();
        ArmorGroupGeometry.requireBlueprintLayout(bounds, layout);
        if (!bounds.multiBlock() || !layout.contains(alignment)) throw invalid("layout");

        var cells = ArmorGroupGeometry.blueprintCells(draft, layout);
        if (!cells.contains(alignment)) throw invalid("empty_cell");
        if (cells.size() > FireControlSettings.armorMaxEditBlocks()) throw invalid("multi_limit");
        String vertexError = vertexLimitError(draft, FireControlSettings.armorGroupVertexLimit(cells.size(), 0));
        if (!vertexError.isEmpty()) throw invalid(vertexError);
        var grid = new Grid(pos.subtract(alignment), bounds);
        var locations = cells.stream().map(grid.origin::offset).toList();
        var group = new LinkedHashMap<BlockPos, PolyBlockEntity>();
        var scope = scope(player.level(), pos);
        for (var target : locations) {
            requireBlueprintTarget(player, target, scope);
            if (player.level().getBlockState(target).is(Copypoly.POLY.get())
                    && player.level().getBlockEntity(target) instanceof PolyBlockEntity block && !block.isRemoved()) {
                group.put(target, block);
            } else if (!player.level().isEmptyBlock(target)) {
                throw invalid("blueprint_space");
            }
        }

        var snapshot = buildSnapshot(pos, locations, group, grid, draft);
        if (!present(player, snapshot, group, null, false)) throw invalid("permission");
    }

    private static PolyBlockEntity requireAnchor(ServerPlayer player, BlockPos pos, int revision) {
        if (!player.level().mayInteract(player,pos) || !player.mayBuild()) throw invalid("permission");
        if (!player.level().hasChunkAt(pos) || !(player.level().getBlockEntity(pos) instanceof PolyBlockEntity anchor)
                || anchor.isRemoved() || anchor.revision() != revision)
            throw invalid("changed");
        return anchor;
    }

    private static void requireBlueprintTarget(ServerPlayer player, BlockPos pos, Object expectedScope) {
        var level = player.level();
        if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)
                || !level.hasChunkAt(pos) || scope(level, pos) != expectedScope)
            throw invalid("blueprint_unloaded");
        if (!level.mayInteract(player, pos)) throw invalid("permission");
    }

    private static ArmorDamage damage(PolyBlockEntity be) {
        return ((PolyArmorAccess)be).fireControl$armorDamage();
    }

    private static Snapshot buildSnapshot(BlockPos anchor, List<BlockPos> locations, Map<BlockPos,PolyBlockEntity> group,
                                          Grid placementGrid, PolyShape importedDraft) {
        var members = locations.stream().sorted(ArmorGroupGeometry.CELL_ORDER).map(pos -> {
            var block = group.get(pos);
            return block == null ? new Member(pos, 0, true)
                : new Member(pos, block.revision(), false);
        }).toList();
        var grid = placementGrid == null ? Grid.from(members) : placementGrid;
        var occupied = new LinkedHashSet<BlockPos>();
        group.keySet().forEach(pos -> occupied.add(pos.subtract(grid.origin)));
        var cells = new ArrayList<ArmorGroupGeometry.Cell>();
        var styles = new ArrayList<FaceAppearance.Surface>();
        var strokes = new LinkedHashMap<UUID, List<SurfaceMaterials.WorldSection>>();
        boolean hasMaterialLayer=false;
        for (var member : members) {
            if (member.vacant) continue;
            PolyBlockEntity be = group.get(member.pos);
            ArmorDamage current = damage(be);
            var offset = member.pos.subtract(grid.origin);
            var origin=Vec3.atLowerCornerOf(offset);
            styles.addAll(current.appearanceSurfaces(be.document(),origin));
            hasMaterialLayer|=current.hasMaterialLayer(be.document());
            for (var stroke : current.materialStrokes(be.document(),origin))
                strokes.computeIfAbsent(stroke.id(),id -> new ArrayList<>()).addAll(stroke.sections());
            cells.add(new ArmorGroupGeometry.Cell(offset,
                    ArmorGroupSurface.withoutInternalCaps(be,current,offset,occupied), current.controlsWithoutHoles(be.document()),
                    !current.closedSolid(be.poly())));
        }
        var joined=ArmorGroupGeometry.join(grid.bounds,cells);
        if (hasMaterialLayer) {
            var paths=strokes.entrySet().stream().map(stroke -> new SurfaceMaterials.WorldStroke(stroke.getKey(),stroke.getValue())).toList();
            joined=joined.withProjectedMaterials(paths,styles,Vec3.ZERO);
        } else {
            joined=joined.withFaceAppearances(styles,Vec3.ZERO);
        }
        joined=joined.normalizeDrawnEdges();
        return new Snapshot(anchor, members, grid, joined,
            placementGrid != null, importedDraft);
    }

    private static boolean present(ServerPlayer player, Snapshot snapshot, Map<BlockPos,PolyBlockEntity> group, UUID groupId,
                                   boolean restoreLegacyBoundary) {
        // Members and both packed graphs are bounded by their codecs. NeoForge
        // transports this larger snapshot in the advanced open-screen payload.
        return player.openMenu(new SimpleMenuProvider((id, inv, p) ->
            new ArmorGroupMenu(id,inv,snapshot,group,groupId,restoreLegacyBoundary),
            Component.translatable("screen.create_fire_control.polyhedron.multi_title")), snapshot::write).isPresent();
    }

    private Map<BlockPos,PolyBlockEntity> checkCurrent(ServerPlayer player) {
        if (player.containerMenu != this || !stillValid(player)) throw invalid("permission");
        if (members().size() > FireControlSettings.armorMaxEditBlocks()) throw invalid("multi_limit");
        long tick = level.getGameTime();
        if (tick - lastEdit < 4) throw invalid("busy");
        lastEdit = tick;
        return requireMatchingGroup(player, Set.of());
    }

    private Map<BlockPos,PolyBlockEntity> requireMatchingGroup(ServerPlayer player, Set<BlockPos> placing) {
        if (snapshot.blueprintLayout) {
            Object expectedScope = scope(level, pos);
            for (var member : members()) {
                requireBlueprintTarget(player, member.pos, expectedScope);
                if (member.vacant) {
                    if (!placing.contains(member.pos) && !level.isEmptyBlock(member.pos)) throw invalid("blueprint_space");
                } else {
                    var block = targets.get(member.pos);
                    if (level.getBlockEntity(member.pos) != block || block.isRemoved() || block.revision() != member.revision)
                        throw invalid("changed");
                }
            }
            return targets;
        }
        var live = ArmorGroups.members(player, groupId, pos);
        if (!live.equals(targets)) throw invalid("changed");
        for (var member : members()) if (live.get(member.pos).revision() != member.revision) throw invalid("changed");
        return live;
    }

    public String apply(ServerPlayer player, int[] packed) {
        return apply(player,packed,false);
    }

    public String apply(ServerPlayer player, int[] packed, boolean confirmed) {
        try {
            var live = checkCurrent(player);
            for (var block : live.values()) if (!block.canBeginEdit()) return "busy";

            var draft = PolyShape.fromPacked(packed,document.bounds());
            boolean restore = restoreLegacyBoundary && draft.equals(document);
            if (!confirmed && !restore && draft.equals(document)) return "";
            if (!snapshot.blueprintLayout && !restore && draft.sameMesh(editorMesh) && !draft.equals(editorMesh)) {
                commitMaterials(player,live,draft);
                return "";
            }
            String vertexError = vertexLimitError(draft);
            if (!vertexError.isEmpty()) return vertexError;
            draft = draft.normalizeDrawnEdges().repairForApply();
            if (!confirmed && !restore && draft.equals(document)) return "";
            var plans = planDraft(draft,confirmed || restore);
            commit(player,live,draft,plans);
            return "";
        } catch (IllegalArgumentException rejected) {
            LOGGER.debug("Armor group edit at {} rejected: {}",pos,rejected.getMessage(),rejected);
            return rejected.getMessage()!=null ? rejected.getMessage() : "save_failed";
        } catch (RuntimeException failure) {
            LOGGER.error("Failed to save armor group at {}",pos,failure);
            return "save_failed";
        }
    }

    /** Per-cell save planning uses only the immutable menu layout and draft. */
    public LayoutPreview previewLayout(PolyShape shape) {
        if (shape.equals(document) || !snapshot.blueprintLayout && shape.sameMesh(editorMesh))
            return new LayoutPreview(List.of(),List.of(),"");
        var draft = shape.normalizeDrawnEdges().repairForApply();
        try {
            var plans = planDraft(draft,true);
            return new LayoutPreview(members().stream().filter(member -> !member.vacant && !plans.containsKey(member.pos))
                .map(member -> member.pos.subtract(origin())).toList(),List.of(),"");
        } catch (IllegalArgumentException rejected) {
            var outside = "multi_outside".equals(rejected.getMessage())
                ? ArmorGroupSurface.outsideFaces(draft.uncheckedGeometry(),offsets()) : List.<List<Vec3>>of();
            return new LayoutPreview(List.of(),outside,rejected.getMessage());
        }
    }

    private List<BlockPos> offsets() {
        return members().stream().map(member -> member.pos.subtract(origin())).toList();
    }

    private Map<BlockPos,CellEdit> planDraft(PolyShape draft, boolean allowSurface) {
        if (allowSurface) {
            try {
                draft.compile();
            } catch (IllegalArgumentException unfinished) {
                return planSurface(draft);
            }
        }
        return planSolid(draft);
    }

    private Map<BlockPos,CellEdit> planSolid(PolyShape draft) {
        var slices = ArmorGroupGeometry.cut(draft,offsets());
        var loose = ArmorGroupGeometry.looseControls(draft);
        var edits = new LinkedHashMap<BlockPos,CellEdit>();
        for (var member : members()) {
            var offset = member.pos.subtract(origin());
            var slice = slices.get(offset);
            if (slice != null) {
                edits.put(member.pos,prepareCell(slice.document(),null,Set.of()));
            } else if (!member.vacant && !loose.isEmpty()) {
                var controls = ArmorGroupGeometry.cellControls(loose,offset);
                if (controls.editableVertexCount() > 0) edits.put(member.pos,prepareCell(controls,List.of(),Set.of()));
            }
        }
        return edits;
    }

    private Map<BlockPos,CellEdit> planSurface(PolyShape draft) {
        var cells = ArmorGroupSurface.cut(draft,offsets());
        var edits = new LinkedHashMap<BlockPos,CellEdit>();
        for (var member : members()) {
            var cell = cells.get(member.pos.subtract(origin()));
            if (!cell.empty() && (!member.vacant || cell.hasSurface()))
                edits.put(member.pos,prepareCell(cell.document(),cell.collision(),cell.caps()));
        }
        return edits;
    }

    private static CellEdit prepareCell(PolyShape document, List<Polyhedron.Box> collision, Set<Polyhedron.Triangle> caps) {
        return new CellEdit(PolyBlockEntity.prepareDocument(document,collision!=null,collision),caps);
    }

    private void commitMaterials(ServerPlayer player,Map<BlockPos,PolyBlockEntity> live,PolyShape draft) {
        boolean paintChanged=!draft.samePaint(editorMesh);
        var styles=paintChanged ? draft.appearanceSurfaces(Vec3.ZERO) : List.<FaceAppearance.Surface>of();
        var strokes=draft.materialStrokes(Vec3.ZERO);
        var changes=new LinkedHashMap<BlockPos,MaterialEdit>();
        for (var member : members()) {
            var block=live.get(member.pos);
            var old=block.document();
            var cell=member.pos.subtract(origin());
            var offset=Vec3.atLowerCornerOf(cell);
            var bounds=new AABB(cell).inflate(SurfacePlane.PIXEL_ROUNDING);
            var localStyles=styles.stream().filter(style -> style.intersects(bounds)).toList();
            var next=paintChanged ? old.withProjectedMaterials(strokes,localStyles,offset) : old.withProjectedStrokes(strokes,offset);
            var damage=damage(block);
            var edited=damage.usesBaseGeometry() ? null : damage.prepareEditedMaterials(old,strokes,localStyles,offset,paintChanged);
            if (next!=old || edited!=null) changes.put(member.pos,new MaterialEdit(next,edited));
        }
        revalidate(player,Set.of());
        var changedBlocks=new ArrayList<PolyBlockEntity>();
        for (var member : members()) {
            var block=live.get(member.pos);
            boolean migrated=ArmorGroupSurface.migrateLegacyCaps(block);
            var edit=changes.get(member.pos);
            if (edit!=null) {
                block.stageMaterialDocument(edit.document);
                if (edit.editedMeshMaterials!=null) damage(block).stageEditedMaterials(edit.editedMeshMaterials);
            }
            if (edit!=null || migrated) changedBlocks.add(block);
        }
        ArmorGroups.storeDraft(player.serverLevel(),groupId,ArmorGroupDraft.capture(origin(),draft,live));
        changedBlocks.forEach(PolyBlockEntity::publishMaterialChange);
    }

    private void commit(ServerPlayer player, Map<BlockPos,PolyBlockEntity> live, PolyShape draft, Map<BlockPos,CellEdit> plans) {
        var creating = new LinkedHashMap<BlockPos,PolyBlockEntity.PreparedDocument>();
        var removing = new LinkedHashSet<PolyBlockEntity>();
        for (var member : members()) {
            var edit = plans.get(member.pos);
            if (member.vacant) {
                if (edit != null) creating.put(member.pos,edit.document);
            } else if (edit == null) {
                removing.add(live.get(member.pos));
            }
        }

        var changes = ArmorBlueprintPlacement.stage(player,creating,removing,
            () -> revalidate(player,Set.of()), () -> revalidate(player,creating.keySet()));
        var kept = new LinkedHashMap<BlockPos,PolyBlockEntity>();
        for (var entry : plans.entrySet()) {
            var pos = entry.getKey();
            var edit = entry.getValue();
            var block = live.get(pos);
            if (block == null) {
                block = changes.placed().get(pos);
            } else {
                block.stageDocument(edit.document);
                damage(block).clearEditedMesh();
            }
            block.getPersistentData().remove(ArmorGroupSurface.TAG);
            if (!edit.caps.isEmpty()) ArmorGroupSurface.storeCaps(block,edit.caps);
            kept.put(pos,block);
        }
        var membershipUpdates = ArmorGroups.cellsRemoved(player.serverLevel(),removing);
        if (kept.size() >= 2) {
            var id = groupId != null ? groupId : ArmorGroups.groupOf(player.serverLevel(),kept.values().iterator().next());
            if (id != null) ArmorGroups.storeDraft(player.serverLevel(),id,ArmorGroupDraft.capture(origin(),draft,kept));
        }

        kept.values().forEach(PolyBlockEntity::publishGeometryChange);
        for (var block : membershipUpdates) if (!kept.containsKey(block.getBlockPos())) block.notifyUpdate();
        changes.publish().run();
    }

    private void revalidate(ServerPlayer player, Set<BlockPos> placing) {
        if (player.containerMenu != this || !stillValid(player)) throw invalid("permission");
        requireMatchingGroup(player,placing);
    }

    static Object scope(Level level, BlockPos pos) {
        return ModList.get().isLoaded("sable") ? SableScope.at(level,pos) : null;
    }

    private static final class SableScope {
        static Object at(Level level, BlockPos pos) {
            return dev.ryanhcode.sable.Sable.HELPER.getContaining(level,pos);
        }
    }

    private static IllegalArgumentException invalid(String reason) { return new IllegalArgumentException(reason); }
}

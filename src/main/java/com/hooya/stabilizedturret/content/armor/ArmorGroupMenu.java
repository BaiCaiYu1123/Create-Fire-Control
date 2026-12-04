package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.config.FireControlSettings;
import com.hooya.stabilizedturret.copypoly.Copypoly;
import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import com.hooya.stabilizedturret.copypoly.PolyMenu;
import com.hooya.stabilizedturret.copypoly.PolyPackets;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import com.hooya.stabilizedturret.registry.PolyArmorMenus;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.chat.Component;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A snapshot of the connected cells and their revisions, owned by the player's active menu. */
public final class ArmorGroupMenu extends PolyMenu {
    public static final int MAX_BLOCKS = ShapeBounds.MAX_BLOCK_SPAN;

    public record Member(BlockPos pos, int revision, boolean vacant) {}

    private record Removal(PolyBlockEntity block, List<ItemStack> refunds) {}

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
            var grid = placement ? new Grid(buf.readBlockPos(), new ShapeBounds(buf.readVarInt(), buf.readVarInt(), buf.readVarInt()))
                : Grid.from(members);
            var shape = PolyShape.fromPacked(buf.readVarIntArray(PolyShape.maxPacked(grid.bounds)),grid.bounds);
            buf.readBoolean(); // Former repair flag, retained for the menu packet layout.
            var importedDraft = placement && buf.readBoolean()
                ? PolyShape.fromPacked(buf.readVarIntArray(PolyShape.maxPacked(grid.bounds)), grid.bounds) : null;
            return new Snapshot(anchor, List.copyOf(members), grid, shape, placement, importedDraft);
        }

        void write(RegistryFriendlyByteBuf buf, int[] data) {
            buf.writeBlockPos(anchor);
            buf.writeBoolean(blueprintLayout);
            buf.writeVarInt(members.size());
            for (var member : members) {
                buf.writeBlockPos(member.pos);
                buf.writeVarInt(member.revision);
                if (blueprintLayout) buf.writeBoolean(member.vacant);
            }
            if (blueprintLayout) {
                buf.writeBlockPos(grid.origin);
                buf.writeVarInt(grid.bounds.x());
                buf.writeVarInt(grid.bounds.y());
                buf.writeVarInt(grid.bounds.z());
            }
            buf.writeVarIntArray(data);
            buf.writeBoolean(false);
            if (blueprintLayout) {
                buf.writeBoolean(importedDraft != null);
                if (importedDraft != null) buf.writeVarIntArray(importedDraft.packed());
            }
        }
    }

    private final Snapshot snapshot;
    private final Level level;
    private final Map<BlockPos,PolyBlockEntity> targets;
    private final int selectionLimit;
    private long lastEdit = Long.MIN_VALUE / 2;

    public ArmorGroupMenu(int id, Inventory inv, RegistryFriendlyByteBuf buf) {
        this(id,inv,Snapshot.read(buf),Map.of());
    }

    private ArmorGroupMenu(int id, Inventory inv, Snapshot snapshot, Map<BlockPos,PolyBlockEntity> targets) {
        super(PolyArmorMenus.GROUP_EDITOR.get(),id,inv,snapshot.anchor,snapshot.shape,snapshot.anchorRevision());
        this.snapshot = snapshot;
        this.targets = Map.copyOf(targets);
        this.level = inv.player.level();
        this.selectionLimit = FireControlSettings.armorMaxEditBlocks();
    }

    public BlockPos origin() { return snapshot.grid.origin; }
    public List<Member> members() { return snapshot.members; }
    public PolyShape importedDraft() { return snapshot.importedDraft; }

    public static void open(ServerPlayer player, BlockPos pos, int revision) {
        requireAnchor(player, pos, revision);

        if(openSavedSurface(player,pos))return;
        var group = collect(player, pos, null, FireControlSettings.armorMaxEditBlocks());
        if (group.size() < 2) throw invalid("multi_single");
        var snapshot = buildSnapshot(pos, List.copyOf(group.keySet()), group, null, null);
        if (!present(player,snapshot,group,checkedData(snapshot))) throw invalid("permission");
    }

    private static boolean openSavedSurface(ServerPlayer player,BlockPos anchor){
        var be=(PolyBlockEntity)player.level().getBlockEntity(anchor);
        var data=be.getPersistentData().getCompound(ArmorGroupSurface.TAG);
        if(data.isEmpty())return false;
        try{
            int[] size=data.getIntArray("Bounds"),revisions=data.getIntArray("Revisions");
            long[] positions=data.getLongArray("Members");
            if(size.length!=3||positions.length<2||positions.length>FireControlSettings.armorMaxEditBlocks()||revisions.length!=positions.length)return false;
            var bounds=new ShapeBounds(size[0],size[1],size[2]);
            var draft=PolyShape.fromPacked(data.getIntArray("Graph"),bounds);
            var group=new LinkedHashMap<BlockPos,PolyBlockEntity>();
            var members=new ArrayList<Member>();
            Object expectedScope=scope(player.level(),anchor);
            for(int i=0;i<positions.length;i++){
                var pos=BlockPos.of(positions[i]);
                requireBlueprintTarget(player,pos,expectedScope);
                if(!(player.level().getBlockEntity(pos) instanceof PolyBlockEntity block)||block.revision()!=revisions[i])return false;
                members.add(new Member(pos,revisions[i],false));group.put(pos,block);
            }
            if(!group.containsKey(anchor))return false;
            var grid=new Grid(BlockPos.of(data.getLong("Origin")),bounds);
            var snapshot=new Snapshot(anchor,List.copyOf(members),grid,draft,true,null);
            if(!present(player,snapshot,group,checkedData(snapshot)))throw invalid("permission");
            return true;
        }catch(IllegalArgumentException malformed){return false;}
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
        if (!FireControlSettings.allowsArmorVertices(0, draft.vertices().size())) throw invalid("vertex_limit");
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
        if (!present(player, snapshot, group, checkedData(snapshot))) throw invalid("permission");
    }

    private static void requireAnchor(ServerPlayer player, BlockPos pos, int revision) {
        if (!player.level().mayInteract(player,pos) || !player.mayBuild()) throw invalid("permission");
        if (!(player.level().getBlockEntity(pos) instanceof PolyBlockEntity anchor) || anchor.revision() != revision)
            throw invalid("changed");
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
        var members = locations.stream().map(pos -> {
            var block = group.get(pos);
            return block == null ? new Member(pos, 0, true)
                : new Member(pos, block.revision(), false);
        }).toList();
        var grid = placementGrid == null ? Grid.from(members) : placementGrid;
        var cells = new ArrayList<ArmorGroupGeometry.Cell>();
        for (var member : members) {
            if (member.vacant) continue;
            PolyBlockEntity be = group.get(member.pos);
            ArmorDamage current = damage(be);
            cells.add(new ArmorGroupGeometry.Cell(member.pos.subtract(grid.origin),
                    current.meshWithoutHoles(be.poly()), current.controlsWithoutHoles(be.document()),
                    !current.closedSolid(be.poly())));
        }
        return new Snapshot(anchor, members, grid, ArmorGroupGeometry.join(grid.bounds,cells),
            placementGrid != null, importedDraft);
    }

    private static int[] checkedData(Snapshot snapshot) {
        int[] data = snapshot.shape.packed();
        int bytes = 10 + VarInt.getByteSize(snapshot.members.size()) + packedGraphBytes(data);
        for (var member : snapshot.members) bytes += 8 + VarInt.getByteSize(member.revision);
        if (snapshot.blueprintLayout) {
            bytes += 9 + snapshot.members.size() + VarInt.getByteSize(snapshot.grid.bounds.x())
                + VarInt.getByteSize(snapshot.grid.bounds.y()) + VarInt.getByteSize(snapshot.grid.bounds.z());
        }
        if (snapshot.importedDraft != null) bytes += packedGraphBytes(snapshot.importedDraft.packed());
        if (bytes > MAX_OPEN_BYTES) throw invalid("multi_complex");
        return data;
    }

    private static boolean present(ServerPlayer player,Snapshot snapshot,Map<BlockPos,PolyBlockEntity> group,int[] data) {
        return player.openMenu(new SimpleMenuProvider((id, inv, p) -> new ArmorGroupMenu(id,inv,snapshot,group),
            Component.translatable("screen.create_fire_control.polyhedron.multi_title")), buf -> snapshot.write(buf,data)).isPresent();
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
        // A full selection stays fixed even if connected blocks outside it change.
        var live = collect(player, pos, targets.size() == selectionLimit ? targets.keySet() : null, selectionLimit);
        if (!live.equals(targets)) throw invalid("changed");
        for (var member : members()) if (live.get(member.pos).revision() != member.revision) throw invalid("changed");
        return live;
    }

    public String apply(ServerPlayer player, int[] packed) {
        return apply(player,packed,false);
    }
    public String apply(ServerPlayer player, int[] packed,boolean confirmed) {
        try {
            var live = checkCurrent(player);
            for (var be : live.values()) if (!be.canBeginEdit()) return "busy";

            var draft = PolyShape.fromPacked(packed,document.bounds());
            int originalCount = importedDraft() == null ? document.vertices().size() : importedDraft().vertices().size();
            if (!FireControlSettings.allowsArmorVertices(originalCount, draft.vertices().size())) return "vertex_limit";
            draft = draft.repairForApply();
            if(confirmed)return applySurface(player,live,draft);
            if (draft.equals(document)) return "";
            var slices = ArmorGroupGeometry.cut(draft,members().stream().map(m -> m.pos.subtract(origin())).toList());
            var commits = new ArrayList<Runnable>();
            var notifications = new ArrayList<Runnable>();
            var emptyCells = new ArrayList<PolyBlockEntity>();
            var creations = new LinkedHashMap<BlockPos, PolyShape>();
            for (var member : members()) {
                var be = live.get(member.pos);
                var slice = slices.get(member.pos.subtract(origin()));
                if (member.vacant) {
                    if (slice != null) {
                        var next = slice.document();
                        PolyMenu.requireOpenableDocument(next);
                        next.compile();
                        creations.put(member.pos, next);
                    }
                    continue;
                }
                if (slice == null) {
                    emptyCells.add(be);
                    continue;
                }
                var armor = (PolyArmorAccess)be;
                if (armor.fireControl$armorDamage().damaged()) {
                    commits.add(() -> armor.fireControl$armorDamage().installKeepingHoles(slice.mesh(), false));
                    notifications.add(armor::fireControl$armorChanged);
                } else {
                    var next = slice.document();
                    PolyMenu.requireOpenableDocument(next);
                    next.compile();
                    commits.add(() -> be.stageDocument(next));
                    notifications.add(be::publishGeometryChange);
                }
            }
            var removals = emptyCells.stream().map(be -> prepareRemoval(player, be)).toList();
            if (!removals.isEmpty()) {
                // Protection and loot callbacks may change a member while planning the edit.
                if (player.containerMenu != this || !stillValid(player)) return "permission";
                requireMatchingGroup(player, Set.of());
            }
            if (!creations.isEmpty()) {
                notifications.add(ArmorBlueprintPlacement.place(player, creations, () -> {
                    if (player.containerMenu != this || !stillValid(player)) throw invalid("permission");
                    requireMatchingGroup(player, creations.keySet());
                }));
            }
            commits.forEach(Runnable::run);
            boolean removedAll = true;
            for (var removal : removals) {
                if (!removeCell(player, removal)) removedAll = false;
            }
            notifications.forEach(Runnable::run);
            if(level.getBlockEntity(pos) instanceof PolyBlockEntity anchor){
                anchor.getPersistentData().remove(ArmorGroupSurface.TAG);anchor.setChanged();
            }
            return removedAll ? "" : "changed";
        } catch (IllegalArgumentException rejected) {
            return rejected.getMessage();
        }
    }

    private String applySurface(ServerPlayer player,Map<BlockPos,PolyBlockEntity> live,PolyShape draft){
        checkedData(new Snapshot(pos, members(), snapshot.grid, draft, true, null));
        var cells=ArmorGroupSurface.cut(draft,members().stream().map(m->m.pos.subtract(origin())).toList());
        var creations=new LinkedHashMap<BlockPos,PolyShape>();
        var collision=new LinkedHashMap<BlockPos,List<Polyhedron.Box>>();
        cells.values().forEach(cell -> PolyMenu.requireOpenableDocument(cell.document()));
        for(var member:members())if(member.vacant){
            var cell=cells.get(member.pos.subtract(origin()));
            if(!cell.document().baseFaces().isEmpty()||!cell.collision().isEmpty()){
                creations.put(member.pos,cell.document());collision.put(member.pos,cell.collision());
            }
        }
        Runnable publishNew=()->{};
        if(!creations.isEmpty())publishNew=ArmorBlueprintPlacement.place(player,creations,()->{
            if(player.containerMenu!=this||!stillValid(player))throw invalid("permission");
            requireMatchingGroup(player,creations.keySet());
        },true,collision);
        var committed=new ArrayList<PolyBlockEntity>();
        for(var member:members()){
            var block=live.get(member.pos);
            if(block==null&&creations.containsKey(member.pos))block=(PolyBlockEntity)level.getBlockEntity(member.pos);
            if(block==null)continue;
            var cell=cells.get(member.pos.subtract(origin()));
            ((PolyArmorAccess)block).fireControl$armorDamage().clearEditedMesh();
            block.stageDocument(cell.document(),true,cell.collision());
            block.getPersistentData().remove(ArmorGroupSurface.TAG);
            committed.add(block);
        }
        var metadata=new CompoundTag();
        metadata.putIntArray("Bounds",new int[]{draft.bounds().x(),draft.bounds().y(),draft.bounds().z()});
        metadata.putLong("Origin",origin().asLong());
        metadata.putIntArray("Graph",draft.packed());
        metadata.putLongArray("Members",committed.stream().mapToLong(block->block.getBlockPos().asLong()).toArray());
        metadata.putIntArray("Revisions",committed.stream().mapToInt(PolyBlockEntity::revision).toArray());
        // Every member can reopen the same confirmed surface without losing its original cuts.
        for(var block:committed)block.getPersistentData().put(ArmorGroupSurface.TAG,metadata.copy());
        committed.forEach(PolyBlockEntity::publishGeometryChange);
        publishNew.run();
        return "";
    }

    private static Removal prepareRemoval(ServerPlayer player, PolyBlockEntity be) {
        var level = player.serverLevel();
        var pos = be.getBlockPos();
        var state = be.getBlockState();
        var event = new BlockEvent.BreakEvent(level, pos, state, player);
        if (NeoForge.EVENT_BUS.post(event).isCanceled()) throw invalid("permission");
        if (player.isCreative()) return new Removal(be, List.of());

        var refunds = new ArrayList<>(Block.getDrops(state, level, pos, be, player, ItemStack.EMPTY));
        if (!be.getConsumedItem().isEmpty()) refunds.add(be.getConsumedItem().copy());
        return new Removal(be, refunds);
    }

    private static boolean removeCell(ServerPlayer player, Removal removal) {
        var be = removal.block();
        var level = player.serverLevel();
        var pos = be.getBlockPos();
        if (level.getBlockEntity(pos) != be) return false;

        // Create normally drops the paid material in onRemove. Route it through the inventory once.
        ItemStack material = be.getConsumedItem();
        be.setConsumedItem(ItemStack.EMPTY);
        if (!level.destroyBlock(pos, false, player)) {
            if (level.getBlockEntity(pos) == be) be.setConsumedItem(material);
            return false;
        }
        for (var stack : removal.refunds()) player.getInventory().placeItemBackInInventory(stack);
        return true;
    }

    private static Map<BlockPos,PolyBlockEntity> collect(ServerPlayer player, BlockPos anchor, @Nullable Set<BlockPos> selection, int limit) {
        Level level = player.level();
        var result = new LinkedHashMap<BlockPos,PolyBlockEntity>();
        var queue = new ArrayDeque<BlockPos>();
        var seen = new HashSet<BlockPos>();
        queue.add(anchor);
        Object scope = scope(level,anchor);
        while (!queue.isEmpty() && result.size() < limit) {
            BlockPos pos = queue.remove();
            if ((selection != null && !selection.contains(pos)) || !seen.add(pos) || !level.hasChunkAt(pos)
                    || !(level.getBlockEntity(pos) instanceof PolyBlockEntity block)
                    || block.isRemoved() || scope(level,pos) != scope) continue;
            if (!level.mayInteract(player,pos)) throw invalid("permission");
            result.put(pos,block);
            for (Direction side : Direction.values()) queue.add(pos.relative(side));
        }
        return result;
    }

    private static Object scope(Level level, BlockPos pos) {
        return ModList.get().isLoaded("sable") ? SableScope.at(level,pos) : null;
    }

    private static final class SableScope {
        static Object at(Level level, BlockPos pos) {
            return dev.ryanhcode.sable.Sable.HELPER.getContaining(level,pos);
        }
    }

    private static IllegalArgumentException invalid(String reason) { return new IllegalArgumentException(reason); }
}

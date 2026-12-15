package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.FireControlSettings;
import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import com.simibubi.create.AllItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.UnaryOperator;

/** The level saves each roster once; a block marker prevents a replacement from inheriting it. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class ArmorGroups extends SavedData {
    private static final String MARKER = "FireControlArmorGroup";
    public static final String SYNC_GROUP = "ArmorGroupId";
    private static final Factory<ArmorGroups> FACTORY = new Factory<>(ArmorGroups::new, ArmorGroups::load);
    private static final Map<Player, Selection> ACTIVE = new WeakHashMap<>();
    private static final ThreadLocal<Set<PolyBlockEntity>> DEFERRED_REMOVALS = new ThreadLocal<>();
    private final Map<UUID, Set<BlockPos>> rosters = new HashMap<>();
    private final Map<UUID, ArmorGroupDraft> drafts = new HashMap<>();

    public enum Edit { MERGE, TOGGLE_SPLIT, SPLIT }

    private record Selection(ServerLevel level, int slot, @Nullable UUID group, @Nullable PolyBlockEntity first,
                             Set<BlockPos> split) {
        Selection(ServerLevel level, int slot, @Nullable UUID group, @Nullable PolyBlockEntity first) {
            this(level, slot, group, first, Set.of());
        }

        boolean valid(Player player) {
            return player.isAlive() && player.level() == level && player.getInventory().selected == slot
                && AllItems.WRENCH.isIn(player.getMainHandItem());
        }
    }

    private static ArmorGroups get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(FACTORY, "create_fire_control_armor_groups");
    }

    private static void select(Player player, ServerLevel level, PolyBlockEntity block) {
        var pos = block.getBlockPos();
        var groups = get(level);
        try {
            UUID group = groups.find(block);
            if (group != null) {
                var members = groups.resolve(player, level, group, pos);
                ACTIVE.put(player, new Selection(level, player.getInventory().selected, group, null));
                message(player, "selected", members.size());
                return;
            }
            var active = ACTIVE.get(player);
            if (active != null && !active.valid(player)) active = null;
            var roster = active == null || active.group == null ? null : groups.rosters.get(active.group);
            if (roster != null) {
                groups.addMember(player, level, active.group, roster.iterator().next(), block);
                return;
            }
            var first = active == null ? null : active.first;
            if (first == null || first.isRemoved() || groups.find(first) != null) {
                ACTIVE.put(player, new Selection(level, player.getInventory().selected, null, block));
                message(player, "pending", 0);
                return;
            }
            if (first == block) return;
            groups.create(player, level, first, block);
        } catch (IllegalArgumentException rejected) {
            report(player, rejected);
        }
    }

    public static void edit(ServerPlayer player, BlockPos pos, Edit edit) {
        var level = player.serverLevel();
        if (!AllItems.WRENCH.isIn(player.getMainHandItem()) || !canSelect(player, level, pos)
                || !(level.getBlockEntity(pos) instanceof PolyBlockEntity block) || block.isRemoved()) return;
        var groups = get(level);
        var clicked = groups.find(block);
        var active = ACTIVE.get(player);
        if (active != null && !active.valid(player)) active = null;
        try {
            if (clicked == null) throw new IllegalArgumentException("multi_single");
            switch (edit) {
                case MERGE -> groups.merge(player, level, active, clicked, pos);
                case TOGGLE_SPLIT -> groups.toggleSplit(player, level, active, clicked, pos);
                case SPLIT -> groups.split(player, level, active, clicked, pos);
            }
        } catch (IllegalArgumentException rejected) {
            report(player, rejected);
        }
    }

    private void merge(ServerPlayer player, ServerLevel level, @Nullable Selection active, UUID clicked, BlockPos pos) {
        var currentId = active == null ? null : active.group;
        if (currentId == null || !rosters.containsKey(currentId)) throw new IllegalArgumentException("group_select_first");
        if (currentId.equals(clicked)) throw new IllegalArgumentException("group_already_selected");

        var current = resolve(player, level, currentId, rosters.get(currentId).iterator().next());
        var added = resolve(player, level, clicked, pos);
        if (current.size() + added.size() > FireControlSettings.armorMaxEditBlocks())
            throw new IllegalArgumentException("multi_limit");
        requireSameScope(level, current.keySet().iterator().next(), pos);
        for (var member : added.keySet()) requireSpan(current.keySet(), member);
        current.putAll(added);
        rosters.remove(clicked);
        drafts.remove(clicked);
        setRoster(currentId, current.keySet(), current);
        ACTIVE.put(player, new Selection(level, player.getInventory().selected, currentId, null));
        added.values().forEach(PolyBlockEntity::notifyUpdate);
        message(player, "merged", current.size());
    }

    private void toggleSplit(ServerPlayer player, ServerLevel level, @Nullable Selection active, UUID clicked, BlockPos pos) {
        resolve(player, level, clicked, pos);
        var selected = new LinkedHashSet<BlockPos>();
        if (active != null && clicked.equals(active.group)) selected.addAll(active.split);
        selected.retainAll(rosters.get(clicked));
        if (!selected.add(pos)) selected.remove(pos);
        ACTIVE.put(player, new Selection(level, player.getInventory().selected, clicked, null, Set.copyOf(selected)));
        message(player, "split_selected", selected.size());
    }

    private void split(ServerPlayer player, ServerLevel level, @Nullable Selection active, UUID clicked, BlockPos pos) {
        if (active == null || !clicked.equals(active.group)) throw new IllegalArgumentException("group_split_size");
        var members = resolve(player, level, clicked, pos);
        var remaining = new LinkedHashSet<>(members.keySet());
        if (!remaining.containsAll(active.split)) throw new IllegalArgumentException("changed");
        remaining.removeAll(active.split);
        if (active.split.size() < 2 || remaining.isEmpty()) throw new IllegalArgumentException("group_split_size");

        var newId = UUID.randomUUID();
        setRoster(clicked, remaining, members);
        setRoster(newId, active.split, members);
        ACTIVE.put(player, new Selection(level, player.getInventory().selected, newId, null));
        members.values().forEach(PolyBlockEntity::notifyUpdate);
        message(player, "split", active.split.size());
    }

    private void setRoster(UUID group, Set<BlockPos> roster, Map<BlockPos, PolyBlockEntity> loaded) {
        drafts.remove(group);
        if (roster.size() >= 2) rosters.put(group, new LinkedHashSet<>(roster));
        else rosters.remove(group);
        for (var pos : roster) {
            var block = loaded.get(pos);
            if (block == null) continue;
            if (roster.size() >= 2) block.getPersistentData().putUUID(MARKER, group);
            else block.getPersistentData().remove(MARKER);
        }
        setDirty();
    }

    private void create(Player player, ServerLevel level, PolyBlockEntity first, PolyBlockEntity second) {
        var anchor = first.getBlockPos();
        if (!level.getWorldBorder().isWithinBounds(anchor) || !level.hasChunkAt(anchor))
            throw new IllegalArgumentException("group_unloaded");
        if (level.getBlockEntity(anchor) != first) throw new IllegalArgumentException("changed");
        if (!level.mayInteract(player, anchor)) throw new IllegalArgumentException("permission");
        var added = second.getBlockPos();
        requireSameScope(level, anchor, added);
        requireSpan(Set.of(anchor), added);

        var group = UUID.randomUUID();
        var roster = new LinkedHashSet<BlockPos>();
        roster.add(anchor);
        roster.add(added);
        rosters.put(group, roster);
        first.getPersistentData().putUUID(MARKER, group);
        second.getPersistentData().putUUID(MARKER, group);
        setDirty();
        ACTIVE.put(player, new Selection(level, player.getInventory().selected, group, null));
        first.notifyUpdate();
        second.notifyUpdate();
        message(player, "started", roster.size());
    }

    private void addMember(Player player, ServerLevel level, UUID group, BlockPos anchor, PolyBlockEntity block) {
        var members = resolve(player, level, group, anchor);
        if (members.size() >= FireControlSettings.armorMaxEditBlocks()) throw new IllegalArgumentException("multi_limit");
        var pos = block.getBlockPos();
        requireSameScope(level, anchor, pos);
        requireSpan(members.keySet(), pos);
        var roster = rosters.get(group);
        roster.add(pos);
        drafts.remove(group);
        block.getPersistentData().putUUID(MARKER, group);
        setDirty();
        block.notifyUpdate();
        message(player, "added", roster.size());
    }

    @SubscribeEvent
    public static void playerTick(PlayerTickEvent.Post event) {
        if (event.getEntity() instanceof ServerPlayer player) refreshSelection(player);
    }

    public static void refreshSelection(ServerPlayer player) {
        var active = ACTIVE.get(player);
        if (active != null && !active.valid(player)) ACTIVE.remove(player);
    }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        ACTIVE.remove(event.getEntity());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void wrenchLeftClick(PlayerInteractEvent.LeftClickBlock event) {
        var player = event.getEntity();
        var level = event.getLevel();
        var pos = event.getPos();
        if (!AllItems.WRENCH.isIn(event.getItemStack()) || !level.hasChunkAt(pos)
                || !(level.getBlockEntity(pos) instanceof PolyBlockEntity block) || block.isRemoved()) return;
        event.setCanceled(true);
        if (event.getAction() != PlayerInteractEvent.LeftClickBlock.Action.START || !(level instanceof ServerLevel server)
                || !canSelect(player, level, pos)) return;
        if (!player.isShiftKeyDown()) {
            select(player, server, block);
            return;
        }
        int remaining = remove(server, block);
        if (remaining < 0) {
            var active = ACTIVE.get(player);
            if (active != null && active.first == block && active.valid(player)) {
                ACTIVE.remove(player);
                message(player, "canceled", 0);
            } else {
                message(player, "not_member", 0);
            }
            return;
        }
        block.getPersistentData().remove(MARKER);
        block.notifyUpdate();
        message(player, remaining == 0 ? "dissolved" : "removed", remaining);
    }

    private static boolean canSelect(Player player, net.minecraft.world.level.Level level, BlockPos pos) {
        return player.mayBuild() && player.canInteractWithBlock(pos, 1) && level.mayInteract(player, pos)
            && level.getWorldBorder().isWithinBounds(pos) && level.hasChunkAt(pos);
    }

    public static void blockRemoved(ServerLevel level, PolyBlockEntity block) {
        var deferred = DEFERRED_REMOVALS.get();
        if (!level.restoringBlockSnapshots && (deferred == null || !deferred.contains(block))) remove(level, block);
    }

    static void deferRemoval(Set<PolyBlockEntity> blocks, Runnable change) {
        var previous = DEFERRED_REMOVALS.get();
        var deferred = new LinkedHashSet<>(blocks);
        if (previous != null) deferred.addAll(previous);
        DEFERRED_REMOVALS.set(deferred);
        try {
            change.run();
        } finally {
            if (previous == null) DEFERRED_REMOVALS.remove();
            else DEFERRED_REMOVALS.set(previous);
        }
    }

    public static int remove(ServerLevel level, PolyBlockEntity block) {
        if (!block.getPersistentData().hasUUID(MARKER)) return -1;
        var groups = get(level);
        UUID group = groups.find(block);
        if (group == null) return -1;
        var roster = groups.rosters.get(group);
        roster.remove(block.getBlockPos());
        groups.drafts.remove(group);
        groups.setDirty();
        return groups.dissolveIfTooSmall(level, group, roster) ? 0 : roster.size();
    }

    /** Update all affected rosters together after the world accepted the deletions. */
    static Set<PolyBlockEntity> cellsRemoved(ServerLevel level, Set<PolyBlockEntity> removed) {
        if (removed.isEmpty()) return Set.of();
        var groups = get(level);
        Map<UUID, Set<BlockPos>> removedByGroup = new LinkedHashMap<>();
        for (var block : removed) {
            var id = groups.find(block);
            if (id != null) removedByGroup.computeIfAbsent(id,key -> new LinkedHashSet<>()).add(block.getBlockPos());
        }
        Set<PolyBlockEntity> updates = new LinkedHashSet<>();
        removedByGroup.forEach((id,positions) -> {
            var remaining = new LinkedHashSet<>(groups.rosters.get(id));
            remaining.removeAll(positions);
            var singleton = new LinkedHashMap<BlockPos,PolyBlockEntity>();
            if (remaining.size() == 1) {
                var pos = remaining.iterator().next();
                if (level.hasChunkAt(pos) && level.getBlockEntity(pos) instanceof PolyBlockEntity block && id.equals(marker(block)))
                    singleton.put(pos,block);
            }
            groups.setRoster(id,remaining,singleton);
            updates.addAll(singleton.values());
        });
        return updates;
    }

    public static @Nullable UUID groupOf(ServerLevel level, PolyBlockEntity block) {
        return block.getPersistentData().hasUUID(MARKER) ? get(level).find(block) : null;
    }

    static Map<BlockPos, PolyBlockEntity> members(ServerPlayer player, UUID group, BlockPos anchor) {
        return get(player.serverLevel()).resolve(player, player.serverLevel(), group, anchor);
    }

    static @Nullable ArmorGroupDraft draft(ServerLevel level, UUID group, Map<BlockPos, PolyBlockEntity> members) {
        var draft = get(level).drafts.get(group);
        return draft != null && draft.matches(members) ? draft : null;
    }

    static void storeDraft(ServerLevel level, UUID group, ArmorGroupDraft draft) {
        var groups = get(level);
        if (!draft.revisions().keySet().equals(groups.rosters.get(group))) return;
        groups.drafts.put(group, draft);
        groups.setDirty();
    }

    /** Move the membership table together with the armor block entities. */
    public static void relocate(ServerLevel level, ServerLevel destination, Iterable<BlockPos> positions,
                                UnaryOperator<BlockPos> transform, Runnable move) {
        var groups = get(level);
        Map<UUID, Map<BlockPos, PolyBlockEntity>> moving = new LinkedHashMap<>();
        Set<PolyBlockEntity> deferred = new LinkedHashSet<>();
        for (var pos : positions) {
            if (!(level.getBlockEntity(pos) instanceof PolyBlockEntity block)) continue;
            var group = groups.find(block);
            if (group == null) continue;
            moving.computeIfAbsent(group, id -> new LinkedHashMap<>()).put(pos.immutable(), block);
            deferred.add(block);
            ArmorGroupSurface.migrateLegacyCaps(block);
        }
        try {
            deferRemoval(deferred, move);
        } finally {
            for (var entry : moving.entrySet()) {
                groups.relocateGroup(level, destination, entry.getKey(), entry.getValue(), transform);
            }
        }
    }

    private void relocateGroup(ServerLevel level, ServerLevel destination, UUID id, Map<BlockPos, PolyBlockEntity> moving,
                               UnaryOperator<BlockPos> transform) {
        var roster = rosters.get(id);
        if (roster == null) return;
        var original = Set.copyOf(roster);
        var saved = drafts.get(id);
        if (saved == null && original.equals(moving.keySet())) {
            var data = moving.values().iterator().next().getPersistentData().getCompound(ArmorGroupSurface.TAG);
            if (data.getBoolean("SavedBoundaryFaces")) {
                try {
                    var legacy = ArmorGroupDraft.read(data);
                    if (legacy.matches(moving)) saved = legacy;
                } catch (IllegalArgumentException malformed) {
                    // The per-block geometry still moves when an old group snapshot cannot be read.
                }
            }
        }
        var remaining = new LinkedHashSet<>(roster);
        Map<Object, Map<BlockPos, PolyBlockEntity>> movedByScope = new LinkedHashMap<>();
        for (var entry : moving.entrySet()) {
            var from = entry.getKey();
            var to = transform.apply(from);
            if ((level != destination || !from.equals(to)) && level.getBlockEntity(from) == entry.getValue()) continue;
            remaining.remove(from);
            if (destination.getBlockEntity(to) instanceof PolyBlockEntity block && id.equals(marker(block))) {
                var scope = ArmorGroupMenu.scope(destination, to);
                movedByScope.computeIfAbsent(scope, key -> new LinkedHashMap<>()).put(to, block);
            }
        }
        if (remaining.equals(original)) return;
        var targetGroups = level == destination ? this : get(destination);
        var stationary = new LinkedHashMap<BlockPos, PolyBlockEntity>();
        for (var pos : remaining) {
            if (level.hasChunkAt(pos) && level.getBlockEntity(pos) instanceof PolyBlockEntity block && id.equals(marker(block))) {
                stationary.put(pos, block);
            }
        }
        setRoster(id, remaining, stationary);
        stationary.values().forEach(PolyBlockEntity::notifyUpdate);
        boolean wholeGroup = remaining.isEmpty() && movedByScope.size() == 1;
        for (var moved : movedByScope.values()) {
            var targetId = wholeGroup ? id : UUID.randomUUID();
            targetGroups.setRoster(targetId, moved.keySet(), moved);
            if (wholeGroup && saved != null && moved.size() == original.size()) {
                var first = original.iterator().next();
                var delta = transform.apply(first).subtract(first);
                if (original.stream().allMatch(pos -> transform.apply(pos).equals(pos.offset(delta)))) {
                    var translated = saved.translate(delta);
                    if (translated.matches(moved)) storeDraft(destination, targetId, translated);
                }
            }
            moved.values().forEach(PolyBlockEntity::notifyUpdate);
        }
    }

    private @Nullable UUID find(PolyBlockEntity block) {
        var group = marker(block);
        var roster = group == null ? null : rosters.get(group);
        return roster != null && roster.size() >= 2 && roster.contains(block.getBlockPos()) ? group : null;
    }

    private static @Nullable UUID marker(PolyBlockEntity block) {
        var data = block.getPersistentData();
        return data.hasUUID(MARKER) ? data.getUUID(MARKER) : null;
    }

    private boolean dissolveIfTooSmall(ServerLevel level, UUID group, Set<BlockPos> roster) {
        if (roster.size() >= 2) return false;
        rosters.remove(group);
        drafts.remove(group);
        setDirty();
        for (var pos : roster) {
            if (level.hasChunkAt(pos) && level.getBlockEntity(pos) instanceof PolyBlockEntity block
                    && group.equals(marker(block))) {
                block.getPersistentData().remove(MARKER);
                block.notifyUpdate();
            }
        }
        return true;
    }

    private Map<BlockPos, PolyBlockEntity> resolve(Player player, ServerLevel level, UUID group, BlockPos anchor) {
        var roster = rosters.get(group);
        if (roster == null || !roster.contains(anchor)) throw new IllegalArgumentException("changed");
        var members = new LinkedHashMap<BlockPos, PolyBlockEntity>();
        var iterator = roster.iterator();
        boolean unavailable = false;
        while (iterator.hasNext()) {
            var pos = iterator.next();
            if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos) || !level.hasChunkAt(pos)) {
                unavailable = true;
                continue;
            }
            if (!(level.getBlockEntity(pos) instanceof PolyBlockEntity block) || block.isRemoved()
                    || !group.equals(marker(block))) {
                iterator.remove();
                drafts.remove(group);
                setDirty();
                continue;
            }
            members.put(pos, block);
        }
        if (dissolveIfTooSmall(level, group, roster)) throw new IllegalArgumentException("multi_single");
        if (unavailable) throw new IllegalArgumentException("group_unloaded");
        if (!members.containsKey(anchor)) throw new IllegalArgumentException("changed");
        if (members.size() > FireControlSettings.armorMaxEditBlocks()) throw new IllegalArgumentException("multi_limit");
        var scope = ArmorGroupMenu.scope(level, anchor);
        for (var pos : members.keySet()) {
            if (ArmorGroupMenu.scope(level, pos) != scope) throw new IllegalArgumentException("group_scope");
            if (!player.mayBuild() || !level.mayInteract(player, pos)) throw new IllegalArgumentException("permission");
        }
        return members;
    }

    private static void requireSameScope(ServerLevel level, BlockPos first, BlockPos second) {
        if (ArmorGroupMenu.scope(level, first) != ArmorGroupMenu.scope(level, second))
            throw new IllegalArgumentException("group_scope");
    }

    private static void requireSpan(Set<BlockPos> members, BlockPos added) {
        int span = ShapeBounds.MAX_BLOCK_SPAN;
        for (var pos : members)
            if (Math.abs(pos.getX() - added.getX()) >= span || Math.abs(pos.getY() - added.getY()) >= span
                    || Math.abs(pos.getZ() - added.getZ()) >= span) throw new IllegalArgumentException("group_span");
    }

    private static void message(Player player, String key, int count) {
        player.displayClientMessage(Component.translatable("message.create_fire_control.polyhedron.group_" + key, count), true);
    }

    private static void report(Player player, IllegalArgumentException rejected) {
        player.displayClientMessage(Component.translatable(
            "screen.create_fire_control.polyhedron.error." + rejected.getMessage()), true);
    }

    static ArmorGroups load(CompoundTag tag, HolderLookup.Provider registries) {
        var groups = new ArmorGroups();
        for (var entry : tag.getList("Groups", Tag.TAG_COMPOUND)) {
            var group = (CompoundTag)entry;
            var positions = group.getLongArray("Members");
            if (!group.hasUUID("Id") || positions.length > ShapeBounds.MAX_BLOCK_SPAN) continue;
            var roster = new LinkedHashSet<BlockPos>();
            for (long pos : positions) roster.add(BlockPos.of(pos));
            if (roster.size() < 2) {
                groups.setDirty();
                continue;
            }
            var id = group.getUUID("Id");
            groups.rosters.put(id, roster);
            groups.drafts.remove(id);
            if (group.contains("Draft", Tag.TAG_COMPOUND)) {
                try {
                    var draft = ArmorGroupDraft.read(group.getCompound("Draft"));
                    if (draft.revisions().keySet().equals(roster)) groups.drafts.put(id, draft);
                } catch (IllegalArgumentException malformed) {
                    groups.setDirty();
                }
            }
        }
        return groups;
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        var groups = new ListTag();
        rosters.forEach((id, members) -> {
            var entry = new CompoundTag();
            entry.putUUID("Id", id);
            entry.putLongArray("Members", members.stream().mapToLong(BlockPos::asLong).toArray());
            var draft = drafts.get(id);
            if (draft != null) entry.put("Draft", draft.save());
            groups.add(entry);
        });
        tag.put("Groups", groups);
        return tag;
    }
}

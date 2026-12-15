package com.hooya.stabilizedturret.content.magazine;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.BindingRef;
import com.hooya.stabilizedturret.content.controller.MianbaoAircraftCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class FoldingMagazineLaunches {
    private static final int CLOSE_DELAY = 2;
    private static final String DATA_NAME = "create_fire_control_folding_magazine_racks";
    private static final SavedData.Factory<Links> FACTORY = new SavedData.Factory<>(Links::new, Links::load);
    private static final Map<ServerLevel, List<Launch>> ACTIVE = new HashMap<>();
    private static final ResourceLocation EMPTY_RACK = ResourceLocation.fromNamespaceAndPath(MianbaoAircraftCompat.MOD_ID, "rack");

    public static boolean supportsRack(BlockState state) {
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (!id.getNamespace().equals(MianbaoAircraftCompat.MOD_ID)) return false;
        return switch (id.getPath()) {
            case "stacked_double_rack", "stacked_triple_rack", "dual_air_to_air_rack" -> true;
            default -> MianbaoAircraftCompat.isSameRackVariant(EMPTY_RACK, id);
        };
    }

    public static boolean toggleBinding(ServerLevel level, BindingRef door, BindingRef rack) {
        Links links = level.getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
        var pair = new Link(door, rack);
        links.setDirty();
        for (var it = links.pairs.iterator(); it.hasNext(); ) {
            var previous = it.next();
            if (!previous.equals(pair)) continue;
            it.remove();
            if (previous.door.isSameTarget(level) && previous.rack.isSameTarget(level)) return false;
            break;
        }
        links.pairs.add(pair);
        return true;
    }

    public static List<BindingRef> boundDoors(ServerLevel level, BindingRef rack) {
        Links links = level.getDataStorage().get(FACTORY, DATA_NAME);
        if (links == null) return List.of();
        return links.pairs.stream()
                .filter(link -> link.rack.equals(rack) && link.rack.isSameTarget(level) && link.door.isSameTarget(level))
                .map(Link::door).toList();
    }

    public static void forEachBindingWithin(ServerLevel level, Set<BlockPos> positions,
                                            BiConsumer<BlockPos, BlockPos> action) {
        Links links = level.getDataStorage().get(FACTORY, DATA_NAME);
        if (links == null) return;
        for (Link link : links.pairs) {
            BlockPos door = link.door.pos(), rack = link.rack.pos();
            if (positions.contains(door) && positions.contains(rack)
                    && link.door.resolve(level) instanceof FoldingMagazineBlockEntity
                    && supportsRack(level.getBlockState(rack)) && link.rack.isSameTarget(level)) {
                action.accept(door, rack);
            }
        }
    }

    public static void restoreBinding(ServerLevel level, BlockPos doorPos, BlockPos rackPos) {
        if (!level.hasChunkAt(doorPos) || !level.hasChunkAt(rackPos)
                || !(level.getBlockEntity(doorPos) instanceof FoldingMagazineBlockEntity door) || door.isRemoved()
                || !supportsRack(level.getBlockState(rackPos))) return;
        Link pair = new Link(BindingRef.capture(level, doorPos), BindingRef.capture(level, rackPos));
        Links links = level.getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
        // Reapplying the same blueprint data refreshes the targets without toggling the link off.
        links.pairs.remove(pair);
        links.pairs.add(pair);
        links.setDirty();
    }

    static void removeDoor(ServerLevel level, BlockPos pos) {
        Links links = level.getDataStorage().get(FACTORY, DATA_NAME);
        if (links != null && links.pairs.removeIf(link -> link.door.matches(level, pos))) links.setDirty();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void removeRack(BlockEvent.BreakEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !supportsRack(event.getState())) return;
        Links links = level.getDataStorage().get(FACTORY, DATA_NAME);
        if (links != null && links.pairs.removeIf(link -> link.rack.matches(level, event.getPos()))) links.setDirty();
    }

    /**
     * Returns true when the interlock took responsibility for this command, including when a linked
     * door is unavailable. Direct rack use and redstone never enter this path.
     */
    public static boolean defer(ServerLevel level, BindingRef rack, Runnable fire, Runnable blocked) {
        Links links = level.getDataStorage().get(FACTORY, DATA_NAME);
        if (links == null) return false;
        Set<FoldingMagazineBlockEntity> doors = new LinkedHashSet<>();
        for (var it = links.pairs.iterator(); it.hasNext(); ) {
            var link = it.next();
            BindingRef boundRack = link.rack;
            if (!boundRack.matches(level, rack.pos())) continue;
            if (!boundRack.isSameTarget(level)) {
                it.remove();
                links.setDirty();
                continue;
            }
            BindingRef anchor = link.door;
            if (!level.hasChunkAt(anchor.pos())) {
                blocked.run();
                return true;
            }
            if (!(anchor.resolve(level) instanceof FoldingMagazineBlockEntity door)) {
                it.remove();
                links.setDirty();
                continue;
            }
            for (BlockPos member : FoldingMagazineBlock.row(level, anchor.pos(), FoldingMagazineOrientation.of(door.getBlockState()))) {
                if (level.getBlockEntity(member) instanceof FoldingMagazineBlockEntity connected) doors.add(connected);
            }
        }
        if (doors.isEmpty()) return false;
        doors.forEach(door -> door.holdForLaunch(true));
        long deadline = level.getGameTime() + FoldingMagazineGeometry.DURATION + CLOSE_DELAY;
        ACTIVE.computeIfAbsent(level, key -> new ArrayList<>()).add(new Launch(doors, fire, blocked, deadline));
        return true;
    }

    static boolean isHeld(ServerLevel level, FoldingMagazineBlockEntity door) {
        var launches = ACTIVE.get(level);
        return launches != null && launches.stream().anyMatch(launch -> launch.doors.contains(door));
    }

    static void joinRow(ServerLevel level, FoldingMagazineBlockEntity source, FoldingMagazineBlockEntity member) {
        var launches = ACTIVE.get(level);
        if (launches == null) return;
        for (Launch launch : launches) {
            if (launch.doors.contains(source) && launch.doors.add(member)) member.holdForLaunch(true);
        }
    }

    @SubscribeEvent
    public static void tick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        var launches = ACTIVE.get(level);
        if (launches == null) return;
        long now = level.getGameTime();
        Set<FoldingMagazineBlockEntity> released = new LinkedHashSet<>();
        for (Launch launch : List.copyOf(launches)) {
            if (launch.closesAt <= now) {
                launches.remove(launch);
                released.addAll(launch.doors);
            } else if (launch.closesAt == Long.MAX_VALUE) {
                if (launch.doors.stream().anyMatch(FoldingMagazineBlockEntity::isRemoved) || now >= launch.deadline) {
                    launch.closesAt = now + CLOSE_DELAY;
                    launch.blocked.run();
                } else if (launch.doors.stream().allMatch(door -> door.isFullyOpen(now))) {
                    launch.closesAt = now + CLOSE_DELAY;
                    launch.fire.run();
                }
            }
        }
        for (FoldingMagazineBlockEntity door : released) {
            if (!door.isRemoved() && !isHeld(level, door)) door.holdForLaunch(false);
        }
        if (launches.isEmpty()) ACTIVE.remove(level);
    }

    @SubscribeEvent
    public static void unload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) ACTIVE.remove(level);
    }

    private static final class Launch {
        final Set<FoldingMagazineBlockEntity> doors;
        final Runnable fire;
        final Runnable blocked;
        final long deadline;
        long closesAt = Long.MAX_VALUE;

        Launch(Set<FoldingMagazineBlockEntity> doors, Runnable fire, Runnable blocked, long deadline) {
            this.doors = doors;
            this.fire = fire;
            this.blocked = blocked;
            this.deadline = deadline;
        }
    }

    private record Link(BindingRef door, BindingRef rack) {}

    private static final class Links extends SavedData {
        final Set<Link> pairs = new LinkedHashSet<>();

        static Links load(CompoundTag tag, HolderLookup.Provider registries) {
            var links = new Links();
            for (Tag entry : tag.getList("Links", Tag.TAG_COMPOUND)) {
                CompoundTag link = (CompoundTag) entry;
                links.pairs.add(new Link(BindingRef.loadTag(link.getCompound("Door")), BindingRef.loadTag(link.getCompound("Rack"))));
            }
            return links;
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
            var entries = new ListTag();
            for (Link pair : pairs) {
                var link = new CompoundTag();
                link.put("Door", pair.door.save());
                link.put("Rack", pair.rack.save());
                entries.add(link);
            }
            tag.put("Links", entries);
            return tag;
        }
    }

    private FoldingMagazineLaunches() {}
}

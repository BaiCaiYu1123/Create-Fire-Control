package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.MianbaoAircraftCompat.WeaponType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Inventory-backed aircraft racks: select an installed family, release its highest slot, retain exact shot ownership. */
public final class MianbaoAircraftRackCompat {
    private static final Map<ResourceLocation, Integer> RACK_CAPACITIES = Map.of(
            id("stacked_double_rack"), 2, id("stacked_triple_rack"), 3,
            id("dual_air_to_air_rack"), 2, id("quad_air_to_air_rack"), 4);
    private static final Vec3 AIR_TO_AIR_MOTOR = new Vec3(0, 0, -2.5);
    private static final String RACK_SLOT_TAG = "MianbaoQuadRackSlot";
    private static final String RACK_SOURCE_TAG = "MianbaoQuadRackSource";
    private record Round(WeaponType type, ResourceLocation entity, Object layout) { }
    private record Slot(ItemStack stack, @Nullable Round round) { }
    private record Access(Method nextSlot, Method missile, Method fire, Method launch, Method sync,
                          Method roundType, Method layouts, Method entity, Method point) {
        @Nullable Round round(BlockEntity rack, ItemStack stack, int slot) throws ReflectiveOperationException {
            if (stack.isEmpty()) return null;
            Object nativeRound = roundType.getParameterCount() == 2
                    ? roundType.invoke(null, rack, stack) : roundType.invoke(null, stack);
            if (nativeRound == null) return null;
            Object layout = ((Object[]) layouts.invoke(nativeRound))[slot];
            ResourceLocation entityId = id((String) entity.invoke(layout));
            WeaponType type = MianbaoAircraftCompat.weaponForEntityId(entityId);
            return type == null ? null : new Round(type, entityId, layout);
        }
    }
    private record LaunchGeometry(Method forEntity, Method visualOffset) {}
    private static final ClassValue<Optional<LaunchGeometry>> LAUNCH_GEOMETRY = new ClassValue<>() {
        @Override protected Optional<LaunchGeometry> computeValue(Class<?> type) {
            try {
                Class<?> geometry = Class.forName("net.mcreator.myfirstmod.util.RackLaunchGeometry", false, type.getClassLoader());
                Method forEntity = geometry.getMethod("forEntity", Entity.class);
                return Optional.of(new LaunchGeometry(forEntity,
                        geometry.getMethod("visualOffset", forEntity.getReturnType(), Vec3.class)));
            } catch (ReflectiveOperationException | LinkageError ignored) { return Optional.empty(); }
        }
    };
    private static final ClassValue<Optional<Access>> ACCESS = new ClassValue<>() {
        @Override protected Optional<Access> computeValue(Class<?> type) {
            try {
                ClassLoader loader = type.getClassLoader();
                Class<?> support = Class.forName("net.mcreator.myfirstmod.util.QuadAirToAirRackSupport", true, loader);
                Class<?> geometry = Class.forName("net.mcreator.myfirstmod.util.RackLaunchGeometry", true, loader);
                Class<?> layout = Class.forName("net.mcreator.myfirstmod.util.RackLaunchGeometry$Layout", true, loader);
                Method fire = type.getMethod("fire");
                Class<?> nativeRack = fire.getDeclaringClass();
                Method roundType;
                try {
                    roundType = support.getMethod("type", nativeRack, ItemStack.class);
                } catch (NoSuchMethodException olderMianbao) {
                    roundType = support.getMethod("type", ItemStack.class);
                }
                Method sync = nativeRack.getDeclaredMethod("sync");
                sync.setAccessible(true);
                return Optional.of(new Access(type.getMethod("nextSlot"),
                        type.getMethod("missile", int.class), fire,
                        support.getMethod("launch", nativeRack, int.class, ItemStack.class), sync,
                        roundType, roundType.getReturnType().getMethod("slots"), layout.getMethod("entity"),
                        geometry.getMethod("point", Level.class, layout, BlockState.class, BlockPos.class, Vec3.class)));
            } catch (ReflectiveOperationException | LinkageError ignored) { return Optional.empty(); }
        }
    };
    private record Loadout(Access access, List<Slot> slots, int next) {
        @Nullable Round nextRound() { return next < 0 ? null : slots.get(next).round(); }
        int ammo(WeaponType expected) {
            int count = 0;
            for (Slot slot : slots) {
                Round round = slot.round();
                if (round != null && round.type() == expected) count++;
            }
            return count;
        }
        int slot(WeaponType expected) {
            for (int slot = next; slot >= 0; slot--) {
                Round round = slots.get(slot).round();
                if (round != null && round.type() == expected) return slot;
            }
            return -1;
        }
    }
    record Launch(StabilizerControllerBlockEntity controller, BindingRef rack, ResourceLocation entity,
                  int slot, Vec3 localMuzzle, Object layout) { }
    private static final ThreadLocal<Launch> LAUNCH = new ThreadLocal<>();

    public static boolean isMixedRack(BlockState state) {
        return isMixedRackId(BuiltInRegistries.BLOCK.getKey(state.getBlock()));
    }

    static boolean isMixedRackId(ResourceLocation id) { return id != null && RACK_CAPACITIES.containsKey(id); }

    public static @Nullable WeaponType weaponAt(Level level, BindingRef ref) {
        BlockEntity rack = resolveMixed(level, ref);
        if (rack == null) return MianbaoAircraftCompat.weaponAt(level, ref);
        Loadout loadout = read(rack);
        Round round = loadout == null ? null : loadout.nextRound();
        return round == null ? MianbaoAircraftCompat.weaponAt(level, ref) : round.type();
    }

    /** Every installed missile family is selectable, regardless of the native redstone release order. */
    public static EnumSet<WeaponType> weaponsAt(Level level, BindingRef ref) {
        EnumSet<WeaponType> result = EnumSet.noneOf(WeaponType.class);
        BlockEntity rack = resolveMixed(level, ref);
        Loadout loadout = rack == null ? null : read(rack);
        if (loadout == null || loadout.nextRound() == null) {
            WeaponType nativeType = MianbaoAircraftCompat.weaponAt(level, ref);
            if (nativeType != null) result.add(nativeType);
        }
        if (loadout != null) {
            for (Slot slot : loadout.slots()) {
                if (slot.round() != null) result.add(slot.round().type());
            }
        }
        return result;
    }

    /** HUD and cycling count all matching slots, including those below another family. */
    public static int ammoCount(Level level, BindingRef ref, WeaponType expected) {
        BlockEntity rack = resolveMixed(level, ref);
        if (rack == null || MianbaoBombCompat.isBomb(expected)) return MianbaoAircraftCompat.ammoCount(level, ref, expected);
        Loadout loadout = read(rack);
        return loadout == null ? 0 : loadout.ammo(expected);
    }

    public static boolean fireOne(StabilizerControllerBlockEntity controller, BindingRef ref, WeaponType expected) {
        Level level = controller.getLevel();
        if (level == null || level.isClientSide()) return false;
        BlockEntity rack = resolveMixed(level, ref);
        if (rack == null || MianbaoBombCompat.isBomb(expected)) return MianbaoAircraftCompat.fireOne(level, ref, expected);
        if (LAUNCH.get() != null || controller.getSelectedAircraftWeapon() != expected
                || !controller.isAircraftWeaponGuidanceReady(expected)) return false;
        Loadout before = read(rack);
        int selected = before == null ? -1 : before.slot(expected);
        if (selected < 0) return false;
        Slot shot = before.slots().get(selected);
        Round round = shot.round();
        try (FireControlMissileCommandGuard.Scope ignored = FireControlMissileCommandGuard.enter(ref)) {
            Access access = before.access();
            Vec3 motorOverride = MianbaoAircraftCompat.isAirToAir(expected) ? AIR_TO_AIR_MOTOR : null;
            Vec3 localMuzzle = (Vec3) access.point().invoke(null, rack.getLevel(), round.layout(),
                    rack.getBlockState(), rack.getBlockPos(), motorOverride);
            LAUNCH.set(new Launch(controller, ref, round.entity(), selected, localMuzzle, round.layout()));
            if (selected == before.next()) {
                if (!Boolean.TRUE.equals(access.fire().invoke(rack))) return false;
            } else {
                // The native zero-argument fire method always releases the top
                // slot. Use its public slot-aware launch backend for a buried
                // selected round, then persist exactly that slot's consumption.
                CompoundTag saved = rack.saveWithoutMetadata(level.registryAccess());
                if (!Boolean.TRUE.equals(access.launch().invoke(null, rack, selected, shot.stack()))) return false;
                NonNullList<ItemStack> remaining = NonNullList.withSize(before.slots().size(), ItemStack.EMPTY);
                for (int slot = 0; slot < remaining.size(); slot++) {
                    if (slot != selected) remaining.set(slot, before.slots().get(slot).stack());
                }
                ContainerHelper.saveAllItems(saved, remaining, level.registryAccess());
                rack.loadWithComponents(saved, level.registryAccess());
                // Retain the native packet/loaded-state/collision updates.
                access.sync().invoke(rack);
            }
            Loadout after = read(rack);
            if (after == null || !after.slots().get(selected).stack().isEmpty()) return false;
            for (int slot = 0; slot < before.slots().size(); slot++) {
                if (slot != selected && !ItemStack.matches(before.slots().get(slot).stack(), after.slots().get(slot).stack())) {
                    StabilizedTurret.LOGGER.error("Mixed aircraft rack changed an unselected slot at {}", ref.pos());
                    return false;
                }
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            StabilizedTurret.LOGGER.error("Unable to fire mixed aircraft rack at {}", ref.pos(), error);
            return false;
        } finally {
            LAUNCH.remove();
        }
    }

    static @Nullable Launch currentLaunch(Entity missile) {
        Launch launch = LAUNCH.get();
        var data = missile.getPersistentData();
        return launch != null && launch.entity().equals(BuiltInRegistries.ENTITY_TYPE.getKey(missile.getType()))
                && data.contains(RACK_SLOT_TAG, Tag.TAG_ANY_NUMERIC) && data.getInt(RACK_SLOT_TAG) == launch.slot()
                && (!data.contains(RACK_SOURCE_TAG, Tag.TAG_ANY_NUMERIC)
                    || data.getLong(RACK_SOURCE_TAG) == launch.rack().pos().asLong()) ? launch : null;
    }

    static boolean hasInheritedRackMotion(Entity missile) {
        var data = missile.getPersistentData();
        return data.contains(RACK_SLOT_TAG, Tag.TAG_ANY_NUMERIC) && data.getBoolean("MianbaoCarrierMotionApplied");
    }

    static boolean usesImmediateRackRelease(Entity missile) {
        var data = missile.getPersistentData();
        return data.contains("MianbaoRackCenterX", Tag.TAG_ANY_NUMERIC)
                && data.contains("MianbaoRackCenterY", Tag.TAG_ANY_NUMERIC)
                && data.contains("MianbaoRackCenterZ", Tag.TAG_ANY_NUMERIC)
                && !data.contains(FarMissileIgnitionHeading.RELEASE_TAG, Tag.TAG_COMPOUND);
    }

    /** Keep the rendered center on the actual mounting slot before the first flight frame. */
    static void alignLaunchOrigin(Entity missile, Vec3 renderDirection) {
        if (missile.tickCount != 0 || !usesImmediateRackRelease(missile)) return;
        var data = missile.getPersistentData();
        Vec3 offset = flightModelOffset(missile, renderDirection);
        if (offset == null) return;
        Vec3 origin = new Vec3(data.getDouble("MianbaoRackCenterX"), data.getDouble("MianbaoRackCenterY"),
                data.getDouble("MianbaoRackCenterZ")).subtract(offset);
        if (MianbaoMissileCompat.setWorldPosition(missile, origin)) missile.setOldPosAndRot();
    }

    static @Nullable Vec3 flightModelOffset(Entity missile, Vec3 heading) {
        var geometry = LAUNCH_GEOMETRY.get(missile.getClass()).orElse(null);
        if (geometry == null) return null;
        try {
            Launch launch = currentLaunch(missile);
            Object layout = launch == null ? geometry.forEntity().invoke(null, missile) : launch.layout();
            return layout == null ? null : ((Vec3) geometry.visualOffset().invoke(null, layout, heading))
                    .scale(MianbaoRackScale.get(missile));
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    private static @Nullable BlockEntity resolveMixed(Level level, BindingRef ref) {
        if (level == null || ref == null) return null;
        BlockEntity rack = ref.resolve(level);
        return rack != null && isMixedRack(rack.getBlockState()) ? rack : null;
    }

    private static @Nullable Loadout read(BlockEntity rack) {
        Access access = ACCESS.get(rack.getClass()).orElse(null);
        if (access == null) return null;
        try {
            int capacity = RACK_CAPACITIES.get(BuiltInRegistries.BLOCK.getKey(rack.getBlockState().getBlock()));
            int next = (int) access.nextSlot().invoke(rack);
            if (next < -1 || next >= capacity) return null;
            List<Slot> slots = new ArrayList<>(capacity);
            int highest = -1;
            for (int slot = 0; slot < capacity; slot++) {
                Object value = access.missile().invoke(rack, slot);
                if (!(value instanceof ItemStack stack)) return null;
                slots.add(new Slot(stack.copy(), access.round(rack, stack, slot)));
                if (!stack.isEmpty()) highest = slot;
            }
            return highest == next ? new Loadout(access, List.copyOf(slots), next) : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) { return null; }
    }

    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath(MianbaoAircraftCompat.MOD_ID, path); }
    private MianbaoAircraftRackCompat() { }
}

package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import dev.ryanhcode.sable.api.SubLevelHelper;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.Sable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import org.joml.Vector3f;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import org.jetbrains.annotations.Nullable;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Linkage-free support for Mianbao's combined and legacy launchers. */
public final class MianbaoCountermeasureCompat {
    public static final String TRACKED_TAG = "CreateFireControlCountermeasureTracked";
    public static final int LIFETIME_TICKS = 200;

    private static final ResourceLocation COMBINED_LAUNCHER = id("chaff_launcher");
    private static final ResourceLocation MANUAL_COMBINED_LAUNCHER = id("chaff_launcher_manual");
    private static final Set<ResourceLocation> LAUNCHER_IDS = Set.of(
            id("countermeasurelauncher"),
            id("countermeasurelauncher_2"),
            COMBINED_LAUNCHER,
            MANUAL_COMBINED_LAUNCHER
    );
    private static final ResourceLocation COUNTERMEASURE_ID = id("countermeasure");
    private static final Map<EntityType<?>, Boolean> COUNTERMEASURE_TYPES = new ConcurrentHashMap<>();
    private static final Optional<Method> COMBINED_FIRE = findCombinedMethod("fire",
            ServerLevel.class, BlockPos.class, BlockState.class);
    private static final Optional<Method> COMBINED_FIRE_SINGLE = findCombinedMethod("fireSingle",
            ServerLevel.class, BlockPos.class, BlockState.class);
    private static final Optional<Method> COMBINED_AMMO = findCombinedMethod("ammoCount", BlockEntity.class);
    private static final Optional<Method> CHAFF_SOUND = findCombinedMethod("playChaffSound",
            ServerLevel.class, BlockPos.class, Vec3.class);
    private static final Optional<Method> CHAFF_EFFECTS = findCombinedMethod("showChaff",
            ServerLevel.class, BlockPos.class, Vec3.class, Vec3.class);
    private static final Map<ResourceLocation, Optional<Method>> FIRE_METHODS =
            new ConcurrentHashMap<>();

    public static boolean isLauncher(BlockState state) {
        return state != null
                && LAUNCHER_IDS.contains(
                        BuiltInRegistries.BLOCK.getKey(state.getBlock()));
    }

    public static boolean isCountermeasure(Entity entity) {
        return entity != null
                && COUNTERMEASURE_TYPES.computeIfAbsent(entity.getType(), type ->
                COUNTERMEASURE_ID.equals(BuiltInRegistries.ENTITY_TYPE.getKey(type)));
    }

    public static int getAmmoCount(Level level, BindingRef ref) {
        LauncherContext context = resolve(level, ref);
        return context == null ? 0 : ammoCount(context);
    }

    /** The self-loading launcher retains partial ammo while its reload lock is active. */
    public static boolean canFire(Level level, BindingRef ref) {
        LauncherContext context = resolve(level, ref);
        return context != null
                && ammoCount(context) > 0
                && !isReloading(context.state());
    }

    /** Invokes the bound launcher's native release once. */
    public static boolean fireOne(Level level, BindingRef ref) {
        return fireOne(level, ref, false);
    }

    static boolean fireOne(Level level, BindingRef ref, boolean singleMount) {
        LauncherContext context = resolve(level, ref);
        if (context == null || !(context.level() instanceof ServerLevel server)) return false;
        if (isCombined(context.blockId())) return fireCombined(context, server, singleMount);
        int ammoBefore = ammoCount(context);
        if (ammoBefore <= 0 || isReloading(context.state())) return false;

        Optional<Method> method = FIRE_METHODS.computeIfAbsent(
                context.blockId(), MianbaoCountermeasureCompat::findFireMethod);
        if (method.isEmpty()) return false;
        Set<UUID> carrierIds = connectedCarrierIds(level, ref);
        try (MianbaoCountermeasureManager.LaunchScope launch =
                     MianbaoCountermeasureManager.expectLaunch(carrierIds)) {
            method.get().invoke(null, context.level(), (double) context.pos().getX(),
                    (double) context.pos().getY(), (double) context.pos().getZ(), context.state());
            Entity flare = launch.captured();
            boolean consumed = getAmmoCount(level, ref) == ammoBefore - 1;
            if (flare != null && consumed && releaseChaff(server, flare.position(),
                    flare.getDeltaMovement().scale(0.45), carrierIds)) {
                playChaffSound(server, context.pos(), flare.position(), flare.getDeltaMovement().scale(0.45));
            }
            return consumed;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            StabilizedTurret.LOGGER.error("Unable to fire bound Mianbao countermeasure launcher at {}",
                    context.pos(), exception);
            return false;
        }
    }

    private static Optional<Method> findCombinedMethod(String name, Class<?>... parameters) {
        try {
            Class<?> type = Class.forName("net.mcreator.myfirstmod.block.ChaffLauncherBlock", false,
                    MianbaoCountermeasureCompat.class.getClassLoader());
            return Optional.of(type.getMethod(name, parameters));
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return Optional.empty();
        }
    }

    private static boolean fireCombined(LauncherContext context, ServerLevel level, boolean singleMount) {
        var fire = singleMount && COMBINED_FIRE_SINGLE.isPresent() ? COMBINED_FIRE_SINGLE : COMBINED_FIRE;
        if (fire.isEmpty()) return false;
        try {
            return Boolean.TRUE.equals(fire.get().invoke(null, level, context.pos(), context.state()));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            StabilizedTurret.LOGGER.error("Unable to fire combined countermeasure launcher at {}",
                    context.pos(), exception);
            return false;
        }
    }

    /** Compatibility for previous Mianbao versions that always released both rounds. */
    public static boolean releaseCombined(ServerLevel level, BlockPos anchor, Vec3 origin,
                                          Vec3 flareVelocity, Vec3 chaffVelocity, boolean checkFlare) {
        return releaseCountermeasures(level, anchor, origin, flareVelocity, chaffVelocity, checkFlare);
    }

    /** A launcher reports each round at release, regardless of the trigger. */
    public static boolean releaseCountermeasures(ServerLevel level, BlockPos anchor, Vec3 origin,
                                                  @Nullable Vec3 flareVelocity, @Nullable Vec3 chaffVelocity,
                                                  boolean checkFlare) {
        if (!MianbaoCountermeasureManager.finite(origin) || (flareVelocity == null && chaffVelocity == null)
                || (flareVelocity != null && !MianbaoCountermeasureManager.finite(flareVelocity))
                || (chaffVelocity != null && !MianbaoCountermeasureManager.finite(chaffVelocity))) return false;
        Entity flare = flareVelocity == null ? null : newAdapter(level);
        Entity chaff = chaffVelocity == null ? null : newAdapter(level);
        if ((flareVelocity != null && flare == null) || (chaffVelocity != null && chaff == null)) return false;
        Set<UUID> carrierIds = connectedCarrierIds(level, Sable.HELPER.getContaining(level, anchor));
        return (flare == null || MianbaoCountermeasureManager.register(flare, level, origin, flareVelocity,
                carrierIds, false, checkFlare))
                && (chaff == null || MianbaoCountermeasureManager.register(chaff, level, origin, chaffVelocity,
                carrierIds, true, true));
    }

    public static boolean releaseLauncherFlare(ServerLevel level, BlockPos anchor, Entity flare,
                                               Vec3 origin, Vec3 velocity) {
        if (!isCountermeasure(flare)) return false;
        Set<UUID> carriers = connectedCarrierIds(level, Sable.HELPER.getContaining(level, anchor));
        return MianbaoCountermeasureManager.registerLauncherFlare(flare, level, origin, velocity, carriers);
    }

    private static boolean releaseChaff(ServerLevel level, Vec3 position, Vec3 velocity, Set<UUID> carriers) {
        Entity chaff = newAdapter(level);
        return chaff != null && MianbaoCountermeasureManager.register(chaff, level,
                position, velocity, carriers, true, true);
    }

    /** Example release from a ballistic missile. The flare has no aircraft target association. */
    public static int spawnBurst(ServerLevel level, Vec3 position, int count) {
        if (level == null || position == null || count <= 0
                || !Double.isFinite(position.x) || !Double.isFinite(position.y)
                || !Double.isFinite(position.z)) return 0;
        BuiltInRegistries.SOUND_EVENT.getOptional(id("countermeasure_launcher")).ifPresent(sound ->
                level.playSound(null, position.x, position.y, position.z, sound, SoundSource.NEUTRAL, 4.0F, 0.8F));
        int spawned = 0;
        for (int index = 0; index < count; index++) {
            if (!(newAdapter(level) instanceof Projectile flare)) continue;
            flare.shoot(level.random.nextDouble() * 2.0 - 1.0, -1.0,
                    level.random.nextDouble() * 2.0 - 1.0, 1.0F, 5.0F);
            if (MianbaoCountermeasureManager.register(flare, level, position, flare.getDeltaMovement(),
                    Set.of(), false, false)) spawned++;
        }
        return spawned;
    }

    private static @Nullable Entity newAdapter(ServerLevel level) {
        return BuiltInRegistries.ENTITY_TYPE.getOptional(COUNTERMEASURE_ID)
                .map(type -> type.create(level)).orElse(null);
    }

    private static void playChaffSound(ServerLevel level, BlockPos anchor, Vec3 position, Vec3 velocity) {
        if (CHAFF_SOUND.isPresent()) {
            try {
                CHAFF_SOUND.get().invoke(null, level, anchor, position);
                return;
            } catch (ReflectiveOperationException | LinkageError exception) {
                StabilizedTurret.LOGGER.warn("Could not play chaff release sound at {}", anchor, exception);
            }
        }
        if (CHAFF_EFFECTS.isPresent()) {
            try {
                CHAFF_EFFECTS.get().invoke(null, level, anchor, position, velocity);
                return;
            } catch (ReflectiveOperationException | LinkageError exception) {
                StabilizedTurret.LOGGER.warn("Could not display combined countermeasures at {}", anchor, exception);
            }
        }
        Vec3 center = position.add(velocity.scale(0.7));
        level.sendParticles(ParticleTypes.POOF, center.x, center.y, center.z, 4, 0.22, 0.12, 0.22, 0.025);
        level.sendParticles(new DustParticleOptions(new Vector3f(0.72F, 0.76F, 0.83F), 0.55F),
                center.x, center.y, center.z, 18, 0.65, 0.28, 0.65, 0.045);
    }

    private static Optional<Method> findFireMethod(ResourceLocation launcherId) {
        String procedure = switch (launcherId.getPath()) {
            case "countermeasurelauncher" ->
                    "net.mcreator.myfirstmod.procedures.Countermeasure_launcher_goProcedure";
            case "countermeasurelauncher_2" ->
                    "net.mcreator.myfirstmod.procedures.Countermeasurelauncher2goProcedure";
            default -> null;
        };
        if (procedure == null) return Optional.empty();
        try {
            Class<?> owner = Class.forName(procedure,
                    false,
                    MianbaoCountermeasureCompat.class.getClassLoader());
            for (Method method : owner.getMethods()) {
                if (method.getName().equals("execute")
                        && Modifier.isStatic(method.getModifiers())
                        && method.getParameterCount() == 5) {
                    return Optional.of(method);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            StabilizedTurret.LOGGER.error(
                    "Unable to resolve Mianbao countermeasure firing procedure for {}",
                    launcherId, exception);
        }
        return Optional.empty();
    }

    private static int ammoCount(LauncherContext context) {
        if (isCombined(context.blockId())) {
            if (COMBINED_AMMO.isEmpty()) return Integer.MAX_VALUE;
            try {
                return (int) COMBINED_AMMO.get().invoke(null, context.blockEntity());
            } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                StabilizedTurret.LOGGER.error("Unable to read combined countermeasure ammunition at {}",
                        context.pos(), exception);
                return 0;
            }
        }
        return Math.max(0, (int) Math.floor(
                context.blockEntity().getPersistentData().getDouble("ammo")));
    }

    private static boolean isCombined(ResourceLocation blockId) {
        return COMBINED_LAUNCHER.equals(blockId) || MANUAL_COMBINED_LAUNCHER.equals(blockId);
    }

    private static boolean isReloading(BlockState state) {
        var property = state.getBlock().getStateDefinition().getProperty("reload");
        return property instanceof BooleanProperty reload
                && state.getValue(reload);
    }

    private static Set<UUID> connectedCarrierIds(Level level, BindingRef ref) {
        if (level == null || ref == null || ref.subLevelId() == null) return Set.of();
        SubLevel carrier = SubLevelContainer.getContainer(level).getSubLevel(ref.subLevelId());
        if (carrier == null || carrier.isRemoved()) return Set.of(ref.subLevelId());
        return connectedCarrierIds(level, carrier);
    }

    static Set<UUID> connectedCarrierIds(Level level, @Nullable SubLevel carrier) {
        if (carrier == null || carrier.isRemoved()) return Set.of();
        Set<UUID> result = new HashSet<>();
        result.add(carrier.getUniqueId());
        for (SubLevel connected : SubLevelHelper.getConnectedChain(carrier)) {
            if (connected != null && !connected.isRemoved()) {
                result.add(connected.getUniqueId());
            }
        }
        return Set.copyOf(result);
    }

    private static @Nullable LauncherContext resolve(Level level, BindingRef ref) {
        if (level == null || ref == null) return null;
        BlockEntity blockEntity = ref.resolve(level);
        if (blockEntity == null || blockEntity.getLevel() == null) return null;
        BlockState state = blockEntity.getBlockState();
        ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return isLauncher(state)
                ? new LauncherContext(
                blockEntity.getLevel(), blockEntity.getBlockPos(), blockEntity,
                state, blockId)
                : null;
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MianbaoMissileCompat.MOD_ID, path);
    }

    private record LauncherContext(
            Level level,
            net.minecraft.core.BlockPos pos,
            BlockEntity blockEntity,
            BlockState state,
            ResourceLocation blockId
    ) {
    }

    private MianbaoCountermeasureCompat() {
    }
}

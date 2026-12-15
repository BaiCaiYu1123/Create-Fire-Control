package com.hooya.stabilizedturret.content.bearing.custom;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.BindingRef;
import com.hooya.stabilizedturret.network.BindingSessionPayload;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.Mode;
import com.hooya.stabilizedturret.registry.ModBlocks;
import com.hooya.stabilizedturret.registry.ModBlockEntities;
import com.hooya.stabilizedturret.registry.ModItems;
import com.simibubi.create.AllItems;
import dev.ryanhcode.sable.api.SubLevelAssemblyHelper.AssemblyTransform;
import dev.ryanhcode.sable.api.sublevel.SubLevelObserver;
import dev.ryanhcode.sable.neoforge.event.ForgeSableSubLevelContainerReadyEvent;
import dev.ryanhcode.sable.platform.SableEventPlatform;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.inventory.MenuType;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiFunction;
import java.util.function.Predicate;

public final class CustomBearings {
    public static final String ID = "custom_bearing";
    static final String FLIGHT_CONTROL_MOD_ID = "create_flight_control";
    private static final String CONTRAPTION_ID = ID + "_contraption";
    private static final ResourceLocation TOOL_GUN = legacyId("flight_control_tool_gun");
    private static final DeferredRegister<EntityType<?>> ENTITIES =
            DeferredRegister.create(Registries.ENTITY_TYPE, StabilizedTurret.MOD_ID);
    private static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(Registries.MENU, StabilizedTurret.MOD_ID);
    public static final DeferredBlock<CustomBearingBlock> BLOCK =
            ModBlocks.REGISTER.register(ID, () -> new CustomBearingBlock(
                    BlockBehaviour.Properties.of().noCollission().noOcclusion().strength(.5f).sound(SoundType.METAL)));
    public static final DeferredItem<CustomBearingItem> ITEM =
            ModItems.REGISTER.register(ID, () -> new CustomBearingItem(BLOCK.get(), new Item.Properties()));
    static final DeferredHolder<BlockEntityType<?>, BlockEntityType<CustomBearingController>> CONTROLLER =
            ModBlockEntities.REGISTER.register(ID, () -> BlockEntityType.Builder
                    .of(CustomBearings::createController, BLOCK.get()).build(null));
    public static final DeferredHolder<EntityType<?>, EntityType<CustomBearingEntity>> SURFACE =
            ENTITIES.register(ID, () -> EntityType.Builder.of(CustomBearingEntity::new, MobCategory.MISC)
                    .sized(.4f, .4f).clientTrackingRange(16).updateInterval(1).build(ID));
    public static final DeferredHolder<EntityType<?>, EntityType<CustomBearingContraption>> CONTRAPTION =
            ENTITIES.register(CONTRAPTION_ID, () -> EntityType.Builder.of(CustomBearingContraption::new, MobCategory.MISC)
                    .sized(1, 1).clientTrackingRange(20).updateInterval(1).build(CONTRAPTION_ID));
    public static final DeferredHolder<MenuType<?>, MenuType<CustomBearingMenu>> MENU =
            MENUS.register(ID, () -> IMenuTypeExtension.create(CustomBearingMenu::new));

    private static BiFunction<BlockPos, BlockState, CustomBearingController> controllerFactory = CustomBearingController::new;
    private static boolean flightControlInstalled;

    // Entity persistence owns the bearing; this index allows lookups in both the world and Sable plot coordinates.
    private static final Map<Level, Map<BlockPos, WeakReference<CustomBearingEntity>>> LOADED = new WeakHashMap<>();

    private CustomBearings() {}

    public static void register(IEventBus bus) {
        ModBlocks.REGISTER.addAlias(legacyId(ID), BLOCK.getId());
        ModItems.REGISTER.addAlias(legacyId(ID), ITEM.getId());
        ModBlockEntities.REGISTER.addAlias(legacyId(ID), CONTROLLER.getId());
        ENTITIES.addAlias(legacyId(ID), SURFACE.getId());
        ENTITIES.addAlias(legacyId(CONTRAPTION_ID), CONTRAPTION.getId());
        ENTITIES.register(bus);
        MENUS.register(bus);
        bus.addListener(CustomBearingMenu::registerPayloads);
        bus.addListener((FMLCommonSetupEvent event) -> event.enqueueWork(() -> {
            if (ModList.get().isLoaded(FLIGHT_CONTROL_MOD_ID)) {
                try {
                    CustomBearingFlightController.install();
                    StabilizedTurret.LOGGER.debug("Enabled Flight Control integration for custom bearings");
                } catch (NoSuchMethodException | IllegalAccessException | LinkageError incompatibleApi) {
                    StabilizedTurret.LOGGER.warn(
                            "Flight Control's external bearing API is unavailable; using standalone custom bearings ({})",
                            incompatibleApi.toString());
                }
            }
            if (ModList.get().isLoaded("sable_schematic_api")) CustomBearingBlueprints.register();
        }));
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, CustomBearings::join);
        NeoForge.EVENT_BUS.addListener(CustomBearings::leave);
        NeoForge.EVENT_BUS.addListener(CustomBearings::observePhysicalRemovals);
        SableEventPlatform.INSTANCE.onPhysicsTick((system, timeStep) -> {
            for (var bearing : loaded(system.getLevel())) bearing.assembly.physicsTick(system, timeStep);
        });
    }

    private static ResourceLocation legacyId(String path) {
        return ResourceLocation.fromNamespaceAndPath(FLIGHT_CONTROL_MOD_ID, path);
    }

    static void installFlightControl(BiFunction<BlockPos, BlockState, CustomBearingController> factory) {
        controllerFactory = factory;
        flightControlInstalled = true;
    }

    static boolean flightControlInstalled() { return flightControlInstalled; }

    static CustomBearingController createController(BlockPos pos, BlockState state) {
        return controllerFactory.apply(pos, state);
    }

    private static void observePhysicalRemovals(ForgeSableSubLevelContainerReadyEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        event.getContainer().addObserver(new SubLevelObserver() {
            @Override
            public void onSubLevelRemoved(SubLevel subLevel, SubLevelRemovalReason reason) {
                if (reason != SubLevelRemovalReason.REMOVED || !(subLevel instanceof ServerSubLevel)) return;
                for (var bearing : attachedTo(level, subLevel)) bearing.clearAssembly();
            }
        });
    }

    private static synchronized List<CustomBearingEntity> attachedTo(ServerLevel level, SubLevel subLevel) {
        return loaded(level).stream().filter(bearing ->
                        bearing.settings().mode() == Mode.PHYSICAL && subLevel.getUniqueId().equals(bearing.assemblyId()))
                .toList();
    }

    /** A merge into a separate body can preserve the bearing by keeping its current child plot. */
    public static boolean hasPhysicalAssembly(ServerSubLevel body, @Nullable SubLevel mergePartner) {
        return !body.isRemoved() && attachedTo(body.getLevel(), body).stream().anyMatch(bearing ->
                mergePartner == null || !mergePartner.getUniqueId().equals(bearing.parentId()));
    }

    public static synchronized List<CustomBearingEntity> loaded(Level level) {
        var entries = LOADED.get(level);
        return entries == null ? List.of() : entries.values().stream().map(WeakReference::get)
                .filter(bearing -> bearing != null && !bearing.isRemoved()).toList();
    }

    private static void join(EntityJoinLevelEvent event) {
        if (event.getEntity() instanceof CustomBearingEntity bearing) {
            // Bring legacy world-coordinate bearings into the plot before the entity section is chosen.
            bearing.restoreStorageAnchor();
            bearing.setIndexed(true);
        }
    }

    private static void leave(EntityLeaveLevelEvent event) {
        if (event.getEntity() instanceof CustomBearingEntity bearing) bearing.setIndexed(false);
    }

    static synchronized void index(CustomBearingEntity bearing, @Nullable BlockPos oldPos, @Nullable BlockPos newPos) {
        var entries = LOADED.computeIfAbsent(bearing.level(), level -> new HashMap<>());
        if (oldPos != null && entries.containsKey(oldPos) && entries.get(oldPos).get() == bearing) entries.remove(oldPos);
        if (newPos != null) entries.put(newPos, new WeakReference<>(bearing));
        if (entries.isEmpty()) LOADED.remove(bearing.level());
    }

    @Nullable
    public static synchronized CustomBearingEntity at(Level level, BlockPos pos) {
        var entries = LOADED.get(level);
        if (entries == null) return null;
        var reference = entries.get(pos);
        var bearing = reference == null ? null : reference.get();
        return bearing == null || bearing.isRemoved() ? null : bearing;
    }

    static boolean mayEdit(Player player, CustomBearingEntity bearing) {
        return player.mayBuild() && !player.isSpectator()
                && (!(bearing.level() instanceof ServerLevel level) || level.mayInteract(player, bearing.support()));
    }

    static boolean attach(ServerLevel level, BlockPos support, Direction face) {
        BlockPos cell = support.relative(face);
        if (!Level.isInSpawnableBounds(cell) || level.isOutsideBuildHeight(cell) || at(level, cell) != null) return false;
        var bearing = new CustomBearingEntity(SURFACE.get(), level);
        bearing.mount(cell, face);
        return level.addFreshEntity(bearing);
    }

    public static boolean wantsEditor(Player player) {
        return player.isShiftKeyDown() && player.mayBuild() && !player.isSpectator()
                && !holdsGlue(player) && !holdsToolGun(player) && wrenchRemovalHand(player) == null;
    }

    @Nullable
    public static InteractionHand wrenchRemovalHand(Player player) {
        if (!player.isShiftKeyDown() || !player.mayBuild() || player.isSpectator()) return null;
        if (AllItems.WRENCH.isIn(player.getMainHandItem())) return InteractionHand.MAIN_HAND;
        return AllItems.WRENCH.isIn(player.getOffhandItem()) ? InteractionHand.OFF_HAND : null;
    }

    public static boolean holdsToolGun(Player player) {
        return isToolGun(player.getMainHandItem()) || isToolGun(player.getOffhandItem());
    }

    public static boolean isToolGun(ItemStack stack) {
        return flightControlInstalled && TOOL_GUN.equals(BuiltInRegistries.ITEM.getKey(stack.getItem()));
    }

    public static List<BindingSessionPayload.Candidate> bindingCandidates(Level level, Vec3 observer, Predicate<BindingRef> bound) {
        return loaded(level).stream()
                .filter(bearing -> (!bearing.hasParent() || bearing.parent() != null)
                        && bearing.worldCenter(1).distanceToSqr(observer) <= 128 * 128)
                .map(bearing -> new BindingSessionPayload.Candidate(bearing.cell(), bearing.parentId(),
                        bound.test(BindingRef.capture(bearing)), true))
                .toList();
    }

    public static boolean holdsGlue(Player player) {
        return AllItems.SUPER_GLUE.isIn(player.getMainHandItem()) || AllItems.SUPER_GLUE.isIn(player.getOffhandItem());
    }

    public static void moveMounts(ServerLevel level, AssemblyTransform transform, Iterable<BlockPos> blocks) {
        if (level != transform.getLevel()) return;
        var moving = new HashMap<CustomBearingEntity, BlockPos>();
        for (BlockPos support : blocks) {
            for (Direction face : Direction.values()) {
                CustomBearingEntity bearing = at(level, support.relative(face));
                if (bearing != null && bearing.facing() == face) moving.put(bearing, support.immutable());
            }
        }
        moving.forEach((bearing, support) -> bearing.moveMount(transform, support));
    }
}

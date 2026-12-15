package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Validates both mods' placement, drill, binding and detached flight paths. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class CountermeasureIntegration {
    private static ServerLevel level;
    private static Entity remoteFlare;
    private static Entity remoteChaff;
    private static List<Entity> salvo;
    private static BindingRef automaticLauncher;
    private static long automaticReloadAt;
    private static int tick;
    private static boolean finished;
    private static final Vec3 REMOTE_ORIGIN = new Vec3(8192.5, 2000, 8192.5);

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        if (!Boolean.getBoolean("create_fire_control.countermeasureChecks")) return;
        level = event.getServer().overworld();
        try {
            level.getChunk(0, 0);
            verifyLegacyLauncher("countermeasurelauncher", new BlockPos(3, 200, 3));
            verifyLegacyLauncher("countermeasurelauncher_2", new BlockPos(8, 200, 3));
            verifyCombinedLauncher();
            verifyManualLauncher(new BlockPos(5, 220, 8));
            startAutomaticReload(new BlockPos(8, 220, 8));
            RadarChaffIntegrationChecks.verify(level);
            Set<UUID> existing = ids();
            require(MianbaoCountermeasureCompat.spawnBurst(level, new Vec3(8, 300, 8), 192) == 192,
                    "192-flare burst failed");
            salvo = MianbaoCountermeasureManager.snapshotTracked().stream().map(value -> value.entity())
                    .filter(entity -> !existing.contains(entity.getUUID())).toList();
            require(salvo.size() == 192, "burst was not registered in full");
            remoteFlare = BuiltInRegistries.ENTITY_TYPE.get(id("countermeasure")).create(level);
            require(remoteFlare != null, "native flare type missing");
            remoteFlare.setPos(REMOTE_ORIGIN.x, REMOTE_ORIGIN.y, REMOTE_ORIGIN.z);
            remoteFlare.setDeltaMovement(0.4, 0.5, 0.2);
            Set<UUID> carriers = Set.of(UUID.randomUUID());
            require(MianbaoCountermeasureManager.registerLaunched(remoteFlare, carriers), "remote registration failed");
            require(MianbaoCountermeasureManager.snapshotTracked().stream().anyMatch(value ->
                    value.entity() == remoteFlare && value.carrierIds().equals(carriers)), "carrier association lost");
            Vec3 chaffOrigin = REMOTE_ORIGIN.add(1, 0, 0);
            require(MianbaoCountermeasureCompat.releaseCountermeasures(level, BlockPos.ZERO, chaffOrigin,
                    null, new Vec3(0.3, 0.1, 0.2), false), "remote chaff could not be released");
            remoteChaff = MianbaoCountermeasureManager.snapshotTracked().stream().filter(shot ->
                    shot.chaff() && shot.entity().position().equals(chaffOrigin))
                    .map(MianbaoCountermeasureManager.TrackedFlare::entity).findFirst().orElseThrow();
            long firstSend = level.getGameTime();
            if (firstSend % 4 == 0) firstSend++;
            var updates = MianbaoCountermeasureManager.collectUpdates(level, firstSend);
            require(updates.stream().anyMatch(round -> round.id().equals(remoteFlare.getUUID()) && !round.chaff())
                            && updates.stream().anyMatch(round -> round.id().equals(remoteChaff.getUUID()) && round.chaff()),
                    "both new releases must enter the first broadcast outside the periodic update interval");
        } catch (Throwable error) { finish(error); }
    }

    private static void verifyLegacyLauncher(String path, BlockPos pos) {
        var state = BuiltInRegistries.BLOCK.get(id(path)).defaultBlockState();
        require(!state.isAir(), "native launcher missing: " + path);
        if (state.hasProperty(BlockStateProperties.FACING)) state = state.setValue(BlockStateProperties.FACING, Direction.UP);
        var reload = state.getBlock().getStateDefinition().getProperty("reload");
        if (reload instanceof BooleanProperty lock) state = state.setValue(lock, false);
        level.setBlockAndUpdate(pos, state);
        var blockEntity = level.getBlockEntity(pos);
        require(blockEntity != null, "launcher block entity missing");
        blockEntity.getPersistentData().putDouble("ammo", 2);
        BindingRef ref = BindingRef.capture(level, pos);
        require(MianbaoCountermeasureCompat.fireOne(level, ref), "legacy launcher did not fire: " + path);
        require(MianbaoCountermeasureCompat.getAmmoCount(level, ref) == 1, "legacy ammo was not consumed: " + path);
    }

    private static void verifyCombinedLauncher() {
        BlockPos pos = new BlockPos(67, 220, 3);
        level.getChunk(pos);
        level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
        require(BuiltInRegistries.ITEM.get(id("chaff_launcher")) instanceof BlockItem, "combined launcher item missing");
        var item = (BlockItem) BuiltInRegistries.ITEM.get(id("chaff_launcher"));
        var player = FakePlayerFactory.getMinecraft(level);
        player.setPos(pos.getX() + 2.0, pos.getY(), pos.getZ() + 0.5);
        ItemStack stack = new ItemStack(item, 2);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        BlockHitResult support = hit(pos.below());
        BlockHitResult top = hit(pos);
        require(item.place(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, support)).consumesAction(),
                "single launcher could not be placed");
        BindingRef ref = BindingRef.capture(level, pos);
        var bound = ref.resolve(level);
        var original = level.getBlockState(pos);
        require(bound != null && MianbaoCountermeasureCompat.isLauncher(original), "fire-control binding missing");
        require(item.place(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, top)).consumesAction(),
                "second launcher could not replace the single mount");
        var doubleState = level.getBlockState(pos);
        require(doubleState.getBlock().getStateDefinition().getProperty("launchers") instanceof IntegerProperty,
                "launcher count state unavailable");
        var count = (IntegerProperty) doubleState.getBlock().getStateDefinition().getProperty("launchers");
        require(doubleState.getValue(count) == 2 && ref.resolve(level) == bound, "pair lost the existing binding");

        ItemStack drill = new ItemStack(BuiltInRegistries.ITEM.get(id("dianzuan")));
        player.setItemInHand(InteractionHand.MAIN_HAND, drill);
        var before = doubleState.getCollisionShape(level, pos).bounds();
        useDrill(player, drill, top, 1);
        var shiftedState = level.getBlockState(pos);
        var shifted = shiftedState.getCollisionShape(level, pos).bounds();
        require(shifted.getCenter().distanceToSqr(before.getCenter().add(0, 0, -1.0 / 16)) < 1e-12,
                "forward drill adjustment on a floor-mounted launcher must stay in the grid's horizontal plane");
        useDrill(player, drill, top, 3);
        var pose = bound.getPersistentData().getCompound("MianbaoRackPose");
        require(Math.abs(pose.getCompound("Rotation").getDouble("Z")) > 0.001, "drill face rotation was not saved");
        require(!before.equals(level.getBlockState(pos).getCollisionShape(level, pos).bounds()), "collision ignored drill pose");
        require(bound.getUpdateTag(level.registryAccess()).toString().contains("Rotation"), "drill pose not synced");

        Set<UUID> existing = ids();
        require(MianbaoCountermeasureCompat.canFire(level, ref) && MianbaoCountermeasureCompat.fireOne(level, ref),
                "bound paired launcher did not fire");
        var spawned = MianbaoCountermeasureManager.snapshotTracked().stream()
                .filter(shot -> !existing.contains(shot.entity().getUUID())).toList();
        require(spawned.size() == 4 && spawned.stream().filter(shot -> shot.chaff()).count() == 2,
                "paired release must contain two flares and two chaff clouds");
        var flares = spawned.stream().filter(shot -> !shot.chaff()).map(shot -> shot.entity()).toList();
        Vec3 muzzleSeparation = flares.get(0).position().subtract(flares.get(1).position());
        require(Math.abs(muzzleSeparation.x) > 0.1 && Math.abs(muzzleSeparation.z) > 0.1,
                "flight muzzle did not roll with the adjusted dual model");
        require(MianbaoCountermeasureCompat.getAmmoCount(level, ref) == 236, "paired launcher did not consume four rounds");
    }

    private static void verifyManualLauncher(BlockPos pos) {
        var player = FakePlayerFactory.getMinecraft(level);
        player.setPos(pos.getX() + 2.0, pos.getY(), pos.getZ() + 0.5);
        player.getAbilities().instabuild = false;
        var item = (BlockItem) BuiltInRegistries.ITEM.get(id("chaff_launcher_manual"));
        level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
        ItemStack launcherStack = new ItemStack(item, 2);
        player.setItemInHand(InteractionHand.MAIN_HAND, launcherStack);
        require(item.place(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, launcherStack, hit(pos.below())))
                .consumesAction(), "manual launcher could not be placed");
        BindingRef ref = BindingRef.capture(level, pos);
        require(ref != null && !MianbaoCountermeasureCompat.canFire(level, ref)
                && !MianbaoCountermeasureCompat.fireOne(level, ref), "manual launcher started with ammunition");

        ItemStack small = new ItemStack(BuiltInRegistries.ITEM.get(id("chaff_ammo")), 15);
        ItemStack chaff = new ItemStack(small.getItem(), 64);
        ItemStack flare = new ItemStack(BuiltInRegistries.ITEM.get(id("countermeasureammo")), 64);
        loadAmmo(player, pos, small);
        require(small.isEmpty() && ammo(pos, "ChaffAmmo") == 15, "partial chaff stack did not load at once");
        loadAmmo(player, pos, chaff);
        require(chaff.getCount() == 19 && ammo(pos, "ChaffAmmo") == 60, "chaff stack lost excess rounds");
        loadAmmo(player, pos, chaff);
        require(chaff.getCount() == 19, "full launcher consumed chaff");

        Set<UUID> before = ids();
        require(MianbaoCountermeasureCompat.fireOne(level, ref), "chaff-only release failed");
        var spawned = MianbaoCountermeasureManager.snapshotTracked().stream()
                .filter(shot -> !before.contains(shot.entity().getUUID())).toList();
        require(spawned.size() == 1 && spawned.getFirst().chaff(), "chaff-only release manufactured a flare");
        loadAmmo(player, pos, flare);
        require(flare.getCount() == 4 && ammo(pos, "FlareAmmo") == 60, "flare stack deduction or capacity differed");

        Set<UUID> beforeRedstone = ids();
        level.setBlockAndUpdate(pos.east(), Blocks.REDSTONE_BLOCK.defaultBlockState());
        var fromRedstone = MianbaoCountermeasureManager.snapshotTracked().stream()
                .filter(shot -> !beforeRedstone.contains(shot.entity().getUUID())).toList();
        require(fromRedstone.size() == 2 && fromRedstone.stream().anyMatch(MianbaoCountermeasureManager.TrackedFlare::chaff),
                "redstone did not actively release both types without a fire-control trigger");
        level.updateNeighborsAt(pos.east(), Blocks.REDSTONE_BLOCK);
        require(ammo(pos, "FlareAmmo") == 59 && ammo(pos, "ChaffAmmo") == 58, "steady redstone fired twice");
        level.removeBlock(pos.east(), false);
        level.setBlockAndUpdate(pos.east(), Blocks.REDSTONE_BLOCK.defaultBlockState());
        level.removeBlock(pos.east(), false);
        require(ammo(pos, "FlareAmmo") == 58 && ammo(pos, "ChaffAmmo") == 57, "second rising edge did not fire");

        var bound = ref.resolve(level);
        player.setItemInHand(InteractionHand.MAIN_HAND, launcherStack);
        require(item.place(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, launcherStack, hit(pos)))
                .consumesAction() && ref.resolve(level) == bound, "paired manual launcher lost the binding");
        chaff.setCount(64);
        loadAmmo(player, pos, chaff);
        require(chaff.getCount() == 4 && ammo(pos, "ChaffAmmo") == 117, "one interaction loaded more than 60 chaff rounds");
        loadAmmo(player, pos, chaff);
        require(chaff.getCount() == 1 && ammo(pos, "ChaffAmmo") == 120 && ammo(pos, "FlareAmmo") == 58,
                "paired launcher did not preserve ammunition and expand capacity");
        verifySavedAmmo(bound, 58, 120, 0);
    }

    private static void loadAmmo(net.minecraft.world.entity.player.Player player, BlockPos pos, ItemStack stack) {
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        require(level.getBlockState(pos).useItemOn(stack, level, player, InteractionHand.MAIN_HAND, hit(pos)).consumesAction(),
                "ammunition item did not reach the normal right-click loading path");
    }

    private static int ammo(BlockPos pos, String tag) {
        return level.getBlockEntity(pos).saveWithoutMetadata(level.registryAccess()).getInt(tag);
    }

    private static void verifySavedAmmo(BlockEntity loaded, int flare, int chaff, long reloadAt) {
        var restored = BlockEntity.loadStatic(loaded.getBlockPos(), loaded.getBlockState(),
                loaded.saveWithFullMetadata(level.registryAccess()), level.registryAccess());
        require(restored != null, "saved launcher could not be restored");
        var tag = restored.saveWithoutMetadata(level.registryAccess());
        require(tag.getInt("FlareAmmo") == flare && tag.getInt("ChaffAmmo") == chaff && tag.getLong("ReloadAt") == reloadAt,
                "ammunition or reload deadline changed after save/load");
    }

    private static void startAutomaticReload(BlockPos pos) {
        level.setChunkForced(0, 0, true);
        level.setBlockAndUpdate(pos, BuiltInRegistries.BLOCK.get(id("chaff_launcher")).defaultBlockState());
        automaticLauncher = BindingRef.capture(level, pos);
        require(MianbaoCountermeasureCompat.getAmmoCount(level, automaticLauncher) == 120, "automatic launcher was not full");
        var blockEntity = automaticLauncher.resolve(level);
        var oneShot = blockEntity.saveWithoutMetadata(level.registryAccess());
        oneShot.putInt("FlareAmmo", 1);
        oneShot.putInt("ChaffAmmo", 1);
        blockEntity.loadWithComponents(oneShot, level.registryAccess());
        require(MianbaoCountermeasureCompat.fireOne(level, automaticLauncher)
                && !MianbaoCountermeasureCompat.canFire(level, automaticLauncher), "automatic launcher did not enter reload");
        automaticReloadAt = level.getGameTime() + 300;
        verifySavedAmmo(blockEntity, 0, 0, automaticReloadAt);
    }

    private static void useDrill(net.minecraft.world.entity.player.Player player, ItemStack drill,
                                 BlockHitResult hit, int mode) {
        CustomData.update(DataComponents.CUSTOM_DATA, drill, tag -> tag.putInt("RackDrillMode", mode));
        var event = NeoForge.EVENT_BUS.post(new PlayerInteractEvent.RightClickBlock(player, InteractionHand.MAIN_HAND,
                hit.getBlockPos(), hit));
        require(event.isCanceled(), "drill did not recognize combined launcher");
    }

    private static BlockHitResult hit(BlockPos pos) {
        return new BlockHitResult(Vec3.atCenterOf(pos).add(0, 0.5, 0), Direction.UP, pos, false);
    }

    private static Set<UUID> ids() {
        return MianbaoCountermeasureManager.snapshotTracked().stream().map(shot -> shot.entity().getUUID())
                .collect(Collectors.toSet());
    }

    @SubscribeEvent
    public static void tick(ServerTickEvent.Post event) {
        if (level == null || finished) return;
        try {
            tick++;
            require(level.getChunkSource().getChunkNow(512, 512) == null, "countermeasure flight loaded its remote chunk");
            if (tick == 8) {
                require(remoteFlare.tickCount >= 7 && remoteFlare.position().distanceTo(REMOTE_ORIGIN) > 1,
                        "detached flare did not advance");
                require(level.getEntity(remoteFlare.getUUID()) == null, "detached flare registered as a world entity");
                require(remoteChaff.tickCount >= 7 && remoteChaff.position().distanceTo(REMOTE_ORIGIN) > 1.5
                        && level.getEntity(remoteChaff.getUUID()) == null, "detached chaff failed to remain outside chunk tracking");
                require(salvo.stream().allMatch(entity -> MianbaoCountermeasureManager.isTrackedId(entity.getUUID())),
                        "mathematical salvo lost flares early");
            }
            if (tick == 210) require(remoteFlare.isRemoved() && remoteChaff.isRemoved()
                            && MianbaoCountermeasureManager.snapshotTracked().isEmpty(), "countermeasure records leaked after expiry");
            if (level.getGameTime() < automaticReloadAt) {
                require(MianbaoCountermeasureCompat.getAmmoCount(level, automaticLauncher) == 0,
                        "automatic launcher reloaded before 15 seconds");
                return;
            }
            require(MianbaoCountermeasureCompat.getAmmoCount(level, automaticLauncher) == 120,
                    "automatic launcher failed to reload at 15 seconds");
            StabilizedTurret.LOGGER.info("COUNTERMEASURE CHECK: PASS paired mounts, loading, 15-second refill, redstone and chunk-free broadcast");
            finish(null);
        } catch (Throwable error) { finish(error); }
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("mianbaos_modernwarfare", path);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void finish(Throwable error) {
        finished = true;
        if (error != null) StabilizedTurret.LOGGER.error("COUNTERMEASURE CHECK FAILED", error);
        try { Files.writeString(Path.of("countermeasure-integration-result.txt"), error == null ? "PASS" : "FAIL: " + error); }
        catch (Exception failure) { throw new RuntimeException(failure); }
        finally { if (level != null) level.getServer().halt(false); }
    }
}

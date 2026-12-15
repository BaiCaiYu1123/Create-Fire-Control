package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingEntity;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearings;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlockEntity;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineLaunches;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineSpaceBlock;
import dev.ryanhcode.sable.Sable;
import dev.simulated_team.simulated.content.blocks.swivel_bearing.SwivelBearingBlock;
import dev.simulated_team.simulated.content.blocks.swivel_bearing.SwivelBearingBlockEntity;
import dev.simulated_team.simulated.content.blocks.swivel_bearing.link_block.SwivelBearingPlateBlock;
import dev.simulated_team.simulated.content.blocks.swivel_bearing.link_block.SwivelBearingPlateBlockEntity;
import com.hooya.stabilizedturret.client.ClientBindingState;
import com.hooya.stabilizedturret.network.BindingSessionPayload;
import com.hooya.stabilizedturret.content.loader.MzLoaderAutomation;
import com.hooya.stabilizedturret.network.MzSettingsPayload;
import com.hooya.stabilizedturret.content.loader.CannonAutoLoader;
import com.simibubi.create.AllItems;
import com.simibubi.create.content.contraptions.actors.seat.SeatBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Highest-priority wrench interception. While a binding session exists the
 * click is always consumed, including invalid targets, so Create never rotates
 * the bearing/chair/sight underneath the operation.
 */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class StabilizerBindingHandler {
    private static final long BINDING_TIMEOUT_TICKS = 20L * 60L * 10L;
    private static final String MAGAZINE_MESSAGE = "message.create_fire_control.folding_magazine.";
    private static final Map<UUID, PendingBinding> PENDING = new HashMap<>();
    private static final ThreadLocal<Vec3> BINDING_OBSERVER=new ThreadLocal<>();

    @SubscribeEvent
    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)
                || !PENDING.containsKey(player.getUUID())) return;
        PendingBinding pending = PENDING.get(player.getUUID());
        if (pending == null) return;
        if (pending.expiresAt() < player.level().getGameTime()
                || !pending.source().isInDimension(player.level())
                || !AllItems.WRENCH.isIn(player.getMainHandItem())
                && !AllItems.WRENCH.isIn(player.getOffhandItem())) {
            cancelBinding(player, false);
            return;
        }
        if(player.tickCount%40==0) {
            if (pending.kind() == BindingKind.AIRCRAFT_RACK) {
                if (validRack(player.serverLevel(), pending.source())) sendRackCandidates(player, pending.source());
                else cancelBinding(player, false);
            } else {
                Object source=pending.source().resolve(player.level());
                if(source instanceof StabilizerControllerBlockEntity || source instanceof CannonAutoLoader)
                    sendCandidates(player,bindingPayloadFor(player,source));
                else cancelBinding(player,false);
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            PendingBinding pending=PENDING.remove(player.getUUID());if(pending!=null)pending.lease().close();
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onBlockBroken(BlockEvent.BreakEvent event) {
        if (event.getLevel() instanceof Level level && !level.isClientSide) {
            ControllerTracker.invalidateBindingsAt(level, event.getPos());
            com.hooya.stabilizedturret.content.display.ConnectedDisplayBlockEntity
                    .invalidateBindingsAt(level, event.getPos());
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (com.hooya.stabilizedturret.content.magazine.MountEditor.interact(event)) return;
        Level level = event.getLevel();
        BlockPos clickedPos = event.getPos();
        boolean wrench = AllItems.WRENCH.isIn(event.getItemStack());
        if (!wrench && event.getEntity().isShiftKeyDown()
                && event.getHand() == net.minecraft.world.InteractionHand.MAIN_HAND
                && level.getBlockEntity(clickedPos) instanceof CannonAutoLoader loader) {
            consume(event);
            if (event.getEntity() instanceof ServerPlayer player) MzSettingsPayload.open(player, loader);
            return;
        }
        if (level.isClientSide) {
            // Client-side cancellation must NOT call protectedBearing() ->
            // findBoundAssembledBearing() -> Sable.HELPER.getContaining().
            // That call resolves Sable sublevel bindings on the render thread
            // and blocks indefinitely when a sublevel is mid-physics-sync
            // (e.g. immediately after CBC-AT projectile impacts), causing the
            // game to freeze when right-clicking any bearing part while holding
            // a Create linked controller or Create Tweaked Controllers advanced
            // remote.
            //
            // Use the Sable-API-free fast check to classify the click. Block
            // items must always pass through: cancelling this event prevents
            // Minecraft from even attempting placement (and also suppresses
            // the normal block-placement sound). Only empty-hand and wrench
            // interactions require bearing protection.
            if (wrench && (level.getBlockEntity(clickedPos) instanceof StabilizerControllerBlockEntity
                    || level.getBlockEntity(clickedPos) instanceof CannonAutoLoader
                    || ClientBindingState.isActive() || selectsRack(event))) {
                consume(event);
                return;
            }
            if (isBearingPart(level, clickedPos)) {
                if (event.getItemStack().getItem() instanceof BlockItem) {
                    return;
                }
                boolean boundBearing = ControllerTracker.isBoundBearingFast(level, clickedPos);
                boolean emptyHand = event.getItemStack().isEmpty();
                boolean sneak = event.getEntity() != null && event.getEntity().isShiftKeyDown();
                if (!emptyHand && !wrench) {
                    return;
                }
                if (boundBearing) {
                    // Bound+assembled dual-stabilizer bearing: only wrench+sneak
                    // passes through to the server, which calls
                    // bearing.disassemble() (cancel assembly) instead of Sable's
                    // default wrench dismantle. Everything else is cancelled so
                    // Sable never rotates the angle from a stray click.
                    if (!(wrench && sneak)) {
                        consume(event);
                    }
                }
            }
            return;
        }
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }

        PendingBinding pending = PENDING.get(player.getUUID());

        if (wrench && level.getBlockEntity(clickedPos) instanceof StabilizerControllerBlockEntity controller) {
            AutoDefenseDisplayBindingHandler.cancel(player);
            BindingRef controllerRef = BindingRef.capture(level, clickedPos);
            if (pending != null && pending.kind() == BindingKind.FIRE_CONTROL
                    && pending.source().equals(controllerRef)) {
                cancelBinding(player, false);
                player.displayClientMessage(
                        Component.translatable("message.create_fire_control.binding.cancelled"),
                        true
                );
            } else {
                if(pending!=null)pending.lease().close();
                PENDING.put(player.getUUID(), new PendingBinding(
                        BindingKind.FIRE_CONTROL, controllerRef,
                        level.getGameTime() + BINDING_TIMEOUT_TICKS,new BindingSourceLease(player.serverLevel(),controllerRef)));
                sendCandidates(player,bindingPayloadFor(player,controller));
                player.displayClientMessage(
                        Component.translatable("message.create_fire_control.binding.select_module"),
                        true
                );
            }
            consume(event);
            return;
        }

        if (wrench && level.getBlockEntity(clickedPos) instanceof CannonAutoLoader loader) {
            AutoDefenseDisplayBindingHandler.cancel(player);
            BindingRef loaderRef = BindingRef.capture(level, clickedPos);
            if (pending != null && pending.kind() == BindingKind.CANNON_LOADER
                    && pending.source().equals(loaderRef)) {
                cancelBinding(player, false);
                player.displayClientMessage(
                        Component.translatable("message.create_fire_control.binding.cancelled"), true);
            } else {
                if(pending!=null)pending.lease().close();
                PENDING.put(player.getUUID(), new PendingBinding(
                        BindingKind.CANNON_LOADER, loaderRef,
                        level.getGameTime() + BINDING_TIMEOUT_TICKS,new BindingSourceLease(player.serverLevel(),loaderRef)));
                sendCandidates(player,bindingPayloadFor(player,loader));
                player.displayClientMessage(Component.translatable(
                        "message.create_fire_control.mz.select"), true);
            }
            consume(event);
            return;
        }

        if (wrench && pending != null) {
            // A binding click must never fall through to Create/Aeronautics.
            consume(event);
            if (pending.expiresAt() < level.getGameTime()) {
                cancelBinding(player, false);
                player.displayClientMessage(Component.translatable(
                        "message.create_fire_control.binding.cancelled"), true);
                return;
            }
            if (pending.kind() == BindingKind.AIRCRAFT_RACK) {
                if (selectsRack(event)) selectRack(player, event, pending);
                else bindMagazine(player, event, pending);
                return;
            }
            if (pending.kind() == BindingKind.CANNON_LOADER) {
                if (!(pending.source().resolve(level) instanceof CannonAutoLoader loader)) {
                    cancelBinding(player, false);
                    player.displayClientMessage(Component.translatable(
                            "message.create_fire_control.binding.cancelled"), true);
                    return;
                }
                RemoteControllerCompat.Type terminal = loaderTerminal(level, clickedPos);
                if (terminal != null) {
                    loader.selection().bindTerminal(terminal, BindingRef.capture(level, clickedPos));
                    sendCandidates(player, bindingPayloadFor(player, loader));
                    player.displayClientMessage(Component.translatable("message.create_fire_control.mz.bound"), true);
                    return;
                }
                if (!MzLoaderAutomation.isSupportedMount(level, clickedPos)) {
                    sendCandidates(player,bindingPayloadFor(player,loader));
                    player.displayClientMessage(Component.translatable(
                            "message.create_fire_control.mz.select"), true);
                    return;
                }
                loader.bindCannonMount(BindingRef.capture(level, clickedPos));
                PENDING.put(player.getUUID(),new PendingBinding(pending.kind(),pending.source(),level.getGameTime()+BINDING_TIMEOUT_TICKS,pending.lease()));
                sendCandidates(player,bindingPayloadFor(player,loader));
                player.displayClientMessage(Component.translatable(
                        "message.create_fire_control.loader_binding.success"), true);
                return;
            }
            if (!(pending.source().resolve(level) instanceof StabilizerControllerBlockEntity controller)) {
                cancelBinding(player, false);
                player.displayClientMessage(
                        Component.translatable("message.create_fire_control.binding.cancelled"),
                        true
                );
                return;
            }

            BindingSlot detected = detectBindingSlot(level, clickedPos);
            if (detected == null) {
                sendCandidates(player,bindingPayloadFor(player,controller));
                player.displayClientMessage(
                        Component.translatable("message.create_fire_control.binding.invalid_auto"),
                        true
                );
                return;
            }

            BindingRef target = BindingRef.capture(level, clickedPos);
            if (detected == BindingSlot.BEARING
                    && level.getBlockState(clickedPos).getBlock() instanceof SwivelBearingBlock bearingBlock) {
                BindingSlot defaultRole = bearingBlock.getRotationAxis(level.getBlockState(clickedPos))
                        == net.minecraft.core.Direction.Axis.Y ? BindingSlot.YAW : BindingSlot.PITCH;
                // Every newly bound swivel bearing is assigned from its
                // physical rotation axis.  The controller keeps both roles
                // as lists, while the device page still permits moving an
                // individual bearing to the other role manually.
                detected = defaultRole;
            }
            controller.bind(detected, target);
            sendCandidates(player,bindingPayloadFor(player,controller));
            PENDING.put(player.getUUID(),new PendingBinding(pending.kind(),pending.source(),level.getGameTime()+BINDING_TIMEOUT_TICKS,pending.lease()));
            player.displayClientMessage(
                    Component.translatable("message.create_fire_control.binding.success", detected.displayName()),
                    true
            );
            return;
        }
        // Do not resolve every loaded controller for an ordinary block click.
        // In particular, controller items such as Create Tweaked Controllers'
        // advanced remote emit RightClickBlock before their own use action.
        // Resolving Sable sublevel bindings here can stall both logical sides
        // while a freshly placed physical structure is still synchronizing.
        if (!isBearingPart(level, clickedPos)) {
            return;
        }

        // Placement belongs to Minecraft/Create. Never consume it merely
        // because the clicked bearing is a dual-stabilizer bearing.
        if (event.getItemStack().getItem() instanceof BlockItem
                || (!event.getItemStack().isEmpty() && !wrench)) {
            return;
        }

        SwivelBearingBlockEntity bearing = protectedBearing(level, clickedPos);
        if (bearing != null) {
            consume(event);
            if (wrench && player.isShiftKeyDown()) {
                bearing.disassemble();
                player.displayClientMessage(
                        Component.translatable("message.create_fire_control.bearing.disassembled"),
                        true
                );
            } else {
                player.displayClientMessage(
                        Component.translatable("message.create_fire_control.bearing.disassemble_requires_wrench"),
                        true
                );
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void startRackBinding(PlayerInteractEvent.RightClickBlock event) {
        // Existing fire-control, display and engine sessions handle their own targets first.
        if (event.getEntity() instanceof ServerPlayer player && AllItems.WRENCH.isIn(event.getItemStack())
                && selectsRack(event)) selectRack(player, event, null);
    }

    private static boolean selectsRack(PlayerInteractEvent.RightClickBlock event) {
        return !event.getEntity().isShiftKeyDown()
                && FoldingMagazineLaunches.supportsRack(event.getLevel().getBlockState(event.getPos()));
    }

    private static boolean validRack(ServerLevel level, BindingRef rack) {
        return level.hasChunkAt(rack.pos()) && rack.isSameTarget(level)
                && FoldingMagazineLaunches.supportsRack(level.getBlockState(rack.pos()));
    }

    private static void selectRack(ServerPlayer player, PlayerInteractEvent.RightClickBlock event, PendingBinding pending) {
        consume(event);
        ServerLevel level = player.serverLevel();
        if (!canEditMagazineLink(player, event.getPos())) return;
        BindingRef rack = BindingRef.capture(level, event.getPos());
        if (pending != null && rack.equals(pending.source())) {
            cancelBinding(player, true);
            return;
        }
        if (pending != null) pending.lease().close();
        PENDING.put(player.getUUID(), new PendingBinding(BindingKind.AIRCRAFT_RACK, rack,
                level.getGameTime() + BINDING_TIMEOUT_TICKS, new BindingSourceLease(level, rack)));
        sendRackCandidates(player, rack);
        magazineMessage(player, "select_magazine");
    }

    private static void bindMagazine(ServerPlayer player, PlayerInteractEvent.RightClickBlock event, PendingBinding pending) {
        ServerLevel level = player.serverLevel();
        BindingRef rack = pending.source();
        if (!validRack(level, rack) || !level.mayInteract(player, rack.pos())) {
            cancelBinding(player, true);
            return;
        }
        BlockPos clicked = event.getPos();
        if (!canEditMagazineLink(player, clicked)) return;
        BlockPos anchor = FoldingMagazineSpaceBlock.anchor(level, clicked, player, event.getHitVec().getLocation());
        if (anchor == null || !level.mayInteract(player, anchor)
                || !(level.getBlockEntity(anchor) instanceof FoldingMagazineBlockEntity)) {
            magazineMessage(player, "select_magazine");
            return;
        }
        boolean bound = FoldingMagazineLaunches.toggleBinding(level, BindingRef.capture(level, anchor), rack);
        PENDING.put(player.getUUID(), new PendingBinding(pending.kind(), rack,
                level.getGameTime() + BINDING_TIMEOUT_TICKS, pending.lease()));
        sendRackCandidates(player, rack);
        magazineMessage(player, bound ? "bound" : "unbound");
    }

    private static boolean canEditMagazineLink(ServerPlayer player, BlockPos clicked) {
        return player.mayBuild() && player.canInteractWithBlock(clicked, 1) && player.serverLevel().mayInteract(player, clicked);
    }

    private static void sendRackCandidates(ServerPlayer player, BindingRef rack) {
        ServerLevel level = player.serverLevel();
        Set<BoundTarget> bound = new HashSet<>();
        for (BindingRef door : FoldingMagazineLaunches.boundDoors(level, rack)) {
            bound.add(new BoundTarget(door.pos(), door.subLevelId()));
        }
        Set<BindingSessionPayload.Candidate> candidates = new LinkedHashSet<>();
        for (BoundTarget door : bound) {
            candidates.add(new BindingSessionPayload.Candidate(door.pos(), door.subLevelId(), true));
        }
        Vec3 observer = Sable.HELPER.projectOutOfSubLevel(level, player.position());
        BindingCandidateCollector.collect(level, rack.pos(), observer, (pos, body) -> {
            if (level.getBlockEntity(pos) instanceof FoldingMagazineBlockEntity) {
                candidates.add(new BindingSessionPayload.Candidate(pos, body, bound.contains(new BoundTarget(pos, body))));
            }
        });
        sendCandidates(player, new BindingSessionPayload(true, List.copyOf(candidates)));
    }

    private static void magazineMessage(ServerPlayer player, String key) {
        player.displayClientMessage(Component.translatable(MAGAZINE_MESSAGE + key), true);
    }

    private static SwivelBearingBlockEntity protectedBearing(Level level, BlockPos pos) {
        return ControllerTracker.findBoundAssembledBearing(level, pos);
    }

    private static boolean isBearingPart(Level level, BlockPos pos) {
        net.minecraft.world.level.block.entity.BlockEntity blockEntity = level.getBlockEntity(pos);
        return blockEntity instanceof SwivelBearingBlockEntity
                || blockEntity instanceof SwivelBearingPlateBlockEntity
                || level.getBlockState(pos).getBlock() instanceof SwivelBearingPlateBlock;
    }

    static BindingSlot detectBindingSlot(Level level, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof SwivelBearingBlockEntity) {
            return BindingSlot.BEARING;
        }
        if (ElectroOpticalPodCompat.isPod(level, pos)) {
            return BindingSlot.POD;
        }

        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof SeatBlock
                || "interiors".equals(state.getBlockHolder().unwrapKey()
                .map(key -> key.location().getNamespace()).orElse(""))) {
            return BindingSlot.SEAT;
        }

        net.minecraft.world.level.block.entity.BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity != null && CannonMountCompat.isCannonMount(blockEntity)) {
            return BindingSlot.CANNON_MOUNT;
        }
        ResourceLocation id = level.registryAccess()
                .registryOrThrow(net.minecraft.core.registries.Registries.BLOCK)
                .getKey(state.getBlock());
        if (id != null) {
            String namespace = id.getNamespace();
            String path = id.getPath();
            if ("create_flight_control".equals(namespace)
                    && "forward_indicator".equals(path)) {
                return BindingSlot.FORWARD_INDICATOR;
            }
            if ("createbigcannons".equals(namespace) && path.contains("mount")) {
                return BindingSlot.CANNON_MOUNT;
            }
        }

        if (MianbaoBallisticMissileCompat.isBindingTarget(state)) {
            return BindingSlot.BALLISTIC_MISSILE_LAUNCHER;
        }
        if (MianbaoMissileCompat.isLauncher(state)) return BindingSlot.MISSILE_LAUNCHER;
        if (blockEntity instanceof com.simibubi.create.content.contraptions.bearing.MechanicalBearingBlockEntity) {
            return BindingSlot.RADAR_BEARING;
        }
        if (MianbaoAirDefenseCompat.isLauncher(state)) return BindingSlot.AA_MISSILE_LAUNCHER;
        if (MianbaoAircraftCompat.isRack(state)) return BindingSlot.AIRCRAFT_MISSILE_RACK;
        if (MianbaoRocketPodCompat.isPod(state)) return BindingSlot.AIRCRAFT_ROCKET_POD;
        if (MianbaoCannonTurretPodCompat.isCannonTurret(level, pos)) {
            return BindingSlot.CANNON_TURRET_POD;
        }
        if (MianbaoCountermeasureCompat.isLauncher(state)) {
            return BindingSlot.COUNTERMEASURE_LAUNCHER;
        }
        if (MianbaoRemoteWeaponStationCompat.isStation(level, pos)) {
            return BindingSlot.REMOTE_WEAPON_STATION;
        }
        if (MianbaoAircraftCompat.isRadar(state)) return BindingSlot.AIRCRAFT_RADAR;
        if (blockEntity instanceof com.hooya.stabilizedturret.content.iff.IffTransponderBlockEntity) {
            return BindingSlot.IFF_TRANSPONDER;
        }
        if (RemoteControllerCompat.isTerminal(level, pos, RemoteControllerCompat.Type.WIRELESS)) {
            return BindingSlot.WIRELESS_CONTROLLER_HUB;
        }
        if (RemoteControllerCompat.isTerminal(level, pos, RemoteControllerCompat.Type.NORMAL)) {
            return BindingSlot.REMOTE_CONTROLLER_HUB;
        }
        if (RemoteControllerCompat.isTerminal(level, pos, RemoteControllerCompat.Type.ADVANCED)) {
            return BindingSlot.TWEAKED_CONTROLLER_HUB;
        }
        return null;
    }
    private static BindingSessionPayload bindingPayload(
            StabilizerControllerBlockEntity controller
    ) {
        return new BindingSessionPayload(true, findBindingCandidates(controller));
    }
    private static BindingSessionPayload bindingPayloadFor(ServerPlayer player,Object source) {
        BINDING_OBSERVER.set(Sable.HELPER.projectOutOfSubLevel(player.level(),player.position()));
        try {return source instanceof StabilizerControllerBlockEntity controller?bindingPayload(controller):bindingPayload((CannonAutoLoader)source);}
        finally {BINDING_OBSERVER.remove();}
    }

    public static boolean bindCustomBearing(ServerPlayer player, CustomBearingEntity bearing) {
        var pending = PENDING.get(player.getUUID());
        if (pending == null || pending.kind() != BindingKind.FIRE_CONTROL) return false;
        Level level = player.level();
        if (pending.expiresAt() < level.getGameTime()
                || !(pending.source().resolve(level) instanceof StabilizerControllerBlockEntity controller)) {
            cancelBinding(player, true);
            return true;
        }
        if (!bearing.fireControl().canBind()) {
            player.displayClientMessage(Component.translatable("message.create_fire_control.binding.custom_dynamic"), true);
            return true;
        }
        var ref = BindingRef.capture(bearing);
        var role = bearing.fireControl().defaultRole();
        controller.bind(role, ref);
        if (!controller.hasBearingBinding(ref)) return false;
        PENDING.put(player.getUUID(), new PendingBinding(pending.kind(), pending.source(),
                level.getGameTime() + BINDING_TIMEOUT_TICKS, pending.lease()));
        sendCandidates(player, bindingPayloadFor(player, controller));
        player.displayClientMessage(Component.translatable("message.create_fire_control.binding.success", role.displayName()), true);
        return true;
    }
    private static void sendCandidates(ServerPlayer player,BindingSessionPayload payload){BindingSessionPayload.send(player,payload);}
    @SubscribeEvent public static void stop(net.neoforged.neoforge.event.server.ServerStoppingEvent event) {
        PENDING.values().forEach(pending->pending.lease().close());PENDING.clear();
    }

    private static BindingSessionPayload bindingPayload(CannonAutoLoader loader) {
        return new BindingSessionPayload(true, findBindingCandidates(loader));
    }

    private static java.util.List<BindingSessionPayload.Candidate> findBindingCandidates(
            StabilizerControllerBlockEntity controller
    ) {
        Level level = controller.getLevel();
        if (level == null) return java.util.List.of();
        java.util.Set<BoundTarget> boundTargets = new java.util.HashSet<>();
        for (StabilizerControllerBlockEntity.BoundDevice device : controller.getBoundDevices()) {
            BindingRef ref = device.ref();
            if (!ref.isCustomBearing()) boundTargets.add(new BoundTarget(ref.pos(), ref.subLevelId()));
        }
        var candidates = new java.util.ArrayList<>(findBindingCandidates(level, controller.getBlockPos(), boundTargets, false, false));
        Vec3 observer = BINDING_OBSERVER.get();
        if (observer == null) observer = Sable.HELPER.projectOutOfSubLevel(level, controller.getBlockPos().getCenter());
        candidates.addAll(CustomBearings.bindingCandidates(level, observer, controller::hasBearingBinding));
        return java.util.List.copyOf(candidates);
    }

    private static java.util.List<BindingSessionPayload.Candidate> findBindingCandidates(
            CannonAutoLoader loader
    ) {
        Level level = loader.getLevel();
        if (level == null) return java.util.List.of();
        java.util.Set<BoundTarget> boundTargets = new java.util.HashSet<>();
        BindingRef binding = loader.getCannonMountBinding();
        if (binding != null) {
            boundTargets.add(new BoundTarget(binding.pos(), binding.subLevelId()));
        }
        for (var type : List.of(RemoteControllerCompat.Type.ADVANCED, RemoteControllerCompat.Type.WIRELESS)) {
            BindingRef ref = loader.selection().terminal(type);
            if (ref != null && loader.selection().connected(type)) boundTargets.add(new BoundTarget(ref.pos(), ref.subLevelId()));
        }
        return findBindingCandidates(level, loader.getBlockPos(), boundTargets, true, true);
    }

    private static RemoteControllerCompat.Type loaderTerminal(Level level, BlockPos pos) {
        if (RemoteControllerCompat.isTerminal(level, pos, RemoteControllerCompat.Type.WIRELESS))
            return RemoteControllerCompat.Type.WIRELESS;
        if (RemoteControllerCompat.isTerminal(level, pos, RemoteControllerCompat.Type.ADVANCED))
            return RemoteControllerCompat.Type.ADVANCED;
        return null;
    }

    private static java.util.List<BindingSessionPayload.Candidate> findBindingCandidates(
            Level level, BlockPos sourcePos, java.util.Set<BoundTarget> boundTargets, boolean loader, boolean mz) {
        java.util.LinkedHashSet<BindingSessionPayload.Candidate> candidates=new java.util.LinkedHashSet<>();
        for(BoundTarget bound:boundTargets)
            candidates.add(new BindingSessionPayload.Candidate(bound.pos(),bound.subLevelId(),true));
        Vec3 observer=BINDING_OBSERVER.get();
        if(observer==null)observer=Sable.HELPER.projectOutOfSubLevel(level,Vec3.atCenterOf(sourcePos));
        BindingCandidateCollector.collect(level,sourcePos,observer,(pos,body)->{
            if (loader ? !MzLoaderAutomation.isSupportedMount(level, pos) && !(mz && loaderTerminal(level, pos) != null)
                    : detectBindingSlot(level, pos) == null) return;
            candidates.add(new BindingSessionPayload.Candidate(pos,body,boundTargets.contains(new BoundTarget(pos,body))));
        });
        return java.util.List.copyOf(candidates);
    }
    private static void consume(PlayerInteractEvent.RightClickBlock event) {
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
    }

    static void cancelBinding(ServerPlayer player, boolean notify) {
        PendingBinding pending=PENDING.remove(player.getUUID());
        if(pending==null)return;
        pending.lease().close();
        PacketDistributor.sendToPlayer(player, BindingSessionPayload.inactive());
        if (notify) {
            player.displayClientMessage(Component.translatable(
                    "message.create_fire_control.binding.cancelled"), true);
        }
    }

    private record BoundTarget(BlockPos pos, UUID subLevelId) {
        private BoundTarget {
            pos = pos.immutable();
        }
    }

    private enum BindingKind {
        FIRE_CONTROL,
        CANNON_LOADER,
        AIRCRAFT_RACK
    }

    private record PendingBinding(BindingKind kind, BindingRef source, long expiresAt,BindingSourceLease lease) {
    }

    private StabilizerBindingHandler() {
    }
}

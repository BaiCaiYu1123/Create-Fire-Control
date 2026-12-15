package com.hooya.stabilizedturret.content.loader;

import com.hooya.stabilizedturret.client.Type10LoaderClientSound;
import com.hooya.stabilizedturret.content.controller.BindingRef;
import com.hooya.stabilizedturret.network.Type10LoaderAnimationPayload;
import com.hooya.stabilizedturret.registry.ModBlockEntities;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.animatable.GeoBlockEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.*;
import software.bernie.geckolib.util.GeckoLibUtil;

import java.util.UUID;

/** Thirteen-round bustle rack sharing the MZ/AZ mount binding and loading bridge. */
public class Type10LoaderBlockEntity extends BlockEntity
        implements GeoBlockEntity, BlockEntitySubLevelActor, CannonAutoLoader {
    public static final int MAX_LOADED = 13;
    public static final int SLOT_MASK = (1 << MAX_LOADED) - 1;
    public static final String ANIMATION_NAME = "animation";
    public static final int ANIM_TICKS = 88;
    public static final int OPEN_BREECH_TICKS = 20;
    /** The source shell shrinks into the chamber at 2.64 seconds. */
    public static final int INSERT_TICKS = 53;
    /** Close after the rammer has returned at 3.56 seconds. */
    public static final int CLOSE_BREECH_TICKS = 72;

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    private final MzRack rack = new MzRack(MAX_LOADED, false);
    private final LoaderSelection selection = new LoaderSelection(this, rack, this::sync);
    private int cycleSlot;
    private boolean detonating;
    private boolean wasPowered;
    private boolean powerStateInitialized;
    private long playUntilTick;
    private boolean consumePending;
    private @Nullable BindingRef cannonMountBinding;
    private boolean automaticOpenPending;
    private long automaticOpenAtTick;
    private boolean automaticLoadPending;
    private long automaticLoadAtTick;
    private boolean automaticClosePending;
    private long automaticCloseAtTick;
    private @Nullable UUID automaticCannonId;
    private boolean automaticBreechOpenedByLoader;
    private long automaticPhaseProcessedTick = Long.MIN_VALUE;
    private boolean animating;
    private float animationElapsed;
    private final LoaderCycleSound cycleSound = new LoaderCycleSound();

    public Type10LoaderBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.TYPE_10_LOADER.get(), pos, state);
    }

    @Override
    public void setLevel(Level level) {
        super.setLevel(level);
        if (!level.isClientSide) MzLoaderAutomation.track(this);
    }

    public int getSlots() { return rack.slots(); }

    @Override public LoaderSelection selection() { return selection; }
    @Override public int count(MzAmmo type) { return rack.count(type); }
    public @Nullable MzAmmo ammoAt(int slot) { return rack.type(slot); }

    public void sampleAnimationTime(float partialTick) {
        animationElapsed = level == null ? 0 : Math.clamp(
                level.getGameTime() - (playUntilTick - ANIM_TICKS) + partialTick, 0f, ANIM_TICKS);
    }

    public static String animationName(int slot) {
        return slot <= 1 ? ANIMATION_NAME : ANIMATION_NAME + "_" + slot;
    }

    public boolean isAnimationPlaying() { return level != null && level.getGameTime() < playUntilTick; }

    @Override
    public int getSlotCount() { return Integer.bitCount(rack.slots()); }

    @Override
    public ItemStack getNextCartridge() {
        return rack.nextStack();
    }

    public boolean insertRound() {
        return insertRound(LoaderAmmunition.standardCartridge());
    }

    public boolean insertRound(ItemStack cartridge) {
        MzAmmo type = MzAmmo.of(cartridge);
        if (type == null || isAnimationPlaying() || !rack.insert(type, cartridge)) return false;
        selection.discover(type);
        sync();
        return true;
    }

    private void consumeRound() {
        rack.finish(true);
        sync();
    }

    private void beginCycle() {
        rack.start();
        cycleSlot = rack.active() + 1;
    }

    @Override
    public boolean beginDetonation() {
        if (detonating || rack.slots() == 0) return false;
        return detonating = true;
    }

    @Override
    public void cancelDetonation() { detonating = false; }

    @Override
    public @Nullable BindingRef getCannonMountBinding() { return cannonMountBinding; }

    @Override
    public void bindCannonMount(BindingRef binding) {
        cannonMountBinding = binding;
        sync();
    }

    @Override
    public ResourceLocation requiredBreechId() {
        return ResourceLocation.fromNamespaceAndPath("create_fire_control", "type_10_cannon_breech");
    }

    @Override
    public boolean isBusy() {
        return isAnimationPlaying() || rack.active() >= 0 || consumePending || automaticOpenPending || automaticLoadPending
                || automaticClosePending || automaticCannonId != null;
    }

    @Override
    public boolean startAutomaticCycle(UUID cannonId) {
        return startAutomaticCycle(cannonId, OPEN_BREECH_TICKS);
    }

    @Override
    public boolean startAutomaticCycle(UUID cannonId, int openDelayTicks) {
        if (level == null || level.isClientSide || cannonId == null || isBusy() || rack.slots() == 0) {
            return false;
        }
        long now = level.getGameTime();
        selection.pollAdvanced();
        beginCycle();
        playUntilTick = now + ANIM_TICKS;
        automaticOpenAtTick = now + Math.max(0, openDelayTicks);
        automaticLoadAtTick = now + INSERT_TICKS;
        automaticCloseAtTick = now + CLOSE_BREECH_TICKS;
        automaticCannonId = cannonId;
        automaticOpenPending = true;
        automaticLoadPending = true;
        automaticClosePending = false;
        automaticBreechOpenedByLoader = false;
        consumePending = false;
        sync();
        syncAnimationStart();
        return true;
    }

    private void sync() {
        setChanged();
        if (level == null || level.isClientSide) return;
        level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        if (Sable.HELPER.getContaining(this) instanceof ServerSubLevel subLevel) {
            for (UUID id : subLevel.getTrackingPlayers()) {
                if (subLevel.getLevel().getPlayerByUUID(id) instanceof ServerPlayer player) {
                    player.connection.send(getUpdatePacket());
                }
            }
        }
    }

    private void syncAnimationStart() {
        if (!(level instanceof ServerLevel server)) return;
        SubLevel containing = Sable.HELPER.getContaining(this);
        Type10LoaderAnimationPayload payload = new Type10LoaderAnimationPayload(
                worldPosition, containing == null ? null : containing.getUniqueId(),
                playUntilTick, rack.visualTypes(), cycleSlot);
        if (containing instanceof ServerSubLevel subLevel) {
            for (UUID id : subLevel.getTrackingPlayers()) {
                if (subLevel.getLevel().getPlayerByUUID(id) instanceof ServerPlayer player) {
                    sendAnimation(player, payload);
                }
            }
        } else {
            for (ServerPlayer player : server.getChunkSource().chunkMap
                    .getPlayers(new ChunkPos(worldPosition), false)) sendAnimation(player, payload);
        }
    }

    private static void sendAnimation(ServerPlayer player, Type10LoaderAnimationPayload payload) {
        if (player.connection.hasChannel(Type10LoaderAnimationPayload.TYPE)) {
            PacketDistributor.sendToPlayer(player, payload);
        }
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, Type10LoaderBlockEntity be) {
        if (!level.isClientSide && Sable.HELPER.getContaining(be) == null) be.serverTick();
    }

    @Override
    public void sable$tick(ServerSubLevel subLevel) {
        if (!subLevel.getLevel().isClientSide) serverTick();
    }

    private void serverTick() {
        if (level == null) return;
        long now = level.getGameTime();
        selection.tick();
        MzLoaderAutomation.track(this);
        if (cannonMountBinding != null && level.hasChunkAt(cannonMountBinding.pos())
                && !cannonMountBinding.isSameTarget(level)) {
            closeOwnedAutomaticBreech(automaticCannonId);
            cannonMountBinding = null;
            automaticOpenPending = automaticLoadPending = automaticClosePending = false;
            automaticCannonId = null;
            sync();
        }
        if (consumePending && now >= playUntilTick - ANIM_TICKS + INSERT_TICKS) {
            consumePending = false;
            consumeRound();
        }
        if (automaticOpenPending && now >= automaticOpenAtTick) {
            if (automaticCannonId != null && MzLoaderAutomation.isCannonAvailable(this, automaticCannonId)) {
                automaticOpenPending = false;
                automaticBreechOpenedByLoader = MzLoaderAutomation.openBreechIfClosed(this, automaticCannonId);
                if (now >= automaticLoadAtTick) automaticPhaseProcessedTick = now;
            }
            setChanged();
        }
        if (automaticLoadPending && now >= automaticLoadAtTick && !automaticOpenPending
                && automaticPhaseProcessedTick != now) {
            if (automaticCannonId != null && MzLoaderAutomation.isCannonAvailable(this, automaticCannonId)) {
                automaticLoadPending = false;
                if (MzLoaderAutomation.insertCartridge(this, automaticCannonId)) {
                    automaticClosePending = true;
                    // Consume on confirmed chamber insertion, exactly once, including after reload.
                    consumeRound();
                } else {
                    automaticClosePending = automaticBreechOpenedByLoader;
                    automaticCloseAtTick = now;
                    if (!automaticClosePending) automaticCannonId = null;
                    sync();
                }
            }
            automaticPhaseProcessedTick = now;
        }
        if (automaticClosePending && now >= automaticCloseAtTick && automaticPhaseProcessedTick != now) {
            if (closeOwnedAutomaticBreech(automaticCannonId)) {
                automaticClosePending = false;
                automaticCannonId = null;
                sync();
            }
            automaticPhaseProcessedTick = now;
        }
        if (!isAnimationPlaying() && !consumePending && !automaticLoadPending && rack.active() >= 0) {
            rack.finish(false);
            sync();
        }
        MzLoaderAutomation.tickBoundLoader(this);
        boolean powered = level.hasNeighborSignal(worldPosition);
        boolean changed = !powerStateInitialized || powered != wasPowered;
        if (powerStateInitialized && powered && !wasPowered && !isBusy() && rack.slots() != 0) {
            beginCycle();
            playUntilTick = now + ANIM_TICKS;
            consumePending = true;
            sync();
            syncAnimationStart();
        }
        wasPowered = powered;
        powerStateInitialized = true;
        if (changed) setChanged();
    }

    private boolean closeOwnedAutomaticBreech(@Nullable UUID cannonId) {
        if (automaticBreechOpenedByLoader && cannonId != null
                && !MzLoaderAutomation.closeBreechIfOpen(this, cannonId)) return false;
        automaticBreechOpenedByLoader = false;
        return true;
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        rack.save(tag, registries);
        selection.save(tag);
        tag.putInt("CycleSlot", cycleSlot);
        tag.putLong("PlayUntilTick", playUntilTick);
        tag.putBoolean("WasPowered", wasPowered);
        tag.putBoolean("PowerStateInitialized", powerStateInitialized);
        tag.putBoolean("ConsumePending", consumePending);
        if (cannonMountBinding != null) tag.put("CannonMountBinding", cannonMountBinding.save());
        tag.putBoolean("AutomaticOpenPending", automaticOpenPending);
        tag.putLong("AutomaticOpenAtTick", automaticOpenAtTick);
        tag.putBoolean("AutomaticLoadPending", automaticLoadPending);
        tag.putLong("AutomaticLoadAtTick", automaticLoadAtTick);
        tag.putBoolean("AutomaticClosePending", automaticClosePending);
        tag.putLong("AutomaticCloseAtTick", automaticCloseAtTick);
        if (automaticCannonId != null) tag.putUUID("AutomaticCannon", automaticCannonId);
        tag.putBoolean("AutomaticBreechOpenedByLoader", automaticBreechOpenedByLoader);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        rack.load(tag, registries);
        selection.load(tag);
        cycleSlot = Math.clamp(tag.getInt("CycleSlot"), 0, MAX_LOADED);
        playUntilTick = tag.getLong("PlayUntilTick");
        wasPowered = tag.getBoolean("WasPowered");
        powerStateInitialized = tag.getBoolean("PowerStateInitialized");
        consumePending = tag.getBoolean("ConsumePending");
        cannonMountBinding = BindingRef.load(tag, "CannonMountBinding");
        automaticOpenPending = tag.getBoolean("AutomaticOpenPending");
        automaticOpenAtTick = tag.getLong("AutomaticOpenAtTick");
        automaticLoadPending = tag.getBoolean("AutomaticLoadPending");
        automaticLoadAtTick = tag.getLong("AutomaticLoadAtTick");
        automaticClosePending = tag.getBoolean("AutomaticClosePending");
        automaticCloseAtTick = tag.getLong("AutomaticCloseAtTick");
        automaticCannonId = tag.hasUUID("AutomaticCannon") ? tag.getUUID("AutomaticCannon") : null;
        automaticBreechOpenedByLoader = tag.getBoolean("AutomaticBreechOpenedByLoader");
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) { return saveWithoutMetadata(registries); }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() { return ClientboundBlockEntityDataPacket.create(this); }

    @Override
    public void onDataPacket(Connection net, ClientboundBlockEntityDataPacket packet, HolderLookup.Provider registries) {
        long previous = playUntilTick;
        super.onDataPacket(net, packet, registries);
        if (playUntilTick > previous) {
            animating = false;
            playCycleSound(true);
        }
    }

    public void acceptAnimationSync(long untilTick, byte[] types, int syncedCycleSlot) {
        if (level == null || !level.isClientSide || untilTick <= level.getGameTime()
                || untilTick < playUntilTick || types.length != MAX_LOADED) return;
        if (untilTick == playUntilTick) {
            playCycleSound(true);
            return;
        }
        rack.loadVisuals(types, 0, syncedCycleSlot - 1);
        cycleSlot = Math.clamp(syncedCycleSlot, 0, MAX_LOADED);
        playUntilTick = untilTick;
        animating = false;
        playCycleSound(true);
    }

    private void playCycleSound(boolean fromSync) {
        if (level != null && level.isClientSide
                && cycleSound.start(level.getGameTime(), playUntilTick, ANIM_TICKS, fromSync)) {
            Type10LoaderClientSound.play(this);
        }
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<Type10LoaderBlockEntity>(this, "loader", 0, this::predicate) {
            @Override protected double adjustTick(double tick) {
                double local = super.adjustTick(tick);
                return getAnimationState() == State.RUNNING && isAnimationPlaying() ? animationElapsed : local;
            }
        }.setSoundKeyframeHandler(event -> playCycleSound(false)));
    }

    private <E extends GeoBlockEntity> PlayState predicate(AnimationState<E> event) {
        if (isAnimationPlaying()) {
            if (!animating) {
                event.getController().forceAnimationReset();
                animating = true;
            }
            event.getController().setAnimation(RawAnimation.begin().thenPlay(animationName(cycleSlot)));
            return PlayState.CONTINUE;
        }
        animating = false;
        return PlayState.STOP;
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() { return cache; }
}

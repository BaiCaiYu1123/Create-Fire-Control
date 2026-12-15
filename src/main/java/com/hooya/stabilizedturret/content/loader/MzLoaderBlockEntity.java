package com.hooya.stabilizedturret.content.loader;

import com.hooya.stabilizedturret.client.MzLoaderClientSound;
import com.hooya.stabilizedturret.content.controller.BindingRef;
import com.hooya.stabilizedturret.network.MzLoaderAnimationPayload;
import com.hooya.stabilizedturret.registry.ModBlockEntities;
import com.hooya.stabilizedturret.registry.ModBlocks;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import net.neoforged.neoforge.network.PacketDistributor;
import software.bernie.geckolib.animatable.GeoBlockEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

import java.util.UUID;

public class MzLoaderBlockEntity extends BlockEntity
        implements GeoBlockEntity, BlockEntitySubLevelActor, CannonAutoLoader {
    public static final String CONTROLLER = "loader";
    public static final String ANIM_LOAD = "MZ2";
    public static final int MAX_LOADED = MzRack.SIZE;
    /** MZ2 is 7.08s long -> 142 ticks. */
    public static final int ANIM_TICKS = 142;
    /** The cartridge reaches the breech at 4.39s, rounded to the nearest game tick. */
    public static final int INSERT_TICKS = 88;
    /** Open the breech two seconds after the loader animation starts. */
    public static final int OPEN_BREECH_TICKS = 40;
    /** Close the breech six seconds after the loader animation starts. */
    public static final int CLOSE_BREECH_TICKS = 120;
    private static final byte SPENT_CASE_VISUAL = -1;

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    private boolean wasPowered;
    /** True after the initial live redstone state has been sampled on the server. */
    private boolean powerStateInitialized;
    private final MzRack rack = new MzRack();
    private final LoaderSelection selection = new LoaderSelection(this, rack, this::sync);
    /** Slots in the updated model whose casing stays at its animation end position. */
    private int spentCaseSlots;
    /** Prevents projectile, block-event and explosion callbacks from detonating the same rack twice. */
    private boolean detonating;
    /** Game tick until which the loading animation is busy; redstone is ignored before this. */
    private long playUntilTick;
    /** Server-only: a round is being loaded and must be consumed when the animation finishes. */
    private boolean consumePending;
    /** Persisted reference to the CBC/CBC Neo Warfare mount controlled by this loader. */
    private @Nullable BindingRef cannonMountBinding;
    /** Server-only automatic cycle state, kept separately from the legacy redstone animation. */
    private boolean automaticOpenPending;
    private long automaticOpenAtTick;
    private boolean automaticLoadPending;
    private long automaticLoadAtTick;
    private boolean automaticClosePending;
    private long automaticCloseAtTick;
    private @Nullable UUID automaticCannonId;
    /** True only when this cycle changed a closed breech to open. */
    private boolean automaticBreechOpenedByLoader;
    /** Client-only: whether the animation is currently being driven by the predicate. */
    private boolean animating;
    private float animationElapsed;
    private final LoaderCycleSound cycleSound = new LoaderCycleSound();
    /** Client-only: name of the per-rack animation variant currently playing. */
    private String currentAnimName = ANIM_LOAD;
    /** Server-only: prevents an overdue saved cycle from executing all keyframes in one tick. */
    private long automaticPhaseProcessedTick = Long.MIN_VALUE;
    public MzLoaderBlockEntity(BlockPos pos, BlockState state) {
        super(typeFor(state), pos, state);
    }

    static BlockEntityType<MzLoaderBlockEntity> typeFor(BlockState state) {
        return state.is(ModBlocks.MZ_LOADER_NEW.get())
                ? ModBlockEntities.MZ_LOADER_NEW.get() : ModBlockEntities.MZ_LOADER.get();
    }

    @Override
    public void setLevel(Level level) {
        super.setLevel(level);
        if (!level.isClientSide) MzLoaderAutomation.track(this);
    }

    @Override public LoaderSelection selection() { return selection; }

    public int getSlots() {
        return rack.slots();
    }

    public int getSlotCount() {
        return Integer.bitCount(rack.slots());
    }

    @Override
    public int getReserveCount(MzAmmo type) {
        int remaining = rack.count(type);
        // The visual rack keeps the inserted round until the automatic animation ends.
        boolean transferAwaitingAnimationEnd = consumePending && !automaticLoadPending
                && automaticLoadAtTick == playUntilTick - ANIM_TICKS + INSERT_TICKS;
        if (transferAwaitingAnimationEnd && rack.active() >= 0 && rack.type(rack.active()) == type) {
            return remaining - 1;
        }
        return remaining;
    }

    @Override
    public ItemStack getNextCartridge() {
        return rack.nextStack();
    }

    @Override
    public boolean beginDetonation() {
        if (detonating || rack.slots() == 0) return false;
        detonating = true;
        return true;
    }

    @Override
    public void cancelDetonation() {
        detonating = false;
    }

    public @Nullable BindingRef getCannonMountBinding() {
        return cannonMountBinding;
    }

    public void bindCannonMount(BindingRef binding) {
        cannonMountBinding = binding;
        sync();
    }

    /** Starts the authoritative animation/cooldown after a successful cannon shot. */
    public boolean startAutomaticCycle(UUID cannonId) {
        return startAutomaticCycle(cannonId, OPEN_BREECH_TICKS);
    }

    /** Starts one non-overlapping automatic cycle with the requested breech-opening delay. */
    public boolean startAutomaticCycle(UUID cannonId, int openDelayTicks) {
        if (level == null || level.isClientSide || cannonId == null
                || isBusy() || rack.slots() == 0 || rack.active() >= 0
                || automaticOpenPending || automaticLoadPending
                || automaticClosePending || automaticCannonId != null) {
            return false;
        }
        selection.pollAdvanced();
        rack.start();
        long now = level.getGameTime();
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

    @Override
    public ResourceLocation requiredBreechId() {
        return ResourceLocation.fromNamespaceAndPath("create_fire_control", "mz_cannon_breech");
    }

    public boolean insertRound() {
        return insertRound(LoaderAmmunition.standardCartridge());
    }

    public boolean insertRound(ItemStack cartridge) {
        MzAmmo type = MzAmmo.of(cartridge);
        if (type == null || isBusy() || !rack.insert(type, cartridge)) return false;
        spentCaseSlots &= ~rack.slots();
        selection.discover(type);
        sync();
        return true;
    }

    public void consumeRound() {
        if (rack.slots() == 0) return;
        if (rack.active() < 0) rack.start();
        finishConsumedRound();
        sync();
    }

    private void finishConsumedRound() {
        if (getBlockState().is(ModBlocks.MZ_LOADER_NEW.get())) {
            spentCaseSlots |= 1 << rack.active();
        }
        rack.finish(true);
    }

    public int getSpentCaseSlots() { return spentCaseSlots; }

    public int getWheelIndex() { return rack.wheel(); }
    public int activeSlot() { return rack.active(); }
    public @Nullable MzAmmo ammoAt(int slot) { return rack.type(slot); }
    public int count(MzAmmo type) { return rack.count(type); }

    /** Sample once before GeckoLib processes this frame, even when tracking starts mid-cycle. */
    public void sampleAnimationTime(float partialTick) {
        animationElapsed = !isBusy() ? ANIM_TICKS :
                Math.max(0, level.getGameTime() - (playUntilTick - ANIM_TICKS) + partialTick);
    }

    public float getWheelSwingDegrees() {
        return MzRack.swing(rack.wheel(), rack.active(), animationElapsed);
    }

    private void sync() {
        setChanged();
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
            // Sable plots use their own tracking-player set. Vanilla chunk tracking does not
            // reliably forward block-entity update packets for a moving/nested plot.
            SubLevel containing = Sable.HELPER.getContaining(this);
            if (containing instanceof ServerSubLevel subLevel) {
                ClientboundBlockEntityDataPacket packet = getUpdatePacket();
                for (UUID playerId : subLevel.getTrackingPlayers()) {
                    if (subLevel.getLevel().getPlayerByUUID(playerId) instanceof ServerPlayer player) {
                        player.connection.send(packet);
                    }
                }
            }
        }
    }

    /**
     * Sable plot chunks live outside the normal client view range, so their vanilla block-entity
     * packets can be discarded during rapid tracking changes. Send the small animation timeline
     * through the mod channel as well; authoritative loading still remains entirely server-side.
     */
    private void syncAnimationStart() {
        if (!(level instanceof ServerLevel serverLevel)) return;
        SubLevel containing = Sable.HELPER.getContaining(this);
        UUID subLevelId = containing == null ? null : containing.getUniqueId();
        byte[] visuals = rack.visualTypes();
        // Positive values are live ammo. Older clients already read negative values as empty.
        for (int slot = 0; slot < visuals.length; slot++) {
            if ((spentCaseSlots & (1 << slot)) != 0) visuals[slot] = SPENT_CASE_VISUAL;
        }
        MzLoaderAnimationPayload payload = new MzLoaderAnimationPayload(
                worldPosition, subLevelId, playUntilTick, visuals, rack.wheel(), rack.active(), consumePending);
        if (containing instanceof ServerSubLevel subLevel) {
            for (UUID playerId : subLevel.getTrackingPlayers()) {
                if (subLevel.getLevel().getPlayerByUUID(playerId) instanceof ServerPlayer player) {
                    sendAnimationIfSupported(player, payload);
                }
            }
        } else {
            for (ServerPlayer player : serverLevel.getChunkSource().chunkMap
                    .getPlayers(new ChunkPos(worldPosition), false)) {
                sendAnimationIfSupported(player, payload);
            }
        }
    }

    private static void sendAnimationIfSupported(
            ServerPlayer player, MzLoaderAnimationPayload payload
    ) {
        if (player.connection.hasChannel(MzLoaderAnimationPayload.TYPE)) {
            PacketDistributor.sendToPlayer(player, payload);
        }
    }

    public boolean isBusy() {
        return level != null && level.getGameTime() < playUntilTick;
    }

    /** Server tick: start the loading animation on a redstone rising edge (only when idle). */
    public static void serverTick(Level level, BlockPos pos, BlockState state, MzLoaderBlockEntity be) {
        if (level.isClientSide || Sable.HELPER.getContaining(be) != null) return;
        be.serverTick();
    }

    @Override
    public void sable$tick(ServerSubLevel subLevel) {
        if (!subLevel.getLevel().isClientSide) serverTick();
    }

    private void serverTick() {
        if (level == null) return;
        BlockPos pos = worldPosition;
        selection.tick();
        long now = level.getGameTime();
        MzLoaderAutomation.track(this);
        if (cannonMountBinding != null
                && level.hasChunkAt(cannonMountBinding.pos())
                && !cannonMountBinding.isSameTarget(level)) {
            closeOwnedAutomaticBreech(automaticCannonId);
            cannonMountBinding = null;
            automaticOpenPending = false;
            automaticLoadPending = false;
            automaticClosePending = false;
            automaticCannonId = null;
            sync();
        }
        // Finish an expired inventory animation before an empty breech is allowed
        // to claim the next automatic cycle.
        if (consumePending && now >= playUntilTick) {
            consumePending = false;
            consumeRound();
        }
        if (!consumePending && !automaticLoadPending && rack.active() >= 0 && now >= playUntilTick) {
            rack.finish(false);
            sync();
        }
        if (automaticOpenPending && now >= automaticOpenAtTick) {
            if (automaticCannonId != null) {
                boolean available = MzLoaderAutomation.isCannonAvailable(
                        this, automaticCannonId);
                if (available) {
                    automaticOpenPending = false;
                    automaticBreechOpenedByLoader = MzLoaderAutomation.openBreechIfClosed(
                            this, automaticCannonId);
                }
            } else {
                automaticOpenPending = false;
            }
            setChanged();
            if (!automaticOpenPending && now >= automaticLoadAtTick) {
                automaticPhaseProcessedTick = now;
            }
        }
        if (automaticLoadPending && now >= automaticLoadAtTick
                && !automaticOpenPending && automaticPhaseProcessedTick != now) {
            UUID cannonId = automaticCannonId;
            boolean available = cannonId != null
                    && MzLoaderAutomation.isCannonAvailable(this, cannonId);
            if (!available) {
                // A mount entity can be published a few ticks after this block entity
                // on a chunk/world reload. Keep both the cartridge and breech ownership
                // pending until the exact same cannon can be resolved again.
                automaticPhaseProcessedTick = now;
            } else if (MzLoaderAutomation.insertCartridge(this, cannonId)) {
                automaticLoadPending = false;
                automaticClosePending = true;
                // Keep the animation's rack index untouched while MZ2 is still
                // playing. Inventory/wheel advancement happens at its natural end.
                consumePending = true;
                sync();
            } else {
                automaticLoadPending = false;
                automaticClosePending = automaticBreechOpenedByLoader;
                automaticCloseAtTick = now;
                if (!automaticClosePending) automaticCannonId = null;
                sync();
            }
            if (available) automaticPhaseProcessedTick = now;
        }
        if (automaticClosePending && now >= automaticCloseAtTick
                && automaticPhaseProcessedTick != now) {
            UUID cannonId = automaticCannonId;
            if (closeOwnedAutomaticBreech(cannonId)) {
                automaticClosePending = false;
                automaticCannonId = null;
                sync();
            }
            automaticPhaseProcessedTick = now;
        }
        // Recover/finish an existing persisted cycle before inspecting an empty
        // chamber for a new one. This ordering preserves breech ownership across
        // unloads even when every saved keyframe is already overdue.
        MzLoaderAutomation.tickBoundLoader(this);
        boolean powered = level.hasNeighborSignal(pos);
        boolean powerStateChanged = !powerStateInitialized || powered != wasPowered;
        if (powerStateInitialized && powered && !wasPowered) {
            // No rounds left in the rack -> the loading animation cannot be started.
            if (now >= playUntilTick && getSlotCount() > 0 && rack.active() < 0 && automaticCannonId == null) {
                rack.start();
                playUntilTick = now + ANIM_TICKS;
                consumePending = true;
                sync();
                syncAnimationStart();
            }
        }
        wasPowered = powered;
        powerStateInitialized = true;
        if (powerStateChanged) setChanged();
    }

    private boolean closeOwnedAutomaticBreech(@Nullable UUID cannonId) {
        if (automaticBreechOpenedByLoader && cannonId != null) {
            if (!MzLoaderAutomation.closeBreechIfOpen(this, cannonId)) return false;
        }
        automaticBreechOpenedByLoader = false;
        return true;
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        rack.save(tag, registries);
        if (spentCaseSlots != 0) tag.putInt("MzSpentCaseSlots", spentCaseSlots);
        selection.save(tag);
        tag.putLong("PlayUntilTick", playUntilTick);
        tag.putBoolean("WasPowered", wasPowered);
        tag.putBoolean("PowerStateInitialized", powerStateInitialized);
        tag.putBoolean("ConsumePending", consumePending);
        if (cannonMountBinding != null) {
            tag.put("CannonMountBinding", cannonMountBinding.save());
        }
        tag.putBoolean("AutomaticOpenPending", automaticOpenPending);
        tag.putLong("AutomaticOpenAtTick", automaticOpenAtTick);
        tag.putBoolean("AutomaticLoadPending", automaticLoadPending);
        tag.putLong("AutomaticLoadAtTick", automaticLoadAtTick);
        tag.putBoolean("AutomaticClosePending", automaticClosePending);
        tag.putLong("AutomaticCloseAtTick", automaticCloseAtTick);
        if (automaticCannonId != null) {
            tag.putUUID("AutomaticCannon", automaticCannonId);
        }
        tag.putBoolean("AutomaticBreechOpenedByLoader", automaticBreechOpenedByLoader);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        rack.load(tag, registries);
        spentCaseSlots = tag.getInt("MzSpentCaseSlots") & MzRack.MASK & ~rack.slots();
        selection.load(tag);
        playUntilTick = readPlayUntilTick(tag);
        wasPowered = tag.getBoolean("WasPowered");
        powerStateInitialized = tag.getBoolean("PowerStateInitialized")
                || tag.contains("WasPowered");
        consumePending = tag.getBoolean("ConsumePending");
        cannonMountBinding = BindingRef.load(tag, "CannonMountBinding");
        automaticOpenPending = tag.getBoolean("AutomaticOpenPending");
        automaticOpenAtTick = tag.getLong("AutomaticOpenAtTick");
        automaticLoadPending = tag.getBoolean("AutomaticLoadPending");
        automaticLoadAtTick = tag.getLong("AutomaticLoadAtTick");
        automaticClosePending = tag.getBoolean("AutomaticClosePending");
        automaticCloseAtTick = tag.getLong("AutomaticCloseAtTick");
        automaticCannonId = tag.hasUUID("AutomaticCannon")
                ? tag.getUUID("AutomaticCannon") : null;
        automaticBreechOpenedByLoader = tag.getBoolean("AutomaticBreechOpenedByLoader");
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        return saveWithoutMetadata(registries);
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public void onDataPacket(Connection net, ClientboundBlockEntityDataPacket pkt, HolderLookup.Provider registries) {
        long previousPlayUntilTick = playUntilTick;
        super.onDataPacket(net, pkt, registries);
        if (playUntilTick > previousPlayUntilTick) {
            animating = false;
            playCycleSound(true);
        }
    }

    /** An equal-timestamp vanilla update may already carry a newer insertion state. */
    public void acceptAnimationSync(long untilTick, byte[] visuals, int origin, int target, boolean pending) {
        if (level == null || !level.isClientSide || untilTick <= level.getGameTime()
                || untilTick < playUntilTick || visuals.length != MAX_LOADED) return;
        if (untilTick == playUntilTick) {
            playCycleSound(true);
            return;
        }
        rack.loadVisuals(visuals, origin, target);
        spentCaseSlots = 0;
        for (int slot = 0; slot < visuals.length; slot++) {
            if (visuals[slot] == SPENT_CASE_VISUAL) spentCaseSlots |= 1 << slot;
        }
        consumePending = pending;
        playUntilTick = untilTick;
        animating = false;
        playCycleSound(true);
    }

    private void playCycleSound(boolean fromSync) {
        if (level != null && level.isClientSide
                && cycleSound.start(level.getGameTime(), playUntilTick, ANIM_TICKS, fromSync)) {
            MzLoaderClientSound.play(this);
        }
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<MzLoaderBlockEntity>(this, CONTROLLER, 0, this::predicate) {
            @Override protected double adjustTick(double tick) {
                double local = super.adjustTick(tick);
                // Let GeckoLib initialize the zero-length transition normally. The lift, push
                // and drum must then sample the same clock. Hold just before the 7.08s end
                // until the server advances the rack at tick 142.
                return getAnimationState() == State.RUNNING && isBusy()
                        ? Math.min(animationElapsed, 141.59) : local;
            }
        }.setSoundKeyframeHandler(event -> playCycleSound(false)));
    }

    /**
     * Drives the MZ2 animation only while the server-side cooldown is active.
     * The controller returns to the bind pose after the cycle. The updated model keeps
     * the spent casing at the position recorded when its round was consumed.
     */
    private <E extends GeoBlockEntity> PlayState predicate(AnimationState<E> event) {
        if (isBusy() && rack.active() >= 0) {
            if (!animating) {
                currentAnimName = "MZ2_" + (rack.active() + 1);
                event.getController().forceAnimationReset();
                animating = true;
            }
            event.getController().setAnimation(RawAnimation.begin().thenPlay(currentAnimName));
            return PlayState.CONTINUE;
        }
        animating = false;
        // Predict the same slot removal while waiting for the final block update.
        if (level != null && level.isClientSide && consumePending && rack.active() >= 0) {
            finishConsumedRound();
            consumePending = false;
        }
        return PlayState.STOP;
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return cache;
    }

    static long readPlayUntilTick(CompoundTag tag) {
        // getLong accepts the legacy integer tag and the current long tag.
        return tag == null ? 0L : tag.getLong("PlayUntilTick");
    }
}

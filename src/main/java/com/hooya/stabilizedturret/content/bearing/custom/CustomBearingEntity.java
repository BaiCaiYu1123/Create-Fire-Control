package com.hooya.stabilizedturret.content.bearing.custom;

import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.SubLevelAssemblyHelper.AssemblyTransform;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaterniond;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.vec;
import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.vector;

/** A persistent face attachment that leaves the cell's block and block entity slots free. */
public final class CustomBearingEntity extends Entity {
    private static final EntityDataAccessor<CompoundTag> MOUNT = compound();
    private static final EntityDataAccessor<CompoundTag> CONFIGURATION = compound();
    private static final EntityDataAccessor<CompoundTag> ASSEMBLY = compound();
    private static final EntityDataAccessor<Optional<BlockPos>> OWNER = SynchedEntityData.defineId(
            CustomBearingEntity.class, EntityDataSerializers.OPTIONAL_BLOCK_POS);
    private static final EntityDataAccessor<Float> CURRENT_ANGLE = SynchedEntityData.defineId(
            CustomBearingEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> TARGET_ANGLE = SynchedEntityData.defineId(
            CustomBearingEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> FIRE_CONTROL_BOUND = SynchedEntityData.defineId(
            CustomBearingEntity.class, EntityDataSerializers.BOOLEAN);
    public static final AABB MODEL_BOX = new AABB(-.16, -.5, -.16, .16, -.5 + 1.001 / 16, .16);
    public static final AABB EDITOR_BOX = MODEL_BOX.inflate(.025);
    private static final AABB CELL_BOX = new AABB(-.5, -.5, -.5, .5, .5, .5);
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    final CustomBearingAssembly assembly = new CustomBearingAssembly(this);
    private final CustomBearingFireControl fireControl = new CustomBearingFireControl(this);
    private CustomBearingSettings settings = CustomBearingSettings.DEFAULT;
    private CustomBearingController controller;
    private BlockPos indexedCell;
    @Nullable private CustomBearingConnections.Link indexedConnection;
    private boolean indexed;
    private boolean reportedAssemblyError;

    public CustomBearingEntity(EntityType<?> type, Level level) {
        super(type, level);
        noPhysics = true;
        setNoGravity(true);
    }

    private static EntityDataAccessor<CompoundTag> compound() {
        return SynchedEntityData.defineId(CustomBearingEntity.class, EntityDataSerializers.COMPOUND_TAG);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(MOUNT, new CompoundTag()).define(CONFIGURATION, new CompoundTag())
                .define(ASSEMBLY, new CompoundTag()).define(OWNER, Optional.empty())
                .define(CURRENT_ANGLE, 0f).define(TARGET_ANGLE, 0f).define(FIRE_CONTROL_BOUND, false);
    }

    void mount(BlockPos cell, Direction face) {
        var tag = new CompoundTag();
        tag.putLong("Cell", cell.asLong());
        tag.putByte("Face", (byte) face.get3DDataValue());
        SubLevel supportBody = Sable.HELPER.getContaining(level(), cell.relative(face.getOpposite()));
        if (supportBody != null) tag.putUUID("Parent", supportBody.getUniqueId());
        entityData.set(MOUNT, tag);
        restoreStorageAnchor();
    }

    void moveMount(AssemblyTransform transform, BlockPos previousSupport) {
        BlockPos newSupport = transform.apply(previousSupport);
        Direction newFace = transform.getRotation().rotate(facing());
        BlockPos newCell = newSupport.relative(newFace);
        if (newCell.equals(cell()) && newFace == facing()) return;
        BlockPos newRoot = assembled() ? transform.apply(assemblyRoot()) : null;
        var moved = dynamic();
        if (transform.getRotation() != Rotation.NONE) {
            // Sable rotates block states on reattachment. Preserve the editor vectors in that same frame.
            Vec3 offset = rotateForMove(settings.offset(), transform.getRotation());
            Vec3 pivot = rotateForMove(settings.pivotOffset(), transform.getRotation());
            Direction east = transform.getRotation().rotate(Direction.EAST);
            var frame = new Quaterniond().rotationY(Math.atan2(-east.getStepZ(), east.getStepX()));
            var rest = settings.restRotation().premul(frame).mul(new Quaterniond(frame).conjugate());
            var axis = settings.axisRotation(facing()).premul(frame);
            setSettings(settings.withPosition(offset, pivot).withRestAngles(CustomBearingSettings.eulerAngles(rest))
                    .withAxisRotation(newFace, axis));
        }
        mount(newCell, newFace);
        if (newRoot != null) {
            setAssembly(assemblyId(), newRoot, moved == null ? 0 : moved.getId());
            if (moved != null) moved.moveOrigin(newCell, newRoot);
            assembly.mountMoved();
        }
    }

    private static Vec3 rotateForMove(Vec3 vec, Rotation rotation) {
        Direction east = rotation.rotate(Direction.EAST);
        Direction south = rotation.rotate(Direction.SOUTH);
        return Vec3.atLowerCornerOf(east.getNormal()).scale(vec.x).add(0, vec.y, 0)
                .add(Vec3.atLowerCornerOf(south.getNormal()).scale(vec.z));
    }

    public BlockPos cell() { return BlockPos.of(entityData.get(MOUNT).getLong("Cell")); }
    public Direction facing() {
        var tag = entityData.get(MOUNT);
        return tag.contains("Face") ? Direction.from3DDataValue(tag.getByte("Face")) : Direction.UP;
    }
    public BlockPos support() { return cell().relative(facing().getOpposite()); }
    public boolean hasParent() { return entityData.get(MOUNT).hasUUID("Parent"); }
    public @Nullable UUID parentId() {
        return hasParent() ? entityData.get(MOUNT).getUUID("Parent") : null;
    }
    @Nullable public SubLevel parent() { return body(entityData.get(MOUNT), "Parent"); }

    @Nullable private SubLevel body(CompoundTag tag, String key) {
        if (!tag.hasUUID(key)) return null;
        var container = SubLevelContainer.getContainer(level());
        var body = container == null ? null : container.getSubLevel(tag.getUUID(key));
        return body == null || body.isRemoved() ? null : body;
    }

    public CustomBearingSettings settings() { return settings; }
    public int revision() { return entityData.get(CONFIGURATION).getInt("Revision"); }
    public CustomBearingFireControl fireControl() { return fireControl; }
    public boolean isFireControlBound() { return entityData.get(FIRE_CONTROL_BOUND); }
    void setFireControlBound(boolean bound) {
        if (isFireControlBound() == bound) return;
        entityData.set(FIRE_CONTROL_BOUND, bound);
        refreshRevision();
    }

    void setSettings(CustomBearingSettings next) {
        if (isFireControlBound()) next = next.withMode(CustomBearingSettings.Mode.PHYSICAL);
        if (settings.equals(next)) return;
        var tag = next.save();
        tag.putInt("Revision", revision() + 1);
        entityData.set(CONFIGURATION, tag);
    }

    void refreshRevision() {
        var tag = entityData.get(CONFIGURATION).copy();
        tag.putInt("Revision", revision() + 1);
        entityData.set(CONFIGURATION, tag);
    }

    public boolean assembled() { return entityData.get(ASSEMBLY).hasUUID("Id"); }
    @Nullable UUID assemblyId() { return assembled() ? entityData.get(ASSEMBLY).getUUID("Id") : null; }
    public BlockPos assemblyRoot() { return BlockPos.of(entityData.get(ASSEMBLY).getLong("Root")); }
    @Nullable ChunkPos physicalPlot() {
        var tag = entityData.get(ASSEMBLY);
        return tag.contains("Plot") ? new ChunkPos(tag.getLong("Plot")) : null;
    }
    public BlockPos physicalRoot(SubLevel child) {
        var tag = entityData.get(ASSEMBLY);
        return tag.contains("ChildRoot") ? BlockPos.of(tag.getLong("ChildRoot")) : child.getPlot().getCenterBlock();
    }
    float currentAngle() { return entityData.get(CURRENT_ANGLE); }
    float syncedTargetAngle() { return entityData.get(TARGET_ANGLE); }
    void setCurrentAngle(double value) { entityData.set(CURRENT_ANGLE, (float) value); }
    void setTargetAngle(double value) { entityData.set(TARGET_ANGLE, (float) value); }
    Optional<BlockPos> ownerOffset() { return entityData.get(OWNER); }
    void setOwnerOffset(@Nullable BlockPos offset) { entityData.set(OWNER, Optional.ofNullable(offset)); }

    void setAssembly(UUID id, BlockPos root, int networkId) {
        var tag = id.equals(assemblyId()) ? entityData.get(ASSEMBLY).copy() : new CompoundTag();
        tag.putUUID("Id", id);
        tag.putLong("Root", root.asLong());
        tag.putInt("NetworkId", networkId);
        entityData.set(ASSEMBLY, tag);
    }

    void rememberPhysicalPlot(ChunkPos pos) {
        if (pos.equals(physicalPlot())) return;
        var tag = entityData.get(ASSEMBLY).copy();
        tag.putLong("Plot", pos.toLong());
        entityData.set(ASSEMBLY, tag);
    }

    void restorePhysicalAssembly(SubLevel child, BlockPos root, BlockPos childRoot) {
        setAssembly(child.getUniqueId(), root, 0);
        var tag = entityData.get(ASSEMBLY).copy();
        tag.putLong("Plot", child.getPlot().plotPos.toLong());
        tag.putLong("ChildRoot", childRoot.asLong());
        entityData.set(ASSEMBLY, tag);
    }

    void setDynamicNetworkId(int id) {
        if (entityData.get(ASSEMBLY).getInt("NetworkId") != id) setAssembly(assemblyId(), assemblyRoot(), id);
    }

    void clearAssembly() {
        if (!assembled()) return;
        fireControl.clearControl();
        assembly.reset();
        entityData.set(ASSEMBLY, new CompoundTag());
        setCurrentAngle(0);
        setTargetAngle(0);
        if (controller != null) controller.resetAssemblyControl();
        refreshRevision();
    }

    @Nullable public CustomBearingContraption dynamic() {
        UUID id = assemblyId();
        if (id == null || settings.mode() != CustomBearingSettings.Mode.DYNAMIC) return null;
        Entity found = level() instanceof ServerLevel server ? server.getEntity(id)
                : level().getEntity(entityData.get(ASSEMBLY).getInt("NetworkId"));
        return found instanceof CustomBearingContraption moved && !moved.isRemoved() && id.equals(moved.getUUID()) ? moved : null;
    }

    @Nullable public SubLevel physical() {
        return settings.mode() == CustomBearingSettings.Mode.PHYSICAL ? body(entityData.get(ASSEMBLY), "Id") : null;
    }

    public double renderAngle(float tick) {
        var moved = dynamic();
        return moved == null ? currentAngle() : moved.getAngle(tick);
    }

    CustomBearingController controller() {
        if (controller == null) {
            controller = CustomBearings.createController(cell(), CustomBearings.BLOCK.get().defaultBlockState()
                    .setValue(CustomBearingBlock.FACING, facing()));
            controller.setLevel(level());
            controller.bearing = this;
        }
        return controller;
    }

    void setIndexed(boolean enable) {
        if (indexed == enable) return;
        indexed = enable;
        refreshIndex();
        refreshConnection();
    }

    private void refreshIndex() {
        BlockPos next = indexed && entityData.get(MOUNT).contains("Cell") ? cell() : null;
        if (Objects.equals(indexedCell, next)) return;
        CustomBearings.index(this, indexedCell, next);
        indexedCell = next;
    }

    private void refreshConnection() {
        var parent = indexed && settings.mode() == CustomBearingSettings.Mode.PHYSICAL ? parentId() : null;
        var child = parent == null ? null : assemblyId();
        var next = child != null && !child.equals(parent)
                ? new CustomBearingConnections.Link(getUUID(), parent, child) : null;
        if (Objects.equals(indexedConnection, next)) return;
        CustomBearingConnections.replace(level(), indexedConnection, next);
        indexedConnection = next;
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (key == CONFIGURATION) settings = CustomBearingSettings.load(entityData.get(CONFIGURATION));
        if (key == MOUNT) {
            if (controller != null) controller.setRemoved();
            controller = null;
            refreshIndex();
        }
        if (key == MOUNT || key == CONFIGURATION || key == ASSEMBLY) refreshConnection();
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        entityData.set(MOUNT, tag.getCompound("Mount"));
        entityData.set(CONFIGURATION, tag.getCompound("Configuration"));
        entityData.set(ASSEMBLY, tag.getCompound("Assembly"));
        if (tag.contains("Owner")) setOwnerOffset(BlockPos.of(tag.getLong("Owner")));
        fireControl.loadOwners(tag);
        setCurrentAngle(tag.getFloat("CurrentAngle"));
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.put("Mount", entityData.get(MOUNT).copy());
        tag.put("Configuration", entityData.get(CONFIGURATION).copy());
        var state = entityData.get(ASSEMBLY).copy();
        state.remove("NetworkId");
        tag.put("Assembly", state);
        ownerOffset().ifPresent(offset -> tag.putLong("Owner", offset.asLong()));
        var owners = fireControl.saveOwners();
        if (!owners.isEmpty()) tag.put("FireControlOwners", owners);
        tag.putFloat("CurrentAngle", currentAngle());
    }

    @Override
    public void tick() {
        super.tick();
        if (!entityData.get(MOUNT).contains("Cell")) return;
        restoreStorageAnchor();
        if (!(level() instanceof ServerLevel level) || (hasParent() && parent() == null)) return;
        try {
            fireControl.verifyOwners(level);
            assembly.reconcilePhysical(level);
            if (ownerOffset().isPresent()) controller().maintainOwner();
            assembly.tick(level);
            reportedAssemblyError = false;
        } catch (RuntimeException failure) {
            if (!reportedAssemblyError) LOGGER.error("Could not update custom bearing at {}", cell(), failure);
            reportedAssemblyError = true;
        }
    }

    void restoreStorageAnchor() {
        if (!entityData.get(MOUNT).contains("Cell")) return;
        var center = cell().getCenter();
        boolean plotMounted = hasParent();
        // Put the entity just inside the support's chunk, including when the bearing cell is across a chunk edge.
        var anchor = plotMounted ? center.relative(facing().getOpposite(), .51) : center;
        if (anchor.equals(position())) return;
        if (plotMounted) {
            var body = parent();
            if (body == null || Sable.HELPER.getContaining(level(), support()) != body) return;
        }
        setPos(anchor.x, anchor.y, anchor.z);
        setOldPosAndRot();
    }

    @Override public boolean isPushable() { return false; }
    @Override public void move(MoverType type, Vec3 distance) {}
    @Override public ItemStack getPickResult() { return new ItemStack(CustomBearings.ITEM.get()); }

    @Nullable private Pose3dc pose(float tick) {
        SubLevel parent = parent();
        return parent instanceof ClientSubLevel client ? client.renderPose(tick) : parent == null ? null : parent.logicalPose();
    }

    public Vec3 worldCenter(float tick) {
        Vec3 point = Vec3.atCenterOf(cell());
        var pose = pose(tick);
        return pose == null ? point : vec(pose.transformPosition(vector(point)));
    }

    public Quaterniond worldRotation(float tick) {
        Quaterniond rotation = CustomBearingSettings.mountingRotation(facing());
        var pose = pose(tick);
        return pose == null ? rotation : rotation.premul(pose.orientation());
    }

    @Nullable
    public Vec3 clip(Vec3 start, Vec3 end, float tick, double tolerance) {
        return clipBox(start, end, tick, MODEL_BOX.inflate(tolerance));
    }

    @Nullable
    public Vec3 clipEditorBox(Vec3 start, Vec3 end, float tick) {
        return clipBox(start, end, tick, EDITOR_BOX);
    }

    @Nullable
    public Vec3 clipBindingFrame(Vec3 start, Vec3 end, @Nullable HitResult obstruction, float tick) {
        Vec3 hit = clipEditorBox(start, end, tick);
        if (hit == null) return null;
        // Moving entities and Sable plot collisions cannot decide a binding click.
        if (obstruction instanceof BlockHitResult block && block.getType() == HitResult.Type.BLOCK
                && !block.getBlockPos().equals(cell()) && Sable.HELPER.getContaining(level(), block.getBlockPos()) == null
                && obstructsPick(block, start, hit, tick, true)) return null;
        return hit;
    }

    @Nullable
    public Vec3 clipCell(Vec3 start, Vec3 end, float tick) {
        return clipBox(start, end, tick, CELL_BOX);
    }

    @Nullable
    private Vec3 clipBox(Vec3 start, Vec3 end, float tick, AABB box) {
        if (hasParent() && parent() == null) return null;
        Vec3 cellCenter = Vec3.atCenterOf(cell());
        var pose = pose(tick);
        Vec3 a = pose == null ? start : vec(pose.transformPositionInverse(vector(start)));
        Vec3 b = pose == null ? end : vec(pose.transformPositionInverse(vector(end)));
        Quaterniond rotation = CustomBearingSettings.mountingRotation(facing());
        Quaterniond inverse = new Quaterniond(rotation).conjugate();
        Vec3 localStart = CustomBearingSettings.rotate(a.subtract(cellCenter), inverse);
        if (box.contains(localStart)) return start;
        return box.clip(localStart, CustomBearingSettings.rotate(b.subtract(cellCenter), inverse))
                .map(point -> CustomBearingSettings.rotate(point, rotation).add(cellCenter))
                .map(point -> pose == null ? point : vec(pose.transformPosition(vector(point)))).orElse(null);
    }

    public boolean obstructsPick(HitResult hit, Vec3 start, Vec3 bodyHit, float tick, boolean editing) {
        if (hit == null || hit.getType() == HitResult.Type.MISS) return false;
        if (hit instanceof EntityHitResult entityHit && entityHit.getEntity() == this) return false;
        Vec3 location = hit.getLocation();
        if (hit instanceof BlockHitResult block) {
            // The editor frame can be inside a block sharing the bearing's cell.
            if (block.getBlockPos().equals(cell()) && (editing || !assembled())) return false;
            SubLevel body = Sable.HELPER.getContaining(level(), block.getBlockPos());
            if (body != null) {
                var projection = body instanceof ClientSubLevel client ? client.renderPose(tick) : body.logicalPose();
                location = vec(projection.transformPosition(vector(location)));
                if (body == physical() && (editing || location.distanceToSqr(worldCenter(tick)) <= .76)) return false;
            }
        }
        return start.distanceToSqr(location) + 1e-5 < start.distanceToSqr(bodyHit);
    }

    private boolean directlyAimed(Player player, boolean editing) {
        Vec3 origin = Sable.HELPER.getEyePositionInterpolated(player, 1);
        double reach = editing ? Math.min(player.blockInteractionRange(), player.entityInteractionRange())
                : player.blockInteractionRange() + .25;
        Vec3 end = origin.add(player.getViewVector(1).scale(reach));
        Vec3 hit = editing ? clipEditorBox(origin, end, 1) : clip(origin, end, 1, .05);
        return hit != null && !obstructsPick(player.pick(reach, 1, false), origin, hit, 1, editing);
    }

    @Override
    public boolean skipAttackInteraction(Entity attacker) {
        return true;
    }

    @Override public boolean hurt(DamageSource source, float amount) { return false; }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (!CustomBearings.mayEdit(player, this)) return InteractionResult.PASS;
        ItemStack stack = player.getItemInHand(hand);
        boolean tool = CustomBearings.isToolGun(stack);
        boolean removing = CustomBearings.wrenchRemovalHand(player) == hand;
        boolean editing = hand == InteractionHand.MAIN_HAND && CustomBearings.wantsEditor(player);
        if (hand == InteractionHand.MAIN_HAND && stack.isEmpty() && CustomBearings.isToolGun(player.getOffhandItem())) {
            return InteractionResult.PASS;
        }
        if (!(tool || removing || editing || stack.getItem() instanceof BlockItem)) return InteractionResult.PASS;
        if (level().isClientSide) return InteractionResult.SUCCESS;
        if (!(player instanceof ServerPlayer server)) return InteractionResult.PASS;
        if (tool) return CustomBearingBindingPayload.bind(server, this, hand);
        if (!directlyAimed(player, removing || editing)) return InteractionResult.PASS;
        if (removing) {
            var result = assembly.disassemble(server.serverLevel(), server);
            if (result == CustomBearingAssembly.Result.NONE) breakBearing(server);
            else server.displayClientMessage(CustomBearingMenu.message(result), true);
            return InteractionResult.CONSUME;
        }
        if (editing) {
            openEditor(server);
            return InteractionResult.CONSUME;
        }
        var placementPoint = cell().getCenter().relative(facing().getOpposite(), .5);
        var hit = new BlockHitResult(placementPoint, facing(), support(), false);
        return server.gameMode.useItemOn(server, server.serverLevel(), stack, hand, hit);
    }

    private void openEditor(ServerPlayer player) {
        if (!CustomBearings.mayEdit(player, this)) return;
        var session = UUID.randomUUID();
        player.openMenu(new SimpleMenuProvider((id, inventory, unused) -> new CustomBearingMenu(id, this, session),
                Component.translatable("block.create_fire_control.custom_bearing")), buffer -> {
                    buffer.writeVarInt(getId());
                    buffer.writeUUID(session);
                });
    }

    private void breakBearing(ServerPlayer player) {
        if (!player.isCreative()) {
            ServerLevel level = player.serverLevel();
            Vec3 point = worldCenter(1);
            var drop = new ItemEntity(level, point.x, point.y, point.z, new ItemStack(CustomBearings.ITEM.get()));
            drop.setDefaultPickUpDelay();
            level.addFreshEntity(drop);
        }
        controller().detach();
        discard();
    }

    @Override
    public void remove(RemovalReason reason) {
        fireControl.clearControl();
        assembly.removeHinge();
        if (controller != null) controller.setRemoved();
        setIndexed(false);
        super.remove(reason);
    }
}

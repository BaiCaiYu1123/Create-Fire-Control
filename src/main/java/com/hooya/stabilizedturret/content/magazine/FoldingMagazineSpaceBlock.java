package com.hooya.stabilizedturret.content.magazine;

import com.hooya.stabilizedturret.registry.ModBlocks;
import com.simibubi.create.content.equipment.wrench.IWrenchable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

import static com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlock.FACING;
import static com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlock.MOUNT;
import static com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.*;

/** Gives the vanilla ray and collision iterators a block in every cell swept by the hatch. */
public final class FoldingMagazineSpaceBlock extends Block implements IWrenchable {
    private static final IntegerProperty COLUMN = IntegerProperty.create("column", 0, MAX_COLUMN - MIN_COLUMN);
    private static final IntegerProperty HEIGHT = IntegerProperty.create("height", 0, MAX_HEIGHT);
    private static final BooleanProperty SHARED = BooleanProperty.create("shared");
    private static final List<BlockPos> OWNER_OFFSETS = ownerOffsets();

    public FoldingMagazineSpaceBlock(Properties properties) {
        super(properties);
        registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH).setValue(MOUNT, Direction.UP)
                .setValue(COLUMN, columnIndex(0)).setValue(HEIGHT, 0).setValue(SHARED, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, MOUNT, COLUMN, HEIGHT, SHARED);
    }

    private static List<BlockPos> ownerOffsets() {
        var offsets = new LinkedHashSet<BlockPos>();
        for (Direction mount : Direction.values()) {
            for (Direction facing : Direction.Plane.HORIZONTAL) {
                var orientation = new FoldingMagazineOrientation(mount, facing);
                for (int y = 0; y <= MAX_HEIGHT; y++) {
                    for (int x = MIN_COLUMN; x <= MAX_COLUMN; x++) {
                        if (x != 0 || y != 0) offsets.add(orientation.offset(BlockPos.ZERO, -x, -y, 0));
                    }
                }
            }
        }
        return List.copyOf(offsets);
    }

    static void refresh(Level level, BlockPos changed, FoldingMagazineOrientation orientation) {
        // Both neighbors can change variant. The old single model also left proxies one cell beyond the row.
        for (int z = -1; z <= 1; z++) {
            for (int y = 0; y <= MAX_HEIGHT; y++) {
                for (int x = MIN_COLUMN; x <= MAX_COLUMN; x++) {
                    BlockPos pos = orientation.offset(changed, x, y, z);
                    if (pos.equals(changed) || level.isOutsideBuildHeight(pos)
                            || !level.getWorldBorder().isWithinBounds(pos) || !level.hasChunkAt(pos)) continue;
                    BlockState existing = level.getBlockState(pos);
                    if (!existing.isAir() && !(existing.getBlock() instanceof FoldingMagazineSpaceBlock)) continue;
                    BlockState candidate = proxy(orientation, x, y);
                    BlockState replacement = reconcile(level, pos, existing, candidate);
                    if (replacement != existing) level.setBlock(pos, replacement, UPDATE_CLIENTS);
                }
            }
        }
    }

    private static BlockState reconcile(Level level, BlockPos pos, BlockState existing, BlockState candidate) {
        BlockPos incoming = directOwner(level, pos, candidate);
        if (existing.isAir()) return incoming == null ? existing : candidate;
        BlockPos previous = existing.getValue(SHARED) ? null : directOwner(level, pos, existing);
        if (previous != null) {
            return incoming != null && !incoming.equals(previous) ? existing.setValue(SHARED, true) : existing;
        }
        var owners = findOwners(level, pos);
        if (owners.isEmpty()) return Blocks.AIR.defaultBlockState();
        if (owners.size() > 1) return existing.setValue(SHARED, true);
        BlockPos owner = owners.getFirst();
        var orientation = FoldingMagazineOrientation.of(FoldingMagazineBlock.shapeState(level, owner));
        BlockPos cell = orientation.localCell(owner, pos);
        return proxy(orientation, cell.getX(), cell.getY());
    }

    private static BlockState proxy(FoldingMagazineOrientation orientation, int x, int y) {
        return ModBlocks.FOLDING_MAGAZINE_SPACE.get().defaultBlockState().setValue(FACING, orientation.facing())
                .setValue(MOUNT, orientation.mount()).setValue(COLUMN, columnIndex(x)).setValue(HEIGHT, y);
    }

    private static int columnIndex(int x) {
        // Keep the four existing serialized indices when adding the two extra sweep columns.
        return x == MIN_COLUMN ? 4 : x == MAX_COLUMN ? 5 : x + 2;
    }

    private static BlockPos directOwner(BlockGetter level, BlockPos pos, BlockState proxy) {
        var orientation = FoldingMagazineOrientation.of(proxy);
        int index = proxy.getValue(COLUMN), y = proxy.getValue(HEIGHT);
        int x = index == 4 ? MIN_COLUMN : index == 5 ? MAX_COLUMN : index - 2;
        BlockPos owner = orientation.offset(pos, -x, -y, 0);
        return FoldingMagazineBlock.connects(FoldingMagazineBlock.shapeState(level, owner), orientation)
                && covers(level, owner, orientation, x, y) ? owner : null;
    }

    private static List<BlockPos> owners(BlockGetter level, BlockPos pos, BlockState state) {
        if (state.getValue(SHARED)) return findOwners(level, pos);
        BlockPos owner = directOwner(level, pos, state);
        return owner == null ? List.of() : List.of(owner);
    }

    private static List<BlockPos> findOwners(BlockGetter level, BlockPos pos) {
        var owners = new ArrayList<BlockPos>();
        for (BlockPos offset : OWNER_OFFSETS) {
            BlockPos owner = pos.offset(offset);
            BlockState state = FoldingMagazineBlock.shapeState(level, owner);
            if (!(state.getBlock() instanceof FoldingMagazineBlock)) continue;
            var orientation = FoldingMagazineOrientation.of(state);
            BlockPos cell = orientation.localCell(owner, pos);
            if (cell.getZ() == 0 && covers(level, owner, orientation, cell.getX(), cell.getY())) owners.add(owner);
        }
        return owners;
    }

    private static boolean covers(BlockGetter level, BlockPos owner, FoldingMagazineOrientation orientation, int x, int y) {
        return x >= MIN_COLUMN && x <= MAX_COLUMN && y >= 0 && y <= MAX_HEIGHT
                && (mask(level, owner, orientation) & cellBit(x, y, 0)) != 0;
    }

    private static long mask(BlockGetter level, BlockPos anchor, FoldingMagazineOrientation orientation) {
        return sweep(FoldingMagazineBlock.part(level, anchor, orientation), FoldingMagazineBlock.dimensions(level, anchor));
    }

    static boolean hasSignal(Level level, BlockPos anchor, FoldingMagazineOrientation orientation) {
        long mask = mask(level, anchor, orientation);
        for (int y = 0; y <= MAX_HEIGHT; y++) {
            for (int x = MIN_COLUMN; x <= MAX_COLUMN; x++) {
                if ((mask & cellBit(x, y, 0)) == 0) continue;
                BlockPos pos = orientation.offset(anchor, x, y, 0);
                if (level.hasNeighborSignal(pos)) return true;
            }
        }
        return false;
    }

    static void scheduleOverlappingOwners(Level level, BlockPos pos) {
        for (BlockPos owner : findOwners(level, pos)) {
            level.scheduleTick(owner, ModBlocks.FOLDING_MAGAZINE.get(), 1);
        }
    }

    public static BlockPos anchor(BlockGetter level, BlockPos pos, Player player, Vec3 point) {
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof FoldingMagazineBlock) return pos;
        if (!(state.getBlock() instanceof FoldingMagazineSpaceBlock)) return null;
        List<BlockPos> owners = owners(level, pos, state);
        if (owners.isEmpty()) return null;
        if (owners.size() == 1 || player == null) return owners.getFirst();
        Vec3 eye = player.getEyePosition();
        Vec3 end = point == null ? eye.add(player.getLookAngle().scale(player.blockInteractionRange() + 1))
                : point.add(point.subtract(eye).normalize().scale(.01));
        BlockHitResult hit = selection(level, pos, owners).trace(eye, end);
        if (hit != null) return hit.getBlockPos();
        return owners.stream().min(Comparator.comparingDouble(owner -> eye.distanceToSqr(Vec3.atCenterOf(owner)))).orElseThrow();
    }

    private static Selection selection(BlockGetter level, BlockPos pos, List<BlockPos> owners) {
        return new Selection(pos, owners.stream().map(owner -> FoldingMagazineBlock.target(level, owner,
                FoldingMagazineBlock.shapeState(level, owner))).toList());
    }

    @Override
    protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block neighbor, BlockPos from, boolean moved) {
        if (!level.isClientSide) {
            for (BlockPos owner : owners(level, pos, state)) {
                level.scheduleTick(owner, ModBlocks.FOLDING_MAGAZINE.get(), 1);
            }
        }
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        VoxelShape first = Shapes.empty();
        List<VoxelShape> slices = null;
        for (BlockPos owner : owners(level, pos, state)) {
            var target = FoldingMagazineBlock.target(level, owner, FoldingMagazineBlock.shapeState(level, owner));
            var orientation = target.orientation();
            VoxelShape slice = target.pose().collision(orientation.localCell(owner, pos), orientation);
            if (slice.isEmpty() || slice == first) continue;
            if (first.isEmpty()) {
                first = slice;
                continue;
            }
            if (slices == null) {
                slices = new ArrayList<>();
                slices.add(first);
            }
            slices.add(slice);
        }
        return slices == null ? first : collisionUnion(List.copyOf(slices));
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        var owners = owners(level, pos, state);
        return owners.isEmpty() ? Shapes.empty() : selection(level, pos, owners);
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player,
                                             InteractionHand hand, BlockHitResult hit) {
        BlockPos owner = anchor(level, pos, player, hit.getLocation());
        if (owner == null || !level.mayInteract(player, owner)) return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        BlockState original = level.getBlockState(owner);
        return ((FoldingMagazineBlock) original.getBlock()).useItemOn(stack, original, level, owner, player, hand, hit.withPosition(owner));
    }

    @Override
    public InteractionResult onWrenched(BlockState state, UseOnContext context) {
        return FoldingMagazineBlock.wrenchFixedSide(context, -1);
    }

    @Override
    public InteractionResult onSneakWrenched(BlockState state, UseOnContext context) {
        return FoldingMagazineBlock.wrenchFixedSide(context, 1);
    }

    @Override
    protected float getDestroyProgress(BlockState state, Player player, BlockGetter level, BlockPos pos) {
        BlockPos owner = anchor(level, pos, player, null);
        return owner == null ? 0 : level.getBlockState(owner).getDestroyProgress(player, level, owner);
    }

    @Override
    public boolean onDestroyedByPlayer(BlockState state, Level level, BlockPos pos, Player player, boolean harvest, FluidState fluid) {
        BlockPos owner = anchor(level, pos, player, null);
        return owner != null && level.getBlockState(owner).getBlock() instanceof FoldingMagazineBlock magazine
                && magazine.destroyRow(level, owner, pos, player);
    }

    @Override
    public ItemStack getCloneItemStack(BlockState state, HitResult hit, LevelReader level, BlockPos pos, Player player) {
        BlockPos owner = anchor(level, pos, player, hit.getLocation());
        return owner == null ? ItemStack.EMPTY : level.getBlockState(owner).getCloneItemStack(hit, level, owner, player);
    }

    @Override
    protected VoxelShape getOcclusionShape(BlockState state, BlockGetter level, BlockPos pos) { return Shapes.empty(); }

    @Override
    protected boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) { return true; }

    @Override
    protected boolean canBeReplaced(BlockState state, BlockPlaceContext context) {
        return true;
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)))
                .setValue(MOUNT, rotation.rotate(state.getValue(MOUNT)));
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) { return RenderShape.INVISIBLE; }
}

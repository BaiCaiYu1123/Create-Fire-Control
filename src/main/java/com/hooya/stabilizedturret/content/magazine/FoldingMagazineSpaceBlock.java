package com.hooya.stabilizedturret.content.magazine;

import com.hooya.stabilizedturret.mixin.SableLevelAcceleratorAccessor;
import com.hooya.stabilizedturret.registry.ModBlocks;
import com.simibubi.create.content.equipment.wrench.IWrenchable;
import dev.ryanhcode.sable.Sable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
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
import java.util.Set;
import java.util.WeakHashMap;

import static com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlock.FACING;
import static com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlock.MOUNT;
import static com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.*;

/** Gives the vanilla ray and collision iterators a block in every cell swept by the hatch. */
public class FoldingMagazineSpaceBlock extends Block implements IWrenchable {
    // Long, tilted rows can reach beyond the offset stored by a proxy block. Use the existing
    // shared-cell state there and check only displaced, loaded sections outside the normal search.
    private static final Set<FoldingMagazineBlockEntity> DISTANT = java.util.Collections.newSetFromMap(new WeakHashMap<>());

    static synchronized void trackDistant(FoldingMagazineBlockEntity entity, boolean displaced) {
        if (displaced) DISTANT.add(entity);
        else DISTANT.remove(entity);
    }

    private static synchronized List<FoldingMagazineBlockEntity> distantSections() {
        return List.copyOf(DISTANT);
    }

    private static int maxDistance(BlockPos a, BlockPos b) {
        return Math.max(Math.abs(a.getX() - b.getX()),
                Math.max(Math.abs(a.getY() - b.getY()), Math.abs(a.getZ() - b.getZ())));
    }

    private static final IntegerProperty COLUMN = IntegerProperty.create("column", 0, MAX_COLUMN - MIN_COLUMN);
    private static final IntegerProperty HEIGHT = IntegerProperty.create("height", 0, MAX_HEIGHT);
    private static final BooleanProperty SHARED = BooleanProperty.create("shared");

    public FoldingMagazineSpaceBlock(Properties properties) {
        super(properties);
        if (defaultBlockState().hasProperty(COLUMN)) {
            registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH).setValue(MOUNT, Direction.UP)
                    .setValue(COLUMN, columnIndex(0)).setValue(HEIGHT, 0).setValue(SHARED, false));
        }
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, MOUNT, COLUMN, HEIGHT, SHARED);
    }

    static Set<BlockPos> footprint(Dimensions dimensions, Placement placement) {
        var cells = new LinkedHashSet<>(sweep(Part.MIDDLE, dimensions, placement));
        cells.addAll(sweep(Part.FRONT, dimensions, placement));
        cells.addAll(sweep(Part.BACK, dimensions, placement));
        return cells;
    }

    static void refresh(Level level, BlockPos changed, FoldingMagazineOrientation orientation) {
        refresh(level, changed, orientation, Set.of());
    }

    static void refresh(Level level, BlockPos changed, FoldingMagazineOrientation orientation, Set<BlockPos> previous) {
        var dimensions = FoldingMagazineBlock.dimensions(level, changed);
        var placement = FoldingMagazineBlock.placement(level, changed);
        // Check all variants so changes to the row ends can retire old cells.
        var candidates = footprint(dimensions, placement);
        candidates.addAll(previous);
        if (placement.adjustment().equals(FoldingMagazineAdjustment.DEFAULT)) {
            for (int x = MIN_COLUMN; x <= MAX_COLUMN; x++) {
                for (int y = 0; y <= MAX_HEIGHT; y++) candidates.add(new BlockPos(x, y, 0));
            }
        }
        BlockState anchorState = FoldingMagazineBlock.shapeState(level, changed);
        var active = FoldingMagazineBlock.connects(anchorState, orientation)
                ? coveredCells(level, changed, orientation) : Set.<BlockPos>of();
        var structure = level instanceof ServerLevel ? Sable.HELPER.getContaining(level, changed) : null;
        var plot = structure == null ? null : structure.getPlot();
        if (plot != null) FoldingMagazinePhysics.markDirty((ServerLevel) level, changed);
        for (BlockPos cell : candidates) {
            if (cell.equals(BlockPos.ZERO)) continue;
            BlockPos pos = orientation.offset(changed, cell.getX(), cell.getY(), cell.getZ());
            if (level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)) continue;
            BlockPos incoming = active.contains(cell) ? changed : null;
            ChunkPos chunk = new ChunkPos(pos);
            if (plot != null && !plot.contains(chunk)) continue;
            if (!level.hasChunkAt(pos)) {
                // An offset can move the hatch into a previously empty chunk of its own Sable plot.
                if (plot == null || incoming == null) continue;
                plot.newEmptyChunk(chunk);
            }
            BlockState existing = level.getBlockState(pos);
            BlockState replacement = reconcile(level, pos, existing, incoming);
            if (replacement != existing) {
                boolean newPhysicsSection = false;
                if (plot != null && !previous.isEmpty() && existing.isAir() && FoldingMagazineBlock.isMagazine(replacement)) {
                    var loaded = level.getChunkAt(pos);
                    newPhysicsSection = loaded.getSection(loaded.getSectionIndex(pos.getY())).hasOnlyAir();
                }
                if (level.setBlock(pos, replacement, UPDATE_CLIENTS) && newPhysicsSection) {
                    FoldingMagazinePhysics.markSection((ServerLevel) level, pos);
                }
            }
            if (plot != null && FoldingMagazineBlock.isMagazine(replacement)) {
                FoldingMagazinePhysics.markDirty((ServerLevel) level, pos);
            }
        }
    }

    private static BlockState reconcile(Level level, BlockPos pos, BlockState existing, BlockPos incoming) {
        if (existing.isAir()) return incoming == null ? existing : proxy(level, pos, incoming);
        if (existing.getBlock() instanceof FoldingMagazineBlock) {
            boolean shared = incoming != null || (existing.getValue(FoldingMagazineBlock.OVERLAPPED) && !findOwners(level, pos).isEmpty());
            return existing.setValue(FoldingMagazineBlock.OVERLAPPED, shared);
        }
        if (!(existing.getBlock() instanceof FoldingMagazineSpaceBlock)) return existing;
        BlockPos previous = directOwner(level, pos, existing);
        if (previous != null) {
            return incoming != null && !incoming.equals(previous) ? shared(existing) : existing;
        }
        var owners = findOwners(level, pos);
        if (owners.isEmpty()) return Blocks.AIR.defaultBlockState();
        if (owners.size() > 1) return shared(existing);
        return proxy(level, pos, owners.getFirst());
    }

    private static BlockState shared(BlockState state) {
        return state.hasProperty(SHARED) ? state.setValue(SHARED, true)
                : FoldingMagazineOffsetSpaceBlock.withOffset(state, BlockPos.ZERO);
    }

    private static BlockState proxy(BlockGetter level, BlockPos pos, BlockPos owner) {
        var orientation = FoldingMagazineOrientation.of(FoldingMagazineBlock.shapeState(level, owner));
        BlockPos cell = orientation.localCell(owner, pos);
        int x = cell.getX(), y = cell.getY();
        if (cell.getZ() != 0 || x < MIN_COLUMN || x > MAX_COLUMN || y < 0 || y > MAX_HEIGHT) {
            return FoldingMagazineOffsetSpaceBlock.withOffset(ModBlocks.FOLDING_MAGAZINE_OFFSET_SPACE.get().defaultBlockState(),
                    maxDistance(owner, pos) <= FoldingMagazineOffsetSpaceBlock.RANGE ? owner.subtract(pos) : BlockPos.ZERO);
        }
        return proxy(orientation, x, y);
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
        if (!proxy.hasProperty(SHARED)) {
            BlockPos offset = FoldingMagazineOffsetSpaceBlock.ownerOffset(proxy);
            if (offset.equals(BlockPos.ZERO)) return null;
            BlockPos owner = pos.offset(offset);
            return covers(level, pos, owner) ? owner : null;
        }
        if (proxy.getValue(SHARED)) return null;
        var orientation = FoldingMagazineOrientation.of(proxy);
        int index = proxy.getValue(COLUMN), y = proxy.getValue(HEIGHT);
        int x = index == 4 ? MIN_COLUMN : index == 5 ? MAX_COLUMN : index - 2;
        BlockPos owner = orientation.offset(pos, -x, -y, 0);
        return FoldingMagazineBlock.connects(FoldingMagazineBlock.shapeState(level, owner), orientation)
                && coveredCells(level, owner, orientation).contains(new BlockPos(x, y, 0)) ? owner : null;
    }

    static List<BlockPos> owners(BlockGetter level, BlockPos pos, BlockState state) {
        if (state.getBlock() instanceof FoldingMagazineBlock) {
            if (!state.getValue(FoldingMagazineBlock.OVERLAPPED)) return List.of(pos);
            var overlapping = findOwners(level, pos);
            overlapping.addFirst(pos);
            return overlapping;
        }
        boolean shared = state.hasProperty(SHARED) ? state.getValue(SHARED)
                : FoldingMagazineOffsetSpaceBlock.ownerOffset(state).equals(BlockPos.ZERO);
        if (shared) return findOwners(level, pos);
        BlockPos owner = directOwner(level, pos, state);
        return owner == null ? List.of() : List.of(owner);
    }

    private static ArrayList<BlockPos> findOwners(BlockGetter level, BlockPos pos) {
        var owners = new ArrayList<BlockPos>();
        int range = FoldingMagazineOffsetSpaceBlock.RANGE;
        Level world = level instanceof Level actualLevel ? actualLevel
                : level instanceof SableLevelAcceleratorAccessor accelerator ? accelerator.createFireControl$getLevel() : null;
        if (world != null) {
            // Sable passes a LevelAccelerator during entity collisions. Use the same loaded-chunk lookup as the world.
            for (int x = SectionPos.blockToSectionCoord(pos.getX() - range); x <= SectionPos.blockToSectionCoord(pos.getX() + range); x++) {
                for (int z = SectionPos.blockToSectionCoord(pos.getZ() - range); z <= SectionPos.blockToSectionCoord(pos.getZ() + range); z++) {
                    var chunk = world.getChunkSource().getChunkNow(x, z);
                    if (chunk == null) continue;
                    for (var entity : chunk.getBlockEntities().values()) {
                        if (!(entity instanceof FoldingMagazineBlockEntity) || entity.isRemoved()) continue;
                        BlockPos owner = entity.getBlockPos();
                        if (!owner.equals(pos) && maxDistance(owner, pos) <= range
                                && covers(world, pos, owner)) owners.add(owner);
                    }
                }
            }
            for (var section : distantSections()) {
                var owner = section.getBlockPos();
                int distance = maxDistance(owner, pos);
                if (section.getLevel() == world && !section.isRemoved() && distance > range
                        && distance <= range + Math.ceil(section.placement().displacement().length())
                        && covers(world, pos, owner)) owners.add(owner);
            }
        } else {
            for (BlockPos owner : BlockPos.betweenClosed(pos.offset(-range, -range, -range), pos.offset(range, range, range))) {
                if (!owner.equals(pos) && covers(level, pos, owner)) owners.add(owner.immutable());
            }
        }
        return owners;
    }

    private static boolean covers(BlockGetter level, BlockPos pos, BlockPos owner) {
        BlockState state = FoldingMagazineBlock.shapeState(level, owner);
        if (!(state.getBlock() instanceof FoldingMagazineBlock)) return false;
        var orientation = FoldingMagazineOrientation.of(state);
        return coveredCells(level, owner, orientation).contains(orientation.localCell(owner, pos));
    }

    static Set<BlockPos> coveredCells(BlockGetter level, BlockPos anchor, FoldingMagazineOrientation orientation) {
        return sweep(FoldingMagazineBlock.part(level, anchor, orientation), FoldingMagazineBlock.dimensions(level, anchor),
                FoldingMagazineBlock.placement(level, anchor));
    }

    static boolean hasSignal(Level level, BlockPos anchor, FoldingMagazineOrientation orientation) {
        if (level.hasNeighborSignal(anchor)) return true;
        for (BlockPos cell : coveredCells(level, anchor, orientation)) {
            if (cell.equals(BlockPos.ZERO)) continue;
            BlockPos pos = orientation.offset(anchor, cell.getX(), cell.getY(), cell.getZ());
            if (level.hasNeighborSignal(pos)) return true;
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
        if (!FoldingMagazineBlock.isMagazine(state)) return null;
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

    static Selection selection(BlockGetter level, BlockPos pos, List<BlockPos> owners) {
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
        if (!FoldingMagazineBlock.shapeState(level, pos).is(this)) return Shapes.empty();
        return collision(level, pos, owners(level, pos, state));
    }

    static VoxelShape collision(BlockGetter level, BlockPos pos, List<BlockPos> owners) {
        VoxelShape first = Shapes.empty();
        List<VoxelShape> slices = null;
        for (BlockPos owner : owners) {
            BlockState state = FoldingMagazineBlock.shapeState(level, owner);
            if (!(state.getBlock() instanceof FoldingMagazineBlock)) continue;
            var target = FoldingMagazineBlock.target(level, owner, state);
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
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        BlockPos owner = anchor(level, pos, player, hit.getLocation());
        if (owner == null) return InteractionResult.PASS;
        BlockState original = level.getBlockState(owner);
        return original.useWithoutItem(level, player, hit.withPosition(owner));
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
        return InteractionResult.PASS;
    }

    @Override
    public InteractionResult onSneakWrenched(BlockState state, UseOnContext context) {
        return InteractionResult.PASS;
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

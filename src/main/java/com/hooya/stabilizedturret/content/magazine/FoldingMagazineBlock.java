package com.hooya.stabilizedturret.content.magazine;

import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Dimensions;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Part;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Placement;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Target;
import com.hooya.stabilizedturret.registry.ModBlockEntities;
import com.hooya.stabilizedturret.registry.ModBlocks;
import com.simibubi.create.content.decoration.copycat.CopycatBlock;
import com.simibubi.create.content.decoration.copycat.CopycatBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.neoforge.common.CommonHooks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

public final class FoldingMagazineBlock extends CopycatBlock {
    public static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;
    public static final DirectionProperty MOUNT = DirectionProperty.create("mount");
    public static final BooleanProperty OPEN = BlockStateProperties.OPEN;
    private static final BooleanProperty POWERED = BlockStateProperties.POWERED;
    static final BooleanProperty OVERLAPPED = BooleanProperty.create("overlapped");

    public FoldingMagazineBlock(Properties properties) {
        super(properties);
        registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH).setValue(MOUNT, Direction.UP)
                .setValue(OPEN, false).setValue(POWERED, false).setValue(OVERLAPPED, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, MOUNT, OPEN, POWERED, OVERLAPPED);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Level level = context.getLevel();
        BlockPos pos = context.getClickedPos();
        Direction mount = context.getClickedFace();
        Direction preferred = mount.getAxis().isHorizontal() ? mount : context.getHorizontalDirection();
        var orientation = placementOrientation(level, pos, new FoldingMagazineOrientation(mount, preferred));
        BlockPos source = adjacentMember(level, pos, orientation);
        boolean open = source != null && level.getBlockState(source).getValue(OPEN);
        return defaultBlockState().setValue(FACING, orientation.facing()).setValue(MOUNT, mount).setValue(OPEN, open);
    }

    private static FoldingMagazineOrientation placementOrientation(BlockGetter level, BlockPos pos,
                                                                  FoldingMagazineOrientation preferred) {
        FoldingMagazineOrientation alternative = preferred;
        for (Direction side : Direction.values()) {
            if (side.getAxis() == preferred.mount().getAxis()) continue;
            BlockState neighbor = shapeState(level, pos.relative(side));
            if (!(neighbor.getBlock() instanceof FoldingMagazineBlock) || neighbor.getValue(MOUNT) != preferred.mount()) continue;
            var orientation = FoldingMagazineOrientation.of(neighbor);
            if (orientation.forward().getAxis() != side.getAxis()) continue;
            if (orientation.equals(preferred)) return preferred;
            if (alternative.equals(preferred)) alternative = orientation;
        }
        return alternative;
    }

    private static BlockPos adjacentMember(BlockGetter level, BlockPos pos, FoldingMagazineOrientation orientation) {
        Direction forward = orientation.forward();
        BlockPos front = pos.relative(forward);
        if (connects(shapeState(level, front), orientation)) return front;
        BlockPos back = pos.relative(forward.getOpposite());
        return connects(shapeState(level, back), orientation) ? back : null;
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState previous, boolean moved) {
        super.onPlace(state, level, pos, previous, moved);
        var orientation = FoldingMagazineOrientation.of(state);
        if (!level.isClientSide && !connects(previous, orientation)) {
            FoldingMagazineSpaceBlock.refresh(level, pos, orientation);
            if (previous.getBlock() instanceof FoldingMagazineSpaceBlock) FoldingMagazineSpaceBlock.scheduleOverlappingOwners(level, pos);
            level.scheduleTick(pos, this, 1);
        }
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (level.isClientSide) return;
        var orientation = FoldingMagazineOrientation.of(state);
        BlockPos sourcePos = adjacentMember(level, pos, orientation);
        if (sourcePos != null && level.getBlockEntity(sourcePos) instanceof FoldingMagazineBlockEntity source) {
            boolean open = source.getBlockState().getValue(OPEN);
            List<BlockPos> joined = row(level, pos, orientation);
            var previous = rowFootprints(level, joined);
            for (int i = 0; i < joined.size(); i++) {
                BlockPos member = joined.get(i);
                int halfSteps = 2 * i + 1 - joined.size();
                if (member.equals(sourcePos)) {
                    source.setLayout(source.dimensions(), source.adjustment(), halfSteps);
                    continue;
                }
                BlockState current = level.getBlockState(member);
                level.setBlock(member, current.setValue(OPEN, open), UPDATE_CLIENTS);
                if (level.getBlockEntity(member) instanceof FoldingMagazineBlockEntity entity) {
                    entity.copyMotion(source, halfSteps);
                    if (source.launchHeld() && level instanceof ServerLevel server) {
                        FoldingMagazineLaunches.joinRow(server, source, entity);
                    }
                }
            }
            previous.forEach((member, cells) -> FoldingMagazineSpaceBlock.refresh(level, member, orientation, cells));
        }
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState next, boolean moved) {
        var orientation = FoldingMagazineOrientation.of(state);
        boolean changed = !level.isClientSide && !connects(next, orientation);
        var previous = changed ? FoldingMagazineSpaceBlock.footprint(dimensions(level, pos), placement(level, pos))
                : Set.<BlockPos>of();
        super.onRemove(state, level, pos, next, moved);
        if (changed) {
            FoldingMagazineSpaceBlock.refresh(level, pos, orientation, previous);
            if (!next.is(this)) {
                if (!moved && level instanceof ServerLevel server) FoldingMagazineLaunches.removeDoor(server, pos);
                FoldingMagazineSpaceBlock.scheduleOverlappingOwners(level, pos);
            }
            Direction forward = orientation.forward();
            for (Direction side : List.of(forward, forward.getOpposite())) {
                BlockPos neighbor = pos.relative(side);
                if (connects(shapeState(level, neighbor), orientation)) level.scheduleTick(neighbor, this, 1);
            }
        }
    }

    @Override
    public boolean onDestroyedByPlayer(BlockState state, Level level, BlockPos pos, Player player, boolean harvest,
                                       FluidState fluid) {
        return destroyRow(level, pos, pos, player);
    }

    boolean destroyRow(Level level, BlockPos anchor, BlockPos clicked, Player player) {
        // The server removes the anchors and refreshes their proxies together.
        if (!(level instanceof ServerLevel server) || !(player instanceof ServerPlayer miner)) return false;
        BlockState anchorState = server.getBlockState(anchor);
        if (!anchorState.is(this)) return false;
        var orientation = FoldingMagazineOrientation.of(anchorState);
        var members = row(anchor, orientation, server::getBlockState);
        for (BlockPos member : members) {
            if (!server.mayInteract(player, member)) return false;
            if (!member.equals(clicked) && CommonHooks.fireBlockBreak(server, miner.gameMode.getGameModeForPlayer(), miner,
                    member, server.getBlockState(member)).isCanceled()) return false;
        }
        // Vanilla handles the drops of a clicked anchor. A proxy has no loot of its own.
        if (anchor.equals(clicked) && !server.removeBlock(anchor, false)) return false;
        ItemStack tool = player.getMainHandItem().copy();
        for (BlockPos member : members) {
            if (member.equals(clicked)) continue;
            BlockState state = server.getBlockState(member);
            if (!connects(state, orientation)) continue;
            var entity = server.getBlockEntity(member);
            boolean harvest = !player.isCreative() && state.canHarvestBlock(server, member, player);
            state = playerWillDestroy(server, member, state, player);
            if (server.removeBlock(member, false)) {
                destroy(server, member, state);
                if (harvest) playerDestroy(server, player, member, state, entity, tool);
            }
        }
        return true;
    }

    @Override
    protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block neighbor, BlockPos origin, boolean moved) {
        if (!level.isClientSide) level.scheduleTick(pos, this, 1);
    }

    @Override
    protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        var orientation = FoldingMagazineOrientation.of(state);
        List<BlockPos> row = row(level, pos, orientation);
        // Recenter after a split or a schematic paste. Do not recenter a partially loaded row.
        Direction forward = orientation.forward();
        if (!row.isEmpty() && level.hasChunkAt(row.getFirst().relative(forward))
                && level.hasChunkAt(row.getLast().relative(forward.getOpposite()))) {
            Map<BlockPos, Set<BlockPos>> changed = new LinkedHashMap<>();
            for (int i = 0; i < row.size(); i++) {
                BlockPos cell = row.get(i);
                int halfSteps = 2 * i + 1 - row.size();
                if (level.getBlockEntity(cell) instanceof FoldingMagazineBlockEntity entity && entity.rowHalfSteps() != halfSteps) {
                    changed.put(cell, FoldingMagazineSpaceBlock.footprint(entity.dimensions(), entity.placement()));
                    entity.setLayout(entity.dimensions(), entity.adjustment(), halfSteps);
                }
            }
            changed.forEach((member, cells) -> FoldingMagazineSpaceBlock.refresh(level, member, orientation, cells));
        }
        FoldingMagazineSpaceBlock.refresh(level, pos, orientation);
        boolean rising = false;
        for (BlockPos member : row) {
            BlockState current = level.getBlockState(member);
            boolean powered = FoldingMagazineSpaceBlock.hasSignal(level, member, orientation);
            if (current.getValue(POWERED) == powered) continue;
            level.setBlock(member, current.setValue(POWERED, powered), UPDATE_CLIENTS);
            rising |= powered;
        }
        var launchDoors = row.stream().map(level::getBlockEntity)
                .filter(FoldingMagazineBlockEntity.class::isInstance).map(FoldingMagazineBlockEntity.class::cast)
                .filter(FoldingMagazineBlockEntity::launchHeld).toList();
        if (!launchDoors.isEmpty()) {
            if (launchDoors.stream().noneMatch(door -> FoldingMagazineLaunches.isHeld(level, door))) {
                launchDoors.forEach(door -> door.holdForLaunch(false));
            }
            return;
        }
        if (!rising) return;

        BlockState first = level.getBlockState(row.getFirst());
        boolean wasOpen = first.getValue(OPEN);
        long time = level.getGameTime();
        int frame = level.getBlockEntity(row.getFirst()) instanceof FoldingMagazineBlockEntity entity
                ? (int) entity.frame(time, 0, wasOpen) : wasOpen ? FoldingMagazineGeometry.DURATION : 0;
        for (BlockPos member : row) {
            BlockState current = level.getBlockState(member);
            level.setBlock(member, current.setValue(OPEN, !wasOpen), UPDATE_CLIENTS);
            if (level.getBlockEntity(member) instanceof FoldingMagazineBlockEntity entity) entity.begin(frame, time);
        }
    }

    public static List<BlockPos> row(Level level, BlockPos start, FoldingMagazineOrientation orientation) {
        return row(start, orientation, pos -> shapeState(level, pos));
    }

    private static List<BlockPos> row(BlockPos start, FoldingMagazineOrientation orientation,
                                      Function<BlockPos, BlockState> stateAt) {
        Direction forward = orientation.forward();
        Direction back = forward.getOpposite();
        BlockPos head = start;
        while (connects(stateAt.apply(head.relative(forward)), orientation)) head = head.relative(forward);
        var row = new ArrayList<BlockPos>();
        for (BlockPos pos = head; connects(stateAt.apply(pos), orientation); pos = pos.relative(back)) row.add(pos);
        return row;
    }

    static boolean connects(BlockState state, FoldingMagazineOrientation orientation) {
        return state.getBlock() instanceof FoldingMagazineBlock && state.getValue(MOUNT) == orientation.mount()
                && state.getValue(FACING) == orientation.facing();
    }

    public static Part part(BlockGetter level, BlockPos anchor, FoldingMagazineOrientation orientation) {
        Direction forward = orientation.forward();
        boolean front = connects(shapeState(level, anchor.relative(forward)), orientation);
        boolean back = connects(shapeState(level, anchor.relative(forward.getOpposite())), orientation);
        if (front == back) return Part.MIDDLE;
        return front ? Part.BACK : Part.FRONT;
    }

    static BlockState shapeState(BlockGetter level, BlockPos pos) {
        if (level instanceof Level world) {
            // Shape queries must not load neighbors or wait for the server thread.
            var chunk = world.getChunkSource().getChunkNow(
                    SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
            return chunk == null ? Blocks.AIR.defaultBlockState() : chunk.getBlockState(pos);
        }
        return level.getBlockState(pos);
    }

    static Dimensions dimensions(BlockGetter level, BlockPos pos) {
        return level.getBlockEntity(pos) instanceof FoldingMagazineBlockEntity entity
                ? entity.dimensions() : FoldingMagazineGeometry.DEFAULT_DIMENSIONS;
    }

    static Placement placement(BlockGetter level, BlockPos pos) {
        return level.getBlockEntity(pos) instanceof FoldingMagazineBlockEntity entity
                ? entity.placement() : Placement.of(FoldingMagazineAdjustment.DEFAULT, 0);
    }

    static Target target(BlockGetter level, BlockPos pos, BlockState state) {
        var orientation = FoldingMagazineOrientation.of(state);
        boolean open = state.getValue(OPEN);
        Dimensions dimensions = FoldingMagazineGeometry.DEFAULT_DIMENSIONS;
        Placement placement = Placement.of(FoldingMagazineAdjustment.DEFAULT, 0);
        int frame = open ? FoldingMagazineGeometry.DURATION : 0;
        if (level.getBlockEntity(pos) instanceof FoldingMagazineBlockEntity entity) {
            dimensions = entity.dimensions();
            placement = entity.placement();
            if (entity.getLevel() != null) frame = (int) entity.frame(entity.getLevel().getGameTime(), 0, open);
        }
        return new Target(pos.immutable(), orientation,
                FoldingMagazineGeometry.pose(part(level, pos, orientation), dimensions, placement, frame));
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        if (state.getValue(OVERLAPPED) && shapeState(level, pos).is(this)) return FoldingMagazineSpaceBlock.selection(level, pos,
                FoldingMagazineSpaceBlock.owners(level, pos, state));
        return new FoldingMagazineGeometry.Selection(pos, List.of(target(level, pos, state)));
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        // Sable also queries a block state against an empty getter while updating a plot.
        if (state.getValue(OVERLAPPED) && shapeState(level, pos).is(this)) return FoldingMagazineSpaceBlock.collision(level, pos,
                FoldingMagazineSpaceBlock.owners(level, pos, state));
        Target target = target(level, pos, state);
        return target.pose().collision(BlockPos.ZERO, target.orientation());
    }

    @Override
    protected VoxelShape getOcclusionShape(BlockState state, BlockGetter level, BlockPos pos) { return Shapes.empty(); }

    @Override
    protected boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) { return true; }

    @Override
    protected RenderShape getRenderShape(BlockState state) { return RenderShape.INVISIBLE; }

    @Override
    public net.minecraft.world.level.block.entity.BlockEntityType<? extends CopycatBlockEntity> getBlockEntityType() {
        return ModBlockEntities.FOLDING_MAGAZINE.get();
    }

    @Override
    public boolean canConnectTexturesToward(BlockAndTintGetter level, BlockPos from, BlockPos to, BlockState state) {
        return connects(level.getBlockState(to), FoldingMagazineOrientation.of(state));
    }

    static void removeCamouflage(ServerPlayer player, InteractionHand hand, BlockHitResult hit) {
        var level = player.serverLevel();
        var pos = FoldingMagazineSpaceBlock.anchor(level, hit.getBlockPos(), player, hit.getLocation());
        if (pos == null || !level.mayInteract(player, pos)
                || !(level.getBlockEntity(pos) instanceof FoldingMagazineBlockEntity entity)
                || !entity.hasCustomMaterial()) return;
        // Use Create's refund path on the actual anchor, even for a click on an extended cell.
        var block = (FoldingMagazineBlock) entity.getBlockState().getBlock();
        block.refundMaterial(entity.getBlockState(), new UseOnContext(player, hand, hit.withPosition(pos)));
    }

    private void refundMaterial(BlockState state, UseOnContext context) {
        super.onWrenched(state, context);
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player,
                                             InteractionHand hand, BlockHitResult hit) {
        if (stack.getItem() instanceof FoldingMagazineItem) return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        return super.useItemOn(stack, state, level, pos, player, hand, hit);
    }

    @Override
    public InteractionResult onWrenched(BlockState state, UseOnContext context) { return InteractionResult.PASS; }

    @Override
    public InteractionResult onSneakWrenched(BlockState state, UseOnContext context) { return InteractionResult.PASS; }

    @Override
    protected BlockState rotate(BlockState state, net.minecraft.world.level.block.Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)))
                .setValue(MOUNT, rotation.rotate(state.getValue(MOUNT)));
    }

    static boolean adjustRow(ServerLevel level, FoldingMagazineBlockEntity clicked, Player player,
                             FoldingMagazineAdjustment adjustment) {
        var orientation = FoldingMagazineOrientation.of(clicked.getBlockState());
        List<BlockPos> row = row(level, clicked.getBlockPos(), orientation);
        if (row.isEmpty() || row.stream().anyMatch(member -> !level.mayInteract(player, member))) return false;
        if (adjustment.equals(clicked.adjustment())) return true;
        updateRow(level, row, orientation, clicked.dimensions(), adjustment);
        return true;
    }

    static void updateRow(ServerLevel level, List<BlockPos> row, FoldingMagazineOrientation orientation,
                          FoldingMagazineGeometry.Dimensions dimensions, FoldingMagazineAdjustment adjustment) {
        var previous = rowFootprints(level, row);
        for (int i = 0; i < row.size(); i++) {
            if (level.getBlockEntity(row.get(i)) instanceof FoldingMagazineBlockEntity entity)
                entity.setLayout(dimensions, adjustment, 2 * i + 1 - row.size());
        }
        previous.forEach((member, cells) -> FoldingMagazineSpaceBlock.refresh(level, member, orientation, cells));
    }

    private static Map<BlockPos, Set<BlockPos>> rowFootprints(Level level, List<BlockPos> row) {
        var footprints = new LinkedHashMap<BlockPos, Set<BlockPos>>();
        for (BlockPos member : row) {
            footprints.put(member, FoldingMagazineSpaceBlock.footprint(dimensions(level, member), placement(level, member)));
        }
        return footprints;
    }

    public static boolean isMagazine(BlockState state) {
        return state.is(ModBlocks.FOLDING_MAGAZINE.get()) || state.getBlock() instanceof FoldingMagazineSpaceBlock;
    }
}

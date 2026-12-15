package com.hooya.stabilizedturret.content.magazine;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Dimensions;
import com.hooya.stabilizedturret.network.MountEditorPayload;
import com.simibubi.create.AllItems;
import dev.ryanhcode.sable.Sable;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.Tags;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/** A server-authorized edit of one rack or one connected row. The packet never chooses the affected blocks. */
public final class MountEditor {
    private record Member(WeakReference<BlockEntity> target, Dimensions dimensions, FoldingMagazineAdjustment pose) {}
    private record Session(long id, InteractionHand hand, BlockPos hit, BlockPos anchor, BlockState state,
                           List<BlockPos> row, List<Member> members) {}
    private static final Map<ServerPlayer, Session> SESSIONS = new WeakHashMap<>();

    private MountEditor() {}

    public static FoldingMagazineOrientation orientation(BlockState state) {
        if (state.getBlock() instanceof FoldingMagazineBlock) return FoldingMagazineOrientation.of(state);
        return new FoldingMagazineOrientation(Direction.UP, state.getOptionalValue(BlockStateProperties.HORIZONTAL_FACING)
            .orElse(Direction.NORTH));
    }

    private static boolean wrench(ItemStack stack) {
        return AllItems.WRENCH.isIn(stack) || stack.is(Tags.Items.TOOLS_WRENCH);
    }

    public static boolean interact(PlayerInteractEvent.RightClickBlock event) {
        if (!event.getEntity().isShiftKeyDown()) return false;
        boolean hasWrench = wrench(event.getItemStack());
        if (!hasWrench && !emptyHanded(event.getEntity(), event.getHand())) return false;
        var level = event.getLevel();
        var hit = event.getPos();
        if (!level.hasChunkAt(hit)) return false;
        var state = level.getBlockState(hit);
        boolean magazine = FoldingMagazineBlock.isMagazine(state);
        if (!magazine && (!hasWrench || !MianbaoRackEditor.supports(state))) return false;
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide()));
        if (magazine && hasWrench) {
            // Handle this before a pending rack binding can consume the click.
            if (event.getEntity() instanceof ServerPlayer player && canReach(player, hit))
                FoldingMagazineBlock.removeCamouflage(player, event.getHand(), event.getHitVec());
            return true;
        }
        if (event.getEntity() instanceof ServerPlayer player && player.connection.hasChannel(MountEditorPayload.TYPE)) {
            var pos = magazine ? FoldingMagazineSpaceBlock.anchor(level, hit, player, event.getHitVec().getLocation()) : hit;
            if (pos != null) {
                try {
                    var packet = begin(player, hit.immutable(), pos.immutable(), event.getHand());
                    if (packet != null) PacketDistributor.sendToPlayer(player, packet);
                } catch (ReflectiveOperationException ex) {
                    StabilizedTurret.LOGGER.error("Unable to read rack pose", ex);
                    reject(player);
                }
            }
        }
        return true;
    }

    private static boolean canEdit(ServerPlayer player, BlockPos hit, InteractionHand hand, boolean magazine) {
        return (magazine ? emptyHanded(player, hand) : wrench(player.getItemInHand(hand)))
                && canReach(player, hit);
    }

    private static boolean emptyHanded(net.minecraft.world.entity.player.Player player, InteractionHand hand) {
        return hand == InteractionHand.MAIN_HAND && player.getMainHandItem().isEmpty() && player.getOffhandItem().isEmpty();
    }

    private static boolean canReach(ServerPlayer player, BlockPos hit) {
        var level = player.serverLevel();
        if (!player.isAlive() || player.isSpectator() || !player.mayBuild()
                || !level.hasChunkAt(hit) || !level.getWorldBorder().isWithinBounds(hit)
                || !level.mayInteract(player, hit)) return false;
        if (player.canInteractWithBlock(hit, 1)) return true;
        // Reach on moving plots and for an extended rack is measured against its selectable shape.
        var body = Sable.HELPER.getContaining(level, hit);
        var eye = player.getEyePosition();
        Vec3 local = body == null ? eye : body.logicalPose().transformPositionInverse(eye);
        Vec3 relative = local.subtract(Vec3.atLowerCornerOf(hit));
        double reach = player.blockInteractionRange() + 1;
        return level.getBlockState(hit).getShape(level, hit).toAabbs().stream()
            .anyMatch(box -> box.distanceToSqr(relative) <= reach * reach);
    }

    static MountEditorPayload begin(ServerPlayer player, BlockPos hit, BlockPos pos, InteractionHand hand)
            throws ReflectiveOperationException {
        var level = player.serverLevel();
        if (!player.isShiftKeyDown() || !level.hasChunkAt(pos)) return null;
        BlockState state = level.getBlockState(pos);
        boolean magazine = state.getBlock() instanceof FoldingMagazineBlock;
        if (!canEdit(player, hit, hand, magazine)) return null;
        if (magazine ? !FoldingMagazineSpaceBlock.owners(level, hit, level.getBlockState(hit)).contains(pos)
                : !pos.equals(hit) || !MianbaoRackEditor.supports(state)) return null;
        var row = magazine ? FoldingMagazineBlock.row(level, pos, orientation(state)) : List.of(pos);
        var members = new ArrayList<Member>();
        for (var cell : row) {
            if (!level.mayInteract(player, cell)) return null;
            var target = level.getBlockEntity(cell);
            if (target == null) return null;
            var ref = new WeakReference<>(target);
            if (target instanceof FoldingMagazineBlockEntity door) {
                members.add(new Member(ref, door.dimensions(), door.adjustment()));
            } else if (!magazine) {
                members.add(new Member(ref, FoldingMagazineGeometry.DEFAULT_DIMENSIONS, MianbaoRackEditor.read(target)));
            } else return null;
        }
        int index = row.indexOf(pos);
        if (index < 0) return null;
        long id = player.getRandom().nextLong();
        SESSIONS.put(player, new Session(id, hand, hit, pos, state, row, members));
        var selected = members.get(index);
        return new MountEditorPayload(pos, id, selected.pose, selected.dimensions);
    }

    public static void apply(ServerPlayer player, MountEditorPayload packet) {
        var session = SESSIONS.get(player);
        if (session == null || session.id != packet.session()) return;
        SESSIONS.remove(player);
        try {
            if (commit(player, session, packet)) return;
        } catch (ReflectiveOperationException ex) {
            StabilizedTurret.LOGGER.error("Unable to update rack pose", ex);
        }
        reject(player);
    }

    private static void reject(ServerPlayer player) {
        player.displayClientMessage(Component.translatable("screen.create_fire_control.mount_editor.rejected"), true);
    }

    private static boolean commit(ServerPlayer player, Session session, MountEditorPayload packet)
            throws ReflectiveOperationException {
        var level = player.serverLevel();
        BlockPos pos = session.anchor;
        if (!pos.equals(packet.pos()) || !level.hasChunkAt(pos)
                || !canEdit(player, session.hit, session.hand, session.state.getBlock() instanceof FoldingMagazineBlock)) return false;
        var state = level.getBlockState(pos);
        if (state.getBlock() != session.state.getBlock() || !orientation(state).equals(orientation(session.state))) return false;
        boolean magazine = state.getBlock() instanceof FoldingMagazineBlock;
        if (magazine && !session.row.equals(FoldingMagazineBlock.row(level, pos, orientation(state)))) return false;
        for (int i = 0; i < session.row.size(); i++) {
            var cell = session.row.get(i);
            var old = session.members.get(i);
            var target = old.target.get();
            if (target == null || target.isRemoved() || target.getLevel() != level || !level.hasChunkAt(cell)
                    || !level.mayInteract(player, cell) || level.getBlockEntity(cell) != target) return false;
            if (target instanceof FoldingMagazineBlockEntity door) {
                if (!old.dimensions.equals(door.dimensions()) || !old.pose.equals(door.adjustment())) return false;
            } else {
                if (magazine || !old.pose.equals(MianbaoRackEditor.read(target))) return false;
                return MianbaoRackEditor.save(target, packet.pose());
            }
        }
        FoldingMagazineBlock.updateRow(level, session.row, orientation(state), packet.dimensions(), packet.pose());
        return true;
    }
}

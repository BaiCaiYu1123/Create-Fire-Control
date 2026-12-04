package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import com.hooya.stabilizedturret.registry.ModItems;
import dev.ryanhcode.sable.Sable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.ItemAbility;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Repairs the saved bores in-place without routing through the mesh editor. */
public final class ArmorRepair {
    private static final ItemAbility REPAIR = ItemAbility.get("create_fire_control:armor_repair");

    private ArmorRepair() {}

    public static void onRightClick(PlayerInteractEvent.RightClickBlock event) {
        if (event.getUseBlock() == TriState.FALSE || event.getUseItem() == TriState.FALSE
                || !event.getItemStack().is(ModItems.COMPOSITE_ARMOR_PLATE.get())) return;
        var player = event.getEntity();
        var level = event.getLevel();
        var pos = event.getPos();
        if (!(level.getBlockEntity(pos) instanceof PolyBlockEntity block)
                || ((PolyArmorAccess) block).fireControl$armorDamage().holes().isEmpty()) return;
        if (player instanceof ServerPlayer server) {
            if (repair(server, event.getHand(), pos, event.getFace(), List.of(), 1) == 0) return;
        } else if (!level.isClientSide || !player.mayBuild()) {
            return;
        }
        event.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide));
        event.setCanceled(true);
    }

    public static int repair(ServerPlayer player, InteractionHand hand, BlockPos anchor, Direction face,
                             Collection<BlockPos> selection, int limit) {
        ServerLevel level = player.serverLevel();
        ItemStack plate = player.getItemInHand(hand);
        if (limit <= 0 || !plate.is(ModItems.COMPOSITE_ARMOR_PLATE.get()) || !player.mayBuild()
                || !level.mayInteract(player, anchor) || !level.hasChunkAt(anchor)
                || !(level.getBlockEntity(anchor) instanceof PolyBlockEntity)) return 0;
        if (!player.getAbilities().instabuild) limit = Math.min(limit, plate.getCount());

        var body = Sable.HELPER.getContaining(level, anchor);
        var repaired = new ArrayList<PolyArmorAccess>();
        var armor = repairAt(player, hand, anchor, face, plate);
        if (armor != null) repaired.add(armor);
        for (BlockPos pos : selection) {
            if (repaired.size() >= limit || plate.isEmpty()) break;
            if (pos.equals(anchor) || !level.hasChunkAt(pos) || Sable.HELPER.getContaining(level, pos) != body) continue;
            armor = repairAt(player, hand, pos, face, plate);
            if (armor != null) repaired.add(armor);
        }
        for (var changed : repaired) changed.fireControl$armorChanged();
        if (!repaired.isEmpty())
            level.playSound(null, anchor, SoundEvents.IRON_GOLEM_REPAIR, SoundSource.BLOCKS, 0.8F, 1.0F);
        return repaired.size();
    }

    private static PolyArmorAccess repairAt(ServerPlayer player, InteractionHand hand, BlockPos pos, Direction face,
                                            ItemStack plate) {
        ServerLevel level = player.serverLevel();
        if (!level.mayInteract(player, pos) || !(level.getBlockEntity(pos) instanceof PolyBlockEntity block)
                || block.isRemoved()) return null;
        var armor = (PolyArmorAccess) block;
        var damage = armor.fireControl$armorDamage();
        if (damage.holes().isEmpty()) return null;
        var hit = new BlockHitResult(Vec3.atCenterOf(pos).relative(face, .5), face, pos, false);
        var event = new BlockEvent.BlockToolModificationEvent(block.getBlockState(),
                new UseOnContext(player, hand, hit), REPAIR, false);
        if (NeoForge.EVENT_BUS.post(event).isCanceled() || plate != player.getItemInHand(hand) || plate.isEmpty()
                || level.getBlockEntity(pos) != block || !damage.clearHoles()) return null;
        plate.consume(1, player);
        return armor;
    }
}

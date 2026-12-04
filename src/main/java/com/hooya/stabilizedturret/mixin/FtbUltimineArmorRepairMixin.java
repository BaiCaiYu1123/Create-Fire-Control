package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.content.armor.ArmorRepair;
import com.hooya.stabilizedturret.copypoly.PolyBlock;
import com.hooya.stabilizedturret.registry.ModItems;
import dev.ftb.mods.ftbultimine.FTBUltiminePlayerData;
import dev.ftb.mods.ftbultimine.api.shape.ShapeContext;
import net.minecraft.world.InteractionHand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "dev.ftb.mods.ftbultimine.rightclick.RightClickDispatcher", remap = false)
public abstract class FtbUltimineArmorRepairMixin {
    @Inject(method = "dispatchRightClick", at = @At("HEAD"), cancellable = true)
    private void fireControl$repairBeforeCopycatHandlers(ShapeContext context, InteractionHand hand,
                                                         FTBUltiminePlayerData data, CallbackInfoReturnable<Integer> cir) {
        var player = context.player();
        if (!(context.origState().getBlock() instanceof PolyBlock)
                || !player.getItemInHand(hand).is(ModItems.COMPOSITE_ARMOR_PLATE.get())) return;

        // Copycat handlers can claim this click as a wrench action even when no repair is needed.
        cir.setReturnValue(ArmorRepair.repair(player, hand, context.origPos(), context.face(),
                data.cachedPositions(), context.maxBlocks()));
    }
}

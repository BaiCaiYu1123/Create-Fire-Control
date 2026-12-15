package com.hooya.stabilizedturret.mixin.client;

import com.hooya.stabilizedturret.client.MountEditorScreen;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Substitute only the visual pose used by the rack's chunk model. Inventory, collisions and NBT stay live. */
@Pseudo
@Mixin(targets = "net.mcreator.myfirstmod.client.renderer.AdjustableRackModels$PosedModel", remap = false)
abstract class MianbaoRackPreviewMixin {
    @ModifyArg(method = "getModelData", index = 1, at = @At(value = "INVOKE",
        target = "Lnet/neoforged/neoforge/client/model/data/ModelData$Builder;with(Lnet/neoforged/neoforge/client/model/data/ModelProperty;Ljava/lang/Object;)Lnet/neoforged/neoforge/client/model/data/ModelData$Builder;"))
    private Object createFireControl$preview(Object original, @Local(argsOnly = true) BlockAndTintGetter level,
                                            @Local(argsOnly = true) BlockPos pos) {
        return MountEditorScreen.rackPreview(level, pos, original);
    }
}

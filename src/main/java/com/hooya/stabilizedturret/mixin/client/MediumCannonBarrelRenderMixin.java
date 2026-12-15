package com.hooya.stabilizedturret.mixin.client;

import com.hooya.stabilizedturret.client.renderer.MediumCannonBarrelRenderer;
import com.simibubi.create.content.contraptions.Contraption;
import com.simibubi.create.content.contraptions.render.ClientContraption;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import riftyboi.cbcmodernwarfare.cannon_control.contraption.MountedMediumcannonContraption;

import java.util.Set;

@Mixin(ClientContraption.class)
public abstract class MediumCannonBarrelRenderMixin {
    @Shadow @Final private Contraption contraption;
    @Unique private Set<BlockPos> createFireControl$movingBarrels;

    @Inject(method = "setupRenderLevelAndRenderedBlockEntities", at = @At("TAIL"))
    private void createFireControl$bindBarrels(CallbackInfo ci) {
        if (contraption instanceof MountedMediumcannonContraption cannon) {
            createFireControl$movingBarrels = MediumCannonBarrelRenderer.bind((ClientContraption) (Object) this, cannon);
        }
    }

    @Inject(method = "getRenderedBlocks", at = @At("RETURN"), cancellable = true)
    private void createFireControl$omitMovingBarrels(CallbackInfoReturnable<ClientContraption.RenderedBlocks> cir) {
        Set<BlockPos> moving = createFireControl$movingBarrels;
        if (moving == null || moving.isEmpty()) return;
        var original = cir.getReturnValue();
        cir.setReturnValue(new ClientContraption.RenderedBlocks(
                pos -> moving.contains(pos) ? Blocks.AIR.defaultBlockState() : original.lookup().apply(pos),
                original.positions()));
    }
}

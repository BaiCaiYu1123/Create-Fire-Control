package com.hooya.stabilizedturret.mixin;
import com.hooya.stabilizedturret.content.armor.PolyArmorImpacts;
import com.hooya.stabilizedturret.content.controller.ManagedCannonDamage;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import rbasamoyai.createbigcannons.config.CBCCfgMunitions;
import rbasamoyai.createbigcannons.munitions.ProjectileContext;
@Mixin(value=ProjectileContext.class,remap=false)
public abstract class PolyArmorExplosionQueueMixin {
    @Inject(method = "griefState", at = @At("HEAD"), cancellable = true)
    private void fireControl$protectManagedImpacts(CallbackInfoReturnable<CBCCfgMunitions.GriefState> cir) {
        if (ManagedCannonDamage.blocksTerrain()) cir.setReturnValue(CBCCfgMunitions.GriefState.NO_DAMAGE);
    }

    @Inject(method="queueExplosion",at=@At("HEAD"),cancellable=true)
    private void fireControl$noWholeBlockBlast(BlockPos pos,float power,CallbackInfo ci){
        if(PolyArmorImpacts.activeAt(((ProjectileContext)(Object)this).projectile.level(),pos))ci.cancel();
    }
}

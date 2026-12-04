package com.hooya.stabilizedturret.mixin.client;

import com.hooya.stabilizedturret.copypoly.client.PolyModel;
import com.hooya.stabilizedturret.client.armor.PolyArmorModel;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Resolve the damage geometry stored on inventory items. */
@Mixin(value=PolyModel.class,remap=false)
public abstract class PolyArmorModelMixin {
    @Inject(method="getOverrides",at=@At("RETURN"),cancellable=true)
    private void fireControl$damagedItem(CallbackInfoReturnable<ItemOverrides> cir){
        var original=cir.getReturnValue();var model=(PolyModel)(Object)this;
        cir.setReturnValue(new ItemOverrides(){
            @Override public net.minecraft.client.resources.model.BakedModel resolve(net.minecraft.client.resources.model.BakedModel base,net.minecraft.world.item.ItemStack stack,net.minecraft.client.multiplayer.ClientLevel level,net.minecraft.world.entity.LivingEntity entity,int seed){
                var damaged=PolyArmorModel.damagedItem(model,stack);return damaged!=null?damaged:original.resolve(base,stack,level,entity,seed);
            }});
    }
}

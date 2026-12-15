package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.content.cannon.MediumCannonBreechBlock;
import com.hooya.stabilizedturret.registry.ModSounds;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import riftyboi.cbcmodernwarfare.cannons.medium_cannon.breech.MediumcannonBreechBlock;

@Mixin(value = MediumcannonBreechBlock.class, remap = false)
public abstract class MediumCannonBreechSoundMixin {
    @WrapOperation(method = "onInteractWhileAssembled", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/world/level/Level;playSound(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/core/BlockPos;Lnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FF)V"))
    private void createFireControl$openingSound(Level level, Player player, BlockPos pos,
            SoundEvent sound, SoundSource source, float volume, float pitch, Operation<Void> original) {
        if ((Object) this instanceof MediumCannonBreechBlock && sound == SoundEvents.IRON_TRAPDOOR_OPEN) {
            sound = ModSounds.MEDIUM_CANNON_BREECH_OPEN.get();
            pitch = 1.0F;
        }
        original.call(level, player, pos, sound, source, volume, pitch);
    }
}

package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.content.armor.ArmorGroups;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ArmorWrenchSlotMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = "handleSetCarriedItem", at = @At("TAIL"))
    private void fireControl$refreshWrenchSelection(ServerboundSetCarriedItemPacket packet, CallbackInfo ci) {
        ArmorGroups.refreshSelection(player);
    }
}

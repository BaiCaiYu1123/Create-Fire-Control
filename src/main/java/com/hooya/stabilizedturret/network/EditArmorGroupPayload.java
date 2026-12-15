package com.hooya.stabilizedturret.network;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.armor.ArmorGroups;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record EditArmorGroupPayload(BlockPos pos, ArmorGroups.Edit edit) implements CustomPacketPayload {
    public static final Type<EditArmorGroupPayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID,"edit_armor_group"));
    public static final StreamCodec<RegistryFriendlyByteBuf,EditArmorGroupPayload> CODEC = StreamCodec.of(
        (buf,payload) -> {
            buf.writeBlockPos(payload.pos);
            buf.writeEnum(payload.edit);
        },
        buf -> new EditArmorGroupPayload(buf.readBlockPos(),buf.readEnum(ArmorGroups.Edit.class)));

    public static void handle(EditArmorGroupPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) ArmorGroups.edit(player,payload.pos,payload.edit);
        });
    }

    @Override public Type<EditArmorGroupPayload> type() { return TYPE; }
}

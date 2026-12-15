package com.hooya.stabilizedturret.network;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.client.ClientPayloadHandlers;
import com.hooya.stabilizedturret.content.loader.MzAmmo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Confirms an ammunition shortcut accepted by a loader. */
public record AmmoSelectionPayload(MzAmmo ammo) implements CustomPacketPayload {
    public static final Type<AmmoSelectionPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "ammo_selection"));
    public static final StreamCodec<RegistryFriendlyByteBuf, AmmoSelectionPayload> STREAM_CODEC = StreamCodec.of(
            (buffer, payload) -> buffer.writeEnum(payload.ammo),
            buffer -> new AmmoSelectionPayload(buffer.readEnum(MzAmmo.class)));

    public static void send(ServerPlayer player, MzAmmo ammo) {
        if (player.connection != null && player.connection.hasChannel(TYPE)) {
            PacketDistributor.sendToPlayer(player, new AmmoSelectionPayload(ammo));
        }
    }

    public static void handle(AmmoSelectionPayload payload, IPayloadContext context) {
        if (FMLEnvironment.dist == Dist.CLIENT)
            context.enqueueWork(() -> ClientPayloadHandlers.handleAmmoSelection(payload));
    }

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

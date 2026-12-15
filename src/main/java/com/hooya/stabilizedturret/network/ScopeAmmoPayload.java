package com.hooya.stabilizedturret.network;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.client.ClientPayloadHandlers;
import com.hooya.stabilizedturret.content.loader.MzAmmo;
import com.hooya.stabilizedturret.content.loader.MzLoaderAutomation.ScopeAmmo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Legacy APFSDS-only readout for clients without the selected ammunition channel. */
public record ScopeAmmoPayload(int remaining) implements CustomPacketPayload {
    public ScopeAmmoPayload {
        if (remaining < -1) throw new IllegalArgumentException("Invalid scope ammunition count");
    }

    public static final Type<ScopeAmmoPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "scope_ammo"));
    public static final StreamCodec<RegistryFriendlyByteBuf, ScopeAmmoPayload> STREAM_CODEC = StreamCodec.of(
            (buffer, payload) -> {
                buffer.writeBoolean(payload.remaining >= 0);
                if (payload.remaining >= 0) buffer.writeVarInt(payload.remaining);
            }, buffer -> {
                if (!buffer.readBoolean()) return new ScopeAmmoPayload(-1);
                int rounds = buffer.readVarInt();
                if (rounds < 0) throw new IllegalArgumentException("Negative visible ammunition count");
                return new ScopeAmmoPayload(rounds);
            });

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }

    public static void handle(ScopeAmmoPayload payload, IPayloadContext context) {
        if (FMLEnvironment.dist == Dist.CLIENT)
            context.enqueueWork(() -> ClientPayloadHandlers.handleScopeAmmo(payload));
    }

    public record Selected(ScopeAmmo ammo) implements CustomPacketPayload {
        public static final Type<Selected> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "scope_ammo_selected"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Selected> STREAM_CODEC = StreamCodec.of(
                (buffer, payload) -> {
                    MzAmmo type = payload.ammo.type();
                    buffer.writeBoolean(type != null);
                    if (type != null) {
                        buffer.writeEnum(type);
                        buffer.writeVarInt(payload.ammo.remaining());
                    }
                }, buffer -> {
                    if (!buffer.readBoolean()) return new Selected(ScopeAmmo.EMPTY);
                    return new Selected(new ScopeAmmo(buffer.readEnum(MzAmmo.class), buffer.readVarInt()));
                });

        public static void handle(Selected payload, IPayloadContext context) {
            if (FMLEnvironment.dist == Dist.CLIENT)
                context.enqueueWork(() -> ClientPayloadHandlers.handleScopeAmmo(payload));
        }

        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }
}

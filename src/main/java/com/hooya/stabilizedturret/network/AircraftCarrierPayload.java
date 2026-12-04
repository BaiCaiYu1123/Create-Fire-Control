package com.hooya.stabilizedturret.network;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.AircraftCarrierCollision;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Initial tracking data for client-side native projectile movement. */
public record AircraftCarrierPayload(int entityId, UUID entityUuid, List<UUID> bodies) implements CustomPacketPayload {
    public static final Type<AircraftCarrierPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "aircraft_carrier"));
    public static final StreamCodec<RegistryFriendlyByteBuf, AircraftCarrierPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, AircraftCarrierPayload::entityId,
            UUIDUtil.STREAM_CODEC, AircraftCarrierPayload::entityUuid,
            UUIDUtil.STREAM_CODEC.apply(ByteBufCodecs.list()), AircraftCarrierPayload::bodies,
            AircraftCarrierPayload::new);

    public static void handle(AircraftCarrierPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Entity projectile = context.player().level().getEntity(payload.entityId());
            if (projectile != null && projectile.getUUID().equals(payload.entityUuid())) {
                AircraftCarrierCollision.setBodies(projectile, Set.copyOf(payload.bodies()));
            }
        });
    }

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

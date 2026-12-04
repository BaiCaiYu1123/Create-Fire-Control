package com.hooya.stabilizedturret.network;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.FireControlSettings;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record FireControlConfigStatePayload(CompoundTag values, boolean editable) implements CustomPacketPayload {
    public static final Type<FireControlConfigStatePayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "global_config_state"));
    public static final StreamCodec<RegistryFriendlyByteBuf, FireControlConfigStatePayload> STREAM_CODEC = StreamCodec.of(
            (buffer, payload) -> { buffer.writeNbt(payload.values); buffer.writeBoolean(payload.editable); },
            buffer -> new FireControlConfigStatePayload(java.util.Objects.requireNonNull(buffer.readNbt()), buffer.readBoolean()));
    public static void handle(FireControlConfigStatePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> FireControlSettings.receiveSnapshot(payload.values, payload.editable));
    }
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }

    public record WithAirToAirHitEffect(FireControlConfigStatePayload state) implements CustomPacketPayload {
        public static final Type<WithAirToAirHitEffect> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "global_config_state_v6"));
        public static final StreamCodec<RegistryFriendlyByteBuf, WithAirToAirHitEffect> STREAM_CODEC =
                FireControlConfigStatePayload.STREAM_CODEC.map(WithAirToAirHitEffect::new, WithAirToAirHitEffect::state);

        public static void handle(WithAirToAirHitEffect payload, IPayloadContext context) {
            FireControlConfigStatePayload.handle(payload.state, context);
        }

        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record WithWeaponBlockDamage(FireControlConfigStatePayload state) implements CustomPacketPayload {
        public static final Type<WithWeaponBlockDamage> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "global_config_state_v5"));
        public static final StreamCodec<RegistryFriendlyByteBuf, WithWeaponBlockDamage> STREAM_CODEC =
                FireControlConfigStatePayload.STREAM_CODEC.map(WithWeaponBlockDamage::new, WithWeaponBlockDamage::state);

        public static void handle(WithWeaponBlockDamage payload, IPayloadContext context) {
            FireControlConfigStatePayload.handle(payload.state, context);
        }

        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record WithArmorBoreLimit(FireControlConfigStatePayload state) implements CustomPacketPayload {
        public static final Type<WithArmorBoreLimit> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "global_config_state_v4"));
        public static final StreamCodec<RegistryFriendlyByteBuf, WithArmorBoreLimit> STREAM_CODEC =
                FireControlConfigStatePayload.STREAM_CODEC.map(WithArmorBoreLimit::new, WithArmorBoreLimit::state);

        public static void handle(WithArmorBoreLimit payload, IPayloadContext context) {
            FireControlConfigStatePayload.handle(payload.state, context);
        }

        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record WithArmorLimits(FireControlConfigStatePayload state) implements CustomPacketPayload {
        public static final Type<WithArmorLimits> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "global_config_state_v3"));
        public static final StreamCodec<RegistryFriendlyByteBuf, WithArmorLimits> STREAM_CODEC =
                FireControlConfigStatePayload.STREAM_CODEC.map(WithArmorLimits::new, WithArmorLimits::state);

        public static void handle(WithArmorLimits payload, IPayloadContext context) {
            FireControlConfigStatePayload.handle(payload.state, context);
        }

        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** Older clients reject snapshots containing config keys they do not recognize. */
    public record WithMissileSmoke(FireControlConfigStatePayload state) implements CustomPacketPayload {
        public static final Type<WithMissileSmoke> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "global_config_state_v2"));
        public static final StreamCodec<RegistryFriendlyByteBuf, WithMissileSmoke> STREAM_CODEC =
                FireControlConfigStatePayload.STREAM_CODEC.map(WithMissileSmoke::new, WithMissileSmoke::state);

        public static void handle(WithMissileSmoke payload, IPayloadContext context) {
            FireControlConfigStatePayload.handle(payload.state, context);
        }

        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }
}

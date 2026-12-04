package com.hooya.stabilizedturret.network;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.ControllerTracker;
import com.hooya.stabilizedturret.content.remote.ControllerSessions;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.Nullable;

/** The server resolves the pilot's aircraft and all targets from its own radar state. */
public record AircraftRadarControlPayload(Action action, Vec3 sightDirection, @Nullable Vec3 sightOrigin) implements CustomPacketPayload {
    public enum Action {
        CYCLE_SEARCH("Search"), CYCLE_DISTANCE("Distance"), CYCLE_MODE("Mode"), LOCK("Lock"), AIM(null),
        SCAN_UP("ScanUp"), SCAN_DOWN("ScanDown"), SCAN_LEFT("ScanLeft"), SCAN_RIGHT("ScanRight"),
        TOGGLE_POWER("TogglePower"), SLEW_SCAN(null), CYCLE_TARGET("CycleTarget");

        private final @Nullable String bindingTag;

        Action(@Nullable String bindingTag) {
            this.bindingTag = bindingTag;
        }

        public @Nullable String bindingTag() {
            return bindingTag;
        }

        public boolean movesScan() {
            return switch (this) {
                case SCAN_UP, SCAN_DOWN, SCAN_LEFT, SCAN_RIGHT -> true;
                default -> false;
            };
        }
    }

    public static final Type<AircraftRadarControlPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "aircraft_radar_control"));
    public static final StreamCodec<RegistryFriendlyByteBuf, AircraftRadarControlPayload> STREAM_CODEC = StreamCodec.of(
            (buffer, payload) -> {
                buffer.writeEnum(payload.action);
                writeVec3(buffer, payload.sightDirection);
                buffer.writeBoolean(payload.sightOrigin != null);
                if (payload.sightOrigin != null) writeVec3(buffer, payload.sightOrigin);
            },
            buffer -> new AircraftRadarControlPayload(buffer.readEnum(Action.class),
                    readVec3(buffer), buffer.readBoolean() ? readVec3(buffer) : null));

    private static void writeVec3(RegistryFriendlyByteBuf buffer, Vec3 vector) {
        buffer.writeDouble(vector.x);
        buffer.writeDouble(vector.y);
        buffer.writeDouble(vector.z);
    }

    private static Vec3 readVec3(RegistryFriendlyByteBuf buffer) {
        return new Vec3(buffer.readDouble(), buffer.readDouble(), buffer.readDouble());
    }

    public static void handle(AircraftRadarControlPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            if (payload.action != Action.AIM && !ControllerSessions.hasNativeSession(player)) return;
            var controller = ControllerTracker.findForVehicle(player.level(), player.getVehicle());
            if (controller != null) controller.handleAircraftRadarInput(player, payload.action, payload.sightDirection, payload.sightOrigin);
        });
    }

    @Override
    public Type<AircraftRadarControlPayload> type() { return TYPE; }
}

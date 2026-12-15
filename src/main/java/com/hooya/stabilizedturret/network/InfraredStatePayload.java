package com.hooya.stabilizedturret.network;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.client.ClientPayloadHandlers;
import com.hooya.stabilizedturret.content.controller.InfraredGeometry;
import com.hooya.stabilizedturret.content.controller.InfraredTargeting;
import com.hooya.stabilizedturret.content.controller.MianbaoAircraftCompat;
import com.hooya.stabilizedturret.content.controller.StabilizerControllerBlockEntity;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.Nullable;

/** One server-owned HUD session for both aircraft seeker types. Only infrared accepts camera frames. */
public record InfraredStatePayload(Mode mode, int epoch, int ammo, boolean locked, long lostAt,
                                   @Nullable Vec3 target, Vec3 velocity, Vec3 aircraftOrigin, Vec3 aircraftForward,
                                   boolean aim9xSelected, int aim9xAmmo) implements CustomPacketPayload {
    public enum Mode { OFF, INFRARED_IDLE, INFRARED, RADAR }

    public boolean selected() { return mode == Mode.INFRARED || mode == Mode.RADAR; }

    public InfraredStatePayload(boolean selected, int epoch, int ammo, boolean locked, long lostAt,
                                @Nullable Vec3 target, Vec3 velocity, Vec3 aircraftOrigin, Vec3 aircraftForward,
                                boolean aim9xSelected, int aim9xAmmo) {
        this(selected ? Mode.INFRARED : Mode.OFF, epoch, ammo, locked, lostAt, target, velocity,
                aircraftOrigin, aircraftForward, aim9xSelected, aim9xAmmo);
    }
    public InfraredStatePayload(boolean selected, int epoch, int ammo, boolean locked, long lostAt,
                                @Nullable Vec3 target, Vec3 velocity, Vec3 aircraftOrigin, Vec3 aircraftForward) {
        this(selected, epoch, ammo, locked, lostAt, target, velocity, aircraftOrigin, aircraftForward, false, 0);
    }
    public InfraredStatePayload(boolean selected, int epoch, int ammo, boolean locked, long lostAt, @Nullable Vec3 target, Vec3 velocity) {
        this(selected, epoch, ammo, locked, lostAt, target, velocity, Vec3.ZERO, new Vec3(0, 0, -1));
    }
    public static final Type<InfraredStatePayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "infrared_state"));
    public static final StreamCodec<RegistryFriendlyByteBuf, InfraredStatePayload> STREAM_CODEC = StreamCodec.of(
            (buffer, payload) -> {
                buffer.writeEnum(payload.mode); buffer.writeVarInt(payload.epoch); buffer.writeVarInt(payload.ammo);
                buffer.writeBoolean(payload.locked); buffer.writeLong(payload.lostAt);
                buffer.writeBoolean(payload.target != null);
                if (payload.target != null) {
                    buffer.writeDouble(payload.target.x); buffer.writeDouble(payload.target.y); buffer.writeDouble(payload.target.z);
                }
                buffer.writeDouble(payload.velocity.x); buffer.writeDouble(payload.velocity.y); buffer.writeDouble(payload.velocity.z);
                buffer.writeDouble(payload.aircraftOrigin.x); buffer.writeDouble(payload.aircraftOrigin.y); buffer.writeDouble(payload.aircraftOrigin.z);
                buffer.writeDouble(payload.aircraftForward.x); buffer.writeDouble(payload.aircraftForward.y); buffer.writeDouble(payload.aircraftForward.z);
                buffer.writeBoolean(payload.aim9xSelected); buffer.writeVarInt(payload.aim9xAmmo);
            }, buffer -> new InfraredStatePayload(buffer.readEnum(Mode.class), buffer.readVarInt(), buffer.readVarInt(),
                    buffer.readBoolean(), buffer.readLong(), buffer.readBoolean()
                    ? new Vec3(buffer.readDouble(), buffer.readDouble(), buffer.readDouble()) : null,
                    new Vec3(buffer.readDouble(), buffer.readDouble(), buffer.readDouble()),
                    new Vec3(buffer.readDouble(), buffer.readDouble(), buffer.readDouble()),
                    new Vec3(buffer.readDouble(), buffer.readDouble(), buffer.readDouble()), buffer.readBoolean(), buffer.readVarInt()));

    public static InfraredStatePayload inactive() {
        return new InfraredStatePayload(false, 0, 0, false, Long.MIN_VALUE, null, Vec3.ZERO);
    }
    public static InfraredStatePayload from(@Nullable StabilizerControllerBlockEntity controller) {
        if (controller == null || controller.isRemoved()) return inactive();
        var weapon = controller.getSelectedAircraftWeapon();
        boolean enabled = controller.isAircraftSeekerEnabled();
        boolean infrared = controller.isInfraredWeaponSelected();
        boolean aim9xSelected = infrared && weapon == MianbaoAircraftCompat.WeaponType.AIM_9X;
        int aim9xAmmo = controller.getAircraftAmmoCount(MianbaoAircraftCompat.WeaponType.AIM_9X);
        int ammo = aim9xSelected ? aim9xAmmo : infrared || enabled ? controller.getAircraftAmmoCount(weapon) : 0;
        Vec3 origin = controller.getInfraredAircraftOrigin(), forward = controller.getInfraredAircraftForward();
        int epoch = controller.getInfraredSelectionEpoch();
        if (enabled && MianbaoAircraftCompat.isRadarGuided(weapon)) {
            var contact = controller.getRadarSeekerContact();
            boolean locked = contact != null && InfraredGeometry.inRadarView(origin, forward, contact.center());
            return new InfraredStatePayload(Mode.RADAR, epoch, ammo, locked, Long.MIN_VALUE,
                    locked ? contact.center() : null, locked ? contact.velocity() : Vec3.ZERO,
                    origin, forward, false, aim9xAmmo);
        }
        Mode mode = !infrared ? Mode.OFF : enabled ? Mode.INFRARED : Mode.INFRARED_IDLE;
        var track = enabled ? InfraredTargeting.target(controller) : null;
        return new InfraredStatePayload(mode, epoch, ammo, track != null,
                enabled ? InfraredTargeting.lostAt(controller) : Long.MIN_VALUE,
                enabled ? InfraredTargeting.displayTarget(controller) : null, track == null ? Vec3.ZERO : track.velocity(),
                origin, forward, aim9xSelected, aim9xAmmo);
    }
    public static void handle(InfraredStatePayload payload, IPayloadContext context) {
        if (FMLEnvironment.dist == Dist.CLIENT) context.enqueueWork(() -> ClientPayloadHandlers.handleInfrared(payload));
    }
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

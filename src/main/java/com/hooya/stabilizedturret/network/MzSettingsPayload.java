package com.hooya.stabilizedturret.network;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.RemoteControllerCompat;
import com.hooya.stabilizedturret.content.loader.CannonAutoLoader;
import net.minecraft.world.level.block.entity.BlockEntity;
import com.hooya.stabilizedturret.content.loader.MzShortcut;
import com.hooya.stabilizedturret.content.loader.MzAmmo;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.ArrayList;
import java.util.List;

/** Server supplies connection indicators on open. Only discovered mappings are writable. */
public record MzSettingsPayload(BlockPos pos, boolean keyboard, boolean advanced, boolean initialize,
                                List<MzShortcut> rows) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<MzSettingsPayload> TYPE = new CustomPacketPayload.Type<>(
            ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "mz_settings"));
    public static final StreamCodec<RegistryFriendlyByteBuf, MzSettingsPayload> CODEC =
            StreamCodec.of(MzSettingsPayload::write, MzSettingsPayload::read);

    private static void write(RegistryFriendlyByteBuf buf, MzSettingsPayload payload) {
        buf.writeBlockPos(payload.pos);
        buf.writeBoolean(payload.keyboard);
        buf.writeBoolean(payload.advanced);
        buf.writeBoolean(payload.initialize);
        buf.writeByte(payload.rows.size());
        for (var row : payload.rows) {
            buf.writeEnum(row.ammo());
            buf.writeUtf(row.keyboard(), 32);
            buf.writeUtf(row.advanced(), 32);
        }
    }

    private static MzSettingsPayload read(RegistryFriendlyByteBuf buf) {
        var pos = buf.readBlockPos();
        boolean keyboard = buf.readBoolean();
        boolean advanced = buf.readBoolean();
        boolean initialize = buf.readBoolean();
        int count = buf.readUnsignedByte();
        if (count > MzAmmo.TYPES.size()) throw new io.netty.handler.codec.DecoderException("Invalid MZ shortcut count");
        List<MzShortcut> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            rows.add(new MzShortcut(buf.readEnum(MzAmmo.class), buf.readUtf(32), buf.readUtf(32)));
        }
        return new MzSettingsPayload(pos, keyboard, advanced, initialize, List.copyOf(rows));
    }

    public static void open(ServerPlayer player, CannonAutoLoader loader) {
        if (loader instanceof BlockEntity block && C2SWriteAuthorization.canEditNearby(player, block))
            PacketDistributor.sendToPlayer(player, new MzSettingsPayload(loader.getBlockPos(),
                    loader.selection().connected(RemoteControllerCompat.Type.WIRELESS), loader.selection().connected(RemoteControllerCompat.Type.ADVANCED), false, loader.selection().shortcuts()));
    }

    public static void apply(MzSettingsPayload packet, IPayloadContext context) {
        if (context.player() instanceof ServerPlayer player && player.level().hasChunkAt(packet.pos)
                && player.level().getBlockEntity(packet.pos) instanceof BlockEntity block
                && block instanceof CannonAutoLoader loader
                && C2SWriteAuthorization.canEditNearby(player, block)) {
            if (packet.initialize) {
                loader.selection().initializeAmmoList();
                open(player, loader);
            } else loader.selection().setShortcuts(packet.rows);
        }
    }

    @Override public CustomPacketPayload.Type<?> type() { return TYPE; }
}

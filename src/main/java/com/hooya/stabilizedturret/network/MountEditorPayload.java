package com.hooya.stabilizedturret.network;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Dimensions;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineAdjustment;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** 服务端开启时下发原姿态，客户端仅在确认时回传新姿态。 */
public record MountEditorPayload(BlockPos pos, long session, FoldingMagazineAdjustment pose, Dimensions dimensions) implements CustomPacketPayload {
    public static final Type<MountEditorPayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "mount_editor"));
    public static final StreamCodec<FriendlyByteBuf, MountEditorPayload> CODEC = StreamCodec.of(
        (buf, packet) -> {
            var p = packet.pose;
            var q = p.rotation();
            buf.writeBlockPos(packet.pos);
            buf.writeLong(packet.session);
            buf.writeShort(p.heightTenths()).writeShort(p.forwardTenths()).writeShort(p.rightTenths());
            buf.writeDouble(q.x()).writeDouble(q.y()).writeDouble(q.z()).writeDouble(q.w());
            buf.writeByte(p.scaleUnits()).writeByte(p.mirrorAxes());
            buf.writeByte(packet.dimensions.width()).writeShort(packet.dimensions.fixedTenths());
        },
        buf -> new MountEditorPayload(buf.readBlockPos(), buf.readLong(),
            new FoldingMagazineAdjustment(buf.readShort(), buf.readShort(), buf.readShort(),
                new FoldingMagazineAdjustment.Rotation(buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble()),
                buf.readUnsignedByte(), buf.readUnsignedByte()), new Dimensions(buf.readUnsignedByte(), buf.readUnsignedShort())));

    @Override public Type<MountEditorPayload> type() { return TYPE; }
}

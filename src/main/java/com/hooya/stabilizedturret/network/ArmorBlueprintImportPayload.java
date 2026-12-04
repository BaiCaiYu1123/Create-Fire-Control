package com.hooya.stabilizedturret.network;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.client.armor.ArmorEditorEvents;
import com.hooya.stabilizedturret.content.armor.ArmorGroupMenu;
import com.hooya.stabilizedturret.content.armor.ArmorMeshMenu;
import com.hooya.stabilizedturret.copypoly.PolyMenu;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.List;

public record ArmorBlueprintImportPayload(int menu, BlockPos alignment, BlockPos size, List<BlockPos> cells,
                                          int[] graph) implements CustomPacketPayload {
    public static final Type<ArmorBlueprintImportPayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "armor_blueprint_import"));
    private static final int MAX_GRAPH = PolyShape.maxPacked(new ShapeBounds(32, 16, 16));
    private static final StreamCodec<ByteBuf, List<BlockPos>> CELLS =
        BlockPos.STREAM_CODEC.apply(ByteBufCodecs.list(ArmorGroupMenu.MAX_BLOCKS));
    public static final StreamCodec<RegistryFriendlyByteBuf, ArmorBlueprintImportPayload> CODEC = StreamCodec.of(
        (buf, payload) -> {
            buf.writeVarInt(payload.menu);
            buf.writeBlockPos(payload.alignment);
            buf.writeBlockPos(payload.size);
            CELLS.encode(buf, payload.cells);
            buf.writeVarIntArray(payload.graph);
        },
        buf -> new ArmorBlueprintImportPayload(buf.readVarInt(), buf.readBlockPos(), buf.readBlockPos(),
            CELLS.decode(buf), buf.readVarIntArray(MAX_GRAPH)));

    public static void handle(ArmorBlueprintImportPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            var menu = player.containerMenu;
            if (menu.containerId != payload.menu) return;
            try {
                if (!menu.stillValid(player)) throw new IllegalArgumentException("permission");
                var bounds = new ShapeBounds(payload.size.getX(), payload.size.getY(), payload.size.getZ());
                var draft = PolyShape.fromPacked(payload.graph, bounds);
                switch (menu) {
                    case PolyMenu poly -> ArmorGroupMenu.openBlueprint(player, poly.pos, poly.revision,
                        payload.alignment, draft, payload.cells);
                    case ArmorMeshMenu mesh -> ArmorGroupMenu.openBlueprint(player, mesh.pos, mesh.revision,
                        payload.alignment, draft, payload.cells);
                    default -> throw new IllegalArgumentException("permission");
                }
            } catch (IllegalArgumentException rejected) {
                PacketDistributor.sendToPlayer(player, new Rejected(payload.menu, rejected.getMessage()));
            }
        });
    }

    @Override public Type<ArmorBlueprintImportPayload> type() { return TYPE; }

    public record Rejected(int menu, String error) implements CustomPacketPayload {
        public static final Type<Rejected> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "armor_blueprint_import_rejected"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Rejected> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeVarInt(payload.menu);
                buf.writeUtf(payload.error, 64);
            },
            buf -> new Rejected(buf.readVarInt(), buf.readUtf(64)));

        public static void handle(Rejected payload, IPayloadContext context) {
            context.enqueueWork(() -> ArmorEditorEvents.blueprintImportRejected(payload.menu, payload.error));
        }

        @Override public Type<Rejected> type() { return TYPE; }
    }
}

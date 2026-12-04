package com.hooya.stabilizedturret.content.bearing.custom;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.AutoDefenseDisplayBindingHandler;
import com.hooya.stabilizedturret.content.controller.StabilizerBindingHandler;
import com.simibubi.create.AllItems;
import dev.ryanhcode.sable.Sable;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Handles the same attachment frame even when vanilla selected a contraption in front of it. */
public record CustomBearingBindingPayload(int entityId, InteractionHand hand) implements CustomPacketPayload {
    static final Type<CustomBearingBindingPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "bind_custom_bearing"));
    static final StreamCodec<RegistryFriendlyByteBuf, CustomBearingBindingPayload> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeVarInt(payload.entityId());
                buf.writeEnum(payload.hand());
            }, buf -> new CustomBearingBindingPayload(buf.readVarInt(), buf.readEnum(InteractionHand.class)));

    @Override public Type<CustomBearingBindingPayload> type() { return TYPE; }

    static void handle(CustomBearingBindingPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && player.level().getEntity(payload.entityId()) instanceof CustomBearingEntity bearing) {
                bind(player, bearing, payload.hand());
            }
        });
    }

    static InteractionResult bind(ServerPlayer player, CustomBearingEntity bearing, InteractionHand hand) {
        if (bearing.isRemoved() || !CustomBearings.mayEdit(player, bearing)) return InteractionResult.PASS;
        var stack = player.getItemInHand(hand);
        boolean flightTool = CustomBearings.isToolGun(stack);
        if (!flightTool && !AllItems.WRENCH.isIn(stack)) return InteractionResult.PASS;

        double reach = player.blockInteractionRange();
        var origin = Sable.HELPER.getEyePositionInterpolated(player, 1);
        var end = origin.add(player.getLookAngle().scale(reach + .15));
        var obstruction = player.level().clip(new ClipContext(
                origin, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        if (bearing.clipBindingFrame(origin, end, obstruction, 1) == null) {
            return InteractionResult.PASS;
        }

        if (flightTool) {
            var point = bearing.cell().getCenter().relative(bearing.facing().getOpposite(), .5);
            var hit = new BlockHitResult(point, bearing.facing(), bearing.cell(), false);
            return CustomBearingFlightController.useToolGun(new UseOnContext(player, hand, hit), bearing.controller());
        }
        return StabilizerBindingHandler.bindCustomBearing(player, bearing)
                || AutoDefenseDisplayBindingHandler.bindCustomBearing(player, bearing) ? InteractionResult.CONSUME : InteractionResult.PASS;
    }
}

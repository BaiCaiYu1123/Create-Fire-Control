package com.hooya.stabilizedturret.client.renderer;

import com.hooya.stabilizedturret.compat.yuushya.YuushyaCannonRecoilAnimation;
import com.hooya.stabilizedturret.content.cannon.RecoilingBreechBlockEntity;
import com.hooya.stabilizedturret.content.cannon.RecoilingBreechBlockEntity.BarrelModel;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.simibubi.create.content.contraptions.render.ClientContraption;
import net.createmod.catnip.render.CachedBuffers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import riftyboi.cbcmodernwarfare.cannon_control.contraption.MountedMediumcannonContraption;
import riftyboi.cbcmodernwarfare.cannons.medium_cannon.MediumcannonBarrelBlock;
import riftyboi.cbcmodernwarfare.cannons.medium_cannon.MediumcannonBlock;
import riftyboi.cbcmodernwarfare.cannons.medium_cannon.recoil_barrel.MediumcannonRecoilBarrelBlock;
import riftyboi.cbcmodernwarfare.cannons.medium_cannon.recoil_barrel.MediumcannonRecoilBarrelBlockEntity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

public final class MediumCannonBarrelRenderer {
    private MediumCannonBarrelRenderer() {}

    /** Run once per render-world rebuild, including old contraptions and resource reloads. */
    public static Set<BlockPos> bind(ClientContraption client, MountedMediumcannonContraption cannon) {
        BlockPos origin = cannon.getStartPos();
        if (origin == null || !(client.getBlockEntity(origin) instanceof RecoilingBreechBlockEntity breech)) {
            return Set.of();
        }

        // CBC-MW can already own some or all segments through its spring renderer / Flywheel visual.
        Set<BlockPos> owned = new HashSet<>();
        for (BlockPos pos : cannon.getBlocks().keySet()) {
            if (client.getBlockEntity(pos) instanceof MediumcannonRecoilBarrelBlockEntity spring) {
                for (BlockPos relative : spring.toAnimate.keySet()) owned.add(pos.offset(relative));
            }
        }
        var models = new ArrayList<BarrelModel>();
        Set<BlockPos> hidden = new HashSet<>();
        for (var info : cannon.getBlocks().values()) {
            BlockPos pos = info.pos();
            BlockState state = info.state();
            if (pos.equals(origin) || owned.contains(pos)
                    || !(state.getBlock() instanceof MediumcannonBlock block)
                    || block.isBreechMechanism(state) || state.getRenderShape() != RenderShape.MODEL) continue;
            if (block instanceof MediumcannonBarrelBlock barrel) {
                state = barrel.getMovingState(state);
            } else if (block instanceof MediumcannonRecoilBarrelBlock spring) {
                // A detached spring uses its full, visible model.
                state = spring.getStationaryState(state);
            } else if (client.getBlockEntity(pos) instanceof YuushyaCannonRecoilAnimation) {
                continue;
            }
            models.add(new BarrelModel(pos.subtract(origin), state));
            hidden.add(pos);
        }
        breech.setBarrelModels(models);
        return Set.copyOf(hidden);
    }

    /** The caller draws the moving breech in this same pose, before applying its opening transform. */
    static void applyRecoil(RecoilingBreechBlockEntity breech, float partialTick, PoseStack poses,
                            VertexConsumer vertices, int light) {
        Direction direction = breech.stabilizedTurret$getRecoilDirection();
        float distance = breech.stabilizedTurret$getRecoilOffset(partialTick);
        poses.translate(-direction.getStepX() * distance, -direction.getStepY() * distance,
                -direction.getStepZ() * distance);
        for (BarrelModel model : breech.barrelModels()) {
            BlockPos offset = model.offset();
            poses.pushPose();
            poses.translate(offset.getX(), offset.getY(), offset.getZ());
            CachedBuffers.block(model.state()).light(light).renderInto(poses, vertices);
            poses.popPose();
        }
    }
}

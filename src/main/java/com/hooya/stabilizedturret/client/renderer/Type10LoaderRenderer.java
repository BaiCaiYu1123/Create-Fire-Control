package com.hooya.stabilizedturret.client.renderer;

import com.hooya.stabilizedturret.content.loader.Type10LoaderBlockEntity;
import com.hooya.stabilizedturret.content.loader.MzAmmo;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import software.bernie.geckolib.util.RenderUtil;
import java.util.EnumMap;
import java.util.Map;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;

public final class Type10LoaderRenderer extends LoaderRenderer<Type10LoaderBlockEntity> {
    private final Map<MzAmmo, ItemStack> models = new EnumMap<>(MzAmmo.class);

    public Type10LoaderRenderer(BlockEntityRendererProvider.Context context) {
        super(new Type10LoaderModel());
    }

    @Override
    public boolean shouldRenderOffScreen(Type10LoaderBlockEntity loader) { return true; }

    @Override
    protected void rotateBlock(Direction facing, PoseStack poseStack) { }

    @Override
    public void preRender(PoseStack poseStack, Type10LoaderBlockEntity loader, BakedGeoModel model,
                          MultiBufferSource buffers, VertexConsumer vertices, boolean reRender,
                          float partialTick, int light, int overlay, int colour) {
        super.preRender(poseStack, loader, model, buffers, vertices, reRender,
                partialTick, light, overlay, colour);
        Direction facing = loader.getBlockState().getValue(HorizontalDirectionalBlock.FACING);
        poseStack.mulPose(Axis.YP.rotationDegrees(switch (facing) {
            case NORTH -> 180.0F;
            case WEST -> -90.0F;
            case EAST -> 90.0F;
            default -> 0.0F;
        }));
    }

    @Override
    public void renderRecursively(PoseStack poseStack, Type10LoaderBlockEntity loader, GeoBone bone,
                                  RenderType renderType, MultiBufferSource buffers, VertexConsumer vertices,
                                  boolean reRender, float partialTick, int light, int overlay, int colour) {
        for (int i = 0; i < Type10LoaderModel.SHELL_BONES.length; i++) {
            if (!Type10LoaderModel.SHELL_BONES[i].equals(bone.getName())) continue;
            MzAmmo ammo = loader.ammoAt(i);
            if (ammo == null) return;
            if (ammo != MzAmmo.STANDARD) {
                ItemStack stack = models.computeIfAbsent(ammo, MzAmmo::stack);
                if (!stack.isEmpty()) {
                    if (!reRender && bone.getScaleX() > 0.001f) {
                        poseStack.pushPose();
                        RenderUtil.prepMatrixForBone(poseStack, bone);
                        RenderUtil.translateToPivotPoint(poseStack, bone);
                        fitCartridge(poseStack, ammo);
                        Minecraft.getInstance().getItemRenderer().renderStatic(stack, ItemDisplayContext.NONE,
                                light, overlay, poseStack, buffers, loader.getLevel(), i);
                        poseStack.popPose();
                    }
                    return;
                }
            }
            break;
        }
        super.renderRecursively(poseStack, loader, bone, renderType, buffers, vertices,
                reRender, partialTick, light, overlay, colour);
    }

    private static void fitCartridge(PoseStack pose, MzAmmo ammo) {
        // The authored shell base is 7.625 pixels below its pivot in bone-local Y.
        pose.translate(-0.01 / 16, -7.625 / 16, 0);
        float scale = ammo == MzAmmo.ANNIHILATION ? 1f : 0.45f;
        pose.scale(scale, scale, scale);
        pose.translate(0, 0.5, 0);
    }
}

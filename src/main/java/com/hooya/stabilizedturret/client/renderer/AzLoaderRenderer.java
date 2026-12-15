package com.hooya.stabilizedturret.client.renderer;

import com.hooya.stabilizedturret.content.loader.AzLoaderBlockEntity;
import com.hooya.stabilizedturret.content.loader.MzAmmo;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import software.bernie.geckolib.util.RenderUtil;
import java.util.EnumMap;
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

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public class AzLoaderRenderer extends LoaderRenderer<AzLoaderBlockEntity> {
    private static final Map<String, Integer> SLOT_BONE_INDEX = new HashMap<>();
    private final Map<MzAmmo, ItemStack> roundModels = new EnumMap<>(MzAmmo.class);
    private static final Set<String> CASING_BONES = Set.of(AzLoaderModel.CASING_BONES);

    static {
        for (int i = 0; i < AzLoaderModel.SHELL_BONES.length; i++) {
            SLOT_BONE_INDEX.put(AzLoaderModel.SHELL_BONES[i], i);
            SLOT_BONE_INDEX.put(AzLoaderModel.PROP_CHARGE_BONES[i], i);
        }
    }

    public AzLoaderRenderer(BlockEntityRendererProvider.Context context) {
        super(new AzLoaderModel());
    }

    @Override
    protected void rotateBlock(Direction facing, PoseStack poseStack) {
    }

    @Override
    public void preRender(PoseStack poseStack, AzLoaderBlockEntity animatable, BakedGeoModel model,
                          MultiBufferSource bufferSource, VertexConsumer buffer, boolean isReRender,
                          float partialTick, int packedLight, int packedOverlay, int colour) {
        super.preRender(poseStack, animatable, model, bufferSource, buffer, isReRender,
                partialTick, packedLight, packedOverlay, colour);
        Direction facing = animatable.getBlockState().getValue(HorizontalDirectionalBlock.FACING);
        float yaw = switch (facing) {
            case NORTH -> 180.0F;
            case SOUTH -> 0.0F;
            case WEST -> -90.0F;
            case EAST -> 90.0F;
            default -> 0.0F;
        };
        poseStack.mulPose(Axis.YP.rotationDegrees(yaw));
        poseStack.translate(-AzLoaderModel.CENTER_X / 16.0, 0.0,
                -AzLoaderModel.CENTER_Z / 16.0);
    }

    @Override
    public void renderRecursively(PoseStack poseStack, AzLoaderBlockEntity animatable, GeoBone bone,
                                  RenderType renderType, MultiBufferSource bufferSource,
                                  VertexConsumer buffer, boolean isReRender, float partialTick,
                                  int packedLight, int packedOverlay, int colour) {
        if (bone.getName().startsWith("Armor-piercing_projectile_placement")
                || bone.getName().startsWith("Placement_of_propellant")) {
            bone.setHidden(false);
        }
        Integer slot = SLOT_BONE_INDEX.get(bone.getName());
        if (slot != null) {
            MzAmmo ammo = animatable.ammoAt(slot);
            if (ammo == null) return;
            if (ammo != MzAmmo.STANDARD && bone.getName().equals(AzLoaderModel.SHELL_BONES[slot])) {
                ItemStack round = roundModels.computeIfAbsent(ammo,
                        type -> BuiltInRegistries.ITEM.get(type.round).getDefaultInstance());
                if (!round.isEmpty()) {
                    if (!isReRender && bone.getScaleX() > 0.001f) {
                        poseStack.pushPose();
                        RenderUtil.prepMatrixForBone(poseStack, bone);
                        RenderUtil.translateToPivotPoint(poseStack, bone);
                        poseStack.translate(-0.01 / 16, -7.475 / 16, -1.0 / 16);
                        MzLoaderRenderer.fitProjectile(poseStack, ammo);
                        Minecraft.getInstance().getItemRenderer().renderStatic(round, ItemDisplayContext.NONE,
                                packedLight, packedOverlay, poseStack, bufferSource, animatable.getLevel(), slot);
                        poseStack.popPose();
                    }
                    return;
                }
            }
        }
        if (CASING_BONES.contains(bone.getName())) {
            bone.setHidden(false);
        }
        super.renderRecursively(poseStack, animatable, bone, renderType, bufferSource, buffer,
                isReRender, partialTick, packedLight, packedOverlay, colour);
    }
}

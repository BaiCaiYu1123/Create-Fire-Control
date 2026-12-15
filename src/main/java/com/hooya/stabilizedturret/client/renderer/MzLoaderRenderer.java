package com.hooya.stabilizedturret.client.renderer;

import com.hooya.stabilizedturret.content.loader.MzAmmo;
import com.hooya.stabilizedturret.content.loader.MzLoaderBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.util.RenderUtil;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

public class MzLoaderRenderer extends LoaderRenderer<MzLoaderBlockEntity> {
    /** Map shell/propellant bone name -> rack slot index, for render-time hiding. */
    private final Map<String, Integer> slotBoneIndex = new HashMap<>();
    private final Map<MzAmmo, ItemStack> roundModels = new EnumMap<>(MzAmmo.class);
    private final MzLoaderModel loaderModel;
    private final boolean updated;

    public MzLoaderRenderer(BlockEntityRendererProvider.Context context) {
        this(context, false);
    }

    public MzLoaderRenderer(BlockEntityRendererProvider.Context context, boolean updated) {
        super(new MzLoaderModel(updated));
        this.updated = updated;
        loaderModel = (MzLoaderModel) getGeoModel();
        for (int i = 0; i < MzLoaderBlockEntity.MAX_LOADED; i++) {
            slotBoneIndex.put(loaderModel.shellBone(i), i);
            slotBoneIndex.put(loaderModel.propellantBone(i), i);
        }
    }

    /** GeckoLib's facing rotation is handled manually in preRender (around the model's center). */
    @Override
    protected void rotateBlock(Direction facing, PoseStack poseStack) {
    }

    @Override
    public void preRender(PoseStack poseStack, MzLoaderBlockEntity animatable, BakedGeoModel model,
                          MultiBufferSource bufferSource, VertexConsumer buffer, boolean isReRender,
                          float partialTick, int packedLight, int packedOverlay, int colour) {
        super.preRender(poseStack, animatable, model, bufferSource, buffer, isReRender,
                partialTick, packedLight, packedOverlay, colour);
        // Rotate the model around the lower roulette's center, then place that center on the
        // block's horizontal center. The protruding rear lift is intentionally ignored.
        // GeckoLib already put the model origin at the block center, so
        // mulPose + translate(-CENTER/16) maps model point v to R(v - CENTER/16) + (0.5, 0.5),
        // which keeps the model's middle exactly on the collision box for every placement direction.
        Direction facing = animatable.getBlockState().getValue(HorizontalDirectionalBlock.FACING);
        float yaw = switch (facing) {
            case NORTH -> 180.0F;
            case SOUTH -> 0.0F;
            case WEST -> -90.0F;
            case EAST -> 90.0F;
            default -> 0.0F;
        };
        poseStack.mulPose(Axis.YP.rotationDegrees(yaw));
        if (!updated) poseStack.translate(-MzLoaderModel.CENTER_X / 16.0, 0.0, -MzLoaderModel.CENTER_Z / 16.0);
    }

    /**
     * Force-hide shell bodies / propellants of empty slots at the moment they are rendered.
     * This cannot be undone by GeckoLib's bone snapshot resets after an animation finishes.
     */
    @Override
    public void renderRecursively(PoseStack poseStack, MzLoaderBlockEntity animatable, GeoBone bone,
                                  RenderType renderType, MultiBufferSource bufferSource,
                                  VertexConsumer buffer, boolean isReRender, float partialTick,
                                  int packedLight, int packedOverlay, int colour) {
        Integer slot = slotBoneIndex.get(bone.getName());
        if (slot != null) {
            MzAmmo ammo = animatable.ammoAt(slot);
            if (ammo == null) return;
            if (ammo != MzAmmo.STANDARD && bone.getName().equals(loaderModel.shellBone(slot))) {
                ItemStack round = roundModels.computeIfAbsent(ammo,
                        type -> BuiltInRegistries.ITEM.get(type.round).getDefaultInstance());
                if (!round.isEmpty()) {
                    if (!isReRender && bone.getScaleX() > 0.001f) {
                        poseStack.pushPose();
                        RenderUtil.prepMatrixForBone(poseStack, bone);
                        fitRound(poseStack, ammo, updated);
                        Minecraft.getInstance().getItemRenderer().renderStatic(round, ItemDisplayContext.NONE,
                                packedLight, packedOverlay, poseStack, bufferSource, animatable.getLevel(), slot);
                        poseStack.popPose();
                    }
                    return;
                }
            }
        }
        super.renderRecursively(poseStack, animatable, bone, renderType, bufferSource, buffer,
                isReRender, partialTick, packedLight, packedOverlay, colour);
    }

    // All shell bones use the same base plane. The item renderer centers on (8,8,8)
    // and the tips point along -Z. Anchor the base and keep the item's aspect ratio.
    static void fitRound(PoseStack pose, MzAmmo ammo, boolean updated) {
        if (updated) pose.translate(0.2 / 16, 1.2 / 16, 15.06327 / 16);
        else pose.translate(-0.01699 / 16, 0.975 / 16, 0.85789 / 16);
        fitProjectile(pose, ammo);
    }

    static void fitProjectile(PoseStack pose, MzAmmo ammo) {
        float baseZ = switch (ammo) {
            case APFSDS -> 26.5f;
            case ANNIHILATION -> 24.725f;
            case APHE -> 13;
            default -> 13.5f;
        };
        // Fit the original 3.5 px wide, 13.75 px long envelope without stretching short rounds.
        float scale = switch (ammo) {
            case APFSDS -> 13.75f / 24;
            case ANNIHILATION -> 13.75f / 16.75f;
            case APDS -> 3.25f / 4;
            default -> 3.25f / 6;
        };
        pose.mulPose(Axis.XP.rotationDegrees(90));
        pose.scale(scale, scale, scale);
        pose.translate(0, 0, (8 - baseZ) / 16);
    }
}

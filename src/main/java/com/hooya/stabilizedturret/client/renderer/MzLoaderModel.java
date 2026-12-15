package com.hooya.stabilizedturret.client.renderer;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.loader.MzLoaderBlockEntity;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.model.GeoModel;

public class MzLoaderModel extends GeoModel<MzLoaderBlockEntity> {
    private final boolean updated;
    private final ResourceLocation geometry;
    private final ResourceLocation texture;
    private final ResourceLocation animation;

    /** Bind rotation (degrees) of the rack drum bone "1" in the model; keeps the rest pose aligned. */
    public static final float WHEEL_BIND_DEG = 105.0f;
    public static final float NEW_WHEEL_BIND_DEG = -15.0f;
    private static final float NEW_SPENT_CASE_Y = -3.0f;

    /**
     * Horizontal center of the lower roulette/drum in model pixels. The rear loading rod,
     * slider, chain and lift assembly deliberately do not participate in this measurement.
     * Their asymmetric overhang previously shifted the all-geometry bbox center to -14.68315,
     * leaving the actual drum center 1.31685 pixels forward of the block center.
     */
    public static final double CENTER_X = 0.0;
    public static final double CENTER_Z = -16.0;

    public static final String[] SHELL_BONES = {
            "APFSDS3",
            "APFSDS19",
            "APFSDS17",
            "APFSDS16",
            "APFSDS15",
            "APFSDS14",
            "APFSDS13",
            "APFSDS12",
            "APFSDS11",
            "APFSDS10",
            "APFSDS9",
            "APFSDS8",
            "APFSDS7",
            "APFSDS6",
            "APFSDS5",
            "APFSDS4",
            "APFSDS2",
            "APFSDS26",
            "APFSDS25",
            "APFSDS24",
            "APFSDS23",
            "APFSDS22",
            "APFSDS21",
            "APFSDS20"
    };

    public static final String[] PROP_CHARGE_BONES = {
            "Propellant",
            "Propellant18",
            "Propellant16",
            "Propellant15",
            "Propellant14",
            "Propellant13",
            "Propellant12",
            "Propellant11",
            "Propellant10",
            "Propellant9",
            "Propellant8",
            "Propellant7",
            "Propellant6",
            "Propellant5",
            "Propellant4",
            "Propellant3",
            "Propellant2",
            "Propellant25",
            "Propellant24",
            "Propellant23",
            "Propellant22",
            "Propellant21",
            "Propellant20",
            "Propellant19"
    };

    MzLoaderModel(boolean updated) {
        this.updated = updated;
        String name = updated ? "mz_loader_new" : "mz_loader";
        geometry = ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "geo/" + name + ".geo.json");
        texture = ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "textures/block/" + name + ".png");
        animation = ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "animations/" + name + ".animation.json");
    }

    String shellBone(int slot) {
        return updated ? "mz_shell_" + (slot + 1) : SHELL_BONES[slot];
    }

    String propellantBone(int slot) {
        return updated ? "mz_charge_" + (slot + 1) : PROP_CHARGE_BONES[slot];
    }

    @Override
    public ResourceLocation getModelResource(MzLoaderBlockEntity animatable) {
        return geometry;
    }

    @Override
    public ResourceLocation getTextureResource(MzLoaderBlockEntity animatable) {
        return texture;
    }

    @Override
    public ResourceLocation getAnimationResource(MzLoaderBlockEntity animatable) {
        return animation;
    }

    @Override
    public void handleAnimations(MzLoaderBlockEntity loader, long id,
                                 AnimationState<MzLoaderBlockEntity> state, float partialTick) {
        loader.sampleAnimationTime(partialTick);
        super.handleAnimations(loader, id, state, partialTick);
    }

    @Override
    public void setCustomAnimations(
            MzLoaderBlockEntity animatable,
            long instanceId,
            AnimationState<MzLoaderBlockEntity> animationState
    ) {
        super.setCustomAnimations(animatable, instanceId, animationState);
        int slots = animatable.getSlots();
        int spentCaseSlots = animatable.getSpentCaseSlots();
        int animatedSlot = animatable.isBusy() ? animatable.activeSlot() : -1;
        for (int i = 0; i < SHELL_BONES.length; i++) {
            // The casing stays visible even when its round has been transferred.
            boolean visible = (slots & (1 << i)) != 0;
            getBone(shellBone(i)).ifPresent(bone -> bone.setHidden(!visible));
            getBone(propellantBone(i)).ifPresent(bone -> bone.setHidden(!visible));
            if (updated && i != animatedSlot) {
                float y = (spentCaseSlots & (1 << i)) != 0 ? NEW_SPENT_CASE_Y : 0.0f;
                getBone("mz_casing_" + (i + 1)).ifPresent(bone -> {
                    // Reapply the resting pose because block entities share the baked bones.
                    bone.setPosX(0.0f);
                    bone.setPosY(y);
                    bone.setPosZ(0.0f);
                    bone.setScaleX(1.0f);
                    bone.setScaleY(1.0f);
                    bone.setScaleZ(1.0f);
                });
            }
        }
        // Absolute rotation prevents drift across wraps and consecutive cycles.
        float wheelDeg = (updated ? NEW_WHEEL_BIND_DEG : WHEEL_BIND_DEG) + animatable.getWheelIndex() * 15.0f
                + animatable.getWheelSwingDegrees();
        float wheelRot = (float) -Math.toRadians(wheelDeg);
        getBone("1").ifPresent(bone -> bone.setRotY(wheelRot));
    }
}

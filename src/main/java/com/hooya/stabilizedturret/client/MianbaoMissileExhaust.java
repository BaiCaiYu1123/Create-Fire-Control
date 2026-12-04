package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.FireControlSettings;
import com.hooya.stabilizedturret.content.controller.MianbaoAircraftCompat;
import com.mojang.blaze3d.vertex.PoseStack;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.IntUnaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

/** Keeps the visual settings and proxy poses in fire control, with a fallback for older Mianbao builds. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class MianbaoMissileExhaust {
    private static Access access;

    private MianbaoMissileExhaust() {}

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> access = bind());
    }

    private static Access bind() {
        try {
            Class<?> api = Class.forName("net.mcreator.myfirstmod.api.MissileExhaustApi");
            var lookup = MethodHandles.publicLookup();
            var setter = lookup.findStatic(api, "setRibbonSmokeEnabled",
                    MethodType.methodType(void.class, BooleanSupplier.class));
            var submit = lookup.findStatic(api, "submit", MethodType.methodType(boolean.class,
                    Entity.class, UUID.class, Vec3.class, Vec3.class, Vec3.class, boolean.class));
            var nativeSample = lookup.findStatic(api, "hasNativeSample",
                    MethodType.methodType(boolean.class, Entity.class));
            var farDistance = lookup.findStatic(api, "requiredFarDistance", MethodType.methodType(float.class));
            MethodHandle extendedSmoke = null;
            try {
                extendedSmoke = lookup.findStatic(api, "supportsExtendedRibbonSmoke",
                        MethodType.methodType(boolean.class, Entity.class));
            } catch (NoSuchMethodException ignored) {
                // Keep the eight original missile types with older Mianbao builds.
            }
            boolean sizesFlame = false;
            try {
                var lifetime = lookup.findStatic(api, "setRibbonSmokeLifetime",
                        MethodType.methodType(void.class, IntUnaryOperator.class));
                lifetime.invokeExact((IntUnaryOperator) ClientVisualConfig::smokeLifetime);
                submit = lookup.findStatic(api, "submitSized", submit.type());
                sizesFlame = true;
            } catch (NoSuchMethodException ignored) {
                // Older Mianbao recipes keep their original exhaust provider.
            }
            setter.invokeExact((BooleanSupplier) FireControlSettings::ribbonMissileSmoke);
            MethodHandle ballisticNozzle = null;
            try {
                Class<?> renderer = Class.forName("net.mcreator.myfirstmod.client.exhaust.MissileExhaustRenderer", false, api.getClassLoader());
                ballisticNozzle = lookup.findStatic(renderer, "ballisticExhaust", MethodType.methodType(void.class,
                        Entity.class, PoseStack.class, MultiBufferSource.class, float.class, boolean.class));
            } catch (ClassNotFoundException | NoSuchMethodException ignored) {
                // Older Mianbao releases render the ballistic particles themselves.
            }
            return new Access(submit, nativeSample, farDistance, extendedSmoke, ballisticNozzle, sizesFlame);
        } catch (ClassNotFoundException ignored) {
            return null;
        } catch (Throwable error) {
            StabilizedTurret.LOGGER.warn("Mianbao missile exhaust API could not be bound", error);
            return null;
        }
    }

    static boolean handles(Entity model) {
        if (access == null) return false;
        if (usesStraightFlame(model)) return true;
        if (access.extendedSmoke == null) return false;
        try {
            return (boolean) access.extendedSmoke.invokeExact(model);
        } catch (Throwable error) {
            throw new IllegalStateException("Could not query a Mianbao missile's smoke support", error);
        }
    }

    static boolean usesStraightFlame(Entity model) {
        return MianbaoAircraftCompat.isAirToAir(MianbaoAircraftCompat.typeOf(model));
    }

    static boolean ownsFlame(Entity model) {
        return access != null && (access.sizesFlame || usesStraightFlame(model));
    }

    static boolean ribbonEnabled(Entity model) {
        return FireControlSettings.ribbonMissileSmoke() && handles(model);
    }

    static boolean submit(Entity model, UUID id, Vec3 previous, Vec3 current, Vec3 velocity, boolean burning) {
        try {
            return (boolean) access.submit.invokeExact(model, id, previous, current, velocity, burning);
        } catch (Throwable error) {
            throw new IllegalStateException("Mianbao rejected a fire-control exhaust frame", error);
        }
    }

    static boolean hasNativeSample(Entity model) {
        try {
            return (boolean) access.nativeSample.invokeExact(model);
        } catch (Throwable error) {
            throw new IllegalStateException("Could not query the native missile exhaust frame", error);
        }
    }

    public static void renderDf26Exhaust(Entity model, PoseStack pose, MultiBufferSource buffers, float partial) {
        if (access == null || access.ballisticNozzle == null) return;
        try {
            access.ballisticNozzle.invokeExact(model, pose, buffers, partial, true);
        } catch (Throwable error) {
            throw new IllegalStateException("Could not render the DF-26 exhaust", error);
        }
    }

    public static float requiredFarDistance() {
        if (access == null) return 0;
        try {
            float far = (float) access.farDistance.invokeExact();
            return far > Minecraft.getInstance().options.getEffectiveRenderDistance() * 16 + 128 ? far : 0;
        } catch (Throwable error) {
            throw new IllegalStateException("Could not obtain the missile exhaust draw distance", error);
        }
    }

    private record Access(MethodHandle submit, MethodHandle nativeSample, MethodHandle farDistance,
                          MethodHandle extendedSmoke, MethodHandle ballisticNozzle, boolean sizesFlame) {}
}

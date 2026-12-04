package com.hooya.stabilizedturret.content.controller;

import java.lang.reflect.Method;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/** Optional Mianbao launch scale API. Older Mianbao releases use the neutral scale. */
public final class MianbaoRackScale {
    private static final String API = "net.mcreator.myfirstmod.api.RackProjectileScale";
    private record Access(Method get, Method set, Method nozzleBack) {}
    private static final Access ACCESS = find();

    private MianbaoRackScale() {}

    private static Access find() {
        try {
            Class<?> api = Class.forName(API);
            return new Access(api.getMethod("get", Entity.class), api.getMethod("set", Entity.class, float.class),
                    api.getMethod("nozzleBack", Entity.class));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }

    public static float clamp(float scale) {
        return Float.isFinite(scale) ? Math.clamp(scale, .5F, 2F) : 1F;
    }

    public static float get(Entity entity) {
        if (ACCESS == null) return 1F;
        try {
            return clamp((float) ACCESS.get().invoke(null, entity));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return 1F;
        }
    }

    public static void apply(Entity entity, float scale) {
        if (ACCESS == null) return;
        try {
            ACCESS.set().invoke(null, entity, clamp(scale));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            // The base renderer can still draw an unscaled proxy.
        }
    }

    public static Vec3 trailOrigin(Entity entity, Vec3 origin, Vec3 velocity) {
        if (ACCESS == null || get(entity) == 1F) return origin;
        try {
            float back = (float) ACCESS.nozzleBack().invoke(null, entity);
            return origin.subtract(velocity.normalize().scale(back));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return origin;
        }
    }
}

package com.hooya.stabilizedturret.content.magazine;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.MianbaoAircraftCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/** Bridge to Mianbao's existing rack model and persistence API. No Mianbao types on the compile classpath. */
public final class MianbaoRackEditor {
    private static final MianbaoRackEditor API = resolve();
    private final Constructor<?> rotation, pose;
    private final Method supports, at, store, allowsDrop;
    private final Class<?> chaff;
    private final IntegerProperty height;
    private final BooleanProperty drop;

    private MianbaoRackEditor() throws ReflectiveOperationException {
        String root = "net.mcreator.myfirstmod.";
        Class<?> q = Class.forName(root + "util.RackPose$Rotation");
        Class<?> p = Class.forName(root + "util.RackPose");
        rotation = q.getConstructor(double.class, double.class, double.class, double.class);
        pose = p.getConstructor(int.class, int.class, int.class, q, int.class, int.class);
        supports = Class.forName(root + "util.RackCollisionGeometry").getMethod("supports", BlockState.class);
        chaff = Class.forName(root + "block.ChaffLauncherBlock");
        height = (IntegerProperty) Class.forName(root + "block.AdjustableRackBlock").getField("HEIGHT").get(null);
        drop = (BooleanProperty) Class.forName(root + "util.RackLaunchMode").getField("DROP").get(null);
        at = p.getMethod("at", BlockGetter.class, BlockState.class, BlockPos.class);
        store = p.getMethod("store", BlockEntity.class);
        allowsDrop = p.getMethod("allowsDrop");
    }

    private static MianbaoRackEditor resolve() {
        try {
            return new MianbaoRackEditor();
        } catch (ReflectiveOperationException | LinkageError ex) {
            StabilizedTurret.LOGGER.warn("Mianbao rack pose API is unavailable, leaving rack interactions unchanged", ex);
            return null;
        }
    }

    public static boolean supports(BlockState state) {
        if (API == null || !state.hasProperty(API.height) || API.chaff.isInstance(state.getBlock())
                || !BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals(MianbaoAircraftCompat.MOD_ID)) return false;
        try {
            return (boolean) API.supports.invoke(null, state);
        } catch (ReflectiveOperationException ex) {
            return false;
        }
    }

    private static Object get(Object record, String field) throws ReflectiveOperationException {
        return record.getClass().getMethod(field).invoke(record);
    }

    static FoldingMagazineAdjustment read(BlockEntity entity) throws ReflectiveOperationException {
        Object p = API.at.invoke(null, entity.getLevel(), entity.getBlockState(), entity.getBlockPos());
        Object q = get(p, "rotation");
        return new FoldingMagazineAdjustment((int) get(p, "heightTenths"), (int) get(p, "forwardTenths"),
            (int) get(p, "rightTenths"), new FoldingMagazineAdjustment.Rotation((double) get(q, "x"),
            (double) get(q, "y"), (double) get(q, "z"), (double) get(q, "w")),
            (int) get(p, "scaleUnits"), (int) get(p, "mirrorAxes"));
    }

    public static Object nativePose(FoldingMagazineAdjustment p) throws ReflectiveOperationException {
        var q = p.rotation();
        return API.pose.newInstance(p.heightTenths(), p.forwardTenths(), p.rightTenths(),
            API.rotation.newInstance(q.x(), q.y(), q.z(), q.w()), p.scaleUnits(), p.mirrorAxes());
    }

    static boolean save(BlockEntity entity, FoldingMagazineAdjustment next) throws ReflectiveOperationException {
        var level = entity.getLevel();
        var pos = entity.getBlockPos();
        var state = entity.getBlockState();
        var value = nativePose(next);
        var updated = state.setValue(API.height, next.heightTenths() / 10 + 16);
        if (state.hasProperty(API.drop) && state.getValue(API.drop) && !(boolean) API.allowsDrop.invoke(value)) {
            updated = updated.setValue(API.drop, false);
        }
        API.store.invoke(value, entity);
        if (state != updated) return level.setBlock(pos, updated, Block.UPDATE_CLIENTS);
        level.sendBlockUpdated(pos, state, state, Block.UPDATE_CLIENTS);
        return true;
    }
}

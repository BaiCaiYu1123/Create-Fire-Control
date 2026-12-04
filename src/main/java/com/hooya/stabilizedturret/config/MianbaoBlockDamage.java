package com.hooya.stabilizedturret.config;

import com.hooya.stabilizedturret.StabilizedTurret;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.LevelAccessor;
import net.neoforged.fml.ModList;

import java.lang.reflect.Method;

/** Keeps the optional Mianbao API in sync with the instance-wide Fire Control setting. */
final class MianbaoBlockDamage {
    private static Method getEnabled;
    private static Method setEnabled;

    static void bind() {
        if (!ModList.get().isLoaded("mianbaos_modernwarfare")) return;
        try {
            Class<?> api = Class.forName("net.mcreator.myfirstmod.api.WeaponBlockDamageApi");
            Method getter = api.getMethod("isEnabled", LevelAccessor.class);
            setEnabled = api.getMethod("setEnabled", LevelAccessor.class, boolean.class);
            getEnabled = getter;
        } catch (ReflectiveOperationException | LinkageError error) {
            StabilizedTurret.LOGGER.warn("Installed Mianbao lacks the weapon block damage API", error);
        }
    }

    static void apply(MinecraftServer server) {
        if (getEnabled == null) return;
        var level = server.overworld();
        boolean enabled = FireControlSettings.weaponBlockDamageEnabled();
        try {
            if ((boolean) getEnabled.invoke(null, level) != enabled) {
                setEnabled.invoke(null, level, enabled);
            }
        } catch (ReflectiveOperationException | LinkageError error) {
            StabilizedTurret.LOGGER.error("Unable to update Mianbao weapon block damage", error);
        }
    }

    private MianbaoBlockDamage() {}
}

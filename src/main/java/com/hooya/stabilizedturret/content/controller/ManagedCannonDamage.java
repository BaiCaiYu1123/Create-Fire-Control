package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.FireControlSettings;
import dev.ryanhcode.sable.Sable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.projectile.Projectile;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import org.jetbrains.annotations.Nullable;

import java.util.function.Supplier;

/** Carries the managed-shot flag across chunks and into secondary projectiles. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class ManagedCannonDamage {
    private static final String MANAGED_SHOT = "CreateFireControlManagedCannonShot";
    private enum Scope { LAUNCH, PROJECTILE }
    private record Context(Scope scope, @Nullable Runnable onShot) {}
    private static final ThreadLocal<Context> CONTEXT = new ThreadLocal<>();

    static void mark(Entity entity) {
        entity.getPersistentData().putBoolean(MANAGED_SHOT, true);
    }

    public static boolean blocksTerrain() {
        Context context = CONTEXT.get();
        return context != null && context.scope() == Scope.PROJECTILE
                && !FireControlSettings.weaponBlockDamageEnabled();
    }

    public static <T> T runLaunch(Supplier<T> launch, @Nullable Runnable onShot) {
        return runScoped(new Context(Scope.LAUNCH, onShot), launch);
    }

    public static void tick(Entity entity, Supplier<Void> tick) {
        if ((entity instanceof Projectile || entity instanceof PrimedTnt)
                && entity.getPersistentData().getBoolean(MANAGED_SHOT)) {
            runScoped(new Context(Scope.PROJECTILE, null), tick);
        }
        else tick.get();
    }

    private static <T> T runScoped(Context context, Supplier<T> action) {
        Context previous = CONTEXT.get();
        CONTEXT.set(context);
        try {
            return action.get();
        } finally {
            if (previous == null) CONTEXT.remove();
            else CONTEXT.set(previous);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onSpawn(EntityJoinLevelEvent event) {
        Context context = CONTEXT.get();
        if (!event.getLevel().isClientSide() && context != null
                && (event.getEntity() instanceof Projectile || event.getEntity() instanceof PrimedTnt)) {
            mark(event.getEntity());
            if (!event.loadedFromDisk() && context.onShot() != null) context.onShot().run();
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onExplosion(ExplosionEvent.Detonate event) {
        if (blocksTerrain()) event.getAffectedBlocks().clear();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onExplosionStart(ExplosionEvent.Start event) {
        if (!blocksTerrain() || !(event.getLevel() instanceof ServerLevel level)) return;
        var impact = Sable.HELPER.projectOutOfSubLevel(level, event.getExplosion().center());
        if (!MianbaoMissileCompat.visualOnlyImpact(level, impact)) return;
        event.setCanceled(true);
        MianbaoMissileEffects.broadcastVirtualRocketExplosion(level, impact, event.getExplosion().radius());
    }

    private ManagedCannonDamage() {}
}

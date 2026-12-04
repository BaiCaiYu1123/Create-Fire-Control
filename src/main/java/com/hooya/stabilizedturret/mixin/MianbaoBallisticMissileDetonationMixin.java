package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.config.FireControlSettings;
import com.hooya.stabilizedturret.content.controller.AircraftHitEffects;
import com.hooya.stabilizedturret.content.controller.MianbaoMissileCompat;
import com.hooya.stabilizedturret.content.controller.MianbaoMissileEffects;
import com.hooya.stabilizedturret.content.controller.SableMissileFuze;
import com.hooya.stabilizedturret.content.display.BallisticMissileGuidance;
import com.hooya.stabilizedturret.network.MianbaoDetonationVisualPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Relays the native 2x ballistic nuclear visual to viewers outside particle range. */
@Pseudo
@Mixin(targets = "net.mcreator.myfirstmod.entity.BallisticMissileEntity",
        remap = false, priority = 2000)
public abstract class MianbaoBallisticMissileDetonationMixin {
    private static final String OWNER_TAG = "CreateFireControlBallisticOwner";
    private static final String VISUAL_SENT_TAG =
            "CreateFireControlBallisticDetonationVisualSent";

    @Inject(method = "detonateAt", at = @At("HEAD"), cancellable = true, require = 0)
    private void createFireControl$relayRemoteBallisticVisual(
            Vec3 impact, CallbackInfo ci) {
        Entity missile = (Entity) (Object) this;
        if (missile.level().isClientSide()
                || missile.getPersistentData().getBoolean(VISUAL_SENT_TAG)
                || impact == null) {
            return;
        }
        ServerLevel root = MianbaoMissileCompat.getRootServerLevel(missile);
        if (root == null) return;
        Vec3 worldImpact = MianbaoMissileCompat.getWorldPosition(missile, impact);
        if (FireControlSettings.airToAirHitEffectEnabled()) {
            // The native impact carries only a point. Probe across its contact surface to recover the body ID.
            Vec3 offset = worldImpact.subtract(MianbaoMissileCompat.getWorldPosition(missile)).normalize().scale(0.01);
            if (offset.lengthSqr() > 0.0) {
                var contact = SableMissileFuze.firstBlockContact(root, worldImpact.subtract(offset), worldImpact.add(offset));
                if (contact != null) AircraftHitEffects.beforeExplosion(root, missile, contact.subLevelId());
            }
        }
        if (!missile.getPersistentData().getBoolean(OWNER_TAG)) return;
        BallisticMissileGuidance.noteNativeImpact(missile, worldImpact);
        missile.getPersistentData().putBoolean(VISUAL_SENT_TAG, true);
        boolean visualOnly = MianbaoMissileCompat.visualOnlyImpact(root, worldImpact);
        MianbaoMissileEffects.broadcastDetonationVisual(
                root, worldImpact,
                MianbaoDetonationVisualPayload.BALLISTIC_NUCLEAR,
                root.getRandom().nextLong(), !visualOnly);
        if (visualOnly) {
            missile.discard();
            ci.cancel();
        }
    }
}

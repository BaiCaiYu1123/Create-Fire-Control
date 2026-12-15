package com.hooya.stabilizedturret.content.display;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

public enum DisplayTargetCategory {
    FRIENDLY_MOB(1, "friendly"),
    HOSTILE_MOB(2, "hostile"),
    PLAYER(4, "players"),
    STRUCTURE(8, "structures"),
    MISSILE(16, "missiles");

    public static final int LIVING = FRIENDLY_MOB.flag | HOSTILE_MOB.flag | PLAYER.flag;
    public static final int ALL = LIVING | STRUCTURE.flag | MISSILE.flag;

    private final int flag;
    private final String translationKey;

    DisplayTargetCategory(int flag, String translationSuffix) {
        this.flag = flag;
        this.translationKey = "screen.create_fire_control.auto_defense.filter." + translationSuffix;
    }

    public int flag() { return flag; }
    public String translationKey() { return translationKey; }
    public boolean isEnabled(int filters) { return (filters & flag) != 0; }

    static DisplayTargetCategory ofLiving(LivingEntity living) {
        if (living instanceof Player) return PLAYER;
        return living instanceof Enemy || living.getType().getCategory() == MobCategory.MONSTER
                ? HOSTILE_MOB : FRIENDLY_MOB;
    }

    static @Nullable DisplayTargetCategory fromFlag(int flag) {
        for (DisplayTargetCategory category : values()) {
            if (category.flag == flag) return category;
        }
        return null;
    }
}

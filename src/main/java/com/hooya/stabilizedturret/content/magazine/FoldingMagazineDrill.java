package com.hooya.stabilizedturret.content.magazine;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.MianbaoAircraftCompat;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import java.math.BigDecimal;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class FoldingMagazineDrill {
    private static final ResourceLocation DRILL = ResourceLocation.fromNamespaceAndPath(MianbaoAircraftCompat.MOD_ID, "dianzuan");
    private static final String MESSAGE = "message.mianbaos_modernwarfare.drill_";

    // Supported modes keep the same item data as Mianbao's air-click selector.
    private enum Mode { HEIGHT, FORWARD, RIGHT, ROLL, RESET, SCALE }
    private static final Mode[] MODES = Mode.values();

    private FoldingMagazineDrill() {}

    private static boolean isDrill(ItemStack stack) {
        return !stack.isEmpty() && DRILL.equals(BuiltInRegistries.ITEM.getKey(stack.getItem()));
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void rightClick(PlayerInteractEvent.RightClickBlock event) {
        var drill = event.getItemStack();
        var level = event.getLevel();
        var pos = event.getPos();
        if (!isDrill(drill) || !level.hasChunkAt(pos) || !FoldingMagazineBlock.isMagazine(level.getBlockState(pos))) return;
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide));
        var player = event.getEntity();
        if (!(level instanceof ServerLevel server) || !player.mayBuild() || player.isSpectator()
                || !level.mayInteract(player, pos)
                || (event.getHand() == InteractionHand.OFF_HAND && isDrill(player.getMainHandItem()))) return;

        var anchor = FoldingMagazineSpaceBlock.anchor(level, pos, player, event.getHitVec().getLocation());
        if (anchor == null || !(level.getBlockEntity(anchor) instanceof FoldingMagazineBlockEntity entity)) return;
        // The owning mod writes these values; old drills keep the original defaults.
        var settings = drill.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        int index = settings.getInt("RackDrillMode");
        if (index < 0 || index >= MODES.length) return;
        var mode = MODES[index];
        int direction = player.isShiftKeyDown() ? -1 : 1;
        int step = direction * step(settings, mode);
        var old = entity.adjustment();
        var next = switch (mode) {
            case HEIGHT -> old.translate(new net.minecraft.world.phys.Vec3(0, 1, 0), FoldingMagazineOrientation.FLOOR_NORTH, step);
            case FORWARD -> old.translate(new net.minecraft.world.phys.Vec3(0, 0, -1), FoldingMagazineOrientation.FLOOR_NORTH, step);
            case RIGHT -> old.translate(new net.minecraft.world.phys.Vec3(1, 0, 0), FoldingMagazineOrientation.FLOOR_NORTH, step);
            case ROLL -> old.rotateAroundFace(net.minecraft.core.Direction.SOUTH, FoldingMagazineOrientation.FLOOR_NORTH, step);
            case RESET -> FoldingMagazineAdjustment.DEFAULT;
            case SCALE -> old.withScale(old.scaleUnits() + step);
        };
        if (FoldingMagazineBlock.adjustRow(server, entity, player, next)) player.displayClientMessage(message(mode, next), true);
    }

    private static int step(CompoundTag settings, Mode mode) {
        int legacyOffset = readStep(settings, "RackDrillOffsetStepTenths", 10, 160);
        return switch (mode) {
            case HEIGHT -> readStep(settings, "RackDrillHeightStepTenths", legacyOffset, 160);
            case FORWARD -> readStep(settings, "RackDrillForwardStepTenths", legacyOffset, 160);
            case RIGHT -> readStep(settings, "RackDrillRightStepTenths", legacyOffset, 160);
            case ROLL -> readStep(settings, "RackDrillRollStepTenths", FoldingMagazineAdjustment.LEGACY_ROLL_STEP, 900);
            case SCALE -> readStep(settings, "RackDrillScaleStepUnits", 1, 10);
            case RESET -> 0;
        };
    }

    private static int readStep(CompoundTag settings, String key, int fallback, int max) {
        return settings.contains(key, Tag.TAG_INT) ? Math.clamp(settings.getInt(key), 1, max) : fallback;
    }

    private static Component message(Mode mode, FoldingMagazineAdjustment adjustment) {
        return switch (mode) {
            case HEIGHT -> offset("height", adjustment.heightTenths());
            case FORWARD -> offset("forward", adjustment.forwardTenths());
            case RIGHT -> offset("right", adjustment.rightTenths());
            case ROLL -> {
                int roll = adjustment.rollTenths();
                int signed = roll <= FoldingMagazineAdjustment.FULL_TURN / 2 ? roll : roll - FoldingMagazineAdjustment.FULL_TURN;
                yield Component.translatable(MESSAGE + "roll", number(signed / 10.0));
            }
            case RESET -> Component.translatable(MESSAGE + "pose_reset");
            case SCALE -> Component.translatable("message.create_fire_control.folding_magazine.drill_scale", number(adjustment.scale()));
        };
    }

    private static Component offset(String axis, int tenths) {
        return Component.translatable(MESSAGE + "offset", Component.translatable(MESSAGE + "mode_" + axis), number(tenths / 10.0));
    }

    private static String number(double value) {
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }
}

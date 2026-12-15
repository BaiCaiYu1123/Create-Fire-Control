package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.AircraftRadarMode;
import com.hooya.stabilizedturret.content.remote.ControllerInput;
import com.hooya.stabilizedturret.network.AircraftRadarControlPayload;
import com.hooya.stabilizedturret.network.AircraftRadarControlPayload.Action;
import com.hooya.stabilizedturret.network.RadarLockPayload;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.Set;
import java.util.UUID;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class RadarKeyHandler {
    public static final KeyMapping RADAR_LOCK = new KeyMapping(
            "key.create_fire_control.radar_lock",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_R,
            "key.categories.create_fire_control");
    private static ClientLevel sightLevel;
    private static long sightTick;

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        ClientTelevisionGuidanceState.tick();
        while (RADAR_LOCK.consumeClick()) {
            if (!ClientRadarState.isActive() || ClientRadarState.isAircraftMode()
                    || Minecraft.getInstance().screen != null || AntiRadiationHudRenderer.selected()) continue;
            UUID current = ClientRadarState.getLockedTarget();
            UUID target = current == null ? RadarHudRenderer.findNearestContactToReticle() : null;
            PacketDistributor.sendToServer(new RadarLockPayload(target));
        }
    }

    static String channel(InputConstants.Key key) {
        InputConstants.Key physical = physicalKey(key);
        return physical.getType() == InputConstants.Type.SCANCODE ? ""
                : ControllerInput.channel(physical.getType() == InputConstants.Type.MOUSE, physical.getValue());
    }

    private static InputConstants.Key physicalKey(InputConstants.Key key) {
        if (key.getType() != InputConstants.Type.SCANCODE || key.getValue() < 0) return key;
        for (ControllerInput input : ControllerInput.ALL) {
            if (!input.mouse() && GLFW.glfwGetKeyScancode(input.code()) == key.getValue()) {
                return InputConstants.Type.KEYSYM.getOrCreate(input.code());
            }
        }
        return key;
    }

    private static boolean hasAircraftRadarSession() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.level != null && mc.player != null && mc.player.isPassenger()
                && mc.screen == null && mc.isWindowActive()
                && !ClientWeaponViewState.isActive() && !ClientTelevisionGuidanceState.isActive()
                && ClientRadarState.isAircraftMode();
    }

    public static void syncSearchSight(Set<String> before, Set<String> pressed) {
        if (!ClientRadarState.isActive() || ClientRadarState.getAircraftRadarMode() != AircraftRadarMode.SEARCH
                || !hasAircraftRadarSession()) return;
        var binding = ClientRadarState.getAircraftRadarKeys().inputs(Action.CYCLE_TARGET);
        if (binding.isEmpty() || before.containsAll(binding) || !pressed.containsAll(binding)) return;
        Minecraft minecraft = Minecraft.getInstance();
        var window = minecraft.getWindow();
        var camera = RadarHudRenderer.cameraProjection(minecraft, window.getGuiScaledHeight(),
                minecraft.getTimer().getGameTimeDeltaPartialTick(true));
        double x = ClientAimState.isScoped() ? 0.0
                : window.getGuiScaledWidth() * ClientAimState.getViewAimOffsetX() / 100.0;
        double y = ClientAimState.isScoped() ? 0.0
                : window.getGuiScaledHeight() * ClientAimState.getViewAimOffsetY() / 100.0;
        sendSight(camera.position(), camera.direction(new RadarHudRenderer.ProjectedOffset(x, y)));
    }

    static void updateSight(Vec3 origin, Vec3 direction) {
        if (!ClientRadarState.isActive() || !hasAircraftRadarSession()) return;
        ClientLevel level = Minecraft.getInstance().level;
        long now = level.getGameTime();
        boolean sendFrame = sightLevel != level || sightTick != now;
        sightLevel = level;
        sightTick = now;
        if (sendFrame) sendSight(origin, direction);
    }

    private static void sendSight(Vec3 origin, Vec3 direction) {
        PacketDistributor.sendToServer(new AircraftRadarControlPayload(Action.AIM, direction, origin));
    }

    public static void register(IEventBus modBus) {
        modBus.addListener(RadarKeyHandler::registerMappings);
    }

    private static void registerMappings(RegisterKeyMappingsEvent event) {
        event.register(RADAR_LOCK);
    }

    private RadarKeyHandler() {
    }
}

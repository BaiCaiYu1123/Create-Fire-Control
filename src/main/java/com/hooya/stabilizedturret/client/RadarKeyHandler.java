package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.client.remote.WirelessControllerClient;
import com.hooya.stabilizedturret.content.controller.AircraftRadarKeys;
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
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class RadarKeyHandler {
    public static final KeyMapping RADAR_LOCK = new KeyMapping(
            "key.create_fire_control.radar_lock",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_R,
            "key.categories.create_fire_control");
    private static final Set<String> capturedKeys = new HashSet<>();
    private static final Set<String> downKeys = new HashSet<>();
    private static final Set<String> chordKeys = new HashSet<>();
    private static final Set<Action> heldScanActions = EnumSet.noneOf(Action.class);
    private static final Set<Action> tappedScanActions = EnumSet.noneOf(Action.class);
    private static boolean wasControllingAircraft;
    private static ClientLevel sightLevel;
    private static long sightTick;
    private static Vec3 sightOrigin;
    private static Vec3 sightDirection = Vec3.ZERO;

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

    public static boolean blocks(InputConstants.Key key) {
        String channel = channel(key);
        return capturedKeys.contains(channel) || (canControlAircraft() && captures(channel));
    }

    /** Handles the radar action while the active wireless session routes the same input. */
    public static boolean input(InputConstants.Key key, int action) {
        String channel = channel(key);
        if (channel.isEmpty()) return false;
        if (action == GLFW.GLFW_RELEASE) {
            downKeys.remove(channel);
            chordKeys.remove(channel);
            heldScanActions.removeIf(binding -> !downKeys.containsAll(bindingInputs(binding)));
            return capturedKeys.remove(channel);
        }
        boolean fresh = downKeys.add(channel);
        if (canControlAircraft() && captures(channel)) {
            capturedKeys.add(channel);
            if (fresh && action == GLFW.GLFW_PRESS) activateBindings(downKeys, Set.of(channel), true);
        }
        return capturedKeys.contains(channel);
    }

    public static Set<String> reconcileInputs(Set<String> physical, @Nullable String exitChannel) {
        capturedKeys.retainAll(physical);
        Set<String> current = new HashSet<>(physical);
        current.remove(exitChannel);
        chordKeys.retainAll(current);
        boolean controlling = canControlAircraft();
        if (controlling) {
            // Recover a missed press without firing a chord already held when the session began.
            Set<String> fresh = new HashSet<>(current);
            fresh.removeAll(downKeys);
            if (wasControllingAircraft && !fresh.isEmpty()) activateBindings(current, fresh, true);
            current.stream().filter(RadarKeyHandler::captures).forEach(capturedKeys::add);
        }
        downKeys.clear();
        downKeys.addAll(current);
        if (controlling && canMoveScan()) {
            heldScanActions.removeIf(binding -> !downKeys.containsAll(bindingInputs(binding)));
            sendScanMotion();
        } else {
            heldScanActions.clear();
        }
        tappedScanActions.clear();
        wasControllingAircraft = controlling;
        return Set.copyOf(capturedKeys);
    }

    public static boolean scroll(String wheel, Set<String> physical, String exitChannel) {
        if (!canControlAircraft() || !captures(wheel)) return false;
        Set<String> pulse = new HashSet<>(physical);
        pulse.remove(exitChannel);
        pulse.add(wheel);
        activateBindings(pulse, Set.of(wheel), false);
        return true;
    }

    private static void activateBindings(Set<String> down, Set<String> fresh, boolean hold) {
        for (Action binding : AircraftRadarKeys.ACTIONS) {
            List<String> inputs = bindingInputs(binding);
            if (bindingEnabled(binding) && inputs.size() == 2 && down.containsAll(inputs)
                    && inputs.stream().anyMatch(fresh::contains)) chordKeys.addAll(inputs);
        }
        heldScanActions.removeIf(RadarKeyHandler::blockedSingle);
        tappedScanActions.removeIf(RadarKeyHandler::blockedSingle);
        boolean activated = false;
        for (Action binding : AircraftRadarKeys.ACTIONS) {
            if (!bindingEnabled(binding) || blockedSingle(binding)) continue;
            List<String> inputs = bindingInputs(binding);
            if (!down.containsAll(inputs) || inputs.stream().noneMatch(fresh::contains)) continue;
            if (binding.movesScan()) {
                if (hold) heldScanActions.add(binding);
                tappedScanActions.add(binding);
            } else if (binding == Action.CYCLE_TARGET) {
                sendTargetCycle();
            } else {
                boolean useSight = binding == Action.LOCK && hasFreshSight();
                send(binding, useSight ? sightDirection : Vec3.ZERO, useSight ? sightOrigin : null);
            }
            activated = true;
        }
        if (activated) Minecraft.getInstance().getSoundManager().play(WirelessControllerClient.keySound());
    }

    public static void resetInputs() {
        capturedKeys.clear();
        downKeys.clear();
        chordKeys.clear();
        heldScanActions.clear();
        tappedScanActions.clear();
        wasControllingAircraft = false;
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

    private static boolean canControlAircraft() {
        return WirelessControllerClient.active() && hasAircraftRadarSession();
    }

    private static boolean hasAircraftRadarSession() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.level != null && mc.player != null && mc.player.isPassenger()
                && mc.screen == null && mc.isWindowActive()
                && !ClientWeaponViewState.isActive() && !ClientTelevisionGuidanceState.isActive()
                && ClientRadarState.isAircraftMode();
    }

    private static boolean captures(String channel) {
        return !channel.isEmpty() && AircraftRadarKeys.ACTIONS.stream()
                .anyMatch(binding -> bindingEnabled(binding) && bindingInputs(binding).contains(channel));
    }

    private static boolean bindingEnabled(Action binding) {
        if (binding.movesScan() || binding == Action.CYCLE_TARGET) return canMoveScan();
        return binding == Action.TOGGLE_POWER || ClientRadarState.isActive();
    }

    private static List<String> bindingInputs(Action binding) {
        return ClientRadarState.getAircraftRadarKeys().inputs(binding);
    }

    private static boolean blockedSingle(Action binding) {
        return claimsChordKey(ClientRadarState.getAircraftRadarKeys().key(binding));
    }

    public static boolean claimsChordKey(String channel) {
        return chordKeys.contains(channel);
    }

    private static boolean canMoveScan() {
        return ClientRadarState.isActive() && ClientRadarState.getAircraftRadarMode() == AircraftRadarMode.SEARCH;
    }

    private static void sendScanMotion() {
        // A tap that starts and ends between ticks still advances the axis for one tick.
        int horizontal = scanInput(Action.SCAN_RIGHT) - scanInput(Action.SCAN_LEFT);
        int vertical = scanInput(Action.SCAN_UP) - scanInput(Action.SCAN_DOWN);
        if (horizontal != 0 || vertical != 0) {
            send(Action.SLEW_SCAN, new Vec3(horizontal, vertical, 0), null);
        }
    }

    private static int scanInput(Action direction) {
        return tappedScanActions.contains(direction) || heldScanActions.contains(direction) ? 1 : 0;
    }

    private static void sendTargetCycle() {
        Minecraft minecraft = Minecraft.getInstance();
        var window = minecraft.getWindow();
        var camera = RadarHudRenderer.cameraProjection(minecraft, window.getGuiScaledHeight(),
                minecraft.getTimer().getGameTimeDeltaPartialTick(true));
        double x = ClientAimState.isScoped() ? 0.0
                : window.getGuiScaledWidth() * ClientAimState.getViewAimOffsetX() / 100.0;
        double y = ClientAimState.isScoped() ? 0.0
                : window.getGuiScaledHeight() * ClientAimState.getViewAimOffsetY() / 100.0;
        send(Action.CYCLE_TARGET, camera.direction(new RadarHudRenderer.ProjectedOffset(x, y)), camera.position());
    }

    static void updateSight(Vec3 origin, Vec3 direction) {
        if (!ClientRadarState.isActive() || !hasAircraftRadarSession()) return;
        ClientLevel level = Minecraft.getInstance().level;
        long now = level.getGameTime();
        boolean sendFrame = sightLevel != level || sightTick != now;
        sightLevel = level;
        sightTick = now;
        sightOrigin = origin;
        sightDirection = direction;
        if (sendFrame) send(Action.AIM, direction, origin);
    }

    private static boolean hasFreshSight() {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || sightLevel != level || !ClientRadarState.getAircraftRadarMode().isAcquisition()) return false;
        long age = level.getGameTime() - sightTick;
        return age >= 0 && age <= 5;
    }

    private static void send(Action action, Vec3 direction, @Nullable Vec3 origin) {
        PacketDistributor.sendToServer(new AircraftRadarControlPayload(action, direction, origin));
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

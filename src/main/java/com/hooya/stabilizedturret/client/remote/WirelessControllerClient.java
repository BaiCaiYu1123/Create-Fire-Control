package com.hooya.stabilizedturret.client.remote;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.client.RadarKeyHandler;
import com.hooya.stabilizedturret.content.remote.*;
import com.hooya.stabilizedturret.network.*;
import com.hooya.stabilizedturret.registry.ModItems;
import com.mojang.blaze3d.platform.InputConstants;
import dev.simulated_team.simulated.index.SimSoundEvents;
import net.minecraft.client.*;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import com.simibubi.create.AllSoundEvents;
import net.createmod.catnip.animation.LerpedFloat;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.*;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;
import java.util.*;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class WirelessControllerClient {
    public static final KeyMapping SELECT_CHANNEL = new KeyMapping("key.create_fire_control.controller_channel",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_H, "key.categories.create_fire_control");
    private static final ControllerInputRouting ROUTING = new ControllerInputRouting();
    private static UUID session, controller;
    private static InteractionHand hand;
    private static int slot, ticks;
    private static Set<String> sent = Set.of();
    private static String exitChannel=ControllerInput.DEFAULT_EXIT;
    private static Map<String,String> chords = Map.of();
    private static Set<String> outputUses = Set.of(),liveInputs=Set.of();
    private static boolean readingPhysical;
    private static double modelEnabledAt;
    private static Set<String> modelPressed = Set.of();
    private static com.hooya.stabilizedturret.content.controller.BindingRef lectern;
    private static UUID closingController;
    private static boolean closingMounted;
    private static double closingAt, closingFrom;
    private static final LerpedFloat equipProgress=LerpedFloat.linear().startWithValue(0);
    public static void register(IEventBus bus) { bus.addListener(WirelessControllerClient::keys); }
    private static void keys(RegisterKeyMappingsEvent event) { event.register(SELECT_CHANNEL); }
    public static boolean active() { return session != null; }
    public static boolean activeFor(net.minecraft.world.item.ItemStack stack) {
        return active() && lectern==null && stack.is(ModItems.WIRELESS_CONTROLLER.get()) && controller.equals(ControllerSettings.id(stack));
    }
    private static double visualClock() {
        Minecraft mc=Minecraft.getInstance();
        return mc.level==null?0:mc.level.getGameTime()+mc.getTimer().getGameTimeDeltaPartialTick(false);
    }
    private static boolean closingFor(net.minecraft.world.item.ItemStack stack) {
        return !closingMounted&&closingController!=null&&closingController.equals(ControllerSettings.id(stack))
                &&closingFrom+(visualClock()-closingAt)/20<KeyboardControllerModel.animationLength();
    }
    public static double modelFoldTime(net.minecraft.world.item.ItemStack stack) {
        double length=KeyboardControllerModel.animationLength();
        if(activeFor(stack))return Math.max(0,length-modelElapsedSeconds());
        if(closingFor(stack))return Math.min(length,closingFrom+(visualClock()-closingAt)/20);
        return length;
    }
    public static double modelCenterProgress(net.minecraft.world.item.ItemStack stack) {
        if(!activeFor(stack)&&!closingFor(stack))return 0;
        double progress=equipProgress.getValue(Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false));
        return progress*progress*(3-2*progress);
    }
    public static SimpleSoundInstance keySound() { return SimpleSoundInstance.forUI(SimSoundEvents.LINKED_TYPEWRITER_TAP.event(),1,1); }
    static SimpleSoundInstance activationSound() { return SimpleSoundInstance.forUI(AllSoundEvents.CONTROLLER_PUT.getMainEvent(),1,1); }
    public static Set<String> modelPressed() { return modelPressed; }
    public static double modelElapsedSeconds() {
        Minecraft mc = Minecraft.getInstance();
        if (!active() || mc.level == null) return 0;
        return Math.max(0, (mc.level.getGameTime() + mc.getTimer().getGameTimeDeltaPartialTick(false) - modelEnabledAt) / 20);
    }
    public static boolean blocks(boolean mouse, int code) {
        if (code < 0 || readingPhysical) return false;
        String channel = ControllerInput.channel(mouse, code);
        if (ROUTING.blocks(channel) || (active() && channel.equals(exitChannel))) return true;
        if (RadarKeyHandler.blocks((mouse ? InputConstants.Type.MOUSE : InputConstants.Type.KEYSYM).getOrCreate(code))) return true;
        if (!(mouse ? SELECT_CHANNEL.matchesMouse(code) : SELECT_CHANNEL.matches(code, 0))) return false;
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.screen == null && ControllerWireBridge.available() && ControllerWireClient.canSelect();
    }
    public static boolean blocks(InputConstants.Key key) {
        if (key.getType() != InputConstants.Type.SCANCODE) {
            return blocks(key.getType() == InputConstants.Type.MOUSE, key.getValue());
        }
        if (readingPhysical || key.getValue() < 0) return false;
        if (RadarKeyHandler.blocks(key)) return true;
        for (ControllerInput input : ControllerInput.ALL) {
            if (!input.mouse() && GLFW.glfwGetKeyScancode(input.code()) == key.getValue()
                    && blocks(false, input.code())) return true;
        }
        return false;
    }
    public static Component name(String channel) {
        ControllerInput input = ControllerInput.fromChannel(channel);
        if(input!=null&&input.scroll())return Component.translatable("remote.create_fire_control."+channel);
        return input == null ? Component.literal(channel) : (input.mouse() ? InputConstants.Type.MOUSE : InputConstants.Type.KEYSYM)
                .getOrCreate(input.code()).getDisplayName();
    }
    private static Set<String> physicallyDown() {
        Minecraft mc = Minecraft.getInstance(); Set<String> down = new HashSet<>();
        if (!mc.isWindowActive()) return down;
        readingPhysical = true;
        try {
            long window = mc.getWindow().getWindow();
            for (ControllerInput input : ControllerInput.ALL)
                if (!input.scroll() && (input.mouse() ? GLFW.glfwGetMouseButton(window, input.code()) == GLFW.GLFW_PRESS
                        : InputConstants.isKeyDown(window, input.code()))) down.add(input.channel());
        } finally { readingPhysical = false; }
        return down;
    }
    public static void receive(WirelessControllerStatePayload payload) {
        Minecraft mc = Minecraft.getInstance(); if (mc.player == null || mc.level == null) return;
        CompoundTag data = payload.data();
        if (payload.mode() == WirelessControllerStatePayload.CONFIG) {
            stop(false);
            if(mc.screen instanceof WirelessControllerScreen screen && screen.refreshConfig(data))return;
            mc.setScreen(new WirelessControllerScreen(data)); return;
        }
        if (payload.mode() == WirelessControllerStatePayload.STOPPED) {
            if (session != null && data.hasUUID("Session") && session.equals(data.getUUID("Session"))) stop(false);
            return;
        }
        if (!data.hasUUID("Session") || !data.hasUUID("Id")) return;
        if (payload.mode() == WirelessControllerStatePayload.ACTIVE) {
            stop(false); session = data.getUUID("Session"); controller = data.getUUID("Id");
            lectern=data.contains("Lectern")?com.hooya.stabilizedturret.content.controller.BindingRef.loadTag(data.getCompound("Lectern")):null;
            hand = data.getBoolean("Offhand") ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
            slot = mc.player.getInventory().selected; ticks = 0; sent = Set.of();
            modelEnabledAt = mc.level.getGameTime() + mc.getTimer().getGameTimeDeltaPartialTick(false);
            if (mc.screen != null || !mc.isWindowActive()) { stop(true); return; }
            mc.getSoundManager().play(activationSound());
        } else if (!data.getUUID("Session").equals(session)) return;
        exitChannel=ControllerSettings.exitChannel(data);
        chords=ControllerSettings.chords(data);
        outputUses=data.contains("EffectiveOutputs") ? ControllerSessions.readStrings(data,"EffectiveOutputs") : ControllerSessions.readStrings(data,"Effective");
        Set<String> effective=new HashSet<>(ControllerSessions.readStrings(data, "Effective"));effective.remove(exitChannel);
        Set<String> physical=physicallyDown();
        modelPressed = Set.copyOf(physical);
        Set<String> added=new HashSet<>(effective);added.removeAll(liveInputs);added.retainAll(physical);
        for(String channel:added)ROUTING.suppressUntilRelease(channel);
        liveInputs=Set.copyOf(effective);
        effective.addAll(ControllerInput.DEFAULT_MOUSE_BUTTONS);
        outputUses=new HashSet<>(outputUses);outputUses.addAll(ControllerInput.DEFAULT_MOUSE_BUTTONS);
        ROUTING.updateUses(effective, physical);
        releaseMappings();
        if (payload.mode() == WirelessControllerStatePayload.ACTIVE)
            mc.player.displayClientMessage(Component.translatable("remote.create_fire_control.active",name(exitChannel)), true);
        sendInput();
    }
    /** Called before vanilla key/mouse handlers, including debug and narrator shortcuts. */
    public static boolean input(long window, boolean mouse, int code, int scanCode, int action) {
        Minecraft mc = Minecraft.getInstance();
        if (window != mc.getWindow().getWindow() || mc.player == null) return false;
        if (mc.screen != null) return false;
        String channel = ControllerInput.channel(mouse, code);
        // Visualize physical keycaps even when this key remains available to the game.
        // GLFW repeats keep a cap down without generating additional movement.
        if (active() && !channel.isEmpty()) {
            Set<String> visual = new HashSet<>(modelPressed);
            if (action == GLFW.GLFW_RELEASE) visual.remove(channel); else visual.add(channel);
            modelPressed = Set.copyOf(visual);
        }
        if (channel.equals(exitChannel) && (active() || ROUTING.blocks(channel))) {
            if (active() && action == GLFW.GLFW_PRESS) {
                stop(true);ROUTING.suppressUntilRelease(exitChannel);releaseMappings();
            } else if (action == GLFW.GLFW_RELEASE) {
                ROUTING.event(channel, false);
            }
            return true;
        }
        InputConstants.Key key = mouse ? InputConstants.Type.MOUSE.getOrCreate(code) : InputConstants.getKey(code, scanCode);
        boolean radarInput = RadarKeyHandler.input(key, action);
        if (!ROUTING.blocks(channel)) {
            if (radarInput) {
                if (active() && !sent.equals(routedPressed())) sendInput();
                KeyMapping.set(key, false);
                return true;
            }
            if (!(mouse ? SELECT_CHANNEL.matchesMouse(code) : SELECT_CHANNEL.matches(code, scanCode))
                    || !ControllerWireBridge.available() || !ControllerWireClient.canSelect()) return false;
            if (action == GLFW.GLFW_PRESS) openSelector();
            return true;
        }
        if (active() && action != GLFW.GLFW_RELEASE) {
            pressInputs(mc, Set.of(channel), radarInput ? Set.of(channel) : Set.of());
        } else {
            ROUTING.event(channel, action != GLFW.GLFW_RELEASE);
        }
        KeyMapping.set(key, false);
        sendInput(); return true;
    }
    private static void pressInputs(Minecraft mc, Set<String> channels, Set<String> radarInputs) {
        // Radar already plays the controller's key sound for a shared press.
        for (String channel : radarInputs) if (channels.contains(channel)) ROUTING.event(channel, true);
        Set<String> before = ControllerChords.outputs(routedPressed(), outputUses, chords, exitChannel);
        for (String channel : channels) ROUTING.event(channel, true);
        for (String output : ControllerChords.outputs(routedPressed(), outputUses, chords, exitChannel)) {
            if (!before.contains(output)) mc.getSoundManager().play(keySound());
        }
    }

    static void recoverPhysicalPresses(Minecraft mc, Set<String> physical, Set<String> radarInputs) {
        // Some input mods consume a callback first. Recover only owned keys that are physically down.
        Set<String> missing = ROUTING.missingPresses(physical);
        if (!missing.isEmpty()) pressInputs(mc, missing, radarInputs);
    }

    public static boolean scroll(long window,double delta) {
        Minecraft mc=Minecraft.getInstance();
        String channel=ControllerInput.scrollChannel(delta);
        if(window!=mc.getWindow().getWindow()||mc.player==null||mc.screen!=null||!active()||channel.isEmpty())return false;
        if(channel.equals(exitChannel)) {stop(true);return true;}
        boolean radarInput = RadarKeyHandler.scroll(channel, physicallyDown(), exitChannel);
        if (RadarKeyHandler.claimsChordKey(channel)) {
            sendInput();
            return true;
        }
        if(!ROUTING.blocks(channel))return radarInput;
        sendInput();
        Set<String> pulse=new HashSet<>(routedPressed());pulse.add(channel);
        if(!radarInput&&!ControllerChords.outputs(pulse,outputUses,chords,exitChannel).equals(ControllerChords.outputs(routedPressed(),outputUses,chords,exitChannel)))
            mc.getSoundManager().play(keySound());
        CompoundTag data=new CompoundTag();data.putUUID("Session",session);data.putString("Wheel",channel);data.putInt("Steps",ControllerInput.scrollSteps(delta));
        PacketDistributor.sendToServer(new WirelessControllerActionPayload(WirelessControllerActionPayload.SCROLL,data));return true;
    }
    private static void openSelector() {
        stop(true); Minecraft.getInstance().setScreen(new ControllerChannelScreen(ControllerWireClient.selected()));
    }
    private static void sendInput() {
        if (session == null) return;
        CompoundTag data = new CompoundTag(); data.putUUID("Session", session);
        sent = routedPressed(); data.put("Pressed", ControllerSessions.strings(sent));
        if(lectern!=null)data.put("VisualPressed",ControllerSessions.strings(modelPressed));
        PacketDistributor.sendToServer(new WirelessControllerActionPayload(WirelessControllerActionPayload.INPUT, data));
    }
    private static Set<String> routedPressed() {
        Set<String> keys = new HashSet<>(ROUTING.pressed());
        keys.removeIf(RadarKeyHandler::claimsChordKey);
        return Set.copyOf(keys);
    }
    public static void stop(boolean notify) {
        if(session!=null) {
            closingController=controller;closingMounted=lectern!=null;closingAt=visualClock();
            closingFrom=Math.max(0,KeyboardControllerModel.animationLength()-modelElapsedSeconds());
        }
        if (session != null && notify && Minecraft.getInstance().getConnection() != null) {
            CompoundTag data = new CompoundTag(); data.putUUID("Session", session);
            PacketDistributor.sendToServer(new WirelessControllerActionPayload(WirelessControllerActionPayload.STOP, data));
        }
        ROUTING.stop(physicallyDown()); session = null; controller = null; sent = Set.of();liveInputs=Set.of();
        modelPressed = Set.of();lectern=null; releaseMappings();
    }
    private static void releaseMappings() {
        Minecraft mc = Minecraft.getInstance();
        for (KeyMapping mapping : mc.options.keyMappings) {
            if (blocks(mapping.getKey())) {
                mapping.setDown(false); while (mapping.consumeClick()) {}
            }
        }
    }
    private static boolean controllerStillPresent(Minecraft mc) {
        if(lectern!=null) {
            boolean present=lectern.resolve(mc.level) instanceof WirelessLecternControllerBlockEntity mounted
                    &&controller.equals(ControllerSettings.id(mounted.controller()));
            // A custom ACTIVE payload can be applied before vanilla's block-entity
            // update. Keep the server-validated session while that initial data arrives.
            if(!present&&modelElapsedSeconds()<0.5)return true;
            return present&&WirelessLecternControllerBlockEntity.playerInRange(mc.player,mc.level,lectern.pos());
        }
        return (hand!=InteractionHand.MAIN_HAND||mc.player.getInventory().selected==slot)
                &&mc.player.getItemInHand(hand).is(ModItems.WIRELESS_CONTROLLER.get())
                &&controller.equals(ControllerSettings.id(mc.player.getItemInHand(hand)));
    }
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void tick(ClientTickEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) { session = null; controller = null; closingController=null;lectern=null;modelPressed = Set.of(); ROUTING.reset();RadarKeyHandler.resetInputs();equipProgress.startWithValue(0); return; }
        if (!mc.isPaused()) equipProgress.chase(active()&&lectern==null?1:0,0.2,LerpedFloat.Chaser.EXP).tickChaser();
        Set<String> physical = physicallyDown(); ROUTING.reconcile(physical);
        String reservedExit = active() || ROUTING.blocks(exitChannel) ? exitChannel : null;
        Set<String> radarInputs = RadarKeyHandler.reconcileInputs(physical, reservedExit);
        modelPressed = active() ? Set.copyOf(physical) : Set.of();
        if (session != null && (mc.screen != null || !mc.isWindowActive() || !mc.player.isAlive()
                || !controllerStillPresent(mc))) stop(true);
        if (session != null) {
            recoverPhysicalPresses(mc, physical, radarInputs);
            if (!sent.equals(routedPressed()) || ++ticks % 5 == 0) sendInput();
        }
        releaseMappings();
        if (mc.screen == null && ControllerWireBridge.available() && ControllerWireClient.canSelect()
                && mc.player.tickCount % 40 == 0)
            mc.player.displayClientMessage(Component.translatable("remote.create_fire_control.select_hint",
                    SELECT_CHANNEL.getTranslatedKeyMessage()), true);
    }
    private WirelessControllerClient() {}
}

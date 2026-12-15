package com.hooya.stabilizedturret.content.remote;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.*;
import com.hooya.stabilizedturret.content.loader.AzLoaderBlockEntity;
import com.hooya.stabilizedturret.content.loader.CannonAutoLoader;
import com.hooya.stabilizedturret.content.loader.MzAmmo;
import com.hooya.stabilizedturret.content.loader.MzLoaderBlockEntity;
import com.hooya.stabilizedturret.content.loader.Type10LoaderBlockEntity;
import com.hooya.stabilizedturret.content.turbine.*;
import com.hooya.stabilizedturret.network.AircraftRadarControlPayload.Action;
import com.hooya.stabilizedturret.network.WirelessControllerActionPayload;
import com.hooya.stabilizedturret.registry.*;
import com.mojang.authlib.GameProfile;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.AllItems;
import com.simibubi.create.Create;
import com.simibubi.create.content.contraptions.actors.seat.SeatEntity;
import com.simibubi.create.content.redstone.link.IRedstoneLinkable;
import com.simibubi.create.content.redstone.link.RedstoneLinkNetworkHandler.Frequency;
import io.netty.channel.embedded.EmbeddedChannel;
import net.createmod.catnip.data.Couple;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.*;
import java.util.*;

/** Real block lifecycle and server ticks; native input packets follow the ordinary gameplay path. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class KeyboardNativeIntegration {
    private static final String START = "key_87", MOD = "key_340", DRIVE = "key_65", NEXT_DRIVE = "key_68";
    private static final String FIRE = "key_50", SECOND_FIRE = "mouse_4";
    private static final String RADAR_POWER = "key_80", RADAR_MOD = "key_341", RADAR_RIGHT = "key_90";
    private static final BlockPos HUB = new BlockPos(10, 240, 10), SINK = HUB.north(2);
    private static final List<BlockPos> ENGINE_POS = List.of(new BlockPos(5,240,3), new BlockPos(5,240,5), new BlockPos(5,240,7));
    private static final List<BlockPos> FCC_POS = List.of(HUB.east(), HUB.south());
    private static MinecraftServer server;
    private static ServerPlayer player;
    private static ItemStack keyboard;
    private static UUID token;
    private static int age;
    private static List<ServerPlayer> radarTestPlayers;
    private static EmbeddedChannel radarTestChannel;
    private static double scanCenter;
    private static final BlockPos ADVANCED_HUB = HUB.west(4);
    private static final ItemStack RADAR_FREQUENCY_FIRST = new ItemStack(Items.COPPER_INGOT);
    private static final ItemStack RADAR_FREQUENCY_SECOND = new ItemStack(Items.LAPIS_LAZULI);
    private static RadarSender radarSender;
    private static boolean advancedRadarTest;

    static void start(MinecraftServer value) { server = value; age = 0; advancedRadarTest = false; }

    @SubscribeEvent public static void tick(ServerTickEvent.Post event) {
        if (server == null || event.getServer() != server) return;
        try {
            run(server.overworld(), ++age);
            if (age == 83) {
                verifyLoaders(server.overworld());
                finish(null);
            }
        } catch (Throwable error) { finish(error); }
    }

    private static void run(ServerLevel level, int tick) throws Exception {
        if (tick == 1) {
            level.setChunkForced(0, 0, true);
            player = FakePlayerFactory.get(level, new GameProfile(UUID.randomUUID(), "KeyboardNative"));
            player.setPos(10.5, 240, 10.5);
            var tab = ModCreativeTabs.MAIN.get();
            tab.buildContents(new CreativeModeTab.ItemDisplayParameters(FeatureFlags.DEFAULT_FLAGS, true, level.registryAccess()));
            require(tab.getDisplayItems().stream().anyMatch(stack -> stack.is(ModItems.WIRELESS_SIGNAL_PROCESSOR.get())),
                    "processor is in the native creative tab with or without wire mod");
            require(level.getRecipeManager().byKey(ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID,
                    "wireless_signal_processor")).isPresent(), "processor recipe loads without wire mod");
            level.setBlockAndUpdate(HUB, ModBlocks.WIRELESS_SIGNAL_PROCESSOR.get().defaultBlockState());
            var states = List.of(ModBlocks.GAS_TURBINE.get().defaultBlockState().setValue(GasTurbineBlock.PART, GasTurbinePart.NEGATIVE),
                    ModBlocks.ZTZ99A_DIESEL_ENGINE.get().defaultBlockState(), ModBlocks.TIGER_I_ENGINE.get().defaultBlockState());
            for (int i = 0; i < ENGINE_POS.size(); i++) {
                level.setBlockAndUpdate(ENGINE_POS.get(i), states.get(i));
                var engine = engine(level, i);
                require(engine.getTerminalType() == RemoteControllerCompat.Type.WIRELESS, "new engines default to native keyboard capture");
                require(engine.applySettings(settings(DRIVE)), "keyboard mappings can be saved before binding a terminal");
            }
            keyboard = ModItems.WIRELESS_CONTROLLER.get().getDefaultInstance(); ControllerSettings.ensureId(keyboard);
            var data = ControllerSettings.data(keyboard);
            ControllerSettings.putBindings(data, List.of(
                    new ControllerSettings.Binding(START, "Ignition", ItemStack.EMPTY, ItemStack.EMPTY, false, "", 0),
                    new ControllerSettings.Binding(DRIVE, "Drive", ItemStack.EMPTY, ItemStack.EMPTY, false, "", 7)), level.registryAccess());
            ControllerSettings.write(keyboard, data);
        }
        if (tick == 4) {
            // The real block entities register through onLoad; the fixture never calls it or ticks consumers manually.
            player.setItemInHand(InteractionHand.MAIN_HAND, AllItems.WRENCH.asStack());
            for (BlockPos pos : ENGINE_POS) {
                GasTurbineBindingHandler.onRightClickBlock(click(pos));
                GasTurbineBindingHandler.onRightClickBlock(click(HUB));
            }
            require(KeyboardControllerInputs.channels(level, HUB).containsAll(Set.of(START, MOD, DRIVE)),
                    "engine-only terminal discovers every mapping without any FCC");
            player.setItemInHand(InteractionHand.MAIN_HAND, keyboard);
            foreignSignals(level, Set.of(START, MOD, DRIVE, FIRE));
            require(FireControlInputRouter.signals(level, HUB, RemoteControllerCompat.Type.WIRELESS).isEmpty(),
                    "foreign wire signals cannot activate a native terminal without a keyboard session");
            ControllerSessions.use(player, InteractionHand.MAIN_HAND, HUB);
            require(ControllerSettings.data(keyboard).hasUUID("Processor"), "ordinary right click pairs the keyboard");
            activate();
            require(ControllerSessions.apiState(player).orElseThrow().effective().containsAll(Set.of(START, MOD, DRIVE)),
                    "engine mappings are sent to the keyboard without redstone or physical cables");
            input(Set.of(START));
        }
        if (tick == 6) {
            for (int i = 0; i < 3; i++) require(!engine(level,i).isEngineEnabled(), "ignition chord needs both keys");
            input(Set.of(START, MOD, DRIVE)); foreignSignals(level, Set.of());
        }
        if (tick == 8) {
            driving(level, DRIVE);
            require(KeyboardControllerInputs.signals(level, HUB).get(START) == 16,
                    "zero redstone strength cannot disable an ignition mapping");
            input(Set.of()); foreignSignals(level, Set.of(START, MOD, DRIVE));
        }
        if (tick == 10) {
            stopped(level);
            for (BlockPos pos : FCC_POS) level.setBlockAndUpdate(pos, ModBlocks.STABILIZER_CONTROLLER.get().defaultBlockState());
        }
        if (tick == 12) {
            for (int i = 0; i < 2; i++) {
                var fcc = fcc(level,i); fcc.bind(BindingSlot.WIRELESS_CONTROLLER_HUB, BindingRef.capture(level,HUB));
                fcc.setRemoteKey(RemoteControllerCompat.Type.WIRELESS, 14, i == 0 ? FIRE : SECOND_FIRE);
            }
            require(ControllerSessions.apiState(player).orElseThrow().effective().containsAll(Set.of(FIRE,SECOND_FIRE)),
                    "all mapped FCCs publish their uses immediately");
            input(Set.of(DRIVE,FIRE,SECOND_FIRE)); foreignSignals(level, Set.of());
        }
        if (tick == 14) {
            driving(level, DRIVE); require(held(fcc(level,0)) && held(fcc(level,1)), "both FCCs read the same independent terminal");
            if (ControllerWireBridge.available()) {
                level.setBlockAndUpdate(SINK, Blocks.IRON_BLOCK.defaultBlockState());
                require(ControllerWireBridge.connect(level,HUB,SINK,Direction.SOUTH,DRIVE), "optional wire can be connected");
                ControllerSessions.mappingsChanged(level,HUB);
                require(cableSignal(level,DRIVE) == 7, "adding a cable while a key is held receives configured strength");
                checkWireChord(level);
            }
            for (int i = 0; i < 3; i++) require(engine(level,i).applySettings(settings(NEXT_DRIVE)), "live engine remap accepted");
            require(ControllerSessions.apiState(player).orElseThrow().effective().contains(NEXT_DRIVE),
                    "saving engine keys refreshes keyboard input ownership immediately");
            input(Set.of(DRIVE));
        }
        if (tick == 16) {
            stopped(level); require(!held(fcc(level,0)) && !held(fcc(level,1)), "released FCC keys clear without wire input");
            input(Set.of(NEXT_DRIVE,FIRE));
        }
        if (tick == 18) {
            driving(level,NEXT_DRIVE); require(held(fcc(level,0)), "remapped engine and FCC receive native input");
            for (int i = 0; i < 3; i++) {
                var engine = engine(level,i); var data = engine.saveWithoutMetadata(level.registryAccess());
                engine.loadWithComponents(data,level.registryAccess());
                require(engine.getTerminalType() == RemoteControllerCompat.Type.WIRELESS
                        && engine.getControlSettings().equals(settings(NEXT_DRIVE)), "engine save/reload keeps native keys and terminal type");
            }
            packet(WirelessControllerActionPayload.STOP,Set.of()); foreignSignals(level,Set.of(NEXT_DRIVE,FIRE));
        }
        if (tick == 20) {
            stopped(level); require(!held(fcc(level,0)), "stop releases FCC despite foreign high signals");
            activate(); input(Set.of(NEXT_DRIVE,FIRE));
        }
        if (tick == 22) { driving(level,NEXT_DRIVE); require(held(fcc(level,0)), "native control restarts normally"); }
        if (tick == 52) {
            stopped(level); require(!held(fcc(level,0)), "missing keyboard heartbeat releases all consumers");
            require(KeyboardControllerInputs.signals(level,HUB).isEmpty(), "expired session has no native signals");
            level.removeBlock(HUB,false);
            level.setBlockAndUpdate(HUB,ModBlocks.WIRELESS_SIGNAL_PROCESSOR.get().defaultBlockState());
            activate(); input(Set.of(NEXT_DRIVE,FIRE));
            require(ControllerSessions.apiState(player).orElseThrow().terminal() == null,
                    "replacement processor does not inherit a saved pairing");
        }
        if (tick == 54) {
            stopped(level); require(!held(fcc(level,0)), "terminal replacement cannot reactivate FCC or engines");
            packet(WirelessControllerActionPayload.STOP,Set.of());
            prepareRadar(level);
        }
        if (tick == 56) {
            require(fcc(level, 0).isAircraftRadarActive(), "radar ignored a signal from an unrelated processor");
            packet(WirelessControllerActionPayload.STOP, Set.of());
            ControllerSessions.use(player, InteractionHand.MAIN_HAND, HUB);
            activate();
            require(ControllerSessions.apiState(player).orElseThrow().effective()
                            .containsAll(Set.of(RADAR_POWER, RADAR_MOD, RADAR_RIGHT)),
                    "the bound processor publishes the radar key and both chord inputs");
            if (ControllerWireBridge.available()) {
                require(ControllerWireBridge.connect(level, HUB, SINK, Direction.NORTH, RADAR_RIGHT),
                        "connect a cable to the radar chord's letter key");
            }
            tapRadarPower();
        }
        if (tick == 58) {
            require(!fcc(level, 0).isAircraftRadarActive(), "a tap routed by the bound processor powers off the radar");
            tapRadarPower();
        }
        if (tick == 60) {
            require(fcc(level, 0).isAircraftRadarActive(), "the processor powers the radar back on");
            input(Set.of(RADAR_MOD));
            input(Set.of(RADAR_MOD, RADAR_RIGHT));
            if (ControllerWireBridge.available()) {
                require(cableSignal(level, RADAR_RIGHT) == 0, "the radar chord does not trigger the letter's cable");
            }
        }
        if (tick == 62) {
            scanCenter = fcc(level, 0).getAircraftRadarSector().centerAzimuth();
            require(scanCenter == 6.0, "holding the processor-routed chord slews 3 degrees per tick");
            input(Set.of(RADAR_RIGHT));
        }
        if (tick == 64) {
            require(fcc(level, 0).getAircraftRadarSector().centerAzimuth() == scanCenter,
                    "releasing the chord modifier stops the slew");
            if (ControllerWireBridge.available()) {
                require(cableSignal(level, RADAR_RIGHT) == 0, "the held letter stays suppressed after the modifier is released");
                BlockPos wheelSink = SINK.west();
                level.setBlockAndUpdate(wheelSink, Blocks.IRON_BLOCK.defaultBlockState());
                require(ControllerWireBridge.connect(level, HUB, wheelSink, Direction.NORTH, "scroll_up"),
                        "connect a cable to the wheel channel");
                require(fcc(level, 0).setRemoteKey(RemoteControllerCompat.Type.WIRELESS, 4, RADAR_MOD + "+scroll_up"),
                        "bind a wheel chord on the fire control computer");
                input(Set.of(RADAR_MOD));
                scroll(3);
                input(Set.of());
            }
        }
        if (tick >= 64 && tick <= 70 && ControllerWireBridge.available()) {
            require(cableSignal(level, "scroll_up") == 0, "queued chord notches stay off the cable after modifier release");
        }
        if (tick == 71) {
            if (ControllerWireBridge.available()) {
                scroll(1);
                require(cableSignal(level, "scroll_up") == ControllerSettings.DEFAULT_SIGNAL_STRENGTH,
                        "a fresh standalone wheel notch still powers its cable");
            }
            packet(WirelessControllerActionPayload.STOP, Set.of());
        }
        if (tick >= 72) verifyRadarInputs(level, tick);
    }

    private static void verifyRadarInputs(ServerLevel level, int tick) {
        var controller = fcc(level, 0);
        if (tick == 72) {
            require(controller.setAircraftRadarFrequency(Action.TOGGLE_POWER, RADAR_FREQUENCY_FIRST, RADAR_FREQUENCY_SECOND),
                    "a radar action accepts a Create frequency pair");
            radarSender = new RadarSender();
            Create.REDSTONE_LINK_NETWORK_HANDLER.addToNetwork(level, radarSender);
            radarSender.power(level, 15);
            radarSender.power(level, 0);
        }
        if (tick == 73) {
            require(!controller.isAircraftRadarActive(), "a wireless redstone pulse ending before the next tick toggles radar power");
            radarSender.power(level, 15);
        }
        if (tick == 75) {
            require(controller.isAircraftRadarActive(), "held redstone toggles radar power only once");
            radarSender.power(level, 0);
            require(controller.setAircraftRadarFrequency(Action.TOGGLE_POWER, ItemStack.EMPTY, ItemStack.EMPTY),
                    "clear the radar power channel");
            require(controller.setAircraftRadarFrequency(Action.SCAN_RIGHT, RADAR_FREQUENCY_FIRST, RADAR_FREQUENCY_SECOND),
                    "reuse the channel for radar scan");
            radarSender.power(level, 15);
        }
        if (tick == 77) {
            require(controller.isAircraftRadarActive() && controller.getAircraftRadarSector().centerAzimuth() == 6.0,
                    "the held redstone channel slews the radar each tick and no longer toggles power");
            radarSender.power(level, 0);
            Create.REDSTONE_LINK_NETWORK_HANDLER.removeFromNetwork(level, radarSender);
            radarSender = null;

            var terminal = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("drivebywire:tweaked_controller_hub"));
            var item = BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse("create_tweaked_controllers:tweaked_linked_controller"));
            if (terminal.isPresent() && item.isPresent()) {
                level.setBlockAndUpdate(ADVANCED_HUB, terminal.get().defaultBlockState());
                controller.bind(BindingSlot.TWEAKED_CONTROLLER_HUB, BindingRef.capture(level, ADVANCED_HUB));
                var remote = new ItemStack(item.get());
                CustomData.update(DataComponents.CUSTOM_DATA, remote, tag -> tag.putLong("DriveByWireHub", ADVANCED_HUB.asLong()));
                player.setItemInHand(InteractionHand.MAIN_HAND, remote);
                require(!controller.setAircraftRadarAdvancedKey(Action.SCAN_LEFT, "key_87"),
                        "advanced radar mapping rejects an unsupported slot");
                require(controller.setAircraftRadarAdvancedKey(Action.SCAN_LEFT, "buttonB")
                                && controller.setAircraftRadarAdvancedKey(Action.TOGGLE_POWER, "buttonA"),
                        "advanced radar mapping accepts valid slots");
                advancedRadarTest = true;
            }
            var registries = level.registryAccess();
            var saved = controller.saveWithoutMetadata(registries);
            String settingsTag = StabilizerControllerBlockEntity.RADAR_INPUT_SETTINGS_TAG;
            var copy = new StabilizerControllerBlockEntity(controller.getBlockPos(), controller.getBlockState());
            copy.loadWithComponents(saved, registries);
            var settings = controller.inputUiState().getCompound(settingsTag);
            require(settings.equals(copy.saveWithoutMetadata(registries).getCompound(settingsTag))
                            && ItemStack.parseOptional(registries, settings.getCompound(Action.SCAN_RIGHT.bindingTag())
                                    .getCompound("First")).is(Items.COPPER_INGOT),
                    "radar input settings round-trip and reach the input screen");
            saved.remove(settingsTag);
            saved.put("AircraftTargetCycleWireless", settings.getCompound(Action.SCAN_RIGHT.bindingTag()).copy());
            saved.getCompound("AdvancedRemoteKeys").putString("8", "buttonX");
            copy.loadWithComponents(saved, registries);
            var migrated = copy.saveWithoutMetadata(registries).getCompound(settingsTag).getCompound(Action.CYCLE_TARGET.bindingTag());
            require(migrated.getString("AdvancedKey").equals("buttonX")
                            && ItemStack.parseOptional(registries, migrated.getCompound("Second")).is(Items.LAPIS_LAZULI),
                    "older aircraft target-cycle settings migrate to the matching radar action");
            if (advancedRadarTest) advancedRadarInput(Set.of("buttonB"));
        }
        if (tick == 79) {
            require(controller.getAircraftRadarSector().centerAzimuth() == (advancedRadarTest ? 0.0 : 6.0),
                    "the advanced slot slews while held and released redstone does not continue to slew");
            if (advancedRadarTest) advancedRadarInput(Set.of("buttonA"));
        }
        if (tick == 81 && advancedRadarTest) {
            require(!controller.isAircraftRadarActive(), "holding an advanced slot toggles radar power only once");
            advancedRadarInput(Set.of());
        }
        if (tick == 82 && advancedRadarTest) advancedRadarInput(Set.of("buttonA"));
        if (tick == 83 && advancedRadarTest) {
            require(controller.isAircraftRadarActive(), "a fresh advanced press powers the radar back on");
            RemoteControlTracker.clear(player);
        }
    }

    private static void advancedRadarInput(Set<String> keys) {
        var type = RemoteControllerCompat.Type.ADVANCED;
        RemoteControlTracker.update(player, true, type, ADVANCED_HUB);
        RemoteInputTracker.update(player, type, ADVANCED_HUB, keys);
    }

    private static void verifyLoaders(ServerLevel level) {
        boolean modernWarfare = ModList.get().isLoaded("cbcmodernwarfare");
        BlockPos processor = new BlockPos(8, 240, 13);
        level.setBlockAndUpdate(processor, ModBlocks.WIRELESS_SIGNAL_PROCESSOR.get().defaultBlockState());
        player.setPos(8.5, 240, 12.5);
        player.setShiftKeyDown(false);
        var loaders = new ArrayList<CannonAutoLoader>();
        for (var block : List.of(ModBlocks.MZ_LOADER.get(), ModBlocks.MZ_LOADER_NEW.get(),
                ModBlocks.AZ_LOADER.get(), ModBlocks.TYPE_10_LOADER.get())) {
            BlockPos pos = processor.west(loaders.size() + 1);
            level.setBlockAndUpdate(pos, block.defaultBlockState());
            BlockEntity entity = level.getBlockEntity(pos);
            var loader = (CannonAutoLoader) entity;
            loaders.add(loader);
            player.setItemInHand(InteractionHand.MAIN_HAND, AllItems.WRENCH.asStack());
            StabilizerBindingHandler.onRightClickBlock(click(pos));
            StabilizerBindingHandler.onRightClickBlock(click(processor));
            require(loader.selection().connected(RemoteControllerCompat.Type.WIRELESS), "wrench binds loader to native processor");
            if (modernWarfare) {
                require(insert(loader, MzAmmo.AP.stack()) && insert(loader, MzAmmo.HE.stack()), "loader stocks two types");
                require(MzAmmo.of(loader.getNextCartridge()) == MzAmmo.AP, "loader starts on the closest cartridge");
            } else {
                verifyMissingAmmo(level, entity, loader);
            }
        }
        player.setItemInHand(InteractionHand.MAIN_HAND, keyboard);
        ControllerSessions.use(player, InteractionHand.MAIN_HAND, processor);
        activate();
        var keys = ControllerSessions.apiState(player).orElseThrow().effective();
        require(keys.contains("key_50") == modernWarfare, "only available loader ammo contributes its key");
        input(Set.of("key_50"));
        input(Set.of());
        for (var loader : loaders) {
            require(modernWarfare ? MzAmmo.of(loader.getNextCartridge()) == MzAmmo.HE
                    : loader.getNextCartridge().isEmpty(), "native tap selects the next available round in " + loader.getBlockPos());
        }
        packet(WirelessControllerActionPayload.STOP, Set.of());
        for (var loader : loaders) level.removeBlock(loader.getBlockPos(), false);
        level.removeBlock(processor, false);
        System.out.println("PASS: all loaders, wrench binding and native keyboard input; cbcmodernwarfare=" + modernWarfare);
    }

    private static void verifyMissingAmmo(ServerLevel level, BlockEntity entity, CannonAutoLoader loader) {
        var registries = level.registryAccess();
        var saved = entity.saveWithoutMetadata(registries);
        saved.putInt("Slots", 3);
        saved.putInt("AnnihilationSlots", 2);
        saved.remove("MzContents");
        entity.loadWithComponents(saved, registries);
        require(loader.getSlotCount() == 0, "removed ammo does not occupy legacy slots");

        var cartridge = new CompoundTag();
        cartridge.putString("id", MzAmmo.HE.cartridge.toString());
        cartridge.putInt("count", 1);
        var contents = new CompoundTag();
        contents.put("0", cartridge);
        saved.put("MzContents", contents);
        var history = saved.getCompound("MzShortcuts");
        history.putInt("Count", 1);
        history.putString("Type0", MzAmmo.HE.name());
        history.putString("Key0", "key_50");
        history.putString("Button0", "buttonA");
        entity.loadWithComponents(saved, registries);
        require(loader.getSlotCount() == 0 && loader.selection().shortcuts().isEmpty(), "removed ammo stays out of inventory and settings");
        require(entity.saveWithoutMetadata(registries).getCompound("MzShortcuts").equals(history), "saved bindings survive an optional mod removal");
    }

    private static boolean insert(CannonAutoLoader loader, ItemStack cartridge) {
        return switch (loader) {
            case MzLoaderBlockEntity mz -> mz.insertRound(cartridge);
            case AzLoaderBlockEntity az -> az.insertRound(cartridge);
            case Type10LoaderBlockEntity bustle -> bustle.insertRound(cartridge);
            default -> throw new AssertionError("Unexpected loader " + loader);
        };
    }

    private static final class RadarSender implements IRedstoneLinkable {
        private int strength;

        void power(ServerLevel level, int strength) {
            this.strength = strength;
            Create.REDSTONE_LINK_NETWORK_HANDLER.updateNetworkOf(level, this);
        }

        @Override public int getTransmittedStrength() { return strength; }
        @Override public void setReceivedStrength(int strength) {}
        @Override public boolean isListening() { return false; }
        @Override public boolean isAlive() { return server != null; }
        @Override public BlockPos getLocation() { return HUB.north(); }
        @Override public Couple<Frequency> getNetworkKey() {
            return Couple.create(Frequency.of(RADAR_FREQUENCY_FIRST), Frequency.of(RADAR_FREQUENCY_SECOND));
        }
    }

    private static void checkWireChord(ServerLevel level) throws Exception {
        var fcc = fcc(level, 0);
        var type = RemoteControllerCompat.Type.WIRELESS;
        require(fcc.setRemoteKey(type, 3, RADAR_MOD), "keep Ctrl mapped when rebinding the chord later");
        require(fcc.setRemoteKey(type, 4, RADAR_MOD + "+" + DRIVE), "bind Ctrl plus the wired key on the FCC");

        input(Set.of());
        input(Set.of(RADAR_MOD));
        input(Set.of(RADAR_MOD, DRIVE));
        require(cableSignal(level, DRIVE) == 0, "the configured chord suppresses the single-key cable");
        require(ControllerInput.signal(KeyboardControllerInputs.signals(level, HUB), RADAR_MOD + "+" + DRIVE) == 16,
                "fire control still receives the configured chord");
        input(Set.of(DRIVE));
        require(cableSignal(level, DRIVE) == 0, "releasing Ctrl does not trigger the held key's cable");
        input(Set.of());
        input(Set.of(DRIVE));
        require(cableSignal(level, DRIVE) == 7, "pressing the letter alone still powers the cable at its configured strength");

        input(Set.of());
        require(fcc.setRemoteKey(type, 4, MOD + "+" + DRIVE), "replace the chord without changing the live set of keys");
        input(Set.of(RADAR_MOD, DRIVE));
        require(cableSignal(level, DRIVE) == 7, "the previous modifier no longer suppresses the cable");
        input(Set.of());
        input(Set.of(MOD, DRIVE));
        require(cableSignal(level, DRIVE) == 0, "the newly bound modifier suppresses the cable immediately");

        fcc.setRemoteKey(type, 3, "");
        fcc.setRemoteKey(type, 4, "");
        input(Set.of());
        input(Set.of(DRIVE, FIRE, SECOND_FIRE));
    }

    @SuppressWarnings("unchecked")
    private static void prepareRadar(ServerLevel level) throws Exception {
        BlockPos otherProcessor = HUB.west(2);
        BlockPos radarPos = HUB.east(3);
        BlockPos seatPos = HUB.south(3);
        level.setBlockAndUpdate(otherProcessor, ModBlocks.WIRELESS_SIGNAL_PROCESSOR.get().defaultBlockState());
        var radar = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("mianbaos_modernwarfare:jetradar"))
                .orElseThrow();
        level.setBlockAndUpdate(radarPos, radar.defaultBlockState());
        level.setBlockAndUpdate(seatPos, AllBlocks.SEATS.get(DyeColor.RED).getDefaultState());

        var seat = new SeatEntity(level);
        seat.setPos(Vec3.atCenterOf(seatPos));
        var vehicle = Entity.class.getDeclaredField("vehicle");
        vehicle.setAccessible(true);
        vehicle.set(player, seat);
        var players = PlayerList.class.getDeclaredField("players");
        players.setAccessible(true);
        radarTestPlayers = (List<ServerPlayer>) players.get(level.getServer().getPlayerList());
        // Time-sync and other broadcast checks expect a channel on listed players.
        var channel = Connection.class.getDeclaredField("channel");
        channel.setAccessible(true);
        radarTestChannel = new EmbeddedChannel();
        channel.set(player.connection.getConnection(), radarTestChannel);
        radarTestPlayers.add(player);

        var controller = fcc(level, 0);
        controller.bind(BindingSlot.SEAT, BindingRef.capture(level, seatPos));
        controller.bind(BindingSlot.AIRCRAFT_RADAR, BindingRef.capture(level, radarPos));
        controller.bind(BindingSlot.WIRELESS_CONTROLLER_HUB, BindingRef.capture(level, HUB));
        require(controller.setAircraftRadarKey(Action.TOGGLE_POWER, RADAR_POWER), "configure radar power key");
        require(controller.setAircraftRadarKey(Action.SCAN_RIGHT, RADAR_MOD + "+" + RADAR_RIGHT), "configure radar chord");

        var otherController = fcc(level, 1);
        otherController.bind(BindingSlot.WIRELESS_CONTROLLER_HUB, BindingRef.capture(level, otherProcessor));
        otherController.setRemoteKey(RemoteControllerCompat.Type.WIRELESS, 1, RADAR_POWER);
        ControllerSessions.use(player, InteractionHand.MAIN_HAND, otherProcessor);
        activate();
        require(ControllerSessions.apiState(player).orElseThrow().effective().contains(RADAR_POWER),
                "the unrelated processor receives the same key for its own mapping");
        tapRadarPower();
    }

    private static void tapRadarPower() {
        input(Set.of(RADAR_POWER));
        input(Set.of());
    }

    private static EngineControlSettings settings(String key) {
        return new EngineControlSettings(150,START+"+"+MOD,
                List.of(new EngineDriveBehavior(List.of(key),256,128,128,128,128,128)));
    }
    private static void activate() {
        ControllerSessions.use(player,InteractionHand.MAIN_HAND,null);
        token = ControllerSessions.apiState(player).orElseThrow().token();
    }
    private static void input(Set<String> keys) { packet(WirelessControllerActionPayload.INPUT,keys); }
    private static void scroll(int steps) {
        CompoundTag data = new CompoundTag();
        data.putUUID("Session", token);
        data.putString("Wheel", "scroll_up");
        data.putInt("Steps", steps);
        ControllerSessions.handle(player, new WirelessControllerActionPayload(WirelessControllerActionPayload.SCROLL, data));
    }
    private static void packet(int action,Set<String> keys) {
        CompoundTag data = new CompoundTag(); data.putUUID("Session",token); data.put("Pressed",ControllerSessions.strings(keys));
        ControllerSessions.handle(player,new WirelessControllerActionPayload(action,data));
    }
    private static PlayerInteractEvent.RightClickBlock click(BlockPos pos) {
        return new PlayerInteractEvent.RightClickBlock(player,InteractionHand.MAIN_HAND,pos,
                new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(pos),Direction.UP,pos,false));
    }
    private static GasTurbineBlockEntity engine(ServerLevel level,int index) { return (GasTurbineBlockEntity)level.getBlockEntity(ENGINE_POS.get(index)); }
    private static StabilizerControllerBlockEntity fcc(ServerLevel level,int index) { return (StabilizerControllerBlockEntity)level.getBlockEntity(FCC_POS.get(index)); }
    private static boolean held(StabilizerControllerBlockEntity fcc) throws Exception {
        var field = StabilizerControllerBlockEntity.class.getDeclaredField("remoteInputPressed"); field.setAccessible(true);
        return ((boolean[])field.get(fcc))[14];
    }
    private static void driving(ServerLevel level,String key) {
        for (int i = 0; i < 3; i++) {
            var engine = engine(level,i);
            require(engine.isEngineEnabled() && engine.getTargetLeftSpeed()==256 && engine.getTargetRightSpeed()==128,
                    "engine " + i + " follows " + key + " through real server ticks");
        }
    }
    private static void stopped(ServerLevel level) {
        for (int i = 0; i < 3; i++) require(engine(level,i).getTargetMagnitude()==0, "engine " + i + " drive released");
    }
    private static void foreignSignals(ServerLevel level,Set<String> values) throws Exception {
        if (!ControllerWireBridge.available()) return;
        Class<?> store = Class.forName("edn.stratodonut.drivebywire.compat.ControllerSignalStore");
        store.getMethod("clear",Level.class,BlockPos.class).invoke(null,level,HUB);
        for (String key : values) store.getMethod("setSignal",Level.class,BlockPos.class,String.class,int.class).invoke(null,level,HUB,key,16);
    }
    private static int cableSignal(ServerLevel level,String key) throws Exception {
        var network = Class.forName("edn.stratodonut.drivebywire.wire.WireNetworkManager").getMethod("get",Level.class).invoke(null,level);
        var signals = (Map<?,?>)network.getClass().getMethod("getSourceSignals",BlockPos.class).invoke(network,HUB);
        return signals.get(key) instanceof Number value ? value.intValue() : 0;
    }
    private static void finish(Throwable error) {
        if (radarTestPlayers != null) {
            radarTestPlayers.remove(player);
            radarTestPlayers = null;
        }
        if (radarTestChannel != null) {
            radarTestChannel.finishAndReleaseAll();
            radarTestChannel = null;
        }
        if (error != null) StabilizedTurret.LOGGER.error("KEYBOARD NATIVE INTEGRATION FAILED at tick " + age,error);
        boolean wire = ControllerWireBridge.available();
        String result = error == null ? "PASS: native tab/recipe, gameplay pairing, engines, FCC bindings, remapping, persistence, stop, timeout, replacement, paired radar power and held scan chord, radar redstone and settings migration"
                + (advancedRadarTest ? ", advanced radar power and held scan" : "")
                + (wire ? ", single-key cable chord suppression" : "") + ", all loaders; wire=" + wire
                : "FAIL at tick " + age + ": " + error;
        try { Files.writeString(Path.of("keyboard-native-result.txt"),result); }
        catch (Exception failure) { throw new RuntimeException(failure); }
        System.out.println(result);
        var finished = server; server = null; finished.halt(false);
    }
    private static void require(boolean value,String message) { if (!value) throw new AssertionError(message); }
}

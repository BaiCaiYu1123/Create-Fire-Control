package com.hooya.stabilizedturret.content.remote;

import com.hooya.stabilizedturret.content.controller.ControllerTracker;
import com.hooya.stabilizedturret.content.controller.RemoteControllerCompat;
import com.hooya.stabilizedturret.content.controller.RemoteTerminalDetector;
import com.hooya.stabilizedturret.content.turbine.GasTurbineBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Native keyboard -> paired processor -> FCC/engine mappings. No wire API is used by this path. */
public final class KeyboardControllerInputs {
    record Mappings(Set<String> channels, Set<List<String>> fireControlChords) {
        static final Mappings EMPTY = new Mappings(Set.of(), Set.of());
    }

    public static Map<String, Integer> signals(Level level, BlockPos terminal) {
        if (!(level instanceof ServerLevel) || terminal == null || !level.hasChunkAt(terminal)
                || !(level.getBlockEntity(terminal) instanceof WirelessSignalProcessorBlockEntity)) return Map.of();
        return ControllerSessions.inputSnapshot(level, terminal).signals();
    }

    public static Set<String> channels(ServerLevel level, BlockPos terminal) {
        return mappings(level, terminal).channels();
    }

    static Mappings mappings(ServerLevel level, BlockPos terminal) {
        Set<String> channels = new HashSet<>();
        Set<List<String>> chords = new HashSet<>();
        for (var controller : ControllerTracker.loadedControllers()) {
            if (controller.isRemoved() || controller.getLevel() != level
                    || !RemoteTerminalDetector.ownsTerminal(controller, level, terminal, RemoteControllerCompat.Type.WIRELESS)) continue;
            Set<String> bindings = new HashSet<>(controller.getRemoteKeys(RemoteControllerCompat.Type.WIRELESS));
            if (controller.hasAircraftRadar()) {
                bindings.addAll(controller.getAircraftRadarKeys().bindings().values());
            }
            for (String key : bindings) {
                List<String> inputs = ControllerInput.chordInputs(key);
                channels.addAll(inputs);
                if (inputs.size() == 2) chords.add(inputs);
            }
        }
        // Engines bind to the processor themselves; no FCC is required for discovery or input.
        channels.addAll(GasTurbineBlockEntity.channelsForTerminal(level, terminal));
        com.hooya.stabilizedturret.content.loader.MzLoaderAutomation.collectKeys(level, terminal, channels);
        return new Mappings(Set.copyOf(channels), Set.copyOf(chords));
    }

    private KeyboardControllerInputs() { }
}

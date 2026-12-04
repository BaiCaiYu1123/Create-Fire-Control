package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.content.remote.ControllerInput;
import com.hooya.stabilizedturret.network.AircraftRadarControlPayload.Action;
import io.netty.buffer.ByteBuf;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** The physical key or mouse button assigned to each action on one fire control computer. */
public record AircraftRadarKeys(Map<Action, String> bindings) {
    public static final List<Action> ACTIONS = Arrays.stream(Action.values())
            .filter(action -> action.bindingTag() != null).toList();
    public static final AircraftRadarKeys DEFAULT = new AircraftRadarKeys(Map.of(Action.LOCK, "key_82"));
    private static final String TAG = "AircraftRadarKeys";
    private static final StreamCodec<ByteBuf, String> CHANNEL_CODEC = ByteBufCodecs.stringUtf8(32);
    public static final StreamCodec<ByteBuf, AircraftRadarKeys> STREAM_CODEC = StreamCodec.of(
            (buffer, keys) -> {
                for (Action action : ACTIONS) CHANNEL_CODEC.encode(buffer, keys.key(action));
            },
            buffer -> {
                Map<Action, String> bindings = new EnumMap<>(Action.class);
                for (Action action : ACTIONS) bindings.put(action, CHANNEL_CODEC.decode(buffer));
                return new AircraftRadarKeys(bindings);
            });

    public AircraftRadarKeys {
        Map<Action, String> normalized = new EnumMap<>(Action.class);
        for (Action action : ACTIONS) {
            String key = bindings.get(action);
            if (key != null && !key.isEmpty() && accepts(key)) normalized.put(action, key);
        }
        bindings = Map.copyOf(normalized);
    }

    public AircraftRadarKeys(String search, String distance, String mode, String lock) {
        this(Map.of(Action.CYCLE_SEARCH, Objects.toString(search, ""),
                Action.CYCLE_DISTANCE, Objects.toString(distance, ""),
                Action.CYCLE_MODE, Objects.toString(mode, ""), Action.LOCK, Objects.toString(lock, "")));
    }

    public String key(Action action) {
        return bindings.getOrDefault(action, "");
    }

    public List<String> inputs(Action action) {
        return ControllerInput.chordInputs(key(action));
    }

    AircraftRadarKeys with(Action action, String key) {
        Map<Action, String> updated = new EnumMap<>(Action.class);
        updated.putAll(bindings);
        updated.put(action, key);
        return new AircraftRadarKeys(updated);
    }

    static boolean accepts(String key) {
        return key.isEmpty() || !ControllerInput.chordInputs(key).isEmpty();
    }

    void save(CompoundTag tag) {
        CompoundTag keys = new CompoundTag();
        for (Action action : ACTIONS) keys.putString(action.bindingTag(), key(action));
        tag.put(TAG, keys);
    }

    public static AircraftRadarKeys load(CompoundTag tag) {
        CompoundTag keys = tag.getCompound(TAG);
        Map<Action, String> bindings = new EnumMap<>(Action.class);
        for (Action action : ACTIONS) {
            String bindingTag = action.bindingTag();
            String key = keys.contains(bindingTag, Tag.TAG_STRING) ? keys.getString(bindingTag)
                    : action == Action.CYCLE_TARGET ? tag.getCompound("WirelessRemoteKeys")
                            .getString(Integer.toString(StabilizerControllerBlockEntity.LEGACY_AIRCRAFT_TARGET_CYCLE))
                    : DEFAULT.key(action);
            bindings.put(action, key);
        }
        return new AircraftRadarKeys(bindings);
    }
}

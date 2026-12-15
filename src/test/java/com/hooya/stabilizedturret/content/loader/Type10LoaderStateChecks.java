package com.hooya.stabilizedturret.content.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hooya.stabilizedturret.client.renderer.Type10CannonBreechRenderer;
import com.hooya.stabilizedturret.client.renderer.Type10LoaderModel;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Checks stock removal independently of the unmodified source animation and breech mesh. */
public final class Type10LoaderStateChecks {
    public static void main(String[] args) throws Exception {
        for (int mask = 0; mask <= Type10LoaderBlockEntity.SLOT_MASK; mask++) {
            var rack = new MzAmmo[Type10LoaderBlockEntity.MAX_LOADED];
            for (int i = 0; i < rack.length; i++) {
                if ((mask & (1 << i)) != 0) rack[i] = i % 2 == 0 ? MzAmmo.AP : MzAmmo.HE;
            }
            int slot = MzRack.choose(rack, 0, MzAmmo.HE, null, false);
            require(mask == 0 ? slot == -1 : (mask & (1 << slot)) != 0, "Selected empty bustle slot");
            if ((mask & 0x0aaa) != 0) require(rack[slot] == MzAmmo.HE, "Did not select requested type");
        }
        checkResources();
        Type10LoaderPlaybackChecks.check();
        System.out.println("Type 10: all 8192 slot masks, 13 loading paths, sound and breech resources PASS");
    }

    private static void checkResources() throws Exception {
        JsonObject geo = resource("geo/type_10_loader.geo.json")
                .getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject();
        Map<String, JsonObject> bones = new HashMap<>();
        int cubeCount = 0;
        for (var element : geo.getAsJsonArray("bones")) {
            JsonObject bone = element.getAsJsonObject();
            require(bones.put(bone.get("name").getAsString(), bone) == null, "Duplicate bone");
            if (bone.has("cubes")) cubeCount += bone.getAsJsonArray("cubes").size();
        }
        require(cubeCount == 427, "Preserve all source loader geometry");
        JsonObject animations = resource("animations/type_10_loader.animation.json").getAsJsonObject("animations");
        require(animations.size() == 13, "Every physical slot must have an animation");
        for (int slot = 1; slot <= 13; slot++) {
            String shell = Type10LoaderModel.SHELL_BONES[slot - 1];
            require(bones.get(shell).get("parent").getAsString().equals("apfsds"), "Wrong ammunition parent");
            JsonObject clip = animations.getAsJsonObject(Type10LoaderBlockEntity.animationName(slot));
            var original = animations.getAsJsonObject(Type10LoaderBlockEntity.ANIMATION_NAME);
            require(clip.get("animation_length").equals(original.get("animation_length")), "Variant duration");
            require(clip.get("sound_effects").equals(original.get("sound_effects")), "Variant sound");
            var tracks = clip.getAsJsonObject("bones");
            for (String group : Type10LoaderModel.SHELL_BONES)
                require(tracks.has(group) == shell.equals(group), "Moved wrong slot");
            require(tracks.has("Chain17") && tracks.has("Chain18"), "New chain tracks missing");
            var positions = tracks.getAsJsonObject(shell).getAsJsonObject("position");
            var end = positions.getAsJsonArray("2.48");
            var target = bones.get(shell).getAsJsonArray("pivot");
            var center = bones.get(Type10LoaderModel.SHELL_BONES[0]).getAsJsonArray("pivot");
            require(Math.abs(-target.get(0).getAsDouble() - end.get(0).getAsDouble() + center.get(0).getAsDouble()) < 1e-5
                    && Math.abs(target.get(1).getAsDouble() + end.get(1).getAsDouble() - center.get(1).getAsDouble()) < 1e-5
                    && end.get(2).getAsDouble() == -39, "Shell misses the source rammer line");
            require(tracks.getAsJsonObject(shell).getAsJsonObject("scale").getAsJsonArray("2.64").get(0)
                    .getAsDouble() < 1e-5, "Shell remains visible in the chamber");
        }
        JsonObject animation = animations.getAsJsonObject(Type10LoaderBlockEntity.ANIMATION_NAME);
        require(animation != null, "Play the original animation at every inventory level");
        require(Math.ceil(animation.get("animation_length").getAsDouble() * 20)
                == Type10LoaderBlockEntity.ANIM_TICKS, "Server and animation durations differ");
        require(animation.getAsJsonObject("sound_effects").getAsJsonObject("0").get("effect")
                .getAsString().equals("create_fire_control:type_10_loader"), "Missing source sound cue");
        JsonObject tracks = animation.getAsJsonObject("bones");
        for (String name : tracks.keySet()) require(bones.containsKey(name), "Animation references missing bone");
        for (String shell : Type10LoaderModel.SHELL_BONES) {
            require(tracks.has(shell) == shell.equals("APFSDS-1"),
                    "Original APFSDS-1 animation must not move to the highest stock slot");
        }
        checkOriginalKeyframes(animation);
        require(Type10LoaderBlockEntity.OPEN_BREECH_TICKS < Type10LoaderBlockEntity.INSERT_TICKS
                && Type10LoaderBlockEntity.INSERT_TICKS < Type10LoaderBlockEntity.CLOSE_BREECH_TICKS
                && Type10LoaderBlockEntity.CLOSE_BREECH_TICKS < Type10LoaderBlockEntity.ANIM_TICKS,
                "Open, insert, close and finish must remain ordered");
        require(Type10CannonBreechRenderer.OPEN_TRAVEL == 5.0F / 16.0F, "Breech must open by exactly five pixels");
        require(resource("models/block/type_10_cannon_breech.json").getAsJsonArray("elements").isEmpty(),
                "Static block model must not duplicate the recoil body");
        require(countVertices("body") == 27 * 36, "Keep the 27 non-group cubes in the body");
        require(countVertices("sliding_block") == 9 * 36, "Only the nine group cubes slide");
        require(countVertices("item") == 36 * 36, "Inventory icon needs the whole closed breech");
        try (var sound = Type10LoaderStateChecks.class.getResourceAsStream(
                "/assets/create_fire_control/sounds/type_10_loader.ogg")) {
            require(sound != null && new String(sound.readNBytes(4), StandardCharsets.US_ASCII).equals("OggS"),
                    "Missing playable Vorbis resource");
        }
    }

    private static void checkOriginalKeyframes(JsonObject exported) throws Exception {
        // This fixture is the original uploaded model's data, independent of the converter.
        JsonObject fixture = resource("fixtures/type_10_loader_source_animation.json");
        Map<String, String> groupNames = new HashMap<>();
        for (var element : fixture.getAsJsonArray("groups")) {
            JsonObject group = element.getAsJsonObject();
            groupNames.put(group.get("uuid").getAsString(), group.get("name").getAsString());
        }
        JsonObject original = fixture.getAsJsonObject("animation");
        require(original.get("name").getAsString().equals(Type10LoaderBlockEntity.ANIMATION_NAME),
                "Preserve the source animation name");
        require(exported.get("animation_length").equals(original.get("length")), "Preserve source duration");
        require(exported.get("loop").getAsString().equals("hold_on_last_frame"), "Preserve source hold mode");
        JsonObject expected = new JsonObject();
        for (var entry : original.getAsJsonObject("animators").entrySet()) {
            String name = groupNames.get(entry.getKey());
            if (name == null) continue;
            JsonArray keyframes = entry.getValue().getAsJsonObject().getAsJsonArray("keyframes");
            if (keyframes == null) continue;
            JsonObject channels = new JsonObject();
            for (var element : keyframes) {
                JsonObject frame = element.getAsJsonObject();
                String channel = frame.get("channel").getAsString();
                if (!java.util.Set.of("position", "rotation", "scale").contains(channel)) continue;
                JsonObject point = frame.getAsJsonArray("data_points").get(0).getAsJsonObject();
                JsonArray vector = new JsonArray();
                for (String axis : new String[]{"x", "y", "z"}) {
                    double value = point.get(axis).getAsDouble();
                    if (channel.equals("rotation") && !axis.equals("z")) value = -value;
                    vector.add(value);
                }
                if (!channels.has(channel)) channels.add(channel, new JsonObject());
                String time = frame.get("time").getAsBigDecimal().stripTrailingZeros().toPlainString();
                channels.getAsJsonObject(channel).add(time.contains(".") ? time : time + ".0", vector);
            }
            if (!channels.isEmpty()) expected.add(name, channels);
        }
        require(exported.getAsJsonObject("bones").equals(expected),
                "All original bone targets, keyframe times and values must be preserved exactly");
    }

    private static long countVertices(String part) throws Exception {
        try (var reader = new java.io.BufferedReader(new InputStreamReader(
                Type10LoaderStateChecks.class.getResourceAsStream("/assets/create_fire_control/models/block/"
                        + "type_10_cannon_breech/" + part + ".obj"), StandardCharsets.UTF_8))) {
            return reader.lines().filter(line -> line.startsWith("v ")).count();
        }
    }

    private static JsonObject resource(String path) throws Exception {
        try (var reader = new InputStreamReader(Type10LoaderStateChecks.class.getResourceAsStream(
                "/assets/create_fire_control/" + path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

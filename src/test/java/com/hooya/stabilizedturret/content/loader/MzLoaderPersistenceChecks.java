package com.hooya.stabilizedturret.content.loader;

import net.minecraft.nbt.CompoundTag;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hooya.stabilizedturret.client.renderer.MzLoaderModel;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;

/** Covers the legacy int-to-long tick migration and redstone reload initialization. */
public final class MzLoaderPersistenceChecks {
    public static void main(String[] args) throws Exception {
        selection();
        animations();
        newModelAnimations();
        com.hooya.stabilizedturret.client.renderer.MzRoundModelChecks.check();
        CompoundTag legacy = new CompoundTag();
        legacy.putInt("PlayUntilTick", Integer.MAX_VALUE - 10);
        if (MzLoaderBlockEntity.readPlayUntilTick(legacy) != Integer.MAX_VALUE - 10L) {
            throw new AssertionError("legacy integer PlayUntilTick did not migrate");
        }

        long future = (long) Integer.MAX_VALUE + 123_456L;
        CompoundTag current = new CompoundTag();
        current.putLong("PlayUntilTick", future);
        if (MzLoaderBlockEntity.readPlayUntilTick(current) != future) {
            throw new AssertionError("long PlayUntilTick was not preserved");
        }
    }

    private static void selection() {
        MzAmmo[] rack = new MzAmmo[24];
        require(MzRack.choose(rack, 0, null, null) == -1, "empty");
        rack[0] = MzAmmo.AP;
        rack[1] = rack[4] = rack[9] = MzAmmo.HE;
        rack[23] = MzAmmo.SMOKE;
        require(MzRack.choose(rack, 0, null, null) == 23, "already aligned");
        require(MzRack.choose(rack, 3, null, MzAmmo.HE) == 1, "repeat in reverse");
        require(MzRack.choose(rack, 23, MzAmmo.AP, MzAmmo.HE) == 0, "request across wrap");
        require(MzRack.choose(rack, 0, null, MzAmmo.APDS) == 1, "most stocked before distance");
        require(MzRack.choose(rack, 4, MzAmmo.HE, null) == 4, "nearest duplicate");
        rack[1] = rack[4] = null;
        require(MzRack.choose(rack, 5, null, MzAmmo.APDS) == 0, "nearest stock tie");
        require(MzRack.choose(rack, 17, null, MzAmmo.APDS) == 23, "forward tie break");
        // The selected slot must be the closer one even across the 23/0 boundary.
        for (int origin = 0; origin < 24; origin++) {
            for (int a = 0; a < 24; a++) {
                for (int b = a + 1; b < 24; b++) {
                    var pair = new MzAmmo[24];
                    pair[a] = pair[b] = MzAmmo.HE;
                    int chosen = MzRack.choose(pair, origin, MzAmmo.HE, MzAmmo.AP);
                    float first = MzRack.swing(origin, a, 30.4f);
                    float second = MzRack.swing(origin, b, 30.4f);
                    int expected = Math.abs(first) == Math.abs(second) ? (first > 0 ? a : b)
                            : Math.abs(first) < Math.abs(second) ? a : b;
                    require(chosen == expected, "wrong duplicate slot");
                }
            }
        }
        var rows = java.util.List.<MzShortcut>of();
        for (var type : MzAmmo.TYPES) rows = MzShortcut.discover(rows, type);
        require(MzShortcut.valid(rows) && rows.get(10).keyboard().isEmpty(), "discovery overflow");
        require(rows.equals(MzShortcut.discover(rows, MzAmmo.HE)), "repeated discovery");
        var custom = new MzShortcut(MzAmmo.AP, "key_50", "");
        var newRows = MzShortcut.discover(java.util.List.of(custom), MzAmmo.HE);
        require(newRows.get(1).keyboard().equals("key_49"), "conflicting default");
        require(!MzShortcut.valid(java.util.List.of(custom, new MzShortcut(MzAmmo.HE, "key_50", ""))),
                "duplicate key accepted");
        require(!MzShortcut.valid(java.util.List.of(custom, new MzShortcut(MzAmmo.AP, "", ""))),
                "duplicate type accepted");
        var tag = new CompoundTag();
        MzShortcut.save(tag, rows);
        var empty = new MzRack();
        require(rows.equals(MzShortcut.load(tag, empty)), "history lost");
        require(MzShortcut.stocked(rows, empty).isEmpty(), "empty reset");
        tag.getCompound("MzShortcuts").remove("Count");
        require(MzShortcut.load(tag, empty).isEmpty(), "legacy presets leaked");
    }

    private static JsonObject resource(String path) throws Exception {
        try (var stream = MzLoaderPersistenceChecks.class.getResourceAsStream("/assets/create_fire_control/" + path);
             var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static void animations() throws Exception {
        var animations = resource("animations/mz_loader.animation.json").getAsJsonObject("animations");
        var geometry = resource("geo/mz_loader.geo.json").getAsJsonArray("minecraft:geometry")
                .get(0).getAsJsonObject().getAsJsonArray("bones");
        var bones = new HashMap<String, JsonObject>();
        for (var b : geometry) bones.put(b.getAsJsonObject().get("name").getAsString(), b.getAsJsonObject());
        for (int i = 0; i < 24; i++) {
            var clip = animations.getAsJsonObject("MZ2_" + (i + 1));
            require(clip.get("animation_length").getAsDouble() == 7.08, "clip duration");
            require(clip.getAsJsonObject("sound_effects").getAsJsonObject("0").get("effect")
                    .getAsString().equals("create_fire_control:mz_loader"), "sound");
            var tracks = clip.getAsJsonObject("bones");
            String shell = MzLoaderModel.SHELL_BONES[i], charge = MzLoaderModel.PROP_CHARGE_BONES[i];
            for (var part : new String[] {shell, charge}) {
                var scale = tracks.getAsJsonObject(part).getAsJsonObject("scale");
                require(scale.getAsJsonArray("4.52").get(0).getAsDouble() == 0, "hide after transfer");
            }
            String lift = bones.get(shell).get("parent").getAsString();
            require(tracks.getAsJsonObject(lift).getAsJsonObject("position").has("1.52"), "lift timing");
            var holder = bones.get(bones.get(lift).get("parent").getAsString());
            double offset = holder.has("rotation") ? holder.getAsJsonArray("rotation").get(1).getAsDouble() : 0;
            for (int origin = 0; origin < 24; origin++) {
                float end = MzRack.swing(origin, i, 30.4f);
                double alignment = MzLoaderModel.WHEEL_BIND_DEG + origin * 15 + end + offset;
                int distance = Math.abs(i + 1 - origin);
                require(alignment % 360 == 0 && Math.abs(end) == 15 * Math.min(distance, 24 - distance)
                        && end != -180, "alignment " + origin + "/" + i);
                require(MzRack.swing(origin, i, 0) == 0 && MzRack.swing(origin, i, 15.2f) == end / 2
                        && MzRack.swing(origin, i, 88) == end, "fixed timing");
            }
        }
    }

    private static void newModelAnimations() throws Exception {
        var animations = resource("animations/mz_loader_new.animation.json").getAsJsonObject("animations");
        var geometry = resource("geo/mz_loader_new.geo.json").getAsJsonArray("minecraft:geometry")
                .get(0).getAsJsonObject().getAsJsonArray("bones");
        var bones = new HashMap<String, JsonObject>();
        for (var bone : geometry) bones.put(bone.getAsJsonObject().get("name").getAsString(), bone.getAsJsonObject());
        var drumPivot = bones.get("1").getAsJsonArray("pivot");
        var ringPivot = bones.get("Roulette module").getAsJsonArray("pivot");
        double axisX = drumPivot.get(0).getAsDouble();
        require(drumPivot.get(0).equals(ringPivot.get(0)) && drumPivot.get(2).equals(ringPivot.get(2)),
                "new drum axis must pass through the center of the fixed ring");
        for (int slot = 0; slot < MzRack.SIZE; slot++) {
            int number = slot + 1;
            var clip = animations.getAsJsonObject("MZ2_" + number);
            require(clip.get("animation_length").getAsDouble() == 7.08, "new clip duration");
            require(clip.getAsJsonObject("sound_effects").getAsJsonObject("0").get("effect")
                    .getAsString().equals("create_fire_control:mz_loader"), "new clip sound");
            var tracks = clip.getAsJsonObject("bones");
            require(tracks.keySet().stream().allMatch(bones::containsKey), "new clip targets a missing bone");
            for (String prefix : new String[]{"mz_shell_", "mz_charge_"}) {
                var body = bones.get(prefix + number).getAsJsonArray("cubes").get(0).getAsJsonObject();
                double center = body.getAsJsonArray("origin").get(0).getAsDouble()
                        + body.getAsJsonArray("size").get(0).getAsDouble() / 2;
                require(Math.abs(center - axisX) < 0.00001, "new round must point through the drum center");
                require(tracks.keySet().stream().filter(name -> name.startsWith(prefix)).count() == 1, "per-slot transfer");
                var scale = tracks.getAsJsonObject(prefix + number).getAsJsonObject("scale");
                require(scale.getAsJsonArray("4.52").get(0).getAsDouble() < 0.001, "new round hides after transfer");
            }
            require(tracks.keySet().stream().filter(name -> name.startsWith("mz_casing_")).count() == 1,
                    "only the selected casing moves");
            var casing = tracks.getAsJsonObject("mz_casing_" + number);
            require(bones.get("mz_casing_" + number).getAsJsonArray("pivot").get(0).equals(drumPivot.get(0)),
                    "casing center is offset from its round");
            var positionFrames = casing.getAsJsonObject("position");
            var finalPosition = positionFrames.entrySet().stream()
                    .max(java.util.Comparator.comparingDouble(frame -> Double.parseDouble(frame.getKey())))
                    .orElseThrow().getValue();
            require(finalPosition.equals(JsonParser.parseString("[0,-3,0]")), "casing rest position");
            var index = bones.get("mz_index_" + number);
            require(index.get("parent").getAsString().equals("1") && index.get("pivot").equals(drumPivot),
                    "slot rotates on the new drum axis");
            double angle = index.getAsJsonArray("rotation").get(1).getAsDouble();
            for (int origin = 0; origin < MzRack.SIZE; origin++) {
                double alignment = MzLoaderModel.NEW_WHEEL_BIND_DEG + origin * 15 + MzRack.swing(origin, slot, 30.4f) + angle;
                require(alignment % 360 == 0, "new drum alignment " + origin + "/" + slot);
            }
        }
    }

    private static void require(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }

    private MzLoaderPersistenceChecks() {
    }
}

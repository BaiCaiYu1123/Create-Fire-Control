package com.hooya.stabilizedturret.content.loader;

import com.hooya.stabilizedturret.content.controller.DriveByWireCompat;
import com.hooya.stabilizedturret.content.controller.RemoteControllerCompat.Type;
import com.hooya.stabilizedturret.content.remote.ControllerInput;
import net.minecraft.nbt.CompoundTag;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

public record MzShortcut(MzAmmo ammo, String keyboard, String advanced) {
    private static final int DIGITS = 10;

    static List<MzShortcut> discover(List<MzShortcut> known, MzAmmo type) {
        for (var row : known) if (row.ammo == type) return known;
        String key = "";
        for (int i = 1; i <= DIGITS; i++) {
            String candidate = "key_" + (48 + i % 10);
            if (known.stream().noneMatch(row -> candidate.equals(row.keyboard))) {
                key = candidate;
                break;
            }
        }
        var rows = new ArrayList<>(known);
        rows.add(new MzShortcut(type, key, ""));
        return List.copyOf(rows);
    }

    static List<MzShortcut> stocked(List<MzShortcut> rows, MzRack rack) {
        return rows.stream().filter(row -> rack.count(row.ammo) > 0).toList();
    }

    public static boolean valid(List<MzShortcut> rows) {
        if (rows.size() > MzAmmo.TYPES.size()) return false;
        var types = java.util.EnumSet.noneOf(MzAmmo.class);
        var keys = new HashSet<String>();
        var buttons = new HashSet<String>();
        for (var row : rows) {
            if (row.ammo == null || !types.add(row.ammo)) return false;
            if (!row.keyboard.isEmpty() && (ControllerInput.fromChannel(row.keyboard) == null
                    || !keys.add(row.keyboard))) return false;
            if (!row.advanced.isEmpty() && (!DriveByWireCompat.accepts(Type.ADVANCED, row.advanced)
                    || !buttons.add(row.advanced))) return false;
        }
        return true;
    }

    static void save(CompoundTag tag, List<MzShortcut> rows) {
        CompoundTag config = new CompoundTag();
        config.putInt("Count", rows.size());
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            config.putString("Type" + i, row.ammo.name());
            config.putString("Key" + i, row.keyboard);
            config.putString("Button" + i, row.advanced);
        }
        tag.put("MzShortcuts", config);
    }

    static List<MzShortcut> load(CompoundTag tag, MzRack rack) {
        CompoundTag config = tag.getCompound("MzShortcuts");
        // The old fixed table contained unstocked presets, not a discovery history.
        boolean fixed = !config.contains("Count");
        int size = fixed ? DIGITS : Math.clamp(config.getInt("Count"), 0, MzAmmo.TYPES.size());
        List<MzShortcut> rows = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            var type = MzAmmo.read(config.getString("Type" + i));
            if (type == null || (fixed && rack.count(type) == 0)) continue;
            var row = new MzShortcut(type, config.getString("Key" + i), config.getString("Button" + i));
            rows.add(row);
            if (!valid(rows)) rows.removeLast();
        }
        rows = List.copyOf(rows);
        for (int i = 0; i < rack.capacity(); i++) {
            if (rack.type(i) != null) rows = discover(rows, rack.type(i));
        }
        return rows;
    }
}

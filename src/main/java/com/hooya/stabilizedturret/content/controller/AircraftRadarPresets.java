package com.hooya.stabilizedturret.content.controller;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

import java.util.ArrayList;
import java.util.List;

/** Operator-configured full scan angles and distances in blocks. */
public record AircraftRadarPresets(List<Search> searches, List<Double> distances,
                                   int searchIndex, int distanceIndex) {
    public static final int MAX_PRESETS = 32;
    public static final double MIN_DISTANCE = 200;
    public static final double MAX_DISTANCE = 200_000;
    public static final String TAG = "AircraftRadarPresets";
    private static final List<Search> DEFAULT_SEARCHES = List.of(new Search(70, 30), new Search(70, 15), new Search(30, 15));
    private static final List<Double> DEFAULT_DISTANCES = List.of(19_000.0, 37_000.0, 74_000.0, 148_000.0);
    public static final AircraftRadarPresets DEFAULT = new AircraftRadarPresets(DEFAULT_SEARCHES, DEFAULT_DISTANCES, 0, 0);
    public static final StreamCodec<RegistryFriendlyByteBuf, AircraftRadarPresets> STREAM_CODEC = StreamCodec.of(
            (buffer, presets) -> buffer.writeNbt(presets.save()), buffer -> load(buffer.readNbt(), DEFAULT));

    public AircraftRadarPresets {
        searches = searches.isEmpty() ? DEFAULT_SEARCHES : List.copyOf(searches.subList(0, Math.min(MAX_PRESETS, searches.size())));
        distances = distances.isEmpty() ? DEFAULT_DISTANCES : distances.stream().limit(MAX_PRESETS)
                .map(value -> limit(value, MIN_DISTANCE, MAX_DISTANCE, DEFAULT_DISTANCES.getFirst())).toList();
        searchIndex = Math.clamp(searchIndex, 0, searches.size() - 1);
        distanceIndex = Math.clamp(distanceIndex, 0, distances.size() - 1);
    }

    public record Search(double azimuth, double elevation) {
        public Search {
            azimuth = limit(azimuth, AircraftRadarAngles.MIN_AZIMUTH, AircraftRadarAngles.MAX_SEARCH, 70);
            elevation = limit(elevation, AircraftRadarAngles.MIN_ELEVATION, AircraftRadarAngles.MAX_SEARCH, 30);
        }
    }

    public AircraftRadarAngles angles(AircraftRadarAngles limits) {
        Search search = searches.get(searchIndex);
        return new AircraftRadarAngles(limits.maxAzimuth(), limits.maxElevation(), search.azimuth(), search.elevation());
    }

    public double distance() { return distances.get(distanceIndex); }

    AircraftRadarPresets nextSearch() {
        return new AircraftRadarPresets(searches, distances, (searchIndex + 1) % searches.size(), distanceIndex);
    }

    AircraftRadarPresets nextDistance() {
        return new AircraftRadarPresets(searches, distances, searchIndex, (distanceIndex + 1) % distances.size());
    }

    static AircraftRadarPresets migrate(CompoundTag oldTag, AircraftRadarAngles oldAngles) {
        var searches = new ArrayList<>(DEFAULT_SEARCHES);
        var distances = new ArrayList<>(DEFAULT_DISTANCES);
        if (oldAngles.searchAzimuth() != AircraftRadarAngles.DEFAULT.searchAzimuth()
                || oldAngles.searchElevation() != AircraftRadarAngles.DEFAULT.searchElevation()) {
            searches.set(0, new Search(oldAngles.searchAzimuth(), oldAngles.searchElevation()));
        }
        double oldRange = oldTag.getDouble("AircraftRadarRange");
        if (oldTag.contains("AircraftRadarRange", Tag.TAG_ANY_NUMERIC) && oldRange != 2000) distances.set(0, oldRange);
        return new AircraftRadarPresets(searches, distances, 0, 0);
    }

    CompoundTag save() {
        var tag = new CompoundTag();
        var searchTags = new ListTag();
        for (Search search : searches) {
            var entry = new CompoundTag();
            entry.putDouble("Azimuth", search.azimuth());
            entry.putDouble("Elevation", search.elevation());
            searchTags.add(entry);
        }
        var distanceTags = new ListTag();
        distances.forEach(distance -> distanceTags.add(DoubleTag.valueOf(distance)));
        tag.put("Searches", searchTags);
        tag.put("Distances", distanceTags);
        tag.putInt("SearchIndex", searchIndex);
        tag.putInt("DistanceIndex", distanceIndex);
        return tag;
    }

    static AircraftRadarPresets load(CompoundTag tag, AircraftRadarPresets fallback) {
        if (tag == null) return fallback;
        var searches = new ArrayList<Search>();
        var searchTags = tag.getList("Searches", Tag.TAG_COMPOUND);
        for (int i = 0; i < Math.min(MAX_PRESETS, searchTags.size()); i++) {
            CompoundTag entry = searchTags.getCompound(i);
            searches.add(new Search(entry.getDouble("Azimuth"), entry.getDouble("Elevation")));
        }
        var distances = new ArrayList<Double>();
        var distanceTags = tag.getList("Distances", Tag.TAG_DOUBLE);
        for (int i = 0; i < Math.min(MAX_PRESETS, distanceTags.size()); i++) distances.add(distanceTags.getDouble(i));
        return new AircraftRadarPresets(searches.isEmpty() ? fallback.searches : searches,
                distances.isEmpty() ? fallback.distances : distances, tag.getInt("SearchIndex"), tag.getInt("DistanceIndex"));
    }

    private static double limit(double value, double min, double max, double fallback) {
        return Double.isFinite(value) ? Math.clamp(value, min, max) : fallback;
    }
}

package com.hooya.stabilizedturret.content.controller;

public enum AircraftRadarMode {
    SEARCH, DOGFIGHT, HELMET, TRACK;

    public static final double CAPTURE_RANGE = 19_000.0;
    public static final int CAPTURE_SWEEP_TICKS = 8;
    public static final long NO_HELMET_SEARCH = -1L;

    public boolean isAcquisition() { return this == DOGFIGHT || this == HELMET; }

    public AircraftRadarMode nextSearchMode() {
        return switch (this) {
            case SEARCH -> DOGFIGHT;
            case DOGFIGHT -> HELMET;
            case HELMET, TRACK -> SEARCH;
        };
    }
}

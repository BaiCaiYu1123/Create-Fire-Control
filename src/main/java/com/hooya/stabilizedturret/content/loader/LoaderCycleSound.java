package com.hooya.stabilizedturret.content.loader;

/** Vanilla updates, the animation payload and GeckoLib can all report the same cycle. */
final class LoaderCycleSound {
    private long lastEnd = Long.MIN_VALUE;

    boolean start(long now, long end, int duration, boolean fromSync) {
        if (end <= now || end <= lastEnd) return false;
        // A first render after chunk tracking resumes must not replay a long clip midway.
        if (!fromSync && now - (end - duration) >= 6) return false;
        lastEnd = end;
        return true;
    }
}

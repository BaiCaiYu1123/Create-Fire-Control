package com.hooya.stabilizedturret.content.loader;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoaderCycleSoundTest {
    @Test void delayedSyncPlaysOnceEvenIfTheModelWasNeverRendered() {
        for (int duration : new int[]{MzLoaderBlockEntity.ANIM_TICKS, AzLoaderBlockEntity.ANIM_TICKS,
                Type10LoaderBlockEntity.ANIM_TICKS}) {
            var sound = new LoaderCycleSound();
            long end = 100 + duration;
            assertTrue(sound.start(112, end, duration, true));
            assertFalse(sound.start(112, end, duration, true));
            assertFalse(sound.start(113, end, duration, false));
            assertTrue(sound.start(end, end + duration, duration, true));
            assertFalse(sound.start(end, end, duration, true));
        }
    }

    @Test void renderFallbackCannotDoublePlayOrRestartAnOldClip() {
        var sound = new LoaderCycleSound();
        assertTrue(sound.start(101, 188, 88, false));
        assertFalse(sound.start(102, 188, 88, true));
        assertFalse(sound.start(104, 188, 88, false));
        assertFalse(sound.start(105, 187, 88, true));
        assertFalse(new LoaderCycleSound().start(143, 188, 88, false));
        assertFalse(new LoaderCycleSound().start(188, 188, 88, true));
    }
}

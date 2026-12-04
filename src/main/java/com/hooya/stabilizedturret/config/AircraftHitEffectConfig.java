package com.hooya.stabilizedturret.config;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class AircraftHitEffectConfig {
    public static final String FILE = "create_fire_control-effects-client.toml";
    private static final int TICKS_PER_SECOND = 20;
    private static final int MAX_EMISSION_SECONDS = 30;
    public static final int MAX_EMISSION_TICKS = MAX_EMISSION_SECONDS * TICKS_PER_SECOND;
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.DoubleValue EMISSION_SECONDS;
    public static final ModConfigSpec.DoubleValue PARTICLE_LIFETIME_SECONDS;

    static {
        var builder = new ModConfigSpec.Builder();
        EMISSION_SECONDS = builder.comment("Seconds of black smoke and flame emission after an aircraft missile hit.")
                .defineInRange("aircraftHitEmissionSeconds", 7.0, 1.0 / TICKS_PER_SECOND, MAX_EMISSION_SECONDS);
        PARTICLE_LIFETIME_SECONDS = builder.comment("Seconds each aircraft hit smoke or flame particle remains visible.")
                .defineInRange("aircraftHitParticleLifetimeSeconds", 3.0, 1.0 / TICKS_PER_SECOND, 10.0);
        SPEC = builder.build();
    }

    public static int emissionTicks() {
        return ticks(EMISSION_SECONDS);
    }

    public static int particleLifetimeTicks() {
        return ticks(PARTICLE_LIFETIME_SECONDS);
    }

    private static int ticks(ModConfigSpec.DoubleValue value) {
        double seconds = SPEC.isLoaded() ? value.get() : value.getDefault();
        return (int) Math.round(seconds * TICKS_PER_SECOND);
    }

    private AircraftHitEffectConfig() {}
}

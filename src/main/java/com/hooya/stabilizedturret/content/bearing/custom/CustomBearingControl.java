package com.hooya.stabilizedturret.content.bearing.custom;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.Optional;

/**
 * Server-side control API for the custom bearing in Create: Fire Control.
 * Positions are bearing cells in the level's storage grid, including Sable plot coordinates.
 * Call on the logical server thread. A handle becomes invalid when the bearing unloads or moves.
 */
public interface CustomBearingControl {
    static Optional<CustomBearingControl> find(ServerLevel level, BlockPos cell) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Bearing control requires the server thread");
        var bearing = CustomBearings.at(level, cell);
        return bearing == null ? Optional.empty() : Optional.of(bearing.controller());
    }

    /** Returns the current motor state, or empty if this handle is no longer valid. */
    Optional<State> state();

    /**
     * Drives an assembled structure using rear-shaft RPM when connected, or its configured RPM otherwise.
     * Finite targets are clamped when the bearing's local limits are enabled.
     * The latest accepted target lasts until released, overridden by redstone or flight control,
     * or the bearing is disassembled or unloaded.
     */
    CommandResult setTargetAngleDegrees(double degrees);

    /** Releases the external target. The bearing then takes its target from its active input. */
    void releaseTarget();

    enum CommandResult {
        ACCEPTED, INVALID_ANGLE, UNAVAILABLE, NOT_ASSEMBLED, REDSTONE_ACTIVE, FLIGHT_COMPUTER_ACTIVE, FIRE_CONTROL_ACTIVE
    }

    enum Input { REST_ANGLE, EXTERNAL, FLIGHT_COMPUTER, REDSTONE, FIRE_CONTROL, KINETIC, HOLD }

    record State(boolean assembled, boolean structureLoaded, double currentAngleDegrees, double targetAngleDegrees,
                 double negativeLimitDegrees, double positiveLimitDegrees, double configuredSpeedRpm, Input input) {}
}

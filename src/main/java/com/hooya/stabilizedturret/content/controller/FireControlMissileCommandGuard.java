package com.hooya.stabilizedturret.content.controller;

/** Marks the synchronous native launcher call made by a bound fire-control computer. */
public final class FireControlMissileCommandGuard {
    private static final ThreadLocal<Scope> ACTIVE = new ThreadLocal<>();

    public static Scope enter() {
        return enter(null);
    }

    static Scope enter(BindingRef aircraftLauncher) {
        Scope scope = new Scope(ACTIVE.get(), aircraftLauncher);
        ACTIVE.set(scope);
        return scope;
    }

    static BindingRef aircraftLauncher() {
        Scope scope = ACTIVE.get();
        return scope == null ? null : scope.aircraftLauncher;
    }

    public static boolean isLaunching() {
        return ACTIVE.get() != null;
    }

    public static final class Scope implements AutoCloseable {
        private final Scope previous;
        private final BindingRef aircraftLauncher;
        private boolean closed;

        private Scope(Scope previous, BindingRef aircraftLauncher) {
            this.previous = previous;
            this.aircraftLauncher = aircraftLauncher;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        }
    }

    private FireControlMissileCommandGuard() {
    }
}

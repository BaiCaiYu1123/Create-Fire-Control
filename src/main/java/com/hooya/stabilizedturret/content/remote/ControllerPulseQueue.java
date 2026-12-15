package com.hooya.stabilizedturret.content.remote;

import java.util.*;

/** Bounded wheel impulses with at least one game tick high and one tick low. */
public final class ControllerPulseQueue {
    public record Pulse(Set<String> inputs,int steps) {
        public Pulse { inputs=Set.copyOf(inputs);steps=Math.clamp(steps,1,16); }
    }
    private record Outputs(Set<String> inputs, Set<String> suppressedWireInputs) {}
    private static final Outputs EMPTY = new Outputs(Set.of(), Set.of());
    private final Deque<Outputs> pending=new ArrayDeque<>();
    private Outputs active = EMPTY;
    private long nextChange=Long.MIN_VALUE;
    public void add(Set<String> inputs,int steps) {
        add(inputs, Set.of(), steps);
    }
    void add(Set<String> inputs, Set<String> suppressedWireInputs, int steps) {
        if(inputs.isEmpty())return;
        Outputs snapshot = new Outputs(Set.copyOf(inputs), Set.copyOf(suppressedWireInputs));
        for(int i=0;i<Math.clamp(steps,1,16)&&pending.size()<64;i++)pending.addLast(snapshot);
    }
    public Set<String> active(long tick) {
        if(tick>=nextChange) {
            if(active != EMPTY) {active=EMPTY;nextChange=tick+1;}
            else if(!pending.isEmpty()) {active=pending.removeFirst();nextChange=tick+1;}
        }
        return active.inputs();
    }
    Set<String> suppressedWireInputs() { return active.suppressedWireInputs(); }
    public boolean idle() { return pending.isEmpty() && active == EMPTY; }
    public void clear() {pending.clear();active=EMPTY;nextChange=Long.MIN_VALUE;}
}

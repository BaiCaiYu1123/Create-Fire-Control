package com.hooya.stabilizedturret.content.remote;

import java.util.*;

/** Two physical inputs can drive one stable output channel, in either press order. */
public final class ControllerChords {
    public static Set<String> physicalUses(Collection<String> outputs, Map<String,String> chords, String exit) {
        Set<String> result = new HashSet<>();
        for (String output : outputs) {
            String second = chords.getOrDefault(output, "");
            if (output.equals(exit) || second.equals(exit)) continue;
            result.add(output);
            if (!second.isEmpty()) result.add(second);
        }
        return Set.copyOf(result);
    }
    public static Set<String> outputs(Set<String> held, Collection<String> outputs, Map<String,String> chords, String exit) {
        return outputs(held, outputs, chords, exit, new HashSet<>());
    }

    /** Chord keys stay reserved until released, so the last key up cannot start a single action. */
    static Set<String> outputs(Set<String> held, Collection<String> outputs, Map<String, String> chords,
                               String exit, Set<String> chordKeys) {
        chordKeys.retainAll(held);
        Set<String> result = new HashSet<>();
        Set<String> singles = new HashSet<>();
        for (String output : outputs) {
            String second = chords.getOrDefault(output, "");
            if (output.equals(exit) || second.equals(exit) || !held.contains(output)) continue;
            if (second.isEmpty()) {
                singles.add(output);
            } else if (held.contains(second)) {
                result.add(output);
                chordKeys.add(output);
                chordKeys.add(second);
            }
        }
        singles.removeAll(chordKeys);
        result.addAll(singles);
        return Set.copyOf(result);
    }

    public static void queueBindingPresses(String[] bindings, Set<String> before, Set<String> pressed,
                                           Set<String> chordKeys, BitSet presses) {
        chordKeys.retainAll(pressed);
        for (String binding : bindings) {
            List<String> inputs = ControllerInput.chordInputs(binding);
            if (inputs.size() == 2 && pressed.containsAll(inputs)) chordKeys.addAll(inputs);
        }
        for (int action = 0; action < bindings.length; action++) {
            String binding = bindings[action];
            if (chordKeys.contains(binding)) continue;
            List<String> inputs = ControllerInput.chordInputs(binding);
            if (!inputs.isEmpty() && pressed.containsAll(inputs) && !before.containsAll(inputs)) presses.set(action);
        }
    }

    private ControllerChords() {}
}

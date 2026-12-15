package com.hooya.stabilizedturret.content.loader;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.Arrays;

/** Physical slots. On a carousel, wheel zero is just before slot zero. */
final class MzRack {
    static final int SIZE = 24;
    static final int MASK = (1 << SIZE) - 1;
    // Closest slot to the bustle's centreline first, with a stable order for equally close slots.
    private static final int[] BUSTLE_FEED_ORDER = {0, 6, 7, 1, 10, 5, 8, 2, 11, 4, 9, 3, 12};
    private final MzAmmo[] types;
    private final ItemStack[] stacks;
    private final int mask;
    private final boolean carousel;
    private int occupied;
    private int wheel;
    private int active = -1;
    private MzAmmo previous;
    private MzAmmo requested;

    MzRack() {
        this(SIZE, true);
    }

    MzRack(int capacity, boolean carousel) {
        this.carousel = carousel;
        types = new MzAmmo[capacity];
        stacks = new ItemStack[capacity];
        mask = (1 << capacity) - 1;
    }

    int capacity() { return types.length; }
    int slots() { return occupied; }
    int wheel() { return wheel; }
    int active() { return active; }
    MzAmmo type(int slot) { return types[slot]; }
    MzAmmo requested() { return requested; }
    MzAmmo previous() { return previous; }

    int count(MzAmmo type) {
        int count = 0;
        for (MzAmmo ammo : types) if (ammo == type) count++;
        return count;
    }

    boolean insert(MzAmmo type, ItemStack stack) {
        if (type == null || occupied == mask) return false;
        int slot = Integer.numberOfTrailingZeros(~occupied);
        ItemStack stored = type.prepare(stack);
        if (stored.isEmpty()) return false;
        put(slot, type, stored);
        return true;
    }

    private void put(int slot, MzAmmo type, ItemStack stack) {
        if (stack.isEmpty()) return;
        occupied |= 1 << slot;
        types[slot] = type;
        stacks[slot] = stack;
    }

    boolean request(MzAmmo type) {
        if (count(type) == (active >= 0 && types[active] == type ? 1 : 0)) return false;
        requested = type;
        return true;
    }

    // The active slot is immutable from the first frame through the final consume.
    int next() {
        return active >= 0 ? active : choose(types, wheel, requested, previous, carousel);
    }

    static int choose(MzAmmo[] types, int wheel, MzAmmo requested, MzAmmo previous) {
        return choose(types, wheel, requested, previous, true);
    }

    static int choose(MzAmmo[] types, int wheel, MzAmmo requested, MzAmmo previous, boolean carousel) {
        int[] counts = new int[MzAmmo.TYPES.size()];
        for (MzAmmo type : types) if (type != null) counts[type.ordinal()]++;
        MzAmmo preferred = requested != null && counts[requested.ordinal()] > 0 ? requested : previous;
        // Search from the aligned slot outwards, clockwise first on equal distances.
        int best = -1;
        for (int i = 0; i < types.length; i++) {
            int delta = (i % 2 == 0) ? -i / 2 : (i + 1) / 2;
            int slot = carousel ? Math.floorMod(wheel - 1 + delta, types.length) : BUSTLE_FEED_ORDER[i];
            MzAmmo type = types[slot];
            if (type == null) continue;
            if (preferred == null || type == preferred) return slot;
            if (best < 0 || counts[type.ordinal()] > counts[types[best].ordinal()]) best = slot;
        }
        return best;
    }

    ItemStack nextStack() {
        int index = next();
        return index < 0 ? ItemStack.EMPTY : stacks[index].copy();
    }

    void start() {
        active = next();
        requested = null;
    }

    void finish(boolean consume) {
        if (active < 0) return;
        if (consume) {
            previous = types[active];
            occupied &= ~(1 << active);
            types[active] = null;
            stacks[active] = null;
        } else if (requested == null) {
            requested = types[active];
        }
        if (carousel) wheel = (active + 1) % types.length;
        active = -1;
    }

    static float swing(int wheel, int target, float elapsedTicks) {
        if (target < 0) return 0;
        return signedSteps(wheel, target) * 15f * Math.clamp(elapsedTicks / 30.4f, 0f, 1f);
    }

    static int signedSteps(int wheel, int target) {
        int steps = Math.floorMod(target + 1 - wheel, SIZE);
        return steps > SIZE / 2 ? steps - SIZE : steps;
    }

    byte[] visualTypes() {
        byte[] result = new byte[types.length];
        for (int i = 0; i < types.length; i++) if (types[i] != null) result[i] = (byte) (1 + types[i].ordinal());
        return result;
    }

    void loadVisuals(byte[] visuals, int origin, int target) {
        clear();
        for (int i = 0; i < types.length; i++) {
            int id = visuals[i];
            if (id > 0 && id <= MzAmmo.TYPES.size()) {
                MzAmmo type = MzAmmo.TYPES.get(id - 1);
                put(i, type, type.stack());
            }
        }
        wheel = Math.floorMod(origin, types.length);
        active = valid(target) ? target : -1;
    }

    private boolean valid(int slot) { return slot >= 0 && slot < types.length && types[slot] != null; }

    private void clear() {
        Arrays.fill(types, null);
        Arrays.fill(stacks, null);
        occupied = 0;
        active = -1;
        previous = requested = null;
    }

    void save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putInt("Slots", occupied);
        tag.putInt("WheelIndex", wheel);
        if (active >= 0) tag.putInt("MzActiveSlot", active);
        if (previous != null) tag.putString("MzPrevious", previous.name());
        if (requested != null) tag.putString("MzRequested", requested.name());
        CompoundTag contents = new CompoundTag();
        for (int i = 0; i < types.length; i++) {
            if (types[i] != null) contents.put(Integer.toString(i), stacks[i].save(registries));
        }
        tag.put("MzContents", contents);
    }

    void load(CompoundTag tag, HolderLookup.Provider registries) {
        clear();
        int mask = tag.getInt("Slots") & this.mask;
        CompoundTag contents = tag.getCompound("MzContents");
        boolean legacyFormat = !tag.contains("MzContents");
        LoaderAmmunition legacy = new LoaderAmmunition();
        if (legacyFormat) legacy.load(tag, mask);
        for (int i = 0; i < types.length; i++) {
            if ((mask & (1 << i)) == 0) continue;
            if (legacyFormat) {
                MzAmmo type = legacy.legacyType(1 << i);
                put(i, type, type.stack());
            } else {
                CompoundTag saved = contents.getCompound(Integer.toString(i));
                ResourceLocation id = ResourceLocation.tryParse(saved.getString("id"));
                if (id != null && !BuiltInRegistries.ITEM.containsKey(id)) continue;
                ItemStack stack = ItemStack.parseOptional(registries, saved);
                MzAmmo type = MzAmmo.of(stack);
                if (type != null) put(i, type, stack.copyWithCount(1));
            }
        }
        wheel = Math.floorMod(tag.getInt("WheelIndex"), types.length);
        previous = MzAmmo.read(tag.getString("MzPrevious"));
        requested = MzAmmo.read(tag.getString("MzRequested"));
        if (tag.contains("MzActiveSlot")) {
            int slot = tag.getInt("MzActiveSlot");
            if (valid(slot)) active = slot;
        } else if (legacyFormat && occupied != 0 && (tag.getBoolean("ConsumePending")
                || tag.getBoolean("AutomaticLoadPending") || tag.getBoolean("AutomaticOpenPending"))) {
            int slot = carousel ? Integer.numberOfTrailingZeros(occupied) : tag.getInt("CycleSlot") - 1;
            active = valid(slot) ? slot : next();
        }
    }
}

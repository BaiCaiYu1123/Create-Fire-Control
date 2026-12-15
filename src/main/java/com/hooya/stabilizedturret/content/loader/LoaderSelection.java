package com.hooya.stabilizedturret.content.loader;

import com.hooya.stabilizedturret.content.controller.BindingRef;
import com.hooya.stabilizedturret.content.controller.FireControlInputRouter;
import com.hooya.stabilizedturret.content.controller.RemoteControllerCompat;
import com.hooya.stabilizedturret.content.controller.RemoteControllerCompat.Type;
import com.hooya.stabilizedturret.content.controller.RemoteControlTracker;
import com.hooya.stabilizedturret.content.remote.ControllerSessions;
import com.hooya.stabilizedturret.network.AmmoSelectionPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Shared controls and persisted ammo history for one loader. */
public final class LoaderSelection {
    private final CannonAutoLoader loader;
    private final MzRack rack;
    private final Runnable sync;
    private List<MzShortcut> shortcuts = List.of();
    private @Nullable BindingRef processor;
    private @Nullable BindingRef advancedHub;
    private int heldButtons;
    private long lastRequestTick = Long.MIN_VALUE;

    LoaderSelection(CannonAutoLoader loader, MzRack rack, Runnable sync) {
        this.loader = loader;
        this.rack = rack;
        this.sync = sync;
    }

    void discover(MzAmmo type) {
        updateMappings(MzShortcut.discover(shortcuts, type));
    }

    public List<MzShortcut> shortcuts() {
        return shortcuts.stream().filter(row -> row.ammo().isAvailable()).toList();
    }

    public void setShortcuts(List<MzShortcut> rows) {
        // Only edit existing rows. A screen opened before a new discovery cannot erase it.
        var merged = new ArrayList<>(shortcuts);
        int edited = 0;
        for (int i = 0; i < shortcuts.size() && edited < rows.size(); i++) {
            MzAmmo type = shortcuts.get(i).ammo();
            if (!type.isAvailable()) continue;
            MzShortcut row = rows.get(edited++);
            if (row.ammo() != type) return;
            merged.set(i, row);
        }
        if (edited != rows.size() || !MzShortcut.valid(merged)) return;
        updateMappings(List.copyOf(merged));
        sync.run();
    }

    public void initializeAmmoList() {
        updateMappings(MzShortcut.stocked(shortcuts, rack));
        sync.run();
    }

    private void updateMappings(List<MzShortcut> rows) {
        if (shortcuts.equals(rows)) return;
        shortcuts = rows;
        if (processor != null) ControllerSessions.mappingsChanged(loader.getLevel(), processor.pos());
    }

    public @Nullable BindingRef terminal(Type type) {
        return type == Type.WIRELESS ? processor : type == Type.ADVANCED ? advancedHub : null;
    }

    public boolean connected(Type type) {
        var level = loader.getLevel();
        BindingRef ref = terminal(type);
        return level != null && ref != null && level.hasChunkAt(ref.pos())
                && ref.isSameTarget(level) && RemoteControllerCompat.isTerminal(level, ref.pos(), type);
    }

    public void bindTerminal(Type type, BindingRef ref) {
        var level = loader.getLevel();
        if (level == null || !RemoteControllerCompat.isTerminal(level, ref.pos(), type)) return;
        if (type == Type.WIRELESS) {
            BindingRef old = processor;
            processor = ref;
            if (old != null) ControllerSessions.mappingsChanged(loader.getLevel(), old.pos());
            ControllerSessions.mappingsChanged(loader.getLevel(), ref.pos());
        } else if (type == Type.ADVANCED) {
            advancedHub = ref;
            heldButtons = 0;
        } else return;
        sync.run();
    }

    boolean usesProcessor(BlockPos pos) {
        return processor != null && processor.pos().equals(pos) && connected(Type.WIRELESS);
    }

    MzRack rack() { return rack; }

    long lastRequestTick() { return lastRequestTick; }

    // Executed on validated controller transitions, including taps shorter than one game tick.
    void keyboardInput(Set<String> before, Set<String> after, @Nullable ServerPlayer player) {
        MzAmmo selected = null;
        for (var row : shortcuts) {
            if (after.contains(row.keyboard()) && !before.contains(row.keyboard())
                    && request(row.ammo())) selected = row.ammo();
        }
        if (player != null && selected != null) AmmoSelectionPayload.send(player, selected);
    }

    void pollAdvanced() {
        if (advancedHub == null) return;
        Map<String, Integer> signals = connected(Type.ADVANCED)
                ? FireControlInputRouter.signals(loader.getLevel(), advancedHub.pos(), Type.ADVANCED) : Map.of();
        int down = 0;
        MzAmmo selected = null;
        for (var row : shortcuts) {
            if (row.advanced().isEmpty() || signals.getOrDefault(row.advanced(), 0) <= 0) continue;
            down |= 1 << row.ammo().ordinal();
            if ((heldButtons & (1 << row.ammo().ordinal())) == 0 && request(row.ammo())) selected = row.ammo();
        }
        heldButtons = down;
        if (selected != null && loader.getLevel() instanceof ServerLevel level) {
            for (ServerPlayer player : level.players()) {
                if (RemoteControlTracker.matchesActiveHubSession(player, Type.ADVANCED, advancedHub.pos())) {
                    AmmoSelectionPayload.send(player, selected);
                }
            }
        }
    }

    private boolean request(MzAmmo type) {
        var level = loader.getLevel();
        if (level == null || !rack.request(type)) return false;
        lastRequestTick = level.getGameTime();
        loader.setChanged();
        return true;
    }

    void tick() {
        if (processor != null) {
            BindingRef moved = processor.refreshWirelessTerminal(loader.getLevel());
            if (moved != processor) bindTerminal(Type.WIRELESS, moved);
        }
        pollAdvanced();
    }

    void save(CompoundTag tag) {
        MzShortcut.save(tag, shortcuts);
        if (processor != null) tag.put("MzProcessor", processor.save());
        if (advancedHub != null) tag.put("MzAdvancedHub", advancedHub.save());
        if (rack.requested() != null && lastRequestTick != Long.MIN_VALUE) tag.putLong("MzAmmoRequestTick", lastRequestTick);
    }

    void load(CompoundTag tag) {
        shortcuts = MzShortcut.load(tag, rack);
        processor = BindingRef.load(tag, "MzProcessor");
        advancedHub = BindingRef.load(tag, "MzAdvancedHub");
        lastRequestTick = tag.contains("MzAmmoRequestTick") ? tag.getLong("MzAmmoRequestTick") : Long.MIN_VALUE;
    }
}

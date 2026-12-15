package com.hooya.stabilizedturret.content.bearing.custom;

import dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/** Publishes the two directions reported by a native swivel bearing and its plate. */
public final class CustomBearingConnections {
    private static final Map<Level, Map<UUID, Set<Link>>> LINKS = new WeakHashMap<>();

    record Link(UUID bearing, UUID parent, UUID child) {
        UUID otherEnd(UUID plot) {
            return parent.equals(plot) ? child : parent;
        }
    }

    private CustomBearingConnections() {}

    static synchronized void replace(Level level, @Nullable Link previous, @Nullable Link next) {
        var plots = LINKS.computeIfAbsent(level, ignored -> new HashMap<>());
        if (previous != null) {
            remove(plots, previous.parent(), previous);
            remove(plots, previous.child(), previous);
        }
        if (next != null) {
            plots.computeIfAbsent(next.parent(), ignored -> new HashSet<>()).add(next);
            plots.computeIfAbsent(next.child(), ignored -> new HashSet<>()).add(next);
        }
        if (plots.isEmpty()) LINKS.remove(level);
    }

    private static void remove(Map<UUID, Set<Link>> plots, UUID plot, Link link) {
        var links = plots.get(plot);
        if (links == null) return;
        links.remove(link);
        if (links.isEmpty()) plots.remove(plot);
    }

    public static synchronized boolean hasConnections(SubLevel body) {
        var plots = LINKS.get(body.getLevel());
        return plots != null && plots.containsKey(body.getUniqueId());
    }

    private static synchronized List<Link> links(SubLevel body) {
        var plots = LINKS.get(body.getLevel());
        return plots == null ? List.of() : List.copyOf(plots.getOrDefault(body.getUniqueId(), Set.of()));
    }

    static List<SubLevel> dependencies(SubLevel body) {
        return connectedBodies(body, false);
    }

    /** Loads downstream of this plot only. Walking the full Sable chain would include the carrier. */
    public static List<SubLevel> children(SubLevel body) {
        return connectedBodies(body, true);
    }

    private static List<SubLevel> connectedBodies(SubLevel body, boolean childrenOnly) {
        var links = links(body);
        if (links.isEmpty() || body.isRemoved()) return List.of();
        var container = SubLevelContainer.getContainer(body.getLevel());
        if (container == null) return List.of();

        Set<SubLevel> neighbors = new HashSet<>();
        for (var link : links) {
            if (childrenOnly && !link.parent().equals(body.getUniqueId())) continue;
            var neighbor = container.getSubLevel(link.otherEnd(body.getUniqueId()));
            if (neighbor != null && !neighbor.isRemoved()) neighbors.add(neighbor);
        }
        return List.copyOf(neighbors);
    }

    public static BlockEntitySubLevelActor createPlotActor(SubLevel body) {
        return new ConnectionActor(body);
    }

    /** The surface bearing is an entity, so this actor is only exposed through the plot's actor list. */
    private static final class ConnectionActor extends BlockEntity implements BlockEntitySubLevelActor {
        private final SubLevel body;

        private ConnectionActor(SubLevel body) {
            super(CustomBearings.CONTROLLER.get(), body.getPlot().getCenterBlock(),
                    CustomBearings.BLOCK.get().defaultBlockState());
            this.body = body;
            setLevel(body.getLevel());
        }

        @Override
        public Iterable<SubLevel> sable$getConnectionDependencies() {
            return dependencies(body);
        }
    }
}

package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;

import java.util.LinkedHashMap;
import java.util.Map;

/** A saved group graph and the exact block versions used to build its per-cell documents. */
record ArmorGroupDraft(BlockPos origin, PolyShape document, Map<BlockPos, Integer> revisions) {
    ArmorGroupDraft {
        revisions = Map.copyOf(revisions);
    }

    static ArmorGroupDraft capture(BlockPos origin, PolyShape document, Map<BlockPos, PolyBlockEntity> members) {
        var revisions = new LinkedHashMap<BlockPos, Integer>();
        members.forEach((pos, member) -> revisions.put(pos, member.revision()));
        return new ArmorGroupDraft(origin, document, revisions);
    }

    boolean matches(Map<BlockPos, PolyBlockEntity> members) {
        return revisions.keySet().equals(members.keySet()) && members.entrySet().stream()
            .allMatch(member -> member.getValue().revision() == revisions.get(member.getKey()));
    }

    ArmorGroupDraft translate(BlockPos delta) {
        var moved = new LinkedHashMap<BlockPos, Integer>();
        revisions.forEach((pos, revision) -> moved.put(pos.offset(delta), revision));
        return new ArmorGroupDraft(origin.offset(delta), document, moved);
    }

    static ArmorGroupDraft read(CompoundTag tag) {
        int[] size = tag.getIntArray("Bounds"), revisions = tag.getIntArray("Revisions");
        long[] positions = tag.getLongArray("Members");
        if (size.length != 3 || positions.length < 2 || positions.length > ShapeBounds.MAX_BLOCK_SPAN
                || positions.length != revisions.length) throw new IllegalArgumentException("layout");
        var origin = BlockPos.of(tag.getLong("Origin"));
        var bounds = new ShapeBounds(size[0], size[1], size[2]);
        var members = new LinkedHashMap<BlockPos, Integer>();
        for (int i = 0; i < positions.length; i++) {
            if (members.put(BlockPos.of(positions[i]), revisions[i]) != null) throw new IllegalArgumentException("layout");
        }
        ArmorGroupGeometry.requireBlueprintLayout(bounds, members.keySet().stream().map(pos -> pos.subtract(origin)).toList());
        return new ArmorGroupDraft(origin, PolyShape.fromPacked(tag.getIntArray("Graph"), bounds), members);
    }

    CompoundTag save() {
        var tag = new CompoundTag();
        var bounds = document.bounds();
        tag.putIntArray("Bounds", new int[]{bounds.x(), bounds.y(), bounds.z()});
        tag.putLong("Origin", origin.asLong());
        tag.putIntArray("Graph", document.packed());
        var ordered = revisions.keySet().stream().sorted(ArmorGroupGeometry.CELL_ORDER).toList();
        tag.putLongArray("Members", ordered.stream().mapToLong(BlockPos::asLong).toArray());
        tag.putIntArray("Revisions", ordered.stream().mapToInt(revisions::get).toArray());
        return tag;
    }
}

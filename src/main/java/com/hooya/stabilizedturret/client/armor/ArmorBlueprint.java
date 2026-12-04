package com.hooya.stabilizedturret.client.armor;

import com.hooya.stabilizedturret.content.armor.ArmorGroupGeometry;
import com.hooya.stabilizedturret.content.armor.ArmorMesh;
import com.hooya.stabilizedturret.content.armor.EditableArmorMesh;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.core.BlockPos;

import java.util.List;

sealed interface ArmorBlueprint permits ArmorBlueprint.Shape, ArmorBlueprint.Mesh {
    enum Kind { SINGLE, MULTI }

    ShapeBounds bounds();
    ArmorMesh surface();

    default Kind kind() {
        return bounds().multiBlock() ? Kind.MULTI : Kind.SINGLE;
    }

    default PolyShape toShape(ShapeBounds target, List<BlockPos> targetCells) {
        if (bounds().multiBlock() != target.multiBlock()) throw new IllegalArgumentException("type");
        if (this instanceof Mesh mesh) return ArmorGroupGeometry.singleDocument(mesh.document());
        var shape = ((Shape)this).document();
        if (target.multiBlock()) {
            try {
                if (!shape.bounds().equals(target)) shape = PolyShape.fromPacked(shape.packed(), target);
                ArmorGroupGeometry.requireBlueprintLayout(target, targetCells);
                if (shape.previewGeometry().closed()) ArmorGroupGeometry.cut(shape, targetCells);
            } catch (IllegalArgumentException incompatible) {
                throw new IllegalArgumentException("layout", incompatible);
            }
        }
        return shape;
    }

    default EditableArmorMesh toMesh() {
        if (kind() != Kind.SINGLE) throw new IllegalArgumentException("type");
        if (this instanceof Mesh mesh) return mesh.document();
        var shape = ((Shape)this).document();
        return EditableArmorMesh.fromDocument(shape);
    }

    record Shape(PolyShape document, List<BlockPos> cells) implements ArmorBlueprint {
        public Shape {
            cells = cells.stream().map(BlockPos::immutable).toList();
            var bounds = document.bounds();
            if (bounds.multiBlock()) {
                ArmorGroupGeometry.requireBlueprintLayout(bounds, cells);
            } else if (!cells.equals(List.of(BlockPos.ZERO))) {
                throw new IllegalArgumentException("file");
            }
        }

        @Override public ShapeBounds bounds() { return document.bounds(); }
        @Override public ArmorMesh surface() { return ArmorMesh.of(document.previewGeometry()); }

        Shape singleCell(BlockPos offset) {
            return new Shape(ArmorGroupGeometry.blueprintCell(document, cells, offset), List.of(BlockPos.ZERO));
        }
    }

    record Mesh(EditableArmorMesh document) implements ArmorBlueprint {
        @Override public ShapeBounds bounds() { return ShapeBounds.BLOCK; }
        @Override public ArmorMesh surface() { return document.mesh(); }
    }
}

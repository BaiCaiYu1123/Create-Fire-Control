package com.hooya.stabilizedturret.client.armor;

import com.hooya.stabilizedturret.content.armor.ArmorMesh;
import com.hooya.stabilizedturret.content.armor.EditableArmorMesh;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ArmorBlueprintFilesTest {
    @TempDir Path directory;

    @Test void namedSingleBlueprintKeepsPreciseVerticesAndCannotOverwrite() throws Exception {
        var files = new ArmorBlueprintFiles(directory);
        var shape = box(ShapeBounds.BLOCK,0,15.123);
        var blueprint = new ArmorBlueprint.Shape(shape,List.of(BlockPos.ZERO));
        Path file = files.save("测试蓝图 A",blueprint);
        assertEquals("测试蓝图 A.nbt",file.getFileName().toString());
        assertEquals(directory,file.getParent());
        assertEquals(List.of(file),files.list());
        assertEquals(ArmorBlueprint.Kind.SINGLE,files.readKind(file));
        assertEquals(shape,files.read(file).toShape(ShapeBounds.BLOCK,List.of(BlockPos.ZERO)));
        assertThrows(FileAlreadyExistsException.class,() -> files.save("测试蓝图 A",blueprint));
        assertThrows(IllegalArgumentException.class,() -> files.save("../other",blueprint));
        assertThrows(IllegalArgumentException.class,() -> files.save("  ",blueprint));
    }

    @Test void groupKeepsItsGridAndCanExportAnOccupiedCell() throws Exception {
        var files = new ArmorBlueprintFiles(directory);
        var bounds = new ShapeBounds(48,16,16);
        var cells = List.of(BlockPos.ZERO,BlockPos.ZERO.east(),BlockPos.ZERO.east(2));
        var group = new ArmorBlueprint.Shape(box(bounds,0,27.625),cells);
        var path = files.save("Group",group);
        var stored = assertInstanceOf(ArmorBlueprint.Shape.class,files.read(path));
        assertEquals(group,stored);
        assertEquals(cells,stored.cells());
        var wide = new ShapeBounds(64,16,16);
        assertEquals(wide,stored.toShape(wide,List.of(BlockPos.ZERO,BlockPos.ZERO.east(),BlockPos.ZERO.east(2),BlockPos.ZERO.east(3))).bounds());
        assertEquals("layout",assertThrows(IllegalArgumentException.class,
                () -> stored.toShape(bounds,List.of(BlockPos.ZERO,BlockPos.ZERO.east(2)))).getMessage());
        assertTrue(stored.singleCell(BlockPos.ZERO.east(2)).surface().faces().isEmpty());
        assertEquals(11.625/16,stored.singleCell(BlockPos.ZERO.east()).surface().volume(),1e-9);
    }

    @Test void editedArmorMeshRoundTripsInTheSingleLibrary() throws Exception {
        var files = new ArmorBlueprintFiles(directory);
        var mesh = EditableArmorMesh.from(ArmorMesh.of(box(ShapeBounds.BLOCK,0,13.375).compile().geometry()));
        var file = files.save("Mesh",new ArmorBlueprint.Mesh(mesh));
        var restored = files.read(file);
        assertEquals(ArmorBlueprint.Kind.SINGLE,files.readKind(file));
        assertEquals(mesh,restored.toMesh());
        var solid = restored.toShape(ShapeBounds.BLOCK,List.of(BlockPos.ZERO)).compile().geometry();
        assertTrue(solid.contains(13.3,8,8));
        assertFalse(solid.contains(13.4,8,8));
    }

    @Test void unpaintedDividersRoundTripInGroupAndSingleBlueprints() throws Exception {
        var files = new ArmorBlueprintFiles(directory);
        var bounds = new ShapeBounds(32,16,16);
        var cells = List.of(BlockPos.ZERO,BlockPos.ZERO.east());
        var id = UUID.randomUUID();
        var section = new SurfaceMaterials.WorldSection(new Vec3(0,1,.5),new Vec3(2,1,.5),new Vec3(0,1,0));
        var shape = box(bounds,0,32).withProjectedStrokes(List.of(new SurfaceMaterials.WorldStroke(id,List.of(section))),Vec3.ZERO);
        var group = new ArmorBlueprint.Shape(shape,cells);
        var exported = assertInstanceOf(ArmorBlueprint.Shape.class,files.read(files.save("Group divider",group)));
        assertEquals(group,exported);
        assertFalse(exported.document().hasFaceAppearances());
        assertEquals(id,exported.document().materials().strokes().getFirst().id());

        var single = exported.singleCell(cells.getLast());
        var restored = assertInstanceOf(ArmorBlueprint.Shape.class,files.read(files.save("Cell divider",single)));
        assertEquals(single,restored);
        assertFalse(restored.document().hasFaceAppearances());
        assertEquals(id,restored.document().materials().strokes().getFirst().id());
    }

    @Test void sharedLibraryShowsLegacyAndNewFilesTogether() throws Exception {
        var files = new ArmorBlueprintFiles(directory);
        var single = new ArmorBlueprint.Shape(box(ShapeBounds.BLOCK,0,14.125),List.of(BlockPos.ZERO));
        var bounds = new ShapeBounds(32,16,16);
        var multi = new ArmorBlueprint.Shape(box(bounds,0,28.375),List.of(BlockPos.ZERO,BlockPos.ZERO.east()));
        var first = files.save("a single",single);
        var second = files.save("b multi",multi);
        assertEquals(List.of(first,second),files.list());
        assertEquals(directory,second.getParent());
        assertFalse(Files.exists(directory.resolve("multi")));
        var legacy = Files.createDirectories(directory.resolve("multi")).resolve(second.getFileName());
        Files.move(second,legacy);
        assertEquals(List.of(first,legacy),files.list());
        assertEquals(ArmorBlueprint.Kind.MULTI,files.readKind(legacy));
        assertEquals(multi,files.read(legacy));
        assertEquals(single,files.read(first));
        assertThrows(FileAlreadyExistsException.class, () -> files.save("B MULTI",single));
    }

    @Test void unfinishedBlueprintsCanBeSavedPreviewedAndLoaded() throws Exception {
        var files = new ArmorBlueprintFiles(directory);
        var single = missingFace(box(ShapeBounds.BLOCK,0,16));
        var saved = files.read(files.save("Open single", new ArmorBlueprint.Shape(single,List.of(BlockPos.ZERO))));
        assertEquals(single,saved.toShape(ShapeBounds.BLOCK,List.of(BlockPos.ZERO)));
        assertEquals(11,saved.surface().faces().size());
        var mesh = saved.toMesh();
        var damaged = files.read(files.save("Open damage", new ArmorBlueprint.Mesh(mesh)));
        assertEquals(mesh,damaged.toMesh());
        assertEquals(11,damaged.toShape(ShapeBounds.BLOCK,List.of(BlockPos.ZERO)).baseFaces().size());

        var bounds = new ShapeBounds(32,16,16);
        var cells = List.of(BlockPos.ZERO,BlockPos.ZERO.east());
        var group = new ArmorBlueprint.Shape(missingFace(box(bounds,0,32)),cells);
        var loaded = assertInstanceOf(ArmorBlueprint.Shape.class,files.read(files.save("Open group",group)));
        assertEquals(group,loaded);
        assertEquals(cells,com.hooya.stabilizedturret.content.armor.ArmorGroupGeometry.blueprintCells(loaded.document(),cells));
        assertFalse(loaded.singleCell(BlockPos.ZERO).surface().faces().isEmpty());
        assertEquals(11,loaded.surface().faces().size());
    }

    private static PolyShape missingFace(PolyShape input) {
        var shape = input.editableMesh();
        var faces = shape.baseFaces();
        return shape.toBuilder().meshFaces(faces.subList(0,faces.size()-1)).build();
    }

    private static PolyShape box(ShapeBounds bounds, double min, double max) {
        var points = new ArrayList<Polyhedron.Point>();
        for (double x : new double[]{min,max}) for (int y : new int[]{0,16}) for (int z : new int[]{0,16})
            points.add(bounds.point(x,y,z));
        return PolyShape.fromGeometry(Polyhedron.of(points,bounds));
    }
}

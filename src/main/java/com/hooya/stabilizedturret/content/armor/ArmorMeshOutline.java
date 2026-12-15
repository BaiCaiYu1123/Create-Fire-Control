package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.geometry.SurfaceOutline;
import com.hooya.stabilizedturret.copypoly.geometry.SurfacePlane;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Surface creases for selection rendering. */
public final class ArmorMeshOutline {
    public record Line(Vec3 a, Vec3 b) {}

    public static List<Line> build(ArmorMesh mesh) {
        return build(mesh,0);
    }

    static List<Line> build(ArmorMesh mesh, double tolerance) {
        var planes = mesh.faces().stream().map(face -> SurfacePlane.of(face.vertices(),face.normal())).toList();
        return SurfaceOutline.build(planes,tolerance).stream().map(line -> new Line(line.a(),line.b())).toList();
    }

    private ArmorMeshOutline() {}
}

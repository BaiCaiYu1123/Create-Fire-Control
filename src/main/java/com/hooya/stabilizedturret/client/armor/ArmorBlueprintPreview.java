package com.hooya.stabilizedturret.client.armor;

import com.hooya.stabilizedturret.content.armor.ArmorMesh;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

record ArmorBlueprintPreview(ArmorMesh mesh, Vec3 pivot, double radius, List<BlockPos> cells, List<ArmorBlueprintPreview.Edge> edges) {
    private static final int[][] BOX_EDGES = {
        {0,1}, {2,3}, {4,5}, {6,7}, {0,2}, {1,3}, {4,6}, {5,7}, {0,4}, {1,5}, {2,6}, {3,7}
    };
    private static final int[][] BOX_FACES = {
        {0,4,6,2}, {1,3,7,5}, {0,1,5,4}, {2,6,7,3}, {0,2,3,1}, {4,5,7,6}
    };

    record Edge(BlockPos first, BlockPos second) {}

    record View(Vec3 pivot, double radius, double x, double y, double scale, float yaw, float pitch) {
        Vec3 rotate(Vec3 point) { return point.subtract(pivot).yRot(yaw).xRot(pitch); }
        double screenX(Vec3 point) { return x + point.x * scale; }
        double screenY(Vec3 point) { return y - point.y * scale; }
        Vec3 unproject(double mouseX, double mouseY, double depth) {
            return new Vec3((mouseX - x) / scale, (y - mouseY) / scale, depth).xRot(-pitch).yRot(-yaw).add(pivot);
        }

        void vertex(VertexConsumer out, Matrix4f pose, Vec3 point, int color) {
            out.addVertex(pose, (float)screenX(point), (float)screenY(point), (float)(6 + point.z / radius * 4))
                .setColor(color);
        }
    }

    static ArmorBlueprintPreview of(ArmorMesh mesh, List<BlockPos> cells) {
        var points = new ArrayList<Vec3>();
        for (var face : mesh.faces()) points.addAll(face.vertices());
        var edges = new LinkedHashSet<Edge>();
        for (var cell : cells) {
            points.add(Vec3.atLowerCornerOf(cell));
            points.add(Vec3.atLowerCornerOf(cell.offset(1, 1, 1)));
            for (var edge : BOX_EDGES) edges.add(new Edge(corner(cell, edge[0]), corner(cell, edge[1])));
        }
        if (points.isEmpty()) points.addAll(List.of(Vec3.ZERO, new Vec3(1,1,1)));
        double minX = Double.POSITIVE_INFINITY, minY = minX, minZ = minX;
        double maxX = Double.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
        for (var point : points) {
            minX = Math.min(point.x, minX); minY = Math.min(point.y, minY); minZ = Math.min(point.z, minZ);
            maxX = Math.max(point.x, maxX); maxY = Math.max(point.y, maxY); maxZ = Math.max(point.z, maxZ);
        }
        Vec3 low = new Vec3(minX, minY, minZ), high = new Vec3(maxX, maxY, maxZ);
        return new ArmorBlueprintPreview(mesh, low.lerp(high, .5), Math.max(1e-6, low.distanceTo(high) * .5),
            List.copyOf(cells), List.copyOf(edges));
    }

    View view(int left, int top, int right, int bottom, double yaw, double pitch, double zoom) {
        double scale = Math.min(right - left, bottom - top) * .45 * zoom / radius;
        return new View(pivot, radius, (left + right) * .5, (top + bottom) * .5, scale, (float)yaw, (float)pitch);
    }

    BlockPos pick(View view, double mouseX, double mouseY) {
        Vec3 front = view.unproject(mouseX, mouseY, radius + 1), back = view.unproject(mouseX, mouseY, -radius - 1);
        BlockPos nearest = null;
        double distance = Double.POSITIVE_INFINITY;
        for (var cell : cells) {
            var hit = new AABB(cell).clip(front, back).orElse(null);
            if (hit != null && hit.distanceToSqr(front) < distance) {
                distance = hit.distanceToSqr(front);
                nearest = cell;
            }
        }
        return nearest;
    }

    void render(GuiGraphics g, int left, int top, int right, int bottom, View view, BlockPos alignment) {
        g.enableScissor(left, top, right, bottom);
        var output = g.bufferSource().getBuffer(RenderType.gui());
        var pose = g.pose().last().pose();
        for (var face : mesh.faces()) {
            Vec3 normal = face.normal().yRot(view.yaw).xRot(view.pitch);
            if (normal.z <= 0) continue;
            double brightness = .56 + .28 * normal.z + .16 * Math.max(0, normal.y);
            int color = 0xff000000 | ((int)(221 * brightness) << 16) | ((int)(186 * brightness) << 8) | (int)(121 * brightness);
            var points = face.vertices();
            Vec3 a = view.rotate(points.getFirst());
            for (int i = 1; i + 1 < points.size(); i++) {
                Vec3 b = view.rotate(points.get(i)), c = view.rotate(points.get(i + 1));
                view.vertex(output, pose, a, color);
                view.vertex(output, pose, b, color);
                view.vertex(output, pose, c, color);
                view.vertex(output, pose, c, color);
            }
        }
        g.flush();
        if (!edges.isEmpty()) {
            var overlay = g.bufferSource().getBuffer(RenderType.guiOverlay());
            if (alignment != null) highlight(overlay, pose, view, alignment);
            for (var edge : edges) {
                line(overlay, pose, view, edge.first, edge.second, .55, 0x668bc9d1);
            }
            if (alignment != null) {
                for (var edge : BOX_EDGES)
                    line(overlay, pose, view, corner(alignment, edge[0]), corner(alignment, edge[1]), .85, 0xf674e7c0);
            }
            g.flush();
        }
        g.disableScissor();
    }

    private static BlockPos corner(BlockPos cell, int corner) {
        return cell.offset(corner & 1, (corner >> 1) & 1, corner >> 2);
    }

    private static void highlight(VertexConsumer output, Matrix4f pose, View view, BlockPos cell) {
        var points = new Vec3[8];
        for (int i = 0; i < points.length; i++) points[i] = view.rotate(Vec3.atLowerCornerOf(corner(cell, i)));
        for (var face : BOX_FACES) {
            var a = points[face[0]];
            if (points[face[1]].subtract(a).cross(points[face[2]].subtract(a)).z <= 0) continue;
            for (int vertex : face) view.vertex(output, pose, points[vertex], 0x5552dcb4);
        }
    }

    private static void line(VertexConsumer out, Matrix4f pose, View view, BlockPos start, BlockPos end, double width, int color) {
        var a = view.rotate(Vec3.atLowerCornerOf(start));
        var b = view.rotate(Vec3.atLowerCornerOf(end));
        double x = view.screenX(a), y = view.screenY(a);
        double endX = view.screenX(b), endY = view.screenY(b);
        double length = Math.hypot(endX - x, endY - y);
        if (length < 1e-6) return;
        double offsetX = (endY - y) * width / length, offsetY = (x - endX) * width / length;
        out.addVertex(pose, (float)(x - offsetX), (float)(y - offsetY), 12).setColor(color);
        out.addVertex(pose, (float)(endX - offsetX), (float)(endY - offsetY), 12).setColor(color);
        out.addVertex(pose, (float)(endX + offsetX), (float)(endY + offsetY), 12).setColor(color);
        out.addVertex(pose, (float)(x + offsetX), (float)(y + offsetY), 12).setColor(color);
    }
}

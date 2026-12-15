package com.hooya.stabilizedturret.content.bearing.custom.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;

import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.DragSnap;
import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.vec;
import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.vector;

/** The same projected, depth-tested rotation handles for bearings and mount editors. */
public final class RotationRings {
    static final Vec3[] AXES = {new Vec3(1, 0, 0), new Vec3(0, 1, 0), new Vec3(0, 0, 1)};
    static final int[] AXIS_COLORS = {0xffff6565, 0xff8be55b, 0xff62a9ff};
    private static final int RING_SEGMENTS = 60;
    private static final int TUBE_SIDES = 8;
    private static final Vec3 HANDLE_LIGHT = new Vec3(-.4, .9, -.6).normalize();

    private final Projection projection;
    private final Vec3 origin;
    private final List<Ring> values;
    private record Ring(int axis, Vec3[] points) {}
    private record RingHit(Ring ring, Vec3 tangent) {}

    private RotationRings(Projection projection, Vec3 origin, List<Ring> values) {
        this.projection = projection;
        this.origin = origin;
        this.values = values;
    }

    public static final class Drag {
        private final int axis;
        private final Projection projection;
        private final Vec3 center;
        private final Vec3 tangent;
        private final DragSnap snap;
        private final boolean usePlane;
        private Vec3 lastRadial;
        private Vec3 lastPointer;
        private double degrees;

        private Drag(RingHit hit, Projection projection, Vec3 center, double x, double y, boolean fine) {
            axis = hit.ring.axis;
            this.projection = projection;
            this.center = center;
            tangent = hit.tangent;
            snap = new DragSnap(0, false, fine);
            lastPointer = new Vec3(x, y, 0);
            lastRadial = projection.radial(x, y, center, AXES[axis]);
            usePlane = lastRadial != null;
        }

        public int axis() { return axis; }

        public double update(double x, double y, boolean fine) {
            var pointer = new Vec3(x, y, 0);
            var radial = usePlane ? projection.radial(x, y, center, AXES[axis]) : null;
            if (radial != null && lastRadial != null) {
                degrees = BearingEditControls.accumulatedAngle(degrees, lastRadial, radial, AXES[axis]);
            } else {
                degrees += pointer.subtract(lastPointer).dot(tangent);
            }
            lastPointer = pointer;
            lastRadial = radial;
            return snap.sample(degrees, fine);
        }
    }

    public Drag begin(double x, double y, boolean fine) {
        var hit = ringAt(x, y);
        return hit == null ? null : new Drag(hit, projection, origin, x, y, fine);
    }

    public int pick(double x, double y) {
        var hit = ringAt(x, y);
        return hit == null ? -1 : hit.ring.axis;
    }

    private RingHit ringAt(double x, double y) {
        var pointer = new Vec3(x, y, 0);
        RingHit result = null;
        double best = 49;
        for (var ring : values) {
            for (int i = 0; i < ring.points.length; i++) {
                Vec3 a = ring.points[i];
                Vec3 b = ring.points[(i + 1) % ring.points.length];
                if (a == null || b == null) continue;
                Vec3 direction = b.subtract(a);
                double length = direction.length();
                if (length < .5) continue;
                double t = Mth.clamp(pointer.subtract(a).dot(direction) / (length * length), 0, 1);
                double distance = a.add(direction.scale(t)).distanceToSqr(pointer);
                if (distance >= best) continue;
                best = distance;
                Vec3 tangent = direction.scale(Math.min(1.5, 360.0 / (ring.points.length * length)) / length);
                result = new RingHit(ring, tangent);
            }
        }
        return result;
    }

    record Projection(Matrix4f clip, Matrix4f inverse, Vec3 camera, Vec3 plotCenter,
                              Pose3d parent, int width, int height, float partialTick) {
        Vec3 project(Vec3 local) {
            return project(local, false);
        }

        Vec3 project(Vec3 local, boolean includeDepth) {
            var point = vector(local.add(plotCenter));
            if (parent != null) parent.transformPosition(point);
            Vec3 relative = vec(point).subtract(camera);
            var projected = new Vector4f((float) relative.x, (float) relative.y, (float) relative.z, 1).mul(clip);
            if (projected.w <= .01 || Math.abs(projected.z) > projected.w) return null;
            double x = (1 + projected.x / projected.w) * .5 * width;
            double y = (1 - projected.y / projected.w) * .5 * height;
            if (Math.abs(x) > 16 * width || Math.abs(y) > 16 * height) return null;
            return new Vec3(x, y, includeDepth ? projected.w : 0);
        }

        Vec3 unproject(double x, double y, float depth) {
            var vertex = new Vector4f((float) (2 * x / width - 1), (float) (1 - 2 * y / height), depth, 1).mul(inverse);
            Vec3 world = camera.add(vertex.x / vertex.w, vertex.y / vertex.w, vertex.z / vertex.w);
            return (parent == null ? world : vec(parent.transformPositionInverse(vector(world)))).subtract(plotCenter);
        }

        double axisCoordinate(double x, double y, Vec3 origin, Vec3 axis) {
            Vec3 near = unproject(x, y, -1);
            Vec3 ray = unproject(x, y, .9f).subtract(near).normalize();
            Vec3 displacement = near.subtract(origin);
            double alignment = ray.dot(axis);
            double denominator = 1 - alignment * alignment;
            return denominator < 1e-5 ? Double.NaN
                    : (axis.dot(displacement) - alignment * ray.dot(displacement)) / denominator;
        }

        Vec3 radial(double x, double y, Vec3 center, Vec3 normal) {
            Vec3 origin = unproject(x, y, -1);
            Vec3 ray = unproject(x, y, .9f).subtract(origin).normalize();
            double alignment = ray.dot(normal);
            if (Math.abs(alignment) < .12) return null;
            double distance = center.subtract(origin).dot(normal) / alignment;
            if (distance <= 0) return null;
            Vec3 radial = origin.add(ray.scale(distance)).subtract(center);
            return radial.lengthSqr() > 1e-6 ? radial.normalize() : null;
        }
    }

    public static final class View {
        private final Projection projection;

        public View(RenderLevelStageEvent event, BlockPos pos, int width, int height) {
            float tick = event.getPartialTick().getGameTimeDeltaPartialTick(true);
            var level = Minecraft.getInstance().level;
            var plot = Sable.HELPER.getContaining(level, pos);
            Pose3d parent = plot instanceof ClientSubLevel body ? new Pose3d(body.renderPose(tick)) : null;
            var clip = new Matrix4f(event.getProjectionMatrix()).mul(event.getModelViewMatrix());
            projection = new Projection(clip, new Matrix4f(clip).invert(), event.getCamera().getPosition(),
                    Vec3.atLowerCornerOf(pos), parent, width, height, tick);
        }

        public RotationRings render(GuiGraphics graphics, Vec3 origin, int selected) {
            var screen = projection.project(origin, true);
            if (screen == null) return null;
            double scale = handleScale(projection, origin, new Vec3(screen.x, screen.y, 0));
            graphics.flush();
            var buffer = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
            var matrix = graphics.pose().last().pose();
            var result = draw(new HandleMesh(buffer, matrix, projection, screen.z, scale), origin, selected);
            finish(buffer);
            return result;
        }
    }

    static void finish(BufferBuilder buffer) {
        var mesh = buffer.build();
        if (mesh != null) {
            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(true);
            RenderSystem.disableCull();
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            try {
                BufferUploader.drawWithShader(mesh);
            } finally {
                RenderSystem.enableCull();
            }
        }
    }

    static double handleScale(Projection projection, Vec3 origin, Vec3 screen) {
        double pixelsPerBlock = 1;
        for (Vec3 axis : AXES) {
            Vec3 sample = projection.project(origin.add(axis.scale(.1)));
            if (sample != null) pixelsPerBlock = Math.max(pixelsPerBlock, sample.distanceTo(screen) / .1);
        }
        return Mth.clamp(1 / pixelsPerBlock, .001, .078);
    }

    static RotationRings draw(HandleMesh mesh, Vec3 pivot, int selected) {
        Projection projection = mesh.projection;
        double scale = mesh.scale;
        double radius = 54 * scale;
        List<Ring> values = new ArrayList<>(AXES.length);
        for (int axis = 0; axis < AXES.length; axis++) {
            Vec3 normal = AXES[axis];
            Vec3 u = AXES[(axis + 1) % AXES.length];
            Vec3 v = normal.cross(u);
            int color = selected == axis ? 0xffffecd0 : AXIS_COLORS[axis];
            var points = new Vec3[RING_SEGMENTS];
            Rim previous = null;
            Vec3 tip = null;
            // Leave space for a tangential arrowhead at the end of the circular shaft.
            int shoulderIndex = RING_SEGMENTS - 2;
            for (int i = 0; i <= shoulderIndex; i++) {
                double radians = (2 * Math.PI * i) / RING_SEGMENTS + (axis + .4) * Math.PI / 3;
                Vec3 radial = u.scale(Math.cos(radians)).add(v.scale(Math.sin(radians)));
                Vec3 center = pivot.add(radial.scale(radius));
                points[i] = projection.project(center);
                var rim = mesh.rim(center, radial, normal, 1.8 * scale, color);
                if (previous != null) mesh.connect(previous, rim);
                else {
                    tip = center;
                    mesh.cap(rim, center, shade(color, radial.cross(normal)));
                }
                if (i == shoulderIndex) {
                    Vec3 direction = tip.subtract(center).normalize();
                    mesh.arrowhead(center, tip, normal.cross(direction), normal, 5.1 * scale, color);
                }
                previous = rim;
            }
            // Picking follows the arrowhead's straight centerline across the gap.
            if (points[shoulderIndex] != null && points[0] != null) {
                points[shoulderIndex + 1] = points[shoulderIndex].lerp(points[0], .5);
            }
            values.add(new Ring(axis, points));
        }
        return new RotationRings(projection, pivot, values);
    }

    static int shade(int color, Vec3 normal) {
        double light = .62 + .46 * (normal.dot(HANDLE_LIGHT) + 1) * .5;
        int red = Math.min(255, (int) ((color >> 16 & 255) * light));
        int green = Math.min(255, (int) ((color >> 8 & 255) * light));
        int blue = Math.min(255, (int) ((color & 255) * light));
        return 0xff000000 | red << 16 | green << 8 | blue;
    }

    record Rim(Vec3[] vertices, int[] colors) {}

    record HandleMesh(BufferBuilder buffer, Matrix4f matrix, Projection projection, double depth, double scale) {
        @Nullable
        Vec3 project(Vec3 world) {
            var screen = projection.project(world, true);
            if (screen == null) return null;
            // Reserve a depth range behind the editor controls so the handles can occlude one another.
            double z = Mth.clamp(-40 + (depth - screen.z) * .45 / scale, -80, -4);
            return new Vec3(screen.x, screen.y, z);
        }

        Rim rim(Vec3 center, Vec3 u, Vec3 v, double radius, int color) {
            var vertices = new Vec3[TUBE_SIDES];
            var colors = new int[TUBE_SIDES];
            for (int i = 0; i < TUBE_SIDES; i++) {
                double angle = 2 * Math.PI * i / TUBE_SIDES;
                Vec3 normal = u.scale(Math.cos(angle)).add(v.scale(Math.sin(angle)));
                vertices[i] = project(center.add(normal.scale(radius)));
                colors[i] = shade(color, normal);
            }
            return new Rim(vertices, colors);
        }

        void connect(Rim start, Rim end) {
            for (int i = 0; i < TUBE_SIDES; i++) {
                int next = (i + 1) % TUBE_SIDES;
                face(start.vertices[i], start.colors[i], start.vertices[next], start.colors[next], end.vertices[i], end.colors[i]);
                face(end.vertices[i], end.colors[i], start.vertices[next], start.colors[next], end.vertices[next], end.colors[next]);
            }
        }

        void cap(Rim rim, Vec3 center, int color) {
            Vec3 point = project(center);
            for (int i = 0; i < TUBE_SIDES; i++) {
                face(point, color, rim.vertices[i], color, rim.vertices[(i + 1) % TUBE_SIDES], color);
            }
        }

        void arrowhead(Vec3 shoulder, Vec3 tip, Vec3 u, Vec3 v, double radius, int color) {
            var rim = rim(shoulder, u, v, radius, color);
            Vec3 point = project(tip);
            for (int i = 0; i < TUBE_SIDES; i++) {
                int next = (i + 1) % TUBE_SIDES;
                face(point, color, rim.vertices[i], rim.colors[i], rim.vertices[next], rim.colors[next]);
            }
            cap(rim, shoulder, shade(color, shoulder.subtract(tip).normalize()));
        }

        private void face(@Nullable Vec3 a, int colorA, @Nullable Vec3 b, int colorB, @Nullable Vec3 c, int colorC) {
            if (a == null || b == null || c == null) return;
            buffer.addVertex(matrix, (float) a.x, (float) a.y, (float) a.z).setColor(colorA);
            buffer.addVertex(matrix, (float) b.x, (float) b.y, (float) b.z).setColor(colorB);
            buffer.addVertex(matrix, (float) c.x, (float) c.y, (float) c.z).setColor(colorC);
        }
    }

}

package com.hooya.stabilizedturret.content.bearing.custom.client;

import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingEntity;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.HandleMode;
import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.DragSnap;
import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.component;
import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.withComponent;
import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.rotate;
import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.vec;
import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.vector;

/** The live world supplies depth, surroundings and lighting while a local camera edits the mount. */
final class BearingWorldEditor {
    private static final Vec3[] AXES = {new Vec3(1, 0, 0), new Vec3(0, 1, 0), new Vec3(0, 0, 1)};
    private static final int[] AXIS_COLORS = {0xffff6565, 0xff8be55b, 0xff62a9ff};
    private static final int RING_SEGMENTS = 60;
    private static final int TUBE_SIDES = 8;
    private static final int AXIS_COLOR = 0xffffcf72;
    private static final Vec3 HANDLE_LIGHT = new Vec3(-.4, .9, -.6).normalize();
    private final Set<KeyMapping> movement = new HashSet<>();
    private Projection projection;
    private Marker camera;
    private Vec3 velocity = Vec3.ZERO;
    private Handles handles;
    private Rings rings;
    private HandleMode drawnMode;
    private Drag drag;
    private int cameraButton = -1;

    private record Handles(Vec3 origin, Vec3 screen, Vec3[] tips) {}
    private record Ring(int axis, Vec3[] points) {}
    private record Rings(Vec3 origin, List<Ring> values) {}
    private record RingHit(Ring ring, Vec3 tangent) {}

    private interface Drag {
        int axis();
        CustomBearingSettings initial();
        CustomBearingSettings update(double x, double y, boolean fine);
    }

    private record LinearDrag(int axis, Projection projection, Vec3 origin, double start, DragSnap snap,
                              CustomBearingSettings initial, boolean pivot) implements Drag {
        @Override
        public CustomBearingSettings update(double x, double y, boolean fine) {
            double coordinate = projection.axisCoordinate(x, y, origin, AXES[axis]);
            if (!Double.isFinite(coordinate)) return null;
            double value = snap.sample(coordinate - start, fine);
            return pivot ? initial.withPosition(initial.offset(), withComponent(initial.pivotOffset(), axis, value))
                    : initial.withPosition(withComponent(initial.offset(), axis, value), initial.pivotOffset());
        }
    }

    private static final class AngularDrag implements Drag {
        private final int axis;
        private final Direction facing;
        private final CustomBearingSettings initial;
        private final HandleMode mode;
        private final double motorAngle;
        private final Projection projection;
        private final Vec3 center;
        private final Vec3 tangent;
        private final DragSnap snap;
        private final boolean usePlane;
        private Vec3 lastRadial;
        private Vec3 lastPointer;
        private double degrees;

        AngularDrag(RingHit hit, Projection projection, Vec3 center, Direction facing, double motorAngle,
                    CustomBearingSettings initial, HandleMode mode, double x, double y, boolean fine) {
            axis = hit.ring.axis;
            this.projection = projection;
            this.center = center;
            this.facing = facing;
            this.motorAngle = motorAngle;
            this.initial = initial;
            this.mode = mode;
            tangent = hit.tangent;
            snap = new DragSnap(0, false, fine);
            lastPointer = new Vec3(x, y, 0);
            lastRadial = projection.radial(x, y, center, AXES[axis]);
            usePlane = lastRadial != null;
        }

        @Override public int axis() { return axis; }
        @Override public CustomBearingSettings initial() { return initial; }

        @Override
        public CustomBearingSettings update(double x, double y, boolean fine) {
            var pointer = new Vec3(x, y, 0);
            var radial = usePlane ? projection.radial(x, y, center, AXES[axis]) : null;
            if (radial != null && lastRadial != null) {
                degrees = BearingEditControls.accumulatedAngle(degrees, lastRadial, radial, AXES[axis]);
            } else {
                degrees += pointer.subtract(lastPointer).dot(tangent);
            }
            lastPointer = pointer;
            lastRadial = radial;
            double change = snap.sample(degrees, fine);
            if (change == 0) return initial;
            Vec3 normal = AXES[axis];
            var delta = new Quaterniond().rotationAxis(Math.toRadians(change), normal.x, normal.y, normal.z);
            return mode == HandleMode.ROTATION ? initial.rotateStructure(facing, motorAngle, delta)
                    : initial.withAxisRotation(facing, initial.axisRotation(facing).premul(delta));
        }
    }

    private record Projection(Matrix4f clip, Matrix4f inverse, Vec3 camera, Vec3 plotCenter,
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

    Marker camera() {
        return camera != null && camera.level() == Minecraft.getInstance().level ? camera : null;
    }

    void start(CustomBearingEntity bearing) {
        var mc = Minecraft.getInstance();
        if (camera != null || mc.level == null || mc.player == null) return;
        var view = mc.gameRenderer.getMainCamera();
        Vec3 start = view.getPosition().add(0, .8, 0)
                .add(Vec3.directionFromRotation(0, view.getYRot() + 90).scale(.65));
        camera = new EditorCamera(mc.level, mc.player.getEyeHeight());
        camera.moveTo(start.x, start.y - camera.getEyeHeight(), start.z, view.getYRot(), view.getXRot());
        camera.setOldPosAndRot();
        focus(bearing);
    }

    void focus(CustomBearingEntity bearing) {
        if (camera() == null || bearing == null) return;
        camera.lookAt(EntityAnchorArgument.Anchor.EYES, bearing.worldCenter(1));
        syncLook();
    }

    void close() {
        camera = null;
        projection = null;
        handles = null;
        rings = null;
        drawnMode = null;
        drag = null;
        cameraButton = -1;
        velocity = Vec3.ZERO;
        movement.clear();
    }

    void capture(RenderLevelStageEvent event, CustomBearingEntity bearing, int width, int height) {
        if (bearing == null || camera() == null) return;
        float tick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        Pose3d parent = bearing.parent() instanceof ClientSubLevel body ? new Pose3d(body.renderPose(tick)) : null;
        Matrix4f clip = new Matrix4f(event.getProjectionMatrix()).mul(event.getModelViewMatrix());
        projection = new Projection(clip, new Matrix4f(clip).invert(), event.getCamera().getPosition(),
                bearing.cell().getCenter(), parent, width, height, tick);
    }

    void draw(GuiGraphics graphics, CustomBearingEntity bearing, CustomBearingSettings settings, @Nullable HandleMode mode) {
        handles = null;
        rings = null;
        drawnMode = null;
        if (bearing == null || !bearing.assembled() || projection == null || mode == null) return;
        var facing = bearing.facing();
        Vec3 pivot = settings.pivot(facing);

        graphics.flush();
        var buffer = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        var matrix = graphics.pose().last().pose();
        drawBearingAxis(buffer, matrix, settings, facing);
        Vec3 pivotScreen = projection.project(pivot);
        if (pivotScreen != null) diamond(buffer, matrix, pivotScreen);

        Vec3 origin = pivot;
        if (mode == HandleMode.OFFSET) {
            Vec3 root = Vec3.atLowerCornerOf(bearing.assemblyRoot().subtract(bearing.cell()));
            double angle = previewAngle(bearing, settings);
            origin = settings.transform(root, facing, settings.structureRotation(facing, angle));
        }
        var projectedOrigin = projection.project(origin, true);
        if (projectedOrigin != null) {
            double scale = handleScale(origin, new Vec3(projectedOrigin.x, projectedOrigin.y, 0));
            var mesh = new HandleMesh(buffer, matrix, projection, projectedOrigin.z, scale);
            if (mode.translation) drawArrows(mesh, origin, scale);
            else drawRings(mesh, origin, scale);
            drawnMode = mode;
        }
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
        if (handles != null) for (int axis = 0; axis < 3; axis++) {
            Vec3 tip = handles.tips[axis];
            if (tip != null) graphics.drawString(Minecraft.getInstance().font, "XYZ".substring(axis, axis + 1),
                    (int) tip.x + 4, (int) tip.y - 7, AXIS_COLORS[axis], true);
        }
    }

    private double previewAngle(CustomBearingEntity bearing, CustomBearingSettings settings) {
        return settings.angle() == bearing.settings().angle() ? bearing.renderAngle(projection.partialTick) : settings.angle();
    }

    private void drawBearingAxis(BufferBuilder buffer, Matrix4f matrix, CustomBearingSettings settings, Direction facing) {
        Vec3 pivot = settings.pivot(facing);
        var frame = settings.axisRotation(facing);
        Vec3 axis = rotate(AXES[1], frame);
        for (int i = -8; i < 8; i += 2) {
            var from = projection.project(pivot.add(axis.scale(i * .22)));
            var to = projection.project(pivot.add(axis.scale((i + 1) * .22)));
            if (from != null && to != null) line(buffer, matrix, from, to, AXIS_COLOR, 2);
        }
        Vec3 front = pivot.add(axis.scale(.6));
        Vec3 strokeStart = projection.project(front);
        Vec3 strokeEnd = projection.project(front.add(rotate(AXES[0], frame).scale(.42)));
        if (strokeStart != null && strokeEnd != null) line(buffer, matrix, strokeStart, strokeEnd, AXIS_COLOR, 2.5);
    }

    private double handleScale(Vec3 origin, Vec3 screen) {
        double pixelsPerBlock = 1;
        for (Vec3 axis : AXES) {
            Vec3 sample = projection.project(origin.add(axis.scale(.1)));
            if (sample != null) pixelsPerBlock = Math.max(pixelsPerBlock, sample.distanceTo(screen) / .1);
        }
        return Mth.clamp(1 / pixelsPerBlock, .001, .078);
    }

    private void drawArrows(HandleMesh mesh, Vec3 origin, double scale) {
        Vec3 center = projection.project(origin);
        Vec3[] tips = new Vec3[3];
        for (int axis = 0; axis < AXES.length; axis++) {
            Vec3 direction = AXES[axis];
            Vec3 shoulder = origin.add(direction.scale(35 * scale));
            Vec3 tip = origin.add(direction.scale(49 * scale));
            Vec3 aim = projection.project(tip);
            if (aim == null || aim.distanceToSqr(center) < 25) continue;
            tips[axis] = aim;
            int color = handleColor(axis);
            Vec3 u = AXES[(axis + 1) % AXES.length];
            Vec3 v = direction.cross(u);
            var base = mesh.rim(origin, u, v, 2.35 * scale, color);
            var neck = mesh.rim(shoulder, u, v, 2.35 * scale, color);
            mesh.connect(base, neck);
            mesh.cap(base, origin, shade(color, direction.scale(-1)));
            mesh.arrowhead(shoulder, tip, u, v, 6.1 * scale, color);
        }
        handles = new Handles(origin, center, tips);
    }

    private void drawRings(HandleMesh mesh, Vec3 pivot, double scale) {
        double radius = 54 * scale;
        List<Ring> values = new ArrayList<>(AXES.length);
        for (int axis = 0; axis < AXES.length; axis++) {
            Vec3 normal = AXES[axis];
            Vec3 u = AXES[(axis + 1) % AXES.length];
            Vec3 v = normal.cross(u);
            int color = handleColor(axis);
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
        rings = new Rings(pivot, values);
    }

    boolean mousePressed(double x, double y, int button, CustomBearingEntity bearing, CustomBearingSettings draft,
                         @Nullable HandleMode mode, boolean fine) {
        if (camera() == null || drag != null) return false;
        if (button == 1 || button == 2) {
            cameraButton = button;
            return true;
        }
        if (button != 0 || cameraButton >= 0 || bearing == null || !bearing.assembled()
                || projection == null || mode == null || mode != drawnMode) return false;
        if (mode.translation && handles != null) {
            int axis = arrowAt(x, y);
            if (axis < 0) return false;
            double start = projection.axisCoordinate(x, y, handles.origin, AXES[axis]);
            if (!Double.isFinite(start)) return false;
            boolean pivot = mode == HandleMode.PIVOT;
            Vec3 position = pivot ? draft.pivotOffset() : draft.offset();
            drag = new LinearDrag(axis, projection, handles.origin, start, new DragSnap(component(position, axis), true, fine), draft, pivot);
        } else if (!mode.translation && rings != null) {
            var hit = ringAt(x, y);
            if (hit == null) return false;
            drag = new AngularDrag(hit, projection, rings.origin, bearing.facing(), previewAngle(bearing, draft), draft, mode, x, y, fine);
        } else {
            return false;
        }
        Vec3 from = new Vec3(camera.xo, camera.yo, camera.zo);
        camera.setPos(from.lerp(camera.position(), projection.partialTick));
        camera.setOldPosAndRot();
        velocity = Vec3.ZERO;
        return true;
    }

    private int arrowAt(double x, double y) {
        int axis = -1;
        double best = 8;
        for (int i = 0; i < handles.tips.length; i++) {
            var tip = handles.tips[i];
            if (tip == null) continue;
            Vec3 offset = new Vec3(x - handles.screen.x, y - handles.screen.y, 0);
            Vec3 direction = tip.subtract(handles.screen);
            double t = offset.dot(direction) / direction.lengthSqr();
            if (t < .2 || t > 1.18) continue;
            double distance = offset.subtract(direction.scale(t)).length();
            if (distance < best) {
                axis = i;
                best = distance;
            }
        }
        return axis;
    }

    private RingHit ringAt(double x, double y) {
        var pointer = new Vec3(x, y, 0);
        RingHit result = null;
        double best = 49;
        for (var ring : rings.values) {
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

    boolean mouseDragged(double x, double y, int button, double dx, double dy, boolean fine,
                         Consumer<CustomBearingSettings> update) {
        if (button == 0 && drag != null) {
            var settings = drag.update(x, y, fine);
            if (settings != null) update.accept(settings);
            return true;
        }
        if (camera() == null || button != cameraButton) return false;
        if (button == 1) {
            camera.setYRot(camera.getYRot() + (float) dx * .35f);
            camera.setXRot(Mth.clamp(camera.getXRot() + (float) dy * .35f, -89, 89));
            syncLook();
        } else if (button == 2) {
            Vec3 right = Vec3.directionFromRotation(0, camera.getYRot() + 90);
            Vec3 up = right.cross(camera.getLookAngle()).normalize();
            moveCamera(right.scale(dx * .016).add(up.scale(-dy * .016)));
        }
        return true;
    }

    boolean mouseReleased(int button) {
        if (button == cameraButton) {
            cameraButton = -1;
            return true;
        }
        return false;
    }

    @Nullable
    CustomBearingSettings endDrag() {
        if (drag == null) return null;
        var initial = drag.initial();
        drag = null;
        return initial;
    }

    boolean mouseScrolled(double delta) {
        if (camera() == null) return false;
        if (drag == null) moveCamera(camera.getLookAngle().scale(delta * .7));
        return true;
    }

    private void syncLook() {
        camera.yRotO = camera.getYRot();
        camera.xRotO = camera.getXRot();
    }

    private void moveCamera(Vec3 delta) {
        camera.setPos(camera.position().add(delta));
        camera.xo += delta.x;
        camera.yo += delta.y;
        camera.zo += delta.z;
    }

    private static KeyMapping[] movementKeys() {
        var options = Minecraft.getInstance().options;
        return new KeyMapping[] {options.keyUp, options.keyDown, options.keyLeft, options.keyRight,
                options.keyJump, options.keyShift, options.keySprint};
    }

    boolean key(int key, int scanCode, boolean pressed) {
        for (KeyMapping mapping : movementKeys()) {
            if (!mapping.matches(key, scanCode)) continue;
            if (pressed) movement.add(mapping);
            else movement.remove(mapping);
            return true;
        }
        return false;
    }

    void tick(boolean keyboard) {
        if (camera() == null) return;
        camera.setOldPosAndRot();
        if (!keyboard || !Minecraft.getInstance().isWindowActive()) {
            movement.clear();
            velocity = Vec3.ZERO;
            return;
        }
        if (drag != null) return;
        var options = Minecraft.getInstance().options;
        int forward = motion(options.keyUp, options.keyDown);
        int sideways = motion(options.keyRight, options.keyLeft);
        int vertical = motion(options.keyJump, options.keyShift);
        Vec3 step = camera.getLookAngle().scale(forward)
                .add(Vec3.directionFromRotation(0, camera.getYRot() + 90).scale(sideways)).add(0, vertical, 0);
        Vec3 target = step.normalize().scale(movement.contains(options.keySprint) ? .8 : .24);
        velocity = velocity.lerp(target, .48);
        if (velocity.lengthSqr() < 1e-7) velocity = Vec3.ZERO;
        camera.setPos(camera.position().add(velocity));
    }

    private int motion(KeyMapping positive, KeyMapping negative) {
        return (movement.contains(positive) ? 1 : 0) - (movement.contains(negative) ? 1 : 0);
    }

    private int handleColor(int axis) {
        return drag != null && drag.axis() == axis ? 0xffffecd0 : AXIS_COLORS[axis];
    }

    private static int shade(int color, Vec3 normal) {
        double light = .62 + .46 * (normal.dot(HANDLE_LIGHT) + 1) * .5;
        int red = Math.min(255, (int) ((color >> 16 & 255) * light));
        int green = Math.min(255, (int) ((color >> 8 & 255) * light));
        int blue = Math.min(255, (int) ((color & 255) * light));
        return 0xff000000 | red << 16 | green << 8 | blue;
    }

    private record Rim(Vec3[] vertices, int[] colors) {}

    private record HandleMesh(BufferBuilder buffer, Matrix4f matrix, Projection projection, double depth, double scale) {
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

    private static void diamond(BufferBuilder buffer, Matrix4f matrix, Vec3 center) {
        Vec3 left = center.add(-4, 0, 0);
        Vec3 right = center.add(4, 0, 0);
        triangle(buffer, matrix, left, right, center.add(0, -4, 0), AXIS_COLOR);
        triangle(buffer, matrix, right, left, center.add(0, 4, 0), AXIS_COLOR);
    }

    private static void line(BufferBuilder buffer, Matrix4f matrix, Vec3 a, Vec3 b, int color, double width) {
        var normal = new Vec3(a.y - b.y, b.x - a.x, 0).normalize().scale(width / 2);
        triangle(buffer, matrix, a.add(normal), a.subtract(normal), b.add(normal), color);
        triangle(buffer, matrix, b.add(normal), a.subtract(normal), b.subtract(normal), color);
    }

    private static void triangle(BufferBuilder buffer, Matrix4f matrix, Vec3 a, Vec3 b, Vec3 c, int color) {
        buffer.addVertex(matrix, (float) a.x, (float) a.y, -90).setColor(color);
        buffer.addVertex(matrix, (float) b.x, (float) b.y, -90).setColor(color);
        buffer.addVertex(matrix, (float) c.x, (float) c.y, -90).setColor(color);
    }

    private static final class EditorCamera extends Marker {
        private final EntityDimensions dimensions;

        EditorCamera(Level level, float eyeHeight) {
            super(EntityType.MARKER, level);
            dimensions = super.getDimensions(Pose.STANDING).withEyeHeight(eyeHeight);
            refreshDimensions();
        }

        @Override
        public EntityDimensions getDimensions(Pose pose) {
            return dimensions == null ? super.getDimensions(pose) : dimensions;
        }
    }
}

package com.hooya.stabilizedturret.content.bearing.custom.client;

import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingEntity;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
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

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.HandleMode;
import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.DragSnap;
import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.component;
import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.withComponent;
import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.rotate;
import static com.hooya.stabilizedturret.content.bearing.custom.client.RotationRings.AXES;
import static com.hooya.stabilizedturret.content.bearing.custom.client.RotationRings.AXIS_COLORS;
import static com.hooya.stabilizedturret.content.bearing.custom.client.RotationRings.HandleMesh;
import static com.hooya.stabilizedturret.content.bearing.custom.client.RotationRings.Projection;
import static com.hooya.stabilizedturret.content.bearing.custom.client.RotationRings.handleScale;
import static com.hooya.stabilizedturret.content.bearing.custom.client.RotationRings.shade;

/** The live world supplies depth, surroundings and lighting while a local camera edits the mount. */
final class BearingWorldEditor {
    private static final int AXIS_COLOR = 0xffffcf72;
    private final Set<KeyMapping> movement = new HashSet<>();
    private Projection projection;
    private Marker camera;
    private Vec3 velocity = Vec3.ZERO;
    private Handles handles;
    private RotationRings rings;
    private HandleMode drawnMode;
    private Drag drag;
    private int cameraButton = -1;

    private record Handles(Vec3 origin, Vec3 screen, Vec3[] tips) {}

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

    private record AngularDrag(RotationRings.Drag rotation, Direction facing, double motorAngle,
                               CustomBearingSettings initial, HandleMode mode) implements Drag {
        @Override public int axis() { return rotation.axis(); }

        @Override
        public CustomBearingSettings update(double x, double y, boolean fine) {
            double change = rotation.update(x, y, fine);
            if (change == 0) return initial;
            Vec3 normal = AXES[axis()];
            var delta = new Quaterniond().rotationAxis(Math.toRadians(change), normal.x, normal.y, normal.z);
            return mode == HandleMode.ROTATION ? initial.rotateStructure(facing, motorAngle, delta)
                    : initial.withAxisRotation(facing, initial.axisRotation(facing).premul(delta));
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
            double scale = handleScale(projection, origin, new Vec3(projectedOrigin.x, projectedOrigin.y, 0));
            var mesh = new HandleMesh(buffer, matrix, projection, projectedOrigin.z, scale);
            if (mode.translation) drawArrows(mesh, origin, scale);
            else rings = RotationRings.draw(mesh, origin, drag == null ? -1 : drag.axis());
            drawnMode = mode;
        }
        RotationRings.finish(buffer);
        if (handles != null) for (int axis = 0; axis < 3; axis++) {
            Vec3 tip = handles.tips[axis];
            if (tip != null) graphics.drawString(Minecraft.getInstance().font, "XYZ".substring(axis, axis + 1),
                    (int) tip.x + 4, (int) tip.y - 7, AXIS_COLORS[axis], true);
        }
    }

    private double previewAngle(CustomBearingEntity bearing, CustomBearingSettings settings) {
        return settings.angle() == bearing.settings().angle() ? bearing.renderAngle(projection.partialTick()) : settings.angle();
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
            var rotation = rings.begin(x, y, fine);
            if (rotation == null) return false;
            drag = new AngularDrag(rotation, bearing.facing(), previewAngle(bearing, draft), draft, mode);
        } else {
            return false;
        }
        Vec3 from = new Vec3(camera.xo, camera.yo, camera.zo);
        camera.setPos(from.lerp(camera.position(), projection.partialTick()));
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

package com.hooya.stabilizedturret.client;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Set;
import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.client.armor.ArmorEditorTheme;
import com.hooya.stabilizedturret.content.bearing.custom.client.RotationRings;
import com.hooya.stabilizedturret.copypoly.client.EditorMouseCapture;
import com.hooya.stabilizedturret.copypoly.client.PolyWorldEditor;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineAdjustment;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlock;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlockEntity;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Dimensions;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineOrientation;
import com.hooya.stabilizedturret.content.magazine.MianbaoRackEditor;
import com.hooya.stabilizedturret.content.magazine.MountEditor;
import com.hooya.stabilizedturret.network.MountEditorPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

/** 火控挂架和折叠弹仓世界编辑器。仅预览渲染读取草稿，应用前不修改世界。 */
public final class MountEditorScreen extends Screen implements PolyWorldEditor.CameraView {
    private static final Direction[] AXES = {Direction.EAST, Direction.UP, Direction.SOUTH};
    private static final int WIDTH = 226, HEIGHT = 230, HEADER = 34;
    private static final int LIGHT = ArmorEditorTheme.HEADER_TEXT, MUTED = ArmorEditorTheme.MUTED;
    private static final int[] LABELS = {0xffa43d31, 0xff336b3c, 0xff244e89};
    private static final int SCALE = 6;
    private final MountEditorPayload original;
    private final BlockEntity target;
    private final FoldingMagazineOrientation facing;
    private final Vec3 pivot;
    private final Set<BlockPos> row;
    private final int sizeRow;
    private static volatile RackPreview rack;
    private record RackPreview(BlockEntity target, Object pose) {}

    public static Object rackPreview(BlockAndTintGetter level, BlockPos pos, Object original) {
        var preview = rack;
        return preview != null && preview.target.getBlockPos().equals(pos) && level.getBlockEntity(pos) == preview.target
            ? preview.pose : original;
    }

    public static Draft preview(FoldingMagazineBlockEntity entity) {
        if (Minecraft.getInstance().screen instanceof MountEditorScreen screen
                && screen.row.contains(entity.getBlockPos()) && screen.target.getLevel() == entity.getLevel()) {
            return screen.draft;
        }
        return null;
    }
    private final ArrayDeque<Draft> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private final EditBox[] fields = new EditBox[7];
    private final Button[] mirrors = new Button[3];
    private Button apply, undoButton, redoButton;
    private Button moveMode, rotateMode;
    private MountEditorView view;
    private FoldingMagazineAdjustment rendered;
    private Draft draft, dragStart;
    private RotationRings.Drag ringDrag;
    private final EditorMouseCapture cameraMouse = new EditorMouseCapture();
    private boolean syncing, collapsed, draggingPanel, rotationMode;
    private int dragButton = -1;
    private int left = 8, top = 8, editing = -1, invalid = -1, handle = -1;
    private double startX, startY;
    private double startParameter;

    // Preserve the chosen Euler representation while typing through ±90°. The saved pose is always a quaternion.
    public record Draft(FoldingMagazineAdjustment pose, Vec3 angles, Dimensions dimensions) {}

    private static Component tr(String key, Object... args) {
        return Component.translatable("screen.create_fire_control.mount_editor." + key, args);
    }

    public static void open(MountEditorPayload packet) {
        var mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.screen != null || !mc.level.hasChunkAt(packet.pos())) return;
        var target = mc.level.getBlockEntity(packet.pos());
        if (target != null && (target instanceof FoldingMagazineBlockEntity || MianbaoRackEditor.supports(target.getBlockState()))) {
            mc.setScreen(new MountEditorScreen(packet, target));
        }
    }

    private MountEditorScreen(MountEditorPayload packet, BlockEntity target) {
        super(tr(target instanceof FoldingMagazineBlockEntity ? "magazine" : "title"));
        original = packet;
        this.target = target;
        facing = MountEditor.orientation(target.getBlockState());
        pivot = target instanceof FoldingMagazineBlockEntity door
            ? Vec3.atLowerCornerOf(facing.forward().getNormal()).scale(door.rowHalfSteps() * .5) : Vec3.ZERO;
        row = target instanceof FoldingMagazineBlockEntity
            ? Set.copyOf(FoldingMagazineBlock.row(target.getLevel(), target.getBlockPos(), facing)) : Set.of();
        sizeRow = row.isEmpty() ? 0 : 21;
        draft = new Draft(packet.pose(), packet.pose().gridAngles(facing), packet.dimensions());
        rendered = packet.pose();
    }

    MountEditorView view() { return view; }
    boolean rotationMode() { return rotationMode && !collapsed; }
    @Override public Entity editorCamera() { return view == null ? null : view.controls.cameraEntity(); }
    Vec3 offset() { return draft.pose.offset(facing); }
    static Vec3 axis(int index) { return Vec3.atLowerCornerOf(AXES[index].getNormal()); }
    @Override public boolean isPauseScreen() { return false; }

    @Override
    public void tick() {
        if (!view.controls.active() || target.isRemoved() || minecraft.player == null || !minecraft.player.isAlive()
                || minecraft.level.getBlockEntity(original.pos()) != target) {
            onClose();
            return;
        }
        if (!minecraft.isWindowActive()) stopDrag();
        view.tick(!(getFocused() instanceof EditBox) && !draggingPanel && dragStart == null);
        // Coalesce continuous dragging and typing into at most one chunk update per tick.
        if (row.isEmpty() && !rendered.equals(draft.pose)) {
            rendered = draft.pose;
            try {
                rack = new RackPreview(target, MianbaoRackEditor.nativePose(rendered));
                redrawRack();
            } catch (ReflectiveOperationException ex) {
                StabilizedTurret.LOGGER.error("Could not preview rack", ex);
                onClose();
            }
        }
    }

    private void redrawRack() {
        if (target.isRemoved() || target.getLevel() != minecraft.level) return;
        var section = SectionPos.of(target.getBlockPos());
        minecraft.level.setSectionDirtyWithNeighbors(section.x(), section.y(), section.z());
    }

    @Override
    public void removed() {
        if (rack != null && rack.target == target) {
            rack = null;
            redrawRack();
        }
        stopDrag();
        if (view != null) view.controls.stop();
        super.removed();
    }

    private void apply() {
        if (invalid != -1) return;
        if (!draft.pose.equals(original.pose()) || !draft.dimensions.equals(original.dimensions())) {
            PacketDistributor.sendToServer(new MountEditorPayload(original.pos(), original.session(), draft.pose, draft.dimensions));
        }
        onClose();
    }

    @Override
    protected void init() {
        if (view == null) view = new MountEditorView(original.pos(), pivot);
        stopDrag();
        editing = invalid = -1;
        left = Math.clamp(left, 0, Math.max(0, width - WIDTH));
        top = Math.clamp(top, 0, Math.max(0, height - panelHeight()));
        button(tr("view"), 130, 8, 62, view::reset).setTooltip(Tooltip.create(tr("camera")));
        button(Component.literal(collapsed ? "+" : "−"), 195, 8, 20, () -> {
            collapsed = !collapsed;
            rebuildWidgets();
        });
        if (collapsed) return;
        for (int i = 0; i < 3; i++) {
            int index = i, y = 47 + i * 21;
            field(i, 31, y, 60, tr("offset"), "offset_help");
            field(i + 3, 96, y, 61, tr("angle"), "angle_help");
            mirrors[i] = button(Component.empty(), 162, y, 51, () -> {
                var pose = draft.pose.mirrorAcross(AXES[index], facing);
                change(new Draft(pose, draft.angles, draft.dimensions), true);
            });
            mirrors[i].setTooltip(Tooltip.create(tr("mirror_help", "XYZ".substring(i, i + 1))));
        }
        button(Component.literal("−"), 73, 111, 23, () -> nudge(SCALE, -1));
        field(SCALE, 101, 111, 84, tr("scale"), "scale_help");
        button(Component.literal("+"), 190, 111, 23, () -> nudge(SCALE, 1));
        if (!row.isEmpty()) {
            for (int i = 0; i < 2; i++) {
                boolean fixed = i == 1;
                int x = 50 + 105 * i;
                var tip = Tooltip.create(tr(fixed ? "fixed_help" : "width_help"));
                button(Component.literal("−"), x, 132, 16, () -> resize(fixed, -1)).setTooltip(tip);
                button(Component.literal("+"), x + 43, 132, 16, () -> resize(fixed, 1)).setTooltip(tip);
            }
        }
        undoButton = button(tr("undo"), 13, 133 + sizeRow, 62, () -> history(undo, redo));
        redoButton = button(tr("redo"), 80, 133 + sizeRow, 62, () -> history(redo, undo));
        button(tr("reset"), 147, 133 + sizeRow, 66,
            () -> change(new Draft(FoldingMagazineAdjustment.DEFAULT, Vec3.ZERO, draft.dimensions), true));
        moveMode = button(tr("move_mode"), 13, 154 + sizeRow, 97, () -> selectMode(false));
        rotateMode = button(tr("rotate_mode"), 116, 154 + sizeRow, 97, () -> selectMode(true));
        button(tr("cancel"), 13, 200 + sizeRow, 97, this::onClose);
        apply = button(tr("apply"), 116, 200 + sizeRow, 97, this::apply);
        refresh();
    }

    private Button button(Component text, int x, int y, int w, Runnable action) {
        return addRenderableWidget(new Button(left + x, top + y, w, 18, text, b -> action.run(), supplier -> supplier.get()) {
            @Override protected void renderWidget(GuiGraphics graphics, int mx, int my, float time) {
                boolean selected = this == apply || this == (rotationMode ? rotateMode : moveMode);
                for (int i = 0; i < 3; i++) {
                    if (this == mirrors[i]) selected = draft.pose.mirrored(AXES[i], facing);
                }
                StabilizerControllerScreen.renderBrassButton(graphics, this, selected);
            }
        });
    }

    private void selectMode(boolean rotation) {
        if (rotationMode == rotation) return;
        stopDrag();
        setFocused(null);
        view.clearRings();
        rotationMode = rotation;
    }

    private void resize(boolean fixed, int step) {
        var size = fixed ? draft.dimensions.resizeFixed(step) : draft.dimensions.resizeTotal(step);
        change(new Draft(draft.pose, draft.angles, size), true);
    }

    private void field(int index, int x, int y, int w, Component label, String help) {
        var box = new EditBox(font, left + x, top + y, w, 18,
            index == SCALE ? label : label.copy().append(" " + "XYZ".charAt(index % 3)));
        ArmorEditorTheme.field(box);
        box.setMaxLength(7);
        box.setFilter(s -> s.matches("[+-]?[0-9]{0,3}(\\.[0-9]{0,2})?"));
        box.setResponder(s -> typed(index, s));
        box.setTooltip(Tooltip.create(tr(help)));
        fields[index] = addRenderableWidget(box);
    }

    private int units(int index) {
        if (index == SCALE) return draft.pose.scaleUnits();
        if (index < 3) return draft.pose.offsetAlong(axis(index), facing);
        return (int) Math.round(draft.angles.dot(axis(index - 3)) * 10);
    }

    private String formatted(int index) {
        int n = units(index);
        return (index == SCALE ? BigDecimal.valueOf(n * 5L, 2) : BigDecimal.valueOf(n, 1))
            .stripTrailingZeros().toPlainString();
    }

    private void typed(int index, String text) {
        if (syncing) return;
        // EditBox can notify its responder on cursor movement before Screen changes focus.
        if (invalid >= 0 && invalid != index) {
            syncing = true;
            fields[invalid].setValue(formatted(invalid));
            fields[invalid].setTextColor(LIGHT);
            syncing = false;
            editing = -1;
        }
        try {
            int value = new BigDecimal(text).multiply(BigDecimal.valueOf(index == SCALE ? FoldingMagazineAdjustment.NORMAL_SCALE : 10)).intValueExact();
            if (index == SCALE ? value < FoldingMagazineAdjustment.MIN_SCALE || value > FoldingMagazineAdjustment.MAX_SCALE
                    : Math.abs(value) > (index < 3 ? 160 : 3600)) throw new ArithmeticException();
            invalid = -1;
            fields[index].setTextColor(LIGHT);
            if (value != units(index)) {
                if (editing != index) remember();
                editing = index;
                draft = setValue(index, value);
            }
        } catch (NumberFormatException | ArithmeticException ignored) {
            invalid = index;
            fields[index].setTextColor(0xffff8275);
        }
        apply.active = invalid == -1;
    }

    private Draft setValue(int index, int value) {
        if (index == SCALE) return new Draft(draft.pose.withScale(value), draft.angles, draft.dimensions);
        if (index < 3) return new Draft(draft.pose.translate(axis(index), facing, value - units(index)), draft.angles, draft.dimensions);
        Vec3 axis = axis(index - 3);
        Vec3 angles = draft.angles.add(axis.scale(value / 10.0 - draft.angles.dot(axis)));
        return new Draft(draft.pose.withGridAngles(facing, angles), angles, draft.dimensions);
    }

    private void nudge(int index, int sign) {
        int step = index == SCALE ? 1 : index < 3 ? (ctrl() ? 1 : 10) : (ctrl() ? 10 : 50);
        int value = units(index) + sign * step;
        if (index >= 3 && index < SCALE && Math.abs(value) > 3600) value %= 3600;
        change(setValue(index, value), true);
    }

    private void remember() {
        if (undo.size() == 64) undo.removeFirst();
        undo.addLast(draft);
        redo.clear();
        undoButton.active = true;
        redoButton.active = false;
    }

    private void history(ArrayDeque<Draft> from, ArrayDeque<Draft> to) {
        if (from.isEmpty()) return;
        to.addLast(draft);
        change(from.removeLast(), false);
    }

    private void change(Draft next, boolean checkpoint) {
        if (checkpoint && !draft.equals(next)) remember();
        draft = next;
        refresh();
    }

    private void refresh() {
        editing = invalid = -1;
        syncing = true;
        for (int i = 0; i < fields.length; i++) {
            fields[i].setValue(formatted(i));
            fields[i].setTextColor(LIGHT);
        }
        syncing = false;
        for (int i = 0; i < 3; i++) {
            boolean active = draft.pose.mirrored(AXES[i], facing);
            mirrors[i].setMessage(tr(active ? "on" : "off"));
        }
        undoButton.active = !undo.isEmpty();
        redoButton.active = !redo.isEmpty();
        apply.active = true;
    }

    private int panelHeight() { return collapsed ? HEADER : HEIGHT + sizeRow; }

    private static boolean ctrl() {
        long window = Minecraft.getInstance().getWindow().getWindow();
        return com.mojang.blaze3d.platform.InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_CONTROL)
            || com.mojang.blaze3d.platform.InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_CONTROL);
    }

    private boolean inPanel(double x, double y) {
        return x >= left && x < left + WIDTH && y >= top && y < top + panelHeight();
    }

    @Override
    public void render(GuiGraphics graphics, int mx, int my, float partial) {
        if (cameraMouse.active()) {
            super.render(graphics, -1, -1, partial);
            clearTooltipForNextRenderPass();
        } else super.render(graphics, mx, my, partial);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float partial) {
        if (!collapsed) {
            boolean hover = !cameraMouse.active() && !inPanel(mx, my);
            int selected = handle;
            if (!rotationMode && handle < 0 && hover) selected = view.pick(mx, my, offset());
            view.draw(g, offset(), selected, rotationMode, hover ? mx : -1000, hover ? my : -1000);
        }
        int x = left, y = top;
        ArmorEditorTheme.panel(g, x, y, x + WIDTH, y + panelHeight());
        g.drawString(font, title, x + 13, y + 13, LIGHT, false);
        if (collapsed) return;
        label(g, "offset", x + 61, y + 34);
        label(g, "angle", x + 126, y + 34);
        label(g, "mirror", x + 187, y + 34);
        for (int i = 0; i < 3; i++) {
            int line = y + 47 + 21 * i;
            g.fill(x + 12, line + 2, x + 14, line + 16, LABELS[i]);
            g.drawString(font, "XYZ".substring(i, i + 1), x + 19, line + 5, LABELS[i], false);
        }
        g.drawString(font, tr("scale"), x + 13, y + 116, ArmorEditorTheme.LABEL, false);
        if (!row.isEmpty()) {
            g.drawString(font, tr("width"), x + 13, y + 137, ArmorEditorTheme.LABEL, false);
            g.drawString(font, tr("fixed"), x + 115, y + 137, ArmorEditorTheme.LABEL, false);
            String fixed = BigDecimal.valueOf(draft.dimensions.fixedTenths(), 1).stripTrailingZeros().toPlainString();
            g.drawString(font, "" + draft.dimensions.width(), x + 79 - font.width("" + draft.dimensions.width()) / 2,
                y + 137, ArmorEditorTheme.LABEL, false);
            g.drawString(font, fixed, x + 184 - font.width(fixed) / 2, y + 137, ArmorEditorTheme.LABEL, false);
        }
        var hint = invalid >= 0 ? tr(invalid == SCALE ? "bad_scale" : invalid < 3 ? "bad_offset" : "bad_angle")
                : tr(rotationMode ? "rings" : "handles");
        g.drawString(font, hint, x + 13, y + 176 + sizeRow, invalid >= 0 ? 0xff922f20 : ArmorEditorTheme.LABEL, false);
        g.drawString(font, tr("steps"), x + 13, y + 187 + sizeRow, MUTED, false);
        var navigation = tr("navigation", view.controls.speedPercent());
        var lines = font.split(navigation, WIDTH - 24);
        int helpHeight = 14 + lines.size() * 11;
        int helpY = y + panelHeight() + 5;
        if (helpY + helpHeight > height - 4) helpY = y - helpHeight - 5;
        if (helpY >= 4) {
            ArmorEditorTheme.inset(g, x, helpY, x + WIDTH, helpY + helpHeight);
            for (int i = 0; i < lines.size(); i++)
                g.drawString(font, lines.get(i), x + 12, helpY + 8 + i * 11, ArmorEditorTheme.LABEL, false);
        }
    }

    private void label(GuiGraphics g, String key, int x, int y) {
        var text = tr(key);
        g.drawString(font, text, x - font.width(text) / 2, y, ArmorEditorTheme.LABEL, false);
    }

    @Override
    public void setFocused(GuiEventListener next) {
        if (next instanceof EditBox && view != null) view.controls.clear();
        if (next != getFocused() && getFocused() instanceof EditBox && !collapsed) {
            editing = -1;
            // Leaving an incomplete number restores the last valid draft, including on Tab.
            if (invalid >= 0) refresh();
        }
        super.setFocused(next);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (dragButton != -1 || draggingPanel) return true;
        if (inPanel(x, y)) {
            var previous = getFocused();
            if (super.mouseClicked(x, y, button)) {
                if (!collapsed && getFocused() instanceof EditBox box && previous != box) {
                    editing = -1;
                    box.moveCursorToEnd(false);
                    box.setHighlightPos(0);
                }
                return true;
            }
            if (button == 0 && y < top + HEADER) {
                draggingPanel = true;
                startX = x - left;
                startY = y - top;
            }
            setFocused(null);
            return true;
        }
        setFocused(null);
        if (button < 0 || button > 2) return true;
        dragButton = button;
        startX = x;
        startY = y;
        if (rotationMode() && button == 0) ringDrag = view.beginRotation(x, y, ctrl());
        handle = ringDrag != null ? ringDrag.axis() : collapsed || rotationMode || button == 2 ? -1 : view.pick(x, y, offset());
        if (handle >= 0) {
            if (ringDrag == null && handle < 3 && button == 0) {
                startParameter = view.coordinate(x, y, offset(), handle);
                if (!Double.isFinite(startParameter)) { stopDrag(); return true; }
            }
            dragStart = draft;
        } else if (button == 1) {
            cameraMouse.grab(button, x, y);
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (dragButton != -1 && dragButton != button) return true;
        if (draggingPanel) {
            int nx = Math.clamp((int) (x - startX), 0, Math.max(0, width - WIDTH));
            int ny = Math.clamp((int) (y - startY), 0, Math.max(0, height - panelHeight()));
            for (var child : children()) if (child instanceof AbstractWidget widget) {
                widget.setPosition(widget.getX() + nx - left, widget.getY() + ny - top);
            }
            left = nx;
            top = ny;
        } else if (cameraMouse.owns(button)) {
            view.controls.look(dx, dy);
        } else if (dragStart == null && dragButton == 0) {
            view.controls.pan(-dx, -dy);
        } else if (dragButton == 2) {
            view.orbit(dx, dy);
        } else if (dragStart != null) {
            double vx = x - startX, vy = y - startY;
            FoldingMagazineAdjustment pose = dragStart.pose;
            Vec3 angles = dragStart.angles;
            if (ringDrag != null) {
                int angle = (int) Math.round(ringDrag.update(x, y, ctrl()) * 10);
                pose = pose.rotateAroundFace(AXES[handle], facing, -angle);
                angles = angle == 0 ? dragStart.angles : pose.gridAngles(facing);
            } else if (handle == 3) {
                pose = pose.withScale(pose.scaleUnits() + (int) Math.round((vx - vy) / 5));
            } else if (button == 1) {
                int angle = MountEditorMotion.angle(vx - vy, ctrl());
                pose = pose.rotateAroundFace(AXES[handle], facing, -angle);
                angles = pose.gridAngles(facing);
            } else {
                double amount = view.coordinate(x, y, dragStart.pose.offset(facing), handle) - startParameter;
                if (!Double.isFinite(amount)) return true;
                int tenths = MountEditorMotion.offset(amount, ctrl());
                pose = pose.translate(axis(handle), facing, tenths);
            }
            if (draft == dragStart && !pose.equals(dragStart.pose)) remember();
            if (!draft.pose.equals(pose)) change(new Draft(pose, angles, dragStart.dimensions), false);
        } else return super.mouseDragged(x, y, button, dx, dy);
        return true;
    }

    private void stopDrag() {
        cameraMouse.release();
        draggingPanel = false;
        dragButton = -1;
        handle = -1;
        dragStart = null;
        ringDrag = null;
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (dragButton != -1 && button != dragButton) return true;
        stopDrag();
        return super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (vertical == 0) return false;
        if (dragStart != null) return true;
        if (cameraMouse.active()) view.controls.adjustSpeed(vertical);
        else if (!inPanel(x, y)) view.zoom(vertical);
        else if (!collapsed) {
            for (int i = 0; i < fields.length; i++) {
                if (fields[i].isMouseOver(x, y)) nudge(i, vertical > 0 ? 1 : -1);
            }
        }
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (!collapsed && (key == GLFW.GLFW_KEY_V || key == GLFW.GLFW_KEY_R)
                && (modifiers & (GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_ALT | GLFW.GLFW_MOD_SUPER)) == 0) {
            selectMode(key == GLFW.GLFW_KEY_R);
            return true;
        }
        if (!(getFocused() instanceof EditBox) && view.controls.key(key, scan, true)) return true;
        if (!collapsed && hasControlDown() && (key == GLFW.GLFW_KEY_Z || key == GLFW.GLFW_KEY_Y)) {
            if (key == GLFW.GLFW_KEY_Y || hasShiftDown()) history(redo, undo);
            else history(undo, redo);
            return true;
        }
        if (getFocused() instanceof EditBox && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)) {
            if (invalid == -1) { setFocused(null); refresh(); }
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override
    public boolean keyReleased(int key, int scan, int modifiers) {
        return view.controls.key(key, scan, false) || super.keyReleased(key, scan, modifiers);
    }
}

package com.hooya.stabilizedturret.content.bearing.custom.client;

import com.hooya.stabilizedturret.client.StabilizerControllerScreen;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingEntity;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingMenu;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.Drive;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.Mode;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;

import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.HandleMode;
import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.EditHistory;
import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.PIXELS_PER_BLOCK;
import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.component;
import static com.hooya.stabilizedturret.content.bearing.custom.client.BearingEditControls.withComponent;
import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingMenu.TEXT;

public final class CustomBearingScreen extends AbstractContainerScreen<CustomBearingMenu> {
    private static final int PANEL_HEIGHT = 224;
    private static final int PANEL_PADDING = 9;
    private static final int CONTROLS_WIDTH = 166;
    private static final int HALF_BUTTON_WIDTH = (CONTROLS_WIDTH - 4) / 2;
    private static final int BUTTON_COLUMN_STEP = HALF_BUTTON_WIDTH + 4;
    private static final int FIELD_WIDTH = 52;
    private static final int FIELD_COLUMN_STEP = FIELD_WIDTH + 5;
    private static final int FIELD_LABEL_Y = 102;
    private static final int FIELD_Y = 113;
    private static final int DRIVE_FIELD_Y = 134;
    private static final int RETURN_ANGLE_Y = 153;
    private static final int FOOTER_BUTTON_Y = 196;
    private static final int WORLD_HINT_X = 9;
    private static final int WORLD_HINT_LINE_STEP = 12;
    private static final int LABEL_COLOR = 0xFF3D382F;
    private static final String[] AXIS_ANGLE_KEYS = {"yaw", "tilt", "twist"};
    private static final String[] DRIVE_KEYS = {"negative_limit", "positive_limit", "speed"};

    private final BearingWorldEditor world = new BearingWorldEditor();
    private final EditHistory history = new EditHistory();
    private final EditBox[] offset = new EditBox[3];
    private final EditBox[] pivot = new EditBox[3];
    private final EditBox[] rotation = new EditBox[3];
    private final EditBox[] axisAngles = new EditBox[3];
    private final EditBox[] drive = new EditBox[3];
    private final Button[] handles = new Button[HandleMode.values().length];
    private CustomBearingSettings draft = CustomBearingSettings.DEFAULT;
    @Nullable private CustomBearingSettings fieldEditStart;
    @Nullable private CustomBearingSettings submittedDraft;
    private Button transformTab;
    private Button driveTab;
    private Button selectMode;
    private Button showBody;
    private Button wingBearingMode;
    private Button followAxis;
    private Button assembly;
    private Button apply;
    private EditBox angle;
    private int controlsX;
    private int revision = Integer.MIN_VALUE;
    private boolean assembled;
    private boolean editingDrive;
    private HandleMode handleMode = HandleMode.OFFSET;
    private boolean filling;

    public CustomBearingScreen(CustomBearingMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
    }

    @Override
    protected void init() {
        finishFieldEdit();
        finishDrag();
        imageWidth = CONTROLS_WIDTH + PANEL_PADDING * 2;
        imageHeight = PANEL_HEIGHT;
        super.init();
        leftPos = width - imageWidth - 8;
        controlsX = leftPos + PANEL_PADDING;

        transformTab = addRenderableWidget(button(controlsX, 32, HALF_BUTTON_WIDTH, "transform_tab",
                ignored -> showTab(false)));
        driveTab = addRenderableWidget(button(controlsX + BUTTON_COLUMN_STEP, 32, HALF_BUTTON_WIDTH, "drive_tab",
                ignored -> showTab(true)));

        selectMode = addRenderableWidget(button(controlsX, 56, CONTROLS_WIDTH, "dynamic", ignored -> {
            Mode mode = draft.mode() == Mode.DYNAMIC ? Mode.PHYSICAL : Mode.DYNAMIC;
            edit(draft.withMode(mode));
        }));
        showBody = addRenderableWidget(button(controlsX, 78, CONTROLS_WIDTH, "shown", ignored ->
                edit(draft.withHidden(!draft.hidden()))));
        wingBearingMode = addRenderableWidget(button(controlsX, 100, CONTROLS_WIDTH, "wing_bearing_off", ignored -> {
            var previous = draft.drive();
            edit(draft.withDrive(new Drive(previous.negativeLimit(), previous.positiveLimit(), previous.rpm(),
                    !previous.wingBearingMode())));
            fillFields();
        }));
        followAxis = addRenderableWidget(button(controlsX, 136, CONTROLS_WIDTH, "axis_independent", ignored ->
                edit(draft.withRotateAxisWithStructure(!draft.rotateAxisWithStructure()))));

        for (var mode : HandleMode.values()) {
            int i = mode.ordinal();
            handles[i] = addRenderableWidget(button(controlsX + i % 2 * BUTTON_COLUMN_STEP, 56 + i / 2 * 22,
                    HALF_BUTTON_WIDTH, mode.label,
                    ignored -> selectHandle(mode)));
        }

        for (int axis = 0; axis < 3; axis++) {
            int x = controlsX + axis * FIELD_COLUMN_STEP;
            int component = axis;
            String coordinate = String.valueOf("XYZ".charAt(axis));
            offset[axis] = numberField(x, FIELD_Y, tr("offset").copy().append(" " + coordinate), () -> assembled,
                    pixels -> draft = draft.withPosition(withComponent(draft.offset(), component, pixels / PIXELS_PER_BLOCK),
                            draft.pivotOffset()));
            pivot[axis] = numberField(x, FIELD_Y, tr("pivot").copy().append(" " + coordinate), () -> assembled,
                    pixels -> draft = draft.withPosition(draft.offset(), withComponent(draft.pivotOffset(), component,
                            pixels / PIXELS_PER_BLOCK - component(draft.offset(), component))));
            rotation[axis] = numberField(x, FIELD_Y, tr("rotation").copy().append(" " + coordinate), () -> assembled,
                    value -> changeRestAngle(component, value));
            axisAngles[axis] = numberField(x, FIELD_Y, tr(AXIS_ANGLE_KEYS[axis]), () -> assembled,
                    value -> changeAxisAngle(component, value));
            drive[axis] = numberField(x, DRIVE_FIELD_Y, tr(DRIVE_KEYS[axis]), () -> menu.bearing() != null,
                    value -> changeDrive(component, value));
        }
        angle = numberField(controlsX + 2 * FIELD_COLUMN_STEP, RETURN_ANGLE_Y, tr("angle"), () -> menu.bearing() != null,
                value -> draft = draft.withAngle(value));

        apply = addRenderableWidget(button(controlsX, FOOTER_BUTTON_Y, HALF_BUTTON_WIDTH, "apply",
                ignored -> send(CustomBearingMenu.Action.APPLY)));
        assembly = addRenderableWidget(button(controlsX + BUTTON_COLUMN_STEP, FOOTER_BUTTON_Y, HALF_BUTTON_WIDTH,
                "assemble", ignored -> send(assembled ? CustomBearingMenu.Action.DISASSEMBLE : CustomBearingMenu.Action.ASSEMBLE)));
        refresh();
        fillFields();
        syncWidgets();
    }

    private Button button(int x, int y, int width, String key, Button.OnPress action) {
        return StabilizerControllerScreen.createBrassButton(tr(key), action, x, topPos + y, width, 19, key.equals("apply"));
    }

    private EditBox numberField(int x, int y, Component label, BooleanSupplier editable, DoubleConsumer changed) {
        var field = new EditBox(font, x, topPos + y, FIELD_WIDTH, 16, label);
        field.setTextShadow(false);
        field.setTextColor(0xFFF4EACF);
        field.setTextColorUneditable(0xFF9D9585);
        field.setMaxLength(11);
        field.setFilter(text -> text.matches("[+-]?[0-9]*(\\.[0-9]*)?"));
        field.setResponder(text -> {
            if (filling || !editable.getAsBoolean()) return;
            CustomBearingSettings before = draft;
            try { changed.accept(Double.parseDouble(text)); }
            catch (NumberFormatException incomplete) { /* An unfinished sign or decimal point is still editable. */ }
            if (fieldEditStart == null && !before.equals(draft)) fieldEditStart = before;
        });
        return addRenderableWidget(field);
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        refresh();
        world.tick(!(getFocused() instanceof EditBox field && field.isFocused()));
    }

    private void refresh() {
        CustomBearingEntity bearing = menu.bearing();
        if (bearing != null && (bearing.revision() != revision || assembled != bearing.assembled())) {
            boolean applied = assembled == bearing.assembled() && bearing.settings().equals(submittedDraft);
            submittedDraft = null;
            if (!applied) {
                fieldEditStart = null;
                world.endDrag();
                history.clear();
                setFocused(null);
                draft = bearing.settings();
            }
            assembled = bearing.assembled();
            revision = bearing.revision();
            if (!applied) fillFields();
            syncWidgets();
        }
        if (bearing != null) world.start(bearing);
    }

    private void showTab(boolean showDrive) {
        finishDrag();
        editingDrive = showDrive;
        setFocused(null);
        fillFields();
        syncWidgets();
    }

    private void selectHandle(HandleMode mode) {
        if (handleMode == mode) return;
        finishDrag();
        setFocused(null);
        handleMode = mode;
        fillFields();
        syncWidgets();
    }

    private void syncWidgets() {
        var bearing = menu.bearing();
        boolean fireControl = bearing != null && bearing.isFireControlBound();
        transformTab.active = editingDrive;
        driveTab.active = !editingDrive;
        selectMode.visible = editingDrive;
        selectMode.active = bearing != null && !assembled && !fireControl;
        selectMode.setTooltip(fireControl ? net.minecraft.client.gui.components.Tooltip.create(tr("fire_control_bound")) : null);
        showBody.visible = editingDrive;
        showBody.active = bearing != null;
        wingBearingMode.visible = editingDrive;
        wingBearingMode.active = bearing != null && !fireControl;
        wingBearingMode.setMessage(tr(draft.drive().wingBearingMode() ? "wing_bearing_on" : "wing_bearing_off"));
        followAxis.visible = !editingDrive && assembled;
        followAxis.active = assembled;
        followAxis.setMessage(tr(draft.rotateAxisWithStructure() ? "axis_follow" : "axis_independent"));
        apply.active = bearing != null;
        assembly.active = bearing != null;
        selectMode.setMessage(tr(draft.mode() == Mode.DYNAMIC ? "dynamic" : "physical"));
        showBody.setMessage(tr(draft.hidden() ? "hidden" : "shown"));
        assembly.setMessage(tr(assembled ? "disassemble" : "assemble"));
        for (var mode : HandleMode.values()) {
            var button = handles[mode.ordinal()];
            button.visible = !editingDrive;
            button.active = assembled && mode != handleMode;
        }
        showFields(offset, !editingDrive && handleMode == HandleMode.OFFSET, assembled);
        showFields(pivot, !editingDrive && handleMode == HandleMode.PIVOT, assembled);
        showFields(rotation, !editingDrive && handleMode == HandleMode.ROTATION, assembled);
        showFields(axisAngles, !editingDrive && handleMode == HandleMode.AXIS_DIRECTION, assembled);
        boolean showDriveSettings = editingDrive && draft.drive().wingBearingMode();
        boolean driveEditable = showDriveSettings && bearing != null && !fireControl;
        showFields(drive, showDriveSettings, driveEditable);
        angle.setVisible(showDriveSettings);
        angle.setEditable(driveEditable);
        angle.active = driveEditable;
    }

    private static void showFields(EditBox[] fields, boolean visible, boolean editable) {
        for (var field : fields) {
            field.setVisible(visible);
            field.setEditable(editable);
            field.active = editable;
        }
    }

    private void changeRestAngle(int axis, double value) {
        var previous = draft;
        draft = draft.withRestAngles(withComponent(draft.restAngles(), axis, value));
        var bearing = menu.bearing();
        if (bearing != null && draft.rotateAxisWithStructure()) {
            var facing = bearing.facing();
            var delta = draft.restRotation().mul(previous.restRotation().conjugate());
            draft = draft.withAxisRotation(facing, previous.axisRotation(facing).premul(delta));
        }
    }

    private void changeAxisAngle(int axis, double value) {
        draft = draft.withAxisAngles(axis == 0 ? value : draft.yaw(), axis == 1 ? value : draft.tilt(),
                axis == 2 ? value : draft.axisTwist());
    }

    private void changeDrive(int field, double value) {
        var previous = draft.drive();
        draft = draft.withDrive(new Drive(field == 0 ? -Math.abs(value) : previous.negativeLimit(),
                field == 1 ? value : previous.positiveLimit(), field == 2 ? value : previous.rpm(),
                previous.wingBearingMode()));
        filling = true;
        angle.setValue(format(draft.angle()));
        filling = false;
    }

    private void fillFields() {
        filling = true;
        for (int i = 0; i < 3; i++) offset[i].setValue(format(component(draft.offset(), i) * PIXELS_PER_BLOCK));
        Vec3 pivotPosition = draft.pivotOffset().add(draft.offset());
        for (int i = 0; i < 3; i++) pivot[i].setValue(format(component(pivotPosition, i) * PIXELS_PER_BLOCK));
        for (int i = 0; i < 3; i++) rotation[i].setValue(format(component(draft.restAngles(), i)));
        axisAngles[0].setValue(format(draft.yaw()));
        axisAngles[1].setValue(format(draft.tilt()));
        axisAngles[2].setValue(format(draft.axisTwist()));
        drive[0].setValue(format(Math.abs(draft.drive().negativeLimit())));
        drive[1].setValue(format(draft.drive().positiveLimit()));
        drive[2].setValue(format(draft.drive().rpm()));
        angle.setValue(format(draft.angle()));
        filling = false;
    }

    private void send(CustomBearingMenu.Action action) {
        var bearing = menu.bearing();
        if (bearing != null) {
            finishFieldEdit();
            finishDrag();
            fillFields();
            if (action == CustomBearingMenu.Action.APPLY && assembled) {
                var expected = draft.withMode(bearing.settings().mode());
                if (!expected.equals(bearing.settings())) submittedDraft = expected;
            }
            menu.submit(action, draft, revision);
        }
    }

    private void edit(CustomBearingSettings next) {
        finishFieldEdit();
        finishDrag();
        history.record(draft, next);
        draft = next;
        syncWidgets();
    }

    @Override
    public void setFocused(@Nullable GuiEventListener focused) {
        if (focused != getFocused()) finishFieldEdit();
        super.setFocused(focused);
    }

    private void finishFieldEdit() {
        if (fieldEditStart == null) return;
        history.record(fieldEditStart, draft);
        fieldEditStart = null;
    }

    private boolean finishDrag() {
        var before = world.endDrag();
        if (before == null) return false;
        history.record(before, draft);
        return true;
    }

    private void undo() {
        finishFieldEdit();
        finishDrag();
        draft = history.undo(draft);
        fillFields();
        syncWidgets();
    }

    @Override
    public boolean isPauseScreen() { return false; }

    Entity editorCamera() { return world.camera(); }

    boolean isBearingHidden() { return draft.hidden(); }

    @Nullable
    CustomBearingSettings preview() {
        var bearing = menu.bearing();
        return bearing != null && bearing.assembled() && !draft.hasSameTransform(bearing.settings()) ? draft : null;
    }

    void captureWorld(RenderLevelStageEvent event) { world.capture(event, menu.bearing(), width, height); }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float tick) {
        renderBg(graphics, tick, mouseX, mouseY);
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float tick, int mouseX, int mouseY) {
        var bearing = menu.bearing();
        world.draw(graphics, bearing, draft, editingDrive ? null : handleMode);
        StabilizerControllerScreen.renderBrassFrame(graphics, leftPos, topPos,
                leftPos + imageWidth, topPos + imageHeight);
        Button selectedTab = editingDrive ? driveTab : transformTab;
        int tabBottom = selectedTab.getY() + selectedTab.getHeight();
        graphics.fill(selectedTab.getX(), tabBottom + 1, selectedTab.getX() + selectedTab.getWidth(),
                tabBottom + 2, 0xFF947436);
        int footerRuleY = topPos + FOOTER_BUTTON_Y - 5;
        graphics.fill(controlsX, footerRuleY, controlsX + CONTROLS_WIDTH, footerRuleY + 1, 0xFFBBA579);
        renderWorldHints(graphics, menu.feedback(bearing != null && !draft.equals(bearing.settings())));
    }

    private void renderWorldHints(GuiGraphics graphics, @Nullable Component feedback) {
        int hintWidth = leftPos - WORLD_HINT_X - 7;
        if (hintWidth <= 0) return;

        var lines = new ArrayList<FormattedCharSequence>();
        if (assembled && !editingDrive) lines.addAll(font.split(tr("world_shortcuts"), hintWidth));
        lines.addAll(font.split(tr("world_help"), hintWidth));
        lines.addAll(font.split(tr("world_navigation"), hintWidth));
        int y = height - 7 - WORLD_HINT_LINE_STEP * lines.size();
        for (var line : lines) {
            graphics.drawString(font, line, WORLD_HINT_X, y, 0xFFE1E8E9, true);
            y += WORLD_HINT_LINE_STEP;
        }
        if (feedback != null) graphics.drawWordWrap(font, feedback, WORLD_HINT_X, 11, hintWidth, 0xFFE1D4A9);
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, title, (imageWidth - font.width(title)) / 2, 12, 0xFFFFFFFF, false);
        int x = PANEL_PADDING;
        if (editingDrive) {
            if (draft.drive().wingBearingMode()) {
                drawFieldLabels(graphics, x, DRIVE_FIELD_Y - 11, DRIVE_KEYS);
                graphics.drawString(font, tr("angle"), x, RETURN_ANGLE_Y + 4, LABEL_COLOR, false);
                var bearing = menu.bearing();
                if (bearing != null) {
                    var side = CustomBearingSettings.positiveRedstoneSide(bearing.facing());
                    var positive = tr("redstone_side." + side.getName());
                    var negative = tr("redstone_side." + side.getOpposite().getName());
                    graphics.drawWordWrap(font, Component.translatable(TEXT + "redstone_hint", positive, negative),
                            x, 172, CONTROLS_WIDTH, LABEL_COLOR);
                }
            }
        } else {
            switch (handleMode) {
                case OFFSET -> graphics.drawString(font, tr("offset"), x, FIELD_LABEL_Y, LABEL_COLOR, false);
                case PIVOT -> graphics.drawString(font, tr("pivot"), x, FIELD_LABEL_Y, LABEL_COLOR, false);
                case ROTATION -> graphics.drawString(font, tr("rotation"), x, FIELD_LABEL_Y, LABEL_COLOR, false);
                case AXIS_DIRECTION -> drawFieldLabels(graphics, x, FIELD_LABEL_Y, AXIS_ANGLE_KEYS);
            }
            if (assembled) graphics.drawWordWrap(font, tr(handleMode.translation ? "move_steps" : "rotation_steps"),
                    x, 164, CONTROLS_WIDTH, LABEL_COLOR);
        }
    }

    private void drawFieldLabels(GuiGraphics graphics, int x, int y, String[] keys) {
        for (int i = 0; i < keys.length; i++) {
            graphics.drawString(font, tr(keys[i]), x + FIELD_COLUMN_STEP * i, y, LABEL_COLOR, false);
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (!insidePanel(x, y)) {
            setFocused(null);
            return world.mousePressed(x, y, button, menu.bearing(), draft, editingDrive ? null : handleMode, hasShiftDown());
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (world.mouseDragged(x, y, button, dx, dy, hasShiftDown(), value -> {
            if (!draft.equals(value)) {
                draft = value;
                fillFields();
            }
        })) return true;
        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && finishDrag()) return true;
        return world.mouseReleased(button) || super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        return (!insidePanel(x, y) && world.mouseScrolled(vertical)) || super.mouseScrolled(x, y, horizontal, vertical);
    }

    private boolean insidePanel(double x, double y) {
        return x >= leftPos && x < leftPos + imageWidth && y >= topPos && y < topPos + imageHeight;
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (assembled && key == GLFW.GLFW_KEY_Z && (modifiers & GLFW.GLFW_MOD_CONTROL) != 0
                && (modifiers & (GLFW.GLFW_MOD_SHIFT | GLFW.GLFW_MOD_ALT)) == 0) {
            undo();
            return true;
        }
        if (assembled && !editingDrive && (key == GLFW.GLFW_KEY_R || key == GLFW.GLFW_KEY_V)
                && (modifiers & (GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_ALT | GLFW.GLFW_MOD_SUPER)) == 0) {
            selectHandle(handleMode.forOperation(key == GLFW.GLFW_KEY_V));
            return true;
        }
        if (!(getFocused() instanceof EditBox field && field.isFocused())) {
            if (key == GLFW.GLFW_KEY_F) {
                world.focus(menu.bearing());
                return true;
            }
            if (world.key(key, scanCode, true)) return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int key, int scanCode, int modifiers) {
        return world.key(key, scanCode, false) || super.keyReleased(key, scanCode, modifiers);
    }

    @Override
    public void removed() {
        world.close();
        super.removed();
    }

    private static Component tr(String key) { return Component.translatable(TEXT + key); }
    private static String format(double value) { return String.format(Locale.ROOT, "%.3f", value); }
}

package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.content.controller.DriveByWireCompat;
import com.hooya.stabilizedturret.content.controller.RemoteControllerCompat.Type;
import com.hooya.stabilizedturret.content.loader.CannonAutoLoader;
import com.hooya.stabilizedturret.content.loader.MzShortcut;
import com.hooya.stabilizedturret.network.MzSettingsPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

public final class MzSettingsScreen extends Screen {
    private final MzSettingsPayload initial;
    private final List<MzShortcut> rows;
    private int left, top, page, perPage, panelWidth, panelHeight, column, keyX;
    private static final int LABEL = 0xFF3D382F;
    private int capture = -1;
    private Type device;
    private Component hint = text("hint");

    private MzSettingsScreen(MzSettingsPayload initial) {
        super(title(initial));
        this.initial = initial;
        rows = new ArrayList<>(initial.rows());
    }

    public static void open(MzSettingsPayload packet) {
        Minecraft.getInstance().setScreen(new MzSettingsScreen(packet));
    }

    private static Component title(MzSettingsPayload initial) {
        var level = Minecraft.getInstance().level;
        var block = level == null ? null : level.getBlockEntity(initial.pos());
        return block instanceof CannonAutoLoader
                ? Component.translatable("screen.create_fire_control.mz.loader_title", block.getBlockState().getBlock().getName())
                : text("title");
    }

    private static Component text(String key) {
        return Component.translatable("screen.create_fire_control.mz." + key);
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        perPage = Math.clamp((height - 116) / 21, 1, 11);
        page = Math.min(page, pages() - 1);
        panelWidth = Math.min(width - 12, 376);
        panelHeight = 104 + 21 * Math.min(perPage, Math.max(3, rows.size()));
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        column = (panelWidth - 40) / 4;
        keyX = left + panelWidth - 16 - column * 2;
        for (int i = page * perPage; i < visibleEnd(); i++) {
            int y = rowY(i);
            var row = rows.get(i);
            keyButton(i, Type.WIRELESS, row.keyboard(), keyX, y);
            keyButton(i, Type.ADVANCED, row.advanced(), keyX + column + 3, y);
        }
        int y = top + panelHeight - 32;
        Button reset = button(left + 13, y, 66, text("initialize"), b -> {
            PacketDistributor.sendToServer(new MzSettingsPayload(initial.pos(), false, false, true, List.of()));
        });
        reset.setTooltip(Tooltip.create(text("initialize_hint")));
        reset.active = !rows.isEmpty();
        if (pages() > 1) {
            button(left + 85, y, 20, Component.literal("<"), b -> changePage(-1)).active = page > 0;
            button(left + 139, y, 20, Component.literal(">"), b -> changePage(1)).active = page + 1 < pages();
        }
        int right = left + panelWidth - 13;
        button(right - 120, y, 58, CommonComponents.GUI_CANCEL, b -> onClose());
        addRenderableWidget(StabilizerControllerScreen.createBrassButton(CommonComponents.GUI_DONE, b -> {
            PacketDistributor.sendToServer(new MzSettingsPayload(initial.pos(), false, false, false, List.copyOf(rows)));
            onClose();
        }, right - 58, y, 58, 19, true));
    }

    private int rowY(int i) { return top + 49 + i % perPage * 21; }
    private int pages() { return Math.max(1, (rows.size() + perPage - 1) / perPage); }
    private int visibleEnd() { return Math.min((page + 1) * perPage, rows.size()); }

    private void changePage(int step) {
        page = Math.clamp(page + step, 0, pages() - 1);
        refresh();
    }

    private Button button(int x, int y, int w, Component label, Button.OnPress action) {
        return addRenderableWidget(StabilizerControllerScreen.createBrassButton(label, action, x, y, w, 19, false));
    }

    private void keyButton(int i, Type type, String key, int x, int y) {
        boolean waiting = i == capture && type == device;
        Component label = waiting ? Component.literal("…") : key.isEmpty() ? Component.literal("—")
                : ControllerKeyMappingCompat.displayKey(type, key);
        Button button = button(x, y, column, label, b -> {
            capture = i;
            device = type;
            hint = text("capture");
            rebuildWidgets();
        });
        if (type == Type.ADVANCED && !ModList.get().isLoaded("drivebywire")) button.active = false;
        if (!key.isEmpty()) button.setTooltip(Tooltip.create(type == Type.ADVANCED
                ? Component.translatable(DriveByWireCompat.displayTranslationKey(type, key)) : label));
    }

    private void refresh() {
        capture = -1;
        hint = text("hint");
        rebuildWidgets();
    }

    private boolean bind(String key) {
        if (key == null) {
            hint = Component.translatable("message.create_fire_control.advanced_key_not_bound");
            return true;
        }
        // Move duplicate inputs rather than letting one press select two different rounds.
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            String old = device == Type.WIRELESS ? row.keyboard() : row.advanced();
            if (i != capture && !key.equals(old)) continue;
            String value = i == capture ? key : "";
            rows.set(i, device == Type.WIRELESS ? new MzShortcut(row.ammo(), value, row.advanced())
                    : new MzShortcut(row.ammo(), row.keyboard(), value));
        }
        refresh();
        return true;
    }

    @Override public boolean keyPressed(int key, int scan, int mods) {
        if (capture < 0) return super.keyPressed(key, scan, mods);
        if (key == GLFW.GLFW_KEY_ESCAPE) { refresh(); return true; }
        if (key == GLFW.GLFW_KEY_DELETE || key == GLFW.GLFW_KEY_BACKSPACE) return bind("");
        return bind(ControllerKeyMappingCompat.signalForKeyboardKey(device, key, scan));
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (capture >= 0) return bind(ControllerKeyMappingCompat.signalForMouseButton(device, button));
        return super.mouseClicked(x, y, button);
    }

    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (capture >= 0) return bind(ControllerKeyMappingCompat.signalForMouseScroll(device, dy));
        if (pages() > 1 && dy != 0) {
            changePage(dy < 0 ? 1 : -1);
            return true;
        }
        return super.mouseScrolled(x, y, dx, dy);
    }

    @Override public void render(GuiGraphics g, int mx, int my, float partialTick) {
        super.render(g, mx, my, partialTick);
        centered(g, title, width / 2, top + 12, 0xFFFFFFFF);
        if (rows.isEmpty()) {
            centered(g, text("empty"), width / 2, top + 60, LABEL);
            String hintKey = ModList.get().isLoaded("cbcmodernwarfare") ? "empty_hint" : "missing_cbc_mw";
            centered(g, text(hintKey), width / 2, top + 79, 0xFF665538);
            return;
        }
        centered(g, text("type"), (left + 14 + keyX) / 2, top + 35, LABEL);
        header(g, "keyboard", initial.keyboard(), keyX);
        header(g, "advanced", initial.advanced(), keyX + column + 3);
        var be = minecraft.level == null ? null : minecraft.level.getBlockEntity(initial.pos());
        for (int i = page * perPage; i < visibleEnd(); i++) {
            int y = rowY(i);
            var ammo = rows.get(i).ammo();
            var stack = ammo.stack();
            int count = be instanceof CannonAutoLoader loader ? loader.count(ammo) : -1;
            int color = count == 0 ? 0xFF796B54 : LABEL;
            g.renderItem(stack, left + 16, y + 1);
            var name = text("ammo." + ammo.name());
            g.drawString(font, font.plainSubstrByWidth(name.getString(), keyX - left - 68),
                    left + 38, y + 5, color, false);
            if (count >= 0) {
                String amount = "×" + count;
                g.drawString(font, amount, keyX - 9 - font.width(amount), y + 5, color, false);
            }
            if (mx >= left + 16 && mx < left + 32 && my >= y && my < y + 19)
                setTooltipForNextRenderPass(stack.isEmpty() ? name : stack.getHoverName());
        }
        g.drawString(font, font.plainSubstrByWidth(hint.getString(), panelWidth - 28),
                left + 14, top + panelHeight - 47, LABEL, false);
        if (pages() > 1) centered(g, Component.literal((page + 1) + "/" + pages()),
                left + 122, top + panelHeight - 27, LABEL);
    }

    private void centered(GuiGraphics g, Component text, int x, int y, int color) {
        g.drawString(font, text, x - font.width(text) / 2, y, color, false);
    }

    private void header(GuiGraphics g, String key, boolean connected, int x) {
        centered(g, text(key), x + column / 2, top + 35, connected ? 0xFF306332 : LABEL);
    }

    @Override public void renderBackground(GuiGraphics g, int mx, int my, float partialTick) {
        g.fill(0, 0, width, height, 0x68000000);
        StabilizerControllerScreen.renderBrassFrame(g, left, top, left + panelWidth, top + panelHeight);
        for (int i = page * perPage; i < visibleEnd(); i += 2) {
            int y = rowY(i) - 1;
            g.fill(left + 12, y, left + panelWidth - 12, y + 21, 0x20604A20);
        }
    }
}

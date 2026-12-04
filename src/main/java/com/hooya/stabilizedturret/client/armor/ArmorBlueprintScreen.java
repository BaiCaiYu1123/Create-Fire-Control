package com.hooya.stabilizedturret.client.armor;

import com.hooya.stabilizedturret.client.StabilizerControllerScreen;
import com.hooya.stabilizedturret.content.armor.ArmorGroupGeometry;
import com.hooya.stabilizedturret.content.armor.ArmorGroupMenu;
import com.hooya.stabilizedturret.content.armor.EditableArmorMesh;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.client.PolyScreen;
import com.hooya.stabilizedturret.network.ArmorBlueprintImportPayload;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

final class ArmorBlueprintScreen extends Screen {
    private static final int GAP = 4;
    private static final int LIST_INSET = 2;
    private static final int ROW_HEIGHT = 22;
    private final Screen parent;
    private final AbstractContainerMenu menu;
    private final ArmorBlueprint draft;
    private final BlockPos anchor;
    private final Function<ArmorBlueprint,Runnable> prepareImport;
    private final ArmorBlueprintFiles files;
    private ArmorBlueprint.Kind exportKind;
    private List<Path> entries = List.of();
    private final Map<Path, Optional<ArmorBlueprint.Kind>> entryKinds = new HashMap<>();
    private Path selected;
    private ArmorBlueprint loaded;
    private ArmorBlueprintPreview preview;
    private BlockPos alignment;
    private int page;
    private int rows, rowHeight, left, top, right, bottom, split, listLeft, listRight, listTop;
    private int pagingY, previewBottom, statusY, nameY, footerY;
    private String name = "";
    private Button export, importButton;
    private Component status;
    private boolean failed, returning, rotating, scanned, awaitingImport;
    private double yaw = .65, pitch = -.45, zoom = 1;

    static Screen forShape(PolyScreen editor, PolyShape shape, Consumer<PolyShape> accept) {
        List<BlockPos> cells = List.of(BlockPos.ZERO);
        BlockPos anchor = BlockPos.ZERO;
        if (editor.getMenu() instanceof ArmorGroupMenu group) {
            cells = group.members().stream().map(member -> member.pos().subtract(group.origin())).toList();
            anchor = group.pos.subtract(group.origin());
        }
        var draft = new ArmorBlueprint.Shape(shape, cells);
        return new ArmorBlueprintScreen(editor, editor.getMenu(), draft, anchor, file -> {
            var imported = file.toShape(draft.bounds(), draft.cells());
            return () -> accept.accept(imported);
        });
    }

    static Screen forMesh(ArmorMeshScreen editor, EditableArmorMesh mesh, Consumer<EditableArmorMesh> accept) {
        return new ArmorBlueprintScreen(editor, editor.getMenu(), new ArmorBlueprint.Mesh(mesh), BlockPos.ZERO, file -> {
            var imported = file.toMesh();
            return () -> accept.accept(imported);
        });
    }

    private ArmorBlueprintScreen(Screen parent, AbstractContainerMenu menu, ArmorBlueprint draft, BlockPos anchor,
                                 Function<ArmorBlueprint,Runnable> prepareImport) {
        super(tr("title"));
        this.parent = parent;
        this.menu = menu;
        this.draft = draft;
        this.anchor = anchor;
        this.prepareImport = prepareImport;
        exportKind = draft.kind();
        files = new ArmorBlueprintFiles(Minecraft.getInstance().gameDirectory.toPath()
                .resolve("config").resolve("create_fire_control").resolve("armor_blueprints"));
    }

    static Component tr(String key, Object... args) {
        return Component.translatable("screen.create_fire_control.armor_blueprint." + key, args);
    }

    @Override protected void init() {
        int w = Math.min(440, width - 16), h = Math.min(308, height - 16);
        left = (width - w) / 2;
        top = (height - h) / 2;
        right = left + w;
        bottom = top + h;
        split = left + Math.min(158, w / 2);
        footerY = bottom - 28;
        nameY = footerY - 23;
        statusY = nameY - 23;
        previewBottom = statusY - 15;
        pagingY = previewBottom + 1;
        listLeft = left + 11;
        listRight = split - GAP;
        listTop = top + 34;
        int listHeight = previewBottom - listTop - 2*LIST_INSET;
        rowHeight = Math.clamp(listHeight, 1, ROW_HEIGHT);
        rows = Math.max(1, listHeight / rowHeight);
        rotating = false;
        if (!scanned) {
            scanned = true;
            refresh(null);
        } else {
            locateSelection();
            rebuild();
        }
    }

    private void rebuild() {
        clearWidgets();
        setFocused(null);
        int x = listLeft;
        int pageStart = page * rows;
        for (int i = pageStart; i < Math.min(entries.size(), pageStart + rows); i++) {
            Path path = entries.get(i);
            int y = listTop + LIST_INSET + (i - pageStart) * rowHeight;
            var kind = entryKinds.computeIfAbsent(path, this::readEntryKind);
            addRenderableWidget(new BlueprintEntry(path, kind, x + LIST_INSET, y, listRight - x - 2*LIST_INSET));
        }
        if (pages() > 1) {
            var previous = button(Component.literal("‹"), x, pagingY, 22, false, () -> changePage(-1));
            var next = button(Component.literal("›"), listRight-22, pagingY, 22, false, () -> changePage(1));
            previous.setHeight(14);
            next.setHeight(14);
            previous.active &= page > 0;
            next.active &= page + 1 < pages();
        }
        Component refresh = tr("refresh");
        int refreshWidth = Math.max(44, font.width(refresh) + 16);
        button(refresh, right - 11 - refreshWidth, top + 8, refreshWidth, false, () -> refresh(selected));

        int content = right - x - 11, column = (content - 3*GAP) / 4;
        int fieldRight = right - 11;
        if (draft.kind() == ArmorBlueprint.Kind.MULTI) {
            int typeWidth = Math.min(54, column);
            int typeX = fieldRight - 2*typeWidth - GAP;
            exportType("single", ArmorBlueprint.Kind.SINGLE, typeX, typeWidth);
            exportType("multi", ArmorBlueprint.Kind.MULTI, typeX + typeWidth + GAP, typeWidth);
            fieldRight = typeX - GAP;
        }
        int nameWidth = font.width(tr("name")) + 7;
        var field = new EditBox(font, x+nameWidth, nameY, fieldRight-x-nameWidth, 18, tr("name"));
        ArmorEditorTheme.field(field);
        field.setMaxLength(ArmorBlueprintFiles.MAX_NAME);
        field.setHint(tr("name_hint"));
        field.setValue(name);
        field.setEditable(canExport());
        addRenderableWidget(field);

        button(tr("folder"), x, footerY, column, false, this::openFolder);
        export = button(tr("export"), x+column+GAP, footerY, column, false, this::save);
        export.active = canExport() && !name.isBlank();
        field.setResponder(value -> {
            name = value;
            export.active = canExport() && !name.isBlank();
        });
        importButton = button(tr("import"), x+2*(column+GAP), footerY, column, true, this::load);
        importButton.active = canImport();
        button(tr("back"), x+3*(column+GAP), footerY, content-3*(column+GAP), false, this::onClose);
    }

    private void exportType(String label, ArmorBlueprint.Kind type, int x, int width) {
        var button = button(tr(label), x, nameY, width, exportKind == type, () -> {
            exportKind = type;
            if (status != null && failed) status = null;
            rebuild();
        });
        button.active = canExport();
        button.setTooltip(Tooltip.create(tr(type == ArmorBlueprint.Kind.SINGLE ? "export_single" : "export_multi")));
    }

    private Button button(Component message, int x, int y, int width, boolean accept, Runnable press) {
        var button = addRenderableWidget(StabilizerControllerScreen.createBrassButton(message, b -> press.run(), x,y,width,18,accept));
        button.active = !awaitingImport;
        return button;
    }

    private boolean canExport() {
        return !awaitingImport;
    }

    private boolean canImport() {
        return !awaitingImport && loaded != null && (loaded.kind() == ArmorBlueprint.Kind.MULTI
            ? alignment != null : draft.kind() == ArmorBlueprint.Kind.SINGLE);
    }

    private int pages() { return Math.max(1, (entries.size() + rows - 1)/rows); }

    private void changePage(int delta) {
        page = Math.clamp(page+delta, 0, pages()-1);
        rebuild();
    }

    private void locateSelection() {
        page = selected == null ? 0 : Math.max(0, entries.indexOf(selected)) / rows;
    }

    private void refresh(Path preferred) {
        entryKinds.clear();
        try {
            entries = files.list();
            select(preferred != null && entries.contains(preferred) ? preferred : entries.isEmpty() ? null : entries.getFirst());
        } catch (IOException problem) {
            entries = List.of();
            select(null);
            message("error.folder", true);
        }
        locateSelection();
        rebuild();
    }

    private Optional<ArmorBlueprint.Kind> readEntryKind(Path path) {
        try {
            return Optional.of(files.readKind(path));
        } catch (IOException | IllegalArgumentException unreadable) {
            return Optional.empty();
        }
    }

    private void select(Path path) {
        selected = path;
        loaded = null;
        preview = null;
        alignment = null;
        status = null;
        yaw = .65;
        pitch = -.45;
        zoom = 1;
        if (path != null) {
            try {
                var file = files.read(path);
                entryKinds.put(path, Optional.of(file.kind()));
                List<BlockPos> occupied = List.of();
                if (file.kind() == ArmorBlueprint.Kind.MULTI && file instanceof ArmorBlueprint.Shape shape) {
                    occupied = ArmorGroupGeometry.blueprintCells(shape.document(), shape.cells());
                }
                preview = ArmorBlueprintPreview.of(file.surface(), occupied);
                loaded = file;
            } catch (IOException | IllegalArgumentException problem) {
                message("error.file", true);
            }
        }
        if (importButton != null) importButton.active = canImport();
    }

    private void openFolder() {
        try {
            Util.getPlatform().openPath(files.folder());
        } catch (IOException problem) {
            message("error.folder", true);
        }
    }

    private void save() {
        if (!canExport()) return;
        try {
            var blueprint = exportKind == draft.kind() ? draft : ((ArmorBlueprint.Shape)draft).singleCell(anchor);
            var path = files.save(name, blueprint);
            refresh(path);
            if (loaded != null) message("saved", false, ArmorBlueprintFiles.name(path));
        } catch (FileAlreadyExistsException duplicate) {
            message("error.duplicate", true);
        } catch (IOException problem) {
            message("error.save", true);
        } catch (IllegalArgumentException invalid) {
            message(errorKey(invalid.getMessage()), true);
        }
    }

    private void load() {
        if (!canImport()) return;
        if (loaded.kind() == ArmorBlueprint.Kind.MULTI && loaded instanceof ArmorBlueprint.Shape shape) {
            var bounds = shape.bounds();
            awaitingImport = true;
            message("importing", false);
            rebuild();
            PacketDistributor.sendToServer(new ArmorBlueprintImportPayload(menu.containerId, alignment,
                new BlockPos(bounds.x(), bounds.y(), bounds.z()), shape.cells(), shape.document().packed()));
            return;
        }
        Runnable install;
        try {
            install = prepareImport.apply(loaded);
        } catch (IllegalArgumentException invalid) {
            message(errorKey(invalid.getMessage()), true);
            return;
        }
        if (resume()) install.run();
    }

    void importRejected(int menuId, String error) {
        if (!awaitingImport || menu.containerId != menuId || !hasMenu()) return;
        awaitingImport = false;
        rebuild();
        status = switch (error) {
            case "blueprint_space", "blueprint_unloaded", "permission", "changed", "busy" ->
                Component.translatable("screen.create_fire_control.polyhedron.error." + error);
            default -> tr(errorKey(error));
        };
        failed = true;
    }

    private static String errorKey(String error) {
        return switch (String.valueOf(error)) {
            case "name", "empty_cell", "layout", "multi_outside", "multi_cell_limit", "mesh_limit", "multi_complex", "multi_limit", "vertex_limit" ->
                    "error." + error;
            default -> "error.shape";
        };
    }

    private void message(String key, boolean failed, Object... args) {
        status = tr(key,args);
        this.failed = failed;
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partial) {}

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partial) {
        graphics.fill(0,0,width,height,0x68000000);
        ArmorEditorTheme.panel(graphics,left,top,right,bottom);
        graphics.drawString(font,title,left+13,top+13,ArmorEditorTheme.HEADER_TEXT,false);
        graphics.drawString(font,tr("name"),left+11,nameY+5,ArmorEditorTheme.LABEL,false);

        graphics.fill(listLeft, listTop, listRight, previewBottom, 0xffae9973);
        graphics.fill(listLeft+1, listTop+1, listRight-1, previewBottom-1, 0xffd8c8a4);
        int previewX = split + GAP, previewY = listTop, previewRight = right - 11;
        graphics.fill(previewX,previewY,previewRight,previewBottom,0xff564329);
        graphics.fill(previewX+2,previewY+2,previewRight-2,previewBottom-2,0xff302d27);
        if (preview != null) {
            preview.render(graphics,previewX+2,previewY+2,previewRight-2,previewBottom-2,previewView(),alignment);
            var bounds = loaded.bounds();
            boolean multi = loaded.kind() == ArmorBlueprint.Kind.MULTI;
            graphics.drawString(font,tr("dimensions",tr(multi ? "multi" : "single"),
                    bounds.x()/16,bounds.y()/16,bounds.z()/16,multi ? preview.cells().size() : 1),
                    previewX,previewBottom+4,ArmorEditorTheme.MUTED,false);
        } else {
            graphics.drawCenteredString(font,tr(entries.isEmpty() ? "empty" : "preview_empty"),
                    (previewX+previewRight)/2,(previewY+previewBottom)/2-4,ArmorEditorTheme.HEADER_TEXT);
        }
        if (pages() > 1) graphics.drawCenteredString(font,Component.literal((page+1)+" / "+pages()),
                (listLeft+listRight)/2,pagingY+3,ArmorEditorTheme.LABEL);
        Component help;
        if (status != null) help = status;
        else if (loaded != null && loaded.kind() == ArmorBlueprint.Kind.MULTI)
            help = tr(alignment == null ? "choose_alignment" : "alignment_chosen");
        else if (loaded != null && draft.kind() == ArmorBlueprint.Kind.MULTI) help = tr("need_single");
        else help = tr("controls");
        graphics.enableScissor(left+11,statusY,right-11,nameY);
        graphics.drawWordWrap(font,help,left+11,statusY,right-left-22,status != null && failed ? 0xff8b352d : ArmorEditorTheme.MUTED);
        graphics.disableScissor();
        super.render(graphics,mouseX,mouseY,partial);
    }

    private boolean overPreview(double x, double y) {
        return x >= split+GAP && x < right-11 && y >= listTop && y < previewBottom;
    }

    private ArmorBlueprintPreview.View previewView() {
        return preview.view(split + GAP + 2, listTop + 2, right - 13, previewBottom - 2, yaw, pitch, zoom);
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (awaitingImport) return true;
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && preview != null && !preview.cells().isEmpty() && overPreview(x,y)) {
            alignment = preview.pick(previewView(), x, y);
            status = null;
            importButton.active = canImport();
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && preview != null && overPreview(x,y)) {
            rotating = true;
            return true;
        }
        return super.mouseClicked(x,y,button);
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (rotating && button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            yaw += dx * .025;
            pitch = Math.clamp(pitch-dy*.025,-1.55,1.55);
            return true;
        }
        return super.mouseDragged(x,y,button,dx,dy);
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        if (rotating && button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            rotating = false;
            return true;
        }
        return super.mouseReleased(x,y,button);
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (awaitingImport) return true;
        if (preview != null && overPreview(x,y)) {
            zoom = Math.clamp(zoom*Math.pow(1.12,vertical),.5,3);
            return true;
        }
        if (pages() > 1 && x >= listLeft && x < listRight && y >= listTop && y < pagingY+14) {
            changePage(-(int)Math.signum(vertical));
            return true;
        }
        return super.mouseScrolled(x,y,horizontal,vertical);
    }

    private boolean hasMenu() {
        return minecraft.player != null && minecraft.player.containerMenu == menu;
    }

    private boolean resume() {
        if (!hasMenu() || !menu.stillValid(minecraft.player)) {
            closeMenu();
            return false;
        }
        returning = true;
        try {
            minecraft.setScreen(parent);
            return minecraft.screen == parent;
        } finally {
            returning = false;
            if (minecraft.screen != parent && minecraft.screen != this) parent.removed();
        }
    }

    private void closeMenu() {
        if (hasMenu()) minecraft.player.closeContainer();
        else super.onClose();
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void onClose() { if (!awaitingImport) resume(); }

    @Override public void tick() {
        if (!hasMenu() || !menu.stillValid(minecraft.player)) closeMenu();
    }

    @Override public void removed() {
        if (!returning) parent.removed();
        super.removed();
    }

    private final class BlueprintEntry extends AbstractButton {
        private final Path path;
        private final Component type;
        private final int typeBackground, typeColor;

        BlueprintEntry(Path path, Optional<ArmorBlueprint.Kind> kind, int x, int y, int width) {
            super(x, y, width, rowHeight, Component.literal(ArmorBlueprintFiles.name(path)));
            this.path = path;
            active = !awaitingImport;
            setTooltip(Tooltip.create(Component.literal(files.displayPath(path))));
            if (kind.isEmpty()) {
                type = tr("unknown_type");
                typeBackground = 0xffe8c5ac;
                typeColor = 0xff79433b;
            } else if (kind.get() == ArmorBlueprint.Kind.SINGLE) {
                type = tr("single");
                typeBackground = 0xffeaddbd;
                typeColor = 0xff624b2d;
            } else {
                type = tr("multi");
                typeBackground = 0xffbfced2;
                typeColor = 0xff344d57;
            }
        }

        @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partial) {
            int x = getX(), y = getY(), right = x + getWidth(), bottom = y + getHeight();
            boolean chosen = path.equals(selected);
            boolean hovered = active && isHovered();
            if (chosen) {
                graphics.fill(x, y, right, bottom-1, hovered ? 0xffc5d4b7 : 0xffb9c9af);
                graphics.fill(x, y, x+2, bottom-1, 0xff46715a);
            } else if (hovered) {
                graphics.fill(x, y, right, bottom-1, 0xffe9dcb9);
            }
            graphics.fill(x, bottom-1, right, bottom, 0xffbea984);
            if (active && isFocused() && minecraft.getLastInputType().isKeyboard()) {
                graphics.renderOutline(x, y, getWidth(), getHeight()-1, 0xff55745e);
            }

            int middle = y + getHeight()/2;
            int textY = middle - font.lineHeight/2;
            int badgeRight = right - 5;
            int badgeLeft = badgeRight - font.width(type) - 8;
            graphics.fill(badgeLeft, middle-7, badgeRight, middle+6, typeBackground);
            graphics.drawString(font, type, badgeLeft+4, textY, typeColor, false);

            int nameX = x+7;
            String label = getMessage().getString();
            int available = badgeLeft - nameX - 5;
            if (available >= font.width("…") && font.width(label) > available) {
                label = font.plainSubstrByWidth(label, available-font.width("…")) + "…";
            }
            if (available >= font.width(label)) {
                graphics.drawString(font, label, nameX, textY,
                    active ? ArmorEditorTheme.LABEL : ArmorEditorTheme.MUTED, false);
            }
        }

        @Override public void onPress() {
            if (!path.equals(selected)) select(path);
        }

        @Override protected MutableComponent createNarrationMessage() {
            return wrapDefaultNarrationMessage(getMessage().copy().append(" ").append(type));
        }

        @Override protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }
}

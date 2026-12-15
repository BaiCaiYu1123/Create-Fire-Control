package com.hooya.stabilizedturret.client.armor;

import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.client.PolyScreen;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.content.armor.ArmorGroupMenu;
import com.hooya.stabilizedturret.content.armor.ArmorMesh;
import com.hooya.stabilizedturret.content.armor.PolyArmorAccess;
import com.hooya.stabilizedturret.network.ApplyArmorGroupPayload;
import com.mojang.logging.LogUtils;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** The shared editor presents one surface and temporarily hides the old per-cell models. */
public final class ArmorGroupScreen extends PolyScreen {
    private static final Polyhedron HIDDEN_POLY = Polyhedron.surface(List.of(),List.of());
    private static final ArmorMesh HIDDEN_ARMOR = new ArmorMesh(List.of());
    private final ArmorGroupMenu menu;
    private final ArmorGroupPreview materials;
    private final Set<PolyBlockEntity> hidden = new LinkedHashSet<>();
    private final Set<BlockPos> synchronizedMembers = new LinkedHashSet<>();
    private boolean loadedBlueprint;
    private PolyShape requestedLayout;
    private PolyShape checkedLayout;
    private CompletableFuture<ArmorGroupMenu.LayoutPreview> checkingLayout;
    private ArmorGroupMenu.LayoutPreview layout;

    public ArmorGroupScreen(ArmorGroupMenu menu, Inventory inventory, Component title) {
        super(menu,inventory,title);
        this.menu = menu;
        this.materials = new ArmorGroupPreview(menu);
    }

    @Override protected void init() {
        super.init();
        if (!loadedBlueprint && menu.importedDraft() != null) {
            loadedBlueprint = true;
            importBlueprint(menu.importedDraft());
        }
    }

    @Override protected BlockPos editOrigin() { return menu.origin(); }
    @Override protected int vertexLimit() { return menu.vertexLimit(); }
    @Override protected String vertexLimitError(PolyShape shape) { return menu.vertexLimitError(shape); }

    @Override protected void draftValidated(PolyShape shape) { requestedLayout=shape; }

    @Override public void tick() {
        super.tick();
        if (minecraft.screen!=this) return;
        if (checkingLayout!=null && checkingLayout.isDone()) {
            layout=checkingLayout.join();
            checkingLayout=null;
        }
        if (checkingLayout==null && requestedLayout!=null && requestedLayout!=checkedLayout) {
            var candidate=requestedLayout;
            checkedLayout=candidate;
            layout=null;
            checkingLayout=CompletableFuture.supplyAsync(() -> menu.previewLayout(candidate),Util.backgroundExecutor())
                .exceptionally(failure -> {
                    LogUtils.getLogger().debug("Could not preview armor group layout",failure);
                    return null;
                });
        }
    }

    @Override protected Component previewStatus() {
        if (layout==null || checkedLayout!=requestedLayout) return Component.empty();
        if (!layout.error().isEmpty()) return Component.translatable("screen.create_fire_control.polyhedron.error."+layout.error());
        return layout.removing().isEmpty() ? Component.empty() : Component.translatable(
            "screen.create_fire_control.polyhedron.multi_preview_remove",layout.removing().size());
    }

    @Override protected void drawDraftAnnotations(GuiGraphics graphics) {
        if (layout!=null && checkedLayout==requestedLayout) drawLayoutMarkers(graphics,layout.outsideFaces(),layout.removing());
    }

    @Override protected int editingBlockCount() { return menu.members().size(); }
    @Override protected boolean targetChanged() {
        if (minecraft.level == null) return true;
        for (var member : menu.members()) {
            if (member.vacant()) {
                if (!minecraft.level.isEmptyBlock(member.pos())) return true;
                continue;
            }
            if (!(minecraft.level.getBlockEntity(member.pos()) instanceof PolyBlockEntity be)) return true;
            int revisionDelta = be.revision() - member.revision();
            if (revisionDelta == 0) synchronizedMembers.add(member.pos());
            // The new menu can precede queued block updates, especially on Sable plots.
            else if (revisionDelta > 0 || synchronizedMembers.contains(member.pos())) return true;
        }
        return false;
    }

    @Override protected List<MaterialPreview> previewMaterials(Polyhedron draft) {
        return materials.table(minecraft,draft,draftDocument());
    }

    @Override protected void renderWorldDraft(Polyhedron draft,Matrix4f view,Matrix4d transform,Vec3 camera) {
        materials.renderWorld(minecraft,draft,draftDocument(),view,transform,camera);
    }

    @Override protected BlockState defaultFaceMaterial(int index) {
        if (minecraft.level!=null && minecraft.level.getBlockEntity(faceCell(index).offset(menu.origin())) instanceof PolyBlockEntity block)
            return block.getMaterial();
        return super.defaultFaceMaterial(index);
    }

    @Override protected void setWorldPreview(Polyhedron draft) {
        if (draft == null) {
            for (var be : hidden) {
                ((PolyArmorAccess)be).fireControl$armorDamage().setClientPreview(null);
                be.setClientPreview(null);
            }
            hidden.clear();
        } else if (minecraft.level != null) {
            for (var member : menu.members()) {
                if (minecraft.level.getBlockEntity(member.pos()) instanceof PolyBlockEntity be && hidden.add(be)) {
                    ((PolyArmorAccess)be).fireControl$armorDamage().setClientPreview(HIDDEN_ARMOR);
                    be.setClientPreview(HIDDEN_POLY);
                }
            }
        }
    }

    @Override protected void submit(PolyShape shape) {
        PacketDistributor.sendToServer(new ApplyArmorGroupPayload(menu.containerId,shape.packed()));
    }
    @Override protected void submit(PolyShape shape,boolean confirmed) {
        PacketDistributor.sendToServer(new ApplyArmorGroupPayload(menu.containerId,shape.packed(),confirmed));
    }
}

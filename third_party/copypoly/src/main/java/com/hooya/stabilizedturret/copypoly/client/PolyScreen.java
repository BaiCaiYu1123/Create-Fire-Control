// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// CopyPoly 1.9.1; see third_party/copypoly/LICENSE.

package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.*;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.MeshOpenings;
import com.hooya.stabilizedturret.copypoly.geometry.VertexEditing;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.PolyShapeCodec;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials;
import com.hooya.stabilizedturret.copypoly.api.VertexType;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.simibubi.create.AllBlocks;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

public class PolyScreen extends Screen implements MenuAccess<PolyMenu>, PolyWorldEditor.CameraView {
    private static final int MATERIAL_SLOT_SIZE=20;
    private static final int MATERIAL_BAR_WIDTH=Inventory.getSelectionSize()*MATERIAL_SLOT_SIZE;
    private static final int MATERIAL_LINE=0xffffa35c, SELECTED_MATERIAL_LINE=0xffffdfa6;
    private final PolyMenu menu;
    private final Inventory inventory;
    private int leftPos,topPos,imageWidth,imageHeight;
    private final List<String[]> rows=new ArrayList<>();
    private int page, visibleRows, tableWidth, previewX, previewWidth;
    private Button apply, multiEdit, blueprints;
    private final ShapeBounds bounds;
    private final Vec3 center;
    private final double span;
    private final Polyhedron editBox;
    private Polyhedron preview;
    private PolyShape document;
    private PolyShape.Compilation compiled;
    private final FaceSavePrompt faceSavePrompt=new FaceSavePrompt();
    private List<Polyhedron.Edge> abnormalEdges=List.of();
    private final ShapeHistory history=new ShapeHistory();
    private EditBox coordinateSession;
    private boolean dragCheckpoint;
    private record AxisDragPreview(List<Polyhedron.Point> points,List<Polyhedron.Triangle> faces) {}
    private AxisDragPreview dragPreview;
    private boolean dragPreviewDirty;
    private Polyhedron dragSurface;
    private PolyEditorTopology cachedTopology;
    private EditorMaterialRegions cachedMaterialRegions;
    private List<BakedQuad> previewQuads=List.of();
    private BlockState material;
    private boolean dirty, valid=true, waiting, previewLooking;
    private long changedAt;
    private Component error=Component.empty(), notice=Component.empty();
    private double yaw=.65,pitch=.45,zoom=1;
    private final PolyGizmo gizmo;
    private final WorldEditorCamera camera=new WorldEditorCamera();
    private final VertexMarquee marquee=new VertexMarquee();
    private boolean panelDragging, openingBlueprints;
    private final EditorMouseCapture cameraMouse=new EditorMouseCapture();
    private boolean rightPending,popupOpen;
    private double rightX,rightY,pressX,pressY;
    private int pressedVertex=-1;
    private PolyShape.Connection pressedEdge;
    private UUID pressedStroke;
    private EditorLineCut.CutPoint lineStart;
    private LineRoute cachedLineRoute;
    private record EndpointDrag(EditorLineEndpoint endpoint, double x, double y, double offsetX, double offsetY) {}
    private EndpointDrag endpointDrag;
    private boolean endpointDragMoved;
    private EditorLineEndpoint.CornerMove cornerPreview;
    private record LineRoute(PolyEditorTopology topology,EditorLineCut.CutPoint source,EditorLineCut.CutPoint target,
                             Vec3 direction,List<SurfaceMaterials.Section> sections) {}
    private boolean pressControl,axesVisible=true,advanced;
    private ItemStack materialDrag=ItemStack.EMPTY;
    private final EditorFaceUvPanel uvPanel=new EditorFaceUvPanel(this::applyUvCommand,this::resetFaceUv);
    private boolean showUv;
    private record UvEdit(PolyShape shape, Set<Integer> selection, Map<Polyhedron.Triangle,FaceAppearance> faces,
                          Map<Polyhedron.Triangle,SurfaceMaterials.Tile> tiles, Map<Polyhedron.Triangle,Integer> pieces,
                          Map<Integer,EditorMaterialRegions.UvRegion> regions) {}
    private UvEdit uvEdit;
    private UvEdit selectedUvEdit;
    private Polyhedron.Point contextPoint;
    private int popupX,popupY;
    private final List<Button> contextButtons=new ArrayList<>();
    private int panelX=8,panelY=8;
    private double pointerX,pointerY;
    private boolean worldMode=true, minimized, conflict;
    private EditorWorldProjection worldView;
    private PolyBlockEntity previewTarget;
    private final List<EditBox[]> fields=new ArrayList<>();
    private final List<Integer> fieldIndices=new ArrayList<>();
    private boolean facePicking;
    private int selectionMode;
    private boolean xray=EditorPreferences.xray();
    private boolean groupTextures=EditorPreferences.groupTextures();
    private final Set<PolyShape.Connection> selectedConnections=new LinkedHashSet<>();
    private final Set<UUID> selectedStrokes=new LinkedHashSet<>();
    private final ArmorEditorOverlay overlay=new ArmorEditorOverlay();
    private int controlsY,statusY;
    private final Set<Integer> selectedFaces=new LinkedHashSet<>();
    private PolyShape.Connection selectedConnection;
    private boolean showOpenings;
    private long openingsUntil;
    private List<Polyhedron.Triangle> openingFaces=List.of();
    private List<Polyhedron.Point> openingPoints=List.of();
    private boolean updatingFields;
    public PolyScreen(PolyMenu menu,Inventory inv,Component title) {
        super(title);this.menu=menu;this.inventory=inv;preview=menu.initial;
        document=menu.document.normalizeDrawnEdges();
        if (document != menu.document) preview = document.previewGeometry();
        try{compiled=document.compile();}
        catch(IllegalArgumentException incomplete){compiled=new PolyShape.Compilation(preview,Set.of(),Map.of());valid=false;}
        bounds=document.bounds();gizmo=new PolyGizmo(bounds);
        center=new Vec3(bounds.x()/32.0,bounds.y()/32.0,bounds.z()/32.0);
        span=Math.max(bounds.x(),Math.max(bounds.y(),bounds.z()))/16.0;
        editBox=menu.multiBlock()?boundingBox(bounds):Polyhedron.CUBE;
        setRows(document.vertices().stream().map(PolyShape.Vertex::position).toList());
    }
    @Override public PolyMenu getMenu(){return menu;}

    protected BlockPos editOrigin() { return menu.pos; }
    protected int editingBlockCount() { return 1; }
    protected boolean targetChanged() { return previewTarget != null && previewTarget.revision() != menu.revision; }
    public record MaterialPreview(BlockPos pos, BlockState material, Vec3 offset, List<BakedQuad> quads) {}

    protected List<MaterialPreview> previewMaterials(Polyhedron draft) {
        return List.of(new MaterialPreview(menu.pos,material,Vec3.ZERO,previewQuads));
    }

    protected void renderWorldDraft(Polyhedron draft,Matrix4f view,Matrix4d transform,Vec3 camera) {}

    protected void setWorldPreview(Polyhedron draft) {
        if (previewTarget != null) previewTarget.setClientPreview(draft,draft==null ? null : draftDocument());
    }

    protected PolyShape draftDocument() {
        if (cornerPreview!=null) return cornerPreview.shape();
        return dragPreview==null || !document.hasFaceAppearances() ? document : documentWithPositions(dragPreview.points());
    }
    protected void draftValidated(PolyShape shape) {}
    protected Component previewStatus() { return Component.empty(); }
    protected void drawDraftAnnotations(GuiGraphics g) {}
    protected void submit(PolyShape shape) {
        PacketDistributor.sendToServer(new PolyPackets.Apply(menu.containerId,menu.revision,shape));
    }
    protected void submit(PolyShape shape,boolean confirmed) {
        PacketDistributor.sendToServer(new PolyPackets.Apply(menu.containerId,menu.revision,shape,confirmed));
    }
    private void apply() {
        if(waiting||conflict)return;
        try{
            var points=Polyhedron.parseMeshPoints(text(),bounds);
            if(points.size()!=document.vertices().size())throw new IllegalArgumentException("format");
        }catch(IllegalArgumentException malformed){error=tr("error."+malformed.getMessage());return;}
        if (menu.multiBlock() && document.equals(menu.document)) {
            saveSurface(false);
            return;
        }
        validate();
        if (!acceptsVertexLimits(document)) return;
        if (document.sameMesh(menu.document.normalizeDrawnEdges())) { saveSurface(false);return; }
        if(!valid){
            var repaired=document.repairForApply();
            if(repaired!=document){remember();loadDocument(repaired,orderedIds());}
        }
        if(valid){saveSurface(false);return;}
        stopMouseAction();camera.clear();
        faceSavePrompt.open(confirmed->{
            if(confirmed)saveSurface(true);
            else{
                showOpenings=true;openingsUntil=net.minecraft.Util.getMillis()+5000;
                updateOpenings();
            }
        });
    }
    private void saveSurface(boolean confirmed) {
        if(waiting||conflict)return;
        if (!acceptsVertexLimits(document)) return;
        clearOpenings();waiting=true;apply.active=false;error=tr("saving");updateSessionButtons();
        submit(document,confirmed);
    }
    private static Polyhedron boundingBox(ShapeBounds bounds) {
        List<Polyhedron.Point> corners = new ArrayList<>();
        for (int x : new int[]{0, bounds.x()}) for (int y : new int[]{0, bounds.y()}) for (int z : new int[]{0, bounds.z()})
            corners.add(bounds.point(x,y,z));
        return Polyhedron.of(corners,bounds);
    }

    private void focusGroup() {
        if (!menu.multiBlock() || !camera.active()) return;
        var target = blockTransform(1).transformPosition(new org.joml.Vector3d(center.x, center.y, center.z));
        camera.focus(new Vec3(target.x,target.y,target.z));
    }

    private org.joml.Matrix4d blockTransform(float partialTick) {
        var from = editOrigin().subtract(menu.pos);
        return EditorBlockTransform.capture(minecraft.level,menu.pos,partialTick).translate(from.getX(),from.getY(),from.getZ());
    }
    @Override public boolean isPauseScreen(){return false;}
    private void setRows(List<Polyhedron.Point> points) {
        replaceRows(points);
        page=0;gizmo.clearSelection();
    }
    private void replaceRows(List<Polyhedron.Point> points) {
        rows.clear();for(var p:points)rows.add(new String[]{VertexEditing.format(p.x()),VertexEditing.format(p.y()),VertexEditing.format(p.z())});
    }
    @Override protected void init() {
        imageWidth=worldMode?Math.min(176,width-12):Math.min(440,width-12);imageHeight=Math.min(320,height-16);
        super.init();
        leftPos=(width-imageWidth)/2;topPos=(height-imageHeight)/2;
        if(worldMode)clampPanel();
        tableWidth=worldMode?imageWidth-24:152;previewX=leftPos+tableWidth+16;previewWidth=imageWidth-tableWidth-28;
        visibleRows=2;
        material=minecraft.level.getBlockEntity(menu.pos) instanceof PolyBlockEntity be?be.getMaterial():AllBlocks.COPYCAT_BASE.getDefaultState();
        if(!menu.multiBlock() && minecraft.level.getBlockEntity(menu.pos) instanceof PolyBlockEntity be)previewTarget=be;
        stopMouseAction();marquee.cancel();camera.clear();if(worldMode){boolean started=camera.active();camera.start();if(!started)focusGroup();}else camera.stop();
        worldView=null;
        rebuild();updatePreview();
    }
    private Component tr(String key,Object...args) {return Component.translatable("screen.create_fire_control.polyhedron."+key,args);}
    private Button button(String key,int x,int y,int w,Runnable action) {
        return addRenderableWidget(Button.builder(tr(key),b->action.run()).bounds(x,y,w,18).build());
    }
    private void rebuild() {
        setFocused(null);coordinateSession=null;clearWidgets();fields.clear();fieldIndices.clear();contextButtons.clear();popupOpen=false;multiEdit=null;blueprints=null;
        if(worldMode){addRenderableWidget(Button.builder(Component.literal(minimized?"+":"−"),b->{minimized=!minimized;gizmo.release();rebuild();}).bounds(leftPos+imageWidth-25,topPos+3,18,18).build());if(minimized)return;}
        if (EditorBlueprints.available()) {
            int buttonWidth = Math.max(30,font.width(tr("blueprints"))+10);
            int right = leftPos+imageWidth-(worldMode?33:8);
            blueprints = button("blueprints",right-buttonWidth,topPos+7,buttonWidth,this::openBlueprints);
            blueprints.active = !waiting && !conflict;
        }
        int third=(tableWidth-4)/3,half=(tableWidth-3)/2;
        String[] modes={"select_vertices","select_edges","select_faces"};
        for(int i=0;i<3;i++){final int mode=i;button(modes[i],leftPos+10+i*(third+2),topPos+28,third,()->selectionMode(mode)).active=selectionMode!=i;}
        button(xray?"xray_on":"xray_off",leftPos+10,topPos+49,half,()->{xray=!xray;EditorPreferences.xray(xray);rebuild();}).setTooltip(Tooltip.create(tr("xray_help")));
        button("reset_view",leftPos+13+half,topPos+49,half,()->{if(worldMode){camera.resetView();focusGroup();}else{yaw=.65;pitch=.45;zoom=1;}});
        var selected=selectionMode==2 ? List.<Integer>of() : gizmo.selectedIndices().stream().filter(i->i<rows.size()).toList();page=Math.min(page,Math.max(0,(selected.size()-1)/visibleRows));
        int fieldWidth=(tableWidth-40)/3,rowCount=Math.min(visibleRows,Math.max(0,selected.size()-page*visibleRows));
        for(int line=0;line<rowCount;line++){
            int index=selected.get(page*visibleRows+line),y=topPos+99+line*22;EditBox[] rowFields=new EditBox[3];fields.add(rowFields);fieldIndices.add(index);
            final int row=index;addRenderableWidget(Button.builder(Component.literal(""+(index+1)),b->{selectionMode(0);gizmo.select(row,false);rebuild();}).bounds(leftPos+4,y,17,18).build());
            for(int axis=0;axis<3;axis++){final int a=axis;var box=new EditBox(font,leftPos+23+axis*(fieldWidth+2),y,fieldWidth,18,Component.literal((index+1)+" "+"XYZ".charAt(axis)));box.setMaxLength(8);box.setValue(rows.get(index)[axis]);box.setResponder(value->{if(!updatingFields){if(coordinateSession!=box){remember();coordinateSession=box;}rows.get(index)[a]=value;gizmo.selected=index;syncDocument();markDirty();}});rowFields[axis]=addRenderableWidget(box);}
            addRenderableWidget(Button.builder(Component.literal("×"),b->deleteVertices(List.of(document.vertices().get(index).id()))).bounds(leftPos+tableWidth-8,y,16,18).build());
        }
        int y=topPos+(selected.isEmpty()?101:103+rowCount*22);
        if(selected.size()>visibleRows){final int nav=y;addRenderableWidget(Button.builder(Component.literal("<"),b->{page--;rebuild();}).bounds(leftPos+10,nav,24,18).build()).active=page>0;addRenderableWidget(Button.builder(Component.literal(">"),b->{page++;rebuild();}).bounds(leftPos+36,nav,24,18).build()).active=page<(selected.size()-1)/visibleRows;y+=21;}
        controlsY=y;
        boolean faceMode=selectionMode==2;
        if (faceMode) {
            button("edit_uv",leftPos+10,y,half,()->showUv=!showUv).active=!selectedFaces.isEmpty()&&!waiting&&!conflict;
            var clear=button("clear_face_material",leftPos+13+half,y,half,this::clearFaceMaterials);
            clear.setTooltip(Tooltip.create(tr("clear_face_material_help")));
            clear.active=!waiting&&!conflict&&!selectedFaces.isEmpty()
                && selectedUvEdit(new HashMap<>()).regions().values().stream().anyMatch(region -> !region.hasMaterial(null));
        } else {
            button("create_face",leftPos+10,y,half,this::createFace).active=!waiting&&!conflict
                && (selectionMode==0 ? gizmo.selectedCount()>=3 : !topology().facePerimeter(selectedConnections).isEmpty());
            button("undo",leftPos+13+half,y,half,this::undo);
        }
        y+=21;
        button("simplify_vertices",leftPos+10,y,faceMode?half:tableWidth,this::simplifyVertices)
            .setTooltip(Tooltip.create(tr("simplify_vertices_help")));
        if(faceMode)button("undo",leftPos+13+half,y,half,this::undo);
        y+=21;
        if(advanced){button("delete_faces",leftPos+10,y,half,this::deleteFaces);button("clear_faces",leftPos+13+half,y,half,this::clearFaces).setTooltip(Tooltip.create(tr("clear_faces_help")));y+=21;}
        boolean enterGroup = !menu.multiBlock() && PolyMenu.hasMultiEditor();
        button(advanced?"advanced_close":"advanced",leftPos+10,y,enterGroup || menu.multiBlock()?half:tableWidth,()->{advanced=!advanced;rebuild();});
        if (enterGroup) {
            multiEdit=button("multi_edit",leftPos+13+half,y,half,this::openMultiEdit);
            updateSessionButtons();
        } else if (menu.multiBlock()) {
            button(groupTextures?"group_textures_on":"group_textures_off",leftPos+13+half,y,half,()->{
                groupTextures=!groupTextures;
                EditorPreferences.groupTextures(groupTextures);
                rebuild();
            }).setTooltip(Tooltip.create(tr("group_textures_help")));
        }
        y+=21;
        for(int axis=0;axis<3;axis++){final int a=axis;var mirror=addRenderableWidget(Button.builder(tr("mirror_axis",""+"XYZ".charAt(axis)),b->transform(true,a)).bounds(leftPos+10+axis*(third+2),y,third,18).build());mirror.setTooltip(Tooltip.create(tr("mirror_help",""+"XYZ".charAt(axis))));mirror.active=!waiting&&!conflict;var rotate=addRenderableWidget(Button.builder(tr("rotate_axis",""+"XYZ".charAt(axis)),b->transform(false,a)).bounds(leftPos+10+axis*(third+2),y+21,third,18).build());rotate.active=!waiting&&!conflict;}
        y+=42;button("copy",leftPos+10,y,third,this::copyWholeShape).setTooltip(Tooltip.create(tr("copy_all_help")));button("paste",leftPos+12+third,y,third,this::pasteWholeShape).setTooltip(Tooltip.create(tr("paste_replace_help")));button("reset",leftPos+14+2*third,y,third,()->{remember();loadDocument(menu.multiBlock()?menu.document:PolyShape.fromGeometry(Polyhedron.CUBE),List.of());});y+=23;
        button(worldMode?"table":"world",leftPos+10,y,third,()->setWorldMode(!worldMode));
        apply=button("apply",leftPos+12+third,y,third,this::apply);
        button("cancel",leftPos+14+2*third,y,third,this::onClose);statusY=y+23;imageHeight=Math.max(worldMode?0:300,statusY-topPos+24);apply.active=!waiting&&!conflict;
        if(worldMode){int oldX=leftPos,oldY=topPos;clampPanel();if(leftPos!=oldX||topPos!=oldY)rebuild();}
    }
    private void setWorldMode(boolean enabled) {
        worldMode = enabled;
        minimized = false;
        init();
    }
    private boolean canUseOriginalShape() {
        return !waiting && !conflict && !dirty && document.equals(menu.document);
    }
    private void updateSessionButtons() {
        if (blueprints != null) blueprints.active = !waiting && !conflict;
        boolean unchanged=canUseOriginalShape();
        if (multiEdit != null) {
            multiEdit.active=unchanged;
            multiEdit.setTooltip(Tooltip.create(tr(unchanged?"multi_help":"multi_pending")));
        }
    }
    private void openBlueprints() {
        if (waiting || conflict) return;
        if (dirty) validate();
        Screen library = EditorBlueprints.create(this,document,this::importBlueprint);
        openingBlueprints = true;
        try {
            minecraft.setScreen(library);
        } finally {
            openingBlueprints = false;
            if (minecraft.screen != this && minecraft.screen != library) removed();
        }
    }
    protected int vertexLimit() { return bounds.maxPoints(); }

    protected String vertexLimitError(PolyShape shape) {
        return shape.editableVertexCount() > vertexLimit() ? "count" : "";
    }

    private boolean acceptsVertexLimits(PolyShape shape) {
        String key = vertexLimitError(shape);
        if (key.isEmpty()) return true;
        error = tr("error." + key);
        return false;
    }

    protected final void importBlueprint(PolyShape shape) {
        if (waiting || conflict || !acceptsVertexLimits(shape)) return;
        remember();
        loadDocument(shape,List.of());
        notice = tr("blueprint_loaded");
    }
    private void openMultiEdit() {
        if (!canUseOriginalShape() || minecraft.gameMode == null) return;
        waiting=true;apply.active=false;error=tr("multi_loading");updateSessionButtons();
        minecraft.gameMode.handleInventoryButtonClick(menu.containerId,PolyMenu.MULTI_EDIT_BUTTON);
    }
    private String text() {return String.join("\n",rows.stream().map(r->String.join(", ",r)).toList());}
    private List<Integer> selectedIds() {
        return gizmo.selectedIndices().stream().filter(i->i<document.vertices().size()).map(i->document.vertices().get(i).id()).toList();
    }
    private List<Integer> orderedIds(){return gizmo.selectionOrder().stream().filter(i->i<document.vertices().size()).map(i->document.vertices().get(i).id()).toList();}
    private void selectionMode(boolean faces){selectionMode(faces?2:0);}
    private void selectionMode(int mode){selectionMode=mode;facePicking=mode==2;selectedFaces.clear();selectedConnections.clear();selectedStrokes.clear();selectedConnection=null;gizmo.clearSelection();stopMouseAction();marquee.cancel();axesVisible=true;rebuild();}
    private PolyEditorTopology topology(){
        var shape=cornerPreview==null ? document : cornerPreview.shape();
        if(cachedTopology==null || !cachedTopology.matches(shape))cachedTopology=new PolyEditorTopology(shape);
        return cachedTopology;
    }
    private Vec3 previewPoint(PolyEditorTopology topology,int id){
        return topology.point(id,dragPreview==null?null:dragPreview.points());
    }
    private EditorMaterialRegions materialRegions() {
        var top=topology();
        var strokes=(cornerPreview==null ? document : cornerPreview.shape()).materials().strokes();
        if(cachedMaterialRegions==null || !cachedMaterialRegions.matches(top,strokes)) {
            cachedMaterialRegions=new EditorMaterialRegions(top,strokes);
            if (cachedMaterialRegions.overLimit()) error=tr("error.multi_complex");
        }
        return cachedMaterialRegions;
    }
    private void edgeVertices(){Set<Integer> ids=new LinkedHashSet<>();for(var edge:selectedConnections){ids.add(edge.source());ids.add(edge.target());}gizmo.replaceSelection(java.util.stream.IntStream.range(0,document.vertices().size()).filter(i->editableVertex(i)&&ids.contains(document.vertices().get(i).id())).boxed().toList());selectedConnection=selectedConnections.isEmpty()?null:selectedConnections.iterator().next();}
    private void selectEdge(PolyShape.Connection edge,boolean multiple) {
        var run = topology().edgeRun(edge);
        if (run == null) return;
        selectedFaces.clear();
        selectedStrokes.clear();
        if (!multiple) selectedConnections.clear();
        if (selectedConnections.containsAll(run.edges())) selectedConnections.removeAll(run.edges());
        else selectedConnections.addAll(run.edges());
        edgeVertices();
        axesVisible=true;
        page=0;
        rebuild();
    }

    private int selectedEdgeCount() {
        return selectedStrokes.size()+(int)topology().edgeRuns.stream()
            .filter(run -> run.edges().stream().anyMatch(selectedConnections::contains)).count();
    }
    private boolean editableVertex(int index){return document.vertices().get(index).type().editable();}
    private int pickVertex(double x,double y,int exclude){return PolyGizmo.pickVertex(x,y,draftPoints(),this::editProject,exclude,Math.max(6,15*SmoothOverlay.pixel()),p->xray||overlay.pointVisible(p),this::editableVertex);}
    private void createFace() {
        if(waiting || conflict)return;
        try {
            syncDocument();
            var mesh=document.editableMesh();
            List<Integer> selected;
            PolyShape changed;
            if (selectionMode==1) {
                var top=topology();
                selected=top.facePerimeter(selectedConnections);
                if (selected.isEmpty()) throw new IllegalArgumentException("face_edges");
                changed=mesh.toBuilder().face(selected).build();
                var prior=new HashSet<>(mesh.surfaceTriangles());
                var added=changed.surfaceTriangles().stream().filter(face -> !prior.contains(face))
                    .map(face -> new Polyhedron.Triangle(top.index(face.a()),top.index(face.b()),top.index(face.c()))).toList();
                if (added.isEmpty() || MeshOpenings.intersectsSurface(mesh.vertices().stream().map(PolyShape.Vertex::position).toList(),top.indexedFaces(),added))
                    throw new IllegalArgumentException("face_overlap");
            } else {
                selected=orderedIds();
                changed=mesh.toBuilder().faceAutomatically(selected).build();
            }
            changed.draftSurface();
            if(changed.equals(document))return;remember();loadDocument(changed,selectionMode==1 ? List.of() : selected);
        }catch(IllegalArgumentException ex){error=tr("error."+ex.getMessage());}
    }
    private void deleteFaces() {
        if(waiting || conflict)return;
        try {
            syncDocument();var surface=document.surfaceTriangles();var selected=materialRegions().wholeFaces(selectedFaces);
            if(selectedFaces.isEmpty()){var ids=new HashSet<>(selectedIds());for(int i=0;i<surface.size();i++)if(Arrays.stream(surface.get(i).indices()).allMatch(ids::contains))selected.add(i);}
            if(selected.isEmpty()){error=tr("error.no_faces");return;}
            var changed=document.editableMesh().toBuilder().removeFaces(selected).build();remember();loadDocument(changed,List.of());
        }catch(IllegalArgumentException ex){error=tr("error."+ex.getMessage());}
    }
    private void clearFaces() {
        if(waiting || conflict)return;
        try{var changed=document.toBuilder().clearMeshFaces().build();remember();loadDocument(changed,List.of());}
        catch(IllegalArgumentException ex){error=tr("error."+ex.getMessage());}
    }
    private void remember(){history.remember(document,orderedIds(),selectedFaces,axesVisible,facePicking,selectedConnection,selectionMode,selectedConnections,selectedStrokes);}
    private void syncDocument() {
        try {
            var points=Polyhedron.parseMeshPoints(text(),bounds);if(points.size()!=document.vertices().size())return;
            updatePositions(documentWithPositions(points));
        }catch(IllegalArgumentException invalid){/* Keep invalid coordinate text editable until it is corrected. */}
    }
    private void updatePositions(PolyShape moved) {
        if (moved==document) return;
        var oldRegions=selectedFaces.isEmpty() ? null : materialRegions();
        document=moved;
        if (oldRegions!=null) {
            var mapped=oldRegions.remapSelection(selectedFaces,materialRegions());
            selectedFaces.clear();
            selectedFaces.addAll(mapped);
            selectFaceControls();
        }
    }
    private PolyShape documentWithPositions(List<Polyhedron.Point> points) {
        Map<Integer,Polyhedron.Point> changed = new LinkedHashMap<>();
        for (int i = 0; i < points.size(); i++) {
            var vertex = document.vertices().get(i);
            if (!vertex.position().equals(points.get(i))) changed.put(vertex.id(), points.get(i));
        }
        return changed.isEmpty() ? document : document.withPositions(changed);
    }
    private void loadDocument(PolyShape shape,List<Integer> selection) {
        var normalized = shape.normalizeDrawnEdges();
        stopMouseAction();marquee.cancel();camera.clear();selectedFaces.clear();selectedConnections.clear();selectedStrokes.clear();selectedConnection=null;document=normalized;
        replaceRows(normalized.vertices().stream().map(PolyShape.Vertex::position).toList());
        gizmo.replaceSelection(selection.stream().map(id->java.util.stream.IntStream.range(0,normalized.vertices().size()).filter(i->normalized.vertices().get(i).id()==id).findFirst().orElse(-1)).filter(i->i>=0).toList());
        page=0;markDirty();validate();rebuild();
    }
    private void simplifyVertices() {
        if (waiting || conflict) return;
        if (dirty) syncDocument();
        try {
            var simplified=document.simplifyVertices();
            int removed=document.vertices().size()-simplified.vertices().size();
            if (removed == 0) {
                notice=tr("nothing_to_simplify");
                return;
            }
            remember();
            loadDocument(simplified,selectionMode==0?orderedIds():List.of());
            notice=tr("vertices_simplified",removed);
        } catch (IllegalArgumentException ex) {
            error=tr("error."+ex.getMessage());
        }
    }
    private void deleteVertices(List<Integer> ids) {
        if(ids.isEmpty() || conflict || waiting)return;
        try {
            var builder=document.toBuilder();
            if (menu.multiBlock()) {
                try {
                    builder=document.editableMesh().toBuilder().dissolveVertices(ids);
                } catch (IllegalArgumentException unavailable) {
                    // Keep an open draft available for explicit face repairs.
                    builder=document.editableMesh().toBuilder();
                    for (int id : ids) builder.removeVertex(id);
                }
            } else for (int id : ids) builder.removeVertex(id);
            var changed=builder.build();
            remember();loadDocument(changed,List.of());
        }catch(IllegalArgumentException ex){error=tr("error."+ex.getMessage());}
    }
    private void undo() {
        if(conflict || waiting)return;var state=history.undo();if(state==null)return;
        loadDocument(state.shape(),state.selection());selectedFaces.addAll(state.faces());selectedConnection=state.connection();selectedConnections.addAll(state.connections());selectedStrokes.addAll(state.strokes());selectionMode=state.mode();axesVisible=state.axes();facePicking=selectionMode==2;rebuild();
    }
    private void deleteConnection() {
        if(waiting||conflict)return;
        if(!selectedStrokes.isEmpty()){
            var layer=document.materials();
            var kept=layer.strokes().stream().filter(stroke -> !selectedStrokes.contains(stroke.id())).toList();
            remember();
            applyFaceStyles(document.withMaterials(new SurfaceMaterials(kept,layer.paints())));
            selectedStrokes.clear();cancelLine();rebuild();
            return;
        }
        if(selectedConnections.isEmpty())return;
        try{var builder=document.toBuilder();Set<PolyShape.Connection> structural=new LinkedHashSet<>();for(var e:selectedConnections){var original=document.connections().stream().filter(c->PolyEditorTopology.edge(c.source(),c.target()).equals(e)).findFirst();if(original.isPresent())builder.disconnect(original.get().source(),original.get().target());else structural.add(e);}var changed=builder.build();
            if(!structural.isEmpty()){var triangles=changed.surfaceTriangles();Set<Integer> remove=new HashSet<>();for(int i=0;i<triangles.size();i++){int[] t=triangles.get(i).indices();for(int j=0;j<3;j++)if(structural.contains(PolyEditorTopology.edge(t[j],t[(j+1)%3])))remove.add(i);}changed=changed.editableMesh().toBuilder().removeFaces(remove).build();}
            remember();loadDocument(changed,List.of());axesVisible=false;
        }catch(IllegalArgumentException ex){error=tr("error."+ex.getMessage());}
    }
    private void createVertex(VertexType type,Polyhedron.Point point) {
        if (document.editableVertexCount() >= vertexLimit()) {
            error = tr(menu.multiBlock() ? "error.vertex_limit" : "error.count");
            return;
        }
        try {
            var builder=document.toBuilder();int id=builder.addVertex(type,point);var changed=builder.build();
            if (!acceptsVertexLimits(changed)) return;
            remember();selectionMode=0;facePicking=false;loadDocument(changed,List.of(id));axesVisible=false;
        }catch(IllegalArgumentException ex){error=tr("error."+ex.getMessage());}
    }
    private void copyWholeShape() {
        try{syncDocument();minecraft.keyboardHandler.setClipboard(PolyShapeCodec.toText(document));}
        catch(IllegalArgumentException ex){error=tr("error."+ex.getMessage());}
    }
    private void pasteWholeShape() {
        try {
            var shape=PolyShapeCodec.fromText(minecraft.keyboardHandler.getClipboard(),bounds);
            if (!acceptsVertexLimits(shape)) return;
            remember();loadDocument(shape,List.of());
        }catch(IllegalArgumentException ex){error=tr("error."+ex.getMessage());}
    }
    private void copySelectedVertices() {
        try {
            syncDocument();minecraft.keyboardHandler.setClipboard(PolyShapeCodec.copyVertices(document,selectedIds()));
            error=Component.empty();
        }catch(IllegalArgumentException ex){error=tr("error."+ex.getMessage());}
    }
    private void pasteVertices() {
        if(conflict){error=tr("error.changed");return;}
        try {
            String clipboard=minecraft.keyboardHandler.getClipboard();
            syncDocument();
            var copied=PolyShapeCodec.readVertices(clipboard,bounds);
            if(document.editableVertexCount()+copied.editableVertexCount()>vertexLimit())throw new IllegalArgumentException("paste_limit");
            var builder=document.toBuilder();Map<Integer,Integer> added=new LinkedHashMap<>();
            for(var v:copied.vertices())added.put(v.id(),builder.addVertex(v.type(),v.position()));
            for(var link:copied.connections())builder.pasteConnection(added.get(link.source()),added.get(link.target()));
            var shape=builder.build();
            if (!acceptsVertexLimits(shape)) return;
            remember();loadDocument(shape,List.copyOf(added.values()));
        }catch(IllegalArgumentException ex){
            String key=ex.getMessage();
            error="count".equals(key)||"paste_limit".equals(key)
                    ?tr("error.paste_limit",vertexLimit()):tr("error."+key);
        }
    }
    private void transform(boolean mirror,int axis) {
        if(waiting || conflict)return;
        try {
            validate();if(!valid && !document.manualMesh())return;
            var changed=document.transformPositions(p->mirror?VertexEditing.mirror(p,axis,bounds):VertexEditing.rotate(p,axis,hasShiftDown()?-1:1,bounds));
            if (!acceptsVertexLimits(changed)) return;
            if(!document.manualMesh())changed.compile();var selection=selectedIds();remember();loadDocument(changed,selection);
        }catch(IllegalArgumentException ex){error=tr("error."+ex.getMessage());}
    }
    void updateMovement(net.minecraft.client.player.Input input) {
        WorldEditorCamera.suppressPlayerInput(input);
    }
    boolean worldCameraActive() {return worldMode && camera.active();}
    @Override public Entity editorCamera() {return worldMode ? camera.entity() : null;}
    private void markDirty() {notice=Component.empty();dirty=true;changedAt=System.currentTimeMillis();updateSessionButtons();}
    private void validate() {
        dirty=false;
        boolean coordinatesValid=false;
        try {
            var parsed=Polyhedron.parseMeshPoints(text(),bounds);if(parsed.size()!=document.vertices().size())throw new IllegalArgumentException("format");
            var moved=documentWithPositions(parsed);
            if (moved!=document) updatePositions(moved.normalizeDrawnEdges());
            String vertexError = vertexLimitError(document);
            if (!vertexError.isEmpty()) throw new IllegalArgumentException(vertexError);
            coordinatesValid=true;
            compiled=document.compile();preview=compiled.geometry();valid=true;error=Component.empty();
        }
        catch(IllegalArgumentException ex){
            valid=false;error=tr("error."+ex.getMessage());
            if(coordinatesValid && (document.manualMesh() || document.lineMesh()))try {
                preview=document.draftSurface();compiled=new PolyShape.Compilation(preview,Set.of(),document.lineMesh()?document.pendingVertices():Map.of());
                Map<Long,Integer> edges=new HashMap<>();for(var t:document.baseFaces()){int[] p=t.indices();for(int i=0;i<3;i++){int a=p[i],b=p[(i+1)%3];long e=(long)Math.min(a,b)<<32|Math.max(a,b)&0xffffffffL;edges.merge(e,1,Integer::sum);}}
                long open=edges.values().stream().filter(n->n==1).count();
                error=open>0 || edges.isEmpty()?tr("draft_open",open):tr("draft_invalid");
            }catch(IllegalArgumentException ignored){/* Retain coordinates and show the validation error until repaired. */}
        }
        if(conflict)error=tr("error.changed");
        draftValidated(coordinatesValid ? document : null);
        updatePreview();
        expireOpenings();
        if(valid)clearOpenings();else if(showOpenings)updateOpenings();
        if(apply!=null)apply.active=!waiting && !conflict;
        updateSessionButtons();
    }
    private void clearOpenings(){showOpenings=false;openingsUntil=0;openingFaces=List.of();openingPoints=List.of();abnormalEdges=List.of();}
    private void expireOpenings() {
        if(showOpenings && net.minecraft.Util.getMillis()>=openingsUntil) {
            clearOpenings();if(error.equals(tr("openings_marked")))error=Component.empty();
        }
    }
    private void updateOpenings() {
        try {
            var vertices=document.vertices();Map<Integer,Integer> index=new HashMap<>();for(int i=0;i<vertices.size();i++)index.put(vertices.get(i).id(),i);
            openingPoints=vertices.stream().map(PolyShape.Vertex::position).toList();
            var faces=document.surfaceTriangles().stream().map(t->new Polyhedron.Triangle(index.get(t.a()),index.get(t.b()),index.get(t.c()))).toList();
            var issues=MeshOpenings.inspect(openingPoints,faces);
            openingPoints=issues.points();openingFaces=issues.faces();abnormalEdges=issues.edges();
            if(faces.isEmpty() && openingPoints.size()>=4)try {
                var hull=Polyhedron.of(openingPoints,bounds);var indices=hull.points().stream().map(openingPoints::indexOf).toList();
                openingFaces=hull.triangles().stream().map(t->new Polyhedron.Triangle(indices.get(t.a()),indices.get(t.b()),indices.get(t.c()))).toList();
            }catch(IllegalArgumentException empty){/* Flat point sets have no enclosing volume to highlight. */}
            if(!openingFaces.isEmpty()||!abnormalEdges.isEmpty())error=tr("openings_marked");
        }catch(IllegalArgumentException ex){openingFaces=List.of();}
    }
    private Polyhedron displayedPreview() {return dragSurface==null?preview:dragSurface;}
    private void updatePreview() {
        var geometry=displayedPreview();
        if(!menu.multiBlock() && minecraft.getBlockRenderer().getBlockModel(Copypoly.POLY.get().defaultBlockState()) instanceof PolyModel model)
            previewQuads=model.preview(geometry,material,minecraft.level,menu.pos,
                previewTarget!=null && previewTarget.connectedTextures(),draftDocument());
        setWorldPreview(worldMode && !conflict?geometry:null);
    }
    public void result(String message) {
        waiting=false;
        if(message.isEmpty()){onClose();return;}
        error=tr("error."+message);if(apply!=null)apply.active=!conflict;updateSessionButtons();
    }
    @Override public void tick() {
        super.tick();
        expireOpenings();
        if(minecraft.player==null || !minecraft.player.isAlive() || minecraft.player.isRemoved() || minecraft.player.containerMenu!=menu){onClose();return;}
        if(!menu.stillValid(minecraft.player)){onClose();return;}
        if(!minecraft.isWindowActive()){
            boolean restorePreview = endpointDrag != null && dragSurface != null;
            stopMouseAction();marquee.cancel();
            if (restorePreview) updatePreview();
        }
        if (worldMode && !camera.active()) {
            com.mojang.logging.LogUtils.getLogger().info("Polyhedron editor camera unavailable at {}; switching to preview editing", menu.pos);
            setWorldMode(false);
            notice = tr("camera_lost");
        }
        if(worldMode) {
            camera.tick(!faceSavePrompt.active() && !waiting && !(getFocused() instanceof EditBox)
                && !marquee.pending() && !panelDragging && !popupOpen && !rightPending
                && materialDrag.isEmpty() && !uvPanel.dragging()
                && (cameraMouse.active() || draggingVertex() || inCanvas(pointerX,pointerY)));
        }
        if (gizmo.dragging() || endpointDrag != null) {
            if (dragPreviewDirty) {
                dragPreviewDirty=false;
                try {
                    dragSurface=cornerPreview!=null ? cornerPreview.shape().draftSurface()
                        : Polyhedron.surface(dragPreview.points(),dragPreview.faces(),bounds);
                    updatePreview();
                } catch (IllegalArgumentException invalid) {
                    // The moving handles still show the draft when its surface cannot be drawn.
                }
            }
        } else if(dirty && System.currentTimeMillis()-changedAt>=160)validate();
        if(!conflict && !waiting && targetChanged()) {
            conflict=true;stopMouseAction();error=tr("error.changed");if(apply!=null)apply.active=false;setWorldPreview(null);updateSessionButtons();
        }
    }
    @Override public void render(GuiGraphics g,int mx,int my,float partial) {
        if(faceSavePrompt.active()){
            super.render(g,-1,-1,partial);
            clearTooltipForNextRenderPass();
            faceSavePrompt.render(g,mx,my,partial,width,height);
            return;
        }
        if (cameraMouse.active()) {
            super.render(g,-1,-1,partial);
            clearTooltipForNextRenderPass();
        } else {
            super.render(g,mx,my,partial);
            if (selectionMode==2 && !minimized) {
                drawMaterialBar(g,mx,my);
                if (uvVisible()) drawUvPanel(g,mx,my);
            }
        }
    }
    @Override public void renderBackground(GuiGraphics g,int mx,int my,float partial) {
        if(!worldMode)g.fillGradient(0,0,width,height,0xb0101820,0xd0101820);
        renderBg(g,partial,mx,my);
    }
    private void renderBg(GuiGraphics g,float partial,int mx,int my) {
        if (!cameraMouse.active()) {
            if (selectionMode==1 && mx>=0 && my>=0) {
                var window=minecraft.getWindow();
                pointerX=minecraft.mouseHandler.xpos()*width/window.getScreenWidth();
                pointerY=minecraft.mouseHandler.ypos()*height/window.getScreenHeight();
            } else {pointerX=mx;pointerY=my;}
        }
        if(worldMode){drawWorld(g);drawMarquee(g);}
        int panelHeight=worldMode && minimized?25:imageHeight;
        g.fill(leftPos,topPos,leftPos+imageWidth,topPos+panelHeight,0xf218252b);
        g.fill(leftPos,topPos,leftPos+imageWidth,topPos+25,0xff273c43);
        if (blueprints != null) g.enableScissor(leftPos+8,topPos+5,blueprints.getX()-4,topPos+25);
        g.drawString(font,menu.multiBlock()?title:worldMode?tr("world_title"):title,leftPos+12,topPos+9,0xffe3f2ec,false);
        if (blueprints != null) g.disableScissor();
        if(worldMode && minimized)return;
        g.drawString(font,tr("mode_selected",tr(selectionMode==0?"select_vertices":selectionMode==1?"select_edges":"select_faces"),selectionMode==1?selectedEdgeCount():selectionMode==2?selectedFaceCount():gizmo.selectedCount()),leftPos+10,topPos+73,0xffa6b4b9,false);
        int fieldWidth=(tableWidth-40)/3;
        if(!fieldIndices.isEmpty())for(int a=0;a<3;a++)g.drawString(font,""+"XYZ".charAt(a),leftPos+23+a*(fieldWidth+2),topPos+88,0xff94b5ad,false);
        else g.drawWordWrap(font,tr(selectionMode==0?"empty_selection":selectionMode==1?"empty_edge_selection":"empty_face_selection"),leftPos+10,topPos+88,tableWidth,0xffa6b4b9);
        if(!worldMode) {
            g.fill(previewX,topPos+30,previewX+previewWidth,topPos+imageHeight-64,0xff101c22);
            drawPreview(g);
            g.drawString(font,tr("count",document.editableVertexCount(),vertexLimit()),previewX+5,topPos+35,0xffa6c9bd,false);
            g.drawWordWrap(font,tr("drag"),previewX+5,topPos+imageHeight-91,previewWidth-10,0xffa6b4b9);
            g.drawString(font,tr("step",hasControlDown()?"0.1":"1"),previewX+5,topPos+imageHeight-55,0xffa6b4b9,false);
        }
        var status=error.getString().isEmpty()?notice:error;
        if (status.getString().isEmpty()) status=previewStatus();
        if(!status.getString().isEmpty()){g.enableScissor(leftPos+8,statusY,leftPos+tableWidth+12,statusY+20);g.drawWordWrap(font,status,leftPos+10,statusY,tableWidth,status==notice||waiting?0xffaacfc1:0xffffa599);g.disableScissor();}
    }
    private Vec3 rotate(Vec3 p) {
        double x=Math.cos(yaw)*p.x+Math.sin(yaw)*p.z,z=-Math.sin(yaw)*p.x+Math.cos(yaw)*p.z;
        return new Vec3(x,Math.cos(pitch)*p.y-Math.sin(pitch)*z,Math.sin(pitch)*p.y+Math.cos(pitch)*z);
    }
    private int selectedFaceCount(){var regions=materialRegions();Set<Set<Integer>> patches=Collections.newSetFromMap(new IdentityHashMap<>());for(int face:selectedFaces)if(face<regions.size())patches.add(regions.patch(face));return patches.size();}
    private Vec3 project(Vec3 p) {
        Vec3 r=rotate(p.subtract(center));double scale=Math.min(previewWidth-30,imageHeight-125)*.42*zoom/span;
        return new Vec3(previewX+previewWidth*.5+r.x*scale,topPos+30+(imageHeight-94)*.5-r.y*scale,r.z);
    }
    private record PreviewQuad(MaterialPreview material,BakedQuad source,Vec3[] points,double depth,boolean reverse) {}
    private boolean translucentDraft() { return menu.multiBlock() && !groupTextures; }

    private void drawPreview(GuiGraphics g) {
        g.enableScissor(previewX,topPos+47,previewX+previewWidth,topPos+imageHeight-104);
        if (!translucentDraft()) drawPreviewMaterials(g);
        var top=topology();
        var projected=top.faces.stream().map(t->Arrays.stream(t.indices()).mapToObj(id->editProject(previewPoint(top,id))).toArray(Vec3[]::new)).toList();
        overlay.preview(g,width,height,projected);
        if (translucentDraft()) drawTranslucentDraft(g,projected);
        drawOpeningFaces(g);drawDraftAnnotations(g);drawEditingPoints(g);
        drawMarquee(g);
        g.disableScissor();
    }

    private void drawPreviewMaterials(GuiGraphics g) {
        List<PreviewQuad> sorted=new ArrayList<>();
        var geometry=displayedPreview();
        for (var batch : previewMaterials(geometry)) for (BakedQuad q : batch.quads()) {
            int[] data=q.getVertices();int stride=data.length/4;Vec3[] p=new Vec3[4];double depth=0;
            for(int i=0;i<4;i++){p[i]=project(new Vec3(Float.intBitsToFloat(data[i*stride]),Float.intBitsToFloat(data[i*stride+1]),Float.intBitsToFloat(data[i*stride+2])).add(batch.offset()));depth+=p[i].z;}
            // Screen Y is inverted; clockwise screen triangles face the viewer.
            double winding=(p[1].x-p[0].x)*(p[2].y-p[0].y)-(p[1].y-p[0].y)*(p[2].x-p[0].x);
            if (geometry.closed() && winding>=0) continue;
            // The single-block model already supplies reverse quads for open faces.
            sorted.add(new PreviewQuad(batch,q,p,depth/4,menu.multiBlock() && !geometry.closed() && winding>0));
        }
        sorted.sort(Comparator.comparingDouble(PreviewQuad::depth));
        g.flush();
        for(PreviewQuad quad:sorted) {
            int[] data=quad.source.getVertices();int stride=data.length/4;
            int stored=data[3];
            int tint=quad.source.isTinted()?minecraft.getBlockColors().getColor(quad.material.material(),minecraft.level,quad.material.pos(),quad.source.getTintIndex()):((stored&255)<<16)|(stored&0xff00)|((stored>>>16)&255);
            float shade=.68f+.32f*Math.max(0,(float)rotate(Vec3.atLowerCornerOf(quad.source.getDirection().getNormal())).z);
            int color=0xff000000 | ((int)(((tint>>16)&255)*shade)<<16) | ((int)(((tint>>8)&255)*shade)<<8) | (int)((tint&255)*shade);
            VertexConsumer v=g.bufferSource().getBuffer(RenderType.text(TextureAtlas.LOCATION_BLOCKS));
            for (int i=0;i<4;i++) {
                int n=quad.reverse?3-i:i;
                v.addVertex(g.pose().last().pose(),(float)quad.points[n].x,(float)quad.points[n].y,0)
                    .setColor(color).setUv(Float.intBitsToFloat(data[n*stride+4]),Float.intBitsToFloat(data[n*stride+5])).setLight(LightTexture.FULL_BRIGHT);
            }
        }
        g.flush();
    }
    private static void line(GuiGraphics g,Vec3 a,Vec3 b,int color) {
        PolyGizmo.line(g,a,b,color,1);
    }
    private List<Polyhedron.Point> draftPoints() {
        if(dragPreview!=null)return dragPreview.points();
        try{return Polyhedron.parseMeshPoints(text(),bounds);}catch(IllegalArgumentException ex){return List.of();}
    }
    public void captureWorldView(Matrix4f view,Matrix4f projection,Vec3 camera,float partialTick) {
        if (!worldMode) return;
        var transform=blockTransform(partialTick);
        if (!conflict && !translucentDraft()) renderWorldDraft(displayedPreview(),view,transform,camera);
        worldView=new EditorWorldProjection(view,projection,camera,width,height,transform);
        overlay.capture(width,height,projection);
    }
    private Vec3 editProject(Vec3 local) {
        if (!worldMode) {
            Vec3 p = project(local);
            // The overlay uses clip-space depth. Rotation keeps the centered bounds
            // within half their diagonal, which is smaller than the longest side.
            return new Vec3(p.x, p.y, -p.z / span);
        }
        return worldView==null?null:worldView.project(local);
    }
    private EditorAxisHandles axisHandles(Vec3 origin) {
        double pixel = SmoothOverlay.pixel();
        if (worldMode) return worldView == null ? null : worldView.axisHandles(origin, pixel);
        return EditorAxisHandles.layout(project(origin), axis -> {
            Vec3 direction = rotate(PolyGizmo.axis(axis));
            return new Vec3(direction.x, -direction.y, 0);
        }, pixel);
    }
    private PolyGizmo.AxisCoordinate axisMapper() {
        if(!worldMode)return (x,y,origin,axis)->{
            Vec3 a=project(origin),b=project(origin.add(PolyGizmo.axis(axis).scale(1/16.0)));
            double dx=b.x-a.x,dy=b.y-a.y;
            return ((x-a.x)*dx+(y-a.y)*dy)/(dx*dx+dy*dy);
        };
        // Read the latest frame while dragging: a structure can move or rotate
        // between mouse events, so the click-time world transform must not be frozen.
        return (x,y,origin,axis)->worldView==null?Double.NaN:worldView.axisCoordinate(x,y,origin,axis);
    }
    private void drawWorld(GuiGraphics g) {
        if(!conflict) {
            var top=topology();
            var projected=top.faces.stream().map(t->Arrays.stream(t.indices()).mapToObj(id->editProject(previewPoint(top,id))).toArray(Vec3[]::new)).toList();
            overlay.occlude(g,projected);
            if (translucentDraft()) drawTranslucentDraft(g,projected);
            drawOpeningFaces(g);
            drawDraftAnnotations(g);
            drawEditingPoints(g);
        }
        Component status=tr("world_help");
        int hudLeft=!minimized && leftPos<width/2?leftPos+imageWidth+10:10;
        int hudRight=!minimized && leftPos>=width/2?leftPos-10:width-10;
        int helpWidth=Math.max(60,hudRight-hudLeft);
        int lines=font.split(status,helpWidth).size(),y=height-52-lines*10;
        g.fill(hudLeft-5,y-4,hudLeft+helpWidth+5,height-46,0xb0101c22);
        g.drawWordWrap(font,status,hudLeft,y,helpWidth,0xffd3e7e2);
        Component info=tr("count",document.editableVertexCount(),vertexLimit()).copy().append("  ·  ").append(tr("step",hasControlDown()?"0.1":"1"));
        info=info.copy().append("  ·  ").append(tr("move_speed",camera.speedPercent()));
        if(menu.multiBlock())info=info.copy().append("  ·  ").append(tr("multi_blocks",editingBlockCount()));
        var layoutStatus=previewStatus();
        if(!layoutStatus.getString().isEmpty())info=info.copy().append("  ·  ").append(layoutStatus);
        if(gizmo.selectedCount()>0)info=info.copy().append("  ·  ").append(tr("selection",gizmo.selectedCount()));
        if(gizmo.selected>=0 && gizmo.selected<rows.size())info=info.copy().append("  #"+(gizmo.selected+1)+"  "+String.join(", ",rows.get(gizmo.selected)));
        int infoLines=font.split(info,helpWidth).size();
        g.drawWordWrap(font,info,hudLeft,y-8-infoLines*10,helpWidth,0xffffdc8b);
    }
    private void drawTranslucentDraft(GuiGraphics g,List<Vec3[]> projected) {
        if (!overlay.begin(g,false)) return;
        for (var triangle : projected)
            overlay.face(g,triangle[0],triangle[1],triangle[2],0xc54e6972);
        g.flush();
    }

    protected final void drawLayoutMarkers(GuiGraphics g,List<List<Vec3>> outside,List<BlockPos> removing) {
        if (!outside.isEmpty() && overlay.begin(g,false)) {
            for (var face : outside) overlay.face(g,editProject(face.get(0)),editProject(face.get(1)),editProject(face.get(2)),0xaaff5050);
            g.flush();
        }
        if (!removing.isEmpty() && overlay.begin(g,true)) {
            for (var cell : removing) {
                var origin = Vec3.atLowerCornerOf(cell);
                for (int corner=0;corner<8;corner++) {
                    var from = origin.add(corner&1,(corner>>1)&1,(corner>>2)&1);
                    var a = editProject(from);
                    if ((corner&1)==0) overlay.line(g,a,editProject(from.add(1,0,0)),0xffee914d,false,1.5);
                    if ((corner&2)==0) overlay.line(g,a,editProject(from.add(0,1,0)),0xffee914d,false,1.5);
                    if ((corner&4)==0) overlay.line(g,a,editProject(from.add(0,0,1)),0xffee914d,false,1.5);
                }
            }
            g.flush();
        }
    }
    private void drawEditingPoints(GuiGraphics g) {
        var top=topology();
        if(overlay.begin(g,false)){
            if (!selectedFaces.isEmpty()) {
                var regions=materialRegions();
                for(int i:selectedFaces) if(i<regions.size()){
                    var polygon=regions.vertices(i,id -> previewPoint(top,id)).stream().map(this::editProject).toList();
                    for (int j=1; j+1<polygon.size(); j++)
                        overlay.face(g,polygon.getFirst(),polygon.get(j),polygon.get(j+1),0x666acbff);
                }
            }
            g.flush();
        }
        if(overlay.begin(g,xray)){
            var displayed=cornerPreview==null ? document : cornerPreview.shape();
            Set<PolyShape.Connection> pending=new HashSet<>();
            for (var edge : document.lineMesh() ? document.pendingConnections() : document.connections()) {
                if (document.lineMesh() || compiled.pending().containsKey(edge.source()))
                    pending.add(PolyEditorTopology.edge(edge.source(),edge.target()));
            }
            for (var run : top.edgeRuns) {
                var a = editProject(previewPoint(top,run.start()));
                var b = editProject(previewPoint(top,run.end()));
                var first = run.edges().getFirst();
                boolean selected=selectedConnections.containsAll(run.edges());
                boolean uniform=selected || run.edges().stream().noneMatch(selectedConnections::contains);
                boolean whole=run.edges().stream().allMatch(edge -> top.wireSpans(edge).getFirst().full());
                if (whole && (run.edges().size()==1 || dragPreview==null && uniform && a!=null && b!=null)) {
                    drawEditingEdge(g,a,b,top.isGuide(first),selected,pending.contains(first));
                } else {
                    for (var edge : run.edges()) {
                        var start=previewPoint(top,edge.source());
                        var end=previewPoint(top,edge.target());
                        for (var span : top.wireSpans(edge))
                            drawEditingEdge(g,editProject(start.lerp(end,span.from())),editProject(start.lerp(end,span.to())),
                                top.isGuide(edge),selectedConnections.contains(edge),pending.contains(edge));
                    }
                }
            }
            if (selectionMode!=0) for (var stroke : displayed.materials().strokes()) {
                boolean selected=selectedStrokes.contains(stroke.id());
                drawMaterialLine(g,top,stroke.sections(),selected ? SELECTED_MATERIAL_LINE : MATERIAL_LINE,selected);
            }
            if(selectionMode==0)for(int i=0;i<document.vertices().size();i++){var v=document.vertices().get(i);if(v.type().editable())overlay.point(g,editProject(previewPoint(top,v.id())),v.type()==VertexType.CUSTOM?0xffcf96ff:0xffffdc8b,gizmo.isSelected(i),gizmo.selected==i,compiled.pending().containsKey(v.id()));}g.flush();
        }
        if (selectionMode==1 && !waiting && !conflict && !cameraMouse.active()) {
            boolean overCanvas=inCanvas(pointerX,pointerY);
            var stroke=overCanvas && endpointDrag==null ? pickStroke(pointerX,pointerY) : null;
            var endpoint=endpointDrag!=null ? endpointDrag.endpoint()
                : overCanvas && lineStart==null && stroke==null ? lineEndpointAt(pointerX,pointerY) : null;
            var origin=lineStart==null ? null : editProject(lineStart.position(top));
            var snap=overCanvas && endpoint==null ? snappedMaterialLine(pointerX,pointerY,stroke) : null;
            var point=endpoint!=null ? editProject(previewPoint(top,cornerPreview==null ? endpoint.vertex() : cornerPreview.vertex()))
                : snap==null ? null : editProject(snap.point().position(top));
            boolean visible=point!=null && inCanvas(point.x,point.y) && (xray || overlay.pointVisible(point));
            if ((origin!=null || visible) && overlay.begin(g,xray)) {
                if (origin!=null) overlay.point(g,origin,MATERIAL_LINE,true,false,false);
                if (visible) overlay.point(g,point,endpoint!=null ? 0xfff3c6ff : SELECTED_MATERIAL_LINE,false,false,false);
                if (origin!=null && snap!=null && visible) drawMaterialLine(g,top,lineRoute(top,lineStart,snap.point()),MATERIAL_LINE,true);
                g.flush();
            }
            if (visible && snap!=null) drawSnapDistance(g,point,snap);
        }
        if (handlesVisible()) gizmo.drawAxes(g, font, draftPoints(), this::axisHandles);
    }

    private void drawMaterialLine(GuiGraphics g,PolyEditorTopology top,List<SurfaceMaterials.Section> sections,int color,boolean selected) {
        for (var section : sections) {
            var a=section.start().position(section.face(),id -> previewPoint(top,id));
            var b=section.end().position(section.face(),id -> previewPoint(top,id));
            overlay.line(g,editProject(a),editProject(b),color,selected,2);
        }
    }

    private void drawEditingEdge(GuiGraphics g,Vec3 a,Vec3 b,boolean drawn,boolean selected,boolean pending) {
        int color=selected ? 0xffffec86 : drawn ? 0xffcf96ff : 0xffa4d4c3;
        if (pending && a!=null && b!=null) {
            int steps=Math.max(1,Math.min(512,(int)Math.ceil(Math.hypot(b.x-a.x,b.y-a.y)/(6*SmoothOverlay.pixel()))));
            for (int i=0;i<steps;i+=2)
                overlay.line(g,a.lerp(b,(double)i/steps),a.lerp(b,(double)Math.min(i+1,steps)/steps),color,selected,1.5);
        } else {
            overlay.line(g,a,b,color,selected,1.5);
        }
    }
    private boolean handlesVisible(){return axesVisible && pressedVertex<0 && pressedEdge==null && pressedStroke==null && lineStart==null && endpointDrag==null && !marquee.active() && !uvVisible();}
    private boolean draggingVertex(){return gizmo.dragging() || endpointDrag!=null || pressedVertex>=0&&!marquee.pending();}

    private void drawSnapDistance(GuiGraphics g,Vec3 point,EditorLineCut.SnappedPoint snap) {
        var label=tr("edge_snap_distance",VertexEditing.format(snap.distancePixels()),VertexEditing.format(snap.lengthPixels()));
        int labelWidth=font.width(label);
        int left=worldMode ? 3 : previewX+3;
        int right=(worldMode ? width : previewX+previewWidth)-labelWidth-3;
        int topY=worldMode ? 3 : topPos+50;
        int bottom=(worldMode ? height : topPos+imageHeight-104)-font.lineHeight-3;
        int x=Math.clamp((int)Math.round(point.x)+9,left,Math.max(left,right));
        int y=Math.clamp((int)Math.round(point.y)-font.lineHeight-6,topY,Math.max(topY,bottom));
        if (worldMode && (!inCanvas(x,y) || !inCanvas(x+labelWidth,y+font.lineHeight)))
            x=Math.clamp((int)Math.round(point.x)-labelWidth-9,left,Math.max(left,right));
        g.fill(x-3,y-2,x+labelWidth+3,y+font.lineHeight+2,0xe818252b);
        g.drawString(font,label,x,y,0xffffe99c,false);
    }

    private PolyEditorTopology.WireSpan pickWire(double x,double y) {
        return topology().pickEdge(x,y,this::editProject,p -> xray || overlay.pointVisible(p),Math.max(5,9*SmoothOverlay.pixel()));
    }

    private record StrokeHit(SurfaceMaterials.Stroke stroke,SurfaceMaterials.Section section,double fraction) {}

    private StrokeHit pickStroke(double x,double y) {
        if (document.materials().strokes().isEmpty()) return null;
        var top=topology();
        var ray=editRay(x,y);
        if (ray==null) return null;
        double best=Math.max(5,9*SmoothOverlay.pixel());
        double depth=Double.POSITIVE_INFINITY;
        StrokeHit hit=null;
        for (var stroke : document.materials().strokes()) for (var section : stroke.sections()) {
            var start=section.start().position(section.face(),top::point);
            var end=section.end().position(section.face(),top::point);
            var a=editProject(start);
            var b=editProject(end);
            if (a==null || b==null) continue;
            double dx=b.x-a.x,dy=b.y-a.y;
            double length=dx*dx+dy*dy;
            if (length<1e-12) continue;
            double t=Math.clamp(((x-a.x)*dx+(y-a.y)*dy)/length,0,1);
            var p=a.lerp(b,t);
            double distance=Math.hypot(x-p.x,y-p.y);
            if (distance>best || distance==best && p.z>=depth || !xray && !overlay.pointVisible(p)) continue;
            var line=end.subtract(start);
            var delta=ray.origin().subtract(start);
            double slope=line.dot(ray.direction());
            double denominator=line.lengthSqr()-slope*slope;
            if (denominator>1e-14) t=Math.clamp((line.dot(delta)-slope*ray.direction().dot(delta))/denominator,0,1);
            best=distance;
            depth=p.z;
            hit=new StrokeHit(stroke,section,t);
        }
        return hit;
    }

    private EditorLineCut.SnappedPoint snappedMaterialLine(double x,double y,StrokeHit hit) {
        var top=topology();
        boolean fine=hasControlDown();
        if (hit!=null) {
            var snap=EditorLineCut.snapStroke(top,hit.stroke(),hit.section(),hit.fraction(),fine);
            if (snap!=null) return snap;
        }
        var ray=editRay(x,y);
        if (ray==null) return null;
        var wire=pickWire(x,y);
        return wire==null ? null : EditorLineCut.SnappedPoint.onEdge(top,EditorLineCut.anchorWire(top,wire,ray,fine));
    }

    private void selectStroke(UUID stroke,boolean multiple) {
        selectedFaces.clear();
        selectedConnections.clear();
        selectedConnection=null;
        if (!multiple) selectedStrokes.clear();
        if (!selectedStrokes.add(stroke)) selectedStrokes.remove(stroke);
        gizmo.clearSelection();
        rebuild();
    }

    private EditorLineEndpoint lineEndpointAt(double x, double y) {
        var top = topology();
        double distance = Math.max(5, 9*SmoothOverlay.pixel());
        double depth = Double.POSITIVE_INFINITY;
        EditorLineEndpoint closest = null;
        for (var endpoint : top.lineEndpoints()) {
            var point = editProject(top.point(endpoint.vertex()));
            if (point == null || !inCanvas(point.x,point.y)) continue;
            double offset = Math.hypot(point.x-x,point.y-y);
            if (offset > distance || offset == distance && point.z >= depth || !xray && !overlay.pointVisible(point)) continue;
            closest = endpoint;
            distance = offset;
            depth = point.z;
        }
        return closest;
    }

    private void dragLineEndpoint(double x, double y) {
        var drag = endpointDrag;
        if (!endpointDragMoved && Math.hypot(x-drag.x(),y-drag.y()) <= 3*SmoothOverlay.pixel()) return;
        if (!endpointDragMoved) {
            endpointDragMoved=true;
            cancelLine();
        }
        var ray = editRay(x+drag.offsetX(),y+drag.offsetY());
        if (ray==null) return;
        if (drag.endpoint().slidesCorner()) {
            var changed=drag.endpoint().moveCorner(document,ray,hasControlDown());
            if (changed!=null && !changed.equals(cornerPreview)) {
                cornerPreview=changed;
                dragPreviewDirty=true;
            }
            return;
        }
        var top = topology();
        if (dragPreview == null) {
            dragPreview = new AxisDragPreview(new ArrayList<>(draftPoints()),top.indexedFaces());
        }
        var position = drag.endpoint().position(ray,hasControlDown());
        if (position == null) return;
        drag.endpoint().move(document,position).forEach((id,point) -> {
            if (!dragPreview.points().set(top.index(id),point).equals(point)) dragPreviewDirty = true;
        });
    }

    private void releaseLineEndpoint() {
        if (!endpointDragMoved) {
            var anchor=endpointDrag.endpoint().anchor();
            endpointDrag = null;
            clickCut(EditorLineCut.CutPoint.onEdge(anchor));
            return;
        }
        var corner=cornerPreview;
        var points=dragPreview==null ? null : dragPreview.points();
        stopMouseAction();
        updatePreview();
        try {
            var changed=corner!=null ? corner.shape() : points!=null ? documentWithPositions(points) : document;
            if (changed.equals(document)) return;
            if (valid) changed.compile();
            if (!acceptsVertexLimits(changed)) return;
            remember();
            loadDocument(changed,List.of());
        } catch (IllegalArgumentException invalid) {
            error = tr("error."+invalid.getMessage());
        }
    }

    private void clickCut(EditorLineCut.CutPoint anchor) {
        if (anchor==null) cancelLine();
        else if (lineStart==null) {lineStart=anchor;error=Component.empty();}
        else cutLine(lineStart,anchor);
    }

    private void cutLine(EditorLineCut.CutPoint source, EditorLineCut.CutPoint target) {
        try {
            var top=topology();
            if (source.position(top).distanceToSqr(target.position(top))<1e-14) { cancelLine();return; }
            var sections=lineRoute(top,source,target);
            if (sections.isEmpty()) throw new IllegalArgumentException("line_crossing");
            var layer=document.materials();
            var strokes=new ArrayList<>(layer.strokes());
            if (strokes.stream().anyMatch(stroke -> sameLine(stroke.sections(),sections))) { cancelLine();return; }
            strokes.add(new SurfaceMaterials.Stroke(UUID.randomUUID(),sections));
            var changed=document.withMaterials(new SurfaceMaterials(strokes,layer.paints()));
            var regions=new EditorMaterialRegions(top,strokes);
            if (regions.overLimit()) throw new IllegalArgumentException("multi_complex");
            remember();
            cancelLine();
            selectedFaces.clear();
            selectedConnections.clear();
            selectedStrokes.clear();
            selectedConnection=null;
            gizmo.clearSelection();
            error=Component.empty();
            applyFaceStyles(changed);
            cachedMaterialRegions=regions;
            rebuild();
        } catch (IllegalArgumentException ex) { error=tr("error."+ex.getMessage()); }
    }

    private static boolean sameLine(List<SurfaceMaterials.Section> first,List<SurfaceMaterials.Section> second) {
        if (first.equals(second)) return true;
        return first.equals(second.reversed().stream().map(s -> new SurfaceMaterials.Section(s.face(),s.end(),s.start())).toList());
    }

    private List<SurfaceMaterials.Section> lineRoute(PolyEditorTopology top,EditorLineCut.CutPoint source,EditorLineCut.CutPoint target) {
        var projected=editProject(source.position(top));
        var ray=projected==null ? null : editRay(projected.x,projected.y);
        if(ray==null)return List.of();
        var prior=cachedLineRoute;
        if(prior!=null && prior.topology==top && prior.source.equals(source) && prior.target.equals(target)
                && prior.direction.equals(ray.direction()))return prior.sections;
        var cuts=EditorLineCut.materialRoute(top,source,target,ray.direction(),this::editProject);
        cachedLineRoute=new LineRoute(top,source,target,ray.direction(),cuts);
        return cuts;
    }
    private void drawOpeningFaces(GuiGraphics g) {
        if(!showOpenings || conflict)return;
        for(var edge:abnormalEdges){
            Vec3 a=editProject(PolyGizmo.position(edge.a())),b=editProject(PolyGizmo.position(edge.b()));
            if(a!=null&&b!=null)SmoothOverlay.line(g,a,b,0xddff4343,3*SmoothOverlay.pixel());
        }
        for(var t:openingFaces) {
            Vec3 a=editProject(PolyGizmo.position(openingPoints.get(t.a()))),b=editProject(PolyGizmo.position(openingPoints.get(t.b()))),c=editProject(PolyGizmo.position(openingPoints.get(t.c())));
            if(a==null || b==null || c==null)continue;
            SmoothOverlay.triangle(g,a.x,a.y,b.x,b.y,c.x,c.y,0x88ff4343);
            for(var e:new Vec3[][]{{a,b},{b,c},{c,a}})SmoothOverlay.line(g,e[0],e[1],0xddff6868,2*SmoothOverlay.pixel());
        }
    }
    private EditorWorldProjection.Ray editRay(double x,double y) {
        EditorWorldProjection.Ray ray;
        if(worldMode){if(worldView==null)return null;ray=worldView.ray(x,y);}
        else {
            double scale=Math.min(previewWidth-30,imageHeight-125)*.42*zoom/span;
            Vec3 origin=new Vec3((x-previewX-previewWidth*.5)/scale,-(y-topPos-30-(imageHeight-94)*.5)/scale,span+1);
            ray=new EditorWorldProjection.Ray(unrotate(origin).add(center),unrotate(new Vec3(0,0,-1)));
        }
        return ray;
    }
    private Polyhedron.Point surfaceHit(double x,double y) {
        var ray=editRay(x,y);if(ray==null)return null;
        var point=EditorSurfacePicking.hit(preview,ray.origin(),ray.direction(),hasControlDown());
        // An empty/open mesh can still add vertices inside the target block's bounds.
        return point==null && document.manualMesh()?EditorSurfacePicking.hit(editBox,ray.origin(),ray.direction(),hasControlDown()):point;
    }
    private boolean pickFace(double x,double y,boolean multiple) {
        int hit=faceAt(x,y);
        selectedConnection=null;selectedConnections.clear();selectedStrokes.clear();
        if(!multiple)selectedFaces.clear();
        if(hit>=0) {
            var patch=hasShiftDown() ? Set.of(hit) : materialRegions().patch(hit);
            if(multiple && selectedFaces.containsAll(patch))selectedFaces.removeAll(patch);else selectedFaces.addAll(patch);
        }
        selectFaceControls();
        page=0;rebuild();return hit>=0;
    }

    private void selectFaceControls() {
        var top=topology();
        Set<Integer> ids=new LinkedHashSet<>();
        for(int face:materialRegions().wholeFaces(selectedFaces))
            for(int id:top.faces.get(face).indices()) ids.add(top.index(id));
        if(facePicking)gizmo.replaceSelection(ids);else gizmo.clearSelection();
    }

    private boolean uvVisible() { return showUv && selectionMode==2 && !selectedFaces.isEmpty() && !minimized; }

    private int materialBarLeft() { return width/2-MATERIAL_BAR_WIDTH/2; }
    // One pixel inside the vanilla hotbar frame, which starts 22 pixels from the bottom.
    private int materialBarTop() { return height-MATERIAL_SLOT_SIZE-1; }

    private int materialSlot(double x, double y) {
        int left=materialBarLeft(), top=materialBarTop();
        return x>=left && x<left+MATERIAL_BAR_WIDTH && y>=top && y<top+MATERIAL_SLOT_SIZE
            ? (int)((x-left)/MATERIAL_SLOT_SIZE) : -1;
    }

    private void drawMaterialBar(GuiGraphics g,int mx,int my) {
        int left=materialBarLeft(), top=materialBarTop();
        int hovered=materialSlot(mx,my);
        g.fill(left-1,top-1,left+MATERIAL_BAR_WIDTH+1,top+MATERIAL_SLOT_SIZE+1,0xea16272d);
        for (int i=0;i<Inventory.getSelectionSize();i++) {
            int x=left+i*MATERIAL_SLOT_SIZE;
            var stack=inventory.getItem(i);
            g.renderOutline(x,top,MATERIAL_SLOT_SIZE,MATERIAL_SLOT_SIZE,i==hovered && stack.getItem() instanceof BlockItem ? 0xffffdc8b : 0xff51646a);
            g.renderItem(stack,x+2,top+2);
            g.renderItemDecorations(font,stack,x+2,top+2);
        }
        if (!materialDrag.isEmpty()) g.renderItem(materialDrag,mx-8,my-8);
        else if (hovered>=0 && inventory.getItem(hovered).getItem() instanceof BlockItem)
            g.renderTooltip(font,tr("paint_face_help"),mx,my);
    }

    private void drawUvPanel(GuiGraphics g, int mouseX, int mouseY) {
        uvPanel.layout(font,width,height,leftPos<width/2);
        Map<FaceTileKey,PolyModel.FaceTile> tiles=new HashMap<>();
        var styles=selectedFaceStyles(tiles);
        if (styles.isEmpty()) return;
        int first=materialRegions().sourceFace(selectedFaces.iterator().next());
        var style=styles.values().iterator().next();
        var sprite=faceTile(first,style.material(),tiles).sprite();
        uvPanel.render(g,font,sprite,styles,mouseX,mouseY,hasShiftDown());
    }

    private Direction faceDirection(int index) {
        var top=topology();
        var face=top.faces.get(index);
        var normal=top.point(face.b()).subtract(top.point(face.a())).cross(top.point(face.c()).subtract(top.point(face.a())));
        return Direction.getNearest(normal.x,normal.y,normal.z);
    }

    protected BlockState defaultFaceMaterial(int index) { return material; }

    protected BlockPos faceCell(int index) {
        if (!menu.multiBlock()) return BlockPos.ZERO;
        var inward=Vec3.atLowerCornerOf(faceDirection(index).getNormal()).scale(-1e-6);
        return BlockPos.containing(faceCenter(index).add(inward));
    }

    protected Vec3 faceCenter(int index) {
        var top=topology();
        var face=top.faces.get(index);
        return top.point(face.a()).add(top.point(face.b())).add(top.point(face.c())).scale(1.0/3);
    }

    private record FaceTileKey(BlockState material, Direction side, long seed) {}

    private PolyModel.FaceTile faceTile(int index, ResourceLocation id, Map<FaceTileKey,PolyModel.FaceTile> tiles) {
        var state=PolyModel.faceMaterial(id,defaultFaceMaterial(index));
        var key=new FaceTileKey(state,faceDirection(index),state.getSeed(editOrigin().offset(faceCell(index))));
        return tiles.computeIfAbsent(key,k -> PolyModel.faceTile(k.material,k.side,k.seed));
    }

    private FaceAppearance faceStyle(int index, Map<FaceTileKey,PolyModel.FaceTile> tiles) {
        var top=topology();
        var face=top.faces.get(index);
        var existing=document.legacyAppearance(face);
        if (existing!=null) return existing;
        var side=faceDirection(index);
        var offset=Vec3.atLowerCornerOf(faceCell(index));
        var tile=faceTile(index,null,tiles);
        var key=FaceAppearance.key(face);
        return new FaceAppearance(null,tile.uv(top.point(key.a()).subtract(offset),side),
            tile.uv(top.point(key.b()).subtract(offset),side),tile.uv(top.point(key.c()).subtract(offset),side));
    }

    private Map<Polyhedron.Triangle,FaceAppearance> selectedFaceStyles(Map<FaceTileKey,PolyModel.FaceTile> tiles) {
        return selectedUvEdit(tiles).faces();
    }

    private UvEdit selectedUvEdit(Map<FaceTileKey,PolyModel.FaceTile> tiles) {
        if (selectedUvEdit==null || selectedUvEdit.shape()!=document || !selectedUvEdit.selection().equals(selectedFaces))
            selectedUvEdit=faceStyles(selectedFaces,tiles);
        return selectedUvEdit;
    }

    private UvEdit faceStyles(Set<Integer> selection,Map<FaceTileKey,PolyModel.FaceTile> tiles) {
        var regions=materialRegions();
        Map<List<Integer>,Integer> vertexIds=new HashMap<>();
        int[] next={1_000_001};
        Map<Polyhedron.Triangle,FaceAppearance> styles=new LinkedHashMap<>();
        Map<Polyhedron.Triangle,SurfaceMaterials.Tile> anchors=new LinkedHashMap<>();
        Map<Polyhedron.Triangle,Integer> pieces=new LinkedHashMap<>();
        Map<Integer,EditorMaterialRegions.UvRegion> mappings=new LinkedHashMap<>();
        for (int index : selection) {
            if (index>=regions.size()) continue;
            var base=faceStyle(regions.sourceFace(index),tiles);
            var region=regions.uvRegion(index,base,document.materials().paints());
            mappings.put(index,region);
            for (var paint : region.controls()) {
                var tile=paint.tile();
                var ids=tile.corners().stream().map(point -> {
                    var key=new ArrayList<Integer>(6);
                    for (int id : tile.face().indices()) {
                        int weight=point.weight(tile.face(),id);
                        if (weight!=0) { key.add(id);key.add(weight); }
                    }
                    return key.size()==2 ? key.getFirst() : vertexIds.computeIfAbsent(key,ignored -> next[0]++);
                }).toList();
                var key=new Polyhedron.Triangle(ids.get(0),ids.get(1),ids.get(2));
                styles.put(key,paint.appearance());
                anchors.put(key,tile);
                pieces.put(key,index);
            }
        }
        return new UvEdit(document,Set.copyOf(selection),styles,anchors,pieces,mappings);
    }

    private void applyStyleEdit(UvEdit edit, BiFunction<Polyhedron.Triangle,FaceAppearance,FaceAppearance> transform,
                                boolean dragging,boolean reset) {
        try {
            var edited=new LinkedHashMap<Integer,List<SurfaceMaterials.Paint>>();
            var affected=new LinkedHashSet<Integer>();
            for (var entry : edit.faces().entrySet()) {
                var key=entry.getKey();
                var piece=edit.pieces().get(key);
                var paint=new SurfaceMaterials.Paint(edit.tiles().get(key),entry.getValue());
                var updated=reset ? edit.regions().get(piece).defaultUv(paint)
                    : new SurfaceMaterials.Paint(paint.tile(),transform.apply(key,paint.appearance()));
                if (reset || !updated.equals(paint)) affected.add(piece);
                edited.computeIfAbsent(piece,unused -> new ArrayList<>()).add(updated);
            }
            var paints=new ArrayList<SurfaceMaterials.Paint>();
            for (int piece : affected) paints.addAll(edit.regions().get(piece).remap(edited.get(piece)));
            saveFaceStyles(edit,affected,paints,dragging);
        } catch (IllegalArgumentException rejected) {
            error=tr("error."+rejected.getMessage());
        }
    }

    private void saveFaceStyles(UvEdit edit,Set<Integer> affected,List<SurfaceMaterials.Paint> paints,boolean dragging) {
        var regions=materialRegions();
        var wholeFaces=new HashSet<Polyhedron.Triangle>();
        for (int face : regions.fullySelectedFaces(affected))
            wholeFaces.add(FaceAppearance.key(topology().faces.get(face)));
        var covered=new HashSet<SurfaceMaterials.Tile>();
        for (int piece : affected) covered.addAll(edit.regions().get(piece).containedTiles());
        var changed=edit.shape().withMaterials(edit.shape().materials().withPaint(paints,wholeFaces,covered));
        if (changed.equals(document)) return;
        if (!dragging || !dragCheckpoint) remember();
        if (dragging) dragCheckpoint=true;
        error=Component.empty();
        applyFaceStyles(changed);
    }

    private void beginUvDrag(double x, double y, boolean resize) {
        var edit=selectedUvEdit(new HashMap<>());
        if (uvPanel.begin(edit.faces(),x,y,resize)) {
            uvEdit=edit;
            dragCheckpoint=false;
        }
    }

    private void applyUvCommand(UnaryOperator<FaceAppearance.Uv> command) {
        try {
            var edit=selectedUvEdit(new HashMap<>());
            var paints=new ArrayList<SurfaceMaterials.Paint>();
            for (var region : edit.regions().values()) paints.addAll(region.transformUv(command));
            saveFaceStyles(edit,edit.regions().keySet(),paints,false);
        } catch (IllegalArgumentException rejected) {
            error=tr("error."+rejected.getMessage());
        }
    }

    private void resetFaceUv() {
        applyStyleEdit(selectedUvEdit(new HashMap<>()),(face,style) -> style,false,true);
    }

    private void setFaceMaterial(UvEdit edit,ResourceLocation material) {
        try {
            var paints=new ArrayList<SurfaceMaterials.Paint>();
            var affected=new LinkedHashSet<Integer>();
            edit.regions().forEach((piece,region) -> {
                if (region.hasMaterial(material)) return;
                var selected=material==null ? region.visible() : region.controls();
                for (var paint : selected)
                    paints.add(new SurfaceMaterials.Paint(paint.tile(),paint.appearance().withMaterial(material)));
                affected.add(piece);
            });
            saveFaceStyles(edit,affected,paints,false);
        } catch (IllegalArgumentException rejected) {
            error=tr("error."+rejected.getMessage());
        }
    }

    private void clearFaceMaterials() {
        if (waiting || conflict) return;
        setFaceMaterial(selectedUvEdit(new HashMap<>()),null);
        rebuild();
    }

    private void paintFace(double x,double y,BlockItem item) {
        int index=faceAt(x,y);
        if (index<0) return;
        boolean paintSelection=selectedFaceCount()>1;
        Set<Integer> targets=paintSelection ? selectedFaces : hasShiftDown() ? Set.of(index) : materialRegions().patch(index);
        var block=BuiltInRegistries.BLOCK.getKey(item.getBlock());
        var prior=document;
        setFaceMaterial(faceStyles(targets,new HashMap<>()),block);
        if (document!=prior && !paintSelection) {
            selectedFaces.clear();
            selectedFaces.addAll(targets);
            selectFaceControls();
        }
        rebuild();
    }

    private void applyFaceStyles(PolyShape changed) {
        if (document.equals(changed)) return;
        document=changed;
        if (dirty) validate();
        else { updatePreview();updateSessionButtons(); }
    }

    private int faceAt(double x,double y) {
        var ray=editRay(x,y);
        if (ray==null) return -1;
        var top=topology();
        int hit=-1;
        double nearest=Double.POSITIVE_INFINITY;
        for (int i=0;i<top.faces.size();i++) {
            var face=top.faces.get(i);
            double t=EditorSurfacePicking.distance(ray.origin(),ray.direction(),top.point(face.a()),top.point(face.b()),top.point(face.c()));
            if (t>=0 && t<nearest) { hit=i;nearest=t; }
        }
        if (hit<0) return -1;
        var point=ray.origin().add(ray.direction().scale(nearest));
        var projected=editProject(point);
        return projected!=null && (xray || overlay.visible(projected)) ? materialRegions().hit(hit,point) : -1;
    }
    private Vec3 unrotate(Vec3 p) {
        double y=Math.cos(pitch)*p.y+Math.sin(pitch)*p.z,z=-Math.sin(pitch)*p.y+Math.cos(pitch)*p.z;
        return new Vec3(Math.cos(yaw)*p.x-Math.sin(yaw)*z,y,Math.sin(yaw)*p.x+Math.cos(yaw)*z);
    }
    private void closePopup() {
        for(var b:contextButtons)removeWidget(b);contextButtons.clear();popupOpen=false;setFocused(null);
    }
    private void openPopup(double x,double y,Polyhedron.Point point) {
        closePopup();camera.clear();popupOpen=true;
        int w=Math.max(130,Math.max(font.width(tr("add_custom")),font.width(tr("add_normal")))+16);
        popupX=Math.clamp((int)x,0,Math.max(0,width-w));popupY=Math.clamp((int)y,0,Math.max(0,height-44));
        for(int i=0;i<2;i++) {
            VertexType type=i==0?VertexType.CUSTOM:VertexType.NORMAL;
            Button b=button(i==0?"add_custom":"add_normal",popupX,popupY+i*22,w,()->{closePopup();createVertex(type,point);});
            b.active=document.editableVertexCount()<vertexLimit() && document.vertices().size()<bounds.maxMeshPoints();contextButtons.add(b);
        }
    }
    private boolean inCanvas(double x,double y) {
        if (selectionMode==2 && !minimized && (materialSlot(x,y)>=0 || uvVisible() && uvPanel.contains(x,y))) return false;
        if(worldMode)return !(x>=leftPos && x<leftPos+imageWidth && y>=topPos && y<topPos+(minimized?25:imageHeight));
        return x>=previewX && x<previewX+previewWidth && y>=topPos+47 && y<topPos+imageHeight-96;
    }
    private void clampPanel() {
        panelX=Math.clamp(panelX,0,Math.max(0,width-imageWidth));
        panelY=Math.clamp(panelY,0,Math.max(0,height-(minimized?25:imageHeight)));
        leftPos=panelX;topPos=panelY;
    }
    private void stopMouseAction() {
        previewLooking=false;panelDragging=false;
        gizmo.release();
        dragPreview=null;
        dragPreviewDirty=false;
        dragSurface=null;
        cornerPreview=null;
        endpointDragMoved=false;
        rightPending=false;pressedVertex=-1;pressedEdge=null;pressedStroke=null;pressControl=false;dragCheckpoint=false;endpointDrag=null;
        cancelLine();
        materialDrag=ItemStack.EMPTY;
        uvPanel.release();uvEdit=null;
        cameraMouse.release();
    }
    private void cancelLine() {
        lineStart=null;
        cachedLineRoute=null;
    }
    private void updateMarquee() {
        if(!marquee.active())return;
        var top=topology();var box=new PolyEditorTopology.Box(marquee.minX(),marquee.minY(),marquee.maxX(),marquee.maxY());selectedFaces.clear();selectedConnections.clear();selectedStrokes.clear();selectedConnection=null;
        if(selectionMode==0)gizmo.replaceSelection(marquee.find(draftPoints(),this::editProject,p->inCanvas(p.x,p.y)).stream().filter(this::editableVertex).toList());
        else if(selectionMode==1){
            for (var stroke : document.materials().strokes()) {
                if (stroke.sections().stream().anyMatch(section -> box.line(
                        editProject(section.start().position(section.face(),top::point)),
                        editProject(section.end().position(section.face(),top::point)))))
                    selectedStrokes.add(stroke.id());
            }
            if (selectedStrokes.isEmpty()) selectedConnections.addAll(top.edgesIn(box,this::editProject));
            edgeVertices();
        }
        else{selectedFaces.addAll(materialRegions().in(box,this::editProject));selectFaceControls();}
        rebuild();
    }
    private void drawMarquee(GuiGraphics g) {
        if(!marquee.active())return;
        double x0=marquee.minX(),y0=marquee.minY(),x1=marquee.maxX(),y1=marquee.maxY();
        g.fill((int)x0,(int)y0,(int)Math.ceil(x1),(int)Math.ceil(y1),0x286acbff);
        Vec3 a=new Vec3(x0,y0,0),b=new Vec3(x1,y0,0),c=new Vec3(x1,y1,0),d=new Vec3(x0,y1,0);
        for(Vec3[] edge:new Vec3[][]{{a,b},{b,c},{c,d},{d,a}})SmoothOverlay.line(g,edge[0],edge[1],0xff86d9ff,2*SmoothOverlay.pixel());
    }
    @Override public void mouseMoved(double x,double y){if(cameraMouse.active())return;pointerX=x;pointerY=y;super.mouseMoved(x,y);}
    @Override public boolean mouseClicked(double x,double y,int button) {
        if(faceSavePrompt.mouseClicked(x,y,button))return true;
        if (waiting || cameraMouse.active() || gizmo.dragging() || endpointDrag != null) return true;
        pointerX=x;pointerY=y;
        if (!conflict && selectionMode==2 && !minimized) {
            if (uvVisible() && uvPanel.contains(x,y)) {
                if (button==0 && !uvPanel.clickButton(x,y,button)) beginUvDrag(x,y,hasShiftDown());
                return true;
            }
            int slot=materialSlot(x,y);
            if (slot>=0) {
                if (button==0 && inventory.getItem(slot).getItem() instanceof BlockItem) materialDrag=inventory.getItem(slot).copy();
                return true;
            }
        }
        if(popupOpen) {
            boolean over=contextButtons.stream().anyMatch(b->b.isMouseOver(x,y));
            if(over){for(var b:List.copyOf(contextButtons))if(b.mouseClicked(x,y,button))break;return true;}
            closePopup();return true;
        }
        if(inCanvas(x,y)) {
            setFocused(null);coordinateSession=null;
            if(worldMode && button==GLFW.GLFW_MOUSE_BUTTON_MIDDLE){camera.resetSpeed();return true;}
            boolean control=hasControlDown();
            if(button==GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                if(selectionMode==1 && !conflict && lineStart==null && pickStroke(x,y)==null) {
                    var endpoint=lineEndpointAt(x,y);
                    if(endpoint!=null) {
                        var point=editProject(topology().point(endpoint.vertex()));
                        endpointDrag=new EndpointDrag(endpoint,x,y,point.x-x,point.y-y);
                        return true;
                    }
                }
                rightPending=true;rightX=x;rightY=y;contextPoint=selectionMode==1?null:surfaceHit(x,y);
                return true;
            }
            if(button==0&&!conflict){
                if(handlesVisible()) {
                    var points=draftPoints();
                    if(gizmo.clickAxes(x,y,points,this::axisHandles,axisMapper())) {
                        if(dirty)validate();
                        dragPreview=new AxisDragPreview(new ArrayList<>(points),topology().indexedFaces());
                        return true;
                    }
                }
                int vertex=selectionMode==0?pickVertex(x,y,-1):-1;
                if(vertex>=0){pressedVertex=vertex;pressX=x;pressY=y;pressControl=control;if(control)marquee.begin(x,y);return true;}
                if(selectionMode==1) {
                    var stroke=pickStroke(x,y);
                    if(stroke!=null) {
                        pressedStroke=stroke.stroke().id();pressX=x;pressY=y;pressControl=control;
                        if(control)marquee.begin(x,y);
                        return true;
                    }
                    var wire=pickWire(x,y);
                    if(wire!=null) {
                        pressedEdge=wire.edge();pressX=x;pressY=y;pressControl=control;
                        if(control)marquee.begin(x,y);
                        return true;
                    }
                }
                if(control)marquee.begin(x,y);
                if(selectionMode==2){boolean hit=pickFace(x,y,control);axesVisible=true;if(hit||control)return true;}
                if(marquee.pending())return true;
                if(!control){selectedFaces.clear();selectedConnections.clear();selectedStrokes.clear();selectedConnection=null;gizmo.clearSelection();rebuild();}
            }
            return true;
        }
        if(super.mouseClicked(x,y,button))return true;
        if(worldMode && button==0 && y>=topPos && y<topPos+25){panelDragging=true;return true;}
        return true;
    }
    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
        if(faceSavePrompt.active())return true;
        if (cameraMouse.active()) {
            if (cameraMouse.owns(button)) camera.look(dx,dy);
            return true;
        }
        pointerX=x;pointerY=y;
        if (endpointDrag != null) {
            if (button==GLFW.GLFW_MOUSE_BUTTON_RIGHT) dragLineEndpoint(x,y);
            return true;
        }
        if (uvEdit!=null) {
            if (button==0) applyStyleEdit(uvEdit,uvPanel.move(x,y,hasControlDown()),true,false);
            return true;
        }
        if (!materialDrag.isEmpty()) return true;
        if(button==0 && gizmo.dragging()) {
            boolean changed=false;
            for(var moved:gizmo.dragSelection(x,y,hasControlDown()).entrySet()) {
                int index=moved.getKey();var p=moved.getValue();
                if(index<0 || index>=rows.size())continue;
                String[] row={VertexEditing.format(p.x()),VertexEditing.format(p.y()),VertexEditing.format(p.z())};
                if(!Arrays.equals(rows.get(index),row)){
                    if(!dragCheckpoint){remember();dragCheckpoint=true;}
                    rows.set(index,row);dragPreview.points().set(index,p);changed=true;
                }
            }
            if(changed){dragPreviewDirty=true;markDirty();syncFields();}
            return true;
        }
        if(button==0 && marquee.pending()){marquee.drag(x,y,3*SmoothOverlay.pixel());if(marquee.active()){pressedVertex=-1;axesVisible=false;}updateMarquee();return true;}
        if(button==0 && (pressedVertex>=0 || pressedEdge!=null || pressedStroke!=null)) return true;
        if(button==0 && panelDragging){panelX+=(int)Math.round(dx);panelY+=(int)Math.round(dy);clampPanel();rebuild();return true;}
        if(button==1 && rightPending && Math.hypot(x-rightX,y-rightY)>3*SmoothOverlay.pixel()) {
            rightPending=false;
            if (worldMode) {
                pointerX=rightX;pointerY=rightY;
                cameraMouse.grab(button,rightX,rightY);
                camera.look(dx,dy);
                return true;
            }
            previewLooking=true;
        }
        if(button==1 && previewLooking){yaw+=dx*.015;pitch=Math.max(-1.4,Math.min(1.4,pitch+dy*.015));return true;}
        return super.mouseDragged(x,y,button,dx,dy);
    }
    private void syncFields() {
        updatingFields=true;
        try{for(int line=0;line<fields.size();line++)for(int axis=0;axis<3;axis++)
            fields.get(line)[axis].setValue(rows.get(fieldIndices.get(line))[axis]);}
        finally{updatingFields=false;}
    }
    @Override public boolean mouseReleased(double x,double y,int button){
        if(faceSavePrompt.active())return true;
        if(endpointDrag != null) {
            if (button==GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                dragLineEndpoint(x,y);
                if (endpointDragMoved || inCanvas(x,y)) releaseLineEndpoint();
                else endpointDrag=null;
            }
            return true;
        }
        if (button==0 && uvPanel.dragging()) { uvPanel.release();uvEdit=null;dragCheckpoint=false;return true; }
        if (button==0 && !materialDrag.isEmpty()) {
            var stack=materialDrag;
            materialDrag=ItemStack.EMPTY;
            if (inCanvas(x,y) && materialSlot(x,y)<0 && (!uvVisible() || !uvPanel.contains(x,y))) paintFace(x,y,(BlockItem)stack.getItem());
            return true;
        }
        if (cameraMouse.active()) {
            if (cameraMouse.owns(button)) {
                if (lineStart!=null) cameraMouse.release();
                else stopMouseAction();
            }
            return true;
        }
        if(button==1 && previewLooking && lineStart!=null){previewLooking=false;return true;}
        if(gizmo.dragging() && button!=0)return true;
        boolean consumed=gizmo.dragging() || previewLooking || panelDragging || marquee.pending() || rightPending || pressedVertex>=0;
        if(button==1 && rightPending) {
            if(selectionMode==1 && !conflict){
                rightPending=false;
                if(inCanvas(x,y) && Math.hypot(x-rightX,y-rightY)<=3*SmoothOverlay.pixel()) {
                    var snap=snappedMaterialLine(x,y,pickStroke(x,y));
                    clickCut(snap==null ? null : snap.point());
                }
                return true;
            }
            Polyhedron.Point point=contextPoint;stopMouseAction();
            if(point!=null && !conflict)openPopup(x,y,point);
            return true;
        }
        if(button==0 && marquee.pending()) {
            marquee.drag(x,y,3*SmoothOverlay.pixel());updateMarquee();
            if(marquee.active()){marquee.cancel();stopMouseAction();axesVisible=true;rebuild();return true;}
            marquee.cancel();
        }
        if(button==0 && pressedVertex>=0) {
            int vertex=pressedVertex;
            boolean control=pressControl;
            stopMouseAction();
            if (Math.hypot(x-pressX,y-pressY)<=3*SmoothOverlay.pixel()) {
                gizmo.select(vertex,control);axesVisible=true;page=0;rebuild();
            }
            return true;
        }
        if(button==0 && pressedEdge!=null) {
            var edge=pressedEdge;
            pressedEdge=null;
            if(Math.hypot(x-pressX,y-pressY)<=3*SmoothOverlay.pixel())selectEdge(edge,pressControl);
            return true;
        }
        if(button==0 && pressedStroke!=null) {
            var stroke=pressedStroke;
            pressedStroke=null;
            if(Math.hypot(x-pressX,y-pressY)<=3*SmoothOverlay.pixel())selectStroke(stroke,pressControl);
            return true;
        }
        if(button==0 && selectionMode==1 && lineStart!=null && !gizmo.dragging())return true;
        String vertexError = "";
        if (gizmo.dragging() && dragCheckpoint && menu.multiBlock()) {
            var moved = documentWithPositions(Polyhedron.parseMeshPoints(text(), bounds));
            vertexError = vertexLimitError(moved);
            if (!vertexError.isEmpty()) {
                replaceRows(document.vertices().stream().map(PolyShape.Vertex::position).toList());
                syncFields();
            }
        }
        stopMouseAction();
        if(button==0 && dirty)validate();
        if (!vertexError.isEmpty()) error = tr("error." + vertexError);
        return consumed || super.mouseReleased(x,y,button);
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical) {
        if(faceSavePrompt.active())return true;
        if (selectionMode==2 && !minimized && (materialSlot(x,y)>=0 || uvVisible() && uvPanel.contains(x,y))) return true;
        if (cameraMouse.active()) { camera.adjustSpeed(vertical);return true; }
        if(popupOpen)return true;
        if(gizmo.dragging())return true;
        if(inCanvas(x,y)) {
            if(worldMode)camera.adjustSpeed(vertical);else zoom=Math.max(.5,Math.min(1.5,zoom+vertical*.08));
            return true;
        }
        page=Math.max(0,Math.min(Math.max(0,(gizmo.selectedCount()-1)/visibleRows),page-(int)Math.signum(vertical)));rebuild();return true;
    }
    @Override public void removed() {
        stopMouseAction();marquee.cancel();camera.clear();overlay.close();gizmo.release();setWorldPreview(null);
        if (openingBlueprints) {
            super.removed();
            return;
        }
        camera.stop();
        if(minecraft.player!=null) {
            menu.removed(minecraft.player);
            if(minecraft.player.containerMenu==menu) {
                minecraft.player.connection.send(new net.minecraft.network.protocol.game.ServerboundContainerClosePacket(menu.containerId));
                minecraft.player.containerMenu=minecraft.player.inventoryMenu;
            }
        }
        super.removed();
    }
    @Override public void onClose() {
        if(minecraft.player!=null && minecraft.player.containerMenu==menu)minecraft.player.closeContainer();
        else super.onClose();
    }
    @Override public boolean keyPressed(int key,int scan,int mods) {
        if(faceSavePrompt.keyPressed(key,scan,mods))return true;
        if(key==GLFW.GLFW_KEY_ESCAPE){if(popupOpen)closePopup();else if(endpointDrag!=null){stopMouseAction();updatePreview();}else if(lineStart!=null)cancelLine();else onClose();return true;}
        if(waiting)return true;
        if(worldMode && (cameraMouse.active() || draggingVertex()) && camera.key(key,scan,true))return true;
        if(((mods&GLFW.GLFW_MOD_CONTROL)!=0 || hasControlDown()) && key==GLFW.GLFW_KEY_Z){undo();return true;}
        if(gizmo.dragging() || endpointDrag!=null)return true;
        if(getFocused() instanceof EditBox box && box.keyPressed(key,scan,mods))return true;
        // Inventory hotkey must not close an editor while a text field is focused.
        if(getFocused() instanceof EditBox)return false;
        if(key>=GLFW.GLFW_KEY_1&&key<=GLFW.GLFW_KEY_3){selectionMode(key-GLFW.GLFW_KEY_1);return true;}
        if(key==GLFW.GLFW_KEY_F){createFace();return true;}
        if(key==GLFW.GLFW_KEY_DELETE){if(selectionMode==1)deleteConnection();else if(selectionMode==2)deleteFaces();else deleteVertices(selectedIds());return true;}
        if((mods&GLFW.GLFW_MOD_CONTROL)!=0 || hasControlDown()) {
            if(key==GLFW.GLFW_KEY_A){
                selectedConnection=null;selectedConnections.clear();selectedStrokes.clear();selectedFaces.clear();
                if(selectionMode==1){
                    for(var stroke : document.materials().strokes()) selectedStrokes.add(stroke.id());
                    if(selectedStrokes.isEmpty())selectedConnections.addAll(topology().edges);
                    edgeVertices();
                }else if(selectionMode==2){
                    var regions=materialRegions();
                    for(int i=0;i<regions.size();i++)selectedFaces.add(i);
                    selectFaceControls();
                }else gizmo.replaceSelection(java.util.stream.IntStream.range(0,rows.size()).filter(this::editableVertex).boxed().toList());
                rebuild();return true;
            }
            if(key==GLFW.GLFW_KEY_C){copySelectedVertices();return true;}
            if(key==GLFW.GLFW_KEY_V){pasteVertices();return true;}
        }
        if(worldMode && camera.key(key,scan,true))return true;
        return super.keyPressed(key,scan,mods);
    }
    @Override public boolean keyReleased(int key,int scan,int mods) {
        boolean handled=camera.key(key,scan,false);
        return handled || super.keyReleased(key,scan,mods);
    }
    @Override public boolean charTyped(char character,int modifiers) {
        return faceSavePrompt.active() || waiting || gizmo.dragging() || super.charTyped(character,modifiers);
    }
}

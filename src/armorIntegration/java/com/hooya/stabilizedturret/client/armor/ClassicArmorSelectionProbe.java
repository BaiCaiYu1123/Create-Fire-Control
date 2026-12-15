package com.hooya.stabilizedturret.client.armor;

import com.hooya.stabilizedturret.copypoly.*;
import com.hooya.stabilizedturret.copypoly.api.*;
import com.hooya.stabilizedturret.copypoly.client.PolyScreen;
import com.hooya.stabilizedturret.copypoly.client.ArmorEditorView;
import com.hooya.stabilizedturret.copypoly.client.FaceSavePrompt;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.client.ClientVisualConfig;
import com.hooya.stabilizedturret.content.armor.ArmorGroupMenu;
import com.hooya.stabilizedturret.network.ApplyArmorGroupPayload;
import com.hooya.stabilizedturret.registry.PolyArmorMenus;
import com.mojang.logging.LogUtils;
import com.simibubi.create.AllItems;
import net.minecraft.client.*;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.*;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;
import java.lang.reflect.*;
import java.util.*;

/** Opens an undamaged block through its actual menu route; covers the formerly missed editor. */
@EventBusSubscriber(modid=StabilizedTurret.MOD_ID,value=Dist.CLIENT)
public final class ClassicArmorSelectionProbe {
    private static final BlockPos POS=new BlockPos(0,101,0);
    private static final boolean GROUP_DEPTH=Boolean.getBoolean("create_fire_control.groupArmorPreviewDepthSmoke");
    private static final boolean GROUP_VERTEX_LIMIT=Boolean.getBoolean("create_fire_control.groupArmorVertexLimitSmoke");
    private static final boolean GROUP_LINE_CUT=Boolean.getBoolean("create_fire_control.groupArmorLineCutSmoke");
    private static final boolean FACE_APPEARANCE=Boolean.getBoolean("create_fire_control.faceAppearanceSmoke");
    private static final boolean WORLD_VERTEX_DEPTH=Boolean.getBoolean("create_fire_control.worldArmorVertexDepthSmoke");
    private static final List<BlockPos> SPARSE_GROUP=List.of(POS, POS.south(), POS.south(2), POS.south(3), POS.south(3).east(), POS.south(3).east(2));
    private static int stage,ticks,total;
    private static int surfaceVertex, buriedVertex, sampledFrames;
    private static PolyShape saved;
    private static List<PolyShape> groupMeshes;
    private static List<Double> groupRenderAreas;
    private static Polyhedron savedCutGeometry;
    private static long deadline;
    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if((!GROUP_DEPTH&&!GROUP_VERTEX_LIMIT&&!GROUP_LINE_CUT&&!WORLD_VERTEX_DEPTH&&!FACE_APPEARANCE&&!Boolean.getBoolean("create_fire_control.classicArmorSelectionSmoke"))||stage==999)return;
        var mc=Minecraft.getInstance();try{run(mc);}catch(Throwable error){LogUtils.getLogger().error((FACE_APPEARANCE?"ARMOR_FACE_APPEARANCE_FAIL":GROUP_LINE_CUT?"GROUP_ARMOR_LINE_CUT_FAIL":GROUP_VERTEX_LIMIT?"GROUP_ARMOR_VERTEX_LIMIT_FAIL":WORLD_VERTEX_DEPTH?"WORLD_ARMOR_VERTEX_DEPTH_FAIL":GROUP_DEPTH?"GROUP_ARMOR_PREVIEW_DEPTH_FAIL":"CLASSIC_ARMOR_SELECTION_FAIL")+" stage="+stage,error);stage=999;mc.stop();}
    }
    private static void run(Minecraft mc) throws Exception {
        ticks++;if(++total>5000)throw new IllegalStateException("Classic editor probe timeout "+stage);
        if(stage==0&&(mc.screen instanceof TitleScreen||mc.screen instanceof AccessibilityOnboardingScreen)&&mc.getOverlay()==null){
            mc.options.guiScale().set(2);mc.options.renderDistance().set(4);mc.options.simulationDistance().set(5);mc.options.pauseOnLostFocus=false;mc.resizeDisplay();
            var settings=new LevelSettings("Undamaged armor editor",GameType.CREATIVE,false,Difficulty.PEACEFUL,true,new GameRules(),WorldDataConfiguration.DEFAULT);
            var preset=GROUP_LINE_CUT || FACE_APPEARANCE ? WorldPresets.FLAT : WorldPresets.NORMAL;
            mc.createWorldOpenFlows().createFreshLevel("classic-armor-"+System.currentTimeMillis(),settings,new WorldOptions(1234,false,false),
                registries -> registries.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(preset).value().createWorldDimensions(),
                mc.screen);
            next();return;
        }
        if(stage==1&&mc.level!=null&&mc.player!=null&&mc.screen==null){mc.getSingleplayerServer().execute(()->{
            var server=mc.getSingleplayerServer();var level=server.overworld();for(int x=-4;x<=4;x++)for(int z=-4;z<=4;z++)for(int y=100;y<=105;y++)level.setBlockAndUpdate(new BlockPos(x,y,z),Blocks.AIR.defaultBlockState());
            if (GROUP_VERTEX_LIMIT) {
                for (var member : SPARSE_GROUP) level.setBlockAndUpdate(member,Copypoly.POLY.get().defaultBlockState());
            } else if (GROUP_LINE_CUT) {
                for (int i=0;i<3;i++) {
                    var pos=POS.east(i);
                    level.setBlockAndUpdate(pos,Copypoly.POLY.get().defaultBlockState());
                    var block=(PolyBlockEntity)level.getBlockEntity(pos);
                    block.setMaterial(Blocks.WHITE_WOOL.defaultBlockState());
                    block.setDocument(partitionedCell(i),true);
                }
            } else for(int z=0;z<(GROUP_DEPTH?4:1);z++)level.setBlockAndUpdate(POS.south(z),Copypoly.POLY.get().defaultBlockState());
            var player=server.getPlayerList().getPlayers().getFirst();player.getAbilities().flying=true;player.onUpdateAbilities();player.connection.teleport(2.8,101.7-player.getEyeHeight(),3.8,145,5);level.setDayTime(6000);
            if (GROUP_DEPTH || GROUP_VERTEX_LIMIT || GROUP_LINE_CUT) {
                var positions = GROUP_VERTEX_LIMIT ? SPARSE_GROUP : GROUP_LINE_CUT
                    ? List.of(POS,POS.east(),POS.east(2)) : List.of(POS,POS.south(),POS.south(2),POS.south(3));
                var wrench = AllItems.WRENCH.asStack();
                var old = player.getMainHandItem();
                player.setItemInHand(InteractionHand.MAIN_HAND, wrench);
                for (var pos : positions) {
                    NeoForge.EVENT_BUS.post(new PlayerInteractEvent.LeftClickBlock(player,pos,Direction.UP,
                        PlayerInteractEvent.LeftClickBlock.Action.START));
                }
                player.setItemInHand(InteractionHand.MAIN_HAND, old);
                if (GROUP_LINE_CUT) level.setBlockAndUpdate(POS.east(3),Copypoly.POLY.get().defaultBlockState());
            }
            if (FACE_APPEARANCE || GROUP_LINE_CUT) {
                if (FACE_APPEARANCE)
                    ((PolyBlockEntity)level.getBlockEntity(POS)).setDocument(PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh());
                player.getInventory().setItem(0,new ItemStack(Items.RED_WOOL,16));
                player.getInventory().setItem(1,new ItemStack(Items.BLUE_WOOL,16));
                player.getInventory().setItem(8,new ItemStack(Items.GREEN_WOOL,16));
                player.inventoryMenu.broadcastChanges();
            }
        });next();return;}
        if(stage==2&&ticks>60){
            if((GROUP_DEPTH||GROUP_VERTEX_LIMIT||GROUP_LINE_CUT||WORLD_VERTEX_DEPTH||FACE_APPEARANCE) && (mc.player.distanceToSqr(Vec3.atCenterOf(POS))>25
                    || !(mc.level.getBlockEntity(POS) instanceof PolyBlockEntity))) return;
            if (GROUP_LINE_CUT) {
                // The editor hides the per-cell world models while the group draft is open.
                var cells=List.of(POS,POS.east(),POS.east(2));
                if (cells.stream().anyMatch(pos -> !(mc.level.getBlockEntity(pos) instanceof PolyBlockEntity))) return;
                var blocks=cells.stream().map(pos -> (PolyBlockEntity)mc.level.getBlockEntity(pos)).toList();
                groupMeshes=blocks.stream().map(PolyBlockEntity::document).toList();
                groupRenderAreas=blocks.stream().map(block -> renderArea(worldQuads(mc,block))).toList();
                check(groupRenderAreas.stream().allMatch(area -> area>0),"Unpainted fixture areas: "+groupRenderAreas);
            }
            if(GROUP_DEPTH || GROUP_VERTEX_LIMIT || GROUP_LINE_CUT) openGroup(mc); else open(mc);
            next();return;
        }
        if(FACE_APPEARANCE&&stage>=3){checkFaceAppearance(mc);return;}
        if(GROUP_LINE_CUT&&stage>=3){checkGroupLineCut(mc);return;}
        if(GROUP_VERTEX_LIMIT&&stage>=3){checkGroupVertexLimit(mc);return;}
        if(GROUP_DEPTH&&stage>=3){checkGroupPreview(mc);return;}
        if(WORLD_VERTEX_DEPTH&&stage>=3){checkWorldVertexDepth(mc);return;}
        if(stage==3&&ticks>25&&mc.screen instanceof PolyScreen s){
            check((int)field(s,"imageWidth")==176,"Undamaged editor is still wide");check((int)field(s,"imageHeight")<300,"Undamaged editor still has the empty coordinate area");
            button(s,"select_vertices");button(s,"select_edges");button(s,"select_faces");if(!(boolean)field(s,"xray"))button(s,"xray_off").onPress();
            var p=point(s,7);s.mouseClicked(p.x,p.y,0);check(!(boolean)call(s,"handlesVisible"),"Vertex press displayed arrows");s.mouseReleased(p.x,p.y,0);check((boolean)call(s,"handlesVisible"),"Vertex click did not display arrows");
            var a=point(s,3);var b=point(s,6);s.mouseClicked(a.x,a.y,0);s.mouseDragged(b.x,b.y,0,b.x-a.x,b.y-a.y);s.mouseReleased(b.x,b.y,0);check(doc(s).connections().isEmpty(),"Vertex mode still draws lines");
            var builder=doc(s).toBuilder();builder.connect(3,6);
            var load=PolyScreen.class.getDeclaredMethod("loadDocument",PolyShape.class,List.class);
            load.setAccessible(true);load.invoke(s,builder.build(),List.of());
            saved=doc(s);check(doc(s).vertices().stream().map(v->projectUnchecked(s,new Vec3(v.position().x()/16,v.position().y()/16,v.position().z()/16))).anyMatch(projected->!visibleUnchecked(s,projected)),"Default copycat frame does not occlude its own back vertices");s.keyPressed(GLFW.GLFW_KEY_2,0,0);tap(s,point(s,3).lerp(point(s,6),.5));check(edges(s).contains(new PolyShape.Connection(3,6)),"Line mode cannot select drawn lines");
            s.keyPressed(GLFW.GLFW_KEY_DELETE,0,0);check(!doc(s).targets(3).contains(6)&&doc(s).vertices().size()==8,"Line Del deleted vertices or failed");undo(s);check(doc(s).equals(saved)&&!edges(s).isEmpty(),"Line undo did not restore mode/selection");
            box(s);check(edges(s).size()>=13&&faces(s).isEmpty(),"Line marquee did not select hidden and visible lines separately");s.keyPressed(GLFW.GLFW_KEY_3,0,0);tap(s,project(s,new Vec3(.3,1,.6)));check(!faces(s).isEmpty()&&edges(s).isEmpty(),"Face mode did not select a face");
            s.keyPressed(GLFW.GLFW_KEY_DELETE,0,0);check(doc(s).vertices().size()==8&&!(boolean)field(s,"valid"),"Face Del did not leave a repairable opening");button(s,"apply").onPress();check((boolean)field(s,"showOpenings"),"Missing-face hint disappeared");deadline=net.minecraft.Util.getMillis()+5200;next();return;
        }
        if(stage==4&&ticks>10&&mc.screen instanceof PolyScreen s){if(net.minecraft.Util.getMillis()<deadline){if(ticks==11)shot(mc,"classic-missing-face-red.png");return;}check(!(boolean)field(s,"showOpenings"),"Missing-face hint no longer expires");undo(s);check(doc(s).equals(saved),"Face undo failed");s.keyPressed(GLFW.GLFW_KEY_1,0,0);next();return;}
        if(stage==5&&ticks>10&&mc.screen instanceof PolyScreen s){
            shot(mc,"classic-world-three-modes-xray.png");var p=project(s,new Vec3(.4,1,.4));s.mouseClicked(p.x,p.y,1);s.mouseReleased(p.x,p.y,1);button(s,"add_custom").onPress();check(doc(s).vertices().size()==9&&doc(s).vertices().getLast().type()==VertexType.CUSTOM,"Right-click custom point creation was lost");undo(s);
            button(s,"xray_on").onPress();check(!ClientVisualConfig.armorEditorXray(),"Classic switch does not share saved preference");box(s);check(selected(s)==8,"Vertex box misses hidden points when x-ray is off");
            s.keyPressed(GLFW.GLFW_KEY_2,0,0);box(s);check(edges(s).size()>=13,"Hidden edges cannot be box-selected");s.keyPressed(GLFW.GLFW_KEY_3,0,0);box(s);check(faces(s).size()==doc(s).surfaceTriangles().size(),"Face box misses hidden faces");
            s.keyPressed(GLFW.GLFW_KEY_1,0,0);next();return;
        }
        if(stage==6&&ticks>10&&mc.screen instanceof PolyScreen s){shot(mc,"classic-world-xray-off.png");button(s,"table").onPress();next();return;}
        if(stage==7&&ticks>12&&mc.screen instanceof PolyScreen s){
            check(!(boolean)field(s,"worldMode"),"Preview mode failed");int visible=0,hidden=0;for(int i=0;i<8;i++){Vec3 p=point(s,i);if(visible(s,p))visible++;else hidden++;}check(visible>0&&hidden>0,"Preview has no independent mesh depth");
            s.keyPressed(GLFW.GLFW_KEY_2,0,0);box(s);check(edges(s).size()>=13,"Preview line box failed");s.keyPressed(GLFW.GLFW_KEY_3,0,0);box(s);check(faces(s).size()==doc(s).surfaceTriangles().size(),"Preview face box failed");s.keyPressed(GLFW.GLFW_KEY_1,0,0);next();return;
        }
        if(stage==8&&ticks>10&&mc.screen instanceof PolyScreen s){shot(mc,"classic-preview-three-modes.png");button(s,"world").onPress();mc.getSingleplayerServer().execute(()->{for(int x=-2;x<=3;x++)for(int y=100;y<=104;y++)mc.getSingleplayerServer().overworld().setBlockAndUpdate(new BlockPos(x,y,2),Blocks.STONE.defaultBlockState());});next();return;}
        if(stage==9&&ticks>25&&mc.screen instanceof PolyScreen s){check(doc(s).vertices().stream().map(v->projectUnchecked(s,new Vec3(v.position().x()/16,v.position().y()/16,v.position().z()/16))).filter(Objects::nonNull).noneMatch(p->visibleUnchecked(s,p)),"Classic world overlay sees through foreground blocks while off");box(s);check(selected(s)==8,"Foreground block prevents box selection");s.keyPressed(GLFW.GLFW_KEY_1,0,0);next();return;}
        if(stage==10&&ticks>10&&mc.screen instanceof PolyScreen s){shot(mc,"classic-foreground-hidden.png");button(s,"xray_off").onPress();next();return;}
        if(stage==11&&ticks>10&&mc.screen instanceof PolyScreen s){shot(mc,"classic-foreground-translucent.png");button(s,"xray_on").onPress();s.onClose();next();return;}
        if(stage==12&&ticks>10&&mc.screen==null){mc.getSingleplayerServer().execute(()->{for(int x=-2;x<=3;x++)for(int y=100;y<=104;y++)mc.getSingleplayerServer().overworld().setBlockAndUpdate(new BlockPos(x,y,2),Blocks.AIR.defaultBlockState());});open(mc);next();return;}
        if(stage==13&&ticks>20&&mc.screen instanceof PolyScreen s){check(!(boolean)field(s,"xray"),"Classic reopen reset the switch");button(s,"select_edges");shot(mc,"classic-reopened-controls.png");s.onClose();LogUtils.getLogger().info("CLASSIC_ARMOR_SELECTION_PASS: actual undamaged-block route; compact persistent three-mode world/preview editor; hidden point/line/face marquee; line and face Del/undo; independent preview depth; real world occlusion; translucent xray; vertex click/drag/add and five-second openings preserved");stage=999;mc.stop();}
    }
    private static void checkWorldVertexDepth(Minecraft mc) throws Exception {
        if (stage==5 && mc.screen==null) {
            open(mc);
            next();
            return;
        }
        if (stage==7 && mc.screen==null) {
            var server=mc.getSingleplayerServer();
            server.execute(()->{
                var block=(PolyBlockEntity)server.overworld().getBlockEntity(POS);
                PolyArmorMenus.open(server.getPlayerList().getPlayers().getFirst(),POS,block);
            });
            next();
            return;
        }
        if (stage==8 && ticks>10 && mc.screen instanceof ArmorMeshScreen mesh) {
            var view=(ArmorEditorView)field(mesh,"view");
            double x=mesh.width-40,y=mesh.height*.4;
            int middle=GLFW.GLFW_MOUSE_BUTTON_MIDDLE;
            mesh.mouseScrolled(x,y,0,-100);
            check(view.speedPercent()==10,"Mesh editor did not stop at minimum camera speed");
            var position=mesh.editorCamera().position();
            mesh.mouseClicked(x,y,middle);
            mesh.mouseDragged(x+.1,y,middle,.1,0);
            mesh.mouseReleased(x+.1,y,middle);
            check(view.speedPercent()==100,"Middle-click did not reset the mesh editor speed");
            check(mesh.editorCamera().position().equals(position),"Middle-click panned the mesh editor camera");
            mesh.mouseScrolled(x,y,0,-1);
            mesh.mouseClicked(x,y,middle);
            mesh.mouseDragged(x+12,y,middle,12,0);
            mesh.mouseReleased(x+12,y,middle);
            check(view.speedPercent()==80,"Middle-drag reset the mesh editor speed");
            check(!mesh.editorCamera().position().equals(position),"Middle-drag stopped panning the mesh editor");
            mesh.onClose();
            LogUtils.getLogger().info("WORLD_ARMOR_VERTEX_DEPTH_PASS: marker depth, 10% minimum and middle-click reset in both editors, mesh panning, scroll speed and reopen reset");
            stage=999;
            mc.stop();
            return;
        }
        if (!(mc.screen instanceof PolyScreen screen)) return;
        if (stage==3 && ticks>20) {
            check((boolean)field(screen,"worldMode"),"Vertex depth check requires world mode");
            if ((boolean)field(screen,"xray")) button(screen,"xray_on").onPress();
            var builder=doc(screen).toBuilder();
            surfaceVertex=builder.addNormalVertex(8,8,15.6);
            buriedVertex=builder.addNormalVertex(4,4,8);
            var draft=builder.build();
            var load=PolyScreen.class.getDeclaredMethod("loadDocument",PolyShape.class,List.class);
            load.setAccessible(true);
            load.invoke(screen,draft,List.of());
            var camera=screen.editorCamera();
            camera.lookAt(EntityAnchorArgument.Anchor.EYES,Vec3.atCenterOf(POS));
            camera.setOldPosAndRot();
            next();
        } else if (stage==4 && ticks>15) {
            // The first point sits one fortieth of a block beneath the rendered surface.
            // Sweep the editor camera so its projection crosses several physical pixels.
            var point=point(screen,surfaceVertex);
            check(pointVisible(screen,point),"Near-surface vertex was hidden in world mode at sample "+sampledFrames);
            check(!pointVisible(screen,point(screen,buriedVertex)),"Buried vertex showed with x-ray off");
            try (var image=Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                int x=(int)(point.x*image.getWidth()/screen.width);
                int y=(int)(point.y*image.getHeight()/screen.height);
                int color=image.getPixelRGBA(x,y);
                if (color!=0xff8bdcff) {
                    shot(mc,"world-vertex-depth-failed.png");
                    throw new IllegalStateException("Near-surface vertex marker did not render at sample "+sampledFrames
                            +" at "+x+","+y+" (color "+Integer.toHexString(color)+")");
                }
            }
            if (++sampledFrames<16) {
                var camera=field(screen,"camera");
                var pan=camera.getClass().getDeclaredMethod("pan",double.class,double.class);
                pan.setAccessible(true);
                pan.invoke(camera,-1.5,.3);
                return;
            }
            tap(screen,point);
            check(selected(screen)==1&&(int)field(field(screen,"gizmo"),"selected")==surfaceVertex,"Near-surface vertex could not be selected");
            var position=screen.editorCamera().position();
            check(screen.mouseScrolled(point.x,point.y,0,1)&&cameraSpeed(screen)==125,"Scrolling up did not increase camera speed");
            check(screen.mouseScrolled(point.x,point.y,0,-2)&&cameraSpeed(screen)==80,"Scrolling down did not decrease camera speed");
            check(screen.mouseScrolled(point.x,point.y,0,-100)&&cameraSpeed(screen)==10,"Camera speed went below the minimum");
            int middle=GLFW.GLFW_MOUSE_BUTTON_MIDDLE;
            screen.mouseClicked(point.x,point.y,middle);
            screen.mouseReleased(point.x,point.y,middle);
            check(cameraSpeed(screen)==100,"Middle-click did not restore the default camera speed");
            check(screen.editorCamera().position().equals(position),"Changing camera speed moved the camera");
            screen.mouseScrolled(point.x,point.y,0,-1);
            check(cameraSpeed(screen)==80,"Reopen test requires a non-default speed");
            screen.onClose();
            next();
        } else if (stage==6 && ticks>10) {
            check(cameraSpeed(screen)==100,"Reopening the editor did not restore default camera speed");
            screen.onClose();
            next();
        }
    }
    private static int cameraSpeed(PolyScreen screen) throws Exception {
        var camera=field(screen,"camera");
        var speed=camera.getClass().getDeclaredMethod("speedPercent");
        speed.setAccessible(true);
        return (int)speed.invoke(camera);
    }
    private static void openGroup(Minecraft mc) {
        var server=mc.getSingleplayerServer();
        server.execute(()->{
            var block=(PolyBlockEntity)server.overworld().getBlockEntity(POS);
            ArmorGroupMenu.open(server.getPlayerList().getPlayers().getFirst(),POS,block.revision());
        });
    }

    private static void checkFaceAppearance(Minecraft mc) throws Exception {
        if (stage==5 && mc.screen==null && ticks>10 && mc.level.getBlockEntity(POS) instanceof PolyBlockEntity block) {
            check(block.document().equals(saved),"The cut did not reach the world block");
            savedCutGeometry=block.poly();
            open(mc);next();return;
        }
        if (stage==9 && mc.screen==null && ticks>10 && mc.level.getBlockEntity(POS) instanceof PolyBlockEntity block) {
            check(block.document().equals(saved),"The saved document did not reach the world block");
            check(block.poly()==savedCutGeometry,"The material-only edit did not exercise the reused geometry cache");
            var state=block.getBlockState();
            var model=mc.getBlockRenderer().getBlockModel(state);
            var cached=mc.level.getModelDataManager().getAt(POS);
            check(saved.equals(cached.get(PolyBlockEntity.SURFACE_DOCUMENT)),"The first material save left stale chunk model data");
            var data=model.getModelData(mc.level,POS,state,cached);
            var quads=model.getQuads(state,null,net.minecraft.util.RandomSource.create(42),data,null);
            var sprites=quads.stream().map(q -> q.getSprite().contents().name().getPath()).collect(java.util.stream.Collectors.toSet());
            check(sprites.containsAll(Set.of("block/red_wool","block/blue_wool")),"The world block did not bake both painted materials");
            open(mc);next();return;
        }
        if (!(mc.screen instanceof PolyScreen screen)) return;
        if (stage==3 && ticks>20) {
            checkDragMovement(screen);
            button(screen,"table").onPress();
            next();
        } else if (stage==4 && ticks==11) {
            if (!(boolean)field(screen,"xray")) button(screen,"xray_off").onPress();
            checkFoldedCut(screen);
        } else if (stage==4 && ticks==16) {
            var a=point(screen,2);
            var b=point(screen,7);
            screen.mouseClicked(a.x,a.y,0);
            screen.mouseDragged(b.x,b.y,0,b.x-a.x,b.y-a.y);
            screen.mouseReleased(b.x,b.y,0);
            check(doc(screen).connections().isEmpty(),"Vertex mode still creates lines");
            screen.keyPressed(GLFW.GLFW_KEY_2,0,0);
            var start=project(screen,new Vec3(0,1,.375));
            tap(screen,start);
            check(!(boolean)field(screen,"popupOpen"),"Edge mode offered to create a new vertex");
            check(edges(screen).size()==1,"Left click did not select the edge before the cut");
        } else if (stage==4 && ticks==21) {
            // Selecting an edge opens the coordinate rows and changes the table projection.
            var beforeCut=doc(screen);
            clickLine(screen,project(screen,new Vec3(0,1,.375)),project(screen,new Vec3(1,1,.375)));
            check(doc(screen).sameMesh(beforeCut) && doc(screen).materials().strokes().size()==1,
                "One edge-to-edge divider must leave the original surface mesh intact");
        } else if (stage==4 && ticks>25) {
            var divider=doc(screen);
            tap(screen,project(screen,new Vec3(.5,1,.375)));
            check(((Set<?>)field(screen,"selectedStrokes")).size()==1,"Clicking a segment did not select the entire divider");
            screen.keyPressed(GLFW.GLFW_KEY_DELETE,0,0);
            check(doc(screen).materials().strokes().isEmpty() && doc(screen).sameMesh(divider),"Deleting the divider changed the mesh");
            undo(screen);
            check(doc(screen).equals(divider),"Undo did not restore the divider");
            checkLegacyEndpointDrag(screen);
            screen.keyPressed(GLFW.GLFW_KEY_1,0,0);
            screen.keyPressed(GLFW.GLFW_KEY_A,0,GLFW.GLFW_MOD_CONTROL);
            check(selected(screen)==8,"Vertex mode selected interior cut points as controls");
            saved=doc(screen);
            button(screen,"apply").onPress();
            next();
        } else if (stage==6 && ticks>10) {
            button(screen,"table").onPress();
            screen.keyPressed(GLFW.GLFW_KEY_3,0,0);
            next();
        } else if (stage==7 && ticks>10) {
            var top=project(screen,new Vec3(.45,1,.7));
            var front=project(screen,new Vec3(.42,.55,1));
            tap(screen,top);
            check(!button(screen,"clear_face_material").active,"The clear button is active for a default material");
            var beforeOpen=doc(screen);
            var originalUvs=uvStyles(screen);
            button(screen,"edit_uv").onPress();
            check(uvStyles(screen).equals(originalUvs) && doc(screen).equals(beforeOpen),"Opening UV changed the unpainted surface");
            var originalV=originalUvs.values().stream().flatMap(style -> uvCoordinates(style))
                .mapToDouble(FaceAppearance.Uv::v).summaryStatistics();
            check(originalV.getCount()>0 && Math.abs(originalV.getMax()-originalV.getMin()-10)<.05,
                "A 10-pixel face should keep its cropped UV height: "+originalV);
            button(screen,"edit_uv").onPress();
            var originalEdges=field(call(screen,"topology"),"edges");
            dragMaterial(screen,0,top);
            dragMaterial(screen,1,front);
            var painted=doc(screen);
            check(painted.vertices().equals(beforeOpen.vertices()) && painted.connections().equals(beforeOpen.connections())
                && painted.surfaceTriangles().equals(beforeOpen.surfaceTriangles()),
                "Painting a face modified the armor mesh");
            check(originalEdges.equals(field(call(screen,"topology"),"edges")),
                "Painting a face exposed extra geometry edges");
            check(doc(screen).appearanceSurfaces(Vec3.ZERO).stream().map(s -> s.appearance().material().getPath()).collect(java.util.stream.Collectors.toSet()).equals(Set.of("red_wool","blue_wool")),"Dragging blocks must paint two different faces");
            check(mc.player.getInventory().getItem(0).getCount()==16,"Sampling a material moved inventory items");
            var select=PolyScreen.class.getDeclaredMethod("pickFace",double.class,double.class,boolean.class);
            select.setAccessible(true);select.invoke(screen,top.x,top.y,true);
            check((int)call(screen,"selectedFaceCount")==2,"Multiple painted faces could not be selected");
            checkBatchMaterial(screen,top,project(screen,new Vec3(.45,1,.2)));
            check(mc.player.getInventory().getItem(8).getCount()==16,"Batch painting moved inventory items");
            checkClearMaterials(screen,top,front);
            button(screen,"edit_uv").onPress();
            next();
        } else if (stage==8 && ticks>10) {
            saved=doc(screen);
            @SuppressWarnings("unchecked") var quads=(List<net.minecraft.client.renderer.block.model.BakedQuad>) field(screen,"previewQuads");
            var sprites=quads.stream().map(q -> q.getSprite().contents().name().getPath()).collect(java.util.stream.Collectors.toSet());
            check(sprites.containsAll(Set.of("block/red_wool","block/blue_wool")),"The preview did not bake both painted sprites");
            var panel=field(screen,"uvPanel");
            int x=(int)field(panel,"left"),y=(int)field(panel,"top"),size=(int)field(panel,"size");
            var styles=uvStyles(screen);
            var tiles=uvTiles(screen);
            var interior=styles.entrySet().stream()
                .filter(entry -> entry.getValue().material().getPath().equals("red_wool"))
                .flatMap(entry -> Arrays.stream(entry.getKey().indices()).mapToObj(id -> Map.entry(id,entry.getValue().at(entry.getKey(),id))))
                .filter(corner -> corner.getValue().u()>2 && corner.getValue().u()<14 && corner.getValue().v()>2 && corner.getValue().v()<14)
                .findFirst().orElseThrow();
            var corner=interior.getValue();
            double ux=x+corner.u()*size/16,uy=y+corner.v()*size/16;
            screen.mouseClicked(ux,uy,0);
            screen.mouseDragged(ux+size/8.0,uy,0,size/8.0,0);
            screen.mouseReleased(ux+size/8.0,uy,0);
            int moved=0;
            for (var entry : styles.entrySet()) {
                var face=entry.getKey();
                var before=entry.getValue();
                var after=materialOnTile(doc(screen),tiles.get(face));
                for (int id : face.indices()) {
                    var original=before.at(face,id);
                    boolean dragged=id==interior.getKey() && original.equals(corner) && before.material().getPath().equals("red_wool");
                    var expected=dragged ? new FaceAppearance.Uv(original.u()+2,original.v()) : original;
                    check(after.at(face,id).equals(expected),"Dragging an interior UV vertex changed the wrong corner");
                    if (dragged) moved++;
                }
            }
            check(moved>1,"The interior UV vertex should move on both connected triangles");
            saved=doc(screen);
            screen.mouseClicked(x+size/6,y+size+10,0);
            screen.mouseReleased(x+size/6,y+size+10,0);
            for (var tile : tiles.values()) {
                var style=materialOnTile(saved,tile);
                check(!style.equals(materialOnTile(doc(screen),tile)),"A selected face did not receive the batch UV rotation");
            }
            var rotated=uvStyles(screen);
            double right=x+size/16.0*rotated.values().stream().flatMap(ClassicArmorSelectionProbe::uvCoordinates).mapToDouble(FaceAppearance.Uv::u).max().orElseThrow();
            double bottom=y+size/16.0*rotated.values().stream().flatMap(ClassicArmorSelectionProbe::uvCoordinates).mapToDouble(FaceAppearance.Uv::v).max().orElseThrow();
            var begin=PolyScreen.class.getDeclaredMethod("beginUvDrag",double.class,double.class,boolean.class);
            begin.setAccessible(true);
            begin.invoke(screen,right,bottom,true);
            screen.mouseDragged(right-size/4.0,bottom-size/4.0,0,-size/4.0,-size/4.0);
            screen.mouseReleased(right-size/4.0,bottom-size/4.0,0);
            check(doc(screen).appearanceSurfaces(Vec3.ZERO).stream().map(s -> s.appearance())
                .flatMap(style -> java.util.stream.Stream.of(style.first(),style.second(),style.third()))
                .allMatch(uv -> uv.u()<=12 && uv.v()<=12),"Resizing the shared UV bounds did not update every selected face");
            saved=doc(screen);
            next();
        } else if (stage==9 && ticks==5) {
            shot(mc,"armor-face-uv.png");
            var cached=mc.level.getModelDataManager().getAt(POS).get(PolyBlockEntity.SURFACE_DOCUMENT);
            check(cached!=null && !cached.hasFaceAppearances(),"The unpainted world model was not cached before the first material save");
            button(screen,"apply").onPress();
        } else if (stage==10 && ticks>15) {
            check(doc(screen).equals(saved),"Reopening lost the cut, face materials, or UV coordinates");
            button(screen,"table").onPress();
            screen.keyPressed(GLFW.GLFW_KEY_3,0,0);
            tap(screen,project(screen,new Vec3(.45,1,.7)));
            button(screen,"edit_uv").onPress();
            var restored=uvStyles(screen);
            var restoredTiles=uvTiles(screen);
            check(!restored.isEmpty() && restored.entrySet().stream().allMatch(entry ->
                    entry.getValue().equals(materialOnTile(saved,restoredTiles.get(entry.getKey())))),
                "Reopening the UV panel did not keep the saved coordinates");
            screen.onClose();
            LogUtils.getLogger().info("ARMOR_FACE_APPEARANCE_PASS: clear selected custom materials, batch material drag, shallow-fold click cut, first material-only save and UV reopen");
            stage=999;
            mc.stop();
        }
    }

    private static void checkFoldedCut(PolyScreen screen) throws Exception {
        var original=doc(screen);
        var load=PolyScreen.class.getDeclaredMethod("loadDocument",PolyShape.class,List.class);
        load.setAccessible(true);
        var builder=PolyShape.builder();
        double[] heights={4,4,5.5,8.5};
        var faces=new ArrayList<Polyhedron.Triangle>();
        for (int i=0;i<heights.length;i++) {
            builder.addNormalVertex(5*i,heights[i],0);
            builder.addNormalVertex(5*i,heights[i],16);
            if (i==0) continue;
            faces.add(new Polyhedron.Triangle(2*i-2,2*i-1,2*i));
            faces.add(new Polyhedron.Triangle(2*i-1,2*i+1,2*i));
        }
        var folded=builder.meshFaces(faces).build();
        load.invoke(screen,folded,List.of());
        var yaw=PolyScreen.class.getDeclaredField("yaw");
        var pitch=PolyScreen.class.getDeclaredField("pitch");
        yaw.setAccessible(true);
        pitch.setAccessible(true);
        double oldYaw=yaw.getDouble(screen),oldPitch=pitch.getDouble(screen);
        yaw.setDouble(screen,0);
        pitch.setDouble(screen,1.2);
        screen.keyPressed(GLFW.GLFW_KEY_2,0,0);
        clickLine(screen,project(screen,new Vec3(0,.25,.375)),project(screen,new Vec3(15/16.0,8.5/16,.625)));
        var cut=doc(screen);
        check(cut.sameMesh(folded) && cut.materials().strokes().size()==1
                && cut.materials().strokes().getFirst().sections().size()==6,"Two clicks did not follow all three shallow faces");
        check(PolyShape.fromPacked(cut.packed()).equals(cut),"The folded cut did not survive serialization");
        yaw.setDouble(screen,oldYaw);
        pitch.setDouble(screen,oldPitch);
        load.invoke(screen,original,List.of());
        screen.keyPressed(GLFW.GLFW_KEY_1,0,0);
    }

    private static void checkDragMovement(PolyScreen screen) throws Exception {
        if (!(boolean)field(screen,"xray")) button(screen,"xray_off").onPress();
        var gizmo=field(screen,"gizmo");
        var layout=PolyScreen.class.getDeclaredMethod("axisHandles",Vec3.class);
        layout.setAccessible(true);
        for (var vertex : doc(screen).vertices()) {
            var p=vertex.position();
            var location=new Vec3(p.x()/16,p.y()/16,p.z()/16);
            var pivot=project(screen,location);
            if (pivot==null) continue;
            tap(screen,pivot);
            if (selected(screen)!=1 || (int)field(gizmo,"selected")!=vertex.id()) continue;
            var handles=layout.invoke(screen,location);
            if (handles==null) continue;
            for (var tip : (Vec3[])field(handles,"tips")) {
                if (tip==null) continue;
                var hit=pivot.lerp(tip,.8);
                screen.mouseClicked(hit.x,hit.y,0);
                if ((int)field(gizmo,"dragAxis")>=0) {
                    var before=screen.editorCamera().position();
                    screen.keyPressed(GLFW.GLFW_KEY_W,0,0);
                    screen.tick();
                    screen.keyReleased(GLFW.GLFW_KEY_W,0,0);
                    check(!before.equals(screen.editorCamera().position()) && (int)field(gizmo,"dragAxis")>=0,
                        "The forward key stopped moving the camera during an axis drag");
                    screen.mouseReleased(hit.x,hit.y,0);
                    return;
                }
                screen.mouseReleased(hit.x,hit.y,0);
            }
        }
        throw new IllegalStateException("Could not start an axis drag in world mode");
    }

    private static void clickLine(PolyScreen screen,Vec3 start,Vec3 end) throws Exception {
        var before=doc(screen);
        rightClick(screen,start);
        check(doc(screen).equals(before),"The first click changed the document");
        check(field(screen,"lineStart")!=null,"First click did not retain the cut start at "+start);
        screen.mouseMoved(end.x,end.y);
        rightClick(screen,end);
    }

    private static void rightClick(PolyScreen screen,Vec3 point) {
        screen.mouseClicked(point.x,point.y,GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        screen.mouseReleased(point.x,point.y,GLFW.GLFW_MOUSE_BUTTON_RIGHT);
    }

    private static void checkLineEndpointDrag(PolyScreen screen) throws Exception {
        var shape=doc(screen);
        var vertex=shape.vertices().stream().filter(v -> !v.type().editable() && v.position().x()==0 && v.position().z()==6)
            .findFirst().orElseThrow();
        var start=project(screen,new Vec3(0,1,.375));
        var end=project(screen,new Vec3(0,1,.5625));
        int button=GLFW.GLFW_MOUSE_BUTTON_RIGHT;
        screen.mouseMoved(start.x,start.y);
        screen.mouseClicked(start.x,start.y,button);
        check(field(screen,"endpointDrag")!=null,"The cut endpoint could not be grabbed");
        screen.mouseDragged(end.x,end.y,button,end.x-start.x,end.y-start.y);
        check(doc(screen).equals(shape),"The endpoint drag changed the document before release");
        screen.mouseReleased(end.x,end.y,button);
        var moved=doc(screen);
        check(moved.vertex(vertex.id()).position().equals(shape.bounds().point(0,16,9)),"The endpoint did not slide along the face edge");
        check(moved.editableVertexCount()==shape.editableVertexCount() && moved.compile().geometry().closed(),"The endpoint drag changed the controls or opened the mesh");
        undo(screen);
        check(doc(screen).equals(shape),"A single undo did not restore the cut endpoint");
    }

    private static void checkLegacyEndpointDrag(PolyScreen screen) throws Exception {
        var original=doc(screen);
        var mesh=original.withMaterials(SurfaceMaterials.EMPTY).editableMesh();
        var roof=java.util.stream.IntStream.range(0,mesh.baseFaces().size()).filter(i ->
            Arrays.stream(mesh.baseFaces().get(i).indices()).allMatch(id -> mesh.vertex(id).position().y()==16)).boxed().toList();
        var edges=new LinkedHashSet<PolyShape.Connection>();
        for (int index : roof) {
            int[] ids=mesh.baseFaces().get(index).indices();
            for (int i=0; i<3; i++) {
                int a=ids[i], b=ids[(i+1)%3];
                if (mesh.vertex(a).position().z()!=mesh.vertex(b).position().z())
                    edges.add(new PolyShape.Connection(Math.min(a,b),Math.max(a,b)));
            }
        }
        var points=edges.stream().sorted(Comparator.comparingDouble(edge ->
            mesh.vertex(edge.source()).position().x()+mesh.vertex(edge.target()).position().x())).map(edge -> {
            double a=mesh.vertex(edge.source()).position().z(), b=mesh.vertex(edge.target()).position().z();
            return new PolyShape.EdgePoint(edge,(6-a)/(b-a));
        }).toList();
        var load=PolyScreen.class.getDeclaredMethod("loadDocument",PolyShape.class,List.class);
        load.setAccessible(true);
        load.invoke(screen,mesh.splitFaceAlongEdges(roof,points),List.of());
        checkLineEndpointDrag(screen);
        load.invoke(screen,original,List.of());
    }

    @SuppressWarnings("unchecked")
    private static Map<Polyhedron.Triangle,FaceAppearance> uvStyles(PolyScreen screen) throws Exception {
        var styles=PolyScreen.class.getDeclaredMethod("selectedFaceStyles",Map.class);
        styles.setAccessible(true);
        return (Map<Polyhedron.Triangle,FaceAppearance>)styles.invoke(screen,new HashMap<>());
    }

    @SuppressWarnings("unchecked")
    private static Map<Polyhedron.Triangle,SurfaceMaterials.Tile> uvTiles(PolyScreen screen) throws Exception {
        var method=PolyScreen.class.getDeclaredMethod("faceStyles",Set.class,Map.class);
        method.setAccessible(true);
        return (Map<Polyhedron.Triangle,SurfaceMaterials.Tile>)field(method.invoke(screen,faces(screen),new HashMap<>()),"tiles");
    }

    private static FaceAppearance materialOnTile(PolyShape shape,SurfaceMaterials.Tile tile) {
        var corners=Set.copyOf(tile.corners());
        for (var paint : shape.materials().paints().reversed()) {
            if (!paint.tile().face().equals(tile.face()) || !Set.copyOf(paint.tile().corners()).equals(corners)) continue;
            var mapping=paint.surface(SurfaceMaterials.Point::coordinates);
            return new FaceAppearance(paint.appearance().material(),mapping.projectedUv(tile.a().coordinates()),
                mapping.projectedUv(tile.b().coordinates()),mapping.projectedUv(tile.c().coordinates()));
        }
        throw new IllegalStateException("Missing material tile "+tile);
    }

    private static java.util.stream.Stream<FaceAppearance.Uv> uvCoordinates(FaceAppearance style) {
        return java.util.stream.Stream.of(style.first(),style.second(),style.third());
    }

    private static void checkBatchMaterial(PolyScreen screen,Vec3 selected,Vec3 outside) throws Exception {
        int left=(int)call(screen,"materialBarLeft"),top=(int)call(screen,"materialBarTop");
        check(left==screen.width/2-90 && top-1==screen.height-22,"Material bar does not align with the vanilla hotbar");
        var faceAt=PolyScreen.class.getDeclaredMethod("faceAt",double.class,double.class);
        faceAt.setAccessible(true);
        var before=doc(screen);
        var styles=uvStyles(screen);
        var tiles=uvTiles(screen);
        int outsideIndex=(int)faceAt.invoke(screen,outside.x,outside.y);
        check(outsideIndex>=0 && !faces(screen).contains(outsideIndex),
            "The second paint target must be outside the selected faces");
        for (var destination : List.of(selected,outside)) {
            dragMaterial(screen,8,destination);
            var painted=doc(screen);
            check((int)call(screen,"selectedFaceCount")==2,"Batch painting cleared the face selection");
            for (var entry : styles.entrySet()) {
                var original=entry.getValue();
                var style=materialOnTile(painted,tiles.get(entry.getKey()));
                check(style.material().getPath().equals("green_wool") && style.withMaterial(original.material()).equals(original),
                    "Batch painting failed to replace the selected material while preserving UV");
            }
            screen.keyPressed(GLFW.GLFW_KEY_Z,0,GLFW.GLFW_MOD_CONTROL);
            check(doc(screen).equals(before) && uvStyles(screen).equals(styles),"One undo did not restore both painted faces and selection");
        }
    }

    private static void dragMaterial(PolyScreen screen,int slot,Vec3 destination) {
        double x=screen.width/2-90+slot*20+10,y=screen.height-2;
        screen.mouseClicked(x,y,0);
        screen.mouseDragged(destination.x,destination.y,0,destination.x-x,destination.y-y);
        screen.mouseReleased(destination.x,destination.y,0);
    }

    private static void checkClearMaterials(PolyScreen screen,Vec3 top,Vec3 front) throws Exception {
        var painted=doc(screen);
        var selected=uvStyles(screen);
        tap(screen,top);
        var oneFace=uvTiles(screen);
        check(button(screen,"clear_face_material").active,"A selected custom material could not be cleared");
        button(screen,"clear_face_material").onPress();
        for (var tile : oneFace.values()) {
            var before=materialOnTile(painted,tile);
            check(materialOnTile(doc(screen),tile).equals(before.withMaterial(null)),"Clearing a region changed its UV coordinates");
        }
        check(!button(screen,"clear_face_material").active,"A UV-only appearance was treated as a custom material");
        var select=PolyScreen.class.getDeclaredMethod("pickFace",double.class,double.class,boolean.class);
        select.setAccessible(true);select.invoke(screen,front.x,front.y,true);
        button(screen,"clear_face_material").onPress();
        var cleared=doc(screen);
        check(cleared.appearanceSurfaces(Vec3.ZERO).stream().allMatch(surface -> surface.appearance().material()==null),
            "A remaining custom material was not cleared from the selection");
        check(PolyShape.fromPacked(cleared.packed()).equals(cleared),"Cleared materials or retained UVs did not survive serialization");
        undo(screen);
        undo(screen);
        check(doc(screen).equals(painted),"Undo did not restore the two paint overrides");
        select.invoke(screen,front.x,front.y,true);
        check(uvStyles(screen).equals(selected),"Restoring the selection changed the painted UV styles");
    }

    private static PolyShape partitionedCell(int index) {
        var builder=PolyShape.builder();
        int height=index==2?14:8;
        builder.addNormalVertex(0,8,0);
        builder.addNormalVertex(0,8,16);
        builder.addNormalVertex(16,height,0);
        builder.addNormalVertex(16,height,16);
        var faces=new ArrayList<>(List.of(new Polyhedron.Triangle(0,1,2),new Polyhedron.Triangle(1,3,2)));
        if (index<2) {
            int a=builder.addNormalVertex(16,0,0);
            int b=builder.addNormalVertex(16,0,16);
            faces.add(new Polyhedron.Triangle(2,a,b));
            faces.add(new Polyhedron.Triangle(2,b,3));
        }
        return builder.meshFaces(faces).build();
    }

    private static void checkGroupLineCut(Minecraft mc) throws Exception {
        if (stage==5 && mc.screen==null && ticks>10) {
            openGroup(mc);
            next();
            return;
        }
        if (stage==7 && mc.screen==null && ticks>10) {
            Set<String> sprites=new HashSet<>();
            for (int i=0;i<3;i++) {
                var block=(PolyBlockEntity)mc.level.getBlockEntity(POS.east(i));
                check(block.document().sameMesh(groupMeshes.get(i)),"Saving changed an existing cell mesh");
                var quads=worldQuads(mc,block);
                double before=groupRenderAreas.get(i), after=renderArea(quads);
                check(Math.abs(after-before)<1e-6,"Painting changed the rendered area of cell "+i+": "+before+" -> "+after);
                for (var quad : quads) sprites.add(quad.getSprite().contents().name().getPath());
                var lines=block.document().materialStrokes(Vec3.ZERO);
                check(lines.size()==1 && lines.getFirst().id().equals(saved.materials().strokes().getFirst().id()),
                    "A cell lost its exterior divider or got a separate editable line");
                for (var part : lines.getFirst().sections())
                    check(part.start().y>=.5-1e-8 && part.end().y>=.5-1e-8,"The divider extended down an inside wall");
            }
            check(sprites.containsAll(Set.of("block/red_wool","block/blue_wool")),
                "The world renderer did not bake both painted materials");
            check(((PolyBlockEntity)mc.level.getBlockEntity(POS.east(3))).revision()==0,"Saving included a neighboring ungrouped cell");
            openGroup(mc);
            next();
            return;
        }
        if (!(mc.screen instanceof ArmorGroupScreen screen)) return;
        if ((stage==5 || stage==7) && ticks>12)
            check((boolean)field(screen,"waiting"),"Applying the material changes failed: "+field(screen,"error"));
        if (stage==3 && ticks>20) {
            check(((ArmorGroupMenu)screen.getMenu()).members().size()==3,"The group does not contain all fixture blocks");
            viewGroupDivider(screen);
            screen.keyPressed(GLFW.GLFW_KEY_2,0,0);
            next();
        } else if (stage==4 && ticks>10) {
            var before=doc(screen);
            var start=project(screen,new Vec3(0,.5,.375));
            var end=project(screen,new Vec3(3,.875,.625));
            screen.mouseClicked(start.x,start.y,0);
            screen.mouseDragged(end.x,end.y,0,end.x-start.x,end.y-start.y);
            screen.mouseReleased(end.x,end.y,0);
            check(doc(screen).equals(before)&&field(screen,"lineStart")==null,"Dragging with left click started a cut");
            rightClick(screen,start);
            screen.keyPressed(GLFW.GLFW_KEY_ESCAPE,0,0);
            check(mc.screen==screen && field(screen,"lineStart")==null && doc(screen).equals(before),"Escape did not cancel just the cut");
            clickLine(screen,start,end);
            saved=doc(screen);
            check(saved.sameMesh(before) && saved.materials().strokes().size()==1
                && saved.materials().strokes().getFirst().sections().size()>=6,
                "Two clicks did not add one surface divider across three cells");
            button(screen,"apply").onPress();
            check(!((FaceSavePrompt)field(screen,"faceSavePrompt")).active(),"Saving a divider tried to validate the open mesh as a solid");
            next();
        } else if (stage==6 && ticks>10) {
            check(doc(screen).equals(saved) && !doc(screen).hasFaceAppearances(),"Reopening lost the unpainted divider");
            viewGroupDivider(screen);
            screen.keyPressed(GLFW.GLFW_KEY_2,0,0);
            checkOrangeSnap(screen,saved);
            screen.keyPressed(GLFW.GLFW_KEY_3,0,0);
            var mesh=saved;
            dragMaterial(screen,0,project(screen,new Vec3(.6,.5,.2)));
            dragMaterial(screen,1,project(screen,new Vec3(.6,.5,.8)));
            saved=doc(screen);
            check(saved.sameMesh(mesh) && saved.appearanceSurfaces(Vec3.ZERO).stream().map(patch -> patch.appearance().material().getPath())
                .collect(java.util.stream.Collectors.toSet()).equals(Set.of("red_wool","blue_wool")),
                "The two sides of the divider did not accept separate materials");
            button(screen,"apply").onPress();
            check(!((FaceSavePrompt)field(screen,"faceSavePrompt")).active(),"Saving paint tried to validate the open mesh as a solid");
            next();
        } else if (stage==8 && ticks>10) {
            check(doc(screen).equals(saved),"Reopening the group lost the divider or paint");
            screen.keyPressed(GLFW.GLFW_KEY_2,0,0);
            screen.keyPressed(GLFW.GLFW_KEY_A,0,GLFW.GLFW_MOD_CONTROL);
            screen.keyPressed(GLFW.GLFW_KEY_DELETE,0,0);
            check(doc(screen).materials().strokes().isEmpty() && doc(screen).sameMesh(saved)
                && doc(screen).samePaint(saved),"Deleting the divider did not preserve the original faces and paint");
            undo(screen);
            check(doc(screen).equals(saved),"Undo did not restore the single divider");
            LogUtils.getLogger().info("GROUP_ARMOR_LINE_CUT_PASS: snapped a second cut onto the divider, saved and reopened the unpainted divider, baked two materials, preserved render coverage, saved paint, deleted and undid");
            stage=999;
            mc.stop();
        }
    }

    private static void checkOrangeSnap(PolyScreen screen,PolyShape before) throws Exception {
        var first=before.materialStrokes(Vec3.ZERO).getFirst().sections().getFirst();
        var direction=first.end().subtract(first.start()).normalize();
        var cursor=first.start().add(direction.scale(13.28/16));
        var snapped=first.start().add(direction.scale(13.0/16));
        rightClick(screen,project(screen,cursor));
        rightClick(screen,project(screen,new Vec3(0,.5,.9375)));
        var after=doc(screen);
        check(after.materials().strokes().size()==2 && after.sameMesh(before),
            "Starting a cut on the orange divider did not add a second material stroke: "+field(screen,"error"));
        var start=after.materialStrokes(Vec3.ZERO).getLast().sections().getFirst().start();
        check(start.distanceTo(snapped)<1e-6,"The orange divider used a raw cursor point instead of the pixel grid: "+start);
        undo(screen);
        check(doc(screen).equals(before),"Undo did not restore the divider after snapping");
    }

    private static void viewGroupDivider(PolyScreen screen) throws Exception {
        button(screen,"table").onPress();
        if (!(boolean)field(screen,"xray")) button(screen,"xray_off").onPress();
        var yaw=PolyScreen.class.getDeclaredField("yaw");
        var pitch=PolyScreen.class.getDeclaredField("pitch");
        yaw.setAccessible(true);pitch.setAccessible(true);
        yaw.setDouble(screen,0);pitch.setDouble(screen,1.2);
    }

    private static List<BakedQuad> worldQuads(Minecraft mc,PolyBlockEntity block) {
        var pos=block.getBlockPos();
        var state=block.getBlockState();
        var model=mc.getBlockRenderer().getBlockModel(state);
        var cached=mc.level.getModelDataManager().getAt(pos);
        check(block.document().equals(cached.get(PolyBlockEntity.SURFACE_DOCUMENT)),"The world model has a stale armor document");
        var data=model.getModelData(mc.level,pos,state,cached);
        var quads=new ArrayList<BakedQuad>();
        for (var layer : model.getRenderTypes(state,RandomSource.create(42),data)) {
            quads.addAll(model.getQuads(state,null,RandomSource.create(42),data,layer));
            for (var side : Direction.values()) quads.addAll(model.getQuads(state,side,RandomSource.create(42),data,layer));
        }
        check(!quads.isEmpty(),"No quads from "+model.getClass().getName()+" for "+block.getMaterial()
            +" on "+block.poly().faces().size()+" faces at "+pos);
        return quads;
    }

    private static double renderArea(List<BakedQuad> quads) {
        double area=0;
        for (var quad : quads) {
            var origin=quadPoint(quad,0);
            var first=quadPoint(quad,1).subtract(origin);
            var middle=quadPoint(quad,2).subtract(origin);
            var last=quadPoint(quad,3).subtract(origin);
            area+=(first.cross(middle).length()+middle.cross(last).length())*.5;
        }
        return area;
    }

    private static Vec3 quadPoint(BakedQuad quad,int index) {
        var vertices=quad.getVertices();
        int offset=index*(vertices.length/4);
        return new Vec3(Float.intBitsToFloat(vertices[offset]),Float.intBitsToFloat(vertices[offset+1]),
            Float.intBitsToFloat(vertices[offset+2]));
    }

    private static boolean hasWall(PolyShape shape, int x) {
        return shape.baseFaces().stream().anyMatch(t -> shape.vertex(t.a()).position().x()==x
            && shape.vertex(t.b()).position().x()==x && shape.vertex(t.c()).position().x()==x);
    }

    private static void checkGroupVertexLimit(Minecraft mc) throws Exception {
        if (stage==6 && mc.screen==null) {
            openGroup(mc);
            next();
            return;
        }
        if (!(mc.screen instanceof ArmorGroupScreen screen)) return;
        var menu = (ArmorGroupMenu) screen.getMenu();
        var cellError = Component.translatable("screen.create_fire_control.polyhedron.error.cell_vertex_limit");
        if (stage==3 && ticks>20) {
            check(menu.members().size()==6 && menu.vertexLimit()==1536, "A sparse selection must count its six members, not the twelve cells in its bounds");
            var bounds = menu.document.bounds();
            var builder = PolyShape.builder(bounds);
            for (var member : SPARSE_GROUP) {
                var offset = member.subtract(menu.origin());
                int count = member.equals(POS) ? 256 : 220;
                for (int i=0;i<count;i++) builder.addNormalVertex(offset.getX()*16+1+(i%25)/10.0, 2+(i/25)/10.0, offset.getZ()*16+1);
            }
            builder.addVertex(VertexType.CUT,bounds.point(2,5,16));
            saved = builder.meshFaces(List.of()).build();
            var fullGroup = saved.toBuilder();
            for (var member : SPARSE_GROUP.subList(1,SPARSE_GROUP.size())) {
                var offset = member.subtract(menu.origin());
                for (int i=0;i<36;i++) fullGroup.addNormalVertex(16*offset.getX()+4,8+i/10.0,16*offset.getZ()+4);
            }
            check(menu.vertexLimitError(fullGroup.build()).isEmpty(), "A hidden cut point used the last slot in the group budget");
            var load = PolyScreen.class.getDeclaredMethod("loadDocument",PolyShape.class,List.class);
            load.setAccessible(true);
            load.invoke(screen,saved,List.of());
            var rows = (List<?>) field(screen,"rows");
            ((String[]) rows.get(256))[2] = "15.999";
            button(screen,"apply").onPress();
            check(field(screen,"error").equals(cellError) && !((FaceSavePrompt) field(screen,"faceSavePrompt")).active(),
                    "Moving a vertex into a full cell must block saving before the face confirmation");
            load.invoke(screen,saved,List.of());
            var create = PolyScreen.class.getDeclaredMethod("createVertex",VertexType.class,Polyhedron.Point.class);
            create.setAccessible(true);
            create.invoke(screen,VertexType.NORMAL,bounds.point(2,4,16));
            check(doc(screen).equals(saved) && field(screen,"error").equals(cellError), "Adding a shared vertex bypassed the full cell");
            create.invoke(screen,VertexType.NORMAL,bounds.point(2,4,17));
            check(doc(screen).vertices().size()==saved.vertices().size()+1, "A different cell should still accept vertices");
            saved = doc(screen);
            var oversized = saved.toBuilder();
            oversized.addNormalVertex(2,4,16);
            PacketDistributor.sendToServer(new ApplyArmorGroupPayload(menu.containerId,oversized.build().packed(),true));
            next();
        } else if (stage==4 && ticks>10) {
            check(field(screen,"error").equals(cellError), "The server did not reject an overfilled cell");
            button(screen,"apply").onPress();
            check(((FaceSavePrompt) field(screen,"faceSavePrompt")).active(), "The open draft did not reach the save confirmation");
            next();
        } else if (stage==5 && ticks>5) {
            screen.keyPressed(GLFW.GLFW_KEY_LEFT,0,0);
            screen.keyPressed(GLFW.GLFW_KEY_ENTER,0,0);
            next();
        } else if (stage==7 && ticks>10) {
            check(doc(screen).equals(saved), "Reopening lost vertices from the saved group draft");
            check(doc(screen).editableVertexCount()==1357 && doc(screen).vertices().size()==1358,
                    "The hidden cut point was counted or lost when reopening the group");
            check(saved.vertices().size()>1024, "The draft did not exceed the old group codec limit");
            screen.onClose();
            LogUtils.getLogger().info("GROUP_ARMOR_VERTEX_LIMIT_PASS: sparse selection, per-cell limit, saved and reopened {} editable vertices with hidden cut points",saved.editableVertexCount());
            stage=999;
            mc.stop();
        }
    }
    private static void checkGroupPreview(Minecraft mc) throws Exception {
        if(stage==3&&ticks>20&&mc.screen instanceof ArmorGroupScreen s){
            if((boolean)field(s,"xray"))button(s,"xray_on").onPress();
            button(s,"table").onPress();next();return;
        }
        if(stage>=4&&ticks>5&&mc.screen instanceof ArmorGroupScreen s){
            check(!(boolean)field(s,"worldMode")&&!(boolean)field(s,"xray"),"Group depth check requires table mode with x-ray off");
            var group=doc(s);
            check(group.bounds().z()==64,"Group depth check requires four connected blocks");
            var vertices=group.vertices().stream().map(PolyShape.Vertex::position).toList();
            var points=vertices.stream().map(p->projectUnchecked(s,new Vec3(p.x()/16,p.y()/16,p.z()/16))).toList();
            int corner=vertices.indexOf(group.bounds().point(0,0,0));
            check(corner>=0&&pointVisible(s,points.get(corner)),"The far silhouette vertex disappeared with x-ray off");
            check(points.stream().allMatch(p->Math.abs(p.z)<1),"Group preview projected vertices outside the depth range");
            var silhouette=points.get(corner);
            if(stage<8){
                // Move the silhouette across physical pixels and allow the depth buffer to update.
                s.mouseClicked(silhouette.x,silhouette.y,1);
                s.mouseDragged(silhouette.x+2,silhouette.y,1,2,0);
                s.mouseReleased(silhouette.x+2,silhouette.y,1);
                next();return;
            }
            tap(s,silhouette);
            check(selected(s)==1&&(int)field(field(s,"gizmo"),"selected")==corner,"The far silhouette vertex could not be selected");
            boolean occluded=false;
            for(var point:points)if(!pointVisible(s,point)){occluded=true;break;}
            check(occluded,"Group preview lost vertex occlusion");
            s.onClose();
            LogUtils.getLogger().info("GROUP_ARMOR_PREVIEW_DEPTH_PASS: silhouette vertex visibility and picking, with occlusion preserved");stage=999;mc.stop();
        }
    }
    private static void box(PolyScreen s) throws Exception {List<Vec3> points=new ArrayList<>();for(int i=0;i<doc(s).vertices().size();i++)points.add(point(s,i));points.removeIf(Objects::isNull);double x0=points.stream().mapToDouble(p->p.x).min().orElseThrow()-15,y0=points.stream().mapToDouble(p->p.y).min().orElseThrow()-15,x1=points.stream().mapToDouble(p->p.x).max().orElseThrow()+15,y1=points.stream().mapToDouble(p->p.y).max().orElseThrow()+15;Object marquee=field(s,"marquee");Method begin=marquee.getClass().getDeclaredMethod("begin",double.class,double.class);begin.setAccessible(true);begin.invoke(marquee,x0,y0);s.mouseDragged(x1,y1,0,x1-x0,y1-y0);s.mouseReleased(x1,y1,0);}
    private static void undo(PolyScreen s){s.keyPressed(GLFW.GLFW_KEY_Z,0,GLFW.GLFW_MOD_CONTROL);}
    private static void tap(PolyScreen s,Vec3 p){check(p!=null,"Element not projected");s.mouseClicked(p.x,p.y,0);s.mouseReleased(p.x,p.y,0);}
    private static Vec3 point(PolyScreen s,int i) throws Exception{var p=doc(s).vertices().get(i).position();return project(s,new Vec3(p.x()/16,p.y()/16,p.z()/16));}
    private static Vec3 project(PolyScreen s,Vec3 p) throws Exception{var m=PolyScreen.class.getDeclaredMethod("editProject",Vec3.class);m.setAccessible(true);return (Vec3)m.invoke(s,p);}
    private static Vec3 projectUnchecked(PolyScreen s,Vec3 p){try{return project(s,p);}catch(Exception e){throw new RuntimeException(e);}}
    private static boolean visible(PolyScreen s,Vec3 p) throws Exception {var o=field(s,"overlay");var m=o.getClass().getDeclaredMethod("visible",Vec3.class);m.setAccessible(true);return (boolean)m.invoke(o,p);}
    private static boolean pointVisible(PolyScreen s,Vec3 p) throws Exception {var o=field(s,"overlay");var m=o.getClass().getDeclaredMethod("pointVisible",Vec3.class);m.setAccessible(true);return (boolean)m.invoke(o,p);}
    private static boolean visibleUnchecked(PolyScreen s,Vec3 p){try{return visible(s,p);}catch(Exception e){throw new RuntimeException(e);}}
    private static int selected(PolyScreen s) throws Exception{var gizmo=field(s,"gizmo");var m=gizmo.getClass().getDeclaredMethod("selectedCount");m.setAccessible(true);return (int)m.invoke(gizmo);}
    private static Set<?> edges(PolyScreen s) throws Exception{return (Set<?>)field(s,"selectedConnections");}
    private static Set<?> faces(PolyScreen s) throws Exception{return (Set<?>)field(s,"selectedFaces");}
    private static PolyShape doc(PolyScreen s) throws Exception{return (PolyShape)field(s,"document");}
    private static Object field(Object o,String key) throws Exception{var f=(o instanceof PolyScreen?PolyScreen.class:o.getClass()).getDeclaredField(key);f.setAccessible(true);return f.get(o);}
    private static Object call(PolyScreen s,String key) throws Exception{var m=PolyScreen.class.getDeclaredMethod(key);m.setAccessible(true);return m.invoke(s);}
    private static Button button(PolyScreen s,String key){return s.children().stream().filter(c->c instanceof Button b&&b.getMessage().equals(Component.translatable("screen.create_fire_control.polyhedron."+key))).map(Button.class::cast).findFirst().orElseThrow();}
    private static void open(Minecraft mc){mc.getSingleplayerServer().execute(()->{var server=mc.getSingleplayerServer();Copypoly.POLY.get().openEditor(server.overworld(),POS,server.getPlayerList().getPlayers().getFirst());});}
    private static void shot(Minecraft mc,String name){Screenshot.grab(mc.gameDirectory,name,mc.getMainRenderTarget(),m->{});}
    private static void next(){stage++;ticks=0;}
    private static void check(boolean ok,String message){if(!ok)throw new IllegalStateException(message);}
}

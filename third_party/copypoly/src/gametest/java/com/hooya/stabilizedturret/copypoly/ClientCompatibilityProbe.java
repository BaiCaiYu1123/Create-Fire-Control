// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// CopyPoly 1.9.1; see third_party/copypoly/LICENSE.

package com.hooya.stabilizedturret.copypoly;

import com.hooya.stabilizedturret.copypoly.client.PolyModel;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.content.armor.ArmorMesh;
import com.hooya.stabilizedturret.content.armor.PolyArmorAccess;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.content.decoration.copycat.CopycatModel;
import com.simibubi.create.content.decoration.copycat.CopycatPanelBlock;
import com.simibubi.create.content.decoration.palettes.AllPaletteBlocks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.WeightedBakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.model.data.ModelData;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Opt-in client startup/model check; never present in the release jar. */
@EventBusSubscriber(modid=Copypoly.MODID,value=Dist.CLIENT)
public final class ClientCompatibilityProbe {
    private static boolean finished;
    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (finished || !Boolean.getBoolean("copypoly.clientSmoke")) return;
        var client=Minecraft.getInstance();
        if (client.screen==null || client.getOverlay()!=null) return;
        finished=true;
        var model=client.getBlockRenderer().getBlockModel(Copypoly.POLY.get().defaultBlockState());
        if (!(model instanceof PolyModel poly)) throw new IllegalStateException("CopyPoly model wrapper was not registered");
        if (poly.getQuads(null,null,RandomSource.create()).isEmpty()) throw new IllegalStateException("CopyPoly item mesh is empty");
        var tetra=Polyhedron.of(Polyhedron.parse("0,0,0;16,0,0;0,16,0;0,0,16"));
        for(var block:new net.minecraft.world.level.block.Block[]{Blocks.STONE,Blocks.GLASS,Blocks.RED_STAINED_GLASS,
                Blocks.OAK_LEAVES,Blocks.GRASS_BLOCK,Blocks.OAK_LOG,AllBlocks.ROSE_QUARTZ_TILES.get()}) {
            var quads=poly.preview(tetra,block.defaultBlockState());
            if(quads.isEmpty()) throw new IllegalStateException("CopyPoly preview mesh is empty for "+block);
            for(var quad:quads) {
                if(quad.getSprite().contents().name().getPath().equals("missingno"))
                    throw new IllegalStateException("CopyPoly preview has missing texture for "+block);
            }
        }
        checkConnectedTextures(client,poly,AllPaletteBlocks.FRAMED_GLASS.getDefaultState());
        checkPartialTextureEdge(poly,AllBlocks.ANDESITE_CASING.getDefaultState());
        if (Boolean.getBoolean("copypoly.fusionTextureSmoke")) {
            checkConnectedTextures(client,poly,Blocks.GOLD_BLOCK.defaultBlockState());
            checkPartialTextureEdge(poly,Blocks.GOLD_BLOCK.defaultBlockState());
        }
        checkCreateCopycatPanel(client,poly);
        com.mojang.logging.LogUtils.getLogger().info("CopyPoly client compatibility probe passed: model registration, item mesh, seven material meshes");
        client.stop();
    }

    private static void checkConnectedTextures(Minecraft client,PolyModel model,BlockState glass) {
        var state = Copypoly.POLY.get().defaultBlockState();
        var source = client.getBlockRenderer().getBlockModel(glass);
        var slab = Polyhedron.of(Polyhedron.CUBE_POINTS.stream().map(p -> new Polyhedron.Point(p.x(),p.y()/4,p.z())).toList());
        var raised = Polyhedron.of(slab.points().stream().map(p -> new Polyhedron.Point(p.x(),p.y()+12,p.z())).toList());
        var pos = BlockPos.ZERO;
        var next = pos.east();
        var enabled = modelData(slab,glass,true).build();
        var disabled = modelData(slab,glass,false).build();
        var single = new TextureWorld(Map.of(pos,state),Map.of(pos,enabled));
        var pair = Map.of(pos,state,next,state);
        var isolated = topUv(model,state,single,pos,enabled);
        var aligned = new TextureWorld(pair,Map.of(pos,enabled,next,enabled));
        check(!topUv(model,state,aligned,pos,enabled).equals(isolated),"Aligned slabs kept the isolated tile");
        var gap = new TextureWorld(pair,Map.of(pos,enabled,next,modelData(raised,glass,true).build()));
        check(topUv(model,state,gap,pos,enabled).equals(isolated),"Separated slabs selected a connected tile");
        var switched = new TextureWorld(pair,Map.of(pos,enabled,next,disabled));
        check(topUv(model,state,switched,pos,enabled).equals(isolated),"A disabled neighbor still affects the tile");
        check(topUv(model,state,aligned,pos,disabled).equals(isolated),"The disabled block still selects a connected tile");

        var full = modelData(Polyhedron.CUBE,glass,true).build();
        var regular = new TextureWorld(Map.of(pos,state,next,glass),Map.of(pos,full));
        check(state.getAppearance(regular,pos,Direction.UP,glass,next)==glass,"Create material could not see the copied appearance");
        check(!topUv(model,state,regular,pos,full).equals(
            topUv(model,state,new TextureWorld(Map.of(pos,state),Map.of(pos,full)),pos,full)),"Ordinary Create glass kept the isolated tile");
        var regularOnly = new TextureWorld(Map.of(next,glass),Map.of());
        var regularOff = new TextureWorld(regular.blocks(),Map.of(pos,modelData(Polyhedron.CUBE,glass,false).build()));
        var regularIsolated = topUv(source,glass,regularOnly,next);
        check(!topUv(source,glass,regular,next).equals(regularIsolated),"Ordinary material kept its isolated tile next to connected armor");
        check(topUv(source,glass,regularOff,next).equals(regularIsolated),"Ordinary material still connects to disabled armor");

        var damage = modelData(Polyhedron.CUBE,glass,true)
            .with(PolyArmorAccess.MESH,ArmorMesh.of(slab)).build();
        var damagedSingle = topUv(model,state,new TextureWorld(Map.of(pos,state),Map.of(pos,damage)),pos,damage);
        var damagedPair = new TextureWorld(pair,Map.of(pos,damage,next,enabled));
        check(!topUv(model,state,damagedPair,pos,damage).equals(damagedSingle),"Damage renderer ignored its connected tile");
        var damagedGap = new TextureWorld(pair,Map.of(pos,damage,next,full));
        check(topUv(model,state,damagedGap,pos,damage).equals(damagedSingle),"Damage renderer used the uncut cube for its seam");

        var wrapped = new WeightedBakedModel.Builder().add(source,1).add(source,1).build();
        var cell = TextureConnections.polyCell(enabled);
        var connected = new TextureConnections.Neighborhood(aligned,pos,cell,Map.of());
        var alone = new TextureConnections.Neighborhood(single,pos,cell,Map.of());
        var wrappedConnected = PolyModel.previewLayers(cell,wrapped,pos,connected,false).values().stream().flatMap(List::stream).toList();
        var wrappedIsolated = PolyModel.previewLayers(cell,wrapped,pos,alone,false).values().stream().flatMap(List::stream).toList();
        check(!topUv(wrappedConnected).equals(topUv(wrappedIsolated)),"An outer weighted model hid the material's connected tile");
        com.mojang.logging.LogUtils.getLogger().info("POLY_TEXTURES_PASS: {} active, raised, disabled, ordinary neighbor, damage and wrapped ModelData",glass);
    }

    private static void checkPartialTextureEdge(PolyModel model, BlockState material) {
        var pos = BlockPos.ZERO;
        var next = pos.east();
        var armor = Copypoly.POLY.get().defaultBlockState();
        var slab = Polyhedron.of(Polyhedron.CUBE_POINTS.stream().map(p -> new Polyhedron.Point(p.x(),p.y()/4,p.z())).toList());
        var shortRamp = Polyhedron.of(Polyhedron.CUBE_POINTS.stream()
            .map(p -> new Polyhedron.Point(p.x(),p.y()*(.25+p.x()/64),p.z()/2)).toList());
        var slabData = modelData(slab,material,true).build();
        var rampData = modelData(shortRamp,material,true).build();
        var both = Map.of(pos,armor,next,armor);
        var isolated = new TextureWorld(Map.of(pos,armor),Map.of(pos,slabData));
        var fullJoint = new TextureWorld(both,Map.of(pos,slabData,next,slabData));
        var partial = new TextureWorld(both,Map.of(pos,slabData,next,rampData));
        var rampOnly = new TextureWorld(Map.of(next,armor),Map.of(next,rampData));

        var connectedUv = sampleTop(quads(model,armor,fullJoint,pos,slabData),.94,.21);
        var isolatedQuads = quads(model,armor,isolated,pos,slabData);
        var partialQuads = quads(model,armor,partial,pos,slabData);
        check(!connectedUv.near(sampleTop(isolatedQuads,.94,.21)),"The fixture has no connected edge on this material");
        check(connectedUv.near(sampleTop(partialQuads,.94,.21)),"The touching half of the folded seam kept its border");
        check(sampleTop(isolatedQuads,.94,.73).near(sampleTop(partialQuads,.94,.73)),"The open half of the edge lost its border");
        check(!sampleTop(quads(model,armor,partial,next,rampData),.06,.21)
            .near(sampleTop(quads(model,armor,rampOnly,next,rampData),.06,.21)),"The short ramp did not connect from its side");
        com.mojang.logging.LogUtils.getLogger().info("POLY_PARTIAL_TEXTURE_PASS: {} folded edge, open span and opposite side",material);
    }

    private static void checkCreateCopycatPanel(Minecraft client,PolyModel model) {
        var pos = BlockPos.ZERO;
        var next = pos.east();
        var state = Copypoly.POLY.get().defaultBlockState();
        var glass = AllPaletteBlocks.FRAMED_GLASS.getDefaultState();
        var panel = AllBlocks.COPYCAT_PANEL.getDefaultState().setValue(CopycatPanelBlock.FACING,Direction.DOWN);
        var panelData = ModelData.builder().with(CopycatModel.MATERIAL_PROPERTY,glass).build();
        var panelOnly = new TextureWorld(Map.of(next,panel),Map.of(next,panelData));
        var bounds = panel.getShape(panelOnly,next).bounds();
        var slab = Polyhedron.of(Polyhedron.CUBE_POINTS.stream()
            .map(p -> new Polyhedron.Point(p.x(),16*bounds.minY+p.y()*(bounds.maxY-bounds.minY),p.z())).toList());
        var armorData = modelData(slab,glass,true).build();
        var pair = new TextureWorld(Map.of(pos,state,next,panel),Map.of(pos,armorData,next,panelData));
        var armorOnly = new TextureWorld(Map.of(pos,state),Map.of(pos,armorData));
        var panelModel = client.getBlockRenderer().getBlockModel(panel);
        check(!topUv(model,state,pair,pos,armorData).equals(topUv(model,state,armorOnly,pos,armorData)),
            "Armor did not select the connected tile next to a Create copycat panel");
        check(!topUv(panelModel,panel,pair,next).equals(topUv(panelModel,panel,panelOnly,next)),
            "A Create copycat panel did not select the connected tile next to armor");
        com.mojang.logging.LogUtils.getLogger().info("POLY_TEXTURES_PASS: Create copycat panel connects to armor in both directions");
    }

    private static ModelData.Builder modelData(Polyhedron shape,BlockState glass,boolean enabled) {
        return ModelData.builder().with(PolyBlockEntity.GEOMETRY,shape).with(CopycatModel.MATERIAL_PROPERTY,glass)
            .with(PolyBlockEntity.TEXTURE_SETTINGS,new PolyBlockEntity.TextureSettings(glass,enabled));
    }

    private static List<Integer> topUv(PolyModel model,BlockState state,TextureWorld world,BlockPos pos,ModelData data) {
        return topUv(quads(model,state,world,pos,data));
    }

    private static List<BakedQuad> quads(PolyModel model,BlockState state,TextureWorld world,BlockPos pos,ModelData data) {
        return model.getQuads(state,null,RandomSource.create(42),model.getModelData(world,pos,state,data),null);
    }

    private record UV(double u, double v) {
        boolean near(UV other) { return Math.abs(u-other.u)<1e-6 && Math.abs(v-other.v)<1e-6; }
    }

    private static UV sampleTop(List<BakedQuad> quads, double x, double z) {
        for (var quad : quads) {
            if (quad.getDirection()!=Direction.UP) continue;
            var vertices = quad.getVertices();
            int stride = vertices.length/4;
            double x0 = component(vertices,0), z0 = component(vertices,2);
            double x1 = component(vertices,stride)-x0, z1 = component(vertices,stride+2)-z0;
            double x2 = component(vertices,2*stride)-x0, z2 = component(vertices,2*stride+2)-z0;
            double determinant = x1*z2-z1*x2;
            if (Math.abs(determinant)<1e-9) continue;
            double a = ((x-x0)*z2-(z-z0)*x2)/determinant;
            double b = (x1*(z-z0)-z1*(x-x0))/determinant;
            double c = 1-a-b;
            if (a<-1e-7 || b<-1e-7 || c<-1e-7) continue;
            return new UV(c*component(vertices,4)+a*component(vertices,stride+4)+b*component(vertices,2*stride+4),
                c*component(vertices,5)+a*component(vertices,stride+5)+b*component(vertices,2*stride+5));
        }
        throw new IllegalStateException("No upward quad at " + x + ", " + z);
    }

    private static float component(int[] vertices, int i) {
        return Float.intBitsToFloat(vertices[i]);
    }

    private static List<Integer> topUv(BakedModel model,BlockState state,TextureWorld world,BlockPos pos) {
        var data = model.getModelData(world,pos,state,world.getModelData(pos));
        var quads = new ArrayList<>(model.getQuads(state,Direction.UP,RandomSource.create(42),data,null));
        quads.addAll(model.getQuads(state,null,RandomSource.create(42),data,null));
        return topUv(quads);
    }

    private static List<Integer> topUv(List<BakedQuad> quads) {
        var upward = quads.stream().filter(q -> q.getDirection()==Direction.UP).toList();
        // A double-sided damage mesh also emits the back of its bottom face with Direction.UP.
        float top = (float) upward.stream().mapToDouble(ClientCompatibilityProbe::firstVertexHeight).max().orElseThrow();
        var uv = upward.stream().filter(q -> firstVertexHeight(q)==top).flatMap(q -> {
            int[] vertices = q.getVertices();
            int stride = vertices.length/4;
            return Arrays.stream(new int[]{vertices[4],vertices[5],vertices[stride+4],vertices[stride+5],
                vertices[2*stride+4],vertices[2*stride+5],vertices[3*stride+4],vertices[3*stride+5]}).boxed();
        }).sorted().toList();
        check(!uv.isEmpty(),"No top faces to compare");
        return uv;
    }

    private static float firstVertexHeight(BakedQuad quad) {
        return Float.intBitsToFloat(quad.getVertices()[1]);
    }

    private static void check(boolean value,String reason) {
        if (!value) throw new IllegalStateException(reason);
    }

    private record TextureWorld(Map<BlockPos,BlockState> blocks,Map<BlockPos,ModelData> data) implements BlockAndTintGetter {
        @Override public BlockState getBlockState(BlockPos pos) { return blocks.getOrDefault(pos,Blocks.AIR.defaultBlockState()); }
        @Override public ModelData getModelData(BlockPos pos) { return data.getOrDefault(pos,ModelData.EMPTY); }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        @Override public int getHeight() { return 384; }
        @Override public int getMinBuildHeight() { return -64; }
        @Override public float getShade(Direction side,boolean shaded) { return 1; }
        @Override public LevelLightEngine getLightEngine() { throw new IllegalStateException("Unexpected lighting query"); }
        @Override public int getBlockTint(BlockPos pos,ColorResolver resolver) { return 0xffffff; }
    }
}

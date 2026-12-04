// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// CopyPoly 1.9.1; see third_party/copypoly/LICENSE.

package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.content.armor.ArmorMesh;
import com.hooya.stabilizedturret.content.armor.PolyArmorAccess;
import com.hooya.stabilizedturret.copypoly.*;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.TextureSurface;
import com.hooya.stabilizedturret.copypoly.geometry.TextureSurface.Patch;
import com.hooya.stabilizedturret.copypoly.geometry.TextureSurface.Range;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.content.decoration.copycat.CopycatModel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.block.model.*;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.*;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.util.RandomSource;
import net.neoforged.neoforge.client.ChunkRenderTypeSet;
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import net.neoforged.neoforge.client.model.data.*;
import net.neoforged.neoforge.common.util.TriState;
import java.util.*;

/** Builds immutable mesh snapshots on chunk rebuild; getQuads itself only performs lookups. */
public class PolyModel extends BakedModelWrapper<BakedModel> {
    private record Mesh(Map<RenderType,List<BakedQuad>> layers, TextureAtlasSprite particle) {}
    private record Piece(Patch patch, Range u, Range v) {}
    private record Key(List<Piece> pieces, List<BakedQuad> source, boolean twoSided) {}
    private record RawKey(TextureSurface surface, BlockState material, boolean twoSided) {}
    private static final ModelProperty<Mesh> MESH = new ModelProperty<>();
    private final Map<Key,List<BakedQuad>> cache = Collections.synchronizedMap(new LinkedHashMap<>(512,.75f,true) {
        protected boolean removeEldestEntry(Map.Entry<Key,List<BakedQuad>> e) { return size()>512; }
    });
    private final Map<Polyhedron,PolyModel> itemCache = new LinkedHashMap<>(64,.75f,true) {
        protected boolean removeEldestEntry(Map.Entry<Polyhedron,PolyModel> e) {return size()>64;}
    };
    private final Polyhedron itemShape;
    private final ArmorMesh itemDamage;
    private final Map<RawKey,Mesh> rawMeshes=Collections.synchronizedMap(new LinkedHashMap<>(64,.75f,true) {
        protected boolean removeEldestEntry(Map.Entry<RawKey,Mesh> entry){return size()>64;}
    });
    private Mesh itemMesh;
    public PolyModel(BakedModel base) { this(base,Polyhedron.CUBE,null); }
    protected PolyModel(BakedModel base,ArmorMesh damage) { this(base,Polyhedron.CUBE,damage); }
    private PolyModel(BakedModel base,Polyhedron shape,ArmorMesh damage) {
        super(base);
        itemShape=shape;
        itemDamage=damage;
    }
    public static Direction direction(Polyhedron.Plane p) { return TextureConnections.direction(p); }

    @Override public ModelData getModelData(BlockAndTintGetter world,BlockPos pos,BlockState state,ModelData data) {
        var material = CopycatModel.getMaterial(data);
        var poly = data.get(PolyBlockEntity.GEOMETRY);
        var damage = data.get(PolyArmorAccess.MESH);
        var settings = data.get(PolyBlockEntity.TEXTURE_SETTINGS);
        var surface = TextureConnections.surface(poly==null ? Polyhedron.CUBE : poly,damage);
        var cell = new TextureConnections.Cell(surface,material,settings!=null && settings.enabled());
        var source = Minecraft.getInstance().getBlockRenderer().getBlockModel(material);
        var neighborhood = new TextureConnections.Neighborhood(world,pos,cell,Map.of());
        var snapshot = bake(surface,material,source,material.getSeed(pos),twoSided(poly,damage),pos,neighborhood,cache);
        return data.derive().with(MESH,snapshot).build();
    }

    public static Map<RenderType,List<BakedQuad>> previewLayers(TextureConnections.Cell cell, BakedModel source,
            BlockPos pos, TextureConnections.Neighborhood neighborhood, boolean twoSided) {
        var material = cell.material();
        return bake(cell.surface(),material,source,material.getSeed(pos),twoSided,pos,neighborhood,null).layers;
    }

    private static Mesh bake(TextureSurface surface, BlockState material, BakedModel source, long seed,
            boolean twoSided, BlockPos pos, TextureConnections.Neighborhood neighborhood, Map<Key,List<BakedQuad>> cache) {
        var groups = new LinkedHashMap<TextureConnections.Context,Map<Direction,List<Piece>>>();
        for (var patch : surface.patches()) {
            var regions = neighborhood==null ? List.of(TextureConnections.Region.ISOLATED) : neighborhood.regions(patch);
            for (var region : regions) {
                var piece = new Piece(patch,region.u(),region.v());
                groups.computeIfAbsent(region.context(), ignored -> new EnumMap<>(Direction.class))
                    .computeIfAbsent(patch.direction(), ignored -> new ArrayList<>()).add(piece);
            }
        }
        var layers = new LinkedHashMap<RenderType,List<BakedQuad>>();
        var random = RandomSource.create(seed);
        TextureAtlasSprite particle = null;
        for (var group : groups.entrySet()) {
            // Ask the material model to choose its tile. Composite and modded models use the same API.
            var data = neighborhood==null ? ModelData.EMPTY
                : source.getModelData(neighborhood.view(group.getKey(),material),pos,material,ModelData.EMPTY);
            if (particle==null) particle = source.getParticleIcon(data);
            random.setSeed(seed);
            for (var type : source.getRenderTypes(material,random,data)) {
                var result = layers.computeIfAbsent(type, ignored -> new ArrayList<>());
                random.setSeed(seed);
                var unculled = source.getQuads(material,null,random,data,type);
                for (var direction : group.getValue().entrySet()) {
                    var side = direction.getKey();
                    random.setSeed(seed);
                    var quads = new ArrayList<>(source.getQuads(material,side,random,data,type));
                    for (var q : unculled) if (q.getDirection()==side) quads.add(q);
                    if (quads.isEmpty()) continue;
                    var key = new Key(List.copyOf(direction.getValue()),List.copyOf(quads),twoSided);
                    var projected = cache==null ? null : cache.get(key);
                    if (projected==null) {
                        projected = project(key,side);
                        if (cache!=null) cache.put(key,projected);
                    }
                    result.addAll(projected);
                }
            }
        }
        layers.replaceAll((type, quads) -> List.copyOf(quads));
        return new Mesh(Collections.unmodifiableMap(layers),particle==null ? source.getParticleIcon(ModelData.EMPTY) : particle);
    }

    private static List<BakedQuad> project(Key key, Direction side) {
        var quads = new ArrayList<BakedQuad>();
        for (var piece : key.pieces) for (var face : piece.patch().faces())
            for (var src : key.source) projectFace(quads,face,src,side,piece.u(),piece.v());
        if (key.twoSided) for (var quad : List.copyOf(quads)) quads.add(reverseQuad(quad));
        return List.copyOf(quads);
    }

    private static boolean twoSided(Polyhedron poly, ArmorMesh damage) {
        return damage!=null || poly!=null && poly.renderBothSides();
    }
    public static BakedQuad reverseQuad(BakedQuad quad) {
        int[] source=quad.getVertices(),reversed=source.clone();
        int stride=source.length/4;
        for(int i=0;i<4;i++){
            System.arraycopy(source,(3-i)*stride,reversed,i*stride,stride);
            if(stride>7){
                int normal=source[(3-i)*stride+7];
                int x=-(byte)normal,y=-(byte)(normal>>8),z=-(byte)(normal>>16);
                reversed[i*stride+7]=(normal&0xff000000)|(x&255)|((y&255)<<8)|((z&255)<<16);
            }
        }
        return new BakedQuad(reversed,quad.getTintIndex(),quad.getDirection().getOpposite(),
            quad.getSprite(),quad.isShade(),quad.hasAmbientOcclusion());
    }
    private Mesh itemMesh() {
        if(itemMesh==null) {
            BlockState mat=AllBlocks.COPYCAT_BASE.getDefaultState();
            itemMesh=standalone(itemShape,itemDamage,mat);
        }
        return itemMesh;
    }
    private Mesh meshData(ModelData data) {
        Mesh baked=data.get(MESH);if(baked!=null)return baked;
        Polyhedron poly=data.get(PolyBlockEntity.GEOMETRY);if(poly==null)return itemMesh();
        return standalone(poly,data.get(PolyArmorAccess.MESH),CopycatModel.getMaterial(data));
    }

    private Mesh standalone(Polyhedron poly, ArmorMesh damage, BlockState material) {
        var surface = TextureConnections.surface(poly,damage);
        var key = new RawKey(surface,material,twoSided(poly,damage));
        var known = rawMeshes.get(key);
        if (known!=null) return known;
        var source = Minecraft.getInstance().getBlockRenderer().getBlockModel(material);
        var built = bake(surface,material,source,42,key.twoSided,BlockPos.ZERO,null,cache);
        rawMeshes.put(key,built);
        return built;
    }
    public List<BakedQuad> preview(Polyhedron poly, BlockState material) {
        Mesh m=standalone(poly,null,material);
        return m.layers.values().stream().flatMap(Collection::stream).toList();
    }
    public List<BakedQuad> preview(Polyhedron poly,BlockState material,BlockAndTintGetter world,BlockPos pos,boolean connected) {
        if (world==null) return preview(poly,material);
        var surface = TextureConnections.surface(poly,null);
        var cell = new TextureConnections.Cell(surface,material,connected);
        var vicinity = new TextureConnections.Neighborhood(world,pos,cell,Map.of());
        var source = Minecraft.getInstance().getBlockRenderer().getBlockModel(material);
        var mesh = bake(surface,material,source,material.getSeed(pos),poly.renderBothSides(),pos,vicinity,cache);
        return mesh.layers.values().stream().flatMap(Collection::stream).toList();
    }
    @Override public List<BakedQuad> getQuads(BlockState state,Direction side,RandomSource rand) {
        return getQuads(state,side,rand,ModelData.EMPTY,null);
    }
    @Override public List<BakedQuad> getQuads(BlockState state,Direction side,RandomSource rand,ModelData data,RenderType type) {
        if(side!=null) return List.of(); // Slanted faces must not be culled using the full-block neighbor test.
        Mesh m=meshData(data);
        if(type!=null) return m.layers.getOrDefault(type,List.of());
        return m.layers.values().stream().flatMap(Collection::stream).toList();
    }
    @Override public ChunkRenderTypeSet getRenderTypes(BlockState s,RandomSource r,ModelData d) {
        return ChunkRenderTypeSet.of(meshData(d).layers.keySet());
    }
    @Override public TextureAtlasSprite getParticleIcon(ModelData data) {
        Mesh m=data.get(MESH);return m==null?super.getParticleIcon(data):m.particle;
    }
    @Override public boolean useAmbientOcclusion() {return false;}
    @Override public TriState useAmbientOcclusion(BlockState s,ModelData d,RenderType t) {return TriState.FALSE;}
    @Override public List<BakedModel> getRenderPasses(ItemStack stack,boolean fabulous) {return List.of(this);}
    @Override public List<RenderType> getRenderTypes(ItemStack stack,boolean fabulous) {return List.of(RenderType.entityCutoutNoCull(TextureAtlas.LOCATION_BLOCKS));}
    @Override public BakedModel applyTransform(ItemDisplayContext type,PoseStack poses,boolean left) {
        originalModel.applyTransform(type,poses,left);return this;
    }
    @Override public ItemOverrides getOverrides() {
        return new ItemOverrides() {
            @Override public BakedModel resolve(BakedModel model,ItemStack stack,ClientLevel level,LivingEntity entity,int seed) {
                Polyhedron shape=PolyItem.readShape(stack);
                if(shape==itemShape) return PolyModel.this;
                return itemCache.computeIfAbsent(shape,s->new PolyModel(originalModel,s,null));
            }
        };
    }
    private static double a(Vec3 p,Direction dir) {return p.get(TextureSurface.uAxis(dir));}
    private static double b(Vec3 p,Direction dir) {return p.get(TextureSurface.vAxis(dir));}
    private static Vec3 vertex(int[] data,int stride,int i) {
        return new Vec3(Float.intBitsToFloat(data[i*stride]),Float.intBitsToFloat(data[i*stride+1]),Float.intBitsToFloat(data[i*stride+2]));
    }
    private static List<Vec3> clip(List<Vec3> poly,Direction dir,boolean axis,double boundary,boolean greater) {
        List<Vec3> out=new ArrayList<>(); if(poly.isEmpty())return out;
        Vec3 prev=poly.getLast(); double pd=(axis?a(prev,dir):b(prev,dir))-boundary;
        for(Vec3 next:poly) {
            double nd=(axis?a(next,dir):b(next,dir))-boundary;
            boolean pin=greater?pd>=-1e-7:pd<=1e-7, nin=greater?nd>=-1e-7:nd<=1e-7;
            if(pin!=nin) out.add(prev.lerp(next,pd/(pd-nd)));
            if(nin)out.add(next);
            prev=next;pd=nd;
        }
        return out;
    }
    private static void projectFace(List<BakedQuad> output, TextureSurface.Face face, BakedQuad source, Direction dir,
                                    Range uRange, Range vRange) {
        int[] src=source.getVertices();int stride=src.length/4;
        Vec3 p0=vertex(src,stride,0),p1=vertex(src,stride,1),p3=vertex(src,stride,3);
        double a0=a(p0,dir),b0=b(p0,dir), da1=a(p1,dir)-a0,db1=b(p1,dir)-b0,da3=a(p3,dir)-a0,db3=b(p3,dir)-b0;
        double det=da1*db3-da3*db1;
        if(Math.abs(det)<1e-9)return;
        double amin=2,amax=-1,bmin=2,bmax=-1;
        for(int i=0;i<4;i++){Vec3 p=vertex(src,stride,i);amin=Math.min(amin,a(p,dir));amax=Math.max(amax,a(p,dir));bmin=Math.min(bmin,b(p,dir));bmax=Math.max(bmax,b(p,dir));}
        amin=Math.max(amin,uRange.start()); amax=Math.min(amax,uRange.end());
        bmin=Math.max(bmin,vRange.start()); bmax=Math.min(bmax,vRange.end());
        if(amin>=amax || bmin>=bmax)return;
        List<Vec3> polygon=face.vertices();
        polygon=clip(clip(clip(clip(polygon,dir,true,amin,true),dir,true,amax,false),dir,false,bmin,true),dir,false,bmax,false);
        double u0=Float.intBitsToFloat(src[4]),v0=Float.intBitsToFloat(src[5]);
        double u1=Float.intBitsToFloat(src[stride+4])-u0,v1=Float.intBitsToFloat(src[stride+5])-v0;
        double u3=Float.intBitsToFloat(src[3*stride+4])-u0,v3=Float.intBitsToFloat(src[3*stride+5])-v0;
        var n = face.normal();
        int normal=((byte)Math.round(n.x*127)&255)|(((byte)Math.round(n.y*127)&255)<<8)|(((byte)Math.round(n.z*127)&255)<<16);
        for(int t=1;t<polygon.size()-1;t++) {
            Vec3 first=polygon.getFirst(), second=polygon.get(t), third=polygon.get(t+1);
            var cross = second.subtract(first).cross(third.subtract(first));
            if(cross.lengthSqr()<1e-16)continue;
            if(cross.dot(n)<0) {var swap=second;second=third;third=swap;}
            Vec3[] triangle={first,second,third,third};
            int[] out=new int[src.length];
            for(int i=0;i<4;i++) {
                System.arraycopy(src,0,out,i*stride,stride);
                Vec3 p=triangle[i];double da=a(p,dir)-a0,db=b(p,dir)-b0;
                double s=(da*db3-da3*db)/det,tv=(da1*db-da*db1)/det;
                out[i*stride]=Float.floatToRawIntBits((float)p.x);out[i*stride+1]=Float.floatToRawIntBits((float)p.y);out[i*stride+2]=Float.floatToRawIntBits((float)p.z);
                out[i*stride+4]=Float.floatToRawIntBits((float)(u0+s*u1+tv*u3));out[i*stride+5]=Float.floatToRawIntBits((float)(v0+s*v1+tv*v3));
                if(stride>7)out[i*stride+7]=normal;
            }
            output.add(new BakedQuad(out,source.getTintIndex(),dir,source.getSprite(),source.isShade(),source.hasAmbientOcclusion()));
        }
    }
}

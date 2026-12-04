// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// CopyPoly 1.9.1; see third_party/copypoly/LICENSE.

package com.hooya.stabilizedturret.copypoly;

import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.PolyOutlineShape;
import com.hooya.stabilizedturret.copypoly.compat.PhysicsCompat;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.simibubi.create.content.decoration.copycat.CopycatBlockEntity;
import com.simibubi.create.content.contraptions.StructureTransform;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.*;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.client.model.data.ModelProperty;
import java.util.ArrayList;
import java.util.List;

public class PolyBlockEntity extends CopycatBlockEntity {
    public static final ModelProperty<Polyhedron> GEOMETRY = new ModelProperty<>();
    public static final ModelProperty<TextureSettings> TEXTURE_SETTINGS = new ModelProperty<>();
    static final String DISABLE_CONNECTED_TEXTURES = "DisableConnectedTextures";

    public record TextureSettings(BlockState material, boolean enabled) {}

    private Polyhedron poly = Polyhedron.CUBE;
    private PolyShape document=PolyShape.fromGeometry(Polyhedron.CUBE);
    private Polyhedron clientPreview;
    private VoxelShape shape;
    private VoxelShape outline;
    private int revision;
    private boolean unchecked;
    private boolean connectedTextures = true;
    private List<Polyhedron.Box> surfaceCollision;
    private long lastEdit = Long.MIN_VALUE / 2;

    public PolyBlockEntity(BlockPos pos, BlockState state) { super(Copypoly.ENTITY.get(), pos, state); }
    public Polyhedron poly() { return poly; }
    Polyhedron visualGeometry() { return clientPreview==null ? poly : clientPreview; }
    public PolyShape document(){return document;}
    public int revision() { return revision; }
    public boolean connectedTextures() { return connectedTextures; }
    public void setConnectedTextures(boolean enabled) {
        if (connectedTextures==enabled) return;
        connectedTextures = enabled;
        notifyUpdate();
    }
    public boolean canBeginEdit() {
        return level != null && level.getGameTime() - lastEdit >= 4;
    }
    public boolean tryBeginEdit() {
        if (!canBeginEdit()) return false;
        lastEdit = level.getGameTime();
        return true;
    }
    public void setPoly(Polyhedron value) {
        if (value.editBounds().multiBlock()) throw new IllegalArgumentException("range");
        document=PolyShape.fromGeometry(value);
        updateGeometry(value);
    }
    public void setDocument(PolyShape value) {
        stageDocument(value);
        publishGeometryChange();
    }
    /** Update in memory before notifying neighbors as part of a validated group edit. */
    public void stageDocument(PolyShape value) {
        stageDocument(value,false,null);
    }
    public void setDocument(PolyShape value,boolean confirmed) {
        stageDocument(value,confirmed,null);
        publishGeometryChange();
    }
    public void stageDocument(PolyShape value,boolean confirmed,List<Polyhedron.Box> collision) {
        if (value.bounds().multiBlock()) throw new IllegalArgumentException("range");
        value=value.repairForApply();
        Polyhedron geometry;
        boolean forced=false;
        try{geometry=value.compile().geometry();}
        catch(IllegalArgumentException invalid){
            if(!confirmed)throw invalid;
            geometry=value.uncheckedGeometry();
            forced=true;
        }
        if(collision!=null){geometry=value.uncheckedGeometry().withCollisionBoxes(collision);forced=true;}
        document=value;
        unchecked=forced;
        surfaceCollision=collision==null?null:List.copyOf(collision);
        replaceGeometry(geometry);
    }
    private void updateGeometry(Polyhedron value) {
        unchecked=false;surfaceCollision=null;
        replaceGeometry(value);
        publishGeometryChange();
    }
    private void replaceGeometry(Polyhedron value) {
        poly = value; shape = null; outline = null; revision++;
    }
    public void publishGeometryChange() {
        if (level != null) {
            lastEdit = level.getGameTime();
            notifyUpdate();
            level.updateNeighborsAt(worldPosition, getBlockState().getBlock());
            PhysicsCompat.shapeChanged(level, worldPosition);
        }
    }
    public VoxelShape shape() {
        if (shape == null) {
            VoxelShape built = Shapes.empty();
            for (Polyhedron.Box b : poly.collisionBoxes()) built = Shapes.joinUnoptimized(built,
                Shapes.box(b.x0()/16, b.y0()/16, b.z0()/16, b.x1()/16, b.y1()/16, b.z1()/16), BooleanOp.OR);
            shape = built.optimize();
        }
        return shape;
    }
    public VoxelShape outline() {
        if (outline == null) outline = new PolyOutlineShape(shape(), poly);
        return outline;
    }
    @Override public void onLoad() {
        super.onLoad();
        PhysicsCompat.shapeChanged(level, worldPosition);
    }
    @Override protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean packet) {
        super.write(tag, registries, packet);
        tag.putIntArray("Points", poly.packed()); tag.putInt("Revision", revision);
        writeFaces(tag);
    }
    @Override public void writeSafe(CompoundTag tag, HolderLookup.Provider registries) {
        super.writeSafe(tag, registries); tag.putIntArray("Points", poly.packed()); writeFaces(tag);
    }
    private void writeFaces(CompoundTag tag) {
        if(poly.freeform())tag.putIntArray("Faces",poly.packedTriangles());else tag.remove("Faces");
        if(document.managed())tag.putIntArray("VertexGraph",document.packed());else tag.remove("VertexGraph");
        tag.putBoolean("SurfaceUnchecked",unchecked);
        if (connectedTextures) tag.remove(DISABLE_CONNECTED_TEXTURES);
        else tag.putBoolean(DISABLE_CONNECTED_TEXTURES,true);
        if(surfaceCollision==null)tag.remove("SurfaceCollision");
        else {
            var data=new int[surfaceCollision.size()*6];int i=0;
            for(var box:surfaceCollision)for(double n:new double[]{box.x0(),box.y0(),box.z0(),box.x1(),box.y1(),box.z1()})
                data[i++]=(int)Math.round(n*1000);
            tag.putIntArray("SurfaceCollision",data);
        }
    }
    @Override protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean packet) {
        super.read(tag, registries, packet);
        boolean oldConnections = connectedTextures;
        connectedTextures = !tag.getBoolean(DISABLE_CONNECTED_TEXTURES);
        Polyhedron previous = poly;
        try {
            unchecked=tag.getBoolean("SurfaceUnchecked");surfaceCollision=null;
            if(tag.contains("VertexGraph")){
                document=PolyShape.fromPacked(tag.getIntArray("VertexGraph"));
                poly=unchecked?document.uncheckedGeometry():document.compile().geometry();
                if(unchecked&&tag.contains("SurfaceCollision")){
                    var data=tag.getIntArray("SurfaceCollision");
                    if(data.length%6!=0||data.length>64*6)throw new IllegalArgumentException("range");
                    var boxes=new ArrayList<Polyhedron.Box>();
                    for(int i=0;i<data.length;i+=6){
                        for(int j=0;j<6;j++)if(data[i+j]<0||data[i+j]>16000)throw new IllegalArgumentException("range");
                        if(data[i]>=data[i+3]||data[i+1]>=data[i+4]||data[i+2]>=data[i+5])throw new IllegalArgumentException("range");
                        boxes.add(new Polyhedron.Box(data[i]/1000.0,data[i+1]/1000.0,data[i+2]/1000.0,data[i+3]/1000.0,data[i+4]/1000.0,data[i+5]/1000.0));
                    }
                    surfaceCollision=List.copyOf(boxes);poly=poly.withCollisionBoxes(surfaceCollision);
                }
            }
            else{poly = tag.contains("Points") ? Polyhedron.fromPacked(tag.getIntArray("Points"),tag.getIntArray("Faces")) : Polyhedron.CUBE;document=PolyShape.fromGeometry(poly);}
        } catch (IllegalArgumentException e) { unchecked=false;surfaceCollision=null;poly = Polyhedron.CUBE;document=PolyShape.fromGeometry(poly); }
        revision = tag.getInt("Revision");
        if (previous != poly) {
            shape = null; outline = null;
            PhysicsCompat.shapeChanged(level, worldPosition);
        }
        if (packet && level != null && (previous!=poly || oldConnections!=connectedTextures)) redrawSurface();
    }
    /** Local visual draft only; collision, persistence and server state continue to use poly. */
    public void setClientPreview(Polyhedron value) {
        if (level == null || !level.isClientSide || clientPreview == value) return;
        clientPreview = value;
        redrawSurface();
    }
    private void redrawSurface() {
        requestModelDataUpdate();
        level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
    }
    @Override public ModelData getModelData() {
        return super.getModelData().derive()
            .with(GEOMETRY,visualGeometry())
            .with(TEXTURE_SETTINGS,new TextureSettings(getMaterial(),connectedTextures))
            .build();
    }
    @Override public void transform(BlockEntity be, StructureTransform transform) {
        super.transform(be, transform);
        var transformed=document.transformPositions(p -> {
            Vec3 v = transform.applyWithoutOffset(new Vec3(p.x()/16.0, p.y()/16.0, p.z()/16.0));
            return new Polyhedron.Point(pixelCoordinate(v.x), pixelCoordinate(v.y), pixelCoordinate(v.z));
        });
        List<Polyhedron.Box> collision=null;
        if(surfaceCollision!=null){
            var boxes=new ArrayList<Polyhedron.Box>();
            for(var box:surfaceCollision){
                double x0=16,y0=16,z0=16,x1=0,y1=0,z1=0;
                for(double x:new double[]{box.x0(),box.x1()})for(double y:new double[]{box.y0(),box.y1()})for(double z:new double[]{box.z0(),box.z1()}){
                    var v=transform.applyWithoutOffset(new Vec3(x/16,y/16,z/16));
                    double px=pixelCoordinate(v.x),py=pixelCoordinate(v.y),pz=pixelCoordinate(v.z);
                    x0=Math.min(x0,px);y0=Math.min(y0,py);z0=Math.min(z0,pz);
                    x1=Math.max(x1,px);y1=Math.max(y1,py);z1=Math.max(z1,pz);
                }
                boxes.add(new Polyhedron.Box(x0,y0,z0,x1,y1,z1));
            }
            collision=List.copyOf(boxes);
        }
        stageDocument(transformed,unchecked,collision);
        publishGeometryChange();
    }
    private static double pixelCoordinate(double blockCoordinate) {
        return Math.round(Math.clamp(blockCoordinate, 0, 1) * 16 * Polyhedron.PIXEL_SCALE) / (double) Polyhedron.PIXEL_SCALE;
    }
}

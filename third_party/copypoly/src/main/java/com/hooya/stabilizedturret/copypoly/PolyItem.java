// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// CopyPoly 1.9.1; see third_party/copypoly/LICENSE.

package com.hooya.stabilizedturret.copypoly;

import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Block;
import java.util.List;

public class PolyItem extends BlockItem {
    public PolyItem(Block block) { super(block, new Item.Properties()); }
    public static void saveShape(ItemStack stack, Polyhedron poly) {
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
            if(poly==Polyhedron.CUBE)tag.remove("PolyPoints");else tag.putIntArray("PolyPoints", poly.packed());
            if(poly.freeform())tag.putIntArray("PolyFaces",poly.packedTriangles());else tag.remove("PolyFaces");
            tag.remove("PolyGraph");
            tag.remove("SurfaceCollision");
            tag.remove("SurfaceUnchecked");
        });
    }
    public static void saveDocument(ItemStack stack,PolyShape shape) {
        saveDocument(stack,shape,null);
    }
    static void saveDocument(ItemStack stack,PolyShape shape,List<Polyhedron.Box> collision) {
        Polyhedron geometry;boolean unchecked=false;
        try{geometry=shape.compile().geometry();}
        catch(IllegalArgumentException incomplete){geometry=shape.uncheckedGeometry();unchecked=true;}
        saveShape(stack,geometry);
        boolean confirmed=unchecked||collision!=null;
        CustomData.update(DataComponents.CUSTOM_DATA,stack,tag->{
            tag.putBoolean("SurfaceUnchecked",confirmed);
            PolyBlockEntity.writeSurfaceCollision(tag,collision);
            if(shape.managed()||collision!=null)tag.putIntArray("PolyGraph",shape.packed());
        });
    }
    public static PolyShape readDocument(ItemStack stack) {
        var tag=stack.getOrDefault(DataComponents.CUSTOM_DATA,CustomData.EMPTY).copyTag();
        try{if(tag.contains("PolyGraph")){var document=PolyShape.fromPacked(tag.getIntArray("PolyGraph"));if(tag.getBoolean("SurfaceUnchecked"))document.uncheckedGeometry();else document.compile();return document;}}
        catch(IllegalArgumentException invalid){return PolyShape.fromGeometry(Polyhedron.CUBE);}
        return PolyShape.fromGeometry(readLegacyShape(tag));
    }
    public static Polyhedron readShape(ItemStack stack) {
        CompoundTag tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        if(tag.contains("PolyGraph")){
            var document=readDocument(stack);
            var collision=readSurfaceCollision(tag);
            var shape=tag.getBoolean("SurfaceUnchecked")?document.uncheckedGeometry():document.compile().geometry();
            return collision==null?shape:shape.withCollisionBoxes(collision);
        }
        return readLegacyShape(tag);
    }
    static List<Polyhedron.Box> readSurfaceCollision(CompoundTag tag) {
        try { return PolyBlockEntity.readSurfaceCollision(tag); }
        catch (IllegalArgumentException malformed) { return null; }
    }
    private static Polyhedron readLegacyShape(CompoundTag tag) {
        try { return tag.contains("PolyPoints") ? Polyhedron.fromPacked(tag.getIntArray("PolyPoints"),tag.getIntArray("PolyFaces")) : Polyhedron.CUBE; }
        catch (IllegalArgumentException e) { return Polyhedron.CUBE; }
    }
    @Override public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
        lines.add(Component.translatable("tooltip.create_fire_control.polyhedron.edit").withStyle(net.minecraft.ChatFormatting.GRAY));
        lines.add(Component.translatable("tooltip.create_fire_control.polyhedron.points", readShape(stack).points().size()).withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
    }
}

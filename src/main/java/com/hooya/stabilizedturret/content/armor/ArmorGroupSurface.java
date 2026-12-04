package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.VertexType;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Clips the visible surface and samples collision against the entire confirmed group. */
final class ArmorGroupSurface {
    static final String TAG="FireControlGroupSurface";
    record Cell(PolyShape document,List<Polyhedron.Box> collision) {}

    static Map<BlockPos,Cell> cut(PolyShape shape,List<BlockPos> offsets){
        var geometry=shape.uncheckedGeometry();
        var result=new LinkedHashMap<BlockPos,Cell>();
        for(var offset:offsets){
            Vec3 origin=Vec3.atLowerCornerOf(offset).scale(16);
            result.put(offset,new Cell(surfaceCell(shape,geometry,offset),geometry.collisionBoxesAt(origin.x,origin.y,origin.z)));
        }
        return Map.copyOf(result);
    }
    static PolyShape surfaceCell(PolyShape shape, Polyhedron geometry, BlockPos offset) {
        Vec3 origin=Vec3.atLowerCornerOf(offset).scale(16);
        var builder=PolyShape.builder();
        var vertices=new LinkedHashMap<Polyhedron.Point,Integer>();
        var faces=new ArrayList<Polyhedron.Triangle>();
        for(var triangle:geometry.triangles()){
            List<Vec3> polygon=new ArrayList<>();
            for(int id:triangle.indices()){
                var point=geometry.points().get(id);
                polygon.add(new Vec3(point.x(),point.y(),point.z()));
            }
            for(int axis=0;axis<3;axis++){
                double low=component(origin,axis);
                polygon=clip(clip(polygon,axis,low,true),axis,low+16,false);
            }
            if(polygon.size()<3)continue;
            var ids=new ArrayList<Integer>();
            for(var point:polygon){
                var local=point.subtract(origin);
                var p=ShapeBounds.BLOCK.point(pixel(local.x),pixel(local.y),pixel(local.z));
                ids.add(vertices.computeIfAbsent(p,key->builder.addVertex(VertexType.NORMAL,key)));
            }
            for(int i=1;i+1<ids.size();i++)faces.add(new Polyhedron.Triangle(ids.getFirst(),ids.get(i),ids.get(i+1)));
        }
        // Keep the original controls, including unused vertices in a completely open draft.
        for(var vertex:shape.vertices()){
            var p=vertex.position();
            Vec3 local=new Vec3(p.x(),p.y(),p.z()).subtract(origin);
            if(local.x<0||local.x>16||local.y<0||local.y>16||local.z<0||local.z>16)continue;
            var point=ShapeBounds.BLOCK.point(pixel(local.x),pixel(local.y),pixel(local.z));
            vertices.computeIfAbsent(point,key->builder.addVertex(vertex.type(),key));
        }
        builder.meshFaces(faces);
        return builder.build();
    }

    private static double pixel(double value){return Math.round(Math.clamp(value,0,16)*1000)/1000.0;}
    private static double component(Vec3 point,int axis){return axis==0?point.x:axis==1?point.y:point.z;}
    private static List<Vec3> clip(List<Vec3> polygon,int axis,double limit,boolean lower){
        if(polygon.isEmpty())return polygon;
        var result=new ArrayList<Vec3>();
        Vec3 previous=polygon.getLast();
        double before=component(previous,axis)-limit;
        for(var point:polygon){
            double distance=component(point,axis)-limit;
            boolean had=lower?before>=0:before<=0,has=lower?distance>=0:distance<=0;
            if(has!=had)result.add(previous.lerp(point,before/(before-distance)));
            if(has)result.add(point);
            previous=point;before=distance;
        }
        return result;
    }
    private ArmorGroupSurface(){}
}

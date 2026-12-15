// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.TextureSurface;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PolyModelTest {
    @Test void projectionKeepsTheSmallestTriangleOnTheSavedLattice() {
        int[] vertices=new int[32];
        vertices[8+2]=Float.floatToIntBits(1);
        vertices[16]=Float.floatToIntBits(1);
        vertices[16+2]=Float.floatToIntBits(1);
        vertices[24]=Float.floatToIntBits(1);
        var source=new BakedQuad(vertices,-1,Direction.UP,null,true,false);
        double tick=1.0/(16*Polyhedron.PIXEL_SCALE);
        var face=new TextureSurface.Face(Direction.UP,new Vec3(0,1,0),
            List.of(new Vec3(.5,.5,.5),new Vec3(.5,.5,.5+tick),new Vec3(.5+tick,.5,.5)));
        var quads=new ArrayList<BakedQuad>();
        PolyModel.projectFace(quads,face,source,Direction.UP,TextureSurface.Range.UNIT,TextureSurface.Range.UNIT);
        assertEquals(1,quads.size());
    }
}

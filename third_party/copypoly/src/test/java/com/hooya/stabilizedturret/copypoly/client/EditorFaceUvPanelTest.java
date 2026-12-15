// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron.Triangle;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EditorFaceUvPanelTest {
    private static final ResourceLocation RED_WOOL = ResourceLocation.parse("minecraft:red_wool");

    @Test void continuousUvFanShowsOnlyItsBoundary() {
        var corners = List.of(new FaceAppearance.Uv(0,0),new FaceAppearance.Uv(16,0),
            new FaceAppearance.Uv(16,16),new FaceAppearance.Uv(0,16));
        var center = new FaceAppearance.Uv(8,8);
        var faces = new LinkedHashMap<Triangle,FaceAppearance>();
        for (int i=0;i<corners.size();i++) {
            int next = (i+1)%corners.size();
            faces.put(new Triangle(i,next,4),new FaceAppearance(RED_WOOL,corners.get(i),corners.get(next),center));
        }

        var boundary = EditorFaceUvPanel.outline(faces);
        assertEquals(4, boundary.size());
        assertTrue(boundary.stream().noneMatch(edge -> edge.first().vertex()==4 || edge.second().vertex()==4));

        // Changing one copy of the central UV makes just that triangle's shared edges visible.
        faces.put(new Triangle(0,1,4),new FaceAppearance(RED_WOOL,corners.get(0),corners.get(1),
            new FaceAppearance.Uv(7,8)));
        assertEquals(8, EditorFaceUvPanel.outline(faces).size());
    }
}

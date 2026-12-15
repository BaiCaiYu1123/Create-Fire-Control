// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.client.StabilizerControllerScreen;
import com.hooya.stabilizedturret.client.armor.ArmorEditorTheme;
import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

final class EditorFaceUvPanel {
    private static final int UV_COLOR=0xffdfa8ff;
    private static final int FRAME_INSET=10, HEADER_HEIGHT=34, FOOTER_HEIGHT=30;
    private record Rect(double left, double top, double right, double bottom) {}
    record Corner(int vertex, FaceAppearance.Uv uv, ResourceLocation material) {}
    record Edge(Corner first, Corner second) {
        static Edge between(Corner first, Corner second) {
            return first.vertex < second.vertex ? new Edge(first, second) : new Edge(second, first);
        }
    }
    private record Drag(Rect rect, double u, double v, int horizontal, int vertical, Corner corner) {}
    private int left, top, size, contentLeft, contentWidth;
    private final List<Button> buttons;
    private Drag drag;
    private Corner lastPicked;

    EditorFaceUvPanel(Consumer<UnaryOperator<FaceAppearance.Uv>> edit,Runnable reset) {
        buttons=List.of(
            button("uv_rotate",edit,uv -> new FaceAppearance.Uv(16-uv.v(),uv.u())),
            button("uv_flip_u",edit,uv -> new FaceAppearance.Uv(16-uv.u(),uv.v())),
            button("uv_flip_v",edit,uv -> new FaceAppearance.Uv(uv.u(),16-uv.v())),
            StabilizerControllerScreen.createBrassButton(text("uv_reset"),button -> reset.run(),0,0,0,18,false));
    }

    private static Button button(String key, Consumer<UnaryOperator<FaceAppearance.Uv>> edit, UnaryOperator<FaceAppearance.Uv> transform) {
        return StabilizerControllerScreen.createBrassButton(text(key),button -> edit.accept(transform),0,0,0,18,false);
    }

    private static Component text(String key) {
        return Component.translatable("screen.create_fire_control.polyhedron."+key);
    }

    void layout(Font font, int screenWidth, int screenHeight, boolean alignRight) {
        int availableHeight=screenHeight-23-12;
        int preferredSize=Math.clamp((screenHeight-60)/2,72,114);
        int availableWidth=Math.max(1,screenWidth-2*(FRAME_INSET+6));
        size=Math.max(1,Math.min(preferredSize,Math.min(availableWidth,availableHeight-HEADER_HEIGHT-FOOTER_HEIGHT)));
        int widestLabel=0;
        for (var button : buttons) widestLabel=Math.max(widestLabel,font.width(button.getMessage()));
        contentWidth=Math.min(availableWidth,Math.max(size,(widestLabel+9)*buttons.size()));
        contentLeft=alignRight ? screenWidth-contentWidth-FRAME_INSET-6 : FRAME_INSET+6;
        left=contentLeft+(contentWidth-size)/2;
        top=6+HEADER_HEIGHT+Math.max(0,(availableHeight-size-HEADER_HEIGHT-FOOTER_HEIGHT)/2);
        for (int column=0;column<buttons.size();column++) {
            int x=column*contentWidth/buttons.size();
            int width=(column+1)*contentWidth/buttons.size()-x-1;
            buttons.get(column).setRectangle(Math.max(0,width),18,contentLeft+x,top+size+5);
        }
    }

    boolean contains(double x, double y) {
        return x>=contentLeft-FRAME_INSET && x<contentLeft+contentWidth+FRAME_INSET && y>=top-HEADER_HEIGHT && y<top+size+FOOTER_HEIGHT;
    }

    boolean dragging() { return drag!=null; }
    void release() { drag=null; }

    void render(GuiGraphics graphics, Font font, TextureAtlasSprite sprite,
                Map<Polyhedron.Triangle,FaceAppearance> faces, int mouseX, int mouseY, boolean resize) {
        ArmorEditorTheme.panel(graphics,contentLeft-FRAME_INSET,top-HEADER_HEIGHT,contentLeft+contentWidth+FRAME_INSET,top+size+FOOTER_HEIGHT);
        graphics.drawString(font,text("edit_uv"),contentLeft,top-21,ArmorEditorTheme.HEADER_TEXT,false);
        graphics.fill(left-2,top-2,left+size+2,top+size+2,0xff393a36);
        graphics.fill(left-1,top-1,left+size+1,top+size+1,0xff76664a);
        for (int y=0; y<8; y++) for (int x=0; x<8; x++) {
            int color = (x+y)%2==0 ? 0xff4a504d : 0xff6b746a;
            graphics.fill(left+x*size/8,top+y*size/8,left+(x+1)*size/8,top+(y+1)*size/8,color);
        }
        graphics.blit(left,top,0,size,size,sprite);
        var boundary = new LinkedHashSet<Corner>();
        for (var edge : outline(faces)) {
            var start = point(edge.first.uv);
            var end = point(edge.second.uv);
            if (!start.equals(end)) drawEdge(graphics,start,end);
            boundary.add(edge.first);
            boundary.add(edge.second);
        }
        var corners=corners(faces);
        if (!corners.isEmpty()) {
            var bounds=bounds(corners);
            int x0=x(bounds.left),x1=x(bounds.right),y0=y(bounds.top),y1=y(bounds.bottom);
            graphics.renderOutline(x0,y0,Math.max(1,x1-x0),Math.max(1,y1-y0),0xff7a8f8d);
            var hovered=resize ? null : pick(corners,mouseX,mouseY);
            for (var corner : boundary) drawCorner(graphics,corner,false);
            if (drag!=null && drag.corner!=null && corners.contains(drag.corner)) drawCorner(graphics,drag.corner,true);
            if (hovered!=null) drawCorner(graphics,hovered,true);
            if (resize) for (int cx : new int[]{x0,x1}) for (int cy : new int[]{y0,y1})
                graphics.renderOutline(cx-4,cy-4,9,9,0xffffdc8b);
        }
        for (var button : buttons) button.render(graphics,mouseX,mouseY,0);
        if (mouseX>=contentLeft && mouseX<contentLeft+contentWidth && mouseY>=top-27 && mouseY<top-7)
            graphics.renderTooltip(font,text("uv_drag_help"),mouseX,mouseY);
    }

    static List<Edge> outline(Map<Polyhedron.Triangle,FaceAppearance> faces) {
        var incidence = new LinkedHashMap<Edge,Integer>();
        faces.forEach((face,style) -> {
            var a = new Corner(face.a(),style.first(),style.material());
            var b = new Corner(face.b(),style.second(),style.material());
            var c = new Corner(face.c(),style.third(),style.material());
            incidence.merge(Edge.between(a,b),1,Integer::sum);
            incidence.merge(Edge.between(b,c),1,Integer::sum);
            incidence.merge(Edge.between(c,a),1,Integer::sum);
        });
        return incidence.entrySet().stream().filter(entry -> entry.getValue()!=2).map(Map.Entry::getKey).toList();
    }

    private Vec3 point(FaceAppearance.Uv uv) { return new Vec3(x(uv.u()),y(uv.v()),0); }

    private static void drawEdge(GuiGraphics graphics, Vec3 start, Vec3 end) {
        SmoothOverlay.line(graphics,start,end,0xff34223e,3);
        SmoothOverlay.line(graphics,start,end,UV_COLOR,1.5);
    }

    private void drawCorner(GuiGraphics graphics, Corner corner, boolean hovered) {
        int cx=x(corner.uv.u()),cy=y(corner.uv.v());
        graphics.fill(cx-3,cy-3,cx+4,cy+4,0xff18252b);
        graphics.fill(cx-2,cy-2,cx+3,cy+3,hovered ? 0xffffdc8b : UV_COLOR);
    }

    private static Set<Corner> corners(Map<Polyhedron.Triangle,FaceAppearance> faces) {
        Set<Corner> corners=new LinkedHashSet<>();
        faces.forEach((face,style) -> {
            corners.add(new Corner(face.a(),style.first(),style.material()));
            corners.add(new Corner(face.b(),style.second(),style.material()));
            corners.add(new Corner(face.c(),style.third(),style.material()));
        });
        return corners;
    }

    private static Rect bounds(Set<Corner> corners) {
        double left=16,top=16,right=0,bottom=0;
        for (var corner : corners) {
            var uv=corner.uv;
            left=Math.min(left,uv.u()); right=Math.max(right,uv.u());
            top=Math.min(top,uv.v()); bottom=Math.max(bottom,uv.v());
        }
        return new Rect(left,top,right,bottom);
    }

    private Corner pick(Set<Corner> corners, double mouseX, double mouseY) {
        Corner nearest=null;
        double distance=25;
        for (var corner : corners) {
            double dx=mouseX-x(corner.uv.u()),dy=mouseY-y(corner.uv.v());
            double squared=dx*dx+dy*dy;
            if (squared>distance || squared==distance && nearest!=null) continue;
            distance=squared;
            nearest=corner;
        }
        return nearest;
    }

    private Corner cycle(Set<Corner> corners, Corner nearest) {
        if (lastPicked==null || !sameLocation(lastPicked,nearest)) return nearest;
        boolean next=false;
        for (var corner : corners) {
            if (next && sameLocation(corner,nearest)) return corner;
            if (corner.equals(lastPicked)) next=true;
        }
        return nearest;
    }

    private boolean sameLocation(Corner first, Corner second) {
        return x(first.uv.u())==x(second.uv.u()) && y(first.uv.v())==y(second.uv.v());
    }

    boolean clickButton(double x, double y, int mouseButton) {
        for (var button : buttons) if (button.mouseClicked(x,y,mouseButton)) return true;
        return false;
    }

    boolean begin(Map<Polyhedron.Triangle,FaceAppearance> faces, double mouseX, double mouseY, boolean resize) {
        var corners=corners(faces);
        if (corners.isEmpty()) return false;
        var r=bounds(corners);
        var nearest=resize ? null : pick(corners,mouseX,mouseY);
        var picked=nearest==null ? null : cycle(corners,nearest);
        lastPicked=picked;
        int horizontal = near(mouseX,x(r.left)) ? -1 : near(mouseX,x(r.right)) ? 1 : 0;
        int vertical = near(mouseY,y(r.top)) ? -1 : near(mouseY,y(r.bottom)) ? 1 : 0;
        boolean resizeCorner=resize && horizontal!=0 && vertical!=0;
        if (picked==null && !resizeCorner && (mouseX<x(r.left) || mouseX>x(r.right) || mouseY<y(r.top) || mouseY>y(r.bottom))) return false;
        drag=new Drag(r,(mouseX-left)*16/size,(mouseY-top)*16/size,resizeCorner ? horizontal : 0,resizeCorner ? vertical : 0,picked);
        return true;
    }

    BiFunction<Polyhedron.Triangle,FaceAppearance,FaceAppearance> move(double x, double y, boolean fine) {
        var saved=drag;
        double step=fine ? .1 : 1;
        double du=Math.round(((x-left)*16/size-saved.u)/step)*step;
        double dv=Math.round(((y-top)*16/size-saved.v)/step)*step;
        if (saved.corner!=null) {
            var corner=saved.corner;
            var moved=uv(corner.uv.u()+du,corner.uv.v()+dv);
            return (face,style) -> {
                if (!Objects.equals(corner.material,style.material())) return style;
                return new FaceAppearance(style.material(),
                    moveCorner(corner,face.a(),style.first(),moved),
                    moveCorner(corner,face.b(),style.second(),moved),
                    moveCorner(corner,face.c(),style.third(),moved));
            };
        }
        var r=saved.rect;
        if (saved.horizontal==0) {
            double u=Math.clamp(du,-r.left,16-r.right);
            double v=Math.clamp(dv,-r.top,16-r.bottom);
            return (face,style) -> style.map(uv -> uv(uv.u()+u,uv.v()+v));
        }
        double l=saved.horizontal<0 ? Math.clamp(r.left+du,0,r.right) : r.left;
        double rr=saved.horizontal>0 ? Math.clamp(r.right+du,r.left,16) : r.right;
        double t=saved.vertical<0 ? Math.clamp(r.top+dv,0,r.bottom) : r.top;
        double b=saved.vertical>0 ? Math.clamp(r.bottom+dv,r.top,16) : r.bottom;
        return (face,style) -> style.map(uv -> uv(map(uv.u(),r.left,r.right,l,rr),map(uv.v(),r.top,r.bottom,t,b)));
    }

    private static FaceAppearance.Uv moveCorner(Corner corner, int vertex, FaceAppearance.Uv original, FaceAppearance.Uv moved) {
        return corner.vertex==vertex && corner.uv.equals(original) ? moved : original;
    }

    private static FaceAppearance.Uv uv(double u, double v) {
        return new FaceAppearance.Uv(Math.clamp(u,0,16),Math.clamp(v,0,16));
    }

    private static double map(double value,double oldMin,double oldMax,double min,double max) {
        return oldMax==oldMin ? min : min+(value-oldMin)*(max-min)/(oldMax-oldMin);
    }

    private int x(double u) { return left+(int)Math.round(u*size/16); }
    private int y(double v) { return top+(int)Math.round(v*size/16); }
    private static boolean near(double a,int b) { return Math.abs(a-b)<=5; }
}

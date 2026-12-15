// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.api;

import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import net.minecraft.resources.ResourceLocation;

import java.util.Collections;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;

public final class FaceAppearanceCodec {
    private FaceAppearanceCodec() {}

    public static int maxPacked(int faces) {
        return 1 + (10 + (FaceAppearance.MAX_MATERIAL_LENGTH+3)/4)*faces;
    }

    public static int[] pack(Map<Polyhedron.Triangle,FaceAppearance> styles, List<Polyhedron.Triangle> faces) {
        var data = new ArrayList<Integer>();
        write(data,faces,styles);
        return data.stream().mapToInt(Integer::intValue).toArray();
    }

    public static Map<Polyhedron.Triangle,FaceAppearance> unpack(int[] data, int faces) {
        if (data.length==0 || data.length>maxPacked(faces)) throw invalid();
        var input = java.util.Arrays.stream(data).iterator();
        var styles = read(() -> {
            if (!input.hasNext()) throw invalid();
            return input.nextInt();
        },faces);
        if (input.hasNext()) throw invalid();
        return styles;
    }

    static void write(List<Integer> data, List<Polyhedron.Triangle> faces, Map<Polyhedron.Triangle,FaceAppearance> styles) {
        var styled = faces.stream().map(FaceAppearance::key).distinct().filter(styles::containsKey).toList();
        data.add(styled.size());
        for (var face : styled) {
            var style = styles.get(face);
            Collections.addAll(data,face.a(),face.b(),face.c());
            writeStyle(data,style);
        }
    }

    static Map<Polyhedron.Triangle,FaceAppearance> read(IntSupplier input, int faces) {
        int count = bounded(input,faces);
        Map<Polyhedron.Triangle,FaceAppearance> styles = new HashMap<>();
        for (int i=0; i<count; i++) {
            var key = new Polyhedron.Triangle(input.getAsInt(),input.getAsInt(),input.getAsInt());
            var style = readStyle(input);
            if (styles.put(key,style) != null) throw invalid();
        }
        return styles;
    }

    static void writeStyle(List<Integer> data, FaceAppearance style) {
        String material = style.material() == null ? "" : style.material().toString();
        data.add(material.length());
        for (int i=0; i<material.length(); i+=4) {
            int word=0;
            for (int j=0; j<4 && i+j<material.length(); j++) word |= material.charAt(i+j) << (j*8);
            data.add(word);
        }
        for (var uv : List.of(style.first(),style.second(),style.third())) {
            data.add((int)Math.round(uv.u()*1000));
            data.add((int)Math.round(uv.v()*1000));
        }
    }

    static FaceAppearance readStyle(IntSupplier input) {
        return new FaceAppearance(material(input),uv(input),uv(input),uv(input));
    }

    private static ResourceLocation material(IntSupplier input) {
        int length = bounded(input,FaceAppearance.MAX_MATERIAL_LENGTH);
        if (length==0) return null;
        var name = new StringBuilder(length);
        for (int offset=0; offset<length; offset+=4) {
            int word = input.getAsInt();
            for (int j=0; j<4 && offset+j<length; j++) name.append((char)(word >>> (j*8) & 255));
        }
        var id = ResourceLocation.tryParse(name.toString());
        if (id==null) throw invalid();
        return id;
    }

    private static FaceAppearance.Uv uv(IntSupplier input) {
        return new FaceAppearance.Uv(bounded(input,16000)/1000.0,bounded(input,16000)/1000.0);
    }

    private static int bounded(IntSupplier input, int max) {
        int value = input.getAsInt();
        if (value<0 || value>max) throw invalid();
        return value;
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("graph"); }
}

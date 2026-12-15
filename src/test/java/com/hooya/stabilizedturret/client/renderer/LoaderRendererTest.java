package com.hooya.stabilizedturret.client.renderer;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.joml.Quaternionf;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.loading.json.raw.Model;
import software.bernie.geckolib.loading.json.typeadapter.KeyFramesAdapter;
import software.bernie.geckolib.loading.object.BakedModelFactory;
import software.bernie.geckolib.loading.object.GeometryTree;
import software.bernie.geckolib.renderer.GeoBlockRenderer;
import software.bernie.geckolib.util.RenderUtil;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LoaderRendererTest {
    @ParameterizedTest
    @ValueSource(strings = {"mz_loader", "mz_loader_new", "az_loader", "type_10_loader"})
    void matchesGeckoLibAcrossPosesAndVisibilityChanges(String name) throws IOException {
        var model = load(name);
        var original = new GeoBlockRenderer<>(new MzLoaderModel(false));
        var cached = new LoaderRenderer<>(new MzLoaderModel(false)) {};
        var root = model.topLevelBones().stream().filter(bone -> !bone.getCubes().isEmpty()).findFirst().orElseThrow();
        try (var a = new ByteBufferBuilder(1 << 21); var b = new ByteBufferBuilder(1 << 21)) {
            for (int pass = 0; pass < 3; pass++) {
                root.setHidden(pass == 1);
                root.setPosX(pass * 2);
                root.setRotY(pass * .37f);
                root.setScaleZ(1 + pass * .15f);
                try (var expected = draw(original, model, a, pass);
                     var actual = draw(cached, model, b, pass)) {
                    compare(expected, actual);
                }
            }
        }
    }

    static BakedGeoModel load(String name) throws IOException {
        var stream = LoaderRendererTest.class.getResourceAsStream("/assets/create_fire_control/geo/" + name + ".geo.json");
        assertNotNull(stream);
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            var model = KeyFramesAdapter.GEO_GSON.fromJson(reader, Model.class);
            return BakedModelFactory.DEFAULT_FACTORY.constructGeoModel(GeometryTree.fromModel(model));
        }
    }

    static MeshData draw(GeoBlockRenderer<?> renderer, BakedGeoModel model, ByteBufferBuilder bytes, int pass) {
        var buffer = new BufferBuilder(bytes, VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
        var stack = new PoseStack();
        stack.translate(1.25, 3.5, -2);
        stack.mulPose(new Quaternionf().rotationXYZ(.32f, -.71f, .12f));
        renderer.preRender(stack, null, model, null, buffer, false, 0, 0, 0, -1);
        drawBones(renderer, model.topLevelBones(), stack, buffer, pass);
        return buffer.buildOrThrow();
    }

    private static void drawBones(GeoBlockRenderer<?> renderer, List<GeoBone> bones, PoseStack stack,
                                  BufferBuilder buffer, int pass) {
        for (var bone : bones) {
            stack.pushPose();
            RenderUtil.prepMatrixForBone(stack, bone);
            renderer.renderCubesOfBone(stack, bone, buffer, 0xF00080 + pass, 0xA0000 + pass, -1 - pass);
            if (!bone.isHidingChildren()) drawBones(renderer, bone.getChildBones(), stack, buffer, pass);
            stack.popPose();
        }
    }

    private static void compare(MeshData expected, MeshData actual) {
        var a = expected.vertexBuffer();
        var b = actual.vertexBuffer();
        assertEquals(a.remaining(), b.remaining());
        assertTrue(a.hasRemaining());
        // NEW_ENTITY packs XYZ, colour, UV, overlay, light, signed normal bytes and one padding byte.
        while (a.hasRemaining()) {
            for (int i = 0; i < 3; i++) assertEquals(a.getFloat(), b.getFloat(), 0.00001f);
            for (int i = 0; i < 5; i++) assertEquals(a.getInt(), b.getInt());
            for (int i = 0; i < 3; i++) assertTrue(Math.abs(a.get() - b.get()) <= 1);
            a.get();
            b.get();
        }
    }
}

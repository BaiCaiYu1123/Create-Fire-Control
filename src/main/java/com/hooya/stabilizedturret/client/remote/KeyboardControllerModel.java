package com.hooya.stabilizedturret.client.remote;

import com.google.gson.*;
import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.remote.ControllerSettings;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Vector3f;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.*;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Original Blockbench group hierarchy, with a separate baked part for every keycap. */
public final class KeyboardControllerModel {
    private static final ResourceLocation DATA = id("keyboard/controller.json");
    private static volatile Layout active;

    record Part(ModelResourceLocation model, String input, double depth, boolean glow) {}
    record Node(double[] pivot, double[] rotation, List<Part> parts, List<Node> children) {}
    // A resource reload publishes a fresh layout, so no baked atlas UVs survive a reload.
    private record Layout(List<Node> nodes, Map<String, List<Piece>> palettes) {}
    private record Piece(Part part, Vector3f pressOffset, Vertex[] vertices) {}
    private record Vertex(float x, float y, float z, float u, float v, int color, int light,
                          float nx, float ny, float nz) {}

    public static void register(ModelEvent.RegisterAdditional event) {
        // ModelBakery may run against a new manager while Minecraft still exposes
        // the old one (e.g. Lightspeed). Register the bundled catalog without
        // consulting Minecraft's current resource manager at this event boundary.
        JsonObject root = bundled();
        for (var model : root.getAsJsonObject("active").getAsJsonArray("models"))
            for (String color : ControllerSettings.COLORS)
                event.register(colored(ModelResourceLocation.standalone(id(model.getAsString())), color));
        if (active == null) load(root);
    }

    public static void reloadListener(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) KeyboardControllerModel::reload);
    }
    private static void reload(ResourceManager manager) {
        // Use the manager supplied to this reload, including resource-pack overrides.
        try (var reader = manager.openAsReader(DATA)) {
            load(JsonParser.parseReader(reader).getAsJsonObject());
        } catch (IOException | RuntimeException error) {
            StabilizedTurret.LOGGER.warn("Cannot load keyboard resource override; using the bundled keyboard", error);
            load(bundled());
        }
    }
    private static JsonObject bundled() {
        try (var stream = KeyboardControllerModel.class.getResourceAsStream("/assets/create_fire_control/keyboard/controller.json")) {
            if (stream == null) throw new IOException("Bundled keyboard data missing");
            return JsonParser.parseReader(new InputStreamReader(stream,StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException error) { throw new IllegalStateException("Missing bundled keyboard model",error); }
    }
    private static void load(JsonObject root) {
        active = new Layout(nodes(root.getAsJsonObject("active").getAsJsonArray("nodes")), new HashMap<>());
    }

    static List<Node> activeNodes() { return active.nodes(); }

    private static List<Node> nodes(JsonArray json) {
        List<Node> result = new ArrayList<>();
        for (var element : json) {
            var node = element.getAsJsonObject();
            List<Part> parts = new ArrayList<>();
            for (var p : node.getAsJsonArray("parts")) {
                var part = p.getAsJsonObject();
                parts.add(new Part(ModelResourceLocation.standalone(id(part.get("model").getAsString())),
                        part.get("input").getAsString(), part.get("depth").getAsDouble(), part.get("glow").getAsBoolean()));
            }
            result.add(new Node(vector(node, "pivot"), vector(node, "rotation"), List.copyOf(parts),
                    nodes(node.getAsJsonArray("children"))));
        }
        return List.copyOf(result);
    }

    private static double[] vector(JsonObject json, String name) {
        var values = json.getAsJsonArray(name);
        return new double[]{values.get(0).getAsDouble(), values.get(1).getAsDouble(), values.get(2).getAsDouble()};
    }

    public static void render(PoseStack pose, MultiBufferSource buffer, int light, int overlay,
                              Set<String> pressed, String color, boolean gui) {
        Layout layout = active;
        if (layout == null) return;
        var pieces = layout.palettes.get(color);
        if (pieces == null) {
            pieces = new ArrayList<>();
            PoseStack local = new PoseStack();
            local.translate(0, .5, 0);
            bake(layout.nodes, local, color, pieces);
            layout.palettes.put(color, pieces);
        }

        var sink = buffer.getBuffer(RenderType.cutout());
        var transform = pose.last();
        Vector3f position = new Vector3f(), normal = new Vector3f();
        for (Piece piece : pieces) {
            boolean down = !pressed.isEmpty() && pressed.contains(piece.part.input);
            float dx = down ? piece.pressOffset.x : 0;
            float dy = down ? piece.pressOffset.y : 0;
            float dz = down ? piece.pressOffset.z : 0;
            int brightness = piece.part.glow ? LightTexture.FULL_BRIGHT : light;
            Vertex[] vertices = piece.vertices;
            for (int i = 0; i < vertices.length; i += 4) {
                var first = vertices[i];
                transform.transformNormal(first.nx, first.ny, first.nz, normal);
                // The GUI is orthographic. Reject back faces before submitting their vertices.
                if (gui && normal.z < 0) continue;
                for (int j = i; j < i + 4; j++) {
                    var v = vertices[j];
                    transform.pose().transformPosition(v.x + dx, v.y + dy, v.z + dz, position);
                    if (j > i && (v.nx != vertices[j-1].nx || v.ny != vertices[j-1].ny || v.nz != vertices[j-1].nz))
                        transform.transformNormal(v.nx, v.ny, v.nz, normal);
                    int packed = v.light == 0 ? brightness : Math.max(v.light & 65535, brightness & 65535)
                            | Math.max(v.light & 0xffff0000, brightness & 0xffff0000);
                    sink.addVertex(position.x, position.y, position.z, v.color, v.u, v.v, overlay, packed,
                            normal.x, normal.y, normal.z);
                }
            }
        }
    }

    // Use the game's quad decoder once per palette. Keep key travel in the local frame
    // of each group so resource-pack pivot/rotation overrides still work.
    private static void bake(List<Node> nodes, PoseStack local, String color, List<Piece> pieces) {
        var mc = Minecraft.getInstance();
        for (Node node : nodes) {
            local.pushPose();
            double[] p = node.pivot;
            local.translate(p[0] / 16, p[1] / 16, p[2] / 16);
            local.mulPose(Axis.ZP.rotationDegrees((float)node.rotation[2]));
            local.mulPose(Axis.YP.rotationDegrees((float)node.rotation[1]));
            local.mulPose(Axis.XP.rotationDegrees((float)node.rotation[0]));
            local.translate(-p[0] / 16, -p[1] / 16, -p[2] / 16);
            for (Part part : node.parts) {
                var model = mc.getModelManager().getModel(colored(part.model, color));
                var capture = new Capture();
                mc.getBlockRenderer().getModelRenderer().renderModel(local.last(), capture,
                        null, model, 1, 1, 1, 0, 0);
                var offset = local.last().pose().transformDirection(0, (float)(-part.depth / 16), 0, new Vector3f());
                pieces.add(new Piece(part, offset, capture.vertices.toArray(Vertex[]::new)));
            }
            bake(node.children, local, color, pieces);
            local.popPose();
        }
    }

    private static final class Capture implements VertexConsumer {
        final List<Vertex> vertices = new ArrayList<>();
        private float x, y, z, u, v;
        private int color, light;

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            this.x = x; this.y = y; this.z = z;
            return this;
        }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) {
            color = net.minecraft.util.FastColor.ARGB32.color(a, r, g, b);
            return this;
        }
        @Override public VertexConsumer setUv(float u, float v) { this.u = u; this.v = v; return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { light = u | (v << 16); return this; }
        @Override public VertexConsumer setNormal(float nx, float ny, float nz) {
            vertices.add(new Vertex(x, y, z, u, v, color, light, nx, ny, nz));
            return this;
        }
    }

    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, path); }
    static ModelResourceLocation colored(ModelResourceLocation model,String color) {
        return color.equals("default") ? model : ModelResourceLocation.standalone(
                model.id().withPath(model.id().getPath()+"_"+color));
    }
    private KeyboardControllerModel() {}
}

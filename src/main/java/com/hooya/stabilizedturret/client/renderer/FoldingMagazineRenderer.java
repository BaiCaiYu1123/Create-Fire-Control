package com.hooya.stabilizedturret.client.renderer;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlock;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlockEntity;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Dimensions;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Part;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Vertex;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineOrientation;
import com.hooya.stabilizedturret.registry.ModBlockEntities;
import com.hooya.stabilizedturret.registry.ModItems;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;
import net.neoforged.neoforge.client.model.data.ModelData;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class FoldingMagazineRenderer implements BlockEntityRenderer<FoldingMagazineBlockEntity> {
    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "block/folding_magazine");
    private static final Dimensions INVENTORY_DIMENSIONS = new Dimensions(16, 16);
    private static final Map<MeshKey, List<RenderFace>> MESHES = new LinkedHashMap<>(128, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<MeshKey, List<RenderFace>> eldest) {
            return size() > 256;
        }
    };
    private record MeshKey(Part part, Dimensions dimensions, FoldingMagazineOrientation camouflageOrientation) {}
    private record RenderFace(int bone, Vec3 normal, List<Vertex> vertices) {}
    private record Material(TextureAtlasSprite sprite, int color, boolean shaded, FoldingMagazineTexture.Tile tile) {}

    public FoldingMagazineRenderer(BlockEntityRendererProvider.Context context) {}

    @SubscribeEvent
    public static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(ModBlockEntities.FOLDING_MAGAZINE.get(), FoldingMagazineRenderer::new);
    }

    @SubscribeEvent
    public static void registerItem(RegisterClientExtensionsEvent event) {
        event.registerItem(new IClientItemExtensions() {
            private BlockEntityWithoutLevelRenderer renderer;

            @Override
            public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                if (renderer == null) {
                    Minecraft mc = Minecraft.getInstance();
                    renderer = new BlockEntityWithoutLevelRenderer(mc.getBlockEntityRenderDispatcher(), mc.getEntityModels()) {
                        @Override
                        public void renderByItem(ItemStack item, ItemDisplayContext context, PoseStack pose,
                                                 MultiBufferSource buffers, int light, int overlay) {
                            pose.pushPose();
                            boolean inventory = context == ItemDisplayContext.GUI;
                            if (inventory) pose.translate(0, 15.0 / 32, 0);
                            else pose.translate(.75, .5, 0);
                            Part part = inventory ? Part.MIDDLE : Part.SINGLE;
                            Dimensions dimensions = inventory ? INVENTORY_DIMENSIONS : FoldingMagazineGeometry.DEFAULT_DIMENSIONS;
                            draw(part, dimensions, FoldingMagazineOrientation.FLOOR_NORTH, 0, pose, buffers,
                                    light, overlay, null, null, null, 0, null);
                            pose.popPose();
                        }
                    };
                }
                return renderer;
            }
        }, ModItems.FOLDING_MAGAZINE.get());
    }

    @Override
    public void render(FoldingMagazineBlockEntity entity, float partialTick, PoseStack pose, MultiBufferSource buffers,
                       int light, int overlay) {
        Level level = entity.getLevel();
        if (level == null) return;
        BlockPos pos = entity.getBlockPos();
        BlockState state = entity.getBlockState();
        var orientation = FoldingMagazineOrientation.of(state);
        Part part = FoldingMagazineBlock.part(level, pos, orientation);
        double progress = entity.frame(level.getGameTime(), partialTick, state.getValue(FoldingMagazineBlock.OPEN))
                / FoldingMagazineGeometry.DURATION;
        BlockState material = entity.hasCustomMaterial() ? entity.getMaterial() : null;
        draw(part, entity.dimensions(), orientation, progress, pose, buffers, light, overlay,
                material, level, pos, entity.textureRotation(),
                FoldingMagazineLighting.forBlock(level, pos, partialTick, material));
    }

    @Override
    public AABB getRenderBoundingBox(FoldingMagazineBlockEntity entity) {
        return new AABB(entity.getBlockPos()).inflate(3);
    }

    private static void draw(Part part, Dimensions dimensions, FoldingMagazineOrientation orientation, double progress, PoseStack pose,
                             MultiBufferSource buffers, int light, int overlay, BlockState state, Level level, BlockPos pos,
                             int textureRotation, FoldingMagazineLighting lighting) {
        Minecraft client = Minecraft.getInstance();
        TextureAtlasSprite base = client.getModelManager().getAtlas(TextureAtlas.LOCATION_BLOCKS).getSprite(TEXTURE);
        boolean translucent = state != null && ItemBlockRenderTypes.getChunkRenderType(state) == RenderType.translucent();
        RenderType layer = lighting != null ? FoldingMagazineLighting.layer(translucent)
                : translucent ? RenderType.entityTranslucent(TextureAtlas.LOCATION_BLOCKS) : RenderType.entityCutout(TextureAtlas.LOCATION_BLOCKS);
        VertexConsumer buffer = buffers.getBuffer(layer);
        var materials = new EnumMap<Direction, Material>(Direction.class);
        var transform = new FoldingMagazineGeometry.Transform(part, dimensions, progress);
        var key = new MeshKey(part, dimensions, state == null ? null : orientation);
        for (RenderFace face : MESHES.computeIfAbsent(key, FoldingMagazineRenderer::buildMesh)) {
            Vec3 restNormal = orientation.vector(face.normal);
            Direction direction = Direction.getNearest(restNormal.x, restNormal.y, restNormal.z);
            Material material = materials.computeIfAbsent(direction, side -> material(client, state, level, pos, side, base));
            Vec3 normal = orientation.vector(transform.normal(face.bone, face.normal));
            List<Vertex> vertices = face.vertices;
            Vec3 center = vertexPosition(orientation, transform, face.bone,
                    vertices.getFirst().position().lerp(vertices.get(vertices.size() / 2).position(), .5));
            int color = lighting == null ? material.color : lighting.shade(material.color, normal, material.shaded);
            if (vertices.size() == 4) {
                for (Vertex vertex : vertices) {
                    emit(buffer, pose.last(), material, textureRotation, color, vertex, face.bone, normal, center,
                            transform, orientation, light, overlay, lighting);
                }
            } else {
                for (int i = 1; i + 1 < vertices.size(); i++) {
                    for (Vertex vertex : List.of(vertices.getFirst(), vertices.get(i), vertices.get(i + 1), vertices.get(i + 1))) {
                        emit(buffer, pose.last(), material, textureRotation, color, vertex, face.bone, normal, center,
                                transform, orientation, light, overlay, lighting);
                    }
                }
            }
        }
    }

    private static Material material(Minecraft client, BlockState state, Level level, BlockPos pos, Direction side, TextureAtlasSprite base) {
        if (state == null) return new Material(base, -1, true, FoldingMagazineTexture.Tile.DEFAULT);
        var model = client.getBlockRenderer().getBlockModel(state);
        List<BakedQuad> quads = model.getQuads(state, side, RandomSource.create(state.getSeed(pos)), ModelData.EMPTY, null);
        BakedQuad quad = quads.isEmpty() ? null : quads.getFirst();
        if (quad == null) {
            quad = model.getQuads(state, null, RandomSource.create(state.getSeed(pos)), ModelData.EMPTY, null).stream()
                    .filter(candidate -> candidate.getDirection() == side).findFirst().orElse(null);
        }
        if (quad == null) return new Material(model.getParticleIcon(ModelData.EMPTY), -1, true, FoldingMagazineTexture.Tile.DEFAULT);
        int tint = quad.isTinted() ? client.getBlockColors().getColor(state, level, pos, quad.getTintIndex()) : -1;
        return new Material(quad.getSprite(), 0xff000000 | tint, quad.isShade(), FoldingMagazineTexture.Tile.fromQuad(side, quad));
    }

    private static Vec3 vertexPosition(FoldingMagazineOrientation orientation, FoldingMagazineGeometry.Transform transform,
                                       int bone, Vec3 point) {
        return orientation.point(transform.point(bone, point));
    }

    private static void emit(VertexConsumer buffer, PoseStack.Pose pose, Material material, int textureRotation, int color,
                             Vertex vertex, int bone, Vec3 normal, Vec3 center, FoldingMagazineGeometry.Transform transform,
                             FoldingMagazineOrientation orientation, int light, int overlay, FoldingMagazineLighting lighting) {
        Vec3 p = vertexPosition(orientation, transform, bone, vertex.position());
        var uv = material.tile.map(vertex.u(), vertex.v(), textureRotation);
        int packedLight = lighting == null ? light : lighting.sample(p, center, normal);
        buffer.addVertex(pose, (float) p.x, (float) p.y, (float) p.z).setColor(color)
                .setUv(material.sprite.getU(uv.u() / 16), material.sprite.getV(uv.v() / 16))
                .setOverlay(overlay).setLight(packedLight).setNormal(pose, (float) normal.x, (float) normal.y, (float) normal.z);
    }

    private static List<RenderFace> buildMesh(MeshKey key) {
        var faces = new ArrayList<RenderFace>();
        for (var face : FoldingMagazineGeometry.faces(key.part, key.dimensions)) {
            var vertices = key.camouflageOrientation == null ? face.vertices() : FoldingMagazineTexture.project(face, key.camouflageOrientation);
            int minU = minTile(vertices, true), maxU = maxTile(vertices, true, minU);
            int minV = minTile(vertices, false), maxV = maxTile(vertices, false, minV);
            for (int u = minU; u <= maxU; u++) {
                for (int v = minV; v <= maxV; v++) {
                    var tile = clip(clip(clip(clip(vertices, true, u * 16, true), true, (u + 1) * 16, false),
                            false, v * 16, true), false, (v + 1) * 16, false);
                    if (tile.size() < 3) continue;
                    double offsetU = u * 16, offsetV = v * 16;
                    faces.add(new RenderFace(face.bone(), face.normal(), tile.stream().map(vertex -> new Vertex(vertex.position(),
                            Math.clamp(vertex.u() - offsetU, 0, 16), Math.clamp(vertex.v() - offsetV, 0, 16))).toList()));
                }
            }
        }
        return List.copyOf(faces);
    }

    private static int minTile(List<Vertex> vertices, boolean u) {
        return (int) Math.floor((vertices.stream().mapToDouble(vertex -> uv(vertex, u)).min().orElseThrow() + 1e-8) / 16);
    }

    private static int maxTile(List<Vertex> vertices, boolean u, int min) {
        return Math.max(min, (int) Math.floor((vertices.stream().mapToDouble(vertex -> uv(vertex, u)).max().orElseThrow() - 1e-8) / 16));
    }

    // Split at atlas tile boundaries before rendering. UVs outside one tile must never sample a neighboring sprite.
    private static List<Vertex> clip(List<Vertex> polygon, boolean u, double edge, boolean keepAbove) {
        if (polygon.isEmpty()) return polygon;
        var result = new ArrayList<Vertex>(polygon.size() + 1);
        Vertex last = polygon.getLast();
        for (Vertex next : polygon) {
            double a = uv(last, u), b = uv(next, u);
            boolean before = keepAbove ? a >= edge : a <= edge;
            boolean after = keepAbove ? b >= edge : b <= edge;
            if (before != after && a != edge && b != edge) result.add(last.interpolate(next, (edge - a) / (b - a)));
            if (after) result.add(next);
            last = next;
        }
        return result;
    }

    private static double uv(Vertex vertex, boolean u) { return u ? vertex.u() : vertex.v(); }
}

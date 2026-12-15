package com.hooya.stabilizedturret.client.renderer;

import com.google.common.cache.CacheBuilder;
import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.client.ThermalRenderMode;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlock;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineBlockEntity;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineAdjustment;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Dimensions;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Part;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Placement;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Vertex;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineOrientation;
import com.hooya.stabilizedturret.registry.ModBlockEntities;
import com.hooya.stabilizedturret.registry.ModItems;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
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
import net.minecraft.client.resources.model.BakedModel;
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
import net.neoforged.neoforge.client.event.ModelEvent;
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
    private record MeshKey(Part part, Dimensions dimensions, FoldingMagazineOrientation camouflageOrientation, double scale) {}
    private record RenderFace(int bone, Vec3 normal, List<Vertex> vertices) {}
    private record PoseKey(MeshKey mesh, Placement placement, FoldingMagazineOrientation orientation, boolean open) {}
    private record PosedFace(Direction side, Vec3 normal, Vec3[] points, int[] cells) {}
    private record PosedMesh(PosedFace[] faces, BlockPos[] offsets) {}
    private record SkinKey(BlockState state, long seed) {}
    private record Skin(TextureAtlasSprite sprite, int tintIndex, boolean shaded, FoldingMagazineTexture.Tile tile) {}
    private record Material(Skin skin, int color) {}

    // Only fixed endpoints are reusable. Don't retain a pose per partial tick or an entity/level.
    private static final Map<PoseKey, PosedMesh> POSES = CacheBuilder.newBuilder()
            .maximumWeight(32_768)
            .weigher((PoseKey key, PosedMesh mesh) -> Math.max(1, mesh.faces.length)).build().asMap();
    private static final Map<SkinKey, EnumMap<Direction, Skin>> SKINS = CacheBuilder.newBuilder()
            .maximumSize(512).<SkinKey, EnumMap<Direction, Skin>>build().asMap();

    @SubscribeEvent
    public static void modelsReloaded(ModelEvent.BakingCompleted event) {
        SKINS.clear();
    }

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
                            draw(part, dimensions, Placement.of(FoldingMagazineAdjustment.DEFAULT, 0), FoldingMagazineOrientation.FLOOR_NORTH, 0, pose, buffers,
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
        var draft = com.hooya.stabilizedturret.client.MountEditorScreen.preview(entity);
        draw(part, draft == null ? entity.dimensions() : draft.dimensions(),
                draft == null ? entity.placement() : Placement.of(draft.pose(), entity.rowHalfSteps()),
                orientation, progress, pose, buffers, light, overlay,
                material, level, pos, entity.textureRotation(),
                FoldingMagazineLighting.forBlock(level, pos, partialTick, material));
    }

    @Override
    public AABB getRenderBoundingBox(FoldingMagazineBlockEntity entity) {
        // Global block entities may be frustum-tested before Sable moves the camera.
        // Use the same interpolated pose as the model, including on shader passes.
        return worldBounds(localBounds(entity), renderPose(entity));
    }

    private static Pose3dc renderPose(FoldingMagazineBlockEntity entity) {
        Level level = entity.getLevel();
        return level != null && Sable.HELPER.getContaining(level, entity.getBlockPos()) instanceof ClientSubLevel structure
                && !structure.isRemoved() ? structure.renderPose() : null;
    }

    static AABB worldBounds(AABB local, Pose3dc pose) {
        return pose == null ? local : new BoundingBox3d(local).transform(pose).toMojang();
    }

    private static AABB localBounds(FoldingMagazineBlockEntity entity) {
        var draft = com.hooya.stabilizedturret.client.MountEditorScreen.preview(entity);
        var placement = draft == null ? entity.placement() : Placement.of(draft.pose(), entity.rowHalfSteps());
        var shift = FoldingMagazineOrientation.of(entity.getBlockState()).vector(placement.displacement());
        return new AABB(entity.getBlockPos()).move(shift).inflate(placement.adjustment().equals(FoldingMagazineAdjustment.DEFAULT) ? 3 : 9);
    }

    @Override
    public boolean shouldRenderOffScreen(FoldingMagazineBlockEntity entity) {
        // The hatch can extend outside its anchor section.
        return true;
    }

    @Override
    public int getViewDistance() {
        return Math.max(64, Minecraft.getInstance().options.getEffectiveRenderDistance() * 16);
    }

    @Override
    public boolean shouldRender(FoldingMagazineBlockEntity entity, Vec3 camera) {
        return inRange(localBounds(entity), camera, getViewDistance(), renderPose(entity));
    }

    static boolean inRange(AABB local, Vec3 camera, double distance, Pose3dc pose) {
        // Sable normally supplies a plot-local camera. A direct render pass can supply a world camera.
        if (local.distanceToSqr(camera) <= distance * distance) return true;
        return pose != null && local.distanceToSqr(pose.transformPositionInverse(camera)) <= distance * distance;
    }

    private static void draw(Part part, Dimensions dimensions, Placement placement,
                             FoldingMagazineOrientation orientation, double progress, PoseStack pose,
                             MultiBufferSource buffers, int light, int overlay, BlockState state, Level level, BlockPos pos,
                             int textureRotation, FoldingMagazineLighting lighting) {
        Minecraft client = Minecraft.getInstance();
        TextureAtlasSprite base = client.getModelManager().getAtlas(TextureAtlas.LOCATION_BLOCKS).getSprite(TEXTURE);
        boolean translucent = state != null && ItemBlockRenderTypes.getChunkRenderType(state) == RenderType.translucent();
        boolean nativeStructureLighting = lighting != null && !ThermalRenderMode.isShaderPackActive();
        RenderType layer = nativeStructureLighting ? FoldingMagazineLighting.layer(translucent)
                : translucent ? RenderType.entityTranslucent(TextureAtlas.LOCATION_BLOCKS) : RenderType.entityCutout(TextureAtlas.LOCATION_BLOCKS);
        VertexConsumer buffer = buffers.getBuffer(layer);
        var materials = new EnumMap<Direction, Material>(Direction.class);
        var key = new MeshKey(part, dimensions, state == null ? null : orientation, placement.adjustment().scale());
        var faces = MESHES.computeIfAbsent(key, FoldingMagazineRenderer::buildMesh);
        boolean fixed = progress == 0 || progress == 1;
        PosedMesh mesh = fixed ? POSES.computeIfAbsent(new PoseKey(key, placement, orientation, progress == 1),
                k -> prepare(k, faces)) : null;
        var transform = fixed ? null : new FoldingMagazineGeometry.Transform(part, dimensions, progress, placement);
        int[] lights = fixed && lighting != null ? lighting.sampleCells(mesh.offsets) : null;
        boolean reverse = placement.adjustment().reversesWinding();
        for (int f = 0; f < faces.size(); f++) {
            RenderFace face = faces.get(f);
            PosedFace posed = fixed ? mesh.faces[f] : null;
            Direction direction = fixed ? posed.side : side(orientation, face);
            Material material = materials.get(direction);
            if (material == null) {
                material = material(client, state, level, pos, direction, base);
                materials.put(direction, material);
            }
            Vec3 normal = fixed ? posed.normal : orientation.vector(transform.normal(face.bone, face.normal));
            Vec3 center = fixed || lighting == null ? null : center(face, reverse, orientation, transform);
            int color = nativeStructureLighting ? lighting.shade(material.color, normal, material.skin.shaded) : material.color;
            int count = face.vertices.size();
            int emitted = count == 4 ? 4 : (count - 2) * 4;
            for (int i = 0; i < emitted; i++) {
                int index = vertexIndex(count, i, reverse);
                Vertex vertex = face.vertices.get(index);
                Vec3 p = fixed ? posed.points[index] : vertexPosition(orientation, transform, face.bone, vertex.position());
                int packed = lighting == null ? light : fixed ? lights[posed.cells[index]] : lighting.sampleMoving(p, center, normal);
                emit(buffer, pose.last(), material.skin, textureRotation, color, vertex, p, normal, packed, overlay);
            }
        }
    }

    // Clipped polygons form a triangle fan, with the last corner duplicated for QUADS.
    static int vertexIndex(int count, int emitted, boolean reverse) {
        int i = count == 4 ? emitted : switch (emitted % 4) {
            case 0 -> 0;
            case 1 -> emitted / 4 + 1;
            default -> emitted / 4 + 2;
        };
        return reverse ? count - 1 - i : i;
    }

    private static Direction side(FoldingMagazineOrientation orientation, RenderFace face) {
        Vec3 n = orientation.vector(face.normal);
        return Direction.getNearest(n.x, n.y, n.z);
    }

    private static Vec3 center(RenderFace face, boolean reverse, FoldingMagazineOrientation orientation,
                               FoldingMagazineGeometry.Transform transform) {
        var vertices = reverse ? face.vertices.reversed() : face.vertices;
        return vertexPosition(orientation, transform, face.bone,
                vertices.getFirst().position().lerp(vertices.get(vertices.size() / 2).position(), .5));
    }

    private static PosedMesh prepare(PoseKey key, List<RenderFace> faces) {
        var transform = new FoldingMagazineGeometry.Transform(key.mesh.part, key.mesh.dimensions, key.open ? 1 : 0, key.placement);
        var cells = new LinkedHashMap<BlockPos, Integer>();
        PosedFace[] result = new PosedFace[faces.size()];
        for (int f = 0; f < faces.size(); f++) {
            var face = faces.get(f);
            Vec3 normal = key.orientation.vector(transform.normal(face.bone, face.normal));
            Vec3 center = center(face, key.placement.adjustment().reversesWinding(), key.orientation, transform);
            Vec3[] points = new Vec3[face.vertices.size()];
            int[] indices = new int[points.length];
            for (int i = 0; i < points.length; i++) {
                points[i] = vertexPosition(key.orientation, transform, face.bone, face.vertices.get(i).position());
                BlockPos offset = FoldingMagazineLighting.sampleOffset(points[i], center, normal);
                indices[i] = cells.computeIfAbsent(offset, ignored -> cells.size());
            }
            result[f] = new PosedFace(side(key.orientation, face), normal, points, indices);
        }
        return new PosedMesh(result, cells.keySet().toArray(BlockPos[]::new));
    }

    private static Material material(Minecraft client, BlockState state, Level level, BlockPos pos, Direction side, TextureAtlasSprite base) {
        if (state == null) return new Material(new Skin(base, -1, true, FoldingMagazineTexture.Tile.DEFAULT), -1);
        // Preserve position-seeded variants and refresh biome tint each draw. Only the atlas
        // sprite and UV orientation obtained with ModelData.EMPTY survive between frames.
        var key = new SkinKey(state, state.getSeed(pos));
        var skins = SKINS.computeIfAbsent(key, ignored -> new EnumMap<>(Direction.class));
        Skin skin = skins.computeIfAbsent(side, dir -> skin(client.getBlockRenderer().getBlockModel(state), key, dir));
        int tint = skin.tintIndex < 0 ? -1 : client.getBlockColors().getColor(state, level, pos, skin.tintIndex);
        return new Material(skin, 0xff000000 | tint);
    }

    private static Skin skin(BakedModel model, SkinKey key, Direction side) {
        List<BakedQuad> quads = model.getQuads(key.state, side, RandomSource.create(key.seed), ModelData.EMPTY, null);
        BakedQuad quad = quads.isEmpty() ? null : quads.getFirst();
        if (quad == null) {
            quad = model.getQuads(key.state, null, RandomSource.create(key.seed), ModelData.EMPTY, null).stream()
                    .filter(candidate -> candidate.getDirection() == side).findFirst().orElse(null);
        }
        if (quad == null) return new Skin(model.getParticleIcon(ModelData.EMPTY), -1, true, FoldingMagazineTexture.Tile.DEFAULT);
        return new Skin(quad.getSprite(), quad.isTinted() ? quad.getTintIndex() : -1, quad.isShade(),
                FoldingMagazineTexture.Tile.fromQuad(side, quad));
    }

    private static Vec3 vertexPosition(FoldingMagazineOrientation orientation, FoldingMagazineGeometry.Transform transform,
                                       int bone, Vec3 point) {
        return orientation.point(transform.point(bone, point));
    }

    private static void emit(VertexConsumer buffer, PoseStack.Pose pose, Skin material, int textureRotation, int color,
                             Vertex vertex, Vec3 p, Vec3 normal, int packedLight, int overlay) {
        var uv = material.tile.map(vertex.u(), vertex.v(), textureRotation);
        buffer.addVertex(pose, (float) p.x, (float) p.y, (float) p.z).setColor(color)
                .setUv(material.sprite.getU(uv.u() / 16), material.sprite.getV(uv.v() / 16))
                .setOverlay(overlay).setLight(packedLight).setNormal(pose, (float) normal.x, (float) normal.y, (float) normal.z);
    }

    private static List<RenderFace> buildMesh(MeshKey key) {
        var faces = new ArrayList<RenderFace>();
        for (var face : FoldingMagazineGeometry.faces(key.part, key.dimensions)) {
            var vertices = key.camouflageOrientation == null ? face.vertices() : FoldingMagazineTexture.project(face, key.camouflageOrientation);
            if (key.scale != 1) {
                vertices = vertices.stream().map(vertex -> new Vertex(vertex.position(),
                        vertex.u() * key.scale, vertex.v() * key.scale)).toList();
            }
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

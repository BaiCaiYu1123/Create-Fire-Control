package com.hooya.stabilizedturret.client.renderer;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.render.dynamic_shade.SableDynamicDirectionalShading;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.FastColor;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.NeoForgeRenderTypes;
import org.joml.Vector3d;

final class FoldingMagazineLighting {
    private final Level level;
    private final BlockPos origin;
    private final ClientSubLevel structure;
    private final Pose3dc renderPose;
    private final boolean shadeFaces;
    private final boolean scaleSkyLight;
    private Long2IntOpenHashMap movingLights;
    private long lastCell = Long.MIN_VALUE;
    private int lastLight;

    private FoldingMagazineLighting(Level level, BlockPos origin, ClientSubLevel structure, float partialTick,
                                    BlockState material) {
        this.level = level;
        this.origin = origin;
        this.structure = structure;
        ShaderInstance terrain = terrainShader(material);
        boolean dynamic = SableDynamicDirectionalShading.isEnabled();
        boolean shaderShadesFaces = terrain != null && terrain.getUniform("SableEnableNormalLighting") != null;
        // Sable omits baked face shading in dynamic mode, even if the terrain shader falls back.
        this.shadeFaces = !dynamic || shaderShadesFaces;
        this.renderPose = dynamic && shaderShadesFaces ? structure.renderPose(partialTick) : null;
        this.scaleSkyLight = terrain != null && terrain.getUniform("SableSkyLightScale") != null;
    }

    static FoldingMagazineLighting forBlock(Level level, BlockPos pos, float partialTick, BlockState material) {
        return Sable.HELPER.getContaining(level, pos) instanceof ClientSubLevel structure && !structure.isRemoved()
                ? new FoldingMagazineLighting(level, pos, structure, partialTick, material) : null;
    }

    private static ShaderInstance terrainShader(BlockState material) {
        RenderType layer = material == null ? RenderType.solid() : ItemBlockRenderTypes.getChunkRenderType(material);
        if (layer == RenderType.cutoutMipped()) return GameRenderer.getRendertypeCutoutMippedShader();
        if (layer == RenderType.cutout()) return GameRenderer.getRendertypeCutoutShader();
        if (layer == RenderType.translucent()) return GameRenderer.getRendertypeTranslucentShader();
        if (layer == RenderType.tripwire()) return GameRenderer.getRendertypeTripwireShader();
        return GameRenderer.getRendertypeSolidShader();
    }

    static RenderType layer(boolean translucent) {
        return translucent ? NeoForgeRenderTypes.getUnlitTranslucent(TextureAtlas.LOCATION_BLOCKS) : Layers.CUTOUT;
    }

    static BlockPos sampleOffset(Vec3 vertex, Vec3 faceCenter, Vec3 normal) {
        // Inset each corner independently. A tilted or moving face can span several cells.
        return BlockPos.containing(vertex.lerp(faceCenter, .005).add(normal.scale(.002)));
    }

    private int read(BlockPos offset) {
        int packed = LevelRenderer.getLightColor(level, origin.offset(offset));
        return scaleSkyLight ? structure.scaleLightColor(packed) : packed;
    }

    int[] sampleCells(BlockPos[] offsets) {
        int[] colors = new int[offsets.length];
        for (int i = 0; i < offsets.length; i++) colors[i] = read(offsets[i]);
        return colors;
    }

    int sampleMoving(Vec3 vertex, Vec3 faceCenter, Vec3 normal) {
        BlockPos offset = sampleOffset(vertex, faceCenter, normal);
        long cell = offset.asLong();
        if (cell == lastCell) return lastLight;
        if (movingLights == null) {
            movingLights = new Long2IntOpenHashMap();
            movingLights.defaultReturnValue(-1);
        }
        int packed = movingLights.get(cell);
        if (packed == -1) {
            packed = read(offset);
            movingLights.put(cell, packed);
        }
        lastCell = cell;
        return lastLight = packed;
    }

    int shade(int tint, Vec3 normal, boolean shaded) {
        if (!shaded || !shadeFaces) return tint;
        float brightness;
        if (renderPose != null) {
            // Match the physical structure terrain shader's directional block lighting.
            var n = renderPose.transformNormal(new Vector3d(normal.x, normal.y, normal.z)).normalize();
            double x = n.x(), y = n.y(), z = n.z();
            brightness = (float) (x * x * level.getShade(x < 0 ? Direction.WEST : Direction.EAST, true)
                    + y * y * Math.abs(y) * level.getShade(y < 0 ? Direction.DOWN : Direction.UP, true)
                    + z * z * level.getShade(z < 0 ? Direction.NORTH : Direction.SOUTH, true));
        } else {
            brightness = level.getShade((float) normal.x, (float) normal.y, (float) normal.z, true);
        }
        return FastColor.ARGB32.color(FastColor.ARGB32.alpha(tint), Math.round(FastColor.ARGB32.red(tint) * brightness),
                Math.round(FastColor.ARGB32.green(tint) * brightness), Math.round(FastColor.ARGB32.blue(tint) * brightness));
    }

    private static final class Layers extends RenderType {
        static final RenderType CUTOUT = create("create_fire_control_folding_magazine_cutout",
                DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 1536, true, false,
                CompositeState.builder()
                        .setShaderState(new ShaderStateShard(ClientHooks.ClientEvents::getEntityTranslucentUnlitShader))
                        .setTextureState(new TextureStateShard(TextureAtlas.LOCATION_BLOCKS, false, false))
                        .setLightmapState(LIGHTMAP)
                        .setOverlayState(OVERLAY)
                        .createCompositeState(true));

        private Layers() {
            super("create_fire_control_folding_magazine_layers", DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS, 1536, false, false, () -> {}, () -> {});
        }
    }
}

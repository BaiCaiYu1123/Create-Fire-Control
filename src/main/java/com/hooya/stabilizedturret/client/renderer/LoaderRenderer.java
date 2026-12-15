package com.hooya.stabilizedturret.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.joml.Vector3f;
import software.bernie.geckolib.animatable.GeoAnimatable;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.renderer.GeoBlockRenderer;
import software.bernie.geckolib.util.RenderUtil;

import java.util.IdentityHashMap;

/** Cache only rigid cube geometry in bone space. GeckoLib still poses the bones on every pass. */
abstract class LoaderRenderer<T extends BlockEntity & GeoAnimatable> extends GeoBlockRenderer<T> {
    private static final int FLOATS_PER_FACE = 3 + 4 * 5; // normal, then four XYZ/UV vertices
    private static final float[] USE_GECKOLIB = new float[0];
    private final IdentityHashMap<GeoBone, float[]> meshes = new IdentityHashMap<>();
    private BakedGeoModel cachedModel;

    LoaderRenderer(GeoModel<T> model) {
        super(model);
    }

    @Override
    public void preRender(PoseStack stack, T loader, BakedGeoModel model, MultiBufferSource buffers,
                          VertexConsumer buffer, boolean reRender, float partialTick, int light, int overlay, int colour) {
        if (cachedModel != model) {
            meshes.clear();
            cachedModel = model;
        }
        super.preRender(stack, loader, model, buffers, buffer, reRender, partialTick, light, overlay, colour);
    }

    @Override
    public void renderCubesOfBone(PoseStack stack, GeoBone bone, VertexConsumer buffer,
                                  int light, int overlay, int colour) {
        if (bone.isHidden() || bone.getCubes().isEmpty()) return;
        float[] mesh = meshes.computeIfAbsent(bone, LoaderRenderer::bake);
        if (mesh == USE_GECKOLIB) {
            super.renderCubesOfBone(stack, bone, buffer, light, overlay, colour);
            return;
        }

        var pose = stack.last().pose();
        var normals = stack.last().normal();
        var normal = new Vector3f();
        var position = new Vector3f();
        for (int i = 0; i < mesh.length;) {
            normals.transform(mesh[i], mesh[i + 1], mesh[i + 2], normal);
            i += 3;
            for (int v = 0; v < 4; v++, i += 5) {
                pose.transformPosition(mesh[i], mesh[i + 1], mesh[i + 2], position);
                buffer.addVertex(position.x, position.y, position.z, colour, mesh[i + 3], mesh[i + 4],
                        overlay, light, normal.x, normal.y, normal.z);
            }
        }
    }

    private static float[] bake(GeoBone bone) {
        int faces = 0;
        for (var cube : bone.getCubes()) {
            // Flat faces need view-dependent normal correction specific to the GeckoLib version.
            var size = cube.size();
            if (size.x == 0 || size.y == 0 || size.z == 0) return USE_GECKOLIB;
            for (var quad : cube.quads()) {
                if (quad == null) continue;
                if (quad.vertices().length != 4) return USE_GECKOLIB;
                faces++;
            }
        }

        float[] mesh = new float[faces * FLOATS_PER_FACE];
        int i = 0;
        var stack = new PoseStack();
        var tmp = new Vector3f();
        for (var cube : bone.getCubes()) {
            stack.pushPose();
            RenderUtil.translateToPivotPoint(stack, cube);
            RenderUtil.rotateMatrixAroundCube(stack, cube);
            RenderUtil.translateAwayFromPivotPoint(stack, cube);
            for (var quad : cube.quads()) {
                if (quad == null) continue;
                stack.last().normal().transform(quad.normal(), tmp);
                mesh[i++] = tmp.x;
                mesh[i++] = tmp.y;
                mesh[i++] = tmp.z;
                for (var vertex : quad.vertices()) {
                    stack.last().pose().transformPosition(vertex.position(), tmp);
                    mesh[i++] = tmp.x;
                    mesh[i++] = tmp.y;
                    mesh[i++] = tmp.z;
                    mesh[i++] = vertex.texU();
                    mesh[i++] = vertex.texV();
                }
            }
            stack.popPose();
        }
        return mesh;
    }
}

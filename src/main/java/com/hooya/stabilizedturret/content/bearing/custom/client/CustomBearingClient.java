package com.hooya.stabilizedturret.content.bearing.custom.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.client.ClientBindingState;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingBindingPayload;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingContraption;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingEntity;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings;
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearings;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.AllItems;
import com.simibubi.create.content.contraptions.render.ContraptionEntityRenderer;
import com.simibubi.create.content.contraptions.render.ContraptionMatrices;
import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.createmod.catnip.animation.AnimationTickHolder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.vec;
import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.vector;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class CustomBearingClient {
    @Nullable private static FrameFocus frameFocus;
    @Nullable private static PickOverride pickOverride;

    private record FrameFocus(CustomBearingEntity bearing, boolean aimed) {}
    private record PickOverride(EntityHitResult bearing, @Nullable HitResult underlying) {}

    private CustomBearingClient() {}

    @SubscribeEvent
    public static void registerScreens(RegisterMenuScreensEvent event) {
        event.register(CustomBearings.MENU.get(), CustomBearingScreen::new);
    }

    @SubscribeEvent
    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(CustomBearings.SURFACE.get(), BearingRenderer::new);
        event.registerEntityRenderer(CustomBearings.CONTRAPTION.get(), BearingContraptionRenderer::new);
    }

    public static Entity editorCamera() {
        return Minecraft.getInstance().screen instanceof CustomBearingScreen screen ? screen.editorCamera() : null;
    }

    @SubscribeEvent
    public static void clearPicking(ClientPlayerNetworkEvent.LoggingOut event) {
        frameFocus = null;
        pickOverride = null;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void captureWorld(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        var mc = Minecraft.getInstance();
        if (mc.screen instanceof CustomBearingScreen screen) {
            screen.captureWorld(event);
            return;
        }
        if (mc.level == null || mc.player == null || mc.screen != null || mc.options.hideGui) return;
        float tick = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        var focus = frameFocus;
        var pose = new PoseStack();
        pose.mulPose(event.getModelViewMatrix());
        var buffers = mc.renderBuffers().bufferSource();
        var type = CustomBearingRenderTypes.OUTLINE;
        for (var candidate : ClientBindingState.getCandidates()) {
            if (!candidate.customBearing()) continue;
            var bearing = CustomBearings.at(mc.level, candidate.pos());
            if (bearing == null || !Objects.equals(candidate.subLevelId(), bearing.parentId())
                    || focus != null && focus.bearing() == bearing) continue;
            drawFrame(event, pose, buffers, bearing, tick,
                    candidate.bound() ? .25f : .4f, candidate.bound() ? 1f : .8f, candidate.bound() ? .55f : 1f);
        }
        if (focus != null && focus.bearing().level() == mc.level && !focus.bearing().isRemoved()) {
            drawFrame(event, pose, buffers, focus.bearing(), tick, 1f,
                    focus.aimed() ? .93f : .71f, focus.aimed() ? .57f : .29f);
        }
        buffers.endBatch(type);
    }

    private static void drawFrame(RenderLevelStageEvent event, PoseStack pose, MultiBufferSource buffers,
                                  CustomBearingEntity bearing, float tick, float red, float green, float blue) {
        if (bearing.hasParent() && bearing.parent() == null) return;
        Vec3 relative = bearing.worldCenter(tick).subtract(event.getCamera().getPosition());
        pose.pushPose();
        pose.translate(relative.x, relative.y, relative.z);
        pose.mulPose(new Quaternionf(bearing.worldRotation(tick)));
        LevelRenderer.renderLineBox(pose, buffers.getBuffer(CustomBearingRenderTypes.OUTLINE),
                CustomBearingEntity.EDITOR_BOX, red, green, blue, 1f);
        pose.popPose();
    }

    @SubscribeEvent public static void hideHand(RenderHandEvent event) {
        if (editorCamera() != null) event.setCanceled(true);
    }

    @SubscribeEvent public static void hideHud(RenderGuiEvent.Pre event) {
        if (editorCamera() != null) event.setCanceled(true);
    }

    @SubscribeEvent public static void suppressMovement(MovementInputUpdateEvent event) {
        if (editorCamera() == null || event.getEntity() != Minecraft.getInstance().player) return;
        var input = event.getInput();
        input.forwardImpulse = input.leftImpulse = 0;
        input.up = input.down = input.left = input.right = input.jumping = input.shiftKeyDown = false;
    }

    public static void pick(Minecraft mc, float tick) {
        frameFocus = null;
        pickOverride = null;
        var camera = mc.getCameraEntity();
        if (camera == null || mc.level == null || mc.player == null) return;
        HitResult underlying = mc.hitResult;
        Vec3 start = Sable.HELPER.getEyePositionInterpolated(camera, tick);
        Vec3 direction = camera.getViewVector(tick);
        double blockReach = mc.player.blockInteractionRange();
        Vec3 blockEnd = start.add(direction.scale(blockReach));
        Vec3 bearingEnd = start.add(direction.scale(Math.min(blockReach, mc.player.entityInteractionRange())));
        var hand = bindingHand(mc);
        if (hand != null && camera == mc.player && mc.screen == null && !mc.player.isSpectator()) {
            var selection = bindingSelection(mc, hand, underlying, start, blockEnd, tick);
            if (selection != null) frameFocus = new FrameFocus(selection, true);
            return;
        }
        var candidates = nearbyBearings(mc, start, blockEnd, underlying);
        if (mc.screen == null && camera == mc.player && !mc.player.isSpectator()) {
            frameFocus = findFrame(candidates, underlying, start, blockEnd, bearingEnd, tick);
        }
        if (CustomBearings.holdsGlue(mc.player)) return;

        var selection = selectBearing(candidates, underlying, start, bearingEnd, tick, false);
        if (selection != null) {
            pickOverride = new PickOverride(selection, underlying);
            mc.hitResult = selection;
            mc.crosshairPickEntity = selection.getEntity();
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void openEditorBeforeContraption(InputEvent.InteractionKeyMappingTriggered event) {
        var mc = Minecraft.getInstance();
        if (!event.isUseItem() || mc.player == null || mc.gameMode == null || mc.level == null) return;
        var hand = bindingHand(mc);
        if (hand != null && mc.getCameraEntity() == mc.player && !mc.player.isSpectator()) {
            float tick = mc.getTimer().getGameTimeDeltaPartialTick(true);
            Vec3 start = Sable.HELPER.getEyePositionInterpolated(mc.player, tick);
            Vec3 end = start.add(mc.player.getLookAngle().scale(mc.player.blockInteractionRange()));
            var bearing = bindingSelection(mc, hand, mc.hitResult, start, end, tick);
            if (bearing != null) {
                PacketDistributor.sendToServer(new CustomBearingBindingPayload(bearing.getId(), hand));
                event.setSwingHand(false);
                event.setCanceled(true);
            }
            return;
        }
        // Attacks, pick block, and the tool gun can target the bearing entity directly.
        // Ordinary use starts from the vanilla target, including when it falls on the bearing's frame.
        var previous = pickOverride;
        if (previous != null && mc.hitResult == previous.bearing() && !CustomBearings.holdsToolGun(mc.player)) {
            mc.hitResult = previous.underlying();
            mc.crosshairPickEntity = mc.hitResult instanceof EntityHitResult hit ? hit.getEntity() : null;
        }
        if (event.getHand() != InteractionHand.MAIN_HAND
                || mc.getCameraEntity() != mc.player || !CustomBearings.wantsEditor(mc.player)) return;

        // Claim only an actual frame hit before Create handles interaction with the moving structure.
        var obstruction = mc.hitResult instanceof EntityHitResult entityHit && !(entityHit.getEntity() instanceof CustomBearingEntity)
                ? entityHit : mc.player.pick(mc.player.blockInteractionRange(), 1, false);
        Vec3 start = Sable.HELPER.getEyePositionInterpolated(mc.player, 1);
        double reach = Math.min(mc.player.blockInteractionRange(), mc.player.entityInteractionRange());
        Vec3 end = start.add(mc.player.getViewVector(1).scale(reach));
        var selection = selectBearing(nearbyBearings(mc, start, end, obstruction), obstruction, start, end, 1, true);
        if (selection == null) return;
        if (mc.gameMode.interact(mc.player, selection.getEntity(), event.getHand()).consumesAction()) {
            event.setSwingHand(false);
            event.setCanceled(true);
        }
    }

    @Nullable
    private static InteractionHand bindingHand(Minecraft mc) {
        for (var hand : InteractionHand.values()) {
            var stack = mc.player.getItemInHand(hand);
            if (CustomBearings.isToolGun(stack)
                    || ClientBindingState.isActive() && AllItems.WRENCH.isIn(stack)) return hand;
        }
        return null;
    }

    @Nullable
    private static CustomBearingEntity bindingSelection(Minecraft mc, InteractionHand hand, @Nullable HitResult obstruction,
                                                        Vec3 start, Vec3 end, float tick) {
        boolean flightTool = CustomBearings.isToolGun(mc.player.getItemInHand(hand));
        var candidates = flightTool ? CustomBearings.loaded(mc.level) : ClientBindingState.getCandidates().stream()
                .filter(candidate -> candidate.customBearing())
                .map(candidate -> {
                    var bearing = CustomBearings.at(mc.level, candidate.pos());
                    return bearing != null && Objects.equals(candidate.subLevelId(), bearing.parentId()) ? bearing : null;
                }).filter(Objects::nonNull).toList();
        CustomBearingEntity closest = null;
        double distance = start.distanceToSqr(end);
        for (var bearing : candidates) {
            var hit = bearing.clipBindingFrame(start, end, obstruction, tick);
            if (hit == null) continue;
            double next = start.distanceToSqr(hit);
            if (next < distance) {
                closest = bearing;
                distance = next;
            }
        }
        return closest;
    }

    private static List<CustomBearingEntity> nearbyBearings(Minecraft mc, Vec3 start, Vec3 end, @Nullable HitResult hit) {
        var candidates = mc.level.getEntitiesOfClass(CustomBearingEntity.class, new AABB(start, end).inflate(1));
        if (hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK) {
            // The vanilla ray may hit the support directly behind the bearing.
            var blockPos = block.getBlockPos();
            var indexed = CustomBearings.at(mc.level, blockPos);
            if (indexed != null && !candidates.contains(indexed)) candidates.add(indexed);
            var attached = CustomBearings.at(mc.level, blockPos.relative(block.getDirection()));
            if (attached != null && attached.support().equals(blockPos) && !candidates.contains(attached)) {
                candidates.add(attached);
            }
        }
        return candidates;
    }

    @Nullable
    private static FrameFocus findFrame(List<CustomBearingEntity> candidates, @Nullable HitResult obstruction,
                                        Vec3 start, Vec3 blockEnd, Vec3 bearingEnd, float tick) {
        var aimed = selectBearing(candidates, obstruction, start, bearingEnd, tick, true);
        if (aimed != null) return new FrameFocus((CustomBearingEntity) aimed.getEntity(), true);

        CustomBearingEntity nearest = null;
        double best = start.distanceToSqr(blockEnd);
        for (var bearing : candidates) {
            Vec3 entry = bearing.clipCell(start, blockEnd, tick);
            if (entry == null || bearing.obstructsPick(obstruction, start, entry, tick, true)) continue;
            double distance = start.distanceToSqr(entry);
            if (distance >= best) continue;
            nearest = bearing;
            best = distance;
        }
        return nearest == null ? null : new FrameFocus(nearest, false);
    }

    @Nullable
    private static EntityHitResult selectBearing(List<CustomBearingEntity> candidates, @Nullable HitResult obstruction,
                                                 Vec3 start, Vec3 end, float tick, boolean editing) {
        double best = start.distanceToSqr(end);
        EntityHitResult selection = null;
        for (var bearing : candidates) {
            Vec3 hit = editing ? bearing.clipEditorBox(start, end, tick) : bearing.clip(start, end, tick, .012);
            if (hit == null || bearing.obstructsPick(obstruction, start, hit, tick, editing)) continue;
            double distance = start.distanceToSqr(hit);
            if (distance >= best) continue;
            best = distance;
            selection = new EntityHitResult(bearing, hit);
        }
        return selection;
    }

    private static CustomBearingScreen editor() {
        return Minecraft.getInstance().screen instanceof CustomBearingScreen screen ? screen : null;
    }

    @Nullable
    public static Pose3d physicalPreview(ClientSubLevel child, float tick) {
        var screen = editor();
        var bearing = screen == null ? null : screen.getMenu().bearing();
        if (bearing == null || bearing.physical() != child) return null;
        var preview = screen.preview();
        if (preview == null) return null;

        var pose = new Pose3d(child.logicalPose());
        var parent = bearing.parent() instanceof ClientSubLevel body && body != child ? body.renderPose(tick) : null;
        Vec3 shift = Vec3.atLowerCornerOf(bearing.assemblyRoot().subtract(bearing.physicalRoot(child)));
        Vec3 center = bearing.cell().getCenter();
        Vec3 rest = vec(pose.rotationPoint()).add(shift).subtract(center);
        double angle = preview.angle() == bearing.settings().angle() ? bearing.renderAngle(tick) : preview.angle();
        var rotation = preview.structureRotation(bearing.facing(), angle);
        pose.position().set(vector(preview.transform(rest, bearing.facing(), rotation).add(center)));
        pose.orientation().set(rotation);
        if (parent != null) {
            parent.transformPosition(pose.position());
            pose.orientation().premul(parent.orientation());
        }
        return pose;
    }

    private static final class BearingRenderer extends EntityRenderer<CustomBearingEntity> {
        BearingRenderer(EntityRendererProvider.Context context) { super(context); }

        @Override
        public ResourceLocation getTextureLocation(CustomBearingEntity bearing) { return TextureAtlas.LOCATION_BLOCKS; }

        @Override
        public void render(CustomBearingEntity bearing, float yaw, float tick, PoseStack pose,
                           MultiBufferSource buffers, int light) {
            if (bearing.hasParent() && bearing.parent() == null) return;
            var mc = Minecraft.getInstance();
            boolean plotRendered = Sable.HELPER.getContaining(bearing) != null;
            Vec3 center = plotRendered ? bearing.cell().getCenter() : bearing.worldCenter(tick);
            Vec3 base = new Vec3(bearing.xOld, bearing.yOld, bearing.zOld).lerp(bearing.position(), tick);
            pose.pushPose();
            pose.translate(center.x - base.x, center.y - base.y, center.z - base.z);
            var rotation = plotRendered ? CustomBearingSettings.mountingRotation(bearing.facing()) : bearing.worldRotation(tick);
            pose.mulPose(new Quaternionf(rotation));
            var screen = editor();
            boolean hidden = screen != null && screen.getMenu().bearing() == bearing ? screen.isBearingHidden() : bearing.settings().hidden();
            if (!hidden) {
                pose.pushPose();
                pose.translate(-.5, -.5, -.5);
                mc.getBlockRenderer().renderSingleBlock(CustomBearings.BLOCK.get().defaultBlockState(), pose, buffers,
                        light, OverlayTexture.NO_OVERLAY, ModelData.EMPTY, null);
                pose.popPose();
            }
            pose.popPose();
        }
    }

    private static final class BearingContraptionRenderer extends ContraptionEntityRenderer<CustomBearingContraption> {
        BearingContraptionRenderer(EntityRendererProvider.Context context) { super(context); }

        @Nullable
        private CustomBearingSettings preview(CustomBearingContraption entity) {
            var screen = editor();
            var bearing = screen == null ? null : screen.getMenu().bearing();
            return bearing != null && bearing.dynamic() == entity ? screen.preview() : null;
        }

        @Override
        public boolean shouldRender(CustomBearingContraption entity, Frustum frustum, double x, double y, double z) {
            return super.shouldRender(entity, frustum, x, y, z)
                    || (entity.getContraption() != null && entity.isAliveOrStale() && entity.isReadyForRender() && preview(entity) != null);
        }

        @Override
        public void render(CustomBearingContraption entity, float yaw, float tick, PoseStack pose,
                           MultiBufferSource buffers, int light) {
            entity.setRenderOverride(preview(entity));
            try {
                renderStructure(entity, yaw, tick, pose, buffers, light);
            } finally {
                entity.setRenderOverride(null);
            }
        }

        private void renderStructure(CustomBearingContraption entity, float yaw, float tick, PoseStack pose,
                                     MultiBufferSource buffers, int light) {
            var contraption = entity.getContraption();
            // Create skips its block buffers with Flywheel enabled. This entity uses those buffers in either backend.
            if (contraption != null && VisualizationManager.supportsVisualization(entity.level())) {
                float partial = AnimationTickHolder.getPartialTicks();
                var model = new PoseStack();
                entity.applyLocalTransforms(model, partial);
                var lightMatrix = new Matrix4f();
                ContraptionMatrices.translateToEntity(lightMatrix, entity, partial);
                var renderLevel = contraption.getOrCreateClientContraptionLazy().getRenderLevel();
                for (RenderType layer : RenderType.chunkBufferLayers()) {
                    var buffer = getBuffer(contraption, renderLevel, layer);
                    if (!buffer.isEmpty()) buffer.transform(model).useLevelLight(entity.level(), lightMatrix).renderInto(pose, buffers.getBuffer(layer));
                }
            }
            super.render(entity, yaw, tick, pose, buffers, light);
        }
    }
}

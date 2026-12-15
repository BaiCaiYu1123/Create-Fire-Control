package com.hooya.stabilizedturret.client.armor;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.armor.PolyArmorAccess;
import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import com.hooya.stabilizedturret.copypoly.client.EditorBlockTransform;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.content.armor.ArmorGroups;
import com.hooya.stabilizedturret.network.EditArmorGroupPayload;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.simibubi.create.AllItems;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RenderHighlightEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;

import java.awt.Color;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;
import java.util.WeakHashMap;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class ArmorGroupOutlines {
    private static final int RANGE_SQUARED = 24 * 24;
    private static final int MAX_BACKGROUND_BLOCKS = 192;
    private static final int MAX_BACKGROUND_LINES = 2048;
    private static final int OUTLINE_BUILD_BUDGET = 8;
    private static final Map<SectionPos, Section> SECTIONS = new HashMap<>();
    private static final Map<Polyhedron, Outline> UNDAMAGED_OUTLINES = new WeakHashMap<>();
    private static final Map<UUID, Integer> COLORS = new HashMap<>();
    private static final Matrix4d WORLD = new Matrix4d();
    private static final Comparator<Candidate> NEAREST = Comparator.comparingDouble(Candidate::distance)
        .thenComparing(candidate -> candidate.armor.getBlockPos());
    private static Level colorLevel;
    private static int outlineBuildCost;
    private static int cleanupTicks;
    private static boolean groupAttack;
    private static boolean groupUse;

    private static final class Section {
        final AABB bounds;
        final Map<PolyBlockEntity, Member> members = new WeakHashMap<>();

        Section(SectionPos pos) {
            bounds = new AABB(pos.minBlockX(), pos.minBlockY(), pos.minBlockZ(),
                pos.minBlockX()+16, pos.minBlockY()+16, pos.minBlockZ()+16);
        }
    }

    private static final class Member {
        UUID group;
        Polyhedron base;
        int damageStamp;
        Outline outline;

        Member(UUID group) { this.group = group; }
    }

    private record Candidate(PolyBlockEntity armor, Member member, Matrix4d transform, double distance) {}

    private ArmorGroupOutlines() {}

    public static void sync(PolyBlockEntity armor, @Nullable UUID group) {
        var pos = SectionPos.of(armor.getBlockPos());
        if (group != null) {
            SECTIONS.computeIfAbsent(pos,Section::new).members.computeIfAbsent(armor,block -> new Member(group)).group = group;
        } else {
            var section = SECTIONS.get(pos);
            if (section != null) {
                section.members.remove(armor);
                if (section.members.isEmpty()) SECTIONS.remove(pos);
            }
        }
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        SECTIONS.clear();
        UNDAMAGED_OUTLINES.clear();
        COLORS.clear();
        colorLevel = null;
        cleanupTicks = 0;
        outlineBuildCost = 0;
        groupAttack = false;
        groupUse = false;
    }

    @SubscribeEvent
    public static void clientTick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (!mc.options.keyAttack.isDown()) groupAttack = false;
        if (!mc.options.keyUse.isDown()) groupUse = false;
        outlineBuildCost = 0;
        if (++cleanupTicks >= 20) {
            cleanupTicks = 0;
            SECTIONS.values().removeIf(section -> {
                section.members.keySet().removeIf(block -> block.isRemoved()
                    || (block.getLevel() != null && block.getLevel() != mc.level));
                return section.members.isEmpty();
            });
        }
    }

    @SubscribeEvent
    public static void editGroup(InputEvent.InteractionKeyMappingTriggered event) {
        var mc = Minecraft.getInstance();
        if (!holdingWrench(mc) || event.getHand()!=InteractionHand.MAIN_HAND
                || !AllItems.WRENCH.isIn(mc.player.getMainHandItem())) return;
        if (event.isAttack() && groupAttack || event.isUseItem() && groupUse) {
            event.setSwingHand(false);
            event.setCanceled(true);
            return;
        }
        if (!Screen.hasControlDown() || !(mc.hitResult instanceof BlockHitResult hit)
                || !(mc.level.getBlockEntity(hit.getBlockPos()) instanceof PolyBlockEntity armor) || armor.isRemoved()) return;

        ArmorGroups.Edit edit;
        if (event.isAttack()) {
            groupAttack = true;
            edit = Screen.hasShiftDown() ? ArmorGroups.Edit.TOGGLE_SPLIT : ArmorGroups.Edit.MERGE;
        } else if (event.isUseItem()) {
            groupUse = true;
            edit = ArmorGroups.Edit.SPLIT;
        } else return;

        event.setSwingHand(false);
        event.setCanceled(true);
        PacketDistributor.sendToServer(new EditArmorGroupPayload(hit.getBlockPos(),edit));
    }

    private static boolean holdingWrench(Minecraft mc) {
        return mc.level != null && mc.player != null && mc.screen == null && !mc.options.hideGui
            && !mc.player.isSpectator() && (AllItems.WRENCH.isIn(mc.player.getMainHandItem())
            || AllItems.WRENCH.isIn(mc.player.getOffhandItem()));
    }

    @SubscribeEvent
    public static void replaceVanillaOutline(RenderHighlightEvent.Block event) {
        var mc = Minecraft.getInstance();
        if (!holdingWrench(mc)) return;
        var pos = event.getTarget().getBlockPos();
        if (!(mc.hitResult instanceof BlockHitResult hit) || !pos.equals(hit.getBlockPos())
                || !(mc.level.getBlockEntity(pos) instanceof PolyBlockEntity armor) || armor.isRemoved()
                || member(armor) == null) return;
        var camera = event.getCamera().getPosition();
        var transform = EditorBlockTransform.capture(mc.level,pos,mc.getTimer().getGameTimeDeltaPartialTick(true));
        if (transform.transformPosition(.5,.5,.5,new Vector3d()).distanceSquared(camera.x,camera.y,camera.z)
                <= RANGE_SQUARED) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        var mc = Minecraft.getInstance();
        if (!holdingWrench(mc) || SECTIONS.isEmpty()) return;
        if (mc.level != colorLevel) {
            COLORS.clear();
            colorLevel = mc.level;
        }
        var camera = event.getCamera().getPosition();
        var frame = new Frame(event,camera);
        Candidate target = null;
        if (mc.hitResult instanceof BlockHitResult hit && hit.getType()==HitResult.Type.BLOCK
                && mc.level.getBlockEntity(hit.getBlockPos()) instanceof PolyBlockEntity armor && !armor.isRemoved()) {
            var member = member(armor);
            if (member != null) {
                var pos = armor.getBlockPos();
                var transform = frame.transform(mc.level,pos.getX() >> 4,pos.getZ() >> 4);
                double distance = frame.distanceSquared(transform,pos);
                if (distance <= RANGE_SQUARED) target = new Candidate(armor,member,transform,distance);
            }
        }
        var nearest = frame.background(mc.level,target);
        if (target == null && nearest.isEmpty()) return;

        var buffers = mc.renderBuffers().bufferSource();
        var type = RenderType.lines();
        var lines = buffers.getBuffer(type);
        if (target != null) frame.draw(target,outline(target,true),lines);
        int remaining = MAX_BACKGROUND_LINES;
        var ordered = nearest.toArray(Candidate[]::new);
        Arrays.sort(ordered,NEAREST);
        for (var candidate : ordered) {
            var outline = outline(candidate,false);
            if (outline == null || outline.size() > remaining) continue;
            frame.draw(candidate,outline,lines);
            remaining -= outline.size();
            if (remaining == 0) break;
        }
        buffers.endBatch(type);
    }

    private static @Nullable Member member(PolyBlockEntity armor) {
        var section = SECTIONS.get(SectionPos.of(armor.getBlockPos()));
        return section == null ? null : section.members.get(armor);
    }

    private static @Nullable Outline outline(Candidate candidate, boolean target) {
        var armor = candidate.armor;
        var member = candidate.member;
        var base = armor.poly();
        var damage = ((PolyArmorAccess)armor).fireControl$armorDamage();
        int stamp = damage.stamp();
        if (member.outline != null && member.base == base && member.damageStamp == stamp) return member.outline;

        boolean damaged = damage.damaged();
        var outline = damaged ? null : UNDAMAGED_OUTLINES.get(base);
        if (outline == null) {
            // A damaged mesh can require rebuilding both the cut surface and its edges.
            int cost = damaged ? OUTLINE_BUILD_BUDGET : Math.clamp((base.faces().size()+63)/64,1,OUTLINE_BUILD_BUDGET);
            if (!target && outlineBuildCost+cost > OUTLINE_BUILD_BUDGET) return null;
            outlineBuildCost += cost;
            var data = new FloatArrayList();
            if (damaged) {
                armor.outline().forAllEdges((x1,y1,z1,x2,y2,z2) -> addLine(data,x1,y1,z1,x2,y2,z2));
            } else {
                // The normal selection outline uses these same edges. Skip constructing the collision voxels.
                for (var edge : base.edges()) {
                    var a = edge.a();
                    var b = edge.b();
                    addLine(data,a.x()/16,a.y()/16,a.z()/16,b.x()/16,b.y()/16,b.z()/16);
                }
            }
            outline = new Outline(data.toFloatArray());
            if (!damaged) UNDAMAGED_OUTLINES.put(base,outline);
        }
        member.base = base;
        member.damageStamp = stamp;
        member.outline = outline;
        return outline;
    }

    private static int color(int index) {
        // Space consecutively discovered groups around the hue wheel.
        float hue = (float)((.12 + index*.61803398875) % 1);
        return Color.HSBtoRGB(hue,.82f,1);
    }

    private static void addLine(FloatArrayList data, double x1, double y1, double z1, double x2, double y2, double z2) {
        double dx = x2-x1, dy = y2-y1, dz = z2-z1;
        double length = Math.sqrt(dx*dx+dy*dy+dz*dz);
        if (length < 1e-6) return;
        data.add((float)x1); data.add((float)y1); data.add((float)z1);
        data.add((float)x2); data.add((float)y2); data.add((float)z2);
        data.add((float)(dx/length)); data.add((float)(dy/length)); data.add((float)(dz/length));
    }

    private record Outline(float[] data) {
        private static final int LINE_STRIDE = 9;
        int size() { return data.length/LINE_STRIDE; }
    }

    private static final class Frame {
        private final RenderLevelStageEvent event;
        private final Vec3 camera;
        private final float partialTick;
        private final Matrix3f viewNormal;
        private final Map<SubLevel, Matrix4d> poses = new IdentityHashMap<>();
        private final Vector3d minimum = new Vector3d();
        private final Vector3d maximum = new Vector3d();
        private final Matrix4d placement = new Matrix4d();
        private final Matrix4f positions = new Matrix4f();
        private final Matrix3f directions = new Matrix3f();
        private final Vector3f point = new Vector3f();
        private final Vector3f direction = new Vector3f();

        Frame(RenderLevelStageEvent event, Vec3 camera) {
            this.event = event;
            this.camera = camera;
            partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(true);
            var pose = new PoseStack();
            pose.mulPose(event.getModelViewMatrix());
            viewNormal = pose.last().normal();
        }

        Matrix4d transform(Level level, int chunkX, int chunkZ) {
            var body = Sable.HELPER.getContaining(level,chunkX,chunkZ);
            if (body == null) return WORLD;
            return poses.computeIfAbsent(body,sublevel -> {
                var pose = sublevel instanceof ClientSubLevel client ? client.renderPose(partialTick) : sublevel.logicalPose();
                return pose.bakeIntoMatrix(new Matrix4d());
            });
        }

        double distanceSquared(Matrix4d transform, BlockPos pos) {
            var center = transform.transformPosition(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5,minimum);
            return center.distanceSquared(camera.x,camera.y,camera.z);
        }

        AABB worldBounds(Matrix4d transform, AABB bounds) {
            if (transform == WORLD) return bounds;
            transform.transformAab(bounds.minX,bounds.minY,bounds.minZ,bounds.maxX,bounds.maxY,bounds.maxZ,minimum,maximum);
            return new AABB(minimum.x,minimum.y,minimum.z,maximum.x,maximum.y,maximum.z);
        }

        PriorityQueue<Candidate> background(Level level, @Nullable Candidate target) {
            var nearest = new PriorityQueue<Candidate>(MAX_BACKGROUND_BLOCKS,NEAREST.reversed());
            var frustum = event.getFrustum();
            for (var entry : SECTIONS.entrySet()) {
                var section = entry.getValue();
                var pos = entry.getKey();
                var transform = transform(level,pos.x(),pos.z());
                var bounds = worldBounds(transform,section.bounds);
                double distanceToSection = bounds.distanceToSqr(camera);
                if (distanceToSection > RANGE_SQUARED
                        || (nearest.size()==MAX_BACKGROUND_BLOCKS && distanceToSection > nearest.element().distance)
                        || !frustum.isVisible(bounds)) continue;
                for (var row : section.members.entrySet()) {
                    var armor = row.getKey();
                    if (armor.isRemoved() || armor.getLevel()!=level || (target!=null && armor==target.armor)) continue;
                    var blockPos = armor.getBlockPos();
                    double distance = distanceSquared(transform,blockPos);
                    if (distance > RANGE_SQUARED || (nearest.size()==MAX_BACKGROUND_BLOCKS && distance > nearest.element().distance))
                        continue;
                    if (!frustum.isVisible(worldBounds(transform,new AABB(blockPos)))) continue;
                    var candidate = new Candidate(armor,row.getValue(),transform,distance);
                    if (nearest.size()==MAX_BACKGROUND_BLOCKS) {
                        if (NEAREST.compare(candidate,nearest.element()) >= 0) continue;
                        nearest.remove();
                    }
                    nearest.add(candidate);
                }
            }
            return nearest;
        }

        void draw(Candidate candidate, Outline outline, VertexConsumer lines) {
            var pos = candidate.armor.getBlockPos();
            placement.set(candidate.transform).translate(pos.getX(),pos.getY(),pos.getZ())
                .translateLocal(-camera.x,-camera.y,-camera.z);
            positions.set(placement);
            directions.set(positions).mulLocal(viewNormal);
            positions.mulLocal(event.getModelViewMatrix());
            int color = COLORS.computeIfAbsent(candidate.member.group, group -> color(COLORS.size()));
            var data = outline.data;
            for (int i=0; i<data.length; i+=Outline.LINE_STRIDE) {
                directions.transform(data[i+6],data[i+7],data[i+8],direction).normalize();
                vertex(lines,data[i],data[i+1],data[i+2],color);
                vertex(lines,data[i+3],data[i+4],data[i+5],color);
            }
        }

        private void vertex(VertexConsumer lines, float x, float y, float z, int color) {
            positions.transformPosition(x,y,z,point);
            lines.addVertex(point.x,point.y,point.z).setColor(color).setNormal(direction.x,direction.y,direction.z);
        }
    }
}

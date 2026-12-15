package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.Copypoly;
import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import com.hooya.stabilizedturret.copypoly.PolyMenu;
import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials;
import com.hooya.stabilizedturret.copypoly.api.VertexType;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import com.mojang.authlib.GameProfile;
import com.simibubi.create.AllItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@PrefixGameTestTemplate(false)
public final class ArmorGroupGameTests {
    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void loadingDiscardsGroupsWithOnlyOneDistinctMember(GameTestHelper test) {
        var first = test.absolutePos(new BlockPos(2, 2, 2));
        var second = first.east();
        var validId = UUID.randomUUID();
        var savedGroups = new ListTag();
        savedGroups.add(savedGroup(UUID.randomUUID(), first.asLong()));
        savedGroups.add(savedGroup(UUID.randomUUID(), second.asLong(), second.asLong()));
        savedGroups.add(savedGroup(validId, first.asLong(), second.asLong()));
        var saved = new CompoundTag();
        saved.put("Groups", savedGroups);

        var registries = test.getLevel().registryAccess();
        var loaded = ArmorGroups.load(saved, registries);
        var remaining = loaded.save(new CompoundTag(), registries).getList("Groups", Tag.TAG_COMPOUND);
        test.assertTrue(loaded.isDirty() && remaining.size() == 1
                && validId.equals(remaining.getCompound(0).getUUID("Id")),
            "Loading did not discard singleton rosters while preserving the two-member group");
        test.succeed();
    }

    private static CompoundTag savedGroup(UUID id, long... members) {
        var saved = new CompoundTag();
        saved.putUUID("Id", id);
        saved.putLongArray("Members", members);
        return saved;
    }

    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void applyingLegacyGroupAgainRestoresItsMissingBoundary(GameTestHelper test) {
        var level = test.getLevel();
        var first = test.absolutePos(new BlockPos(2,2,2));
        var second = first.east();
        var offsets = List.of(BlockPos.ZERO,BlockPos.ZERO.east());
        var cube = Polyhedron.CUBE;
        var bounds = new ShapeBounds(32,16,16);
        var points = cube.points().stream().map(p -> bounds.point(p.x()*2,p.y(),p.z())).toList();
        var draft = PolyShape.fromGeometry(Polyhedron.uncheckedMesh(points,cube.triangles(),bounds)).editableMesh();
        var player = playerAt(test,first);
        player.setItemInHand(InteractionHand.MAIN_HAND,AllItems.WRENCH.asStack());
        var members = offsets.stream().map(offset -> {
            var pos = first.offset(offset);
            level.setBlockAndUpdate(pos,Copypoly.POLY.get().defaultBlockState());
            var block = (PolyBlockEntity)level.getBlockEntity(pos);
            var cell = ArmorGroupSurface.surfaceCell(draft,draft.uncheckedGeometry(),offset,Set.copyOf(offsets));
            test.assertTrue(cell.previewGeometry().renderBothSides(),"The legacy fixture should be missing its cut face");
            block.setDocument(cell,true);
            clickWrench(player,pos);
            return block;
        }).toList();
        putAwayWrench(player);
        var metadata = new CompoundTag();
        metadata.putIntArray("Bounds",new int[]{32,16,16});
        metadata.putLong("Origin",first.asLong());
        metadata.putLongArray("Members",new long[]{first.asLong(),second.asLong()});
        metadata.putIntArray("Graph",draft.packed());
        metadata.putIntArray("Revisions",members.stream().mapToInt(PolyBlockEntity::revision).toArray());
        members.forEach(block -> block.getPersistentData().put(ArmorGroupSurface.TAG,metadata.copy()));
        test.runAfterDelay(5,() -> {
            var menu = openGroup(player,second);
            test.assertTrue(menu.document.equals(draft),"The exact group failed to recover its saved graph");
            var result = menu.apply(player,menu.document.packed());
            test.assertTrue(result.isEmpty(),"Resaving legacy armor failed: "+result);
            for (var member : members) member.document().compile();
            test.succeed();
        });
    }

    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void wrenchGroupingAndConfirmedSavePreserveBothSingleEditors(GameTestHelper test) {
        var local = new BlockPos(2,2,2);
        var level = test.getLevel();
        var first = test.absolutePos(local);
        var second = test.absolutePos(local.east());
        var other = test.absolutePos(local.south());
        var otherMember = test.absolutePos(local.south().east());
        var ungrouped = test.absolutePos(local.north());
        for (var pos : Set.of(first,second,other,otherMember,ungrouped))
            level.setBlockAndUpdate(pos,Copypoly.POLY.get().defaultBlockState());
        var player = playerAt(test,first);
        player.setItemInHand(InteractionHand.MAIN_HAND,AllItems.WRENCH.asStack());
        var grouped = (PolyBlockEntity)level.getBlockEntity(first);
        var hit = new BlockHitResult(Vec3.atCenterOf(first),Direction.UP,first,false);
        player.getMainHandItem().useOn(new UseOnContext(player,InteractionHand.MAIN_HAND,hit));
        test.assertTrue(ArmorGroups.groupOf(level,grouped)==null,"Right-click selected an armor group");
        var hold = NeoForge.EVENT_BUS.post(new PlayerInteractEvent.LeftClickBlock(player,first,Direction.UP,
            PlayerInteractEvent.LeftClickBlock.Action.CLIENT_HOLD));
        test.assertTrue(hold.isCanceled() && ArmorGroups.groupOf(level,grouped)==null,
            "Holding left-click started a new group");
        clickWrench(player,first);
        clickWrench(player,first);
        test.assertTrue(!grouped.getUpdateTag(level.registryAccess()).hasUUID(ArmorGroups.SYNC_GROUP),
            "A single selected block became a group");
        clickWrench(player,second);
        clickWrench(player,second);
        switchAwayAndBack(player);
        clickWrench(player,other);
        clickWrench(player,otherMember);
        switchAwayAndBack(player);
        clickWrench(player,first);
        clickWrench(player,ungrouped);

        var outside = (PolyBlockEntity)level.getBlockEntity(ungrouped);
        var separate = (PolyBlockEntity)level.getBlockEntity(other);
        var registries = level.registryAccess();
        var firstId = grouped.getUpdateTag(registries).getUUID(ArmorGroups.SYNC_GROUP);
        test.assertTrue(firstId.equals(outside.getUpdateTag(registries).getUUID(ArmorGroups.SYNC_GROUP)),
            "Clicking an existing group after changing hotbar slots did not resume it");
        test.assertTrue(!firstId.equals(separate.getUpdateTag(registries).getUUID(ArmorGroups.SYNC_GROUP)),
            "Switching away and back within one tick did not start a new group");
        int revision = outside.revision();
        player.setShiftKeyDown(true);
        var remove = NeoForge.EVENT_BUS.post(new PlayerInteractEvent.LeftClickBlock(player,ungrouped,Direction.UP,
            PlayerInteractEvent.LeftClickBlock.Action.START));
        player.setShiftKeyDown(false);
        test.assertTrue(remove.isCanceled() && level.getBlockEntity(ungrouped)==outside && outside.revision()==revision
            && !outside.getUpdateTag(registries).hasUUID(ArmorGroups.SYNC_GROUP),
            "Sneak-left-click did not remove membership while preserving the armor");
        putAwayWrench(player);

        try {
            ArmorGroupMenu.open(player,ungrouped,outside.revision());
            test.fail("An ungrouped neighbor opened a group");
        } catch (IllegalArgumentException expected) {
            test.assertTrue("multi_single".equals(expected.getMessage()),"Unexpected error for an ungrouped block");
        }

        var otherBefore = ((PolyBlockEntity)level.getBlockEntity(other)).document();
        var outsideBefore = outside.document();
        var menu = openGroup(player,first);
        test.assertTrue(menu.members().stream().map(ArmorGroupMenu.Member::pos).collect(Collectors.toSet())
            .equals(Set.of(first,second)), "The editor included a neighboring group or ungrouped armor");
        var bounds = menu.document.bounds();
        var cube = Polyhedron.CUBE;
        var points = cube.points().stream().map(p -> bounds.point(p.x()*2,p.y()*.75,p.z())).toList();
        var draft = PolyShape.fromGeometry(Polyhedron.uncheckedMesh(points,cube.triangles(),bounds)).editableMesh();
        draft.compile();
        var result = menu.apply(player,draft.packed(),true);
        test.assertTrue(result.isEmpty(),"Confirmed solid save failed: "+result);
        test.assertTrue(outsideBefore.equals(outside.document())
            && otherBefore.equals(((PolyBlockEntity)level.getBlockEntity(other)).document()),"Saving modified neighboring armor");

        for (var pos : Set.of(first,second)) {
            Copypoly.POLY.get().openEditor(level,pos,player);
            var document = ((PolyMenu)player.containerMenu).document;
            var solid = document.compile().geometry();
            int plane = pos.equals(first) ? 16 : 0;
            test.assertTrue(solid.triangles().stream().anyMatch(t -> solid.points().get(t.a()).x()==plane
                && solid.points().get(t.b()).x()==plane && solid.points().get(t.c()).x()==plane),
                "The single editor lost the shared face");
            var block = (PolyBlockEntity)level.getBlockEntity(pos);
            var restored = new PolyBlockEntity(pos,block.getBlockState());
            restored.loadWithComponents(block.saveWithoutMetadata(level.registryAccess()),level.registryAccess());
            test.assertTrue(restored.document().equals(document)
                && ArmorGroups.groupOf(level,restored).equals(ArmorGroups.groupOf(level,block)),
                "The shared face or the membership marker was lost in block NBT");
        }

        var otherBlock = (PolyBlockEntity)level.getBlockEntity(otherMember);
        player.setItemInHand(InteractionHand.MAIN_HAND,AllItems.WRENCH.asStack());
        player.setShiftKeyDown(true);
        clickWrench(player,otherMember);
        player.setShiftKeyDown(false);
        putAwayWrench(player);
        test.assertTrue(ArmorGroups.groupOf(level,otherBlock)==null
            && !separate.getUpdateTag(registries).hasUUID(ArmorGroups.SYNC_GROUP),
            "Taking one block out of a two-block group did not dissolve it");
        try {
            ArmorGroupMenu.open(player, other, separate.revision());
            test.fail("The last member of a dissolved group opened the group editor");
        } catch (IllegalArgumentException expected) {
            test.assertTrue("multi_single".equals(expected.getMessage()), "Unexpected error for a dissolved group");
        }

        var stale = openGroup(player,first);
        level.setBlockAndUpdate(second,Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(second,Copypoly.POLY.get().defaultBlockState());
        test.assertTrue(stale.apply(player,draft.packed(),true).equals("changed"),"An open menu edited a replaced member");
        test.assertTrue(ArmorGroups.groupOf(level,grouped)==null,"Destroying a member left a one-block group");
        test.assertTrue(ArmorGroups.groupOf(level,(PolyBlockEntity)level.getBlockEntity(second))==null,
            "Replacement armor inherited a group");
        test.succeed();
    }

    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void wholeGroupMergeAndSubsetSplitKeepTheArmor(GameTestHelper test) {
        var level = test.getLevel();
        var first = test.absolutePos(new BlockPos(2,2,2));
        var second = first.east();
        var third = first.south();
        var fourth = third.east();
        var player = createGroup(test,first,second);
        switchAwayAndBack(player);
        for (var pos : List.of(third,fourth)) {
            level.setBlockAndUpdate(pos,Copypoly.POLY.get().defaultBlockState());
            clickWrench(player,pos);
        }
        var members = List.of(first,second,third,fourth).stream().map(pos -> armor(test,pos)).toList();
        var revisions = members.stream().map(PolyBlockEntity::revision).toList();
        var firstId = ArmorGroups.groupOf(level,members.getFirst());
        var secondId = ArmorGroups.groupOf(level,members.getLast());
        test.assertTrue(firstId!=null && secondId!=null && !firstId.equals(secondId),"Expected two separate groups");

        clickWrench(player,first);
        ArmorGroups.edit(player,third,ArmorGroups.Edit.MERGE);
        for (var member : members) test.assertTrue(firstId.equals(ArmorGroups.groupOf(level,member)),"Merge left a member behind");
        ArmorGroups.edit(player,third,ArmorGroups.Edit.TOGGLE_SPLIT);
        ArmorGroups.edit(player,third,ArmorGroups.Edit.SPLIT);
        test.assertTrue(firstId.equals(ArmorGroups.groupOf(level,members.getLast())),"A singleton subset changed the group");
        ArmorGroups.edit(player,fourth,ArmorGroups.Edit.TOGGLE_SPLIT);
        ArmorGroups.edit(player,first,ArmorGroups.Edit.SPLIT);
        var split = ArmorGroups.groupOf(level,members.getLast());
        test.assertTrue(split!=null && !split.equals(firstId) && split.equals(ArmorGroups.groupOf(level,members.get(2))),
            "The marked members were not moved together");
        test.assertTrue(firstId.equals(ArmorGroups.groupOf(level,members.getFirst()))
            && firstId.equals(ArmorGroups.groupOf(level,members.get(1))),"The remaining members lost their original group");
        test.assertTrue(revisions.equals(members.stream().map(PolyBlockEntity::revision).toList()),
            "Changing membership rewrote the local geometry");
        test.succeed();
    }

    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void splittingAnOpenGroupKeepsOnlyItsOuterCaps(GameTestHelper test) {
        var first = test.absolutePos(new BlockPos(2,2,2));
        var second = first.east();
        var third = first.east(2);
        var player = createGroup(test,first,second,third);
        var menu = openGroup(player,first);
        var prism = prism(menu.document.bounds(),0,48,16,16);
        var visible = prism.baseFaces().stream().filter(face -> !onX(prism,face,0)).toList();
        var shell = prism.toBuilder().meshFaces(visible).build();
        var result = menu.apply(player,shell.packed(),true);
        test.assertTrue(result.isEmpty(),"Could not save the open shell: "+result);
        test.assertTrue(openGroup(player,second).document.equals(shell),"Reopening changed the original open graph");
        test.assertTrue(armor(test,second).getPersistentData().contains(PolyBlockEntity.GROUP_CAPS_TAG),
            "Confirmed save did not record the generated caps");
        player.closeContainer();
        ArmorGroups.edit(player,first,ArmorGroups.Edit.TOGGLE_SPLIT);
        ArmorGroups.edit(player,second,ArmorGroups.Edit.TOGGLE_SPLIT);
        ArmorGroups.edit(player,first,ArmorGroups.Edit.SPLIT);

        var split = openGroup(player,first).document;
        test.assertTrue(split.baseFaces().stream().noneMatch(face -> onX(split,face,16)),
            "Rejoining the split subset exposed its internal cell caps");
        test.assertTrue(split.baseFaces().stream().anyMatch(face -> onX(split,face,32)),
            "Reopening the split group lost its outer cap");
        test.assertTrue(ArmorGroups.groupOf(test.getLevel(),armor(test,third))==null,"A lone member kept its old group");
        test.succeed();
    }

    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void savingAChangedFootprintKeepsOriginalCoordinatesAndLooseControls(GameTestHelper test) {
        var first = test.absolutePos(new BlockPos(2,2,2));
        var player = createGroup(test,first,first.east(),first.east(2));
        var menu = openGroup(player,first);
        var builder = prism(menu.document.bounds(),16,48,8,9.003).toBuilder();
        builder.addCustomVertex(37,4,5);
        var exact = builder.build();
        test.assertTrue(menu.previewLayout(exact).removing().equals(List.of(BlockPos.ZERO)),
            "The draft did not mark its empty cell before saving");
        var result = menu.apply(player,exact.packed());
        test.assertTrue(result.isEmpty(),"Could not save the slope: "+result);
        test.assertTrue(test.getLevel().isEmptyBlock(first),"The empty cell was not removed");
        var local = armor(test,first.east(2)).document();
        test.assertTrue(local.vertices().stream().anyMatch(v -> v.type()==VertexType.CUSTOM
            && v.position().equals(new Polyhedron.Point(5,4,5))),"Saving discarded a loose custom vertex");
        var reopened = openGroup(player,first.east(2));
        test.assertTrue(first.equals(reopened.origin()) && exact.equals(reopened.document),
            "The reopened graph moved or introduced a rounded seam");
        test.succeed();
    }

    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void groupPreviewMarksOverflowAcrossAMissingCell(GameTestHelper test) {
        var first = test.absolutePos(new BlockPos(2,2,2));
        var player = createGroup(test,first,first.east(2));
        var menu = openGroup(player,first);
        var overflow = prism(menu.document.bounds(),0,48,16,16);
        var preview = menu.previewLayout(overflow);
        test.assertTrue("multi_outside".equals(preview.error()) && !preview.outsideFaces().isEmpty(),
            "The preview did not flag faces crossing the missing cell");
        test.assertTrue("multi_outside".equals(menu.apply(player,overflow.packed()))
            && test.getLevel().isEmptyBlock(first.east()),"Saving disagreed with the layout preview");
        test.succeed();
    }

    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void deniedOpenSaveKeepsGeometryAndSuccessfulSaveRemovesTheEmptyMember(GameTestHelper test) {
        var level = test.getLevel();
        var first = test.absolutePos(new BlockPos(2,2,2));
        var second = first.east();
        var player = createGroup(test,first,second);
        var menu = openGroup(player,first);
        var before = armor(test,first).document();
        armor(test,second).setConsumedItem(new ItemStack(Items.IRON_BLOCK));
        var builder = PolyShape.builder(menu.document.bounds());
        int a=builder.addNormalVertex(2,2,2),b=builder.addNormalVertex(14,2,2),c=builder.addNormalVertex(2,14,2);
        var open = builder.meshFaces(List.of(new Polyhedron.Triangle(a,b,c))).build();

        Consumer<BlockEvent.BreakEvent> deny = event -> {
            if (event.getPlayer()==player && event.getPos().equals(second)) event.setCanceled(true);
        };
        NeoForge.EVENT_BUS.addListener(deny);
        String rejected;
        try {
            rejected = menu.apply(player,open.packed(),true);
        } finally {
            NeoForge.EVENT_BUS.unregister(deny);
        }
        test.assertTrue("permission".equals(rejected) && before.equals(armor(test,first).document())
            && armor(test,second).getConsumedItem().is(Items.IRON_BLOCK)
            && player.getInventory().countItem(Items.IRON_BLOCK)==0,"A denied group edit committed changes");
        test.runAfterDelay(5,() -> {
            var result = menu.apply(player,open.packed(),true);
            test.assertTrue(result.isEmpty() && level.isEmptyBlock(second),"Confirmed save kept an empty member: "+result);
            test.assertTrue(ArmorGroups.groupOf(level,armor(test,first))==null,"The remaining singleton kept its group");
            test.assertTrue(player.getInventory().countItem(Items.IRON_BLOCK)==1,"The paid material was not refunded exactly once");
            test.succeed();
        });
    }

    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void deniedBlueprintPlacementRollsBackTheGroupEdit(GameTestHelper test) {
        var level = test.getLevel();
        var first = test.absolutePos(new BlockPos(2,2,2));
        var second = first.east();
        level.setBlockAndUpdate(first,Copypoly.POLY.get().defaultBlockState());
        var player = playerAt(test,first);
        player.getInventory().add(new ItemStack(Copypoly.ITEM.get(),2));
        var original = armor(test,first);
        original.setConsumedItem(new ItemStack(Items.IRON_BLOCK));
        var bounds = new ShapeBounds(32,16,16);
        ArmorGroupMenu.openBlueprint(player,first,original.revision(),BlockPos.ZERO,prism(bounds,0,32,16,16),
            List.of(BlockPos.ZERO,BlockPos.ZERO.east()));
        var menu = (ArmorGroupMenu)player.containerMenu;
        var replacement = prism(bounds,16,32,8,8);
        Consumer<BlockEvent.EntityPlaceEvent> deny = event -> {
            if (event.getEntity()==player && event.getPos().equals(second)) event.setCanceled(true);
        };
        NeoForge.EVENT_BUS.addListener(deny);
        String result;
        try {
            result = menu.apply(player,replacement.packed());
        } finally {
            NeoForge.EVENT_BUS.unregister(deny);
        }
        test.assertTrue("permission".equals(result) && level.isEmptyBlock(second)
            && level.getBlockEntity(first)==original && original.getConsumedItem().is(Items.IRON_BLOCK)
            && player.getInventory().countItem(Copypoly.ITEM.get())==2,
            "Denied blueprint placement left a partial group edit: "+result);
        test.succeed();
    }

    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void paintedCutAcrossAClosedGroupSavesAndReopens(GameTestHelper test) {
        var first = test.absolutePos(new BlockPos(2,2,2));
        var second = first.east();
        var player = createGroup(test,first,second);
        var menu = openGroup(player,first);
        var slope = prism(menu.document.bounds(),0,32,6.7,13.6);
        var top = IntStream.range(0,slope.baseFaces().size()).filter(i -> IntStream.of(slope.baseFaces().get(i).indices())
            .allMatch(id -> slope.vertex(id).position().y()>0)).boxed().toList();
        double cutZ = 5.3;
        var line = top.stream().flatMap(i -> {
            var face = slope.baseFaces().get(i);
            return List.of(edge(face.a(),face.b()),edge(face.b(),face.c()),edge(face.c(),face.a())).stream();
        }).distinct().filter(e -> slope.vertex(e.source()).position().z()!=slope.vertex(e.target()).position().z())
            .sorted(Comparator.comparingDouble(e -> slope.vertex(e.source()).position().x()+slope.vertex(e.target()).position().x()))
            .map(e -> {
                double z0 = slope.vertex(e.source()).position().z(), z1 = slope.vertex(e.target()).position().z();
                return new PolyShape.EdgePoint(e,(cutZ-z0)/(z1-z0));
            }).toList();
        test.assertTrue(line.size()==3,"The cut must cross both top triangles");
        var cut = slope.splitFaceAlongEdges(top,line);
        test.assertTrue(cut.connections().size()==2,"The cut did not partition the top face");
        var builder = cut.toBuilder();
        var red = BuiltInRegistries.BLOCK.getKey(Blocks.RED_WOOL);
        for (var face : cut.baseFaces()) {
            var points = IntStream.of(face.indices()).mapToObj(id -> cut.vertex(id).position()).toList();
            if (points.stream().anyMatch(p -> p.y()==0 || p.z()>cutZ)) continue;
            var uv = points.stream().map(p -> new FaceAppearance.Uv(p.x()/2,p.z())).toList();
            builder.paint(face,new FaceAppearance(red,uv.get(0),uv.get(1),uv.get(2)));
        }
        var painted = builder.build();
        test.assertTrue(painted.hasFaceAppearances(),"The cut did not create a paintable region");
        var result = menu.apply(player,painted.packed());
        test.assertTrue(result.isEmpty(),"Saving the painted cut failed: "+result);
        for (var pos : List.of(first,second)) {
            var doc = armor(test,pos).document();
            test.assertTrue(doc.compile().geometry().closed() && !doc.connections().isEmpty(),
                "An edited block lost its closed solid or cut");
            var styles = doc.appearanceSurfaces(Vec3.atLowerCornerOf(pos.subtract(first)));
            test.assertTrue(!styles.isEmpty() && styles.stream().allMatch(patch ->
                red.equals(patch.appearance().material()) && patch.a().z*16<=cutZ+1e-6
                    && patch.b().z*16<=cutZ+1e-6 && patch.c().z*16<=cutZ+1e-6),
                "A block lost its paint or applied it across the cut");
        }
        var westSeam = roofSeam(armor(test,first).document(),16);
        var eastSeam = roofSeam(armor(test,second).document(),0);
        test.assertTrue(!westSeam.isEmpty() && westSeam.equals(eastSeam),
            "The saved roof has different edge segments on either side of the grid plane");
        test.assertTrue(openGroup(player,second).document.equals(painted),
            "The reopened group did not keep the cut, material and UVs");
        test.succeed();
    }

    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void materialDividerKeepsTheSavedGroupMeshAndCollision(GameTestHelper test) {
        var first=test.absolutePos(new BlockPos(2,2,2));
        var second=first.east();
        var player=createGroup(test,first,second);
        var menu=openGroup(player,first);
        var slope=prism(menu.document.bounds(),0,32,6.7,13.6);
        var initialResult=menu.apply(player,slope.packed());
        test.assertTrue(initialResult.isEmpty(),"Could not install the group roof: "+initialResult);
        var cells=List.of(armor(test,first),armor(test,second));
        var original=cells.stream().map(PolyBlockEntity::document).toList();
        var collision=cells.stream().map(PolyBlockEntity::shape).toList();
        var outlines=cells.stream().map(PolyBlockEntity::outline).toList();
        var geometry=cells.stream().map(PolyBlockEntity::poly).toList();
        var stamp=cells.stream().map(cell -> ((PolyArmorAccess)cell).fireControl$armorDamage().stamp()).toList();

        double z=5.3/16;
        var a=new Vec3(0,6.7/16,0);
        var b=new Vec3(2,13.6/16,0);
        var c=b.add(0,0,z);
        var d=a.add(0,0,z);
        var cross=b.subtract(a).cross(d.subtract(a)).normalize();
        var id=UUID.randomUUID();
        var line=new SurfaceMaterials.WorldStroke(id,List.of(new SurfaceMaterials.WorldSection(d,c,cross)));
        var red=BuiltInRegistries.BLOCK.getKey(Blocks.RED_WOOL);
        var uv=new FaceAppearance(red,
            new FaceAppearance.Uv(0,0),new FaceAppearance.Uv(16,0),new FaceAppearance.Uv(16,5.3));
        var colors=List.of(new FaceAppearance.Surface(a,b,c,uv),new FaceAppearance.Surface(a,c,d,
            new FaceAppearance(red,uv.first(),uv.third(),new FaceAppearance.Uv(0,5.3))));
        test.runAfterDelay(5,() -> {
            var edit=openGroup(player,second);
            var unpainted=edit.document.withProjectedStrokes(List.of(line),Vec3.ZERO);
            test.assertTrue(unpainted.samePaint(edit.document) && unpainted.materials().strokes().size()==1,
                "The unpainted draft did not contain just the new divider");
            var result=edit.apply(player,unpainted.packed());
            test.assertTrue(result.isEmpty(),"Could not save the unpainted divider: "+result);
            var registries=test.getLevel().registryAccess();
            for (var cell : cells) {
                var restored=new PolyBlockEntity(cell.getBlockPos(),cell.getBlockState());
                restored.loadWithComponents(cell.saveWithoutMetadata(registries),registries);
                test.assertTrue(restored.document().equals(cell.document()) && !restored.document().hasFaceAppearances()
                    && restored.document().materials().strokes().stream().map(SurfaceMaterials.Stroke::id).toList().equals(List.of(id)),
                    "Block NBT did not keep the divider independently of paint");
            }
            test.assertTrue(openGroup(player,first).document.equals(unpainted),"Reopening lost the unpainted divider");
        });
        test.runAfterDelay(10,() -> {
            var edit=openGroup(player,second);
            var saved=edit.document.withProjectedMaterials(List.of(line),colors,Vec3.ZERO);
            test.assertTrue(saved.materials().strokes().size()==1 && saved.hasFaceAppearances(),
                "The draft lost its material divider or paint");
            var result=edit.apply(player,saved.packed());
            test.assertTrue(result.isEmpty(),"Could not save the painted divider: "+result);
            for (int i=0; i<cells.size(); i++) {
                var cell=cells.get(i);
                test.assertTrue(cell.document().sameMesh(original.get(i)) && cell.poly()==geometry.get(i)
                    && cell.shape()==collision.get(i) && cell.outline()==outlines.get(i)
                    && ((PolyArmorAccess)cell).fireControl$armorDamage().stamp()==stamp.get(i),
                    "The material edit changed existing geometry, collision, outlines or damage");
                var mapped=cell.document().appearanceSurfaces(Vec3.atLowerCornerOf(cell.getBlockPos().subtract(first)));
                test.assertTrue(!mapped.isEmpty() && mapped.stream().allMatch(patch ->
                    red.equals(patch.appearance().material()) && patch.a().z<=z+2e-6 && patch.b().z<=z+2e-6 && patch.c().z<=z+2e-6),
                    "Transfer lost the paint or crossed the divider");
                test.assertTrue(cell.document().materials().strokes().stream().map(SurfaceMaterials.Stroke::id).toList().equals(List.of(id)),
                    "The two cells did not keep the same divider identity");
            }
            test.runAfterDelay(5,() -> {
                var reopened=openGroup(player,first);
                test.assertTrue(reopened.document.equals(saved),"Reopening lost the independent material data");
                var erased=saved.withMaterials(new SurfaceMaterials(List.of(),saved.materials().paints()));
                var deleted=reopened.apply(player,erased.packed());
                test.assertTrue(deleted.isEmpty(),"Deleting the divider failed: "+deleted);
                for (int i=0; i<cells.size(); i++) {
                    var cell=cells.get(i);
                    var roundTrip=PolyShape.fromPacked(cell.document().packed());
                    test.assertTrue(cell.poly()==geometry.get(i) && cell.shape()==collision.get(i)
                        && roundTrip.sameMesh(original.get(i)) && roundTrip.hasFaceAppearances()
                        && roundTrip.materials().strokes().isEmpty(),"Deleting a line changed the painted face or the mesh");
                }
                test.assertTrue(openGroup(player,second).document.equals(erased),"The removed divider returned on reopening");
                test.succeed();
            });
        });
    }

    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void narrowPaintTileSurvivesGroupSave(GameTestHelper test) {
        var first=test.absolutePos(new BlockPos(2,2,2));
        var second=first.east();
        var player=createGroup(test,first,second);
        var menu=openGroup(player,first);
        var bounds=menu.document.bounds();
        var roof=prism(bounds,0,32,8,8).transformPositions(p -> bounds.point(p.x(),p.y(),p.z()/16));
        var installed=menu.apply(player,roof.packed());
        test.assertTrue(installed.isEmpty(),"Could not prepare the narrow group: "+installed);
        var cells=List.of(armor(test,first),armor(test,second));
        var original=cells.stream().map(PolyBlockEntity::document).toList();
        test.runAfterDelay(5,() -> {
            var edit=openGroup(player,first);
            var face=edit.document.baseFaces().stream()
                .filter(t -> IntStream.of(t.indices()).allMatch(id -> edit.document.vertex(id).position().y()==8))
                .map(FaceAppearance::key).findFirst().orElseThrow();
            int at=SurfaceMaterials.Point.UNIT/5;
            var tile=new SurfaceMaterials.Tile(face,new SurfaceMaterials.Point(at,at),
                new SurfaceMaterials.Point(at+1,at),new SurfaceMaterials.Point(at,at+1));
            var red=BuiltInRegistries.BLOCK.getKey(Blocks.RED_WOOL);
            var uv=new FaceAppearance(red,new FaceAppearance.Uv(0,0),new FaceAppearance.Uv(16,0),new FaceAppearance.Uv(0,16));
            var draft=edit.document.withMaterials(new SurfaceMaterials(List.of(),List.of(new SurfaceMaterials.Paint(tile,uv))));
            var tiny=draft.appearanceSurfaces(Vec3.ZERO).getFirst();
            double twiceArea=tiny.b().subtract(tiny.a()).cross(tiny.c().subtract(tiny.a())).length();
            test.assertTrue(twiceArea>2e-16 && twiceArea<1e-15,"The paint fixture did not exercise the UV cutoff");
            var result=edit.apply(player,draft.packed());
            test.assertTrue(result.isEmpty(),"Saving a group with a tiny paint tile failed: "+result);
            var registries=test.getLevel().registryAccess();
            var savedPaint=new ArrayList<SurfaceMaterials.Paint>();
            for (int i=0;i<cells.size();i++) {
                var cell=cells.get(i);
                var restored=new PolyBlockEntity(cell.getBlockPos(),cell.getBlockState());
                restored.loadWithComponents(cell.saveWithoutMetadata(registries),registries);
                test.assertTrue(restored.document().equals(cell.document()) && restored.document().sameMesh(original.get(i)),
                    "Block NBT changed the saved paint or mesh");
                savedPaint.addAll(restored.document().materials().paints());
            }
            test.assertTrue(!savedPaint.isEmpty() && savedPaint.stream().allMatch(paint -> red.equals(paint.appearance().material())),
                "The saved cells lost the tiny painted region");
            test.assertTrue(openGroup(player,second).document.equals(draft),"Reopening lost the painted group draft");
            test.succeed();
        });
    }

    private static PolyShape.Connection edge(int a, int b) {
        return new PolyShape.Connection(Math.min(a,b),Math.max(a,b));
    }

    private static Set<Set<Polyhedron.Point>> roofSeam(PolyShape shape, int plane) {
        var seam = new HashSet<Set<Polyhedron.Point>>();
        for (var face : shape.baseFaces()) {
            var points = IntStream.of(face.indices()).mapToObj(id -> shape.vertex(id).position()).toList();
            if (points.stream().anyMatch(p -> p.y()==0)) continue;
            var rim = points.stream().filter(p -> p.x()==plane)
                .map(p -> ShapeBounds.BLOCK.pointTicks(0,p.ty(),p.tz())).toList();
            if (rim.size()==2) seam.add(Set.copyOf(rim));
        }
        return seam;
    }

    @GameTest(template = "empty", templateNamespace = "create_fire_control")
    public static void sableTranslationKeepsMembershipAndTheSavedDraft(GameTestHelper test) {
        if (!ModList.get().isLoaded("sable")) {
            test.succeed();
            return;
        }
        var first = test.absolutePos(new BlockPos(2,3,2));
        var second = first.east();
        var level = test.getLevel();
        var player = createGroup(test,first,second);
        var menu = openGroup(player,first);
        var shape = prism(menu.document.bounds(),0,32,8,9.003);
        var result = menu.apply(player,shape.packed());
        test.assertTrue(result.isEmpty(),"Could not prepare the saved slope: "+result);
        player.closeContainer();
        var id = ArmorGroups.groupOf(level,armor(test,first));
        var body = dev.ryanhcode.sable.api.SubLevelAssemblyHelper.assembleBlocks(level,first,List.of(first,second),
            new dev.ryanhcode.sable.companion.math.BoundingBox3i(first,second));
        try {
            var moved = body.getPlot().getCenterBlock();
            var left = armor(test,moved);
            var right = armor(test,moved.east());
            test.assertTrue(id.equals(ArmorGroups.groupOf(level,left)) && id.equals(ArmorGroups.groupOf(level,right)),
                "Assembly lost the roster for the moved members");
            var saved = ArmorGroups.draft(level,id,java.util.Map.of(moved,left,moved.east(),right));
            test.assertTrue(saved!=null && moved.equals(saved.origin()) && shape.equals(saved.document()),
                "The saved draft did not translate with the group");
        } finally {
            body.markRemoved();
            dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(level).processSubLevelRemovals();
        }
        test.succeed();
    }

    private static ServerPlayer createGroup(GameTestHelper test, BlockPos first, BlockPos... others) {
        var player = playerAt(test,first);
        player.setItemInHand(InteractionHand.MAIN_HAND,AllItems.WRENCH.asStack());
        var positions = new ArrayList<>(List.of(first));
        positions.addAll(List.of(others));
        for (var pos : positions) {
            test.getLevel().setBlockAndUpdate(pos,Copypoly.POLY.get().defaultBlockState());
            clickWrench(player,pos);
        }
        return player;
    }

    private static PolyBlockEntity armor(GameTestHelper test, BlockPos pos) {
        return (PolyBlockEntity)test.getLevel().getBlockEntity(pos);
    }

    private static PolyShape prism(ShapeBounds bounds, int left, int right, double leftHeight, double rightHeight) {
        var points = new ArrayList<Polyhedron.Point>();
        for (int x : new int[]{left,right})
            for (double y : new double[]{0,x==left ? leftHeight : rightHeight})
                for (int z : new int[]{0,16}) points.add(bounds.point(x,y,z));
        return PolyShape.fromGeometry(Polyhedron.of(points,bounds)).editableMesh();
    }

    private static boolean onX(PolyShape shape, Polyhedron.Triangle face, int x) {
        return shape.vertex(face.a()).position().x()==x && shape.vertex(face.b()).position().x()==x
            && shape.vertex(face.c()).position().x()==x;
    }

    private static ServerPlayer playerAt(GameTestHelper test, BlockPos pos) {
        var level = test.getLevel();
        var cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(),"armor-group-test"),false);
        var player = new ServerPlayer(level.getServer(),level,cookie.gameProfile(),cookie.clientInformation());
        player.connection = new ServerGamePacketListenerImpl(level.getServer(),
            new Connection(PacketFlow.SERVERBOUND),player,cookie) {
            @Override public void send(Packet<?> packet, PacketSendListener listener) {}
        };
        var center = Vec3.atCenterOf(pos);
        player.moveTo(center.x,center.y-player.getEyeHeight(),center.z,0,0);
        return player;
    }

    private static void clickWrench(ServerPlayer player, BlockPos pos) {
        var event = NeoForge.EVENT_BUS.post(new PlayerInteractEvent.LeftClickBlock(player,pos,Direction.UP,
            PlayerInteractEvent.LeftClickBlock.Action.START));
        if (!event.isCanceled()) throw new IllegalStateException("Wrench click did not intercept mining");
    }

    private static void putAwayWrench(ServerPlayer player) {
        player.setItemInHand(InteractionHand.MAIN_HAND,ItemStack.EMPTY);
        ArmorGroups.playerTick(new PlayerTickEvent.Post(player));
    }

    private static void switchAwayAndBack(ServerPlayer player) {
        player.connection.handleSetCarriedItem(new ServerboundSetCarriedItemPacket(1));
        player.connection.handleSetCarriedItem(new ServerboundSetCarriedItemPacket(0));
    }

    private static ArmorGroupMenu openGroup(ServerPlayer player, BlockPos anchor) {
        Copypoly.POLY.get().openEditor(player.level(),anchor,player);
        player.containerMenu.clickMenuButton(player,PolyMenu.MULTI_EDIT_BUTTON);
        return (ArmorGroupMenu)player.containerMenu;
    }
}

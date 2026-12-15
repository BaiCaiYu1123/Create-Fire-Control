package com.hooya.stabilizedturret.client.armor;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.copypoly.Copypoly;
import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import com.simibubi.create.AllItems;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import java.awt.Color;
import java.util.List;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class ArmorGroupOutlineClientProbe {
    private static final BlockPos FIRST = new BlockPos(-2,101,0);
    private static final BlockPos SECOND = new BlockPos(0,101,0);
    private static final BlockPos THIRD = new BlockPos(2,101,0);
    private static final BlockPos FOURTH = THIRD.south();
    private static int stage;
    private static int ticks;

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!Boolean.getBoolean("create_fire_control.groupArmorOutlineSmoke") || stage==99) return;
        var mc = Minecraft.getInstance();
        try {
            run(mc);
        } catch (Exception failure) {
            LogUtils.getLogger().error("ARMOR_GROUP_OUTLINE_FAIL stage={}",stage,failure);
            stage = 99;
            mc.stop();
        }
    }

    private static void run(Minecraft mc) throws Exception {
        if (++ticks>2400) throw new IllegalStateException("Timed out at stage "+stage);
        if (stage==0 && (mc.screen instanceof TitleScreen || mc.screen instanceof AccessibilityOnboardingScreen)
                && mc.getOverlay()==null) {
            mc.options.renderDistance().set(4);
            mc.options.simulationDistance().set(5);
            mc.options.pauseOnLostFocus = false;
            var settings = new LevelSettings("Armor group outlines",GameType.CREATIVE,false,Difficulty.PEACEFUL,true,
                new GameRules(),WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel("armor-group-outlines",settings,new WorldOptions(1234,false,false),
                WorldPresets::createNormalWorldDimensions,mc.screen);
            next();
        } else if (stage==1 && mc.player!=null && mc.screen==null && mc.getSingleplayerServer()!=null) {
            var server = mc.getSingleplayerServer();
            server.execute(() -> {
                var level = server.overworld();
                var player = server.getPlayerList().getPlayers().getFirst();
                for (var pos : BlockPos.betweenClosed(new BlockPos(-4,100,-6),new BlockPos(4,106,4)))
                    level.setBlockAndUpdate(pos,Blocks.AIR.defaultBlockState());
                var wedge = Polyhedron.freeformFromHull(List.of(
                    new Polyhedron.Point(0,0,0),new Polyhedron.Point(16,0,0),new Polyhedron.Point(16,0,16),
                    new Polyhedron.Point(0,0,16),new Polyhedron.Point(0,16,0),new Polyhedron.Point(0,16,16)));
                var positions = List.of(FIRST,SECOND,THIRD,FOURTH);
                for (var pos : positions) {
                    level.setBlockAndUpdate(pos,Copypoly.POLY.get().defaultBlockState());
                    ((PolyBlockEntity)level.getBlockEntity(pos)).setPoly(wedge);
                }
                player.getAbilities().flying = true;
                player.onUpdateAbilities();
                player.moveTo(.5,102.8-player.getEyeHeight(),-3,0,10);
                var wrench = AllItems.WRENCH.asStack();
                player.setItemInHand(InteractionHand.MAIN_HAND,wrench);
                for (var pos : positions) {
                    if (pos.equals(THIRD)) {
                        player.connection.handleSetCarriedItem(new ServerboundSetCarriedItemPacket(1));
                        player.connection.handleSetCarriedItem(new ServerboundSetCarriedItemPacket(0));
                    }
                    NeoForge.EVENT_BUS.post(new PlayerInteractEvent.LeftClickBlock(player,pos,Direction.NORTH,
                        PlayerInteractEvent.LeftClickBlock.Action.START));
                }
                player.connection.teleport(.5,102.8-player.getEyeHeight(),-5.5,0,10);
                player.inventoryMenu.broadcastChanges();
            });
            next();
        } else if (stage==2 && ticks>60 && AllItems.WRENCH.isIn(mc.player.getMainHandItem())
                && mc.level.getBlockEntity(THIRD) instanceof PolyBlockEntity) {
            try (var screenshot = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                screenshot.writeToFile(mc.gameDirectory.toPath().resolve("armor-group-outlines.png"));
                var counts = countColors(screenshot);
                if (counts[0]<60 || counts[1]<60)
                    throw new IllegalStateException("Different group colors are missing: "+counts[0]+", "+counts[1]);
            }
            mc.getSingleplayerServer().execute(() -> mc.getSingleplayerServer().getPlayerList().getPlayers().getFirst()
                .setItemInHand(InteractionHand.MAIN_HAND,ItemStack.EMPTY));
            next();
        } else if (stage==3 && ticks>15 && mc.player.getMainHandItem().isEmpty()) {
            try (var screenshot = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                var counts = countColors(screenshot);
                if (counts[0]>5 || counts[1]>5) throw new IllegalStateException("Group colors stayed after putting the wrench away");
            }
            LogUtils.getLogger().info("ARMOR_GROUP_OUTLINE_PASS: two outline colors rendered on sloped armor and disappeared without the wrench");
            stage = 99;
            mc.stop();
        }
    }

    private static int[] countColors(NativeImage screenshot) {
        int first = rgba(Color.HSBtoRGB(.12f,.82f,1));
        int second = rgba(Color.HSBtoRGB(.738034f,.82f,1));
        var counts = new int[2];
        for (int y = 0; y < screenshot.getHeight(); y++) {
            for (int x = 0; x < screenshot.getWidth(); x++) {
                int pixel = screenshot.getPixelRGBA(x,y);
                if (pixel==first) counts[0]++;
                if (pixel==second) counts[1]++;
            }
        }
        return counts;
    }

    private static int rgba(int rgb) {
        return rgb & 0xff00ff00 | (rgb & 255)<<16 | (rgb>>>16 & 255);
    }

    private static void next() { stage++; ticks = 0; }
}

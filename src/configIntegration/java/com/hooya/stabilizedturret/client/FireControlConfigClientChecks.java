package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.armor.ArmorGroupMenu;
import com.hooya.stabilizedturret.content.controller.ManagedCannonDamage;
import com.hooya.stabilizedturret.content.controller.MianbaoDeferredDetonation;
import com.hooya.stabilizedturret.copypoly.Copypoly;
import com.hooya.stabilizedturret.copypoly.PolyMenu;
import com.hooya.stabilizedturret.copypoly.client.PolyScreen;
import net.minecraft.core.BlockPos;
import com.hooya.stabilizedturret.config.FireControlSettings;
import net.createmod.catnip.config.ui.ConfigScreenList;
import net.createmod.catnip.config.ui.ConfigHelper;
import net.createmod.catnip.config.ui.SubMenuConfigScreen;
import net.createmod.catnip.config.ui.entries.SubMenuEntry;
import net.createmod.catnip.config.ui.entries.ValueEntry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import rbasamoyai.createbigcannons.index.CBCEntityTypes;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Real client navigation, Chinese rendering, global-file save and return-path verification. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class FireControlConfigClientChecks {
    private static int age, settle, stage, titleStage, titleSettle;
    private static boolean launched, finished, originalRadar, originalShortcut, originalArmor;
    private static boolean originalBlockDamage;
    private static Screen pause, root, serverRoot, gameplayRoot;
    private static Screen titleParent, titleRoot, armorLimits, weaponSettings;
    private static int originalBoreLimit;
    private static BlockPos armorRow;
    private static BlockPos protectedImpact, protectedRocket;
    private static int originalBlockLimit, originalVertexLimit;

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!Boolean.getBoolean("create_fire_control.configClientChecks") || finished) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (++age > 2400) throw new AssertionError("Configuration client check timed out");
            if (!launched && age > 80 && mc.screen != null
                    && mc.screen.getClass().getSimpleName().equals("AccessibilityOnboardingScreen")) {
                mc.setScreen(new TitleScreen());
                return;
            }
            if (!launched && age > 80 && mc.getOverlay() == null
                    && (mc.screen instanceof TitleScreen || titleStage > 0)) {
                if (++titleSettle < 20) return;
                titleSettle = 0;
                checkTitleMenu(mc);
                return;
            }
            if (mc.level == null || mc.player == null || ++settle < 30) return;
            settle = 0;
            switch (stage++) {
                case 0 -> {
                    mc.options.pauseOnLostFocus = false;
                    mc.options.guiScale().set(2);
                    mc.resizeDisplay();
                    mc.getToasts().clear();
                    mc.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
                    Files.createDirectories(Path.of("config-ui-qa"));
                    originalRadar = FireControlSettings.RADAR_RAYCAST.get();
                    originalArmor = FireControlSettings.EQUIVALENT_ARMOR.get();
                    originalShortcut = FireControlSettings.SHOW_PAUSE_BUTTON.get();
                    pause = new PauseScreen(true);
                    mc.setScreen(pause);
                }
                case 1 -> {
                    snapshot("01-pause-button");
                    var button = pause.children().stream().filter(FireControlConfigButton.class::isInstance)
                            .map(FireControlConfigButton.class::cast).findFirst()
                            .orElseThrow(() -> new AssertionError("Pause-menu config button missing"));
                    require(button.getWidth() == 20 && button.getHeight() == 20, "Config entry is not square");
                    button.onPress();
                    root = mc.screen;
                }
                case 2 -> {
                    require(mc.screen instanceof FireControlConfigMenu, "Wrong configuration root");
                    for (String name : new String[]{"客户端配置", "通用配置", "服务端配置"}) require(hasButton(mc.screen, name), name);
                    snapshot("02-root-chinese");
                    click("服务端配置");
                    serverRoot = mc.screen;
                }
                case 3 -> {
                    snapshot("03-server-categories");
                    clickGroup("导弹参数与雷达");
                    gameplayRoot = mc.screen;
                }
                case 4 -> {
                    require(mc.screen instanceof FireControlConfigScreen, "Untranslated generated config screen");
                    snapshot("04-missiles-and-radar");
                    clickGroup("雷达");
                }
                case 5 -> {
                    snapshot("05-radar-raycast");
                    var screen = (FireControlConfigScreen) mc.screen;
                    var entry = entries(screen).children().stream().filter(ValueEntry.class::isInstance)
                            .map(ValueEntry.class::cast).findFirst().orElseThrow();
                    entry.setValue(!originalRadar);
                }
                case 6 -> click("保存修改");
                case 7 -> {
                    require(hasButton(mc.screen, "确认") && hasButton(mc.screen, "取消"), "Save prompt is not Chinese");
                    snapshot("05b-save-confirmation");
                    click("确认");
                }
                case 8 -> {
                    require(FireControlSettings.RADAR_RAYCAST.get() != originalRadar, "Server change did not apply");
                    Path global = FMLPaths.CONFIGDIR.get().resolve(FireControlSettings.SERVER_FILE);
                    String file = Files.readString(global);
                    require(file.contains("raycast = " + !originalRadar), "Server config not persisted globally");
                    var entry = entries((SubMenuConfigScreen) mc.screen).children().stream().filter(ValueEntry.class::isInstance)
                            .map(ValueEntry.class::cast).findFirst().orElseThrow();
                    entry.setValue(originalRadar);
                }
                case 9 -> click("保存修改");
                case 10 -> click("确认");
                case 11 -> mc.setScreen(gameplayRoot);
                case 12 -> {
                    clickGroup(Component.translatable("create_fire_control.config.missiles").getString());
                    mc.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                            .findFirst().orElseThrow().setValue("AIM-9X");
                }
                case 13 -> {
                    snapshot("06-aim-9x-model");
                    clickGroup("AIM-9X 红外格斗弹");
                }
                case 14 -> {
                    var fields = entries((SubMenuConfigScreen) mc.screen).children().stream().filter(ValueEntry.class::isInstance)
                            .map(row -> ((ValueEntry<?>) row).getLabelTooltip().getFirst().getString()).toList();
                    require(fields.size() == 3 && fields.containsAll(java.util.List.of("寿命（秒）", "最大速度（方块/秒）", "动力段时长（秒）")),
                            "AIM-9X must show its own lifetime, speed and powered duration fields: " + fields);
                    snapshot("07-aim-9x-settings");
                    mc.setScreen(root);
                }
                case 15 -> click("客户端配置");
                case 16 -> {
                    snapshot("08-client-categories");
                    clickGroup("瞄准镜与光电吊舱");
                }
                case 17 -> {
                    snapshot("09-client-scope-settings");
                    mc.setScreen(root);
                    click("通用配置");
                }
                case 18 -> {
                    snapshot("10-common-settings");
                    require(FireControlSettings.RADAR_RAYCAST.get() == originalRadar, "Fixture did not restore original config");
                    var entry = entries((SubMenuConfigScreen) mc.screen).children().stream().filter(ValueEntry.class::isInstance)
                            .map(ValueEntry.class::cast).findFirst().orElseThrow();
                    entry.setValue(!originalShortcut);
                    mc.screen.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0);
                }
                case 19 -> {
                    require(hasButton(mc.screen, "保存修改") && hasButton(mc.screen, "不保存") && hasButton(mc.screen, "取消"),
                            "Escape did not show the Chinese save/discard/cancel prompt");
                    snapshot("11-pending-exit-confirmation");
                    click("取消");
                }
                case 20 -> {
                    require(mc.screen instanceof FireControlConfigScreen && !ConfigHelper.changes.isEmpty(),
                            "Cancel discarded the user's pending edit");
                    click("返回");
                }
                case 21 -> click("不保存");
                case 22 -> {
                    require(mc.screen == root, "Discard did not return to configuration root");
                    require(FireControlSettings.SHOW_PAUSE_BUTTON.get() == originalShortcut && ConfigHelper.changes.isEmpty(),
                            "Discard wrote the pending common setting");
                    root.onClose();
                }
                case 23 -> {
                    require(mc.screen == pause, "Closing the config root did not return to pause menu");
                    snapshot("12-returned-to-pause");
                    mc.setScreen(serverRoot);
                    clickGroup("装甲与穿透");
                }
                case 24 -> {
                    require(mc.screen instanceof FireControlConfigScreen,"Armor button did not open translated server settings");
                    var rows=entries((SubMenuConfigScreen)mc.screen).children();
                    require(rows.size()==1&&rows.getFirst() instanceof ValueEntry<?>,"Armor submenu is missing its global switch");
                    var entry=(ValueEntry<Boolean>)rows.getFirst();
                    require(entry.getLabelTooltip().getFirst().getString().equals("全局等效装甲计算"),"Armor switch is not translated");
                    require(Boolean.valueOf(originalArmor).equals(entry.getValue()),"Armor switch shows the wrong value");
                    snapshot("13-equivalent-armor-server");entry.setValue(!originalArmor);
                }
                case 25 -> click("保存修改");
                case 26 -> click("确认");
                case 27 -> {
                    require(FireControlSettings.equivalentArmorEnabled()!=originalArmor,"Armor switch did not apply");
                    require(Files.readString(FMLPaths.CONFIGDIR.get().resolve(FireControlSettings.SERVER_FILE))
                            .contains("equivalentArmor = "+!originalArmor),"Armor switch was not persisted to the server config");
                    ((ValueEntry<Boolean>)entries((SubMenuConfigScreen)mc.screen).children().getFirst()).setValue(originalArmor);
                }
                case 28 -> click("保存修改");
                case 29 -> click("确认");
                case 30 -> mc.screen.onClose();
                case 31 -> {
                    require(mc.screen==serverRoot&&FireControlSettings.equivalentArmorEnabled()==originalArmor,"Armor submenu did not restore its value and return to server categories");
                    clickGroup("多面体装甲");
                    armorLimits = mc.screen;
                }
                case 32 -> {
                    require(mc.screen instanceof FireControlConfigScreen, "Polyhedral armor settings page did not open");
                    var rows = entries((SubMenuConfigScreen)mc.screen).children();
                    require(rows.size() == 3, "Expected three polyhedral armor settings");
                    var blocks = (ValueEntry<Integer>) rows.getFirst();
                    var vertices = (ValueEntry<Integer>) rows.get(1);
                    var bores = (ValueEntry<Integer>) rows.getLast();
                    require(blocks.getLabelTooltip().getFirst().getString().equals("多方块编辑最大方块数"),
                            "Block limit label is missing");
                    require(vertices.getLabelTooltip().getFirst().getString().equals("多方块编辑最大顶点数"),
                            "Vertex limit label is missing");
                    require(bores.getLabelTooltip().getFirst().getString().equals("每块多面体最多弹孔")
                            && FireControlSettings.ARMOR_MAX_HOLES_PER_BLOCK.getDefault() == 36, "Bore limit row or default is wrong");
                    snapshot("14-polyhedral-armor-limits");
                    originalBlockLimit = FireControlSettings.armorMaxEditBlocks();
                    originalVertexLimit = FireControlSettings.armorMaxEditVertices();
                    originalBoreLimit = FireControlSettings.armorMaxHolesPerBlock();
                    blocks.setValue(1024);
                    vertices.setValue(16);
                    bores.setValue(12);
                }
                case 33 -> click("保存修改");
                case 34 -> click("确认");
                case 35 -> {
                    require(FireControlSettings.armorMaxEditBlocks() == 1024 && FireControlSettings.armorMaxEditVertices() == 16
                                    && FireControlSettings.armorMaxHolesPerBlock() == 12,
                            "Limits did not apply after saving the settings page");
                    String text = Files.readString(FMLPaths.CONFIGDIR.get().resolve(FireControlSettings.SERVER_FILE));
                    require(text.contains("maxEditBlocks = 1024") && text.contains("maxEditVertices = 16")
                            && text.contains("maxHolesPerBlock = 12"),
                            "Limits did not persist to the server TOML");
                    mc.setScreen(null);
                    var server = mc.getSingleplayerServer();
                    server.submit(() -> {
                        var level = server.overworld();
                        var player = server.getPlayerList().getPlayers().getFirst();
                        armorRow = player.blockPosition().offset(0,2,3);
                        var state = Copypoly.POLY.get().defaultBlockState();
                        for (int y = 0; y < 4; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                            level.setBlockAndUpdate(armorRow.offset(x,y,z), state);
                        }
                        level.setBlockAndUpdate(armorRow.offset(16,3,15), state);
                        var damaged = (com.hooya.stabilizedturret.copypoly.PolyBlockEntity) level.getBlockEntity(armorRow.east());
                        var armor = (com.hooya.stabilizedturret.content.armor.PolyArmorAccess) damaged;
                        armor.fireControl$armorDamage().perforate(damaged.poly(), com.hooya.stabilizedturret.content.armor.ArmorHole.along(
                                new net.minecraft.world.phys.Vec3(.5,.5,0), new net.minecraft.world.phys.Vec3(0,0,1)));
                        armor.fireControl$armorChanged();
                    }).join();
                }
                case 36 -> {
                    var server = mc.getSingleplayerServer();
                    server.submit(() -> {
                        var player = server.getPlayerList().getPlayers().getFirst();
                        Copypoly.POLY.get().openEditor(server.overworld(), armorRow, player);
                    }).join();
                }
                case 37 -> {
                    require(mc.screen instanceof PolyScreen, "Single block editor did not open: " + mc.screen);
                    var editor = (PolyScreen)mc.screen;
                    mc.gameMode.handleInventoryButtonClick(editor.getMenu().containerId, PolyMenu.MULTI_EDIT_BUTTON);
                }
                case 38 -> {
                    require(mc.player.containerMenu instanceof ArmorGroupMenu, "Group editor did not open");
                    var menu = (ArmorGroupMenu)mc.player.containerMenu;
                    require(menu.members().size() == 1024
                            && menu.members().stream().noneMatch(member -> member.pos().equals(armorRow.offset(16,3,15))),
                            "Configured cap did not truncate the 1025-block group");
                    var mesh = com.hooya.stabilizedturret.content.armor.ArmorMesh.of(menu.document.previewGeometry());
                    var front = mesh.clip(new net.minecraft.world.phys.Vec3(1.5,.5,-1), new net.minecraft.world.phys.Vec3(1.5,.5,1));
                    require(front != null && Math.abs(front.fraction() - .5) < 1e-8, "The bore leaked into the group draft");
                    var server = mc.getSingleplayerServer();
                    String rejected = server.submit(() -> {
                        var player = server.getPlayerList().getPlayers().getFirst();
                        var group = (ArmorGroupMenu)player.containerMenu;
                        var shape = group.document;
                        var draft = shape.toBuilder();
                        for (int i = shape.vertices().size(); i <= Math.max(shape.vertices().size(), 16); i++) {
                            draft.addNormalVertex(1, 1, 1);
                        }
                        return group.apply(player, draft.build().packed(), true);
                    }).join();
                    require(rejected.equals("vertex_limit"), "Server accepted a draft over the configured vertex limit: " + rejected);
                    mc.screen.onClose();
                    mc.setScreen(armorLimits);
                    var rows = entries((SubMenuConfigScreen)mc.screen).children();
                    ((ValueEntry<Integer>)rows.getFirst()).setValue(originalBlockLimit);
                    ((ValueEntry<Integer>)rows.get(1)).setValue(originalVertexLimit);
                    ((ValueEntry<Integer>)rows.getLast()).setValue(originalBoreLimit);
                }
                case 39 -> click("保存修改");
                case 40 -> click("确认");
                case 41 -> {
                    require(FireControlSettings.armorMaxEditBlocks() == originalBlockLimit
                            && FireControlSettings.armorMaxEditVertices() == originalVertexLimit
                            && FireControlSettings.armorMaxHolesPerBlock() == originalBoreLimit, "Original limits did not restore");
                    mc.setScreen(serverRoot);
                }
                case 42 -> {
                    clickGroup("武器破坏方块");
                    weaponSettings = mc.screen;
                }
                case 43 -> {
                    originalBlockDamage = FireControlSettings.weaponBlockDamageEnabled();
                    snapshot("15-weapon-block-damage");
                    weaponBlockDamageRow(mc.screen).setValue(false);
                    if (originalBlockDamage) {
                        mc.screen.setFocused(entries((SubMenuConfigScreen) mc.screen));
                        mc.screen.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_BACKSPACE, 0, 0);
                        require(hasButton(mc.screen, "取消"), "Category backstep did not prompt for the pending change");
                        click("取消");
                    }
                }
                case 44 -> { if (originalBlockDamage) click("保存修改"); }
                case 45 -> { if (originalBlockDamage) click("确认"); }
                case 46 -> {
                    verifyWeaponBlockDamage(mc, false);
                    var server = mc.getSingleplayerServer();
                    server.submit(() -> {
                        var level = server.overworld();
                        var player = server.getPlayerList().getPlayers().getFirst();
                        protectedRocket = player.blockPosition().offset(-6, 25, 0);
                        level.setBlockAndUpdate(protectedRocket, Blocks.WHITE_WOOL.defaultBlockState());
                        MianbaoDeferredDetonation.detonateVirtualRocket(level, UUID.randomUUID(),
                                Vec3.atCenterOf(protectedRocket), MianbaoDeferredDetonation.PROFILE_ROCKET);
                        if (net.neoforged.fml.ModList.get().isLoaded("createbigcannons")) {
                            protectedImpact = player.blockPosition().offset(6, 25, 0);
                            fireCannonAt(level, protectedImpact);
                        }
                    }).join();
                    mc.setScreen(null);
                }
                case 47 -> {
                    verifyProtectedImpacts(mc, false);
                    mc.setScreen(weaponSettings);
                    weaponBlockDamageRow(mc.screen).setValue(true);
                }
                case 48 -> click("保存修改");
                case 49 -> click("确认");
                case 50 -> {
                    verifyWeaponBlockDamage(mc, true);
                    var server = mc.getSingleplayerServer();
                    server.submit(() -> {
                        if (protectedImpact != null) fireCannonAt(server.overworld(), protectedImpact);
                        if (net.neoforged.fml.ModList.get().isLoaded("mianbaos_modernwarfare")) {
                            for (boolean enabled : new boolean[]{false, true}) {
                                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                                        "mianbao ExplosionBlockChange " + enabled);
                                require(FireControlSettings.weaponBlockDamageEnabled() == enabled,
                                        "Native Mianbao command did not update the Fire Control config");
                            }
                        }
                    }).join();
                    mc.setScreen(null);
                }
                case 51 -> {
                    verifyProtectedImpacts(mc, true);
                    if (originalBlockDamage) {
                        finish(null);
                    } else {
                        mc.setScreen(weaponSettings);
                        weaponBlockDamageRow(mc.screen).setValue(false);
                    }
                }
                case 52 -> click("保存修改");
                case 53 -> click("确认");
                case 54 -> {
                    require(!FireControlSettings.weaponBlockDamageEnabled(), "Original block damage setting did not restore");
                    finish(null);
                }
                default -> throw new AssertionError("Unexpected stage");
            }
        } catch (Throwable failure) {
            finish(failure);
        }
    }

    private static void checkTitleMenu(Minecraft mc) throws Exception {
        switch (titleStage++) {
            case 0 -> {
                mc.options.pauseOnLostFocus = false;
                mc.options.guiScale().set(2);
                mc.resizeDisplay();
                Files.createDirectories(Path.of("config-ui-qa"));
                titleParent = mc.screen;
            }
            case 1 -> {
                snapshot("00-title-button");
                var button = mc.screen.children().stream().filter(FireControlConfigButton.class::isInstance)
                        .map(FireControlConfigButton.class::cast).findFirst()
                        .orElseThrow(() -> new AssertionError("Title-screen config button missing"));
                require(mc.level == null && button.getWidth() == 20 && button.getHeight() == 20,
                        "Title entry must render without a world and remain square");
                button.onPress();
                titleRoot = mc.screen;
            }
            case 2 -> {
                require(mc.screen instanceof FireControlConfigMenu && mc.level == null,
                        "Title entry did not open the configuration root offline");
                snapshot("00a-title-config-root");
                click("服务端配置");
            }
            case 3 -> clickGroup("导弹参数与雷达");
            case 4 -> clickGroup("雷达");
            case 5 -> {
                require(FireControlSettings.serverValuesSynced() && FireControlSettings.canEditServer(),
                        "Offline gameplay settings must be editable from the title screen");
                snapshot("00b-title-offline-settings");
                mc.setScreen(titleRoot);
                titleRoot.onClose();
            }
            case 6 -> {
                require(mc.screen == titleParent, "Closing the title config must return to the original title screen");
                snapshot("00c-returned-to-title");
                launched = true;
                mc.createWorldOpenFlows().createFreshLevel("ConfigMenu-" + System.currentTimeMillis(),
                        new LevelSettings("Configuration UI QA", GameType.CREATIVE, false,
                                Difficulty.PEACEFUL, true, new GameRules(), WorldDataConfiguration.DEFAULT),
                        new WorldOptions(1234, false, false), WorldPresets::createNormalWorldDimensions, mc.screen);
            }
            default -> throw new AssertionError("Unexpected title-menu stage");
        }
    }

    private static boolean hasButton(Screen screen, String name) {
        return screen.children().stream().anyMatch(child -> child instanceof AbstractWidget widget
                && widget.getMessage().getString().equals(name));
    }

    private static void click(String name) {
        var widget = Minecraft.getInstance().screen.children().stream()
                .filter(child -> child instanceof AbstractWidget control && control.getMessage().getString().equals(name))
                .map(AbstractWidget.class::cast).findFirst().orElseThrow(() -> new AssertionError("Missing button " + name));
        require(widget.mouseClicked(widget.getX() + widget.getWidth() / 2., widget.getY() + widget.getHeight() / 2., 0),
                "Button did not accept click: " + name);
    }

    private static ConfigScreenList entries(SubMenuConfigScreen screen) throws Exception {
        var field = SubMenuConfigScreen.class.getDeclaredField("list");
        field.setAccessible(true);
        return (ConfigScreenList) field.get(screen);
    }

    private static void clickGroup(String name) throws Exception {
        var entry = entries((SubMenuConfigScreen) Minecraft.getInstance().screen).children().stream()
                .filter(SubMenuEntry.class::isInstance)
                .filter(row -> row.getNarration().getString().equals(name))
                .findFirst().orElseThrow(() -> new AssertionError("Missing translated group " + name));
        clickEntry(entry);
    }

    private static void clickEntry(ConfigScreenList.Entry entry) {
        var widget = entry.getGuiListeners().stream().filter(AbstractWidget.class::isInstance)
                .map(AbstractWidget.class::cast).findFirst().orElseThrow();
        require(widget.mouseClicked(widget.getX() + 2, widget.getY() + 2, 0), "Submenu click did not open");
    }

    @SuppressWarnings("unchecked")
    private static ValueEntry<Boolean> weaponBlockDamageRow(Screen screen) throws Exception {
        var rows = entries((SubMenuConfigScreen) screen).children();
        require(rows.size() == 1 && rows.getFirst() instanceof ValueEntry<?> entry
                && entry.getLabelTooltip().getFirst().getString().equals("武器破坏方块"), "Weapon setting row is missing");
        return (ValueEntry<Boolean>) rows.getFirst();
    }

    private static void fireCannonAt(ServerLevel level, BlockPos pos) {
        level.setBlockAndUpdate(pos, Blocks.WHITE_WOOL.defaultBlockState());
        var shot = CBCEntityTypes.SHOT.create(level);
        shot.setPos(Vec3.atCenterOf(pos).subtract(3, 0, 0));
        shot.setNoGravity(true);
        shot.setProjectileMass(20.0F);
        shot.setDeltaMovement(4.0, 0.0, 0.0);
        require(ManagedCannonDamage.runLaunch(() -> level.addFreshEntity(shot)), "Could not spawn the managed CBC round");
    }

    private static void verifyProtectedImpacts(Minecraft mc, boolean enabled) {
        var server = mc.getSingleplayerServer();
        server.submit(() -> {
            var level = server.overworld();
            require(level.getBlockState(protectedRocket).is(Blocks.WHITE_WOOL),
                    "A rocket fired with block damage off destroyed terrain");
            if (protectedImpact != null) {
                require(level.isEmptyBlock(protectedImpact) == enabled, "The managed CBC round ignored the setting");
            }
        }).join();
    }

    private static void verifyWeaponBlockDamage(Minecraft mc, boolean enabled) throws Exception {
        require(FireControlSettings.weaponBlockDamageEnabled() == enabled, "Block damage setting did not apply");
        require(Files.readString(FMLPaths.CONFIGDIR.get().resolve(FireControlSettings.SERVER_FILE))
                .contains("blockDamage = " + enabled), "Block damage setting was not saved");
        var server = mc.getSingleplayerServer();
        server.submit(() -> {
            var level = server.overworld();
            var pos = server.getPlayerList().getPlayers().getFirst().blockPosition().above(25);
            level.setBlockAndUpdate(pos, Blocks.WHITE_WOOL.defaultBlockState());
            try {
                var detonation = Class.forName("com.hooya.stabilizedturret.content.controller.MianbaoMissileDetonation")
                        .getDeclaredMethod("explode", ServerLevel.class, Vec3.class, float.class);
                detonation.setAccessible(true);
                detonation.invoke(null, level, Vec3.atCenterOf(pos), 4.0F);
                require(level.isEmptyBlock(pos) == enabled, "Fire Control explosion ignored the setting");
                if (net.neoforged.fml.ModList.get().isLoaded("mianbaos_modernwarfare")) {
                    var api = Class.forName("net.mcreator.myfirstmod.api.WeaponBlockDamageApi");
                    var getter = api.getMethod("isEnabled", LevelAccessor.class);
                    require((boolean) getter.invoke(null, level) == enabled, "Mianbao block damage setting did not sync");
                    level.setBlockAndUpdate(pos, Blocks.WHITE_WOOL.defaultBlockState());
                    api.getMethod("destroyBlock", LevelAccessor.class, BlockPos.class, boolean.class)
                            .invoke(null, level, pos, false);
                    require(level.isEmptyBlock(pos) == enabled, "Native Mianbao block damage ignored the setting");
                    level.setBlockAndUpdate(pos, Blocks.WHITE_WOOL.defaultBlockState());
                    var drill = EntityType.ARMOR_STAND.create(level);
                    var drillStart = Vec3.atCenterOf(pos).subtract(1, 0, 0);
                    drill.setPos(drillStart);
                    drill.setDeltaMovement(2, 0, 0);
                    drill.tickCount = 21;
                    drill.getPersistentData().putDouble("深度", 1);
                    var procedure = Class.forName("net.mcreator.myfirstmod.procedures.EarthpenetratorbombtrailProcedure");
                    procedure.getMethod("execute", LevelAccessor.class, double.class, double.class, double.class, Entity.class)
                            .invoke(null, level, drillStart.x, drillStart.y, drillStart.z, drill);
                    require(level.isEmptyBlock(pos) == enabled, "The Mianbao drill ignored the setting");
                }
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException(error);
            } finally {
                level.removeBlock(pos, false);
            }
        }).join();
    }

    private static void snapshot(String name) throws Exception {
        var mc = Minecraft.getInstance();
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(Path.of("config-ui-qa", name + ".png"));
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void finish(Throwable failure) {
        finished = true;
        if (failure != null) failure.printStackTrace();
        try {
            Files.writeString(Path.of("config-ui-client-result.txt"), failure == null
                    ? "PASS: title and pause square icons, offline title configuration and return, Chinese navigation, "
                    + "individual missile fields, global config save/restore, Chinese prompts and Escape/back/save/discard/cancel, "
                    + "equivalent armor, translated server pages, persisted armor limits, group truncation, server vertex rejection and weapon block damage"
                    : "FAIL: " + failure);
        } catch (Exception io) { io.printStackTrace(); }
        Minecraft.getInstance().stop();
    }
}

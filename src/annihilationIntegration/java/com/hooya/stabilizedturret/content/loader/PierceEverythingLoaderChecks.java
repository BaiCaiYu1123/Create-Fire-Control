package com.hooya.stabilizedturret.content.loader;

import com.hooya.stabilizedturret.content.controller.BindingRef;
import com.hooya.stabilizedturret.content.controller.RemoteControllerCompat.Type;
import com.hooya.stabilizedturret.content.remote.KeyboardControllerInputs;
import com.hooya.stabilizedturret.network.AzLoaderAnimationPayload;
import com.hooya.stabilizedturret.network.MzLoaderAnimationPayload;
import com.hooya.stabilizedturret.network.Type10LoaderAnimationPayload;
import com.hooya.stabilizedturret.network.MzSettingsPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.network.RegistryFriendlyByteBuf;
import java.util.Set;
import java.util.List;
import net.minecraft.world.item.crafting.CraftingInput;
import riftyboi.cbcmodernwarfare.crafting.munition_assembly.MediumMunitionFuzingRecipe;
import riftyboi.cbcmodernwarfare.munitions.ItemStackDataUtil;
import riftyboi.cbcmodernwarfare.munitions.medium_cannon.FuzedMediumItemMunition;
import com.hooya.stabilizedturret.registry.ModBlocks;
import com.hooya.stabilizedturret.registry.ModCbcContent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import rbasamoyai.createbigcannons.cannon_control.cannon_mount.CannonMountBlockEntity;
import rbasamoyai.createbigcannons.cannon_control.contraption.AbstractMountedCannonContraption;
import rbasamoyai.createbigcannons.cannon_control.contraption.PitchOrientedContraptionEntity;
import riftyboi.cbcmodernwarfare.cannon_control.contraption.MountedMediumcannonContraption;
import riftyboi.cbcmodernwarfare.cannons.medium_cannon.breech.MediumcannonBreechBlockEntity;
import riftyboi.cbcmodernwarfare.index.CBCModernWarfareMediumcannonMaterials;

/** Mixed ammunition must survive reload and reach the real CBC chamber in rack order. */
public final class PierceEverythingLoaderChecks {
    public static void check(ServerLevel level) throws Exception {
        for (int kind = 0; kind < 3; kind++) check(level, kind);
        checkSelection(level);
        checkAdditionalLoaders(level);
    }

    private static void check(ServerLevel level, int kind) throws Exception {
        BlockPos pos = new BlockPos(12 + kind * 32, 205, -32);
        Block block = switch (kind) {
            case 0 -> ModBlocks.MZ_LOADER.get();
            case 1 -> ModBlocks.AZ_LOADER.get();
            default -> ModBlocks.TYPE_10_LOADER.get();
        };
        Block breechBlock = switch (kind) {
            case 0 -> ModCbcContent.MZ_CANNON_BREECH.get();
            case 1 -> ModCbcContent.AZ_CANNON_BREECH.get();
            default -> ModCbcContent.TYPE_10_CANNON_BREECH.get();
        };
        int duration = kind == 0 ? MzLoaderBlockEntity.ANIM_TICKS : kind == 1
                ? AzLoaderBlockEntity.ANIM_TICKS : Type10LoaderBlockEntity.ANIM_TICKS;
        int insertion = kind == 0 ? MzLoaderBlockEntity.INSERT_TICKS : kind == 1
                ? AzLoaderBlockEntity.INSERT_TICKS : Type10LoaderBlockEntity.INSERT_TICKS;
        level.setBlockAndUpdate(pos, block.defaultBlockState());
        CannonAutoLoader loader = (CannonAutoLoader) level.getBlockEntity(pos);
        ItemStack piercing = ModCbcContent.ANNIHILATION_MEDIUM_CANNON_CARTRIDGE.get().getDefaultInstance();
        ItemStack standard = ModCbcContent.APFSDS_MEDIUM_CANNON_CARTRIDGE.get().getDefaultInstance();
        require(!insert(loader, new ItemStack(Items.DIAMOND)), "non-ammunition accepted");
        require(insert(loader, piercing) && insert(loader, standard) && insert(loader, standard), "mixed rack rejected");
        require(loader.getSlotCount() == 3, "wrong visible slot count");
        // Old saves have no type mask and must retain their original APFSDS rounds.
        var legacyTag = ((BlockEntity) loader).saveWithFullMetadata(level.registryAccess());
        legacyTag.remove("AnnihilationSlots");
        legacyTag.remove("MzContents");
        var legacy = (CannonAutoLoader) BlockEntity.loadStatic(pos, block.defaultBlockState(), legacyTag, level.registryAccess());
        require(legacy != null && legacy.getNextCartridge().is(standard.getItem()), "legacy ammo migration failed");
        Fixture cannon = cannon(level, pos.west(8), breechBlock);
        loader.bindCannonMount(BindingRef.capture(level, cannon.pos));
        for (int cycle = 0; cycle < 3; cycle++) {
            int index = cycle;
            ItemStack expected = index == 0 ? piercing : standard;
            require(loader.getNextCartridge().is(expected.getItem()), "mixed rack order changed");
            require(loader.startAutomaticCycle(cannon.entity.getUUID()), "cycle failed to start");
            for (int t = 1; t <= duration; t++) {
                level.getServer().getWorldData().overworldData().setGameTime(level.getGameTime() + 1);
                cannon.breech.tickFromContraption(level, cannon.entity, BlockPos.ZERO);
                tick(level, pos, loader);
                if (cycle == 0 && (t == 10 || t == insertion + 1)) loader = reload(level, pos, loader);
                if (t >= insertion) require(cannon.breech.getInputBuffer().is(expected.getItem()),
                        "wrong cartridge inserted, kind=" + kind + ", cycle=" + cycle + ", tick=" + t);
            }
            require(loader.getSlotCount() == 2 - cycle, "round was not consumed exactly once");
            require(!loader.isBusy() && !cannon.breech.isOpen(), "cycle did not finish normally");
            // Keep the chamber occupied until the next cycle is explicitly started.
            cannon.breech.clearInputBuffer();
        }
        require(insert(loader, standard), "empty rack did not unlock");
        require(loader.getNextCartridge().is(standard.getItem()), "used piercing type leaked into refilled slot");
        level.removeBlock(pos, false);
    }

    private static void checkSelection(ServerLevel level) throws Exception {
        BlockPos pos = new BlockPos(12, 205, -64);
        BlockPos hub = pos.east(3);
        level.removeBlock(pos, false);
        level.setBlockAndUpdate(pos, ModBlocks.MZ_LOADER.get().defaultBlockState());
        level.setBlockAndUpdate(hub, ModBlocks.WIRELESS_SIGNAL_PROCESSOR.get().defaultBlockState());
        MzLoaderBlockEntity mz = (MzLoaderBlockEntity) level.getBlockEntity(pos);
        var fixture = cannon(level, pos.west(8), ModCbcContent.MZ_CANNON_BREECH.get());
        mz.bindCannonMount(BindingRef.capture(level, fixture.pos));
        mz.selection().bindTerminal(Type.WIRELESS,
                BindingRef.capture(level, hub));
        require(mz.selection().shortcuts().isEmpty(), "unstocked shortcuts");
        mz.selection().setShortcuts(List.of(new MzShortcut(MzAmmo.AP, "key_49", "")));
        require(mz.selection().shortcuts().isEmpty(), "client added undiscovered type");
        BlockPos advanced = pos.east(2);
        var advancedBlock = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("drivebywire:tweaked_controller_hub"));
        if (advancedBlock.isPresent()) {
            level.setBlockAndUpdate(advanced, advancedBlock.get().defaultBlockState());
            mz.selection().bindTerminal(Type.ADVANCED, BindingRef.capture(level, advanced));
        }
        var recipe = new MediumMunitionFuzingRecipe(ResourceLocation.parse("create_fire_control:test_fuze"));
        var fuze = rbasamoyai.createbigcannons.index.CBCItems.TIMED_FUZE.asStack();
        fuze.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("MZ persistence check"));
        int fuzed = 0;
        for (var ammo : MzAmmo.TYPES) {
            var round = BuiltInRegistries.ITEM.get(ammo.round).getDefaultInstance();
            require(!round.isEmpty() && !mz.insertRound(round), "missing or accepted bare round " + ammo);
            var input = ammo.stack();
            if (round.getItem() instanceof FuzedMediumItemMunition) {
                ItemStack target = round;
                if (++fuzed % 2 == 0) {
                    target = input;
                    ItemStackDataUtil.setProjectile(target, round);
                }
                var grid = CraftingInput.of(2, 1, List.of(target, fuze));
                require(recipe.matches(grid, level), "MW recipe rejected " + ammo);
                input = recipe.assemble(grid, level.registryAccess());
                require(!input.isEmpty(), "empty fuzed item " + ammo);
            }
            require(mz.insertRound(input), "missing cartridge " + ammo);
            require(mz.selection().shortcuts().size() == ammo.ordinal() + 1, "discovery " + ammo);
        }
        require(fuzed == 6, "incorrect fuzable count " + fuzed);

        require(mz.insertRound(MzAmmo.AP.stack()) && mz.insertRound(MzAmmo.HE.stack())
                && mz.insertRound(MzAmmo.HE.stack()), "extra rounds");
        require(mz.selection().shortcuts().size() == MzAmmo.TYPES.size(), "duplicated type");
        var settings = new java.util.ArrayList<>(mz.selection().shortcuts());
        settings.set(1, new MzShortcut(MzAmmo.AP, "key_50", "buttonA"));
        mz.selection().setShortcuts(settings);
        mz = (MzLoaderBlockEntity) reload(level, pos, mz);
        require(mz.selection().shortcuts().equals(settings), "shortcuts lost on reload");
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
        try {
            var packet = new MzSettingsPayload(pos, true, true, false, settings);
            MzSettingsPayload.CODEC.encode(buf, packet);
            require(packet.equals(MzSettingsPayload.CODEC.decode(buf)), "settings codec");
            byte[] visuals = new byte[24];
            visuals[5] = -1;
            visuals[23] = 6;
            var start = new MzLoaderAnimationPayload(pos, null, 9876L, visuals, 17, 23, false);
            MzLoaderAnimationPayload.STREAM_CODEC.encode(buf, start);
            var decoded = MzLoaderAnimationPayload.STREAM_CODEC.decode(buf);
            require(decoded.target() == 23 && decoded.wheelIndex() == 17
                    && java.util.Arrays.equals(decoded.visuals(), visuals) && !buf.isReadable(), "animation codec");
            var azStart = new AzLoaderAnimationPayload(pos, null, 9876L, visuals, 32, 17, 23, true);
            AzLoaderAnimationPayload.STREAM_CODEC.encode(buf, azStart);
            var az = AzLoaderAnimationPayload.STREAM_CODEC.decode(buf);
            require(az.target() == 23 && az.wheelIndex() == 17 && az.consumePending() && az.casingSlots() == 32
                    && java.util.Arrays.equals(az.visuals(), visuals) && !buf.isReadable(), "AZ animation codec");
            var bustleTypes = java.util.Arrays.copyOf(visuals, 13);
            bustleTypes[12] = 4;
            var bustleStart = new Type10LoaderAnimationPayload(pos, null, 9876L, bustleTypes, 13);
            Type10LoaderAnimationPayload.STREAM_CODEC.encode(buf, bustleStart);
            var bustle = Type10LoaderAnimationPayload.STREAM_CODEC.decode(buf);
            require(bustle.cycleSlot() == 13 && java.util.Arrays.equals(bustle.visuals(), bustleTypes)
                    && !buf.isReadable(), "bustle animation codec");
        } finally { buf.release(); }
        var channels = KeyboardControllerInputs.channels(level, hub);
        require(channels.contains("key_48") && channels.contains("key_50"), "processor lost bindings");
        MzLoaderAutomation.keyboardInput(level, hub, Set.of(), Set.of("key_48"));
        int[] order = {9, 11, 1, 5, 12, 13, 10, 8, 7, 6, 4, 3, 2, 0};
        for (int cycle = 0; cycle < order.length; cycle++) {
            int slot = order[cycle];
            MzAmmo ammo = mz.ammoAt(slot);
            if (cycle > 0) {
                fixture.breech.setInputBuffer(BuiltInRegistries.ITEM.get(ResourceLocation.parse(
                        "cbcmodernwarfare:empty_mediumcannon_cartridge")).getDefaultInstance());
            }
            tick(level, pos, mz);
            require(mz.activeSlot() == slot, "target " + mz.activeSlot() + " expected " + slot);
            if (cycle == 0) {
                if (advancedBlock.isPresent()) {
                    require(mz.selection().connected(Type.ADVANCED) && mz.selection().connected(Type.WIRELESS), "dual binding");
                    var store = Class.forName("edn.stratodonut.drivebywire.compat.ControllerSignalStore");
                    var world = net.minecraft.world.level.Level.class;
                    store.getMethod("setSignal", world, BlockPos.class, String.class, int.class)
                            .invoke(null, level, advanced, "buttonA", 15);
                    tick(level, pos, mz);
                    store.getMethod("clear", world, BlockPos.class).invoke(null, level, advanced);
                    System.out.println("MZ: tested simultaneous advanced and keyboard terminals");
                } else MzLoaderAutomation.keyboardInput(level, hub, Set.of(), Set.of("key_50"));
                mz = (MzLoaderBlockEntity) reload(level, pos, mz);
                require(mz.activeSlot() == 9, "new selection interrupted active slot");
            }
            for (int t = 1; t <= MzLoaderBlockEntity.ANIM_TICKS; t++) {
                level.getServer().getWorldData().overworldData().setGameTime(level.getGameTime() + 1);
                fixture.breech.tickFromContraption(level, fixture.entity, BlockPos.ZERO);
                tick(level, pos, mz);
                if (t == MzLoaderBlockEntity.INSERT_TICKS) {
                    var stack = fixture.breech.getInputBuffer();
                    require(MzAmmo.of(stack) == ammo, "wrong item " + ammo);
                    var projectile = riftyboi.cbcmodernwarfare.munitions.medium_cannon.MediumcannonCartridgeItem
                            .getProjectileStack(stack);
                    require(projectile.is(BuiltInRegistries.ITEM.get(ammo.round)), "wrong round " + ammo);
                    var actualFuze = ItemStackDataUtil.getFuze(projectile);
                    if (slot < MzAmmo.TYPES.size() && projectile.getItem() instanceof FuzedMediumItemMunition)
                        require(ItemStack.isSameItemSameComponents(fuze, actualFuze), "lost fuze " + ammo);
                    else require(actualFuze.isEmpty(), "fuze leaked to another slot " + slot);
                    mz = (MzLoaderBlockEntity) reload(level, pos, mz);
                }
            }
            require(mz.ammoAt(slot) == null && mz.getSlotCount() == order.length - cycle - 1, "wrong consumption");
        }
        mz = (MzLoaderBlockEntity) reload(level, pos, mz);
        require(mz.selection().shortcuts().equals(settings), "spent history lost");
        require(mz.insertRound(MzAmmo.AP.stack()), "unable to refill");
        mz.selection().initializeAmmoList();
        require(mz.selection().shortcuts().equals(List.of(settings.get(1))) && mz.count(MzAmmo.AP) == 1, "stocked reset");
        mz.consumeRound();
        mz.selection().initializeAmmoList();
        mz = (MzLoaderBlockEntity) reload(level, pos, mz);
        require(mz.selection().shortcuts().isEmpty(), "empty reset not persisted");
        System.out.println("MZ: verified six fuzed MW types, per-slot components, discovery, history and reset");
        level.removeBlock(pos, false);
        level.removeBlock(hub, false);
        level.removeBlock(advanced, false);
    }

    private static void checkAdditionalLoaders(ServerLevel level) throws Exception {
        var advancedBlock = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("drivebywire:tweaked_controller_hub"));
        for (int kind = 0; kind < 4; kind++) {
            BlockPos pos = new BlockPos(12 + kind * 32, 205, -96);
            BlockPos hub = pos.east(3);
            level.removeBlock(pos, false);
            Block block = switch (kind) {
                case 0 -> ModBlocks.MZ_LOADER.get();
                case 1 -> ModBlocks.AZ_LOADER.get();
                case 3 -> ModBlocks.MZ_LOADER_NEW.get();
                default -> ModBlocks.TYPE_10_LOADER.get();
            };
            Block breechBlock = switch (kind) {
                case 0, 3 -> ModCbcContent.MZ_CANNON_BREECH.get();
                case 1 -> ModCbcContent.AZ_CANNON_BREECH.get();
                default -> ModCbcContent.TYPE_10_CANNON_BREECH.get();
            };
            int ticks = switch (kind) {
                case 0, 3 -> MzLoaderBlockEntity.ANIM_TICKS;
                case 1 -> AzLoaderBlockEntity.ANIM_TICKS;
                default -> Type10LoaderBlockEntity.ANIM_TICKS;
            };
            level.setBlockAndUpdate(pos, block.defaultBlockState());
            level.setBlockAndUpdate(hub, ModBlocks.WIRELESS_SIGNAL_PROCESSOR.get().defaultBlockState());
            var entity = level.getBlockEntity(pos);
            require(((EntityBlock) block).getTicker(level, entity.getBlockState(), entity.getType()) != null,
                    "No server ticker for " + block);
            CannonAutoLoader loader = (CannonAutoLoader) entity;
            var fixture = cannon(level, pos.west(8), breechBlock);
            loader.bindCannonMount(BindingRef.capture(level, fixture.pos));
            loader.selection().bindTerminal(Type.WIRELESS, BindingRef.capture(level, hub));
            BlockPos advanced = pos.east(2);
            if (advancedBlock.isPresent()) {
                level.setBlockAndUpdate(advanced, advancedBlock.get().defaultBlockState());
                loader.selection().bindTerminal(Type.ADVANCED, BindingRef.capture(level, advanced));
                require(loader.selection().connected(Type.WIRELESS) && loader.selection().connected(Type.ADVANCED),
                        "Loader cannot keep both terminal bindings");
            }
            require(loader.selection().shortcuts().isEmpty(), "New loader advertised unstocked rounds");
            var he = MzAmmo.HE.stack();
            var round = BuiltInRegistries.ITEM.get(MzAmmo.HE.round).getDefaultInstance();
            var fuze = rbasamoyai.createbigcannons.index.CBCItems.TIMED_FUZE.asStack();
            ItemStackDataUtil.setFuze(round, fuze);
            ItemStackDataUtil.setProjectile(he, round);
            require(insert(loader, MzAmmo.AP.stack()) && insert(loader, he)
                    && insert(loader, MzAmmo.AP.stack()) && insert(loader, MzAmmo.SMOKE.stack()),
                    "Mixed insertion failed for " + kind);
            require(loader.selection().shortcuts().size() == 3, "Mixed type shortcuts");
            MzLoaderAutomation.keyboardInput(level, hub, Set.of(), Set.of("key_50"));
            tick(level, pos, loader);
            require(MzAmmo.of(loader.getNextCartridge()) == MzAmmo.HE, "Selection did not reach " + kind);
            require(!insert(loader, MzAmmo.SMOKE.stack()), "Topped up during cycle");
            if (advancedBlock.isPresent()) {
                loader.selection().setShortcuts(List.of(new MzShortcut(MzAmmo.AP, "key_49", ""),
                        new MzShortcut(MzAmmo.HE, "key_50", ""), new MzShortcut(MzAmmo.SMOKE, "key_51", "buttonA")));
                var store = Class.forName("edn.stratodonut.drivebywire.compat.ControllerSignalStore");
                var world = net.minecraft.world.level.Level.class;
                store.getMethod("setSignal", world, BlockPos.class, String.class, int.class)
                        .invoke(null, level, advanced, "buttonA", 15);
                tick(level, pos, loader);
                store.getMethod("clear", world, BlockPos.class).invoke(null, level, advanced);
            } else {
                MzLoaderAutomation.keyboardInput(level, hub, Set.of(), Set.of("key_51"));
            }
            loader = reload(level, pos, loader);
            require(MzAmmo.of(loader.getNextCartridge()) == MzAmmo.HE, "Next input changed reserved type");
            for (int t = 1; t <= ticks; t++) {
                level.getServer().getWorldData().overworldData().setGameTime(level.getGameTime() + 1);
                fixture.breech.tickFromContraption(level, fixture.entity, BlockPos.ZERO);
                tick(level, pos, loader);
            }
            require(!loader.isBusy() && loader.getSlotCount() == 3, "Cycle did not return to idle");
            require(ItemStack.isSameItemSameComponents(he, fixture.breech.getInputBuffer()), "Chamber lost fuze");
            if (kind == 3) {
                loader = reload(level, pos, loader);
                require(((MzLoaderBlockEntity) loader).getSpentCaseSlots() == (1 << 1),
                        "Only the consumed casing should stay in its final position after reload");
            }
            require(insert(loader, MzAmmo.HEAP.stack()), "Partial rack refused to top up " + kind);
            loader = reload(level, pos, loader);
            if (loader instanceof MzLoaderBlockEntity mz) {
                require(mz.getSpentCaseSlots() == 0, "Refilled casing held its unloaded pose");
            }
            require(loader.count(MzAmmo.AP) == 2 && loader.count(MzAmmo.HE) == 0
                    && loader.count(MzAmmo.SMOKE) == 1 && loader.count(MzAmmo.HEAP) == 1, "Incorrect saved ammo after refill");
            require(loader.selection().shortcuts().size() == 4, "Spent type history was lost");
            loader.selection().initializeAmmoList();
            require(loader.selection().shortcuts().stream().noneMatch(row -> row.ammo() == MzAmmo.HE),
                    "Initialize kept a spent type");
            fixture.breech.setInputBuffer(BuiltInRegistries.ITEM.get(ResourceLocation.parse(
                    "cbcmodernwarfare:empty_mediumcannon_cartridge")).getDefaultInstance());
            tick(level, pos, loader);
            require(loader.isBusy() && MzAmmo.of(loader.getNextCartridge()) == MzAmmo.SMOKE,
                    "Modern Warfare spent case blocked the queued selection");

            // A saved cycle can outlive its animation while its contraption is unavailable.
            // The reserved round must survive a player topping off another slot.
            level.removeBlock(pos, false);
            level.setBlockAndUpdate(pos, block.defaultBlockState());
            loader = (CannonAutoLoader) level.getBlockEntity(pos);
            require(insert(loader, MzAmmo.AP.stack()), "Reserve fixture failed to fill");
            require(loader.startAutomaticCycle(java.util.UUID.randomUUID()), "Reserve fixture failed to start");
            for (int t = 0; t <= ticks; t++) {
                level.getServer().getWorldData().overworldData().setGameTime(level.getGameTime() + 1);
                tick(level, pos, loader);
            }
            require(insert(loader, MzAmmo.SMOKE.stack()), "Unavailable cannon locked an inactive loader");
            require(loader.getSlotCount() == 2 && MzAmmo.of(loader.getNextCartridge()) == MzAmmo.AP,
                    "Refilling lost or changed the reserved round");
            level.removeBlock(pos, false);
            level.removeBlock(hub, false);
            if (advancedBlock.isPresent()) level.removeBlock(advanced, false);
        }
        System.out.println("All loaders: mixed ammo, fuze, pinned slot, idle refill, history and spent-case bridge");
    }

    private static boolean insert(CannonAutoLoader loader, ItemStack cartridge) {
        if (loader instanceof MzLoaderBlockEntity mz) return mz.insertRound(cartridge);
        if (loader instanceof AzLoaderBlockEntity az) return az.insertRound(cartridge);
        return ((Type10LoaderBlockEntity) loader).insertRound(cartridge);
    }

    private static void tick(ServerLevel level, BlockPos pos, CannonAutoLoader loader) {
        if (loader instanceof MzLoaderBlockEntity mz) MzLoaderBlockEntity.serverTick(level, pos, mz.getBlockState(), mz);
        else if (loader instanceof AzLoaderBlockEntity az) AzLoaderBlockEntity.serverTick(level, pos, az.getBlockState(), az);
        else {
            var type10 = (Type10LoaderBlockEntity) loader;
            Type10LoaderBlockEntity.serverTick(level, pos, type10.getBlockState(), type10);
        }
    }

    private static CannonAutoLoader reload(ServerLevel level, BlockPos pos, CannonAutoLoader loader) {
        var old = (BlockEntity) loader;
        var restored = BlockEntity.loadStatic(pos, old.getBlockState(),
                old.saveWithFullMetadata(level.registryAccess()), level.registryAccess());
        require(restored instanceof CannonAutoLoader, "typed loader failed to restore");
        old.setRemoved();
        level.setBlockEntity(restored);
        return (CannonAutoLoader) restored;
    }

    private static Fixture cannon(ServerLevel level, BlockPos pos, Block breechBlock) throws Exception {
        var mountBlock = BuiltInRegistries.BLOCK.get(ResourceLocation.parse("createbigcannons:cannon_mount"));
        level.setBlockAndUpdate(pos, mountBlock.defaultBlockState());
        var mount = (CannonMountBlockEntity) level.getBlockEntity(pos);
        var contraption = new MountedMediumcannonContraption();
        field(AbstractMountedCannonContraption.class, contraption, "initialOrientation", Direction.SOUTH);
        field(AbstractMountedCannonContraption.class, contraption, "startPos", BlockPos.ZERO);
        field(MountedMediumcannonContraption.class, contraption, "cannonMaterial", CBCModernWarfareMediumcannonMaterials.NETHERSTEEL);
        MediumcannonBreechBlockEntity breech = null;
        for (int z = 0; z <= 3; z++) {
            BlockPos local = new BlockPos(0, 0, z);
            Block part = z == 0 ? breechBlock : BuiltInRegistries.BLOCK.get(ResourceLocation.parse("cbcmodernwarfare:nethersteel_mediumcannon_barrel"));
            var state = part.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.SOUTH);
            var be = ((EntityBlock) part).newBlockEntity(local, state);
            be.setLevel(level);
            contraption.getBlocks().put(local, new StructureBlockInfo(local, state, null));
            contraption.presentBlockEntities.put(local, be);
            if (z == 0) breech = (MediumcannonBreechBlockEntity) be;
        }
        contraption.bounds = new AABB(0, 0, 0, 1, 1, 4);
        var entity = PitchOrientedContraptionEntity.create(level, contraption, Direction.SOUTH, mount);
        entity.moveTo(Vec3.atCenterOf(pos).add(0, 1, 0));
        mount.attach(entity);
        return new Fixture(pos, entity, breech);
    }

    private static void field(Class<?> owner, Object target, String name, Object value) throws Exception {
        var field = owner.getDeclaredField(name); field.setAccessible(true); field.set(target, value);
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private record Fixture(BlockPos pos, PitchOrientedContraptionEntity entity, MediumcannonBreechBlockEntity breech) {}
}

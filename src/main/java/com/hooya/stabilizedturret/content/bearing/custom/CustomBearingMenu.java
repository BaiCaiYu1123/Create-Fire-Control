package com.hooya.stabilizedturret.content.bearing.custom;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.mojang.logging.LogUtils;
import com.simibubi.create.content.contraptions.AssemblyException;
import dev.ryanhcode.sable.Sable;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.UUID;

public final class CustomBearingMenu extends AbstractContainerMenu {
    public enum Action { APPLY, ASSEMBLE, DISASSEMBLE, CLEAR_MISSING_ASSEMBLY }

    public static final String TEXT = "screen.create_fire_control.custom_bearing.";
    private static final int SAVED = 1;
    private static final int CHANGED = 2;
    private static final int FIRST_ERROR = 3;

    private final Level level;
    private final int entityId;
    private final UUID session;
    private final DataSlot status = DataSlot.standalone();

    CustomBearingMenu(int id, CustomBearingEntity bearing, UUID session) {
        this(id, bearing.level(), bearing.getId(), session);
    }

    CustomBearingMenu(int id, Inventory inventory, RegistryFriendlyByteBuf buffer) {
        this(id, inventory.player.level(), buffer.readVarInt(), buffer.readUUID());
    }

    private CustomBearingMenu(int id, Level level, int entityId, UUID session) {
        super(CustomBearings.MENU.get(), id);
        this.level = level;
        this.entityId = entityId;
        this.session = session;
        addDataSlot(status);
    }

    @Nullable
    public CustomBearingEntity bearing() {
        return level.getEntity(entityId) instanceof CustomBearingEntity entity && !entity.isRemoved() ? entity : null;
    }

    @Override
    public boolean stillValid(Player player) {
        var bearing = bearing();
        return bearing != null && player.level() == level && CustomBearings.mayEdit(player, bearing)
                && (!bearing.hasParent() || bearing.parent() != null)
                && Sable.HELPER.getEyePositionInterpolated(player, 1)
                        .distanceToSqr(bearing.worldCenter(1)) <= Math.pow(player.blockInteractionRange() + 2, 2);
    }

    @Override public ItemStack quickMoveStack(Player player, int index) { return ItemStack.EMPTY; }

    public void submit(Action action, CustomBearingSettings layout, int revision) {
        PacketDistributor.sendToServer(new Edit(containerId, session, revision, action, layout));
    }

    @Nullable
    public Component feedback(boolean modified) {
        int value = status.get();
        if (value == 0) return null;
        if (value == SAVED) return modified ? null : Component.translatable(TEXT + "saved");
        if (value == CHANGED) return Component.translatable(TEXT + "changed");
        var results = CustomBearingAssembly.Result.values();
        if (value < FIRST_ERROR || value - FIRST_ERROR >= results.length) return null;
        return message(results[value - FIRST_ERROR]);
    }

    static Component message(CustomBearingAssembly.Result result) {
        return Component.translatable(TEXT + result.name().toLowerCase(Locale.ROOT));
    }

    private void edit(ServerPlayer player, Edit edit) {
        if (!session.equals(edit.session()) || !stillValid(player)) return;
        var bearing = bearing();
        if (bearing == null) return;
        if (edit.revision() != bearing.revision()) {
            status.set(CHANGED);
            return;
        }
        var before = bearing.settings();
        var draft = edit.settings();
        if (bearing.isFireControlBound()) {
            draft = draft.withMode(CustomBearingSettings.Mode.PHYSICAL)
                    .withDrive(before.drive()).withAngle(before.angle());
        }
        try {
            CustomBearingAssembly.Result result = CustomBearingAssembly.Result.NONE;
            switch (edit.action()) {
                case APPLY -> bearing.setSettings(bearing.assembled()
                        ? draft.withMode(before.mode()) : draft.withTransform(before));
                case ASSEMBLE -> {
                    if (bearing.assembled()) return;
                    bearing.setSettings(draft.withTransform(before));
                    result = bearing.assembly.assemble(player.serverLevel(), player);
                    bearing.refreshRevision();
                }
                case DISASSEMBLE, CLEAR_MISSING_ASSEMBLY -> {
                    if (!bearing.assembled()) return;
                    result = bearing.assembly.disassemble(player.serverLevel(), player);
                }
            }
            status.set(result == CustomBearingAssembly.Result.NONE ? SAVED : FIRST_ERROR + result.ordinal());
        } catch (AssemblyException error) {
            player.displayClientMessage(error.component, true);
            status.set(FIRST_ERROR + CustomBearingAssembly.Result.FAILED.ordinal());
        } catch (RuntimeException error) {
            LogUtils.getLogger().error("Custom bearing edit failed at {}", bearing.cell(), error);
            status.set(FIRST_ERROR + CustomBearingAssembly.Result.FAILED.ordinal());
        }
    }

    static void registerPayloads(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("4");
        registrar.playToServer(CustomBearingBindingPayload.TYPE, CustomBearingBindingPayload.CODEC, CustomBearingBindingPayload::handle);
        registrar.playToServer(Edit.TYPE, Edit.CODEC, (edit, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && player.containerMenu instanceof CustomBearingMenu menu
                    && menu.containerId == edit.containerId()) menu.edit(player, edit);
        }));
    }

    private record Edit(int containerId, UUID session, int revision, Action action, CustomBearingSettings settings)
            implements CustomPacketPayload {
        private static final Type<Edit> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(
                StabilizedTurret.MOD_ID, "edit_custom_bearing"));
        private static final StreamCodec<RegistryFriendlyByteBuf, Edit> CODEC = StreamCodec.of(Edit::write, Edit::read);

        @Override public Type<Edit> type() { return TYPE; }

        private static void write(RegistryFriendlyByteBuf buf, Edit edit) {
            buf.writeVarInt(edit.containerId());
            buf.writeUUID(edit.session());
            buf.writeVarInt(edit.revision());
            buf.writeEnum(edit.action());
            var settings = edit.settings();
            buf.writeEnum(settings.mode());
            buf.writeBoolean(settings.hidden());
            buf.writeVec3(settings.offset());
            buf.writeVec3(settings.pivotOffset());
            buf.writeDouble(settings.angle());
            buf.writeDouble(settings.yaw());
            buf.writeDouble(settings.tilt());
            buf.writeDouble(settings.axisTwist());
            buf.writeVec3(settings.restAngles());
            buf.writeDouble(settings.drive().negativeLimit());
            buf.writeDouble(settings.drive().positiveLimit());
            buf.writeDouble(settings.drive().rpm());
            buf.writeBoolean(settings.drive().wingBearingMode());
            buf.writeBoolean(settings.rotateAxisWithStructure());
        }

        private static Edit read(RegistryFriendlyByteBuf buf) {
            int id = buf.readVarInt();
            var session = buf.readUUID();
            int revision = buf.readVarInt();
            var action = buf.readEnum(Action.class);
            var settings = new CustomBearingSettings(buf.readEnum(CustomBearingSettings.Mode.class), buf.readBoolean(),
                    buf.readVec3(), buf.readVec3(), buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readVec3(), new CustomBearingSettings.Drive(buf.readDouble(), buf.readDouble(), buf.readDouble(),
                            buf.readBoolean()),
                    buf.readBoolean());
            return new Edit(id, session, revision, action, settings);
        }
    }
}

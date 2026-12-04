package com.hooya.stabilizedturret.mixin.client;

import com.hooya.stabilizedturret.client.FireControlConfigScreen.ConfigValueRow;
import net.createmod.catnip.config.ui.ConfigScreenList;
import net.createmod.catnip.config.ui.entries.ValueEntry;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(value = ValueEntry.class, remap = false)
public abstract class ConfigValueEntryMixin<T> extends ConfigScreenList.LabeledEntry implements ConfigValueRow {
    @Shadow protected ModConfigSpec.ConfigValue<T> value;

    protected ConfigValueEntryMixin(String label) {
        super(label);
    }

    @Override
    public ModConfigSpec.ConfigValue<?> fireControl$configValue() {
        return value;
    }

    @Override
    public void fireControl$setLabel(MutableComponent text) {
        label.withText(text);
    }
}

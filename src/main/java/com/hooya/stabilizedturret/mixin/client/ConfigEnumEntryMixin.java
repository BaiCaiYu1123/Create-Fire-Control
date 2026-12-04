package com.hooya.stabilizedturret.mixin.client;

import com.hooya.stabilizedturret.client.FireControlConfigScreen.ConfigEnumRow;
import net.createmod.catnip.config.ui.entries.EnumEntry;
import net.createmod.catnip.gui.element.TextStencilElement;
import net.minecraft.network.chat.MutableComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Function;

@Mixin(value = EnumEntry.class, remap = false)
public abstract class ConfigEnumEntryMixin implements ConfigEnumRow {
    @Shadow protected TextStencilElement valueText;
    @Unique private Function<Enum<?>, MutableComponent> fireControl$translation;

    @Override
    public void fireControl$setTranslation(Function<Enum<?>, MutableComponent> translation) {
        this.fireControl$translation = translation;
    }

    @Inject(method = "onValueChange(Ljava/lang/Enum;)V", at = @At("TAIL"))
    private void fireControl$translateValue(Enum<?> value, CallbackInfo callback) {
        if (fireControl$translation != null) valueText.withText(fireControl$translation.apply(value));
    }
}

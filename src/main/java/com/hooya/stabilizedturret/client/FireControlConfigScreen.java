package com.hooya.stabilizedturret.client;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.FireControlSettings;
import net.createmod.catnip.config.ui.ConfigHelper;
import net.createmod.catnip.config.ui.ConfigScreen;
import net.createmod.catnip.config.ui.ConfigScreenList;
import net.createmod.catnip.config.ui.SubMenuConfigScreen;
import net.createmod.catnip.config.ui.entries.EnumEntry;
import net.createmod.catnip.config.ui.entries.SubMenuEntry;
import net.createmod.catnip.config.ui.entries.ValueEntry;
import net.createmod.catnip.gui.ConfirmationScreen;
import net.createmod.catnip.gui.element.TextStencilElement;
import net.createmod.catnip.gui.widget.BoxWidget;
import net.createmod.catnip.lang.FontHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.locale.Language;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/** Translates Catnip's generated entries and routes server changes through our instance-wide config. */
public final class FireControlConfigScreen extends SubMenuConfigScreen {
    private final boolean serverSettings;
    private final String category;
    private final Component localizedTitle;
    private final List<Category> categories;
    private Language renderedLanguage;
    private boolean renderedEditable;
    private boolean renderedArmorHoleLimit;
    private List<String> groupPath;
    private final List<ConfigScreenList.Entry> translatedEntries = new ArrayList<>();
    private final Map<ConfigScreenList.Entry, String> searchNames = new IdentityHashMap<>();
    private final Map<ValueEntry<?>, ModConfigSpec.ConfigValue<?>> valueFields = new IdentityHashMap<>();
    private final Map<ValueEntry<?>, Object> observedValues = new IdentityHashMap<>();

    FireControlConfigScreen(Screen parent, Component title, ModConfigSpec spec, UnmodifiableConfig group,
                            boolean serverSettings, String category) {
        this(parent, title, spec, group, serverSettings, category, List.of(), List.of());
    }

    FireControlConfigScreen(Screen parent, String category, String title, List<Category> categories) {
        this(parent, FireControlConfigMenu.text(title), FireControlSettings.SERVER_SPEC, Config.inMemory(),
                category.equals("server"), category, List.of(), categories);
    }

    private FireControlConfigScreen(Screen parent, Component title, ModConfigSpec spec, UnmodifiableConfig group,
                                    boolean serverSettings, String category, List<String> groupPath,
                                    List<Category> categories) {
        // Native SERVER editing saves into a world and uses Catnip's single-spec packet. Our explicit
        // COMMON spec is persisted in config/ and synced by FireControlSettings instead.
        super(parent, title.getString(), ModConfig.Type.COMMON, spec, group);
        this.localizedTitle = title;
        this.serverSettings = serverSettings;
        this.category = category;
        this.groupPath = groupPath;
        this.categories = categories;
        // Catnip automatically opens a plain (untranslated) screen for single-group specs. Flatten
        // those levels ourselves so every descendant continues to use this translated editor.
        while (this.configGroup.valueMap().size() == 1) {
            var only = this.configGroup.valueMap().entrySet().iterator().next();
            if (!(only.getValue() instanceof UnmodifiableConfig nested)) break;
            var path = new ArrayList<>(this.groupPath);
            path.add(only.getKey());
            this.groupPath = List.copyOf(path);
            this.configGroup = nested;
        }
        ConfigScreen.modID = StabilizedTurret.MOD_ID;
    }

    @Override
    protected void init() {
        // Minecraft can reinitialize the active screen itself during a language/resource reload,
        // before tick() sees the new Language instance. Preserve navigation state on every init.
        String previousQuery = search == null ? "" : search.getValue();
        double previousScroll = list == null ? 0 : list.getScrollAmount();
        if (list != null) ConfigScreenList.currentText = null;
        ConfigScreen.modID = StabilizedTurret.MOD_ID;
        title = localizedTitle.getString();
        super.init();
        // Catnip constructs the widgets for its own API version. Reuse those widgets for translated rows.
        var nativeValues = new IdentityHashMap<ModConfigSpec.ConfigValue<?>, ValueEntry<?>>();
        for (var entry : list.children()) {
            if (entry instanceof ValueEntry<?> valueEntry) {
                nativeValues.put(((ConfigValueRow) valueEntry).fireControl$configValue(), valueEntry);
            }
        }
        renderedLanguage = Language.getInstance();
        renderedEditable = editable();
        renderedArmorHoleLimit = FireControlSettings.armorHoleLimitAvailable();
        translatedEntries.clear();
        searchNames.clear();
        valueFields.clear();
        observedValues.clear();
        for (Category target : categories) {
            Component name = FireControlConfigMenu.text(target.key());
            var entry = new TranslatedSubMenuEntry(this, name, spec, configGroup, target.key(),
                    () -> target.open().accept(this));
            translatedEntries.add(entry);
            searchNames.put(entry, name.getString() + " " + target.key());
        }
        for (var pair : configGroup.valueMap().entrySet()) {
            String key = pair.getKey();
            Object setting = pair.getValue();
            if (setting instanceof UnmodifiableConfig nested) {
                var path = new ArrayList<>(groupPath);
                path.add(key);
                Component name = FireControlConfigLanguage.label(path, spec.getLevelTranslationKey(path));
                var entry = new TranslatedSubMenuEntry(this, name, spec, nested, String.join(".", path),
                        () -> Minecraft.getInstance().setScreen(new FireControlConfigScreen(
                                this, name, spec, nested, serverSettings, category, path, List.of())));
                translatedEntries.add(entry);
                searchNames.put(entry, name.getString() + " " + String.join(".", path));
            } else if (setting instanceof ModConfigSpec.ConfigValue<?> value) {
                if (value == FireControlSettings.ARMOR_MAX_HOLES_PER_BLOCK && !renderedArmorHoleLimit) continue;
                ModConfigSpec.ValueSpec valueSpec = spec.getSpec().get(value.getPath());
                MutableComponent label = FireControlConfigLanguage.label(value.getPath(), valueSpec.getTranslationKey());
                ValueEntry<?> valueEntry = nativeValues.get(value);
                ConfigScreenList.LabeledEntry entry;
                if (valueEntry == null) {
                    entry = new ConfigScreenList.LabeledEntry(label.getString());
                } else {
                    entry = valueEntry;
                    ((ConfigValueRow) valueEntry).fireControl$setLabel(label);
                    valueFields.put(valueEntry, value);
                    observedValues.put(valueEntry, value.get());
                    if (valueEntry instanceof EnumEntry enumEntry) {
                        ((ConfigEnumRow) enumEntry).fireControl$setTranslation(FireControlConfigLanguage::value);
                        enumEntry.onValueChange();
                    }
                }
                String tooltip = FireControlConfigLanguage.tooltipKey(value.getPath(), valueSpec.getTranslationKey());
                entry.getLabelTooltip().clear();
                entry.getLabelTooltip().add(label);
                if (tooltip != null) {
                    entry.getLabelTooltip().addAll(FontHelper.cutTextComponent(
                            Component.translatable(tooltip), FontHelper.Palette.ALL_GRAY));
                }
                entry.getLabelTooltip().add(Component.translatable("screen.create_fire_control.config.default_value",
                        FireControlConfigLanguage.value(value.getDefault())));
                translatedEntries.add(entry);
                searchNames.put(entry, label.getString() + " " + String.join(".", value.getPath()));
            }
        }
        list.children().clear();
        list.children().addAll(translatedEntries);
        search.setHint(FireControlConfigMenu.text("search"));
        search.setResponder(query -> {
            String needle = query.toLowerCase(Locale.ROOT);
            list.children().clear();
            for (var entry : translatedEntries) {
                if (searchNames.getOrDefault(entry, "").toLowerCase(Locale.ROOT).contains(needle)) {
                    list.children().add(entry);
                }
            }
            list.setScrollAmount(0);
        });
        localizeControl(saveChanges, "save");
        localizeControl(discardChanges, "discard");
        localizeControl(resetAll, "reset");
        localizeControl(goBack, "back");
        saveChanges.withCallback(() -> FireControlConfigMenu.interact(() -> confirm("save_prompt", this::saveChanges)));
        discardChanges.withCallback(() -> FireControlConfigMenu.interact(() -> confirm("discard_prompt", this::clearChanges)));
        resetAll.withCallback(() -> FireControlConfigMenu.interact(() -> confirm("reset_prompt",
                () -> resetConfig(isPolyhedralArmorPage() || isWeaponBlockDamagePage() || isAirToAirHitEffectPage()
                        ? configGroup : spec.getValues()))));
        goBack.withCallback(() -> FireControlConfigMenu.interact(this::onClose));
        applyReadOnly();
        search.setValue(previousQuery);
        list.setScrollAmount(previousScroll);
    }

    private void localizeControl(BoxWidget widget, String key) {
        widget.setMessage(FireControlConfigMenu.text(key));
        widget.getToolTip().clear();
        widget.getToolTip().add(FireControlConfigMenu.text(key));
        String hint = "screen.create_fire_control.config." + key + "_tooltip";
        if (I18n.exists(hint)) widget.getToolTip().addAll(FontHelper.cutTextComponent(
                Component.translatable(hint), FontHelper.Palette.ALL_GRAY));
    }

    private void confirm(String key, Runnable action) {
        new LocalizedConfirmation(false).centered().withText(FireControlConfigMenu.text(key))
                .withAction(accepted -> { if (accepted) action.run(); }).open(this);
    }

    @Override
    public void showLeavingPrompt(Consumer<ConfirmationScreen.Response> action) {
        new LocalizedConfirmation(true).centered().withText(
                Component.translatable("screen.create_fire_control.config.leaving_prompt", ConfigHelper.changes.size()))
                .withThreeActions(action).open(this);
    }

    @Override
    public void onClose() {
        ConfigScreenList.currentText = null;
        if (ConfigHelper.changes.isEmpty()
                || parent instanceof FireControlConfigScreen configParent && configParent.categories.isEmpty()) {
            Minecraft.getInstance().setScreen(parent);
            return;
        }
        showLeavingPrompt(response -> {
            if (response == ConfirmationScreen.Response.Cancel) return;
            if (response == ConfirmationScreen.Response.Confirm) saveChanges();
            else clearChanges();
            Minecraft.getInstance().setScreen(parent);
        });
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == GLFW.GLFW_KEY_BACKSPACE && !(getFocused() instanceof EditBox)
                && parent instanceof FireControlConfigScreen configParent && !configParent.categories.isEmpty()) {
            onClose();
            return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    private void applyReadOnly() {
        if (!renderedEditable) {
            resetAll.active = false;
            for (var entry : translatedEntries) {
                if (entry instanceof ValueEntry<?>) {
                    for (var widget : entry.getGuiListeners()) {
                        if (widget instanceof AbstractWidget control) control.active = false;
                        if (widget instanceof EditBox text) text.setEditable(false);
                    }
                }
            }
        }
    }

    @Override
    public void tick() {
        if (renderedLanguage != Language.getInstance() || renderedEditable != editable()
                || (isPolyhedralArmorPage() && renderedArmorHoleLimit != FireControlSettings.armorHoleLimitAvailable())) {
            rebuildWidgets();
        }
        super.tick();
        // Saving to an integrated server is queued, and remote servers acknowledge asynchronously.
        // Refresh text and toggle visuals when that authoritative value arrives, without replacing
        // text the player has started editing in the meantime.
        valueFields.forEach((entry, field) -> {
            String path = String.join(".", field.getPath());
            Object current = field.get();
            if (!ConfigHelper.changes.containsKey(path) && !Objects.equals(observedValues.get(entry), current)) {
                observedValues.put(entry, current);
                entry.onValueChange();
            }
        });
        applyReadOnly();
    }

    private boolean isPolyhedralArmorPage() {
        return configGroup.get("maxEditBlocks") == FireControlSettings.ARMOR_MAX_EDIT_BLOCKS;
    }

    private boolean isWeaponBlockDamagePage() {
        return configGroup.get("blockDamage") == FireControlSettings.WEAPON_BLOCK_DAMAGE;
    }

    private boolean isAirToAirHitEffectPage() {
        return configGroup.get("enabled") == FireControlSettings.AIR_TO_AIR_HIT_EFFECT;
    }

    private boolean editable() {
        if (!categories.isEmpty()) return false;
        if (!serverSettings) return true;
        if (isWeaponBlockDamagePage()) {
            return FireControlSettings.canEditServer() && FireControlSettings.weaponBlockDamageAvailable();
        }
        if (isAirToAirHitEffectPage()) {
            return FireControlSettings.canEditServer() && FireControlSettings.airToAirHitEffectAvailable();
        }
        if (isPolyhedralArmorPage()) {
            return FireControlSettings.canEditPolyhedralArmor();
        }
        if (configGroup.get("type") == FireControlSettings.MISSILE_SMOKE_TYPE) {
            return FireControlSettings.canEditMissileSmokeType();
        }
        return FireControlSettings.canEditServer() && FireControlSettings.serverValuesSynced();
    }

    @Override
    protected void resetConfig(UnmodifiableConfig group) {
        if (editable()) super.resetConfig(group);
    }

    @Override
    protected void saveChanges() {
        if (!editable()) return;
        if (!serverSettings) {
            super.saveChanges();
            return;
        }
        var values = new LinkedHashMap<String, Object>();
        for (String path : ConfigHelper.changes.keySet()) {
            ModConfigSpec.ConfigValue<?> value = spec.getValues().get(path);
            if (value != null) values.put(path, ConfigHelper.getValue(path, value));
        }
        FireControlSettings.saveServerChanges(values);
        clearChanges();
    }

    @Override
    protected void renderWindow(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        var heading = FireControlConfigMenu.text("mod_name").append(" > ").append(FireControlConfigMenu.text(category));
        if (!localizedTitle.getString().equals(FireControlConfigMenu.text(category).getString()))
            heading.append(" > ").append(localizedTitle);
        graphics.drawCenteredString(font, heading, width / 2, 15, 0xFFFFFF);
        if (serverSettings && (categories.isEmpty() ? !editable() : !FireControlSettings.canEditServer())) {
            graphics.drawCenteredString(font, FireControlConfigMenu.text("server_locked"),
                    width / 2, 27, 0xD8AA77);
        }
    }

    public interface ConfigValueRow {
        ModConfigSpec.ConfigValue<?> fireControl$configValue();
        void fireControl$setLabel(MutableComponent text);
    }

    public interface ConfigEnumRow {
        void fireControl$setTranslation(Function<Enum<?>, MutableComponent> translation);
    }

    record Category(String key, Consumer<FireControlConfigScreen> open) {
        static Category spec(String key, ModConfigSpec spec) {
            return page(key, spec, spec.getValues());
        }

        static Category group(String key, ModConfigSpec spec, String group) {
            return page(key, spec, spec.getValues().get(group));
        }

        private static Category page(String key, ModConfigSpec spec, UnmodifiableConfig group) {
            return new Category(key, parent -> Minecraft.getInstance().setScreen(new FireControlConfigScreen(
                    parent, FireControlConfigMenu.text(key), spec, group, parent.serverSettings, parent.category)));
        }
    }

    private static final class TranslatedSubMenuEntry extends SubMenuEntry {
        private final Component name;
        TranslatedSubMenuEntry(FireControlConfigScreen parent, Component name, ModConfigSpec spec,
                              UnmodifiableConfig group, String path, Runnable open) {
            super(parent, name.getString(), spec, group);
            this.name = name;
            this.path = path;
            button.withCallback(() -> FireControlConfigMenu.interact(open));
        }

        @Override
        public Component getNarration() {
            return name.copy();
        }
    }

    /** Catnip's confirmation geometry and animated widgets, with this mod's language keys. */
    private static final class LocalizedConfirmation extends ConfirmationScreen {
        private final boolean threeChoices;
        private Language renderedLanguage;

        LocalizedConfirmation(boolean threeChoices) {
            this.threeChoices = threeChoices;
        }

        @Override
        protected void init() {
            super.init();
            renderedLanguage = Language.getInstance();
            String[] labels = threeChoices ? new String[]{"save", "dont_save", "cancel"}
                    : new String[]{"confirm", "cancel"};
            int index = 0;
            for (var child : children()) {
                if (!(child instanceof BoxWidget widget) || index >= labels.length) continue;
                var text = FireControlConfigMenu.text(labels[index++]);
                var label = new TextStencilElement(font, text).centered(true, true);
                label.withElementRenderer(BoxWidget.gradientFactory.apply(widget));
                widget.showingElement(label);
                widget.setMessage(text);
            }
        }

        @Override public void tick() {
            super.tick();
            if (renderedLanguage != Language.getInstance()) rebuildWidgets();
        }

        @Override public boolean mouseClicked(double x, double y, int button) {
            boolean handled = super.mouseClicked(x, y, button);
            if (handled) ConfigScreen.cogSpin.bump(3, 10);
            return handled;
        }
    }
}

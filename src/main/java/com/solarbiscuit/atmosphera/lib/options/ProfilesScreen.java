package com.solarbiscuit.atmosphera.lib.options;

import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Custom profiles (0.15.0): the files in {@code config/Atmosphera/profiles/}, like the resource pack screen: load one,
 * save the current settings under a name, open the folder, and look again after files were copied in. Loading applies at
 * once. Read-only while a modpack locks the profile.
 */
public final class ProfilesScreen extends Screen {
    private final Screen parent;
    private final Runnable onChange;
    private ProfileList list;
    private EditBox nameBox;
    private Button load;
    private Button save;
    private Component message = Component.empty();

    /** @param onChange run after a profile was applied, so the parent shows the new values */
    ProfilesScreen(Screen parent, Runnable onChange) {
        super(Component.translatableWithFallback("atmosphera.profiles.title", "Atmosphera profiles"));
        this.parent = parent;
        this.onChange = onChange;
    }

    @Override
    protected void init() {
        String typed = nameBox == null ? "" : nameBox.getValue();
        int left = width / 2 - 154;
        list = new ProfileList(minecraft, width, height, 40, height - 84);
        addRenderableWidget(list);
        nameBox = new EditBox(font, left, height - 76, 204, 20, Component.translatableWithFallback("atmosphera.profiles.name",
                "Profile name"));
        nameBox.setMaxLength(40);
        nameBox.setValue(typed);
        nameBox.setResponder(text -> refreshButtons());
        addRenderableWidget(nameBox);
        save = addRenderableWidget(Button.builder(Component.empty(), b -> save()).bounds(left + 208, height - 76, 100, 20).build());
        load = addRenderableWidget(Button.builder(Component.translatableWithFallback("atmosphera.profiles.load", "Load"),
                b -> load()).bounds(left, height - 52, 100, 20).build());
        addRenderableWidget(Button.builder(Component.translatableWithFallback("atmosphera.profiles.folder", "Open folder"),
                b -> Util.getPlatform().openFile(Profiles.folder().toFile())).bounds(left + 104, height - 52, 100, 20).build());
        addRenderableWidget(Button.builder(Component.translatableWithFallback("atmosphera.profiles.refresh", "Refresh"),
                b -> fill(null)).bounds(left + 208, height - 52, 100, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
                .bounds(width / 2 - 100, height - 26, 200, 20).build());
        fill(null);
    }

    private void fill(String select) {
        list.fill(select);
        refreshButtons();
    }

    private void refreshButtons() {
        if (load == null || save == null) {
            return;
        }
        boolean open = !Profiles.locked();
        load.active = open && list.getSelected() != null;
        String text = nameBox.getValue().trim();
        save.setMessage(list.has(text) ? Component.translatableWithFallback("atmosphera.profiles.overwrite", "Overwrite")
                : Component.translatableWithFallback("atmosphera.profiles.save", "Save current"));
        save.active = open && Profiles.validName(text);
        save.setTooltip(text.isEmpty() || Profiles.validName(text) ? null : Tooltip.create(Component.translatableWithFallback(
                "atmosphera.profiles.bad_name", "Letters, digits, spaces, _ and - only, and not Low, Medium, High or Custom.")));
    }

    private void save() {
        String text = nameBox.getValue().trim();
        message = Profiles.save(text)
                ? Component.translatableWithFallback("atmosphera.profiles.saved", "Saved %s.", text).withStyle(ChatFormatting.GREEN)
                : Component.translatableWithFallback("atmosphera.profiles.not_saved", "%s could not be saved (see the log).", text)
                .withStyle(ChatFormatting.RED);
        fill(text);
    }

    private void load() {
        ProfileEntry selected = list.getSelected();
        if (selected == null) {
            return;
        }
        Profiles.Result result = Profiles.load(selected.name);
        if (result == null) {
            message = Component.translatableWithFallback("atmosphera.profiles.not_loaded", "%s could not be read (see the log).",
                    selected.name).withStyle(ChatFormatting.RED);
            return;
        }
        AtmosConfig.saveAndApply();
        onChange.run();
        message = Component.translatableWithFallback("atmosphera.profiles.loaded", "Loaded %s: %s settings changed, %s skipped.",
                selected.name, result.changed(), result.skipped()).withStyle(ChatFormatting.GREEN);
    }

    @Override
    public void tick() {
        nameBox.tick();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 10, 0xFFFFFF);
        Component line = Profiles.locked() ? Component.translatableWithFallback("atmosphera.profiles.locked",
                "The profile is locked by this modpack.").withStyle(ChatFormatting.YELLOW) : message;
        graphics.drawCenteredString(font, line, width / 2, 24, 0xFFFFFF);
        if (nameBox.getValue().isEmpty() && !nameBox.isFocused()) {
            graphics.drawString(font, nameBox.getMessage(), nameBox.getX() + 4, nameBox.getY() + 6, 0x707070);
        }
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    private final class ProfileList extends ObjectSelectionList<ProfileEntry> {
        ProfileList(Minecraft mc, int width, int height, int top, int bottom) {
            super(mc, width, height, top, bottom, 18);
        }

        boolean has(String profile) {
            return children().stream().anyMatch(e -> e.name.equalsIgnoreCase(profile));
        }

        void fill(String select) {
            String keep = select != null ? select : getSelected() == null ? null : getSelected().name;
            super.setSelected(null);
            clearEntries();
            for (String profile : Profiles.list()) {
                ProfileEntry entry = new ProfileEntry(profile);
                addEntry(entry);
                if (profile.equalsIgnoreCase(keep)) {
                    super.setSelected(entry);
                }
            }
        }

        @Override
        public void setSelected(ProfileEntry entry) {
            super.setSelected(entry);
            if (entry != null && nameBox != null) {
                nameBox.setValue(entry.name);
            }
            refreshButtons();
        }
    }

    private final class ProfileEntry extends ObjectSelectionList.Entry<ProfileEntry> {
        private final String name;

        ProfileEntry(String name) {
            this.name = name;
        }

        @Override
        public Component getNarration() {
            return Component.literal(name);
        }

        @Override
        public void render(GuiGraphics graphics, int index, int top, int left, int rowWidth, int rowHeight, int mouseX,
                           int mouseY, boolean hovering, float partialTick) {
            graphics.drawCenteredString(font, name, ProfilesScreen.this.width / 2, top + 3, 0xFFFFFF);
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button != 0) {
                return false;
            }
            list.setSelected(this);
            return true;
        }
    }
}

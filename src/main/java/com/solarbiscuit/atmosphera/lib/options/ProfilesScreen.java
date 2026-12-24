package com.solarbiscuit.atmosphera.lib.options;

import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Custom profiles (0.15.0): the files in {@code config/Atmosphera/profiles/}, like the resource pack screen: load one,
 * save the current settings under a name, open the folder. Loading applies at once. Read-only while a modpack locks the
 * profile. 0.21.0: files dropped on the window and a profile's text from the clipboard are imported (never applied by
 * themselves); a profile can be copied as text, renamed and deleted; files copied into the folder show up by themselves.
 */
public final class ProfilesScreen extends Screen {
    private final Screen parent;
    private final Runnable onChange;
    private ProfileList list;
    private EditBox nameBox;
    private Button load;
    private Button save;
    private Button rename;
    private Button delete;
    private Button copy;
    private Button paste;
    private Component message = Component.empty();
    private Component current = Component.empty();
    private int ticks;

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
        list = new ProfileList(minecraft, width, height, 46, height - 106);
        addRenderableWidget(list);
        nameBox = new EditBox(font, left, height - 100, 204, 20, Component.translatableWithFallback("atmosphera.profiles.name",
                "Profile name"));
        nameBox.setMaxLength(40);
        nameBox.setValue(typed);
        nameBox.setResponder(text -> refreshButtons());
        addRenderableWidget(nameBox);
        save = addRenderableWidget(Button.builder(Component.empty(), b -> save()).bounds(left + 208, height - 100, 100, 20).build());
        load = addRenderableWidget(Button.builder(Component.translatableWithFallback("atmosphera.profiles.load", "Load"),
                b -> load()).bounds(left, height - 76, 100, 20).build());
        rename = addRenderableWidget(Button.builder(Component.translatableWithFallback("atmosphera.profiles.rename", "Rename"),
                b -> rename()).bounds(left + 104, height - 76, 100, 20).tooltip(tip("rename",
                "Gives the selected profile the name in the box.")).build());
        delete = addRenderableWidget(Button.builder(Component.translatableWithFallback("atmosphera.profiles.delete", "Delete"),
                b -> delete()).bounds(left + 208, height - 76, 100, 20).build());
        copy = addRenderableWidget(Button.builder(Component.translatableWithFallback("atmosphera.profiles.copy", "Copy as text"),
                b -> copy()).bounds(left, height - 52, 100, 20).tooltip(tip("copy",
                "Puts the selected profile on the clipboard, to share it in a chat or a post.")).build());
        paste = addRenderableWidget(Button.builder(Component.translatableWithFallback("atmosphera.profiles.paste", "Paste text"),
                b -> paste()).bounds(left + 104, height - 52, 100, 20).tooltip(tip("paste",
                "Imports a profile's text from the clipboard, under the name in the box. Nothing is applied until you load it."))
                .build());
        addRenderableWidget(Button.builder(Component.translatableWithFallback("atmosphera.profiles.folder", "Open folder"),
                b -> Util.getPlatform().openFile(Profiles.folder().toFile())).bounds(left + 208, height - 52, 100, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
                .bounds(width / 2 - 100, height - 26, 200, 20).build());
        fill(null);
    }

    private void fill(String select) {
        list.fill(select);
        String active = Profiles.active();
        current = active.isEmpty() ? Component.empty() : Profiles.matches(active)
                ? Component.translatableWithFallback("atmosphera.profiles.current", "Active: %s", active)
                : Component.translatableWithFallback("atmosphera.profiles.current_changed", "Active: %s (changed)", active);
        refreshButtons();
    }

    private static Tooltip tip(String key, String text) {
        return Tooltip.create(Component.translatableWithFallback("atmosphera.profiles." + key + ".tooltip", text));
    }

    private void good(String key, String text, Object... args) {
        message = Component.translatableWithFallback("atmosphera.profiles." + key, text, args).withStyle(ChatFormatting.GREEN);
    }

    private void bad(String key, String text, Object... args) {
        message = Component.translatableWithFallback("atmosphera.profiles." + key, text, args).withStyle(ChatFormatting.RED);
    }

    private void refreshButtons() {
        if (load == null || save == null) {
            return;
        }
        boolean open = !Profiles.locked();
        ProfileEntry selected = list.getSelected();
        String text = nameBox.getValue().trim();
        load.active = open && selected != null;
        delete.active = open && selected != null;
        copy.active = selected != null;
        paste.active = open;
        rename.active = open && selected != null && Profiles.validName(text) && !text.equals(selected.name)
                && (text.equalsIgnoreCase(selected.name) || !list.has(text));
        save.setMessage(list.has(text) ? Component.translatableWithFallback("atmosphera.profiles.overwrite", "Overwrite")
                : Component.translatableWithFallback("atmosphera.profiles.save", "Save current"));
        save.active = open && Profiles.validName(text);
        save.setTooltip(text.isEmpty() || Profiles.validName(text) ? null : Tooltip.create(Component.translatableWithFallback(
                "atmosphera.profiles.bad_name", "Letters, digits, spaces, _ and - only, and not Potato, Low, Medium, High or Custom.")));
    }

    private void save() {
        String text = nameBox.getValue().trim();
        if (Profiles.save(text)) {
            AtmosConfig.saveAndApply(); // remembers it as the active one
            good("saved", "Saved %s.", text);
        } else {
            bad("not_saved", "%s could not be saved (see the log).", text);
        }
        fill(text);
    }

    private void load() {
        ProfileEntry selected = list.getSelected();
        if (selected == null) {
            return;
        }
        Profiles.Result result = Profiles.load(selected.name);
        if (result == null) {
            bad("not_loaded", "%s could not be read (see the log).", selected.name);
            return;
        }
        AtmosConfig.saveAndApply();
        onChange.run();
        if (result.defaulted() > 0) {
            good("loaded_older", "Loaded %s: %s settings changed, %s skipped, %s new ones at their default.", selected.name,
                    result.changed(), result.skipped(), result.defaulted());
        } else {
            good("loaded", "Loaded %s: %s settings changed, %s skipped.", selected.name, result.changed(), result.skipped());
        }
        fill(selected.name);
    }

    private void rename() {
        ProfileEntry selected = list.getSelected();
        String to = nameBox.getValue().trim();
        if (selected == null) {
            return;
        }
        if (Profiles.rename(selected.name, to)) {
            AtmosConfig.saveAndApply();
            good("renamed", "%s is now %s.", selected.name, to);
            fill(to);
        } else {
            bad("not_renamed", "%s could not be renamed (see the log).", selected.name);
        }
    }

    private void delete() {
        ProfileEntry selected = list.getSelected();
        if (selected == null) {
            return;
        }
        String name = selected.name;
        minecraft.setScreen(new ConfirmScreen(yes -> {
            minecraft.setScreen(this);
            if (yes && Profiles.delete(name)) {
                AtmosConfig.saveAndApply();
                nameBox.setValue("");
                good("deleted", "Deleted %s.", name);
            } else if (yes) {
                bad("not_deleted", "%s could not be deleted (see the log).", name);
            }
            fill(null);
        }, Component.translatableWithFallback("atmosphera.profiles.delete.title", "Delete %s?", name),
                Component.translatableWithFallback("atmosphera.profiles.delete.text", "The file is removed for good. Your settings stay.")));
    }

    private void copy() {
        ProfileEntry selected = list.getSelected();
        String text = selected == null ? null : Profiles.export(selected.name);
        if (text == null) {
            bad("not_loaded", "%s could not be read (see the log).", selected == null ? "" : selected.name);
            return;
        }
        minecraft.keyboardHandler.setClipboard(text);
        good("copied", "%s is on the clipboard.", selected.name);
    }

    private void paste() {
        String text = minecraft.keyboardHandler.getClipboard();
        String name = nameBox.getValue().trim();
        String wanted = name.isEmpty() ? "Pasted" : name;
        imported(List.of(replace -> Profiles.importText(text, wanted, replace)));
    }

    /** The game calls this when files are dropped on its window. */
    @Override
    public void onFilesDrop(List<Path> files) {
        List<Function<Boolean, Profiles.Imported>> sources = new ArrayList<>();
        files.forEach(file -> sources.add(replace -> Profiles.importFile(file, replace)));
        imported(sources);
    }

    /** Imports each source, asks once about those whose name is taken, and says what became of them. */
    private void imported(List<Function<Boolean, Profiles.Imported>> sources) {
        List<Profiles.Imported> results = new ArrayList<>();
        List<Function<Boolean, Profiles.Imported>> taken = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Function<Boolean, Profiles.Imported> source : sources) {
            Profiles.Imported result = source.apply(false);
            if (result.state() == Profiles.Import.EXISTS) {
                taken.add(source);
                names.add(result.name());
            } else {
                results.add(result);
            }
        }
        if (taken.isEmpty()) {
            report(results);
            return;
        }
        minecraft.setScreen(new ConfirmScreen(yes -> {
            minecraft.setScreen(this);
            if (yes) {
                taken.forEach(source -> results.add(source.apply(true)));
            }
            report(results);
        }, Component.translatableWithFallback("atmosphera.profiles.replace.title", "Replace %s?", String.join(", ", names)),
                Component.translatableWithFallback("atmosphera.profiles.replace.text", "There is already a profile of that name.")));
    }

    private void report(List<Profiles.Imported> results) {
        List<String> done = results.stream().filter(r -> r.state() == Profiles.Import.DONE).map(Profiles.Imported::name).toList();
        Profiles.Imported failed = results.stream().filter(r -> r.state() != Profiles.Import.DONE).findFirst().orElse(null);
        if (failed != null) {
            String why = switch (failed.state()) {
                case LOCKED -> "%s was not imported: this modpack locks the profile.";
                case NOT_A_FILE -> "%s was not imported: it is not a .toml file.";
                case TOO_LARGE -> "%s was not imported: it is too large for a profile.";
                case NO_SETTINGS -> "%s was not imported: it holds no Atmosphera settings.";
                case NOT_WRITTEN -> "%s could not be written (see the log).";
                default -> "%s was not imported: it could not be read.";
            };
            bad("import." + failed.state().name().toLowerCase(java.util.Locale.ROOT), why, failed.name());
        } else if (done.size() == 1) {
            good("imported", "Imported %s. Press Load to use it.", done.get(0));
        } else if (!done.isEmpty()) {
            good("imported_many", "Imported %s profiles.", done.size());
        }
        fill(done.isEmpty() ? null : done.get(done.size() - 1));
    }

    @Override
    public void tick() {
        nameBox.tick();
        if (++ticks % 20 == 0 && !Profiles.list().equals(list.names())) { // files copied in, or gone
            fill(null);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 8, 0xFFFFFF);
        graphics.drawCenteredString(font, current, width / 2, 20, 0xA0A0A0);
        Component line = Profiles.locked() ? Component.translatableWithFallback("atmosphera.profiles.locked",
                "The profile is locked by this modpack.").withStyle(ChatFormatting.YELLOW)
                : !message.getString().isEmpty() ? message : Component.translatableWithFallback("atmosphera.profiles.hint",
                "Drop .toml profile files on this window to import them.").withStyle(ChatFormatting.GRAY);
        graphics.drawCenteredString(font, line, width / 2, 32, 0xFFFFFF);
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

        List<String> names() {
            return children().stream().map(e -> e.name).toList();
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
                    ensureVisible(entry);
                    if (select != null) {
                        nameBox.setValue(profile);
                    }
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

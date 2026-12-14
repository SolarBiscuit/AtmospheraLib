package com.solarbiscuit.atmosphera.lib.options;

import me.jellysquid.mods.sodium.client.gui.options.Option;
import me.jellysquid.mods.sodium.client.gui.options.control.Control;
import me.jellysquid.mods.sodium.client.gui.options.control.ControlElement;
import me.jellysquid.mods.sodium.client.util.Dim2i;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.narration.NarratableEntry.NarrationPriority;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * A settings row drawn from a styled text (0.15.0): Xenon's own rows draw plain strings, so a mod's icon (a font glyph)
 * is lost there. Either a tick box over the row's option (a whole-mod switch) or a button ({@code action} set).
 */
final class RowControl implements Control<Boolean> {
    private final Option<Boolean> option;
    private final Component label;
    private final Runnable action;

    RowControl(Option<Boolean> option, Component label, Runnable action) {
        this.option = option;
        this.label = label;
        this.action = action;
    }

    @Override
    public Option<Boolean> getOption() {
        return option;
    }

    @Override
    public ControlElement<Boolean> createElement(Dim2i dim) {
        return new Element(option, dim);
    }

    @Override
    public int getMaxWidth() {
        return 30;
    }

    private final class Element extends ControlElement<Boolean> {
        private boolean focus;

        Element(Option<Boolean> option, Dim2i dim) {
            super(option, dim);
        }

        private void press() {
            playClickSound();
            if (action != null) {
                action.run();
            } else if (option.isAvailable()) {
                option.setValue(!Boolean.TRUE.equals(option.getValue()));
            }
        }

        @Override
        public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            this.hovered = dim.containsCursor(mouseX, mouseY);
            drawRect(graphics, dim.x(), dim.y(), dim.getLimitX(), dim.getLimitY(), hovered ? 0xE0000000 : 0x90000000);
            Component text = option.hasChanged() ? label.copy().withStyle(ChatFormatting.ITALIC) : label;
            drawString(graphics, text, dim.x() + 6, dim.getCenterY() - 4, option.isAvailable() ? 0xFFFFFFFF : 0xFFAAAAAA);
            if (action != null) {
                drawString(graphics, Component.literal("▶").withStyle(ChatFormatting.GRAY), dim.getLimitX() - 14,
                        dim.getCenterY() - 4, 0xFFFFFFFF);
            } else {
                int x = dim.getLimitX() - 16;
                int y = dim.getCenterY() - 5;
                if (Boolean.TRUE.equals(option.getValue())) {
                    drawRect(graphics, x + 2, y + 2, x + 8, y + 8, -3179338); // the tick box's own fill colour
                }
                drawBorder(graphics, x, y, x + 10, y + 10, option.isAvailable() ? 0xFFFFFFFF : 0xFFAAAAAA);
            }
            if (focus) {
                drawBorder(graphics, dim.x(), dim.y(), dim.getLimitX(), dim.getLimitY(), 0xFFFFFFFF);
            }
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button != 0 || !dim.containsCursor(mouseX, mouseY)) {
                return false;
            }
            press();
            return true;
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (focus && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER || keyCode == GLFW.GLFW_KEY_SPACE)) {
                press();
                return true;
            }
            return false;
        }

        @Override
        public void setFocused(boolean focused) {
            this.focus = focused;
            this.focused = focused;
        }

        @Override
        public boolean isFocused() {
            return focus;
        }

        @Override
        public NarrationPriority narrationPriority() {
            return focus ? NarrationPriority.FOCUSED : hovered ? NarrationPriority.HOVERED : NarrationPriority.NONE;
        }

        @Override
        public void updateNarration(NarrationElementOutput output) {
            output.add(NarratedElementType.TITLE, label);
        }
    }
}

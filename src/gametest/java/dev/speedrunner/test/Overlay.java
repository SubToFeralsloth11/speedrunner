package dev.speedrunner.test;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Draws what the bot has over its clips: the hotbar, hearts, hunger and armor like in the game, and the rest of the inventory in the corner. */
final class Overlay {
    private static final int SLOT = 18, HALF_BAR = 91;
    /** The inventory is drawn this much smaller than the hotbar. */
    private static final float SMALL = 0.68f;

    /** What it had at the end of a tick, and where it looked. */
    record State(List<ItemStack> items, ItemStack offhand, int selected, float health, float absorption, int food, int armor, int air, int maxAir, float yaw, float pitch) {
        static State of(ServerPlayer bot) {
            List<ItemStack> items = new ArrayList<>();
            for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) items.add(bot.getInventory().getItem(slot).copy());
            return new State(items, bot.getOffhandItem().copy(), bot.getInventory().getSelectedSlot(), bot.getHealth(), bot.getAbsorptionAmount(), bot.getFoodData().getFoodLevel(),
                    bot.getArmorValue(), bot.getAirSupply(), bot.getMaxAirSupply(), bot.getYRot(), bot.getXRot());
        }
    }

    private static State state;

    private Overlay() {}

    static void register() {
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("speedrunner", "overlay"), (graphics, time) -> draw(graphics));
    }

    /** Null hides it. */
    static void show(State next) {
        state = next;
    }

    private static void draw(GuiGraphicsExtractor graphics) {
        if (state == null) return;
        int middle = graphics.guiWidth() / 2, bottom = graphics.guiHeight();
        sprite(graphics, "hotbar", middle - HALF_BAR, bottom - 22, 182, 22);
        sprite(graphics, "hotbar_selection", middle - HALF_BAR - 1 + state.selected * 20, bottom - 23, 24, 23);
        for (int slot = 0; slot < 9; slot++) item(graphics, state.items.get(slot), middle - 88 + slot * 20, bottom - 19);
        if (!state.offhand.isEmpty()) {
            sprite(graphics, "hotbar_offhand_left", middle - HALF_BAR - 29, bottom - 23, 29, 24);
            item(graphics, state.offhand, middle - HALF_BAR - 26, bottom - 19);
        }
        int hearts = Mth.ceil(state.health), y = bottom - 39;
        for (int i = 0; i < 10; i++) {
            int left = middle - HALF_BAR + i * 8, right = middle + HALF_BAR - i * 8 - 9;
            sprite(graphics, "heart/container", left, y, 9, 9);
            if (hearts > i * 2) sprite(graphics, hearts == i * 2 + 1 ? "heart/half" : "heart/full", left, y, 9, 9);
            sprite(graphics, "food_empty", right, y, 9, 9);
            if (state.food > i * 2) sprite(graphics, state.food == i * 2 + 1 ? "food_half" : "food_full", right, y, 9, 9);
            if (state.armor > 0) sprite(graphics, state.armor > i * 2 + 1 ? "armor_full" : state.armor == i * 2 + 1 ? "armor_half" : "armor_empty", left, y - 10, 9, 9);
            if (state.air < state.maxAir && Mth.ceil(state.air * 10.0 / state.maxAir) > i) sprite(graphics, "air", right, y - 10, 9, 9);
        }
        inventory(graphics, bottom);
    }

    private static void inventory(GuiGraphicsExtractor graphics, int bottom) {
        int width = 9 * SLOT + 6, height = 3 * SLOT + 6;
        graphics.pose().pushMatrix();
        graphics.pose().translate(graphics.guiWidth() - width * SMALL - 4, bottom - height * SMALL - 4);
        graphics.pose().scale(SMALL, SMALL);
        graphics.fill(0, 0, width, height, 0xB0101216);
        for (int slot = 9; slot < Inventory.INVENTORY_SIZE; slot++) {
            int x = 3 + slot % 9 * SLOT, y = 3 + (slot / 9 - 1) * SLOT;
            graphics.fill(x + 1, y + 1, x + SLOT - 1, y + SLOT - 1, 0x40FFFFFF);
            item(graphics, state.items.get(slot), x + 1, y + 1);
        }
        graphics.pose().popMatrix();
    }

    private static void item(GuiGraphicsExtractor graphics, ItemStack stack, int x, int y) {
        if (stack.isEmpty()) return;
        graphics.fakeItem(stack, x, y);
        graphics.itemDecorations(Minecraft.getInstance().font, stack, x, y);
    }

    private static void sprite(GuiGraphicsExtractor graphics, String name, int x, int y, int width, int height) {
        graphics.blitSprite(RenderPipelines.GUI_TEXTURED, Identifier.withDefaultNamespace("hud/" + name), x, y, width, height);
    }
}

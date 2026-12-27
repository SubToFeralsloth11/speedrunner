package dev.speedrunner;

import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.Set;
import java.util.function.Predicate;

/** The things a run needs, and how each is made or found. */
enum Want {
    LOG(stack -> stack.is(ItemTags.LOGS)),
    PLANKS(stack -> stack.is(ItemTags.PLANKS)),
    STICK(is(Items.STICK)),
    TABLE(is(Items.CRAFTING_TABLE)),
    COBBLE(stack -> stack.is(ItemTags.STONE_TOOL_MATERIALS)),
    WOODEN_PICKAXE(is(Items.WOODEN_PICKAXE)),
    STONE_PICKAXE(is(Items.STONE_PICKAXE)),
    STONE_AXE(is(Items.STONE_AXE)),
    IRON_PICKAXE(is(Items.IRON_PICKAXE)),
    FURNACE(is(Items.FURNACE)),
    RAW_IRON(is(Items.RAW_IRON)),
    IRON(is(Items.IRON_INGOT)),
    RAW_GOLD(is(Items.RAW_GOLD)),
    GOLD(is(Items.GOLD_INGOT)),
    GOLDEN_BOOTS(is(Items.GOLDEN_BOOTS)),
    HAY(is(Items.HAY_BLOCK)),
    WHEAT(is(Items.WHEAT)),
    BREAD(is(Items.BREAD)),
    COAL(stack -> stack.is(ItemTags.COALS)),
    BUCKET(is(Items.BUCKET)),
    WATER_BUCKET(is(Items.WATER_BUCKET)),
    LAVA_BUCKET(is(Items.LAVA_BUCKET)),
    FLINT(is(Items.FLINT)),
    FLINT_AND_STEEL(is(Items.FLINT_AND_STEEL)),
    SHIELD(is(Items.SHIELD)),
    BOAT(stack -> stack.is(ItemTags.BOATS)),
    BLAZE_ROD(is(Items.BLAZE_ROD)),
    ENDER_PEARL(is(Items.ENDER_PEARL)),
    BLAZE_POWDER(is(Items.BLAZE_POWDER)),
    ENDER_EYE(is(Items.ENDER_EYE)),
    SNOWBALL(is(Items.SNOWBALL)),
    STONE_SHOVEL(is(Items.STONE_SHOVEL)),
    SHEARS(is(Items.SHEARS)),
    CARVED_PUMPKIN(is(Items.CARVED_PUMPKIN)),
    BED(stack -> stack.is(ItemTags.BEDS)),
    IRON_HELMET(is(Items.IRON_HELMET)),
    IRON_CHESTPLATE(is(Items.IRON_CHESTPLATE)),
    IRON_LEGGINGS(is(Items.IRON_LEGGINGS)),
    IRON_BOOTS(is(Items.IRON_BOOTS));

    private static final Set<Item> RAW_MEAT = Set.of(Items.POTATO, Items.BEEF, Items.PORKCHOP, Items.MUTTON, Items.CHICKEN, Items.RABBIT);
    private static final Set<Item> BAD_FOOD = Set.of(Items.ROTTEN_FLESH, Items.SPIDER_EYE, Items.POISONOUS_POTATO, Items.PUFFERFISH,
            Items.CHICKEN, Items.SUSPICIOUS_STEW, Items.CHORUS_FRUIT);

    final Predicate<ItemStack> matches;
    /** Shapes to craft it in, or null. Each letter stands for an ingredient. */
    String[] recipe;
    int makes = 1;
    /** Blocks that drop it, or null. */
    Predicate<Block> source;
    /** The least tool that makes the source drop it. */
    Want tool;

    static {
        LOG.source = block -> block.defaultBlockState().is(BlockTags.LOGS);
        PLANKS.craft(4, "L");
        STICK.craft(4, "P", "P");
        TABLE.craft(1, "PP", "PP");
        COBBLE.source = block -> block == Blocks.STONE || block == Blocks.COBBLESTONE || block == Blocks.DEEPSLATE || block == Blocks.COBBLED_DEEPSLATE;
        COBBLE.tool = WOODEN_PICKAXE;
        WOODEN_PICKAXE.craft(1, "PPP", " S ", " S ");
        STONE_PICKAXE.craft(1, "CCC", " S ", " S ");
        STONE_AXE.craft(1, "CC", "CS", " S");
        IRON_PICKAXE.craft(1, "III", " S ", " S ");
        FURNACE.craft(1, "CCC", "C C", "CCC");
        RAW_IRON.source = block -> block == Blocks.IRON_ORE || block == Blocks.DEEPSLATE_IRON_ORE;
        RAW_IRON.tool = STONE_PICKAXE;
        RAW_GOLD.source = block -> block == Blocks.GOLD_ORE || block == Blocks.DEEPSLATE_GOLD_ORE;
        RAW_GOLD.tool = IRON_PICKAXE;
        GOLDEN_BOOTS.craft(1, "G G", "G G");
        HAY.source = block -> block == Blocks.HAY_BLOCK;
        WHEAT.craft(9, "H");
        BREAD.craft(1, "WWW");
        COAL.source = block -> block == Blocks.COAL_ORE || block == Blocks.DEEPSLATE_COAL_ORE;
        COAL.tool = WOODEN_PICKAXE;
        BUCKET.craft(1, "I I", " I ");
        FLINT.source = block -> block == Blocks.GRAVEL;
        FLINT_AND_STEEL.craft(1, "IF");
        STONE_SHOVEL.craft(1, "C", "S", "S");
        SHEARS.craft(1, " I", "I ");
        BLAZE_POWDER.craft(2, "R");
        ENDER_EYE.craft(1, "BE");
        BOAT.craft(1, "P P", "PPP");
        SHIELD.craft(1, "PIP", "PPP", " P ");
        IRON_HELMET.craft(1, "III", "I I");
        IRON_CHESTPLATE.craft(1, "I I", "III", "III");
        IRON_LEGGINGS.craft(1, "III", "I I", "I I");
        IRON_BOOTS.craft(1, "I I", "I I");
    }

    Want(Predicate<ItemStack> matches) {
        this.matches = matches;
    }

    private void craft(int makes, String... recipe) {
        this.makes = makes;
        this.recipe = recipe;
    }

    boolean needsTable() {
        return recipe != null && (recipe.length > 2 || recipe[0].length() > 2);
    }

    static Want ingredient(char letter) {
        return switch (letter) {
            case 'L' -> LOG;
            case 'P' -> PLANKS;
            case 'S' -> STICK;
            case 'C' -> COBBLE;
            case 'I' -> IRON;
            case 'F' -> FLINT;
            case 'G' -> GOLD;
            case 'H' -> HAY;
            case 'W' -> WHEAT;
            case 'R' -> BLAZE_ROD;
            case 'B' -> BLAZE_POWDER;
            case 'E' -> ENDER_PEARL;
            default -> throw new IllegalArgumentException("ingredient " + letter);
        };
    }

    private static Predicate<ItemStack> is(Item item) {
        return stack -> stack.getItem() == item;
    }

    static boolean isRawMeat(ItemStack stack) {
        return RAW_MEAT.contains(stack.getItem());
    }

    static boolean isFood(ItemStack stack) {
        return stack.has(DataComponents.FOOD) && !BAD_FOOD.contains(stack.getItem());
    }

    static int nutrition(ItemStack stack) {
        FoodProperties food = stack.get(DataComponents.FOOD);
        return food == null ? 0 : food.nutrition();
    }

    static boolean isOre(Block block) {
        return block.defaultBlockState().is(ConventionalBlockTags.ORES);
    }

    static boolean isWeapon(ItemStack stack) {
        return stack.is(ItemTags.AXES) || stack.is(ItemTags.SWORDS);
    }

    /** Whether a dropped item is worth a detour. */
    static boolean isWorthPickingUp(ItemStack stack) {
        if (isFood(stack) || Hands.isSpare(stack) || stack.is(ItemTags.COALS) || stack.is(ItemTags.WOOL)) return true;
        for (Want want : values()) if (want.matches.test(stack)) return true;
        return false;
    }
}

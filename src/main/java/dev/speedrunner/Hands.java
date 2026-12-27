package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Set;
import java.util.function.Predicate;

/**
 * The mouse buttons and the hotbar. Everything goes through the crosshair: the bot has to look at a block or a creature
 * within a player's reach before it can click it, and digging takes as long as it does for a player.
 */
final class Hands {
    enum Result { WORKING, DONE, FAILED }

    static final double REACH = 4.5, HIT_REACH = 3;
    /** A player's client waits this long between two blocks. */
    private static final int ROOM = 4, SPARE_ENOUGH = 128;
    private static final int DIG_PAUSE = 5;
    /** After this many ticks without the crosshair on the block, it cannot be reached from here. */
    private static final int PATIENCE = 30;
    private static final double[] SPOTS = {0, 0.38, -0.38};

    /** Blocks it can spare for building. */
    static final Set<net.minecraft.world.item.Item> SPARE = Set.of(Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.DIRT,
            Items.NETHERRACK, Items.STONE, Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.TUFF, Items.BLACKSTONE, Items.BASALT,
            Items.END_STONE, Items.SANDSTONE, Items.NETHER_BRICKS);

    private final BotPlayer bot;
    private Vec3 focus;
    private double[] steady;
    private int placed;
    private double slack;
    private BlockPos digging;
    private float progress;
    private int broken;
    private boolean dugThisTick;
    private int pause, misses;
    private BlockPos lastTarget;
    private boolean using;
    private boolean sneak, blocking;

    Hands(BotPlayer bot) {
        this.bot = bot;
    }

    /** Lets go of whatever was not asked for again last tick. */
    void begin() {
        focus = null;
        sneak = false;
        if (!blocking && bot.isBlocking() || !blocking && bot.isUsingItem() && bot.getUsedItemHand() == InteractionHand.OFF_HAND) bot.stopUsingItem();
        blocking = false;
        if (digging != null && !dugThisTick) release();
        dugThisTick = false;
        if (pause > 0) pause--;
        if (using && !bot.isUsingItem()) using = false;
    }

    Vec3 focus() {
        return focus;
    }

    double slack() {
        return slack;
    }

    boolean wantsToSneak() {
        return sneak;
    }

    boolean isDigging() {
        return digging != null && progress > 0;
    }

    /** For finding out why digging takes long. */
    /** Without the right tool a single block takes very long, but it is getting there. */
    boolean isGettingThrough() {
        return digging != null && progress > 0.25;
    }

    /** Through rock without a pickaxe, which takes many times as long as anything planned for. */
    boolean isDiggingBareHanded() {
        return digging != null && progress > 0.05 && bot.level().getBlockState(digging).requiresCorrectToolForDrops() && !bot.hasCorrectToolForDrops(bot.level().getBlockState(digging));
    }

    int broken() {
        return broken;
    }

    String describe() {
        return digging == null ? "not digging" : String.format("digging %s, %.2f done, holding %s", digging.toShortString(), progress, bot.getMainHandItem());
    }

    void lookAt(Vec3 point, double slack) {
        focus = point;
        this.slack = slack;
    }

    /** How many blocks it has put down so far. */
    int placed() {
        return placed;
    }

    /** Holds the view at exactly this angle, moving the mouse a little every tick. For one tick. */
    void steady(double yaw, double pitch) {
        steady = new double[] {yaw, pitch};
    }

    /** Where {@link #steady} wants to look, or null. */
    double[] steadyView() {
        double[] view = steady;
        steady = null;
        return view;
    }

    /** Puts the held block against this side, if the crosshair is right on it now. */
    boolean extend(BlockPos block, Direction side) {
        BlockHitResult hit = crosshair();
        if (hit.getType() == HitResult.Type.MISS || !hit.getBlockPos().equals(block) || hit.getDirection() != side) return false;
        click(hit);
        boolean there = !bot.level().getBlockState(block.relative(side)).canBeReplaced();
        if (there) placed++;
        return there;
    }

    BlockHitResult crosshair() {
        return ray(bot.getViewVector(1), REACH);
    }

    private BlockHitResult ray(Vec3 way, double length) {
        Vec3 eye = bot.getEyePosition();
        return bot.level().clip(new ClipContext(eye, eye.add(way.scale(length)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, bot));
    }

    /** Whether the crosshair is on this creature, close enough to hit, with nothing in between. */
    boolean crosshairOn(Entity target, double reach) {
        Vec3 eye = bot.getEyePosition(), end = eye.add(bot.getViewVector(1).scale(reach));
        AABB box = target.getBoundingBox();
        Vec3 hit = box.contains(eye) ? eye : box.clip(eye, end).orElse(null);
        if (hit == null) return false;
        BlockHitResult block = bot.level().clip(new ClipContext(eye, hit, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot));
        return block.getType() == HitResult.Type.MISS;
    }

    // Digging

    Result dig(BlockPos pos, Memory memory) {
        ServerLevel level = bot.level();
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || !state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty()) {
            memory.remember(pos.getX(), pos.getY(), pos.getZ(), state);
            return Result.DONE;
        }
        retarget(pos);
        Vec3 point = visiblePoint(pos);
        lookAt(point != null ? point : Vec3.atCenterOf(pos), 1.5);
        BlockHitResult hit = crosshair();
        BlockPos target = hit.getType() == HitResult.Type.MISS ? null : hit.getBlockPos();
        if (target == null || !target.equals(pos) && !(point == null && lookingAt(focus, 4))) {
            return miss(PATIENCE);
        }
        // Something is in the way, like leaves: that goes first.
        BlockState targetState = level.getBlockState(target);
        if (!target.equals(pos) && (targetState.getDestroySpeed(level, target) < 0 || targetState.hasBlockEntity() || miss(PATIENCE * 4) == Result.FAILED)) return Result.FAILED;
        if (target.equals(pos)) misses = 0;
        holdAttack(level, target, targetState, hit.getDirection());
        BlockState now = level.getBlockState(target);
        if (now != targetState) memory.remember(target.getX(), target.getY(), target.getZ(), now);
        return target.equals(pos) && now.isAir() ? Result.DONE : Result.WORKING;
    }

    private void holdAttack(ServerLevel level, BlockPos pos, BlockState state, Direction side) {
        if (!pos.equals(digging)) {
            release();
            if (pause > 0) return;
            select(bestTool(state));
            digging = pos.immutable();
            progress = 0;
            action(Action.START_DESTROY_BLOCK, side);
        }
        dugThisTick = true;
        bot.swing(InteractionHand.MAIN_HAND);
        progress += state.getDestroyProgress(bot, level, pos);
        if (progress < 1) return;
        action(Action.STOP_DESTROY_BLOCK, side);
        if (level.getBlockState(pos) == state) return; // the server does not agree yet
        digging = null;
        broken++;
        pause = progress > 1.9 && state.getDestroyProgress(bot, level, pos) >= 1 ? 0 : DIG_PAUSE;
    }

    private void release() {
        if (digging != null && !bot.level().getBlockState(digging).isAir()) action(Action.ABORT_DESTROY_BLOCK, Direction.UP);
        digging = null;
        progress = 0;
    }

    private void action(Action action, Direction side) {
        bot.gameMode.handleBlockBreakAction(digging, action, side, bot.level().getMaxY(), 0);
    }

    /** Counts a tick without getting anywhere. The next attempt after giving up starts fresh. */
    private Result miss(int patience) {
        if (++misses <= patience) return Result.WORKING;
        misses = 0;
        return Result.FAILED;
    }

    private void retarget(BlockPos pos) {
        if (pos.equals(lastTarget)) return;
        lastTarget = pos.immutable();
        misses = 0;
    }

    private boolean lookingAt(Vec3 point, double degrees) {
        Vec3 way = point.subtract(bot.getEyePosition()).normalize();
        return way.dot(bot.getViewVector(1)) > Math.cos(Math.toRadians(degrees));
    }

    /** A point on the block that can be seen from here, or null. */
    Vec3 visiblePoint(BlockPos pos) {
        Vec3 eye = bot.getEyePosition(), best = null;
        double bestAngle = -2;
        for (Direction side : Direction.values()) {
            Vec3 normal = Vec3.atLowerCornerOf(side.getUnitVec3i());
            Vec3 middle = Vec3.atCenterOf(pos).add(normal.scale(0.45));
            if (eye.subtract(middle).dot(normal) <= 0) continue;
            for (double a : SPOTS) {
                for (double b : SPOTS) {
                    Vec3 point = onFace(middle, side, a, b);
                    BlockHitResult hit = ray(point.subtract(eye).normalize(), REACH);
                    if (hit.getType() == HitResult.Type.MISS || !hit.getBlockPos().equals(pos)) continue;
                    double angle = point.subtract(eye).normalize().dot(bot.getViewVector(1)) - (a != 0 || b != 0 ? 0.02 : 0);
                    if (angle > bestAngle) {
                        bestAngle = angle;
                        best = point;
                    }
                }
            }
        }
        return best;
    }

    private static Vec3 onFace(Vec3 middle, Direction side, double a, double b) {
        return switch (side.getAxis()) {
            case X -> middle.add(0, a, b);
            case Y -> middle.add(a, 0, b);
            case Z -> middle.add(a, b, 0);
        };
    }

    // Placing and using

    /** Puts a block at the position, against any block next to it whose side can be seen from here. */
    Result place(BlockPos pos, Predicate<ItemStack> what, Memory memory) {
        ServerLevel level = bot.level();
        BlockState state = level.getBlockState(pos);
        if (!state.canBeReplaced()) {
            memory.remember(pos.getX(), pos.getY(), pos.getZ(), state);
            return Result.DONE;
        }
        retarget(pos);
        if (!select(what)) return Result.FAILED;
        Vec3 eye = bot.getEyePosition();
        for (Direction way : Direction.values()) {
            BlockPos support = pos.relative(way);
            BlockState supportState = level.getBlockState(support);
            if (supportState.canBeReplaced() || supportState.getShape(level, support).isEmpty()) continue;
            Direction side = way.getOpposite();
            Vec3 normal = Vec3.atLowerCornerOf(side.getUnitVec3i());
            Vec3 middle = Vec3.atCenterOf(support).add(normal.scale(0.499));
            if (eye.subtract(middle).dot(normal) <= 0) continue;
            // A fence is a lot thinner than the block it stands in.
            AABB shape = supportState.getShape(level, support).bounds().move(support).deflate(0.002);
            for (double a : SPOTS) {
                for (double b : SPOTS) {
                    Vec3 face = onFace(middle, side, a, b);
                    Vec3 point = new Vec3(Mth.clamp(face.x, shape.minX, shape.maxX), Mth.clamp(face.y, shape.minY, shape.maxY), Mth.clamp(face.z, shape.minZ, shape.maxZ));
                    BlockHitResult hit = ray(point.subtract(eye).normalize(), REACH);
                    if (hit.getType() == HitResult.Type.MISS || !hit.getBlockPos().equals(support) || hit.getDirection() != side) continue;
                    lookAt(point, 1.5);
                    if (supportState.hasBlockEntity() || supportState.is(BlockTags.BEDS) || supportState.is(net.minecraft.world.level.block.Blocks.CRAFTING_TABLE)) sneak = true;
                    BlockHitResult now = crosshair();
                    if (now.getType() != HitResult.Type.MISS && now.getBlockPos().equals(support) && now.getDirection() == side && (!sneak || bot.isShiftKeyDown())) {
                        click(now);
                    }
                    BlockState after = level.getBlockState(pos);
                    if (!after.canBeReplaced()) {
                        placed++;
                        memory.remember(pos.getX(), pos.getY(), pos.getZ(), after);
                        return Result.DONE;
                    }
                    return miss(PATIENCE * 2);
                }
            }
        }
        return miss(PATIENCE);
    }

    /** Whether a side of something next to this place can be seen, to put a block against. */
    boolean canPlace(BlockPos pos) {
        ServerLevel level = bot.level();
        Vec3 eye = bot.getEyePosition();
        for (Direction way : Direction.values()) {
            BlockPos support = pos.relative(way);
            BlockState state = level.getBlockState(support);
            if (state.canBeReplaced() || state.getShape(level, support).isEmpty()) continue;
            Direction side = way.getOpposite();
            Vec3 normal = Vec3.atLowerCornerOf(side.getUnitVec3i()), middle = Vec3.atCenterOf(support).add(normal.scale(0.499));
            if (eye.subtract(middle).dot(normal) <= 0) continue;
            for (double a : SPOTS) {
                for (double b : SPOTS) {
                    BlockHitResult hit = ray(onFace(middle, side, a, b).subtract(eye).normalize(), REACH);
                    if (hit.getType() != HitResult.Type.MISS && hit.getBlockPos().equals(support) && hit.getDirection() == side) return true;
                }
            }
        }
        return false;
    }

    /** Right-clicks a block, for example to open it. */
    Result interact(BlockPos pos) {
        retarget(pos);
        Vec3 point = visiblePoint(pos);
        if (point == null) return miss(PATIENCE);
        lookAt(point, 2);
        BlockHitResult hit = crosshair();
        if (hit.getType() == HitResult.Type.MISS || !hit.getBlockPos().equals(pos)) return miss(PATIENCE * 2);
        click(hit);
        return Result.DONE;
    }

    /** Right-clicks this very point of a block, when only that can be seen. */
    boolean interact(BlockPos pos, Vec3 point) {
        lookAt(point, 0.4);
        BlockHitResult hit = crosshair();
        if (hit.getType() == HitResult.Type.MISS || !hit.getBlockPos().equals(pos)) return false;
        click(hit);
        return true;
    }

    private void click(BlockHitResult hit) {
        bot.gameMode.useItemOn(bot, bot.level(), bot.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        bot.swing(InteractionHand.MAIN_HAND);
    }

    /** Empties a bucket against this side of a block. */
    Result pour(BlockPos wall, Direction side, Predicate<ItemStack> bucket) {
        retarget(wall);
        if (!select(bucket)) return Result.FAILED;
        Vec3 eye = bot.getEyePosition(), middle = Vec3.atCenterOf(wall).add(Vec3.atLowerCornerOf(side.getUnitVec3i()).scale(0.499));
        for (double a : SPOTS) {
            for (double b : SPOTS) {
                Vec3 point = onFace(middle, side, a, b);
                BlockHitResult hit = ray(point.subtract(eye).normalize(), REACH);
                if (hit.getType() == HitResult.Type.MISS || !hit.getBlockPos().equals(wall) || hit.getDirection() != side) continue;
                lookAt(point, 1);
                BlockHitResult now = crosshair();
                if (now.getType() == HitResult.Type.MISS || !now.getBlockPos().equals(wall) || now.getDirection() != side) return miss(PATIENCE * 2);
                use();
                return Result.DONE;
            }
        }
        return miss(PATIENCE);
    }

    /** Takes up a source of water or lava with an empty bucket. */
    Result scoop(BlockPos source) {
        retarget(source);
        if (!select(Want.BUCKET.matches)) return Result.FAILED;
        Vec3 eye = bot.getEyePosition();
        // The nearest part of it. From above that is straight down.
        lookAt(new Vec3(Mth.clamp(eye.x, source.getX() + 0.2, source.getX() + 0.8), source.getY() + 0.6, Mth.clamp(eye.z, source.getZ() + 0.2, source.getZ() + 0.8)), 1.5);
        Vec3 end = eye.add(bot.getViewVector(1).scale(REACH));
        BlockHitResult hit = bot.level().clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, bot));
        if (hit.getType() == HitResult.Type.MISS || !hit.getBlockPos().equals(source)) return miss(PATIENCE * 2);
        use();
        return Result.DONE;
    }

    /** One right-click in the air, for items that aim by themselves, like buckets. */
    void use() {
        bot.gameMode.useItem(bot, bot.level(), bot.getMainHandItem(), InteractionHand.MAIN_HAND);
        bot.swing(InteractionHand.MAIN_HAND);
    }

    /** Holds the right mouse button, for eating. */
    void holdUse() {
        if (using) return;
        bot.gameMode.useItem(bot, bot.level(), bot.getMainHandItem(), InteractionHand.MAIN_HAND);
        using = bot.isUsingItem();
    }

    /** Holds up the shield for this tick. False without one. */
    boolean block() {
        ItemStack shield = bot.getOffhandItem();
        if (shield.getItem() != Items.SHIELD || bot.getCooldowns().isOnCooldown(shield)) return false;
        blocking = true;
        if (!bot.isUsingItem()) bot.gameMode.useItem(bot, bot.level(), shield, InteractionHand.OFF_HAND);
        return true;
    }

    /** Puts on armor for the places that have none. */
    void equipArmor(boolean bareHead) {
        if (bot.containerMenu != bot.inventoryMenu) return;
        if (bareHead && bot.getItemBySlot(EquipmentSlot.HEAD).is(Items.CARVED_PUMPKIN)) {
            bot.inventoryMenu.clicked(HEAD_SLOT, 0, ContainerInput.QUICK_MOVE, bot);
            return;
        }
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            Equippable armor = bot.getInventory().getItem(slot).get(DataComponents.EQUIPPABLE);
            if (bareHead && bot.getInventory().getItem(slot).is(Items.CARVED_PUMPKIN)) continue;
            if (armor == null || armor.slot().getType() != EquipmentSlot.Type.HUMANOID_ARMOR || !bot.getItemBySlot(armor.slot()).isEmpty()) continue;
            bot.inventoryMenu.clicked(slot < 9 ? 36 + slot : slot, 0, ContainerInput.QUICK_MOVE, bot);
            return;
        }
    }

    /** Of the inventory screen. */
    private static final int HEAD_SLOT = 5;

    /** Puts a shield in the other hand. */
    void equipShield() {
        if (bot.containerMenu != bot.inventoryMenu || !bot.getOffhandItem().isEmpty()) return;
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            if (bot.getInventory().getItem(slot).getItem() != Items.SHIELD) continue;
            bot.inventoryMenu.clicked(slot < 9 ? 36 + slot : slot, Inventory.SLOT_OFFHAND, ContainerInput.SWAP, bot);
            return;
        }
    }

    boolean isUsing() {
        return bot.isUsingItem();
    }

    void hit(Entity target) {
        bot.stopUsingItem();
        bot.attack(target);
        bot.swing(InteractionHand.MAIN_HAND);
    }

    // Items

    /** Takes a matching item in hand, from the inventory if it is not on the hotbar. */
    boolean select(Predicate<ItemStack> what) {
        Inventory inventory = bot.getInventory();
        if (what.test(inventory.getSelectedItem())) return true;
        for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
            if (what.test(inventory.getItem(slot))) return select(slot);
        }
        for (int slot = Inventory.getSelectionSize(); slot < Inventory.INVENTORY_SIZE; slot++) {
            if (!what.test(inventory.getItem(slot))) continue;
            if (bot.containerMenu != bot.inventoryMenu) return false;
            int hotbar = leastUseful(inventory);
            bot.inventoryMenu.clicked(slot, hotbar, ContainerInput.SWAP, bot);
            return select(hotbar);
        }
        return false;
    }

    private boolean select(int slot) {
        if (bot.getInventory().getSelectedSlot() != slot) {
            bot.stopUsingItem();
            bot.getInventory().setSelectedSlot(slot);
        }
        return true;
    }

    private static int leastUseful(Inventory inventory) {
        int result = 8;
        for (int slot = Inventory.getSelectionSize() - 1; slot >= 0; slot--) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) return slot;
            if (!stack.has(DataComponents.TOOL) && !stack.has(DataComponents.FOOD) && !SPARE.contains(stack.getItem())) result = slot;
        }
        return result;
    }

    int count(Predicate<ItemStack> what) {
        int count = 0;
        Inventory inventory = bot.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty() && what.test(stack)) count += stack.getCount();
        }
        return count;
    }

    int spareBlocks() {
        return count(Hands::isSpare);
    }

    /** Makes room when its pockets are nearly full. Otherwise nothing it crafts fits anymore. */
    /** Whatever it can miss most, when there is no room at all for what it makes. */
    boolean makeRoom() {
        Inventory inventory = bot.getInventory();
        if (inventory.getFreeSlot() >= 0) return true;
        int least = -1;
        for (int pass = 0; pass < 3 && least < 0; pass++) {
            for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
                ItemStack stack = inventory.getItem(slot);
                boolean out = pass == 0 ? !Want.isWorthPickingUp(stack) : pass == 1 ? isSpare(stack) : stack.has(DataComponents.FOOD);
                if (out && (least < 0 || stack.getCount() < inventory.getItem(least).getCount())) least = slot;
            }
        }
        if (least < 0) return false;
        bot.drop(inventory.removeItemNoUpdate(least), false, true);
        return true;
    }

    void dropJunk() {
        Inventory inventory = bot.getInventory();
        int free = 0, spare = spareBlocks(), junk = -1;
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) free++;
            else if (!Want.isWorthPickingUp(stack) || isSpare(stack) && spare - stack.getCount() >= SPARE_ENOUGH) junk = slot;
        }
        if (free >= ROOM || junk < 0) return;
        bot.drop(inventory.removeItemNoUpdate(junk), false, true);
    }

    static boolean isSpare(ItemStack stack) {
        return stack.getItem() instanceof BlockItem && SPARE.contains(stack.getItem());
    }

    /** The fastest tool, and the slowest one that is still as fast, so that good tools last. */
    private Predicate<ItemStack> bestTool(BlockState state) {
        ItemStack best = null;
        double bestTicks = Double.MAX_VALUE;
        Inventory inventory = bot.getInventory();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            ItemStack stack = inventory.getItem(slot);
            double ticks = ticks(state, stack);
            if (ticks < bestTicks || ticks == bestTicks && slot == inventory.getSelectedSlot()) {
                bestTicks = ticks;
                best = stack;
            }
        }
        ItemStack tool = best;
        return stack -> stack == tool;
    }

    private static double ticks(BlockState state, ItemStack tool) {
        boolean right = !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state);
        return (right ? 30 : 100) / tool.getDestroySpeed(state);
    }

    /** How long digging a remembered block takes with what is in the inventory, or a negative number when it cannot be dug. */
    double digTicks(char cell) {
        BlockState state = Cells.state(cell);
        float hardness = state.getDestroySpeed(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (hardness < 0 || state.hasBlockEntity()) return -1;
        double best = ticks(state, ItemStack.EMPTY);
        Inventory inventory = bot.getInventory();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty()) best = Math.min(best, ticks(state, stack));
        }
        return Math.ceil(best * hardness);
    }
}

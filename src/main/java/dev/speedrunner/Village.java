package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/** What there is to get in a village, which is much faster than mining it. */
final class Village {
    private Village() {}

    /** Takes everything useful out of a chest. */
    static final class Loot extends Activity {
        private static final int CLICK_INTERVAL = 3;
        private static final double NEXT_TO_IT = 1.2;

        private final BlockPos chest;
        private int nextClick;

        Loot(Brain brain, BlockPos chest) {
            super(brain);
            this.chest = chest;
        }

        @Override
        int limit() {
            return 1200 + chest.distManhattan(brain.bot.blockPosition()) * 10;
        }

        @Override
        State tick() {
            if (brain.bot.containerMenu instanceof ChestMenu menu) {
                brain.walker.legs.stop();
                if (ticks() < nextClick) return State.BUSY;
                nextClick = ticks() + CLICK_INTERVAL;
                for (int slot = 0; slot < menu.getContainer().getContainerSize(); slot++) {
                    ItemStack stack = menu.getSlot(slot).getItem();
                    if (!isUseful(stack)) continue;
                    brain.note("  took " + stack);
                    menu.clicked(slot, 0, ContainerInput.QUICK_MOVE, brain.bot);
                    if (menu.getSlot(slot).hasItem()) break; // no room left
                    return State.BUSY;
                }
                brain.skipAround(chest);
                return State.DONE;
            }
            // Right in front of it, because from farther away there may be a wall in between.
            return switch (brain.walker.go(new Goals.Near(chest, NEXT_TO_IT), true, brain.memory())) {
                case MOVING -> State.BUSY;
                case BLOCKED -> State.FAILED;
                case ARRIVED -> brain.hands.interact(chest) == Hands.Result.FAILED ? State.FAILED : State.BUSY;
            };
        }

        private static boolean isUseful(ItemStack stack) {
            return !stack.isEmpty() && (Want.isWorthPickingUp(stack) || Want.isWeapon(stack) || stack.has(DataComponents.EQUIPPABLE));
        }

        @Override
        void failed() {
            brain.skipAround(chest);
        }

        @Override
        void end() {
            if (brain.bot.containerMenu != brain.bot.inventoryMenu) brain.bot.doCloseContainer();
        }

        @Override
        public String toString() {
            return "loot the chest at " + chest.toShortString();
        }
    }

    /** Kills an iron golem from the top of a pillar, just too high for it to hit back. */
    static final class Golem extends Activity {
        static final int BLOCKS = 3;
        private static final double NEXT_TO_IT = 2.6;
        private static final int GIVE_UP = 400, DROP_TICKS = 30;

        private final UUID id;
        private BlockPos base;
        private int lastHit, waited;
        private Vec3 body;

        Golem(Brain brain, Memory.Sighting golem) {
            super(brain);
            id = golem.id();
        }

        @Override
        int limit() {
            return 2400;
        }

        @Override
        State tick() {
            BotPlayer bot = brain.bot;
            Hands hands = brain.hands;
            if (body != null) {
                hands.lookAt(body, 5);
                return ++waited > DROP_TICKS ? State.DONE : State.BUSY;
            }
            Memory.Sighting last = brain.memory().creatures().get(id);
            if (last == null) return State.FAILED;
            Entity entity = brain.visible(last);
            if (entity instanceof LivingEntity golem && !golem.isAlive()) {
                brain.memory().creatures().remove(id);
                body = golem.position();
                return State.BUSY;
            }
            if (base == null) {
                boolean close = last.pos().distanceTo(bot.position()) < NEXT_TO_IT && entity != null;
                if (close && bot.onGround() && hasRoom(bot.blockPosition())) {
                    base = bot.blockPosition();
                    lastHit = ticks();
                    return State.BUSY;
                }
                // Right next to it, but under a roof or in the air.
                Route.Goal goal = close ? new Goals.Away(bot.position(), 4) : new Goals.Near(BlockPos.containing(last.pos()), NEXT_TO_IT - 0.4);
                return brain.walker.go(goal, false, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
            }
            Vec3 off = bot.position().subtract(Vec3.atBottomCenterOf(base));
            if (off.horizontalDistance() > 0.9 || off.y < -0.5) {
                base = null; // knocked off
                return State.BUSY;
            }
            if (ticks() - lastHit > GIVE_UP) return State.FAILED;
            brain.walker.legs.stay(Vec3.atBottomCenterOf(base));
            if (off.y > BLOCKS - 0.1 && bot.onGround()) {
                hands.select(Want::isWeapon);
                hands.lookAt(last.pos().add(0, 2.3, 0), 2);
                if (entity instanceof LivingEntity golem && brain.fighter.strike(golem)) lastHit = ticks();
                return State.BUSY;
            }
            int next = 0;
            while (next < BLOCKS - 1 && !bot.level().getBlockState(base.above(next)).canBeReplaced()) next++;
            hands.lookAt(Vec3.atBottomCenterOf(base.above(next)), 2);
            if (off.horizontalDistance() < 0.3) brain.walker.legs.jump();
            if (bot.getY() >= base.getY() + next + 1) hands.place(base.above(next), Hands::isSpare, brain.memory());
            return State.BUSY;
        }

        private boolean hasRoom(BlockPos feet) {
            for (int up = 0; up < BLOCKS + 2; up++) {
                if (!brain.bot.level().getBlockState(feet.above(up)).getCollisionShape(brain.bot.level(), feet.above(up)).isEmpty()) return false;
            }
            return !brain.bot.level().getBlockState(feet.below()).getCollisionShape(brain.bot.level(), feet.below()).isEmpty();
        }

        @Override
        void failed() {
            brain.ignore(id);
        }

        @Override
        public String toString() {
            return "kill the iron golem";
        }
    }
}

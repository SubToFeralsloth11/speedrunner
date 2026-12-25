package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/**
 * Waits near the fountain until the dragon sits down on it, and then blows up beds under its head. Every bed takes about a quarter of
 * its health. A block between the bed and itself takes the blast.
 */
final class DragonFight extends Activity {
    private static final double WAITING_PLACE = 9, CLOUD_MARGIN = 2.5, ARRIVED = 26, OUT = 10;
    private static final float HURT = 14;
    private static final BlockPos LIKELY = new BlockPos(0, 0, 10);
    private static final double BED_HEIGHT = 0.55, BEHIND = 0.3;
    /** The head swings round after it landed. */
    private static final int STILL = 5;

    private int blown, still;
    private Vec3 lastHead = Vec3.ZERO;
    private Spot spot;

    /** The bed with its head under the head of the dragon, then the block, then itself, all in a row. */
    private record Spot(BlockPos head, Direction back) {
        BlockPos foot() {
            return head.relative(back);
        }

        BlockPos shield() {
            return head.relative(back, 2);
        }

        BlockPos stand() {
            return head.relative(back, 3);
        }
    }

    DragonFight(Brain brain) {
        super(brain);
    }

    @Override
    int limit() {
        return 60000;
    }

    @Override
    State tick() {
        ServerLevel level = brain.bot.level();
        EnderDragon dragon = level.getDragons().stream().filter(d -> d.dragonDeathTime == 0 && d.isAlive()).findFirst().orElse(null);
        if (ticks() % 100 == 0 && dragon != null) brain.note("  dragon " + Mth.ceil(dragon.getHealth()) + " health, " + dragon.getPhaseManager().getCurrentPhase().getPhase());
        BlockPos middle = ground(BlockPos.ZERO);
        if (brain.bot.position().multiply(1, 0, 1).length() > ARRIVED) return go(new Goals.Near(ground(new BlockPos(9, 0, 0)), 8));
        brain.reach("at the fountain");
        if (dragon == null) return ticks() > 100 ? State.DONE : State.BUSY;
        still = dragon.head.position().distanceTo(lastHead) < 0.15 ? still + 1 : 0;
        lastHead = dragon.head.position();
        boolean sits = dragon.getPhaseManager().getCurrentPhase().isSitting();
        if (!sits && !(spot != null && dragon.head.position().distanceTo(Vec3.atCenterOf(spot.head)) < 6)) {
            spot = null;
            // Its head mostly comes to rest on this side.
            if (dragon.getPhaseManager().getCurrentPhase().getPhase() == EnderDragonPhase.LANDING) {
                go(new Goals.Near(ground(LIKELY), 2));
                return State.BUSY;
            }
            return await(dragon);
        }
        if (brain.count(DragonFight::isBed) == 0 && (spot == null || !isBed(spot))) return strike(dragon);
        if (spot == null && still < STILL) {
            return goToHead(dragon);
        }
        if (spot == null) {
            brain.note(String.format("  its head rests at %.1f %.1f %.1f, itself at %.1f %.1f %.1f", lastHead.x, lastHead.y, lastHead.z, brain.bot.getX(), brain.bot.getY(), brain.bot.getZ()));
            spot = choose(dragon);
            brain.note("  bed at " + (spot == null ? "nowhere" : spot.head.toShortString() + " from " + spot.stand().toShortString()));
            if (spot == null) return strike(dragon);
        }
        return blowUp(dragon);
    }

    private State goToHead(EnderDragon dragon) {
        Vec3 out = dragon.head.position().subtract(dragon.position()).multiply(1, 0, 1).normalize().scale(OUT);
        go(new Goals.Near(ground(BlockPos.containing(out)), 2));
        return State.BUSY;
    }

    static boolean isBed(net.minecraft.world.item.ItemStack stack) {
        return stack.is(net.minecraft.tags.ItemTags.BEDS);
    }

    private boolean isBed(Spot at) {
        return brain.bot.level().getBlockState(at.head).is(BlockTags.BEDS);
    }

    private BlockPos ground(BlockPos at) {
        return brain.bot.level().getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, at);
    }

    private State go(Route.Goal goal) {
        return brain.walker.go(goal, true, brain.memory()) == Walker.Result.BLOCKED ? State.FAILED : State.BUSY;
    }

    /** Out of the purple clouds, eating when it has to. */
    private State await(EnderDragon dragon) {
        for (AreaEffectCloud cloud : brain.bot.level().getEntitiesOfClass(AreaEffectCloud.class, brain.bot.getBoundingBox().inflate(9))) {
            if (cloud.position().distanceTo(brain.bot.position()) < cloud.getRadius() + CLOUD_MARGIN) return go(new Goals.Away(cloud.position(), cloud.getRadius() + CLOUD_MARGIN + 2));
        }
        double far = brain.bot.position().multiply(1, 0, 1).length();
        if (far < WAITING_PLACE - 3 || far > WAITING_PLACE + 4) {
            Vec3 way = brain.bot.position().multiply(1, 0, 1).normalize().scale(WAITING_PLACE);
            return go(new Goals.Near(ground(BlockPos.containing(way)), 2));
        }
        brain.walker.legs.stop();
        var food = brain.bestFood();
        if (food != null && brain.bot.getFoodData().getFoodLevel() < (brain.bot.getHealth() < HURT ? 20 : 14)) {
            brain.hands.select(stack -> stack == food);
            brain.hands.holdUse();
            return State.BUSY;
        }
        brain.hands.lookAt(dragon.position(), 5);
        return State.BUSY;
    }

    private Spot choose(EnderDragon dragon) {
        Vec3 head = dragon.head.position(), outwards = head.subtract(dragon.position()).multiply(1, 0, 1).normalize();
        Spot best = null;
        double bestCost = 1000;
        for (Direction back : Direction.Plane.HORIZONTAL) {
            Vec3 way = Vec3.atLowerCornerOf(back.getUnitVec3i());
            if (way.dot(outwards) < -0.4) continue; // that is under its body
            for (int near = 0; near <= 1; near++) {
                BlockPos under = ground(BlockPos.containing(head.add(way.scale(near))));
                Spot spot = new Spot(under, back);
                double cost = Vec3.atBottomCenterOf(spot.stand()).distanceTo(brain.bot.position()) + near * 2;
                for (BlockPos pos : new BlockPos[] {spot.foot(), spot.shield(), spot.stand()}) cost += Math.abs(ground(pos).getY() - under.getY()) * 6;
                if (cost < bestCost) {
                    bestCost = cost;
                    best = spot;
                }
            }
        }
        return best;
    }

    private State blowUp(EnderDragon dragon) {
        Memory memory = brain.memory();
        ServerLevel level = brain.bot.level();
        Vec3 stand = Vec3.atBottomCenterOf(spot.stand()), way = stand.subtract(brain.bot.position()).multiply(1, 0, 1);
        if (way.length() > 0.35) {
            if (way.length() < 2) brain.walker.legs.stay(stand);
            else return go(new Goals.At(spot.stand()));
            if (way.length() > 0.7) return State.BUSY;
        } else {
            brain.walker.legs.stay(stand);
        }
        if (!isBed(spot)) {
            // What the last one tore out of the ground.
            for (BlockPos floor : new BlockPos[] {spot.shield().below(), spot.foot().below()}) {
                if (level.getBlockState(floor).canBeReplaced()) return of(brain.hands.place(floor, Hands::isSpare, memory));
            }
            if (!level.getBlockState(spot.shield()).isAir()) return of(brain.hands.dig(spot.shield(), memory));
            // It ends up the way it looks.
            float yaw = spot.back.getOpposite().toYRot();
            if (Math.abs(Mth.wrapDegrees(brain.bot.getYRot() - yaw)) > 40) {
                brain.hands.lookAt(brain.bot.getEyePosition().add(Vec3.directionFromRotation(40, yaw)), 4);
                return State.BUSY;
            }
            return of(brain.hands.place(spot.foot(), DragonFight::isBed, memory));
        }
        if (level.getBlockState(spot.shield()).canBeReplaced()) return of(brain.hands.place(spot.shield(), Hands::isSpare, memory));
        // The last one pushed it away. The block only helps from right behind it. And hit again too soon the dragon takes no damage.
        if (way.length() > BEHIND || !brain.bot.onGround() || dragon.hurtTime > 0) return State.BUSY;
        float before = brain.bot.getHealth(), its = dragon.getHealth();
        // Over the block it sees just the far end of the bed.
        if (!brain.hands.interact(spot.head, Vec3.atBottomCenterOf(spot.head).add(0, BED_HEIGHT, 0).subtract(Vec3.atLowerCornerOf(spot.back.getUnitVec3i()).scale(0.2)))) return State.BUSY;
        if (!isBed(spot)) {
            blown++;
            brain.note(String.format("  bed %d took %.0f, %.0f left, and %.0f from itself, %.0f left", blown, its - dragon.getHealth(), dragon.getHealth(), before - brain.bot.getHealth(), brain.bot.getHealth()));
        }
        return State.BUSY;
    }

    private State of(Hands.Result result) {
        if (result == Hands.Result.FAILED) spot = null;
        return State.BUSY;
    }

    /** Without beds it still has its axe. */
    private State strike(EnderDragon dragon) {
        Vec3 head = dragon.head.getBoundingBox().getCenter(), way = head.subtract(brain.bot.position()).multiply(1, 0, 1);
        brain.hands.select(Want::isWeapon);
        brain.hands.lookAt(head, 3);
        if (way.length() > 2.6) return go(new Goals.Near(ground(BlockPos.containing(head.subtract(way.normalize().scale(2.2)))), 1));
        brain.walker.legs.stop();
        if (brain.bot.getAttackStrengthScale(0.5f) > 0.95 && brain.hands.crosshairOn(dragon.head, Hands.HIT_REACH)) brain.hands.hit(dragon.head);
        return State.BUSY;
    }

    @Override
    public String toString() {
        return "fight the dragon";
    }
}

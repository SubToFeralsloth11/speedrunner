package dev.speedrunner;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase;
import net.minecraft.world.entity.projectile.hurtingprojectile.DragonFireball;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Waits near the fountain until the dragon sits down on it, and then blows up beds under its head. Every bed takes about a quarter of
 * its health. A block between the bed and itself takes the blast.
 */
final class DragonFight extends Activity {
    private static final double WAITING_PLACE = 9, CLOUD_MARGIN = 2.5, ARRIVED = 26, ISLAND = 70, FIREBALL_RANGE = 40, FIREBALL_MISSES = 8, AWAY = 20, ROUND = 12.5, OUT = 10, BESIDE = 9;
    private static final float HURT = 18, LOW = 10, FIT = 14;
    /** The towers are much higher than the ground. */
    private static final int HIGHEST = 62, LOWEST = 52;
    private static final BlockPos LIKELY = new BlockPos(0, 0, 10);
    private static final double BED_HEIGHT = 0.55, BEHIND = 0.3;
    /** The head swings round after it landed. */
    private static final int STILL = 5;

    private final Crystals crystals;
    private boolean arrived, seen;
    private Stronghold.StepIn home;
    private Vec3 fleeing;
    private int fleeingSince;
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
        crystals = new Crystals(brain);
    }

    @Override
    int limit() {
        return 60000;
    }

    @Override
    State tick() {
        ServerLevel level = brain.bot.level();
        brain.walker.clouds(level.getEntitiesOfClass(AreaEffectCloud.class, brain.bot.getBoundingBox().inflate(40)));
        EnderDragon dragon = level.getDragons().stream().filter(d -> d.dragonDeathTime == 0 && d.isAlive()).findFirst().orElse(null);
        if (ticks() % 100 == 0 && dragon != null) brain.note("  dragon " + Mth.ceil(dragon.getHealth()) + " health, " + dragon.getPhaseManager().getCurrentPhase().getPhase());
        // It may also be under the island.
        if (brain.bot.position().multiply(1, 0, 1).length() > (arrived ? ISLAND : ARRIVED + 1) || brain.bot.getY() < LOWEST) return go(new Goals.Near(new BlockPos((int) ARRIVED - 6, HIGHEST, 0), 7));
        arrived = true;
        brain.reach("at the fountain");
        if (dragon == null) {
            if (seen) brain.reach("dragon is dead");
            BlockPos portal = seen ? portal() : null;
            if (portal == null) return ticks() > 100 && !seen ? State.DONE : await();
            if (home == null) home = new Stronghold.StepIn(brain, portal);
            return home.tick();
        }
        seen = true;
        still = dragon.head.position().distanceTo(lastHead) < 0.15 ? still + 1 : 0;
        lastHead = dragon.head.position();
        boolean sits = dragon.getPhaseManager().getCurrentPhase().isSitting();
        if (!sits && !(spot != null && dragon.head.position().distanceTo(Vec3.atCenterOf(spot.head)) < 6)) {
            spot = null;
            // Its head mostly comes to rest on this side.
            if (dragon.getPhaseManager().getCurrentPhase().getPhase() == EnderDragonPhase.LANDING && !crystals.any()) {
                go(new Goals.Near(ground(LIKELY), 2));
                return State.BUSY;
            }
            return await(dragon);
        }
        boolean flames = dragon.getPhaseManager().getCurrentPhase().getPhase() == EnderDragonPhase.SITTING_FLAMING;
        boolean almost = spot != null && isBed(spot) && brain.bot.position().distanceTo(Vec3.atBottomCenterOf(spot.stand())) < 1.2;
        if (flames && !almost) {
            spot = null;
            return brain.bot.getHealth() >= FIT && !crystals.any() ? beside(dragon) : await(dragon);
        }
        // Between a bed and its claws it can lose half its health. And while there are crystals it heals right away.
        if (!almost && (brain.bot.getHealth() < FIT || crystals.any())) {
            spot = null;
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

    /** The way home opens in the fountain when the dragon is dead. */
    private BlockPos portal() {
        int height = ground(new BlockPos(4, 0, 0)).getY();
        for (BlockPos pos : BlockPos.betweenClosed(-2, height - 3, -2, 2, height + 3, 2)) {
            if (brain.bot.level().getBlockState(pos).is(Blocks.END_PORTAL) && (Math.abs(pos.getX()) == 2 || Math.abs(pos.getZ()) == 2)) return pos.immutable();
        }
        return null;
    }

    private State await() {
        brain.walker.legs.stop();
        return State.BUSY;
    }

    /** While it breathes fire: close by, but to the side of it, for when it stops. */
    private State beside(EnderDragon dragon) {
        if (inCloud()) return State.BUSY;
        Vec3 head = dragon.head.position().multiply(1, 0, 1), out = head.normalize(), side = new Vec3(-out.z, 0, out.x);
        if (side.dot(brain.bot.position().subtract(head)) < 0) side = side.scale(-1);
        go(new Goals.Near(ground(BlockPos.containing(head.add(side.scale(BESIDE)).add(out.scale(2)))), 1.5));
        brain.hands.lookAt(dragon.head.position(), 5);
        return State.BUSY;
    }

    /** Gets away from the purple clouds, and from the fireballs that make them before they are there. */
    private boolean inCloud() {
        Vec3 me = brain.bot.position();
        List<Vec3> middles = new ArrayList<>();
        List<Double> sizes = new ArrayList<>();
        boolean danger = false;
        for (DragonFireball ball : brain.bot.level().getEntitiesOfClass(DragonFireball.class, brain.bot.getBoundingBox().inflate(FIREBALL_RANGE))) {
            Vec3 speed = ball.getDeltaMovement(), way = me.subtract(ball.position());
            if (speed.lengthSqr() < 1e-4 || speed.dot(way) <= 0) continue;
            Vec3 lands = ball.position().add(speed.normalize().scale(speed.normalize().dot(way)));
            if (lands.distanceTo(me) > FIREBALL_MISSES) continue;
            middles.add(lands);
            sizes.add(FIREBALL_MISSES);
            danger = true;
        }
        for (AreaEffectCloud cloud : brain.bot.level().getEntitiesOfClass(AreaEffectCloud.class, brain.bot.getBoundingBox().inflate(20))) {
            if (Math.abs(cloud.getY() - me.y) > 4) continue;
            middles.add(cloud.position());
            sizes.add(cloud.getRadius() + CLOUD_MARGIN);
            danger |= cloud.position().subtract(me).horizontalDistance() < cloud.getRadius() + CLOUD_MARGIN;
        }
        if (!danger) {
            fleeing = null;
            return false;
        }
        // The same way for a moment, because back and forth it never gets out.
        if (fleeing == null || ticks() - fleeingSince > 14 || !canRun(fleeing)) {
            fleeing = null;
            double least = Double.MAX_VALUE;
            for (int i = 0; i < 24; i++) {
                Vec3 way = Vec3.directionFromRotation(0, i * 15);
                double far = 0.5;
                while (far < 24 && isIn(me.add(way.scale(far)), middles, sizes)) far += 0.5;
                if (far < least && canRun(way)) {
                    least = far;
                    fleeing = way;
                }
            }
            fleeingSince = ticks();
        }
        if (fleeing == null) {
            go(new Goals.Away(middles.getFirst(), sizes.getFirst() + 2));
            return true;
        }
        Vec3 there = me.add(fleeing.scale(2));
        brain.walker.stop();
        brain.walker.legs.push(fleeing, true, ground(BlockPos.containing(me.add(fleeing))).getY() > me.y + 0.6);
        brain.hands.lookAt(there.add(0, 1.2, 0), 10);
        return true;
    }

    private static boolean isIn(Vec3 place, List<Vec3> middles, List<Double> sizes) {
        for (int i = 0; i < middles.size(); i++) if (middles.get(i).subtract(place).horizontalDistance() < sizes.get(i)) return true;
        return false;
    }

    /** Whether there is ground to run on that way, without a drop or a wall. */
    private boolean canRun(Vec3 way) {
        double height = brain.bot.getY();
        for (int far = 1; far <= 4; far++) {
            Vec3 there = brain.bot.position().add(way.scale(far));
            int next = ground(BlockPos.containing(there)).getY();
            if (next - height > 1.3 || height - next > 3 || there.horizontalDistance() < 4.5) return false;
            height = next;
        }
        return true;
    }

    /** Not through the dragon, but in a circle around it. */
    private State goRound(BlockPos place) {
        Vec3 me = brain.bot.position(), there = Vec3.atBottomCenterOf(place);
        double from = Math.atan2(me.z, me.x), turn = Mth.wrapDegrees(Math.toDegrees(Math.atan2(there.z, there.x) - from));
        if (Math.abs(turn) < 30) return go(new Goals.At(place));
        double next = from + Math.toRadians(Math.copySign(Math.min(45, Math.abs(turn)), turn));
        return go(new Goals.Near(ground(BlockPos.containing(ROUND * Math.cos(next), 0, ROUND * Math.sin(next))), 1.5));
    }

    private State goToHead(EnderDragon dragon) {
        Vec3 out = dragon.head.position().subtract(dragon.position()).multiply(1, 0, 1).normalize().scale(OUT);
        goRound(ground(BlockPos.containing(out)));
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
        if (brain.walker.go(goal, true, brain.memory()) == Walker.Result.BLOCKED) brain.walker.stop(); // a cloud may be there for a while
        return State.BUSY;
    }

    /** Out of the purple clouds, eating when it has to. */
    private State await(EnderDragon dragon) {
        if (inCloud()) return State.BUSY;
        boolean sits = dragon.getPhaseManager().getCurrentPhase().isSitting();
        var food = brain.bestFood();
        if (brain.bot.getHealth() < FIT && food != null && brain.bot.getFoodData().getFoodLevel() < 20 && (!sits || brain.bot.distanceTo(dragon) > AWAY - 3)) {
            brain.walker.legs.stop();
            brain.hands.select(stack -> stack == food);
            brain.hands.holdUse();
            return State.BUSY;
        }
        if (brain.bot.getHealth() > LOW && dragon.getPhaseManager().getCurrentPhase().getPhase() != EnderDragonPhase.LANDING_APPROACH && crystals.tick(sits || dragon.getPhaseManager().getCurrentPhase().getPhase() == EnderDragonPhase.LANDING)) return State.BUSY;
        double far = brain.bot.position().multiply(1, 0, 1).length();
        double place = sits ? AWAY : WAITING_PLACE;
        if (far < place - 3 || far > place + 4) {
            Vec3 way = brain.bot.position().multiply(1, 0, 1).normalize().scale(place);
            return go(new Goals.Near(ground(BlockPos.containing(way)), 2));
        }
        brain.walker.legs.stop();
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
            else return goRound(spot.stand());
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

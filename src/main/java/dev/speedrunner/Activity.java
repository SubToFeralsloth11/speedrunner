package dev.speedrunner;

/** Something the bot is busy with. Ticked until it says it is done or cannot be done. */
abstract class Activity {
    enum State { BUSY, DONE, FAILED }

    final Brain brain;
    private int ticks;

    Activity(Brain brain) {
        this.brain = brain;
    }

    final State run() {
        if (!brain.hands.isDiggingBareHanded()) ticks++;
        return ticks > limit() ? State.FAILED : tick();
    }

    final int ticks() {
        return ticks;
    }

    /** Gives up after this many ticks. */
    int limit() {
        return 600;
    }

    /** Getting away is all that counts: it does not stop to fight or to hold up its shield. */
    boolean runsAway() {
        return false;
    }

    abstract State tick();

    /** Called when it did not work out. */
    void failed() {}

    /** Called when it ends for any reason, also when something more important comes up. */
    void end() {}
}

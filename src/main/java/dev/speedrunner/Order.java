package dev.speedrunner;

import java.util.function.Consumer;
import java.util.function.Supplier;

/** Something the player asked for. It goes before the run, and the player hears how it ended. */
final class Order {
    private static final int MOST_TICKS = 48_000, MOST_FAILURES = 40;

    private final String name;
    /** The next thing to do for it, or null when there is nothing left to do. */
    private final Supplier<Activity> steps;
    private final Consumer<String> tell;
    /** Whether it only takes one activity, instead of going on until the steps run out. */
    private final boolean once;
    private int start = -1, failures;
    private boolean over;

    Order(String name, boolean once, Supplier<Activity> steps, Consumer<String> tell) {
        this.name = name;
        this.once = once;
        this.steps = steps;
        this.tell = tell;
    }

    /** Null when it is over. */
    Activity next(int tick) {
        if (over) return null;
        if (start < 0) start = tick;
        if (tick - start > MOST_TICKS) return end("gave up on " + name + ", it took too long");
        Activity next = steps.get();
        return next != null ? next : end("finished " + name);
    }

    void ended(Activity.State state) {
        if (state == Activity.State.DONE && once) end("finished " + name);
        else if (state == Activity.State.FAILED && (once || ++failures >= MOST_FAILURES)) end("could not do " + name);
    }

    void died() {
        end("died during " + name);
    }

    private Activity end(String how) {
        if (!over) tell.accept("The speedrunner " + how);
        over = true;
        return null;
    }
}

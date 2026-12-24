package dev.speedrunner;

import java.util.Locale;

/**
 * What can be asked for with /speedrunner action. Something is only marked as working once a test has shown the bot doing it.
 */
enum Action {
    WOOD(State.WORKS, "chops down trees for 4 logs"),
    STONE(State.WORKS, "digs up 8 cobblestone"),
    CRAFT(State.WORKS, "makes a stone pickaxe, and gets what is missing for it"),
    IRON(State.WORKS, "mines 3 raw iron"),
    SMELT(State.WORKS, "smelts 3 iron ingots, and gets what is missing for it"),
    SHIELD(State.WORKS, "makes a shield"),
    IRON_ARMOR(State.UNRELIABLE, "full iron armor. It works with 24 iron ore in sight, but he hasn't found that much by himself in a normal world. He can try"),
    WATER_BUCKET(State.WORKS, "makes a bucket and fills it with water"),
    CLUTCH(State.WORKS, "falls from high up and lands in his own water bucket"),
    HUNT(State.WORKS, "gets meat from an animal"),
    EAT(State.WORKS, "eats, if he has food and is hungry"),
    FIGHT(State.WORKS, "fights the nearest monster he has seen"),
    EXPLORE(State.WORKS, "looks for new places"),
    RUN(State.WORKS, "goes back to his own run, which is the early game so far"),

    NETHER_PORTAL(State.UNRELIABLE, "casts a portal from lava and water, lights it and goes in. Not tested enough yet"),
    BLAZE_RODS(State.NOT_BUILT, "finding a fortress and killing blazes"),
    ENDER_PEARLS(State.NOT_BUILT, "getting ender pearls"),
    STRONGHOLD(State.NOT_BUILT, "finding the stronghold and opening the End portal"),
    DRAGON(State.NOT_BUILT, "the End dragon fight. He can go to the End if cheats are on, but he can't fight the dragon yet");

    enum State {
        WORKS,
        /** Built, but it did not work out in a normal world yet. The bot tries, with a warning. */
        UNRELIABLE,
        NOT_BUILT
    }

    final State state;
    final String description;

    Action(State state, String description) {
        this.state = state;
        this.description = description;
    }

    boolean works() {
        return state == State.WORKS;
    }

    String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Null when there is no such action. */
    static Action find(String id) {
        for (Action action : values()) if (action.id().equals(id)) return action;
        return null;
    }
}

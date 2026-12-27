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
    GOD_BRIDGE(State.WORKS, "builds a straight bridge of 16 blocks the way he looks, walking backwards without sneaking"),
    HUNT(State.WORKS, "gets meat from an animal"),
    EAT(State.WORKS, "eats, if he has food and is hungry"),
    FIGHT(State.WORKS, "fights the nearest monster he has seen"),
    EXPLORE(State.WORKS, "looks for new places"),
    RUN(State.WORKS, "goes back to his own run, up to the ender pearls so far"),

    NETHER_PORTAL(State.UNRELIABLE, "casts a Nether portal from lava and water, and goes in. It works with lava nearby, but finding lava can take him very long. He can try"),
    BLAZE_RODS(State.UNRELIABLE, "kills blazes in a Nether fortress for the rods he needs. He builds a cage around their spawner first. He gets all 6 in about one of three tries. He can try"),
    ENDER_PEARLS(State.UNRELIABLE, "hunts endermen for 11 ender pearls from under a small roof. In practice he got all 11 in 8 of 40 tries. He can try"),
    STRONGHOLD(State.UNRELIABLE, "opens the End portal, after fetching beds, a pumpkin and snowballs for the dragon. It works in the world he practises in, if he has blaze rods and ender pearls or eyes of ender. In other worlds he can't find the stronghold yet"),
    DRAGON(State.UNRELIABLE, "goes to the End, if cheats are on, and fights the dragon. Give him about 6 beds, 48 snowballs, food, cobblestone and iron armor first, and best a carved pumpkin to wear. He wins about 1 in 15 fights");

    enum State {
        WORKS,
        /** Built, but it does not work out most of the time or in every world yet. The bot tries, with a warning. */
        UNRELIABLE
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

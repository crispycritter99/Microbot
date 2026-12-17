package net.runelite.client.plugins.microbot.pohconstruction;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigInformation;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("pohConstruction")
@ConfigInformation("Start inside your own house with building mode on, the appropriate room, " +
        "a hired butler or demon butler, coins, hammer and saw. For mythical capes, bring the cape. " +
        "Keep the chosen planks in your bank. Start near the furniture hotspot.")
public interface PohConstructionConfig extends Config {
    enum Method {
        MYTHICAL_CAPE, GNOME_BENCH
    }

    enum Load {
        EIGHTEEN(18), TWENTY_FOUR(24);

        public final int amount;

        Load(int amount) {
            this.amount = amount;
        }
    }

    @ConfigItem(keyName = "method", name = "Furniture", description = "Quest hall mythical cape or superior garden gnome bench", position = 0)
    default Method method() {
        return Method.MYTHICAL_CAPE;
    }

    @ConfigItem(keyName = "load", name = "Planks per trip", description = "Use 18 for a regular butler or 24 for a demon butler", position = 1)
    default Load load() {
        return Load.TWENTY_FOUR;
    }
}

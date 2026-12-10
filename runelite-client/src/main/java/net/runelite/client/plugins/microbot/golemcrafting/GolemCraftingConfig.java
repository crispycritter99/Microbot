package net.runelite.client.plugins.microbot.golemcrafting;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("golemcrafting")
public interface GolemCraftingConfig extends Config {

    @ConfigItem(
            keyName = "useSunstoneMonolith",
            name = "Use sunstone monolith",
            description = "Mine the slower, non-depleting monolith instead of sunstone rocks",
            position = 0
    )
    default boolean useSunstoneMonolith() {
        return false;
    }
}

package net.runelite.client.plugins.microbot.pohconstruction;

import com.google.inject.Provides;
import javax.inject.Inject;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.microbot.PluginConstants;

@PluginDescriptor(
        name = "POH Construction",
        description = "Build and remove mythical capes or gnome benches with servant refills",
        tags = {"construction", "poh", "gnome", "mythical cape"},
        version = "1.0.0",
        minClientVersion = "1.9.8",
        enabledByDefault = PluginConstants.DEFAULT_ENABLED,
        isExternal = PluginConstants.IS_EXTERNAL
)
public class PohConstructionPlugin extends Plugin {
    @Inject
    private PohConstructionScript script;

    @Provides
    PohConstructionConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(PohConstructionConfig.class);
    }

    @Override
    protected void startUp() {
        script.run();
    }

    @Override
    protected void shutDown() {
        script.shutdown();
    }
}

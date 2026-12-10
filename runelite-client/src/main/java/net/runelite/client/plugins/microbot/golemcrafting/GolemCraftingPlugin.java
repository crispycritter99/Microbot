package net.runelite.client.plugins.microbot.golemcrafting;

import com.google.inject.Provides;
import javax.inject.Inject;
import net.runelite.api.Client;
import net.runelite.api.events.GameTick;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;

import java.awt.AWTException;

@PluginDescriptor(
        name = PluginDescriptor.Default + "Golem Crafting",
        description = "Crafts Sunstone Golems at Wyrmscraig",
        tags = {"microbot", "crafting", "golem", "wyrmscraig"},
        enabledByDefault = false
)
public class GolemCraftingPlugin extends Plugin {

    private static final int[] SIDE_STATE_VARBITS = {
            VarbitID.GOLEM_CRAFTING_STATION_1_NORTH,
            VarbitID.GOLEM_CRAFTING_STATION_1_EAST,
            VarbitID.GOLEM_CRAFTING_STATION_1_SOUTH,
            VarbitID.GOLEM_CRAFTING_STATION_1_WEST,
            VarbitID.GOLEM_CRAFTING_STATION_2_NORTH,
            VarbitID.GOLEM_CRAFTING_STATION_2_EAST,
            VarbitID.GOLEM_CRAFTING_STATION_2_SOUTH,
            VarbitID.GOLEM_CRAFTING_STATION_2_WEST
    };

    private static final int[] SIDE_PROGRESS_VARBITS = {
            VarbitID.GOLEM_1_NORTH_PROGRESS,
            VarbitID.GOLEM_1_EAST_PROGRESS,
            VarbitID.GOLEM_1_SOUTH_PROGRESS,
            VarbitID.GOLEM_1_WEST_PROGRESS,
            VarbitID.GOLEM_2_NORTH_PROGRESS,
            VarbitID.GOLEM_2_EAST_PROGRESS,
            VarbitID.GOLEM_2_SOUTH_PROGRESS,
            VarbitID.GOLEM_2_WEST_PROGRESS
    };

    @Inject
    private Client client;

    @Inject
    private GolemCraftingConfig config;

    @Inject
    private GolemCraftingScript script;

    @Provides
    GolemCraftingConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(GolemCraftingConfig.class);
    }

    @Override
    protected void startUp() throws AWTException {
        script.run(config);
    }

    @Override
    protected void shutDown() {
        script.shutdown();
    }

    @Subscribe
    public void onGameTick(GameTick event) {
        if (client == null || client.getLocalPlayer() == null) {
            return;
        }
        int[] sideStates = readVarbits(SIDE_STATE_VARBITS);
        int[] sideProgress = readVarbits(SIDE_PROGRESS_VARBITS);
        GolemCraftingObservation observation = new GolemCraftingObservation(
                client.getTickCount(),
                client.getVarbitValue(VarbitID.GOLEM_CRAFTING_STATION_1),
                client.getVarbitValue(VarbitID.GOLEM_CRAFTING_STATION_2),
                client.getVarbitValue(VarbitID.GOLEM_CRAFTING_COUNT),
                sideStates,
                sideProgress
        );
        script.updateObservation(observation);
    }

    private int[] readVarbits(int[] varbitIds) {
        int[] values = new int[varbitIds.length];
        for (int i = 0; i < varbitIds.length; i++) {
            values[i] = client.getVarbitValue(varbitIds[i]);
        }
        return values;
    }
}

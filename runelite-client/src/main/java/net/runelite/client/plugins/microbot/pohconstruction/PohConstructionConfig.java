package net.runelite.client.plugins.microbot.pohconstruction;

import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.ObjectID;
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
        MYTHICAL_CAPE(
                ItemID.PLANK_TEAK, 3, "Teak plank", "Mythical cape", ItemID.MYTHICAL_CAPE,
                new int[]{ObjectID.POH_HALL2_4},
                new int[]{ObjectID.POH_MOUNTED_MYTHICALCAPE}),
        GNOME_BENCH(
                ItemID.PLANK_MAHOGANY, 6, "Mahogany plank", "Gnome bench", -1,
                new int[]{
                        ObjectID.POH_SUPERIOR_GARDEN_HOTSPOT_SEATING_A_LEFT,
                        ObjectID.POH_SUPERIOR_GARDEN_HOTSPOT_SEATING_A_RIGHT,
                        ObjectID.POH_SUPERIOR_GARDEN_HOTSPOT_SEATING_B_LEFT,
                        ObjectID.POH_SUPERIOR_GARDEN_HOTSPOT_SEATING_B_RIGHT
                },
                new int[]{
                        ObjectID.POH_GARDEN_BENCH_GNOME_LEFT, ObjectID.POH_GARDEN_BENCH_GNOME_RIGHT,
                        ObjectID.POH_INVISIBLE_GARDEN_BENCH_GNOME_LEFT, ObjectID.POH_INVISIBLE_GARDEN_BENCH_GNOME_RIGHT
                });

        final int plankId;
        final int planksPerBuild;
        final String plankName;
        final String furnitureName;
        final int requiredItemId;
        final int[] spotIds;
        final int[] builtIds;

        Method(int plankId, int planksPerBuild, String plankName, String furnitureName,
               int requiredItemId, int[] spotIds, int[] builtIds) {
            this.plankId = plankId;
            this.planksPerBuild = planksPerBuild;
            this.plankName = plankName;
            this.furnitureName = furnitureName;
            this.requiredItemId = requiredItemId;
            this.spotIds = spotIds;
            this.builtIds = builtIds;
        }

        boolean requiresItem() {
            return requiredItemId >= 0;
        }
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

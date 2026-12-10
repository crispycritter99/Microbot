package net.runelite.client.plugins.microbot.golemcrafting;

/** Immutable varbit snapshot captured on the client thread once per game tick. */
public final class GolemCraftingObservation {

    public enum Side {
        NORTH,
        EAST,
        SOUTH,
        WEST
    }

    private final int tick;
    private final int stationOneProgress;
    private final int stationTwoProgress;
    private final int completedCount;
    private final int[] sideStates;
    private final int[] sideProgress;

    public GolemCraftingObservation(int tick, int stationOneProgress, int stationTwoProgress,
                                    int completedCount, int[] sideStates, int[] sideProgress) {
        if (sideStates == null || sideStates.length != 8 || sideProgress == null || sideProgress.length != 8) {
            throw new IllegalArgumentException("Expected four side values for each of two stations");
        }
        this.tick = tick;
        this.stationOneProgress = stationOneProgress;
        this.stationTwoProgress = stationTwoProgress;
        this.completedCount = completedCount;
        this.sideStates = sideStates.clone();
        this.sideProgress = sideProgress.clone();
    }

    public int getTick() {
        return tick;
    }

    public int getCompletedCount() {
        return completedCount;
    }

    public int getStationProgress(int station) {
        return station == 1 ? stationOneProgress : stationTwoProgress;
    }

    public boolean isSideDone(int station, Side side) {
        return sideStates[index(station, side)] != 0;
    }

    public int getSideProgress(int station, Side side) {
        return sideProgress[index(station, side)];
    }

    private int index(int station, Side side) {
        if (station != 1 && station != 2) {
            throw new IllegalArgumentException("Station must be 1 or 2");
        }
        return (station - 1) * 4 + side.ordinal();
    }
}

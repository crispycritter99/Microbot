package net.runelite.client.plugins.microbot.golemcrafting;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ObjectID;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.api.tileobject.models.Rs2TileObjectModel;
import net.runelite.client.plugins.microbot.statemachine.StateMachineScript;
import net.runelite.client.plugins.microbot.statemachine.Transition;
import net.runelite.client.plugins.microbot.util.equipment.Rs2Equipment;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;
import net.runelite.client.plugins.microbot.util.walker.WalkerState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Automation loop for Wyrmscraig Sunstone Golem Crafting. */
@Slf4j
public class GolemCraftingScript extends StateMachineScript<GolemCraftingScript.State> {

    private static final int STATION_1 = 1;
    private static final int STATION_2 = 2;
    private static final int SUNSTONE_PER_GOLEM = 5;
    private static final int CORE_BATCH_SIZE = 5;
    private static final int SHAPE_RETRY_TICKS = 24;
    private static final int ITEM_ACTION_RETRY_TICKS = 4;
    private static final int STATION_RESPAWN_DELAY_TICKS = 10;

    private static final int[] CHISEL_IDS = {ItemID.CHISEL, ItemID.JEWELLERS_CHISEL};
    private static final int[] HAMMER_IDS = {ItemID.HAMMER, ItemID.IMCANDO_HAMMER, ItemID.IMCANDO_HAMMER_OFFHAND};
    private static final int[] FUR_IDS = {
            ItemID.HUNTINGBEAST_POLAR_FUR,
            ItemID.HUNTINGBEAST_WOODLAND_FUR,
            ItemID.HUNTINGBEAST_JUNGLE_FUR,
            ItemID.HUNTINGBEAST_DESERT_FUR,
            ItemID.HUNTING_FENNECFOX_FUR,
            ItemID.HUNTING_FUR_JAGUAR_PERFECT,
            ItemID.HUNTING_FUR_LEOPARD_PERFECT,
            ItemID.HUNTING_FUR_TIGER_PERFECT,
            ItemID.HUNTING_ANTELOPESUN_FUR,
            ItemID.HUNTING_ANTELOPEMOON_FUR,
            ItemID.HUNTINGBEAST_SPEEDY_FUR,
            ItemID.HUNTINGBEAST_SILENT_FUR,
            ItemID.HUNTINGBEAST_SPEEDY2_FUR,
            ItemID.GOAT_PIT_FUR
    };
    private static final int[] FUR_POUCH_IDS = {
            ItemID.HG_FURPOUCH_SMALL,
            ItemID.HG_FURPOUCH_MED,
            ItemID.HG_FURPOUCH_LARGE,
            ItemID.HG_FURPOUCH_SMALL_OPEN,
            ItemID.HG_FURPOUCH_MED_OPEN,
            ItemID.HG_FURPOUCH_LARGE_OPEN
    };

    private static final WorldPoint[] GOLEM_TILES = {
            new WorldPoint(2596, 2257, 0),
            new WorldPoint(2595, 2253, 0)
    };
    private static final GolemCraftingObservation.Side[] SIDES = GolemCraftingObservation.Side.values();
    private static final Set<Integer> GOLEM_STATION_IDS = Set.of(62351, 62352);

    enum State {
        OBSERVE,
        VALIDATE_SETUP,
        MINE_SUNSTONE,
        PREPARE_CORES,
        SELECT_STATION,
        SHAPE_GOLEM,
        INSERT_CORE,
        VERIFY_COMPLETION,
        PAUSED
    }

    private GolemCraftingConfig config;
    private volatile GolemCraftingObservation observation;
    private volatile boolean resumeRequested;
    private volatile boolean pauseRequested;

    private int activeStation;
    private int pendingStation;
    private int stationToStart;
    private GolemCraftingObservation.Side stationStartSide;
    private GolemCraftingObservation.Side pendingSide;
    private int pendingSideProgress;
    private int pendingProgressTick;
    private int lastIssuedActionTick = -1;
    private int itemActionStartTick = -1;
    private int expectedSunstoneCount;
    private int expectedCoreCount;
    private int coreBatchTarget;
    private int expectedCompletionCount;
    private int insertRetries;
    private final int[] stationCooldownUntilTick = {-1, -1};
    private boolean coreActionPending;
    private boolean miningActionPending;
    private boolean monolithInteractionStarted;
    private boolean startActionPending;
    private boolean insertActionPending;
    private boolean bulkMiningComplete;

    @Override
    protected State initialState() {
        return State.OBSERVE;
    }

    @Override
    protected List<Transition<State>> defineTransitions() {
        return List.of(
                Transition.<State>from(State.OBSERVE)
                        .when(() -> observation != null, "observationAvailable")
                        .because("Game-tick varbits are available")
                        .goTo(State.VALIDATE_SETUP),
                Transition.<State>from(State.VALIDATE_SETUP)
                        .when(this::hasActiveGolem, "hasActiveGolem()")
                        .because("Resume the unfinished golem already at a station")
                        .goTo(State.SELECT_STATION),
                Transition.<State>from(State.VALIDATE_SETUP)
                        .when(() -> setupIsValid(), "setupIsValid()")
                        .because("Tools and Hunter fur are available")
                        .goTo(State.MINE_SUNSTONE),
                Transition.<State>from(State.MINE_SUNSTONE)
                        .when(() -> hasMaterialsForOneGolem()
                                && (bulkMiningComplete || isInventoryFull()),
                                "hasMaterialsForOneGolem() && (bulkMiningComplete || isInventoryFull())")
                        .because("Initial inventory is full or the reserved sunstone stock is ready")
                        .goTo(State.PREPARE_CORES),
                Transition.<State>from(State.PREPARE_CORES)
                        .when(() -> !Rs2Player.isAnimating() && hasPreparedCoreBatch(), "hasPreparedCoreBatch()")
                        .because("The planned core batch is prepared")
                        .goTo(State.SELECT_STATION),
                Transition.<State>from(State.SELECT_STATION)
                        .when(this::hasActiveGolem, "hasActiveGolem()")
                        .because("An active golem is selected")
                        .goTo(State.SHAPE_GOLEM),
                Transition.<State>from(State.SELECT_STATION)
                        .when(() -> !hasActiveGolem() && !hasRequiredStartMaterials(),
                                "!hasActiveGolem() && !hasRequiredStartMaterials()")
                        .because("Gather or prepare materials before starting another golem")
                        .goTo(State.MINE_SUNSTONE),
                Transition.<State>from(State.SHAPE_GOLEM)
                        .when(this::allSidesDone, "allSidesDone()")
                        .because("All four sides are shaped")
                        .goTo(State.INSERT_CORE),
                Transition.<State>from(State.INSERT_CORE)
                        .when(() -> pauseRequested, "pauseRequested")
                        .because("Core or valid Hunter fur could not be consumed")
                        .goTo(State.PAUSED),
                Transition.<State>from(State.INSERT_CORE)
                        .when(this::completionCountAdvanced, "completionCountAdvanced()")
                        .because("Golem completion was observed")
                        .goTo(State.VERIFY_COMPLETION),
                Transition.<State>from(State.VERIFY_COMPLETION)
                        .when(this::completionCountAdvanced, "completionCountAdvanced()")
                        .because("Completion confirmed; start the next cycle")
                        .goTo(State.MINE_SUNSTONE),
                Transition.<State>from(State.PAUSED)
                        .when(() -> resumeRequested, "resumeRequested")
                        .because("Manual resume requested")
                        .goTo(State.OBSERVE)
        );
    }

    @Override
    protected void onState(State state) {
        switch (state) {
            case OBSERVE:
                if (observation == null) {
                    Microbot.status = "Golem Crafting: waiting for game-tick varbits";
                }
                break;
            case VALIDATE_SETUP:
                validateSetup();
                break;
            case MINE_SUNSTONE:
                mineSunstoneBatch();
                break;
            case PREPARE_CORES:
                prepareCore();
                break;
            case SELECT_STATION:
                selectOrStartStation();
                break;
            case SHAPE_GOLEM:
                shapeNextSide();
                break;
            case INSERT_CORE:
                insertCoreAndFur();
                break;
            case VERIFY_COMPLETION:
                Microbot.status = "Golem Crafting: completion confirmed; preparing next golem";
                break;
            case PAUSED:
                Microbot.status = "Golem Crafting paused. Fix supplies or location, then resume.";
                break;
            default:
                throw new IllegalStateException("Unhandled golem crafting state: " + state);
        }
    }

    @Override
    protected void onTransition(State from, State to, String reason) {
        super.onTransition(from, to, reason);
        if (to == State.INSERT_CORE) {
            GolemCraftingObservation current = observation;
            expectedCompletionCount = current == null ? 0 : current.getCompletedCount();
            insertActionPending = false;
            insertRetries = 0;
            pauseRequested = false;
        }
        if (from == State.MINE_SUNSTONE && to == State.PREPARE_CORES) {
            bulkMiningComplete = true;
            miningActionPending = false;
            monolithInteractionStarted = false;
            int existingCores = Rs2Inventory.count(ItemID.SUNSTONE_CORE);
            coreBatchTarget = existingCores > 0
                    ? existingCores
                    : Math.min(CORE_BATCH_SIZE, Rs2Inventory.count(ItemID.SUNSTONE));
        }
        if (from == State.VALIDATE_SETUP && to == State.SELECT_STATION) {
            // Resuming an in-progress golem should use the current stock before making another mining trip.
            bulkMiningComplete = true;
        }
        if (to == State.VERIFY_COMPLETION && activeStation != 0) {
            stationCooldownUntilTick[activeStation - 1] = currentTick() + STATION_RESPAWN_DELAY_TICKS;
        }
        if (to == State.SELECT_STATION) {
            startActionPending = false;
            stationToStart = 0;
            stationStartSide = null;
        }
        if (to == State.MINE_SUNSTONE) {
            coreActionPending = false;
            if (!hasMaterialsForOneGolem()) {
                // Keep using the current full mining batch across golems. Mine
                // another full batch only after the remaining stock cannot make one.
                bulkMiningComplete = false;
            }
            miningActionPending = false;
            monolithInteractionStarted = false;
        }
        if (to == State.OBSERVE) {
            resumeRequested = false;
            pauseRequested = false;
        }
    }

    @Override
    protected State onError(State state, Exception e) {
        log.error("Golem Crafting failed in state {}", state, e);
        Microbot.status = "Golem Crafting paused after an error in " + state;
        return State.PAUSED;
    }

    private void validateSetup() {
        if (!hasChisel()) {
            Microbot.status = "Golem Crafting: bring a chisel";
            return;
        }
        if (!hasHammer()) {
            Microbot.status = "Golem Crafting: bring or equip a hammer";
            return;
        }
        if (!hasFurAvailable()) {
            Microbot.status = "Golem Crafting: bring valid Hunter fur or a fur pouch";
            return;
        }
        if (!inGolemArea()) {
            Microbot.status = "Golem Crafting: move to the Wyrmscraig golem stations";
            return;
        }
        Microbot.status = "Golem Crafting: setup ready";
    }

    private void mineSunstoneBatch() {
        boolean hasMaterials = hasMaterialsForOneGolem();
        if (bulkMiningComplete && hasMaterials) {
            Microbot.status = "Golem Crafting: sunstone batch ready";
            return;
        }
        boolean useMonolith = config != null && config.useSunstoneMonolith();
        if (isInventoryFull()) {
            miningActionPending = false;
            monolithInteractionStarted = false;
            Microbot.status = hasMaterials
                    ? "Golem Crafting: full sunstone batch ready"
                    : "Golem Crafting: inventory full; make room to mine sunstone";
            return;
        }

        if (miningActionPending && useMonolith) {
            if (Rs2Player.isMoving()) {
                Microbot.status = "Golem Crafting: running to sunstone monolith";
                return;
            }
            if (Rs2Player.isInteracting() || Rs2Player.isAnimating()) {
                monolithInteractionStarted = true;
                Microbot.status = "Golem Crafting: mining at sunstone monolith";
                return;
            }
            if (!monolithInteractionStarted
                    && currentTick() - itemActionStartTick < ITEM_ACTION_RETRY_TICKS) {
                Microbot.status = "Golem Crafting: waiting to reach sunstone monolith";
                return;
            }
            // The one-shot click has either completed or failed to start after
            // the player reached the monolith. Allow a later retry, never a
            // repeated click while the player is still running there.
            miningActionPending = false;
            monolithInteractionStarted = false;
            return;
        }

        if (Rs2Player.isInteracting() || Rs2Player.isAnimating()) {
            return;
        }

        if (!hasPickaxe()) {
            Microbot.status = "Golem Crafting: bring or equip a pickaxe to mine sunstone";
            return;
        }

        if (miningActionPending) {
            if (Rs2Inventory.count(ItemID.SUNSTONE) > expectedSunstoneCount) {
                miningActionPending = false;
                return;
            }
            if (currentTick() - itemActionStartTick < ITEM_ACTION_RETRY_TICKS) {
                Microbot.status = "Golem Crafting: mining sunstone";
                return;
            }
            miningActionPending = false;
        }

        if (useMonolith) {
            issueMiningClick(ObjectID.SUNSTONE_MONOLITH);
        } else {
            Rs2TileObjectModel rock = Microbot.getRs2TileObjectCache().query()
                    .where(object -> object.getId() == ObjectID.SUNSTONE_ROCKS
                            || object.getId() == ObjectID.SUNSTONE_ROCKS_62394)
                    .withAction("Mine")
                    .nearestOnClientThread();
            issueMiningClick(rock);
        }

    }

    private void issueMiningClick(int objectId) {
        Rs2TileObjectModel object = Microbot.getRs2TileObjectCache().query()
                .withId(objectId)
                .withAction("Mine")
                .nearestOnClientThread();
        issueMiningClick(object);
    }

    private void issueMiningClick(Rs2TileObjectModel object) {
        if (object == null) {
            Microbot.status = "Golem Crafting: no configured sunstone source nearby";
            return;
        }
        if (!canIssueActionThisTick()) {
            return;
        }
        if (object.click("Mine")) {
            miningActionPending = true;
            monolithInteractionStarted = false;
            expectedSunstoneCount = Rs2Inventory.count(ItemID.SUNSTONE);
            itemActionStartTick = currentTick();
            lastIssuedActionTick = currentTick();
            Microbot.status = "Golem Crafting: mining sunstone";
        }
    }

    private void prepareCore() {
        int coreCount = Rs2Inventory.count(ItemID.SUNSTONE_CORE);
        if (coreCount >= coreBatchTarget) {
            Microbot.status = "Golem Crafting: core batch ready (" + coreCount + ")";
            return;
        }
        if (!Rs2Inventory.hasItem(ItemID.SUNSTONE) || !hasChisel()) {
            Microbot.status = "Golem Crafting: waiting for sunstone and chisel";
            return;
        }
        if (coreActionPending) {
            if (coreCount > expectedCoreCount
                    || Rs2Inventory.count(ItemID.SUNSTONE) < expectedSunstoneCount) {
                coreActionPending = false;
                return;
            }
            if (currentTick() - itemActionStartTick < ITEM_ACTION_RETRY_TICKS) {
                Microbot.status = "Golem Crafting: making sunstone core";
                return;
            }
            coreActionPending = false;
        }
        if (coreCount >= coreBatchTarget) {
            return;
        }
        if (!canIssueActionThisTick()) {
            return;
        }

        expectedSunstoneCount = Rs2Inventory.count(ItemID.SUNSTONE);
        expectedCoreCount = coreCount;
        for (int i = 0; i < 5-coreCount; i++) {
        if (Rs2Inventory.combine(ItemID.CHISEL, ItemID.SUNSTONE)
                || Rs2Inventory.combine(ItemID.JEWELLERS_CHISEL, ItemID.SUNSTONE)) {
            coreActionPending = true;
            itemActionStartTick = currentTick();
            lastIssuedActionTick = currentTick();
            Microbot.status = "Golem Crafting: preparing core " + (coreCount + 1) + "/" + coreBatchTarget;
        }
        }
    }

    private void selectOrStartStation() {
        int active = findActiveStation();
        if (active != 0) {
            activeStation = active;
            stationToStart = 0;
            stationStartSide = null;
            startActionPending = false;
            Microbot.status = "Golem Crafting: working at station " + active;
            return;
        }
        activeStation = 0;

        if (!hasRequiredStartMaterials()) {
            Microbot.status = "Golem Crafting: waiting for 4 sunstones and a core";
            return;
        }

        // Keep the first available station selected while walking. Re-querying the
        // station priority each tick can switch back to a station whose cooldown
        // expired after movement to the other station had already started.
        if (stationToStart == 0) {
            for (int station = STATION_1; station <= STATION_2; station++) {
                if (stationProgress(station) != 0
                        || currentTick() < stationCooldownUntilTick[station - 1]) {
                    continue;
                }
                GolemCraftingObservation.Side startSide = chooseInitialSide(station);
                if (startSide == null) {
                    continue;
                }
                stationToStart = station;
                stationStartSide = startSide;
                break;
            }
        }

        if (stationToStart == 0 || stationStartSide == null) {
            Microbot.status = "Golem Crafting: waiting for an available plinth";
            return;
        }

        if (startActionPending && currentTick() - itemActionStartTick < ITEM_ACTION_RETRY_TICKS) {
            Microbot.status = "Golem Crafting: starting golem";
            return;
        }
        startActionPending = false;

        int station = stationToStart;
        GolemCraftingObservation.Side startSide = stationStartSide;
        WorldPoint startTile = sideTile(station, startSide);
        WalkerState walkState = walkToCraftingTile(startTile);
        if (walkState != WalkerState.ARRIVED) {
            Microbot.status = "Golem Crafting: walking to " + startSide.name().toLowerCase()
                    + " side to start station " + station;
            return;
        }
        if (!canIssueActionThisTick()) {
            return;
        }
        Rs2TileObjectModel plinth = findStationObject(station, "Start-golem");
        if (plinth != null && plinth.click("Start-golem")) {
            activeStation = station;
            pendingStation = station;
            pendingSide = startSide;
            pendingSideProgress = sideProgress(station, startSide);
            pendingProgressTick = currentTick();
            startActionPending = true;
            itemActionStartTick = currentTick();
            lastIssuedActionTick = currentTick();
            Microbot.status = "Golem Crafting: started shaping " + startSide.name().toLowerCase()
                    + " side at station " + station;
        }
    }

    private void shapeNextSide() {
        int station = findActiveStation();
        if (station == 0) {
            activeStation = 0;
            Microbot.status = "Golem Crafting: waiting for station progress";
            return;
        }
        activeStation = station;

        if (allSidesDone()) {
            pendingSide = null;
            return;
        }
        if (pendingSide != null && pendingStation == station) {
            if (isSideDone(station, pendingSide)) {
                pendingSide = null;
            } else {
                int progress = sideProgress(station, pendingSide);
                if (progress != pendingSideProgress) {
                    pendingSideProgress = progress;
                    pendingProgressTick = currentTick();
                }
                if (currentTick() - pendingProgressTick <= SHAPE_RETRY_TICKS) {
                    Microbot.status = "Golem Crafting: shaping " + pendingSide.name().toLowerCase()
                            + " side at station " + station;
                    return;
                }
                pendingSide = null;
            }
        }

        GolemCraftingObservation.Side nextSide = chooseNextSide(station);
        if (nextSide == null) {
            return;
        }
        WorldPoint sideTile = sideTile(station, nextSide);
        if (sideTile == null) {
            return;
        }
        WalkerState walkState = walkToCraftingTile(sideTile);
        if (walkState != WalkerState.ARRIVED) {
            Microbot.status = walkState == WalkerState.UNREACHABLE
                    ? "Golem Crafting: cannot reach " + nextSide.name().toLowerCase() + " side"
                    : "Golem Crafting: walking to " + nextSide.name().toLowerCase() + " side";
            return;
        }
        if (!canIssueActionThisTick()) {
            return;
        }
        Rs2TileObjectModel golem = findStationObject(station, "Shape-golem");
        if (golem != null && golem.click("Shape-golem")) {
            pendingStation = station;
            pendingSide = nextSide;
            pendingSideProgress = sideProgress(station, nextSide);
            pendingProgressTick = currentTick();
            lastIssuedActionTick = currentTick();
            Microbot.status = "Golem Crafting: shaping " + nextSide.name().toLowerCase()
                    + " side at station " + station;
        }
    }

    private void insertCoreAndFur() {
        if (completionCountAdvanced()) {
            insertActionPending = false;
            return;
        }
        int station = findActiveStation();
        if (station == 0) {
            Microbot.status = "Golem Crafting: waiting for completed golem";
            return;
        }
        activeStation = station;
        GolemCraftingObservation.Side front = frontSide(station);
        WorldPoint frontTile = sideTile(station, front);
        WalkerState walkState = walkToCraftingTile(frontTile);
        if (walkState != WalkerState.ARRIVED) {
            Microbot.status = "Golem Crafting: walking to the golem's front";
            return;
        }
        if (insertActionPending) {
            if (currentTick() - itemActionStartTick < ITEM_ACTION_RETRY_TICKS) {
                Microbot.status = "Golem Crafting: inserting core and fur";
                return;
            }
            insertActionPending = false;
            if (++insertRetries >= 3) {
                pauseRequested = true;
                Microbot.status = "Golem Crafting paused: check that the fur is usable and the pouch is not empty";
                return;
            }
        }
        if (!canIssueActionThisTick()) {
            return;
        }
        Rs2TileObjectModel golem = findStationObject(station, "Insert-core");
        if (golem != null && golem.click("Insert-core")) {
            insertActionPending = true;
            itemActionStartTick = currentTick();
            lastIssuedActionTick = currentTick();
            Microbot.status = "Golem Crafting: inserting core and fur";
        } else if (++insertRetries >= 3) {
            pauseRequested = true;
            Microbot.status = "Golem Crafting paused: could not interact with the completed golem";
        }
    }

    private boolean verifyCompletion() {
        if (completionCountAdvanced()) {
            Microbot.status = "Golem Crafting: golem completion verified";
            return true;
        }
        Microbot.status = "Golem Crafting: waiting for completion count";
        return false;
    }

    private GolemCraftingObservation.Side chooseNextSide(int station) {
        GolemCraftingObservation.Side front = frontSide(station);
        List<GolemCraftingObservation.Side> unfinished = new ArrayList<>();
        for (GolemCraftingObservation.Side side : SIDES) {
            if (!isSideDone(station, side)) {
                unfinished.add(side);
            }
        }
        if (unfinished.isEmpty()) {
            return null;
        }
        if (unfinished.size() > 1) {
            unfinished.remove(front);
        }
        WorldPoint player = Rs2Player.getWorldLocation();
        if (player == null) {
            return null;
        }
        return unfinished.stream()
                .min(Comparator.comparingInt(side -> player.distanceTo(sideTile(station, side))))
                .orElse(null);
    }

    private GolemCraftingObservation.Side chooseInitialSide(int station) {
        WorldPoint player = Rs2Player.getWorldLocation();
        if (player == null) {
            return null;
        }
        GolemCraftingObservation.Side front = frontSide(station);
        return List.of(SIDES).stream()
                .filter(side -> side != front)
                .min(Comparator.comparingInt(side -> player.distanceTo(sideTile(station, side))))
                .orElse(null);
    }

    private boolean allSidesDone() {
        int station = activeStation != 0 ? activeStation : findActiveStation();
        if (station == 0) {
            return false;
        }
        for (GolemCraftingObservation.Side side : SIDES) {
            if (!isSideDone(station, side)) {
                return false;
            }
        }
        return true;
    }

    private boolean hasActiveGolem() {
        return findActiveStation() != 0;
    }

    private int findActiveStation() {
        GolemCraftingObservation current = observation;
        if (current == null) {
            return 0;
        }
        boolean firstActive = current.getStationProgress(STATION_1) > 0;
        boolean secondActive = current.getStationProgress(STATION_2) > 0;
        if (firstActive && secondActive) {
            WorldPoint player = Rs2Player.getWorldLocation();
            if (player == null) {
                return STATION_1;
            }
            return player.distanceTo(GOLEM_TILES[0]) <= player.distanceTo(GOLEM_TILES[1])
                    ? STATION_1 : STATION_2;
        }
        return firstActive ? STATION_1 : secondActive ? STATION_2 : 0;
    }

    private boolean hasMaterialsForOneGolem() {
        int sunstone = Rs2Inventory.count(ItemID.SUNSTONE);
        int cores = Rs2Inventory.count(ItemID.SUNSTONE_CORE);
        return (sunstone >= 4 && cores >= 1) || sunstone >= SUNSTONE_PER_GOLEM;
    }

    private boolean hasPreparedCoreBatch() {
        int cores = Rs2Inventory.count(ItemID.SUNSTONE_CORE);
        return coreBatchTarget > 0 && cores >= coreBatchTarget;
    }

    private boolean isInventoryFull() {
        return Rs2Inventory.emptySlotCount() == 0;
    }

    private boolean hasRequiredStartMaterials() {
        return Rs2Inventory.count(ItemID.SUNSTONE) >= 4
                && Rs2Inventory.hasItem(ItemID.SUNSTONE_CORE);
    }

    private boolean setupIsValid() {
        return hasChisel() && hasHammer() && hasFurAvailable() && inGolemArea();
    }

    private boolean hasChisel() {
        return Rs2Inventory.hasItem(CHISEL_IDS);
    }

    private boolean hasHammer() {
        return Rs2Inventory.hasItem(HAMMER_IDS) || Rs2Equipment.isWearing(HAMMER_IDS);
    }

    private boolean hasPickaxe() {
        return Rs2Inventory.get(item -> item.getName() != null
                && item.getName().toLowerCase().contains("pickaxe")) != null
                || Rs2Equipment.isWearing(item -> item.getName() != null
                && item.getName().toLowerCase().contains("pickaxe"));
    }

    private boolean hasFurAvailable() {
        return Rs2Inventory.hasItem(FUR_IDS) || Rs2Inventory.hasItem(FUR_POUCH_IDS);
    }

    private boolean inGolemArea() {
        WorldPoint player = Rs2Player.getWorldLocation();
        return player != null && GOLEM_TILES[0].distanceTo(player) <= 20;
    }

    private WalkerState walkToCraftingTile(WorldPoint destination) {

        WorldPoint player = Rs2Player.getWorldLocation();
        if (player == null) {
            return WalkerState.MOVING;
        }
        if (player.equals(destination)) {
            return WalkerState.ARRIVED;
        }
        if (Rs2Player.isMoving()) {
            return WalkerState.MOVING;
        }
        if (!canIssueActionThisTick()) {
            return WalkerState.MOVING;
        }
        Rs2Player.toggleRunEnergy(true);
        WorldPoint clickedTile = Rs2Walker.walkCanvas(destination);
        lastIssuedActionTick = currentTick();
        if (clickedTile == null) {
            return WalkerState.UNREACHABLE;
        }
        // walkCanvas only clicks the projected scene tile; verify arrival from the player's location.
        WorldPoint currentPlayer = Rs2Player.getWorldLocation();
        return currentPlayer != null && currentPlayer.equals(destination)
                ? WalkerState.ARRIVED
                : WalkerState.MOVING;
    }

    private boolean isSideDone(int station, GolemCraftingObservation.Side side) {
        GolemCraftingObservation current = observation;
        return current != null && current.isSideDone(station, side);
    }

    private int sideProgress(int station, GolemCraftingObservation.Side side) {
        GolemCraftingObservation current = observation;
        return current == null ? 0 : current.getSideProgress(station, side);
    }

    private int stationProgress(int station) {
        GolemCraftingObservation current = observation;
        return current == null ? 0 : current.getStationProgress(station);
    }

    private boolean completionCountAdvanced() {
        GolemCraftingObservation current = observation;
        return current != null && current.getCompletedCount() > expectedCompletionCount;
    }

    private WorldPoint sideTile(int station, GolemCraftingObservation.Side side) {
        WorldPoint center = GOLEM_TILES[station - 1];
        switch (side) {
            case NORTH:
                return new WorldPoint(center.getX(), center.getY() + 1, center.getPlane());
            case EAST:
                return new WorldPoint(center.getX() + 1, center.getY(), center.getPlane());
            case SOUTH:
                return new WorldPoint(center.getX(), center.getY() - 1, center.getPlane());
            case WEST:
                return new WorldPoint(center.getX() - 1, center.getY(), center.getPlane());
            default:
                return null;
        }
    }

    private GolemCraftingObservation.Side frontSide(int station) {
        return station == STATION_1
                ? GolemCraftingObservation.Side.SOUTH
                : GolemCraftingObservation.Side.NORTH;
    }

    private Rs2TileObjectModel findStationObject(int station, String action) {
        WorldPoint tile = GOLEM_TILES[station - 1];
        return Microbot.getRs2TileObjectCache().query()
                .at(tile)
                .withAction(action)
                .where(object -> GOLEM_STATION_IDS.contains(object.getId()))
                .firstOnClientThread();
    }

    private boolean canIssueActionThisTick() {
        return currentTick() > lastIssuedActionTick;
    }

    private int currentTick() {
        GolemCraftingObservation current = observation;
        return current == null ? -1 : current.getTick();
    }

    public void updateObservation(GolemCraftingObservation observation) {
        this.observation = observation;
    }

    public boolean run(GolemCraftingConfig config) {
        this.config = config;
        mainScheduledFuture = scheduledExecutorService.scheduleWithFixedDelay(() -> {
            try {
                if (!Microbot.isLoggedIn()) {
                    return;
                }
                step();
            } catch (Exception e) {
                log.error("Golem Crafting state-machine tick failed", e);
            }
        }, 0, 600, TimeUnit.MILLISECONDS);
        return true;
    }

    @Override
    public void shutdown() {
        resumeRequested = false;
        super.shutdown();
    }

    public void resume() {
        resumeRequested = true;
    }
}

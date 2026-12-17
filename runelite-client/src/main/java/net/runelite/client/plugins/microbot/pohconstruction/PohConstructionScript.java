package net.runelite.client.plugins.microbot.pohconstruction;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.ObjectComposition;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.ObjectID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.api.npc.models.Rs2NpcModel;
import net.runelite.client.plugins.microbot.api.tileobject.models.Rs2TileObjectModel;
import net.runelite.client.plugins.microbot.statemachine.StateMachineScript;
import net.runelite.client.plugins.microbot.statemachine.Transition;
import net.runelite.client.plugins.microbot.util.dialogues.Rs2Dialogue;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.keyboard.Rs2Keyboard;
import net.runelite.client.plugins.microbot.util.poh.PohPresence;
import net.runelite.client.plugins.microbot.util.widget.Rs2Widget;

public class PohConstructionScript extends StateMachineScript<PohConstructionScript.State> {
    private static final Logger log = LoggerFactory.getLogger(PohConstructionScript.class);
    enum State { ROUTE, BUILD, REMOVE, FETCH, DELIVERY, STOPPED }

    private static final int[] BENCH_SPOTS = {
            ObjectID.POH_SUPERIOR_GARDEN_HOTSPOT_SEATING_A_LEFT,
            ObjectID.POH_SUPERIOR_GARDEN_HOTSPOT_SEATING_A_RIGHT,
            ObjectID.POH_SUPERIOR_GARDEN_HOTSPOT_SEATING_B_LEFT,
            ObjectID.POH_SUPERIOR_GARDEN_HOTSPOT_SEATING_B_RIGHT
    };
    private static final int[] BENCHES = {
            ObjectID.POH_GARDEN_BENCH_GNOME_LEFT, ObjectID.POH_GARDEN_BENCH_GNOME_RIGHT,
            ObjectID.POH_INVISIBLE_GARDEN_BENCH_GNOME_LEFT, ObjectID.POH_INVISIBLE_GARDEN_BENCH_GNOME_RIGHT
    };
    private static final long ACTION_TIMEOUT_MS = 15_000;
    private static final long DELIVERY_TIMEOUT_MS = 45_000;
    private static final long INPUT_GAP_MS = 1_500;

    @Inject
    private PohConstructionConfig config;

    private PohConstructionConfig.Method method;
    private int load;
    private State next = State.ROUTE;
    private int phase;
    private int previousPlanks;
    private long startedAt;
    private long lastInput;
    private String stopReason;

    public boolean run() {
        method = config.method();
        load = config.load().amount;
        next = State.ROUTE;
        phase = 0;
        startedAt = 0;
        lastInput = 0;
        stopReason = null;
        mainScheduledFuture = scheduledExecutorService.scheduleWithFixedDelay(() -> {
            try {
                step();
            } catch (Exception e) {
                log.error("Construction script failed", e);
                stop("Unexpected error; check the client log.");
            }
        }, 0, 600, TimeUnit.MILLISECONDS);
        return true;
    }

    @Override
    protected State initialState() {
        return State.ROUTE;
    }

    @Override
    protected List<Transition<State>> defineTransitions() {
        List<Transition<State>> transitions = new ArrayList<>();
        for (State state : State.values()) {
            if (state != State.STOPPED) {
                transitions.add(Transition.from(state).when(() -> next == State.STOPPED)
                        .because("Safety stop").goTo(State.STOPPED));
            }
            if (state != State.ROUTE && state != State.STOPPED) {
                transitions.add(Transition.from(state).when(() -> next == State.ROUTE)
                        .because("Action complete").goTo(State.ROUTE));
            }
        }
        for (State target : new State[]{State.BUILD, State.REMOVE, State.FETCH, State.DELIVERY}) {
            transitions.add(Transition.from(State.ROUTE).when(() -> next == target)
                    .because("Inventory and furniture state").goTo(target));
        }
        transitions.add(Transition.from(State.FETCH).when(() -> next == State.DELIVERY)
                .because("Plank request sent").goTo(State.DELIVERY));
        return transitions;
    }

    @Override
    protected void onState(State state) {
        switch (state) {
            case ROUTE:
                route();
                break;
            case BUILD:
                build();
                break;
            case REMOVE:
                remove();
                break;
            case FETCH:
                fetch();
                break;
            case DELIVERY:
                delivery();
                break;
            case STOPPED:
                Microbot.status = "POH Construction: " + stopReason;
                break;
        }
    }

    private int plankId() {
        return method == PohConstructionConfig.Method.MYTHICAL_CAPE ? ItemID.PLANK_TEAK : ItemID.PLANK_MAHOGANY;
    }

    private int cost() {
        return method == PohConstructionConfig.Method.MYTHICAL_CAPE ? 3 : 6;
    }

    private boolean capeMethod() {
        return method == PohConstructionConfig.Method.MYTHICAL_CAPE;
    }

    private int planks() {
        return Rs2Inventory.count(plankId());
    }

    private boolean hasCape() {
        return Rs2Inventory.contains(ItemID.MYTHICAL_CAPE);
    }

    private Rs2TileObjectModel built() {
        int[] ids = capeMethod() ? new int[]{ObjectID.POH_MOUNTED_MYTHICALCAPE} : BENCHES;
        return Microbot.getRs2TileObjectCache().query().withIds(ids)
                .where(object -> hasAction(object, "Remove")).nearest(8);
    }

    private Rs2TileObjectModel spot() {
        int[] ids = capeMethod() ? new int[]{ObjectID.POH_HALL2_4} : BENCH_SPOTS;
        return Microbot.getRs2TileObjectCache().query().withIds(ids)
                .where(object -> hasAction(object, "Build")).nearest(8);
    }

    private boolean hasAction(Rs2TileObjectModel object, String action) {
        return Microbot.getClientThread().runOnClientThreadOptional(() -> {
            ObjectComposition composition = object.getObjectComposition();
            if (composition == null || composition.getActions() == null) {
                return false;
            }
            for (String option : composition.getActions()) {
                if (action.equalsIgnoreCase(option)) {
                    return true;
                }
            }
            return false;
        }).orElse(false);
    }

    private void route() {
        Microbot.status = "POH Construction: checking furniture and inventory";
        if (!PohPresence.isInHouse()) {
            stop("Enter your own house in building mode.");
            return;
        }
        // Always remove existing furniture before requesting any more planks.
        if (built() != null) {
            if (capeMethod() && Rs2Inventory.emptySlotCount() < 1) {
                stop("No free slot for the mythical cape. Free a slot before removing it.");
                return;
            }
            begin(State.REMOVE);
            return;
        }
        if (capeMethod() && !hasCape()) {
            stop("Mythical cape is missing from inventory and no mounted cape was found nearby.");
            return;
        }
        if (!Rs2Inventory.contains(ItemID.HAMMER) || !Rs2Inventory.contains("Saw", true)
                || !Rs2Inventory.contains(ItemID.COINS)) {
            stop("Bring a hammer, saw and coins for the servant.");
            return;
        }
        if (spot() == null) {
            stop("No matching build space nearby. Check the room and building mode.");
            return;
        }
        if (planks() >= cost()) {
            begin(State.BUILD);
        } else if (Rs2Inventory.emptySlotCount() >= load) {
            begin(State.FETCH);
        } else {
            stop("Insufficient free slots for the configured plank load.");
        }
    }

    private void begin(State state) {
        phase = 0;
        startedAt = System.currentTimeMillis();
        lastInput = 0;
        previousPlanks = planks();
        next = state;
    }

    private void finish() {
        next = State.ROUTE;
    }

    private void stop(String reason) {
        stopReason = reason;
        next = State.STOPPED;
        Microbot.status = "POH Construction: " + reason;
        log.warn("POH Construction stopped: {}", reason);
    }

    private boolean ready(long timeout) {
        long now = System.currentTimeMillis();
        if (now - startedAt > timeout) {
            stop("Timed out in phase " + phase + ". Check the game interface before restarting.");
            return false;
        }
        return now - lastInput >= INPUT_GAP_MS;
    }

    private void inputSent() {
        lastInput = System.currentTimeMillis();
    }

    private boolean menuVisible() {
        return Rs2Widget.isWidgetVisible(InterfaceID.POH_FURNITURE_CREATION, 0)
                || Rs2Widget.isWidgetVisible(InterfaceID.POH_FURNITURE_CREATION_MENU, 0)
                || Rs2Widget.isWidgetVisible(InterfaceID.POH_TROPHY_MENU, 1);
    }

    private boolean selectFurniture() {
        String label = capeMethod() ? "Mythical cape" : "Gnome bench";
        int[] roots = {InterfaceID.POH_FURNITURE_CREATION << 16,
                InterfaceID.POH_FURNITURE_CREATION_MENU << 16,
                (InterfaceID.POH_TROPHY_MENU << 16) | 1};
        for (int rootId : roots) {
            Rectangle bounds = Microbot.getClientThread().runOnClientThreadOptional(() -> {
                Widget root = Microbot.getClient().getWidget(rootId);
                if (root == null || root.isHidden()) {
                    return null;
                }
                Widget target = Rs2Widget.searchChildren(label, root, false);
                return target == null || target.isHidden() ? null : target.getBounds();
            }).orElse(null);
            if (bounds != null && !bounds.isEmpty()) {
                Microbot.getMouse().click(bounds);
                return true;
            }
        }
        return false;
    }

    private void build() {
        Microbot.status = "POH Construction: building";
        if (built() != null) {
            finish();
            return;
        }
        if (!ready(ACTION_TIMEOUT_MS)) {
            return;
        }
        if (phase == 0) {
            if (capeMethod() && !hasCape()) {
                stop("Cape disappeared before building.");
                return;
            }
            Rs2TileObjectModel target = spot();
            if (target != null && target.click("Build")) {
                phase = 1;
                inputSent();
            }
        } else if (phase == 1 && menuVisible() && selectFurniture()) {
            phase = 2;
            inputSent();
        }
    }

    private void remove() {
        Microbot.status = "POH Construction: removing";
        if (built() == null && (!capeMethod() || hasCape())) {
            finish();
            return;
        }
        if (!ready(ACTION_TIMEOUT_MS)) {
            return;
        }
        if (phase == 0) {
            if (capeMethod() && Rs2Inventory.emptySlotCount() < 1) {
                stop("No free slot for the mythical cape.");
                return;
            }
            Rs2TileObjectModel target = built();
            if (target != null && target.click("Remove")) {
                phase = 1;
                inputSent();
            }
        } else if (phase == 1 && Rs2Dialogue.hasQuestion("remove") && Rs2Dialogue.clickOption("Yes", true)) {
            phase = 2;
            inputSent();
        }
    }

    private void fetch() {
        Microbot.status = "POH Construction: requesting planks";
        if (planks() > previousPlanks) {
            finish();
            return;
        }
        // Never send a request while the cape is mounted or without enough space.
        if (built() != null || (capeMethod() && !hasCape()) || Rs2Inventory.emptySlotCount() < load) {
            stop("Refill cancelled because furniture or inventory changed.");
            return;
        }
        if (!ready(ACTION_TIMEOUT_MS)) {
            return;
        }
        String wood = capeMethod() ? "teak" : "mahogany";
        if (phase == 0) {
            Rs2NpcModel servant = Microbot.getRs2NpcCache().query().withIds(
                    NpcID.POH_SERVANT_MAITRE_D_MAN, NpcID.POH_SERVANT_DEMON,
                    NpcID.POH_SERVANT_MULTI_MAITRE_D_MAN, NpcID.POH_SERVANT_MULTI_DEMON).nearest(15);
            if (servant != null && servant.click("Fetch-from-bank")) {
                phase = 1;
                inputSent();
            }
            return;
        }
        if (phase == 1 && Rs2Dialogue.hasSelectAnOption()) {
            boolean otherPlankOrder = false;
            for (Widget option : Rs2Dialogue.getDialogueOptions()) {
                String text = Microbot.getClientThread().runOnClientThreadOptional(
                        () -> option.getText().toLowerCase(Locale.ROOT)).orElse("");
                boolean numberedOrder = text.contains("plank") && text.matches(".*\\d+.*");
                if (numberedOrder && text.contains(wood) && text.matches(".*\\b" + load + "\\b.*")
                        && text.contains("fetch")) {
                    if (Rs2Dialogue.clickOption(text, false)) {
                        next = State.DELIVERY;
                        inputSent();
                    }
                    return;
                }
                otherPlankOrder |= numberedOrder;
            }
            if (!otherPlankOrder && Rs2Dialogue.hasDialogueOption(wood + " plank")) {
                if (Rs2Dialogue.clickOption(wood + " plank")) {
                    phase = 2;
                    inputSent();
                }
            } else if (Rs2Dialogue.hasDialogueOption("Planks", true)) {
                if (Rs2Dialogue.clickOption("Planks", true)) {
                    inputSent();
                }
            } else if (Rs2Dialogue.hasDialogueOption("Something else", false)) {
                if (Rs2Dialogue.clickOption("Something else", false)) {
                    inputSent();
                }
            }
        } else if (phase == 1 && Rs2Dialogue.hasCombinationDialogue()) {
            if (Rs2Dialogue.clickCombinationOption(wood + " plank")) {
                phase = 2;
                inputSent();
            }
        } else if (phase == 2) {
            String prompt = Rs2Widget.getChildWidgetText(162, 43);
            String normalized = prompt == null ? "" : prompt.toLowerCase(Locale.ROOT);
            if (normalized.contains("how many") || normalized.contains("enter amount")) {
                Rs2Keyboard.typeString(Integer.toString(load));
                Rs2Keyboard.enter();
                next = State.DELIVERY;
                inputSent();
            }
        }
    }

    private void delivery() {
        Microbot.status = "POH Construction: waiting for servant";
        if (planks() > previousPlanks) {
            finish();
            return;
        }
        if (ready(DELIVERY_TIMEOUT_MS) && Rs2Dialogue.hasQuestion("pay")
                && Rs2Dialogue.clickOption("Yes", true)) {
            inputSent();
        }
    }
}

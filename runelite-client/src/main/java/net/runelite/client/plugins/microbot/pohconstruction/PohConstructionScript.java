package net.runelite.client.plugins.microbot.pohconstruction;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.ObjectComposition;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.api.npc.models.Rs2NpcModel;
import net.runelite.client.plugins.microbot.api.tileobject.models.Rs2TileObjectModel;
import net.runelite.client.plugins.microbot.statemachine.StateMachineScript;
import net.runelite.client.plugins.microbot.statemachine.Transition;
import net.runelite.client.plugins.microbot.util.dialogues.Rs2Dialogue;
import net.runelite.client.plugins.microbot.util.Global;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.keyboard.Rs2Keyboard;
import net.runelite.client.plugins.microbot.util.poh.PohPresence;
import net.runelite.client.plugins.microbot.util.widget.Rs2Widget;

public class PohConstructionScript extends StateMachineScript<PohConstructionScript.State> {
    private static final Logger log = LoggerFactory.getLogger(PohConstructionScript.class);
    enum State { ROUTE, BUILD, REMOVE, FETCH, DELIVERY, STOPPED }

    private static final int ACTION_TIMEOUT_MS = 10_000;
    private static final int DELIVERY_TIMEOUT_MS = 45_000;

    @Inject
    private PohConstructionConfig config;

    private PohConstructionConfig.Method method;
    private int load;
    private State next = State.ROUTE;
    private int phase;
    private int previousPlanks;
    private String stopReason;

    public boolean run() {
        method = config.method();
        load = config.load().amount;
        next = State.ROUTE;
        phase = 0;
        stopReason = null;
        mainScheduledFuture = scheduledExecutorService.scheduleWithFixedDelay(() -> {
            try {
                step();
            } catch (Exception e) {
                log.error("Construction script failed", e);
                stop("Unexpected error; check the client log.");
            }
        }, 0, 150, TimeUnit.MILLISECONDS);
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
        return method.plankId;
    }

    private int cost() {
        return method.planksPerBuild;
    }

    private boolean requiresItem() {
        return method.requiresItem();
    }

    private int planks() {
        return Rs2Inventory.count(plankId());
    }

    private boolean hasRequiredItem() {
        return !requiresItem() || Rs2Inventory.contains(method.requiredItemId);
    }

    private Rs2TileObjectModel built() {
        return Microbot.getRs2TileObjectCache().query().withIds(method.builtIds)
                .where(object -> hasAction(object, "Remove")).nearest(8);
    }

    private Rs2TileObjectModel spot() {
        return Microbot.getRs2TileObjectCache().query().withIds(method.spotIds)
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
            if (requiresItem() && Rs2Inventory.emptySlotCount() < 1) {
                stop("No free slot for the item returned by " + method.furnitureName + ".");
                return;
            }
            begin(State.REMOVE);
            return;
        }
        if (!hasRequiredItem()) {
            stop("Required item is missing and no matching furniture was found nearby.");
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

    private boolean await(BooleanSupplier condition, int timeout, String description) {
        if (Global.sleepUntil(condition, timeout)) {
            return true;
        }
        if (!Thread.currentThread().isInterrupted()) {
            stop("Wait ended before " + description + ". Check the game before restarting.");
        }
        return false;
    }

    private boolean menuVisible() {
        return Rs2Widget.isWidgetVisible(InterfaceID.POH_FURNITURE_CREATION, 0)
                || Rs2Widget.isWidgetVisible(InterfaceID.POH_FURNITURE_CREATION_MENU, 0)
                || Rs2Widget.isWidgetVisible(InterfaceID.POH_TROPHY_MENU, 1);
    }

    private boolean selectFurniture() {
        String label = method.furnitureName;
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
        if (phase == 0) {
            if (!hasRequiredItem()) {
                stop("Required item disappeared before building.");
                return;
            }
            Rs2TileObjectModel target = spot();
            if (target == null || !target.click("Build")) {
                stop("Could not click the build space.");
                return;
            }
            phase = 1;
            if (!await(() -> menuVisible() || built() != null, ACTION_TIMEOUT_MS, "the build menu appeared")) {
                return;
            }
        }
        if (built() != null) {
            finish();
        } else if (phase == 1) {
            if (!selectFurniture()) {
                stop("Could not identify the requested furniture in the build menu.");
                return;
            }
            phase = 2;
            if (await(() -> built() != null, ACTION_TIMEOUT_MS, "the furniture was built")) {
                finish();
            }
        }
    }

    private void remove() {
        Microbot.status = "POH Construction: removing";
        if (removalComplete()) {
            finish();
            return;
        }
        if (phase == 0) {
            if (requiresItem() && Rs2Inventory.emptySlotCount() < 1) {
                stop("No free slot for the returned item.");
                return;
            }
            Rs2TileObjectModel target = built();
            if (target == null || !target.click("Remove")) {
                stop("Could not click the furniture to remove it.");
                return;
            }
            phase = 1;
            if (!await(() -> Rs2Dialogue.hasQuestion("remove") || removalComplete(),
                    ACTION_TIMEOUT_MS, "the removal prompt or furniture removal")) {
                return;
            }
        }
        if (removalComplete()) {
            finish();
        } else if (phase == 1 && Rs2Dialogue.hasQuestion("remove")) {
            if (!Rs2Dialogue.clickOption("Yes", true)) {
                stop("Could not confirm furniture removal.");
                return;
            }
            phase = 2;
            if (await(this::removalComplete, ACTION_TIMEOUT_MS, "the furniture was removed and any item returned")) {
                finish();
            }
        }
    }

    private boolean removalComplete() {
        return built() == null && hasRequiredItem();
    }

    private String dialogueSignature() {
        return Microbot.getClientThread().runOnClientThreadOptional(() -> {
            StringBuilder signature = new StringBuilder();
            for (Widget option : Rs2Dialogue.getDialogueOptions()) {
                signature.append(option.getText()).append('|');
            }
            return signature.toString();
        }).orElse("") + "|" + Rs2Dialogue.getDialogueText()
                + "|" + Rs2Widget.getChildWidgetText(162, 43)
                + "|" + Rs2Dialogue.hasCombinationDialogue() + "|" + Rs2Dialogue.hasContinue();
    }

    private boolean awaitDialogueChange(String before) {
        return await(() -> planks() > previousPlanks || !before.equals(dialogueSignature()),
                ACTION_TIMEOUT_MS, "the servant dialogue changed");
    }

    private boolean quantityPrompt() {
        String prompt = Rs2Widget.getChildWidgetText(162, 43);
        String normalized = prompt == null ? "" : prompt.toLowerCase(Locale.ROOT);
        return normalized.contains("how many") || normalized.contains("enter amount");
    }

    private void fetch() {
        Microbot.status = "POH Construction: requesting planks";
        if (planks() > previousPlanks) {
            finish();
            return;
        }
        if (phase == 1 && !await(() -> Rs2Dialogue.hasSelectAnOption() || Rs2Dialogue.hasCombinationDialogue()
                || Rs2Dialogue.hasContinue() || planks() > previousPlanks,
                ACTION_TIMEOUT_MS, "the next servant dialogue appeared")) {
            return;
        }
        if (planks() > previousPlanks) {
            finish();
            return;
        }
        // Never request planks while the required item is mounted or without enough space.
        if (built() != null || !hasRequiredItem() || Rs2Inventory.emptySlotCount() < load) {
            stop("Refill cancelled because furniture or inventory changed.");
            return;
        }
        String wood = method.plankName.toLowerCase(Locale.ROOT).replace(" plank", "");
        if (phase == 0) {
            Rs2NpcModel servant = Microbot.getRs2NpcCache().query().withIds(
                    NpcID.POH_SERVANT_MAITRE_D_MAN, NpcID.POH_SERVANT_DEMON,
                    NpcID.POH_SERVANT_MULTI_MAITRE_D_MAN, NpcID.POH_SERVANT_MULTI_DEMON).nearest(15);
            if (servant == null || !servant.click("Fetch-from-bank")) {
                stop("Could not reach the servant's fetch option.");
                return;
            }
            phase = 1;
            if (!await(() -> Rs2Dialogue.hasSelectAnOption() || Rs2Dialogue.hasCombinationDialogue()
                    || Rs2Dialogue.hasContinue() || planks() > previousPlanks,
                    ACTION_TIMEOUT_MS, "the servant dialogue opened")) {
                return;
            }
        }
        if (planks() > previousPlanks) {
            finish();
            return;
        }
        if (phase == 1 && Rs2Dialogue.hasContinue()) {
            String before = dialogueSignature();
            Rs2Dialogue.clickContinue();
            awaitDialogueChange(before);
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
                    }
                    return;
                }
                otherPlankOrder |= numberedOrder;
            }
            String before = dialogueSignature();
            if (!otherPlankOrder && Rs2Dialogue.hasDialogueOption(method.plankName)) {
                if (Rs2Dialogue.clickOption(method.plankName)) {
                    phase = 2;
                    await(() -> quantityPrompt() || planks() > previousPlanks,
                            ACTION_TIMEOUT_MS, "the plank quantity prompt appeared");
                }
            } else if (Rs2Dialogue.hasDialogueOption("Planks", true)) {
                if (Rs2Dialogue.clickOption("Planks", true)) {
                    awaitDialogueChange(before);
                }
            } else if (Rs2Dialogue.hasDialogueOption("Something else", false)) {
                if (Rs2Dialogue.clickOption("Something else", false)) {
                    awaitDialogueChange(before);
                }
            } else {
                stop("Unrecognized servant options. Set the desired fetch order manually.");
            }
        } else if (phase == 1 && Rs2Dialogue.hasCombinationDialogue()) {
            if (Rs2Dialogue.clickCombinationOption(method.plankName)) {
                phase = 2;
                await(() -> quantityPrompt() || planks() > previousPlanks,
                        ACTION_TIMEOUT_MS, "the plank quantity prompt appeared");
            } else {
                stop("Could not find the requested planks in the servant dialogue.");
            }
        } else if (phase == 2) {
            if (quantityPrompt()) {
                Rs2Keyboard.typeString(Integer.toString(load));
                Rs2Keyboard.enter();
                next = State.DELIVERY;
            } else {
                stop("Could not identify the plank quantity prompt.");
            }
        }
    }

    private void delivery() {
        Microbot.status = "POH Construction: waiting for servant";
        if (planks() > previousPlanks) {
            finish();
            return;
        }
        if (!await(() -> planks() > previousPlanks || Rs2Dialogue.hasQuestion("pay"),
                DELIVERY_TIMEOUT_MS, "the servant delivered the planks or requested payment")) {
            return;
        }
        if (planks() > previousPlanks) {
            finish();
        } else if (Rs2Dialogue.clickOption("Yes", true)) {
            await(() -> planks() > previousPlanks || !Rs2Dialogue.hasQuestion("pay"),
                    ACTION_TIMEOUT_MS, "the payment prompt closed");
        } else {
            stop("Could not confirm the servant payment.");
        }
    }
}

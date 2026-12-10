package net.runelite.client.plugins.microbot.ourania;

import net.runelite.api.Constants;
import net.runelite.api.GameState;
import net.runelite.api.Skill;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.ObjectID;
import net.runelite.client.plugins.gpu.GpuPlugin;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.Script;
import net.runelite.client.plugins.microbot.api.npc.models.Rs2NpcModel;
import net.runelite.client.plugins.microbot.breakhandler.BreakHandlerScript;
import net.runelite.client.plugins.microbot.ourania.enums.OuraniaState;
import net.runelite.client.plugins.microbot.ourania.enums.Path;
import net.runelite.client.plugins.microbot.pouch.Pouch;
import net.runelite.client.plugins.microbot.util.antiban.Rs2Antiban;
import net.runelite.client.plugins.microbot.util.antiban.enums.Activity;
import net.runelite.client.plugins.microbot.util.bank.Rs2Bank;
import net.runelite.client.plugins.microbot.util.camera.Rs2Camera;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.inventory.Rs2ItemModel;
import net.runelite.client.plugins.microbot.util.inventory.RunePouchType;
import net.runelite.client.plugins.microbot.util.keyboard.Rs2Keyboard;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.microbot.util.magic.Rs2Spellbook;
import net.runelite.client.plugins.microbot.util.magic.Rs2Spells;
import net.runelite.client.plugins.microbot.util.math.Rs2Random;
import net.runelite.client.plugins.microbot.util.misc.Rs2Potion;
import net.runelite.client.plugins.microbot.util.player.Rs2Player;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;
import net.runelite.client.plugins.microbot.util.widget.Rs2Widget;
import net.runelite.client.plugins.skillcalculator.skills.MagicAction;

import javax.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public class OuraniaScript extends Script
{

	public static OuraniaState state;
	private final OuraniaConfig config;
	private final List<Integer> massWorlds = List.of(327, 480);
	private final OuraniaLocalPlugin plugin;
	private int selectedWorld = 0;
    private long nextInteractionAtMs;
    private List<Pouch> pouchesToEmpty;
    private int nextPouchToEmpty;
    private boolean healingAtBank;
    private boolean profitCalculatedThisVisit;
    private boolean essenceSupplyValidated;
    private String pendingPotionName;
    private int potionStage;
    private Pouch pendingBankFillPouch;
    private int pendingBankFillRemaining;
    private int pendingBankFillEssenceCount;
    private long pendingBankFillDeadlineMs;
    public Instant startTime;
	String moltenGlass = "molten glass";
	String glassblowingPipe = "glassblowing pipe";
    /**
     * Get the total runtime of the script
     *
     * @return the total runtime of the script
     */
    public Duration getRunTime() {
        if (startTime == null) return Duration.ofSeconds(0);
        return Duration.between(startTime, Instant.now());
    }

	@Inject
	public OuraniaScript(OuraniaLocalPlugin plugin, OuraniaConfig config)
	{
		this.plugin = plugin;
		this.config = config;
	}

	@Override
	public void shutdown()
	{
		Rs2Antiban.resetAntibanSettings();
		super.shutdown();
	}

	public boolean run()
	{
        startTime = Instant.now();
		Microbot.enableAutoRunOn = false;
		Rs2Antiban.resetAntibanSettings();
		Rs2Antiban.antibanSetupTemplates.applyRunecraftingSetup();
		Rs2Antiban.setActivity(Activity.CRAFTING_RUNES_AT_OURANIA_ALTAR);
		mainScheduledFuture = scheduledExecutorService.scheduleWithFixedDelay(() -> {
			try
			{
				if (!Microbot.isLoggedIn())
				{
					return;
				}
				if (!super.run())
				{
					return;
				}
				long startTime = System.currentTimeMillis();

				if (!Rs2Magic.isSpellbook(Rs2Spellbook.LUNAR))
				{
					Microbot.showMessage("Not currently on Lunar Spellbook");
					Microbot.stopPlugin(plugin);
					return;
				}

				if (Rs2Inventory.anyPouchUnknown())
				{
					if (isInteractionDelayComplete())
					{
						Pouch pouchToCheck = Arrays.stream(Pouch.values())
							.filter(Pouch::hasRequiredRunecraftingLevel)
							.filter(Pouch::hasPouchInInventory)
							.filter(Pouch::isUnknown)
							.findFirst()
							.orElse(null);
						if (pouchToCheck != null && pouchToCheck.check())
						{
							scheduleNextInteraction();
						}
					}
					return;
				}

				if (config.useMassWorld() && !isOnMassWorld())
				{
					if (selectedWorld == 0)
					{
						selectedWorld = massWorlds.get(Rs2Random.between(0, massWorlds.size()));
					}
					Microbot.hopToWorld(selectedWorld);
					sleepUntil(() -> Microbot.getClient().getGameState() == GameState.LOGGED_IN);
					return;
				}

				if (selectedWorld != 0)
				{
					selectedWorld = 0;
				}

				if (hasStateChanged())
				{
					state = updateState();
				}

				if (state == null)
				{
					Microbot.showMessage("Unable to evaluate state");
					Microbot.stopPlugin(plugin);
					return;
				}

				switch (state)
				{
					case CRAFTING:
						handleCrafting();
						break;
					case RESETTING:
						if (Rs2Player.getWorldLocation().distanceTo(new WorldPoint(2468, 3246, 0)) > 24)
						{
							Rs2Magic.cast(MagicAction.OURANIA_TELEPORT);
						}
						sleepUntil(() -> Rs2Player.getWorldLocation().distanceTo(new WorldPoint(2468, 3246, 0)) < 24);
						double LOG_MEAN = 0.05; double LOG_STD = 0.34;
						Random r = new Random();double gaussian = r.nextGaussian();
						double value = Math.exp(LOG_MEAN + LOG_STD * gaussian);
						sleep((int) (value * 400));
						if (plugin.isBreakHandlerEnabled())
						{
							BreakHandlerScript.setLockState(false);
						}

						if (Rs2Inventory.hasDegradedPouch() && Rs2Magic.hasRequiredRunes(Rs2Spells.NPC_CONTACT))
						{
//							Microbot.getRs2TileObjectCache().query().withId(ObjectID.RC_ZMI_DUNGEON_ENTRANCE).interact("Climb");
							 LOG_MEAN = 0.05;  LOG_STD = 0.34;
							r = new Random(); gaussian = r.nextGaussian();
							value = Math.exp(LOG_MEAN + LOG_STD * gaussian);
							sleep((int) (value * 400));
							Rs2Magic.repairPouchesWithLunar();
							return;
						}

						r = new Random();gaussian = r.nextGaussian();
						value = Math.exp(LOG_MEAN + LOG_STD * gaussian);
						sleep((int) (value * 400));
						if (config.directInteract() && Microbot.isPluginEnabled(GpuPlugin.class))
						{
							Microbot.getRs2TileObjectCache().query().withId(ObjectID.RC_ZMI_DUNGEON_ENTRANCE).interact("Climb");
							sleep(200,600);
							if (Rs2Inventory.contains("molten glass")&&Rs2Player.distanceTo(new WorldPoint(2452, 3231, 0)) >3){
								Rs2Inventory.combine(glassblowingPipe, moltenGlass);

								Rs2Widget.sleepUntilHasWidgetText("How many do you wish to make?", 270, 5, false, 5000);

								Rs2Keyboard.keyPress('8');

								Rs2Widget.sleepUntilHasNotWidgetText("How many do you wish to make?", 270, 5, false, 5000);


							boolean done = false;
							long startTimeloop = System.currentTimeMillis();
							do {
								done = Rs2Player.distanceTo(new WorldPoint(2452, 3231, 0)) <3;


								sleep(100);
							} while (!done && System.currentTimeMillis() - startTime < 30000);
							Microbot.getRs2TileObjectCache().query().withId(ObjectID.RC_ZMI_DUNGEON_ENTRANCE).interact("Climb");
							sleepUntil(this::isNearEniola, 20000);
						}
							else{
								sleepUntil(this::isNearEniola, 20000);

							}
						}
						else
						{
							Rs2Walker.walkTo(new WorldPoint(3014, 5625, 0));
						}
						break;
					case BANKING:
						handleBanking();
						break;
					case RUNNING_TO_ALTAR:
						if (plugin.isBreakHandlerEnabled())
						{
							BreakHandlerScript.setLockState(true);
						}

						if (config.path().equals(Path.SHORT))
						{
							if (config.directInteract() && Microbot.isPluginEnabled(GpuPlugin.class))
							{
								var altarModel = Microbot.getRs2TileObjectCache().query().withId(ObjectID.RC_ZMI_DUNGEON_CRACKED_CENTER_ALTAR).within(Constants.SCENE_SIZE).nearest();
								if (Rs2Camera.getPitch() < 210 || Rs2Camera.getPitch() > 280)
								{
									int randomPitch = Rs2Random.nextInt(220, 260, 1, false);
									Rs2Camera.setPitch(randomPitch);
									sleepUntil(() -> Rs2Camera.getPitch() == randomPitch);
								}
								if (Rs2Camera.getZoom() == 128)
								{
									Rs2Camera.setZoom(128);
									sleepUntil(() -> Rs2Camera.getZoom() == 128);
								}

								if (altarModel != null) {
									altarModel.click("craft-rune");
									 LOG_MEAN = 0.05;  LOG_STD = 0.34;
									 r = new Random(); gaussian = r.nextGaussian();
									value = Math.exp(LOG_MEAN + LOG_STD * gaussian);
									sleep((int) (value * 500 + 500));
									Rs2Inventory.hover(0);
								}
								Rs2Inventory.waitForInventoryChanges(1800);
//								boolean done = false;
////								boolean hasCraftingAnimation = false;
//								long detectedTime=-1;
//								long startTimeloop = System.currentTimeMillis();
//								do {
//									done = isNearAltar();
//									if (Rs2Player.getAnimation()==884){
////										hasCraftingAnimation = true;
//										detectedTime=System.currentTimeMillis();
//									}
//									if ((System.currentTimeMillis() - detectedTime >1800)&&Rs2Inventory.contains("molten glass")){
//										Rs2Inventory.combine(glassblowingPipe, moltenGlass);
//
//										Rs2Widget.sleepUntilHasWidgetText("How many do you wish to make?", 270, 5, false, 5000);
//
//										Rs2Keyboard.keyPress('8');
//
//										Rs2Widget.sleepUntilHasNotWidgetText("How many do you wish to make?", 270, 5, false, 5000);
//									}
//
//									sleep(100);
//								} while (!done && System.currentTimeMillis() - startTime < 30000);


								sleepUntil(this::isNearAltar, 30000);
//								Rs2Inventory.dropAll(false,"light orb");
							}
							else
							{
								Rs2Walker.walkTo(config.path().getWorldPoint());
							}
						}
						else
						{
							Microbot.getRs2TileObjectCache().query().withId(ObjectID.RC_ZMI_DUNGEON_WALL_CRACK_ENTRANCE).interact("squeeze-through");
							sleepUntil(this::isNearAltar, 10000);
						}
						break;
				}

				long endTime = System.currentTimeMillis();
				long totalTime = endTime - startTime;
				System.out.println("Total time for loop " + totalTime);

			}
			catch (Exception ex)
			{
				Microbot.logStackTrace(this.getClass().getSimpleName(), ex);
				Microbot.log("Error in Ourania Altar Script: " + ex.getMessage());
			}
		}, 0, 100, TimeUnit.MILLISECONDS);
		return true;
	}

	private void handleCrafting()
	{
		if (Rs2Player.isMoving())
		{
			return;
		}

		if (pouchesToEmpty == null)
		{
			pouchesToEmpty = new ArrayList<>();
			nextPouchToEmpty = 0;
			if (!Rs2Inventory.isFull())
			{
				Arrays.stream(Pouch.values())
					.filter(Pouch::hasRequiredRunecraftingLevel)
					.filter(Pouch::hasPouchInInventory)
					.filter(pouch -> pouch.getHolding() > 0)
					.forEach(pouchesToEmpty::add);
			}
		}

		if (nextPouchToEmpty < pouchesToEmpty.size() && !Rs2Inventory.isFull())
		{
			if (!isInteractionDelayComplete())
			{
				return;
			}
			Pouch pouch = pouchesToEmpty.get(nextPouchToEmpty);
			if (pouch.empty())
			{
				nextPouchToEmpty++;
				if (nextPouchToEmpty >= pouchesToEmpty.size())
				{
					// The altar can accept the queued craft action immediately after the
					// final pouch-empty action; don't wait for the inventory update here.
					handleAltarCrafting();
					return;
				}
			}
			scheduleNextInteraction();
			return;
		}

		boolean pouchEmptyWasDispatched = !pouchesToEmpty.isEmpty()
			&& nextPouchToEmpty >= pouchesToEmpty.size();
		if (!Rs2Inventory.hasItem(config.essence().getItemId()) && !pouchEmptyWasDispatched)
		{
			Microbot.status = Rs2Inventory.isFull()
				? "Ourania: inventory full; cannot empty another pouch"
				: "Ourania: waiting for essence from the pouches";
			return;
		}
		handleAltarCrafting();
	}

	private void handleAltarCrafting()
	{
		if (!isInteractionDelayComplete())
		{
			return;
		}
		boolean altarClicked = Microbot.getRs2TileObjectCache().query()
			.withId(ObjectID.RC_ZMI_DUNGEON_CRACKED_CENTER_ALTAR)
			.interact("craft-rune");
		if (!altarClicked)
		{
			Microbot.status = "Ourania: unable to interact with the altar";
			scheduleNextInteraction();
			return;
		}

		Microbot.status = "Ourania: crafting runes";
		boolean xpObserved = Rs2Player.waitForXpDrop(Skill.RUNECRAFT, 5000);
		pouchesToEmpty = null;
		nextPouchToEmpty = 0;
		scheduleNextInteraction();
		if (!xpObserved)
		{
			Microbot.status = "Ourania: waiting for runecrafting XP; retrying after a pause";
		}
	}

	private void handleBanking()
	{
		if (plugin.isRanOutOfAutoPay())
		{
			Microbot.showMessage("You have run out of auto-pay runes; check your rune pouch.");
			Microbot.stopPlugin(plugin);
			return;
		}

		if (!Rs2Bank.isOpen())
		{
			if (!isInteractionDelayComplete())
			{
				return;
			}
			Rs2NpcModel eniola = Microbot.getRs2NpcCache().query().withId(NpcID.RC_ZMI_BANKER).nearest();
			if (eniola != null && eniola.click("bank"))
			{
				profitCalculatedThisVisit = false;
				essenceSupplyValidated = false;
				scheduleNextInteraction();
			}
			return;
		}

		if (!isInteractionDelayComplete())
		{
			return;
		}
		if (pendingBankFillPouch != null)
		{
			boolean fillObserved = pendingBankFillPouch.getRemaining() < pendingBankFillRemaining
				|| Rs2Inventory.count(config.essence().getItemId()) < pendingBankFillEssenceCount;
			if (fillObserved)
			{
				pendingBankFillPouch = null;
			}
			else if (System.currentTimeMillis() < pendingBankFillDeadlineMs)
			{
				return;
			}
			else
			{
				pendingBankFillPouch = null;
			}
		}
		if (!config.toggleProfitCalculator() && !profitCalculatedThisVisit)
		{
			plugin.calcuateProfit();
			profitCalculatedThisVisit = true;
		}

		boolean hasRunes = Rs2Inventory.items().anyMatch(item -> item.getName() != null
			&& item.getName().toLowerCase().contains("rune")
			&& !item.getName().toLowerCase().contains("rune pouch"));
		if (hasRunes)
		{
			if (config.useDepositAll())
			{
				Rs2Bank.depositAll();
			}
			else
			{
				Integer[] runePouchIds = Arrays.stream(RunePouchType.values())
					.map(RunePouchType::getItemId)
					.toArray(Integer[]::new);
				Integer[] eligiblePouchIds = Arrays.stream(Pouch.values())
					.filter(Pouch::hasRequiredRunecraftingLevel)
					.flatMap(pouch -> Arrays.stream(pouch.getItemIds()).boxed())
					.toArray(Integer[]::new);
				Integer[] excludedIds = Stream.concat(Arrays.stream(runePouchIds), Arrays.stream(eligiblePouchIds))
					.toArray(Integer[]::new);
				Rs2Bank.depositAllExcept(excludedIds);
			}
			scheduleNextInteraction();
			return;
		}

		if (((config.useEnergyRestorePotions()
			&& Rs2Player.getRunEnergy() <= config.drinkAtPercent()) || potionStage > 0)
			&& handleEnergyRestore())
		{
			return;
		}
		if (handleBankFood())
		{
			return;
		}
		if (Rs2Inventory.hasItem(ItemID.JUG_EMPTY))
		{
			Rs2Bank.depositAll(ItemID.JUG_EMPTY);
			scheduleNextInteraction();
			return;
		}

		if (!essenceSupplyValidated)
		{
			int requiredEssence = Rs2Inventory.emptySlotCount() + Rs2Inventory.getRemainingCapacityInPouches();
			if (!Rs2Bank.hasBankItem(config.essence().getItemId(), requiredEssence))
			{
				Microbot.showMessage("Not enough essence in the bank for a full run.");
				Microbot.stopPlugin(plugin);
				return;
			}
			essenceSupplyValidated = true;
		}

		if (Rs2Inventory.hasAnyPouch() && !Rs2Inventory.allPouchesFull())
		{
			if (Rs2Inventory.hasItem(config.essence().getItemId()))
			{
				Pouch pouch = Arrays.stream(Pouch.values())
					.filter(Pouch::hasRequiredRunecraftingLevel)
					.filter(Pouch::hasPouchInInventory)
					.filter(candidate -> candidate.getRemaining() > 0)
					.findFirst()
					.orElse(null);
				if (pouch == null)
				{
					return;
				}
				pendingBankFillRemaining = pouch.getRemaining();
				pendingBankFillEssenceCount = Rs2Inventory.count(config.essence().getItemId());
				if (pouch.fill())
				{
					pendingBankFillPouch = pouch;
					pendingBankFillDeadlineMs = System.currentTimeMillis() + 3000;
				}
				scheduleNextInteraction();
				return;
			}
		}

		if (Rs2Inventory.emptySlotCount() > 0 && Rs2Bank.hasItem(config.essence().getItemId()))
		{
			Rs2Bank.withdrawAll(config.essence().getItemId());
			scheduleNextInteraction();
			return;
		}

		if (!Rs2Inventory.hasItem(config.essence().getItemId())
			&& (!Rs2Inventory.hasAnyPouch() || Rs2Inventory.allPouchesEmpty()))
		{
			if (!Rs2Bank.hasItem(config.essence().getItemId()))
			{
				Microbot.showMessage("No essence remains in the bank.");
				Microbot.stopPlugin(plugin);
				return;
			}
			if (Rs2Inventory.emptySlotCount() == 0)
			{
				Microbot.showMessage("No free inventory space for essence.");
				Microbot.stopPlugin(plugin);
				return;
			}
		}

		if (Rs2Bank.closeBank())
		{
			profitCalculatedThisVisit = false;
			essenceSupplyValidated = false;
			Rs2Antiban.takeMicroBreakByChance();
			scheduleNextInteraction();
		}
	}

	private boolean handleEnergyRestore()
	{
		if (potionStage == 1)
		{
			if (!Rs2Inventory.hasItem(pendingPotionName))
			{
				if (Rs2Bank.hasItem(pendingPotionName))
				{
					Rs2Bank.withdrawOne(pendingPotionName);
					scheduleNextInteraction();
					return true;
				}
				potionStage = 0;
				pendingPotionName = null;
				return false;
			}
			if (Rs2Inventory.interact(pendingPotionName, "drink"))
			{
				potionStage = 2;
			}
			scheduleNextInteraction();
			return true;
		}
		if (potionStage == 2)
		{
			String simplifiedName = pendingPotionName.replaceAll("\\s*\\(\\d+\\)", "").trim();
			if (Rs2Inventory.hasItem(simplifiedName))
			{
				Rs2Bank.depositOne(simplifiedName);
				potionStage = 3;
				scheduleNextInteraction();
				return true;
			}
			potionStage = 3;
		}
		if (potionStage == 3)
		{
			if (Rs2Inventory.hasItem(ItemID.VIAL_EMPTY))
			{
				Rs2Bank.depositOne(ItemID.VIAL_EMPTY);
				scheduleNextInteraction();
				return true;
			}
			potionStage = 0;
			pendingPotionName = null;
			return false;
		}

		boolean hasStaminaPotion = Rs2Bank.hasItem(Rs2Potion.getStaminaPotion());
		boolean hasRestorePotion = Rs2Bank.hasItem(Rs2Potion.getRestoreEnergyPotionsVariants());
		Rs2ItemModel potion = null;
		if ((Rs2Player.hasStaminaBuffActive() && hasRestorePotion) || (!hasStaminaPotion && hasRestorePotion))
		{
			potion = Rs2Bank.bankItems().stream()
				.filter(item -> Rs2Potion.getRestoreEnergyPotionsVariants().stream()
					.anyMatch(variant -> item.getName().toLowerCase().contains(variant.toLowerCase())))
				.min(Comparator.comparingInt(item -> getDoseFromName(item.getName())))
				.orElse(null);
		}
		else if (hasStaminaPotion)
		{
			potion = Rs2Bank.bankItems().stream()
				.filter(item -> item.getName().toLowerCase().contains(Rs2Potion.getStaminaPotion().toLowerCase()))
				.min(Comparator.comparingInt(item -> getDoseFromName(item.getName())))
				.orElse(null);
		}
		if (potion == null)
		{
			Microbot.showMessage("No stamina or energy restore potions are available.");
			Microbot.stopPlugin(plugin);
			return true;
		}
		pendingPotionName = potion.getName();
		potionStage = 1;
		Rs2Bank.withdrawOne(pendingPotionName);
		scheduleNextInteraction();
		return true;
	}

	private boolean handleBankFood()
	{
		if (!healingAtBank && Rs2Player.getHealthPercentage() <= config.eatAtPercent())
		{
			healingAtBank = true;
		}
		if (!healingAtBank)
		{
			return false;
		}
		if (Rs2Player.getHealthPercentage() >= 100)
		{
			healingAtBank = false;
			return false;
		}
		if (Rs2Inventory.hasItem(config.food().getId()))
		{
			Rs2Player.useFood();
			scheduleNextInteraction();
			return true;
		}
		if (!Rs2Bank.hasItem(config.food().getId()))
		{
			Microbot.showMessage("Missing food in the bank.");
			Microbot.stopPlugin(plugin);
			return true;
		}
		Rs2Bank.withdrawOne(config.food().getId());
		scheduleNextInteraction();
		return true;
	}

	private boolean isInteractionDelayComplete()
	{
		return System.currentTimeMillis() >= nextInteractionAtMs;
	}

	private void scheduleNextInteraction()
	{
		nextInteractionAtMs = System.currentTimeMillis() + ThreadLocalRandom.current().nextLong(600, 1001);
	}

	private boolean hasStateChanged()
	{
		if (Microbot.isDebug())
		{
			Microbot.log("State: " + state);
		}
		if (state == null)
		{
			return true;
		}
		if (state == OuraniaState.BANKING && Rs2Bank.isOpen())
		{
			return false;
		}
		return updateState() != state;
	}

	private OuraniaState updateState()
	{
		if (hasRequiredItems() && !isNearAltar())
		{
			return OuraniaState.RUNNING_TO_ALTAR;
		}
		if (hasRequiredItems() && isNearAltar())
		{
			return OuraniaState.CRAFTING;
		}
		if ((!hasRequiredItems() && isNearAltar()) || (!hasRequiredItems() && !isNearEniola()))
		{
			return OuraniaState.RESETTING;
		}
		if (!hasRequiredItems() && isNearEniola())
		{
			return OuraniaState.BANKING;
		}
		return null;
	}

	private boolean hasRequiredItems()
	{
		if (Rs2Inventory.hasAnyPouch())
		{
			boolean pouchesContainEssence = !Rs2Inventory.allPouchesEmpty();
			boolean inventoryContainsEssence = Rs2Inventory.hasItem(config.essence().getItemId());
			return pouchesContainEssence || inventoryContainsEssence;
		}
		else
		{
			return Rs2Inventory.hasItem(config.essence().getItemId());
		}
	}

	private boolean isNearAltar()
	{
		return plugin.getOuraniaAltarArea().contains(Rs2Player.getWorldLocation());
	}

	private boolean isNearEniola()
	{
		Rs2NpcModel eniola = Microbot.getRs2NpcCache().query().withId(NpcID.RC_ZMI_BANKER).nearest();
		if (eniola == null)
		{
			return false;
		}
		return Rs2Player.getWorldLocation().distanceTo2D(eniola.getWorldLocation()) < 12;
	}

	private boolean isOnMassWorld()
	{
		return massWorlds.contains(Rs2Player.getWorld());
	}

	private int getDoseFromName(String potionItemName)
	{
		Pattern pattern = Pattern.compile("\\((\\d+)\\)$");
		Matcher matcher = pattern.matcher(potionItemName);
		if (matcher.find())
		{
			return Integer.parseInt(matcher.group(1));
		}
		return 0;
	}
}

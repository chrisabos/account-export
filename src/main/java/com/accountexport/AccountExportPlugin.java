package com.accountexport;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.inject.Provides;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.EquipmentInventorySlot;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.Quest;
import net.runelite.api.QuestState;
import net.runelite.api.Skill;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.StatChanged;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.DBTableID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.PluginMessage;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.util.Filepath;

/**
 * Read-only exporter. It never sends input to the game; it only reads state the client
 * already has and writes it to ~/.runelite/account-export/&lt;name&gt;.json.
 */
@Slf4j
@PluginDescriptor(
	name = "Account Export",
	internalName = "accountexport",
	description = "Writes skills, bank, inventory, gear, quests, diaries and slayer data to a JSON file",
	tags = {"export", "bank", "skills", "json", "planner"}
)
public class AccountExportPlugin extends Plugin
{
	private static final int SCHEMA_VERSION = 1;
	private static final int BOSS_TASK_ID = 98;

	private static final String[][] DIARIES = {
		{"Ardougne", "4458", "4459", "4460", "4461"},
		{"Desert", "4483", "4484", "4485", "4486"},
		{"Falador", "4462", "4463", "4464", "4465"},
		{"Fremennik", "4491", "4492", "4493", "4494"},
		{"Kandarin", "4475", "4476", "4477", "4478"},
		{"Karamja", "3578", "3599", "3611", "4566"},
		{"Kourend & Kebos", "7925", "7926", "7927", "7928"},
		{"Lumbridge & Draynor", "4495", "4496", "4497", "4498"},
		{"Morytania", "4487", "4488", "4489", "4490"},
		{"Varrock", "4479", "4480", "4481", "4482"},
		{"Western Provinces", "4471", "4472", "4473", "4474"},
		{"Wilderness", "4466", "4467", "4468", "4469"},
	};
	private static final String[] TIERS = {"easy", "medium", "hard", "elite"};

	private static final String[] SLAYER_MASTERS = {
		"none", "Turael", "Mazchna", "Vannaka", "Chaeldar", "Duradel", "Nieve", "Krystilia", "Konar", "Spria", "Mortimer"
	};

	@Inject
	private Client client;

	@Inject
	private ItemManager itemManager;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private ScheduledExecutorService executor;

	@Inject
	private Gson gson;

	@Inject
	private AccountExportConfig config;

	@Inject
	private EventBus eventBus;

	// All files live in RuneLite's per-plugin folder: ~/.runelite/plugin-data/accountexport/
	private volatile Filepath dataDir;

	private volatile TodoList todo;
	private final Set<String> todoDone = new LinkedHashSet<>();
	private long todoFileModified;
	private int ticksSinceTodoCheck;

	private AccountExportPanel panel;
	private NavigationButton navButton;

	private JsonObject snapshot;
	private String playerName;
	private boolean loadPending;
	private boolean dirty;
	private long lastWriteMillis;
	private volatile Filepath currentFile;

	@Provides
	AccountExportConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(AccountExportConfig.class);
	}

	@Override
	protected void startUp() throws IOException
	{
		dataDir = getPluginDirectory();
		dataDir.createDirectories();
		panel = new AccountExportPanel(dataDir.toString(), () -> currentFile, this::requestSave, () -> executor.execute(this::loadTodo),
			this::toggleTodo, this::goTo);
		executor.execute(this::loadTodo);
		navButton = NavigationButton.builder()
			.tooltip("Account Export")
			.icon(makeIcon())
			.priority(10)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);

		if (client.getGameState() == GameState.LOGGED_IN)
		{
			loadPending = true;
		}
	}

	@Override
	protected void shutDown()
	{
		clientToolbar.removeNavigation(navButton);
		snapshot = null;
		playerName = null;
		currentFile = null;
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		if (event.getGameState() == GameState.LOGGED_IN)
		{
			if (snapshot == null)
			{
				loadPending = true;
			}
		}
		else if (event.getGameState() == GameState.LOGIN_SCREEN || event.getGameState() == GameState.HOPPING)
		{
			if (snapshot != null && dirty)
			{
				// Only flush what is already captured; skills and varbits are not reliable once logged out.
				writeSnapshot(false);
			}
			if (event.getGameState() == GameState.LOGIN_SCREEN)
			{
				snapshot = null;
				playerName = null;
			}
		}
	}

	@Subscribe
	public void onGameTick(GameTick tick)
	{
		if (++ticksSinceTodoCheck >= 17)
		{
			// About every 10 seconds, pick up a todo.json that Claude or you just dropped in the folder.
			ticksSinceTodoCheck = 0;
			if (lastModified(todoFile()) != todoFileModified)
			{
				executor.execute(this::loadTodo);
			}
		}

		if (loadPending)
		{
			Player local = client.getLocalPlayer();
			if (local == null || local.getName() == null)
			{
				return;
			}
			loadPending = false;
			playerName = local.getName();
			currentFile = dataDir.join(sanitize(playerName) + ".json");
			snapshot = readExisting(currentFile);
			captureContainer(InventoryID.INV);
			captureContainer(InventoryID.WORN);
			captureContainer(InventoryID.BANK);
			captureContainer(InventoryID.SEED_VAULT);
			captureContainer(InventoryID.LOOTING_BAG);
			writeSnapshot(true);
			return;
		}

		if (snapshot == null)
		{
			return;
		}

		long interval = config.writeIntervalSeconds() * 1000L;
		if (dirty && System.currentTimeMillis() - lastWriteMillis >= interval)
		{
			writeSnapshot(true);
		}
	}

	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged event)
	{
		if (snapshot == null)
		{
			return;
		}
		int id = event.getContainerId();
		if (id == InventoryID.INV || id == InventoryID.WORN || id == InventoryID.BANK
			|| id == InventoryID.SEED_VAULT || id == InventoryID.LOOTING_BAG)
		{
			putContainer(id, event.getItemContainer());
			dirty = true;
		}
	}

	@Subscribe
	public void onStatChanged(StatChanged event)
	{
		dirty = true;
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		int varp = event.getVarpId();
		int varbit = event.getVarbitId();
		if (varp == VarPlayerID.SLAYER_COUNT || varp == VarPlayerID.SLAYER_TARGET || varp == VarPlayerID.QP
			|| varbit == VarbitID.SLAYER_POINTS || varbit == VarbitID.SLAYER_TASKS_COMPLETED)
		{
			dirty = true;
		}
	}

	private void requestSave()
	{
		// Called from the Swing panel; game state must be read on the client thread.
		clientThreadInvoke(() ->
		{
			if (snapshot == null)
			{
				panel.setStatus("Log in first.");
				return;
			}
			writeSnapshot(true);
		});
	}

	@Inject
	private net.runelite.client.callback.ClientThread clientThread;

	private void clientThreadInvoke(Runnable r)
	{
		clientThread.invokeLater(r);
	}

	// ---- to-do list ----

	private synchronized void loadTodo()
	{
		Filepath todoFile = todoFile();
		todoFileModified = lastModified(todoFile);
		TodoList list = null;
		if (todoFile.exists())
		{
			try (BufferedReader reader = todoFile.openBufferedReader())
			{
				list = gson.fromJson(reader, TodoList.class);
			}
			catch (Exception e)
			{
				log.warn("Could not read {}", todoFile, e);
				panel.setStatus("todo.json could not be read: " + e.getMessage());
			}
		}
		todo = list;

		todoDone.clear();
		Filepath progressFile = dataDir.join("todo-progress.json");
		if (list != null && progressFile.exists())
		{
			try (BufferedReader reader = progressFile.openBufferedReader())
			{
				JsonObject progress = gson.fromJson(reader, JsonObject.class);
				String listKey = todoKey(list);
				if (progress.has("list") && listKey.equals(progress.get("list").getAsString()) && progress.has("done"))
				{
					for (JsonElement e : progress.getAsJsonArray("done"))
					{
						todoDone.add(e.getAsString());
					}
				}
			}
			catch (Exception e)
			{
				log.warn("Could not read {}", progressFile, e);
			}
		}
		panel.showTodo(list, new LinkedHashSet<>(todoDone));
		dirty = true;
	}

	private synchronized void toggleTodo(String id, boolean done)
	{
		if (done)
		{
			todoDone.add(id);
		}
		else
		{
			todoDone.remove(id);
		}
		final TodoList list = todo;
		final Set<String> copy = new LinkedHashSet<>(todoDone);
		panel.showTodo(list, copy);
		dirty = true;
		executor.execute(() ->
		{
			JsonObject progress = new JsonObject();
			progress.addProperty("list", list == null ? "" : todoKey(list));
			progress.addProperty("updatedAt", Instant.now().toString());
			JsonArray arr = new JsonArray();
			copy.forEach(arr::add);
			progress.add("done", arr);
			try
			{
				dataDir.join("todo-progress.json").write(gson.toJson(progress));
			}
			catch (IOException e)
			{
				log.warn("Could not save to-do progress", e);
			}
		});
	}

	private static String todoKey(TodoList list)
	{
		return (list.date != null ? list.date : "") + "|" + (list.generatedAt != null ? list.generatedAt : "");
	}

	private void goTo(TodoList.Location loc)
	{
		final WorldPoint target = new WorldPoint(loc.x, loc.y, loc.plane);
		clientThread.invokeLater(() ->
		{
			Map<String, Object> data = new HashMap<>();
			data.put("target", target);
			// Start is left out, so Shortest Path routes from where you are standing.
			eventBus.post(new PluginMessage("shortestpath", "path", data));
			panel.setStatus("Sent " + (loc.label != null ? loc.label : target.toString())
				+ " to Shortest Path. If no route shows, check that the Shortest Path plugin is installed and on.");
		});
	}

	private JsonObject todoJson()
	{
		TodoList list = todo;
		JsonObject t = new JsonObject();
		if (list == null)
		{
			return t;
		}
		int total = 0;
		if (list.sections != null)
		{
			for (TodoList.Section s : list.sections)
			{
				total += s.items == null ? 0 : s.items.size();
			}
		}
		t.addProperty("title", list.title);
		t.addProperty("date", list.date);
		t.addProperty("generatedAt", list.generatedAt);
		t.addProperty("total", total);
		JsonArray done = new JsonArray();
		synchronized (this)
		{
			todoDone.forEach(done::add);
		}
		t.add("done", done);
		return t;
	}

	// ---- capture ----

	private void captureContainer(int id)
	{
		ItemContainer c = client.getItemContainer(id);
		if (c != null)
		{
			putContainer(id, c);
		}
	}

	private void putContainer(int id, ItemContainer container)
	{
		String key;
		String seenKey;
		switch (id)
		{
			case InventoryID.INV:
				key = "inventory";
				seenKey = null;
				break;
			case InventoryID.WORN:
				snapshot.add("equipment", equipmentJson(container));
				return;
			case InventoryID.BANK:
				key = "bank";
				seenKey = "bankCapturedAt";
				break;
			case InventoryID.SEED_VAULT:
				key = "seedVault";
				seenKey = "seedVaultCapturedAt";
				break;
			case InventoryID.LOOTING_BAG:
				key = "lootingBag";
				seenKey = "lootingBagCapturedAt";
				break;
			default:
				return;
		}

		JsonArray items = itemsJson(container.getItems());
		snapshot.add(key, items);
		if (seenKey != null)
		{
			snapshot.addProperty(seenKey, Instant.now().toString());
		}
		if (id == InventoryID.BANK)
		{
			long ge = 0;
			long ha = 0;
			for (JsonElement e : items)
			{
				JsonObject o = e.getAsJsonObject();
				long qty = o.get("qty").getAsLong();
				ha += qty * o.get("ha").getAsLong();
				if (o.has("ge"))
				{
					ge += qty * o.get("ge").getAsLong();
				}
			}
			JsonObject totals = new JsonObject();
			totals.addProperty("distinctItems", items.size());
			totals.addProperty("geValue", ge);
			totals.addProperty("haValue", ha);
			snapshot.add("bankTotals", totals);
		}
	}

	private JsonArray itemsJson(Item[] items)
	{
		JsonArray arr = new JsonArray();
		if (items == null)
		{
			return arr;
		}
		boolean ge = config.includeGePrices();
		for (Item item : items)
		{
			if (item.getId() <= 0 || item.getQuantity() <= 0)
			{
				continue;
			}
			ItemComposition comp = itemManager.getItemComposition(item.getId());
			if (comp.getPlaceholderTemplateId() != -1)
			{
				continue;
			}
			arr.add(itemJson(item, comp, ge));
		}
		return arr;
	}

	private JsonObject itemJson(Item item, ItemComposition comp, boolean ge)
	{
		JsonObject o = new JsonObject();
		o.addProperty("id", item.getId());
		o.addProperty("name", comp.getName());
		o.addProperty("qty", item.getQuantity());
		if (comp.getNote() != -1)
		{
			o.addProperty("noted", true);
		}
		o.addProperty("ha", comp.getHaPrice());
		if (ge)
		{
			o.addProperty("ge", itemManager.getItemPrice(itemManager.canonicalize(item.getId())));
		}
		return o;
	}

	private JsonObject equipmentJson(ItemContainer container)
	{
		JsonObject eq = new JsonObject();
		boolean ge = config.includeGePrices();
		for (EquipmentInventorySlot slot : EquipmentInventorySlot.values())
		{
			Item item = container.getItem(slot.getSlotIdx());
			if (item == null || item.getId() <= 0)
			{
				continue;
			}
			ItemComposition comp = itemManager.getItemComposition(item.getId());
			eq.add(slot.name().toLowerCase(), itemJson(item, comp, ge));
		}
		return eq;
	}

	private JsonObject playerJson()
	{
		JsonObject p = new JsonObject();
		Player local = client.getLocalPlayer();
		p.addProperty("name", playerName);
		if (local != null)
		{
			p.addProperty("combatLevel", local.getCombatLevel());
		}
		int type = client.getVarbitValue(VarbitID.IRONMAN);
		String[] types = {"normal", "ironman", "ultimate ironman", "hardcore ironman", "group ironman", "hardcore group ironman", "unranked group ironman"};
		p.addProperty("accountType", type >= 0 && type < types.length ? types[type] : "unknown (" + type + ")");
		int book = client.getVarbitValue(VarbitID.SPELLBOOK);
		String[] books = {"standard", "ancient", "lunar", "arceuus"};
		p.addProperty("spellbook", book >= 0 && book < books.length ? books[book] : "unknown (" + book + ")");
		p.addProperty("questPoints", client.getVarpValue(VarPlayerID.QP));
		return p;
	}

	private JsonObject skillsJson()
	{
		JsonObject s = new JsonObject();
		long totalXp = 0;
		for (Skill skill : Skill.values())
		{
			JsonObject o = new JsonObject();
			int xp = client.getSkillExperience(skill);
			totalXp += xp;
			o.addProperty("level", client.getRealSkillLevel(skill));
			o.addProperty("boosted", client.getBoostedSkillLevel(skill));
			o.addProperty("xp", xp);
			s.add(skill.getName(), o);
		}
		JsonObject overall = new JsonObject();
		overall.addProperty("level", client.getTotalLevel());
		overall.addProperty("xp", totalXp);
		s.add("Overall", overall);
		return s;
	}

	private JsonObject questsJson()
	{
		JsonObject done = new JsonObject();
		JsonArray finished = new JsonArray();
		JsonArray inProgress = new JsonArray();
		JsonArray notStarted = new JsonArray();
		for (Quest q : Quest.values())
		{
			QuestState state;
			try
			{
				state = q.getState(client);
			}
			catch (Exception e)
			{
				continue;
			}
			if (state == QuestState.FINISHED)
			{
				finished.add(q.getName());
			}
			else if (state == QuestState.IN_PROGRESS)
			{
				inProgress.add(q.getName());
			}
			else
			{
				notStarted.add(q.getName());
			}
		}
		done.add("finished", finished);
		done.add("inProgress", inProgress);
		done.add("notStarted", notStarted);
		return done;
	}

	private JsonObject diariesJson()
	{
		JsonObject d = new JsonObject();
		for (String[] row : DIARIES)
		{
			JsonObject region = new JsonObject();
			boolean karamja = row[0].equals("Karamja");
			for (int t = 0; t < 4; t++)
			{
				int v = client.getVarbitValue(Integer.parseInt(row[t + 1]));
				// Karamja easy/medium/hard store 2 when complete; every other tier stores 1.
				boolean complete = karamja && t < 3 ? v >= 2 : v >= 1;
				region.addProperty(TIERS[t], complete);
				if (karamja && t < 3)
				{
					region.addProperty(TIERS[t] + "Raw", v);
				}
			}
			d.add(row[0], region);
		}
		return d;
	}

	private JsonObject slayerJson()
	{
		JsonObject s = new JsonObject();
		s.addProperty("points", client.getVarbitValue(VarbitID.SLAYER_POINTS));
		s.addProperty("taskStreak", client.getVarbitValue(VarbitID.SLAYER_TASKS_COMPLETED));
		s.addProperty("wildernessTaskStreak", client.getVarbitValue(VarbitID.SLAYER_WILDERNESS_TASKS_COMPLETED));
		int master = client.getVarbitValue(VarbitID.SLAYER_MASTER);
		s.addProperty("currentMasterId", master);
		s.addProperty("currentMaster", master >= 0 && master < SLAYER_MASTERS.length ? SLAYER_MASTERS[master] : "unknown");

		JsonObject task = new JsonObject();
		int amount = client.getVarpValue(VarPlayerID.SLAYER_COUNT);
		task.addProperty("remaining", amount);
		if (amount > 0)
		{
			int taskId = client.getVarpValue(VarPlayerID.SLAYER_TARGET);
			String name = null;
			if (taskId == BOSS_TASK_ID)
			{
				List<Integer> bossRows = client.getDBRowsByValue(DBTableID.SlayerTaskSublist.ID,
					DBTableID.SlayerTaskSublist.COL_TASK_SUBTABLE_ID, 0, client.getVarbitValue(VarbitID.SLAYER_TARGET_BOSSID));
				if (!bossRows.isEmpty())
				{
					int row = (Integer) client.getDBTableField(bossRows.get(0), DBTableID.SlayerTaskSublist.COL_TASK, 0)[0];
					name = (String) client.getDBTableField(row, DBTableID.SlayerTask.COL_NAME_UPPERCASE, 0)[0];
				}
			}
			else
			{
				name = taskName(taskId);
			}
			task.addProperty("creature", name);
			task.addProperty("initialAmount", client.getVarpValue(VarPlayerID.SLAYER_COUNT_ORIGINAL));
			int areaId = client.getVarpValue(VarPlayerID.SLAYER_AREA);
			if (areaId > 0)
			{
				List<Integer> areaRows = client.getDBRowsByValue(DBTableID.SlayerArea.ID, DBTableID.SlayerArea.COL_AREA_ID, 0, areaId);
				if (!areaRows.isEmpty())
				{
					task.addProperty("location", (String) client.getDBTableField(areaRows.get(0), DBTableID.SlayerArea.COL_AREA_NAME_IN_HELPER, 0)[0]);
				}
			}
		}
		s.add("task", task);

		JsonObject unlocks = new JsonObject();
		for (Map.Entry<String, Integer> e : SlayerVarbits.REWARDS.entrySet())
		{
			int v = client.getVarbitValue(e.getValue());
			if (v != 0)
			{
				unlocks.addProperty(e.getKey().substring("SLAYER_".length()).toLowerCase(), v);
			}
		}
		s.add("rewardsUnlocked", unlocks);

		JsonObject blocks = new JsonObject();
		for (Map.Entry<String, Integer> e : SlayerVarbits.BLOCKS.entrySet())
		{
			int id = client.getVarbitValue(e.getValue());
			if (id <= 0)
			{
				continue;
			}
			String slot = e.getKey().substring("SLAYER_BLOCKED_".length());
			String masterName = slot.substring(0, slot.lastIndexOf('_')).toLowerCase();
			JsonArray list = blocks.has(masterName) ? blocks.getAsJsonArray(masterName) : new JsonArray();
			String n = taskName(id);
			list.add(n != null ? n : "task id " + id);
			blocks.add(masterName, list);
		}
		s.add("blockedTasks", blocks);
		return s;
	}

	private String taskName(int taskId)
	{
		try
		{
			List<Integer> rows = client.getDBRowsByValue(DBTableID.SlayerTask.ID, DBTableID.SlayerTask.COL_ID, 0, taskId);
			if (rows.isEmpty())
			{
				return null;
			}
			return (String) client.getDBTableField(rows.get(0), DBTableID.SlayerTask.COL_NAME_UPPERCASE, 0)[0];
		}
		catch (Exception e)
		{
			return null;
		}
	}

	// ---- write ----

	private void writeSnapshot(boolean capture)
	{
		if (snapshot == null)
		{
			return;
		}
		if (capture)
		{
			capture();
		}
		writeFile();
	}

	private void capture()
	{
		try
		{
			snapshot.addProperty("schemaVersion", SCHEMA_VERSION);
			snapshot.addProperty("exportedAt", Instant.now().toString());
			snapshot.add("player", playerJson());
			snapshot.add("skills", skillsJson());
			snapshot.add("quests", questsJson());
			snapshot.add("achievementDiaries", diariesJson());
			snapshot.add("slayer", slayerJson());
			snapshot.add("todoProgress", todoJson());
		}
		catch (Exception e)
		{
			log.warn("Account export capture failed", e);
		}
	}

	private void writeFile()
	{

		final String json = gson.newBuilder().setPrettyPrinting().create().toJson(snapshot);
		final Filepath target = currentFile;
		dirty = false;
		lastWriteMillis = System.currentTimeMillis();
		executor.execute(() ->
		{
			try
			{
				Filepath tmp = dataDir.join(target.getFileName() + ".tmp");
				tmp.write(json);
				tmp.moveTo(target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
				panel.setStatus("Saved " + target.getFileName() + " at " + java.time.LocalTime.now().withNano(0)
					+ (snapshot != null && snapshot.has("bank") ? "" : ". Open your bank once to include it."));
			}
			catch (IOException e)
			{
				log.warn("Account export write failed", e);
				panel.setStatus("Save failed: " + e.getMessage());
			}
		});
	}

	private Filepath todoFile()
	{
		return dataDir.join("todo.json");
	}

	private static long lastModified(Filepath f)
	{
		try
		{
			return f.exists() ? f.getLastModifiedTime().toMillis() : 0;
		}
		catch (IOException e)
		{
			return 0;
		}
	}

	private JsonObject readExisting(Filepath f)
	{
		if (f.exists())
		{
			try (BufferedReader reader = f.openBufferedReader())
			{
				JsonElement el = gson.fromJson(reader, JsonElement.class);
				if (el.isJsonObject())
				{
					// Keeps bank, seed vault and looting bag from earlier sessions until they are seen again.
					return el.getAsJsonObject();
				}
			}
			catch (Exception e)
			{
				log.warn("Ignoring unreadable export file {}", f, e);
			}
		}
		return new JsonObject();
	}

	private static String sanitize(String name)
	{
		return name.replaceAll("[^A-Za-z0-9 _-]", "_").trim();
	}

	private static BufferedImage makeIcon()
	{
		BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = img.createGraphics();
		g.setColor(new Color(0xD9A441));
		g.fillRoundRect(1, 1, 14, 14, 4, 4);
		g.setColor(new Color(0x2B2B2B));
		g.fillRect(4, 4, 8, 2);
		g.fillRect(4, 7, 8, 2);
		g.fillRect(4, 10, 5, 2);
		g.dispose();
		return img;
	}
}

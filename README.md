# Account Export (RuneLite plugin)

Read-only plugin. It never clicks, moves or sends input. It reads what your client already knows and
writes it to `~/.runelite/plugin-data/accountexport/<your name>.json`, and shows a to-do list in the sidebar
with a **Go** button per task that asks the Shortest Path plugin to draw the route.

## What the export holds
- Player: combat level, account type, spellbook, quest points
- Skills: level, boosted level and XP for every skill, plus total
- Inventory, equipment, bank, seed vault, looting bag (name, id, qty, alch value, GE price)
  - The bank only updates when you open it. The last bank seen is kept between sessions.
- Quests: finished, in progress, not started
- Achievement diaries: every region and tier
- Slayer: current task, location, amount left, master, points, streaks, every reward unlock
  (unlocks, extends, helm recolours, toggles) and your blocked tasks per master
- To-do progress: which items on today's list you ticked

## Install (developer mode, since it is not on the Plugin Hub)
1. Install **Java 17** (Temurin 17 JDK). Newer versions such as Java 24 fail with a Gradle error.
   If you have several Javas, make sure `JAVA_HOME` points at the 17 install
   (check with `java -version` in a new command window).
2. In this folder run `./gradlew run` (Windows: `gradlew.bat run`). RuneLite opens in developer
   mode with Account Export loaded.
3. Sign in with RuneLite's own Jagex account panel (the official dev flow, RuneLite 1.13.9+): in the
   right-hand sidebar hover the icons near the top for the one called **Jagex Accounts** (if the
   sidebar is hidden, press Ctrl+F11 or click the small arrow on the right edge). Click
   **Add Jagex Account**, finish the Jagex login window, pick your character, **Play Now**.
   You do not go through the Jagex Launcher at all for the dev client.
   Do not use the old `--insecure-write-credentials` trick; if a `~/.runelite/credentials.properties`
   file exists, delete it.
4. Install **Shortest Path** from the Plugin Hub in that client.
5. Log in and open your bank once. The file appears in `~/.runelite/plugin-data/accountexport/`.

## Getting the export to Claude
Sidebar → Account Export → **Copy export to clipboard**, then paste it in the project, or upload
the JSON file from the folder shown at the bottom of the panel.

## The to-do list
Save Claude's list as `~/.runelite/plugin-data/accountexport/todo.json` (a sample is in `examples/todo.json`).
The panel picks up changes within about 10 seconds, or press **Reload to-do list**. Ticks are saved
in `todo-progress.json` and reset when a new list arrives.

Each task: `id`, `text`, optional `detail`, optional `location` `{x, y, plane, label}`.
With a location, **Go** posts `PluginMessage("shortestpath", "path", {target: WorldPoint})`,
so Shortest Path routes from where you stand.

## Rules check (2026-12-06)
Checked against RuneLite's Plugin Hub rules and rejected-features list (wiki, updated 2026-12-02).
- No input automation, menu changes, overlays, chat typing, other plugins' configs, reflection,
  subprocesses or network calls. Files only go through `Filepath` in the plugin-data folder.
- The Go button only sets Shortest Path's target through its public message API, the same as
  right-clicking the world map.
- Export is local only and written at most once every 2 minutes by default, and only when something changed.

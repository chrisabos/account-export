package com.accountexport;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.Range;

@ConfigGroup(AccountExportConfig.GROUP)
public interface AccountExportConfig extends Config
{
	String GROUP = "accountexport";

	@ConfigItem(
		keyName = "writeIntervalSeconds",
		name = "Save every (seconds)",
		description = "How often the export file is refreshed while logged in. Changes are saved at most this often, and once more when you log out or hop.",
		position = 1
	)
	@Range(min = 60, max = 3600)
	default int writeIntervalSeconds()
	{
		return 120;
	}

	@ConfigItem(
		keyName = "includeGePrices",
		name = "Include GE prices",
		description = "Adds the guide price of each item, handy for valuing the bank even on an ironman.",
		position = 2
	)
	default boolean includeGePrices()
	{
		return true;
	}
}

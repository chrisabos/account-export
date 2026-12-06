package com.accountexport;

import java.util.ArrayList;
import java.util.List;

/** Shape of todo.json, written by Claude and read by the plugin. */
class TodoList
{
	String title;
	String date;
	String generatedAt;
	List<Section> sections = new ArrayList<>();

	static class Section
	{
		String name;
		List<Task> items = new ArrayList<>();
	}

	static class Task
	{
		String id;
		String text;
		String detail;
		Location location;
	}

	static class Location
	{
		int x;
		int y;
		int plane;
		String label;
	}
}

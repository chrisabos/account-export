package com.accountexport;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.BufferedReader;
import java.util.stream.Collectors;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.util.Filepath;

class AccountExportPanel extends PluginPanel
{
	private final JLabel status = new JLabel();
	private final JLabel todoHeader = new JLabel();
	private final JPanel todoBody = new JPanel();

	private final BiConsumer<String, Boolean> onToggle;
	private final Consumer<TodoList.Location> onGo;

	AccountExportPanel(String folder, Supplier<Filepath> currentFile, Runnable saveNow, Runnable reloadTodo,
		BiConsumer<String, Boolean> onToggle, Consumer<TodoList.Location> onGo)
	{
		this.onToggle = onToggle;
		this.onGo = onGo;

		setLayout(new BorderLayout(0, 8));

		JPanel top = new JPanel();
		top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));

		todoHeader.setFont(FontManager.getRunescapeBoldFont());
		todoHeader.setText("To-do");
		todoHeader.setAlignmentX(LEFT_ALIGNMENT);
		top.add(todoHeader);
		top.add(Box.createVerticalStrut(4));

		todoBody.setLayout(new BoxLayout(todoBody, BoxLayout.Y_AXIS));
		todoBody.setAlignmentX(LEFT_ALIGNMENT);
		top.add(todoBody);
		top.add(Box.createVerticalStrut(12));

		JPanel buttons = new JPanel(new GridLayout(0, 1, 0, 6));
		buttons.setAlignmentX(LEFT_ALIGNMENT);

		JButton reload = new JButton("Reload to-do list");
		reload.addActionListener(e -> reloadTodo.run());
		buttons.add(reload);

		JButton save = new JButton("Save export now");
		save.addActionListener(e -> saveNow.run());
		buttons.add(save);

		JButton copy = new JButton("Copy export to clipboard");
		copy.addActionListener(e ->
		{
			Filepath f = currentFile.get();
			if (f == null || !f.exists())
			{
				setStatus("Nothing exported yet. Log in first.");
				return;
			}
			try (BufferedReader reader = f.openBufferedReader())
			{
				String json = reader.lines().collect(Collectors.joining("\n"));
				Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(json), null);
				setStatus("Copied " + f.getFileName() + " (" + json.length() / 1024 + " KB). Paste it into your planner.");
			}
			catch (Exception ex)
			{
				setStatus("Could not read the export: " + ex.getMessage());
			}
		});
		buttons.add(copy);

		top.add(buttons);

		top.add(Box.createVerticalStrut(8));
		JLabel where = new JLabel(html("Files are in " + folder));
		where.setForeground(Color.GRAY);
		where.setAlignmentX(LEFT_ALIGNMENT);
		top.add(where);

		top.add(Box.createVerticalStrut(8));
		status.setAlignmentX(LEFT_ALIGNMENT);
		top.add(status);
		setStatus("Log in, then open your bank once so it gets captured.");

		add(top, BorderLayout.NORTH);
		showTodo(null, Set.of());
	}

	void setStatus(String text)
	{
		SwingUtilities.invokeLater(() -> status.setText("<html><body style='width:190px'>" + escape(text) + "</body></html>"));
	}

	void showTodo(TodoList list, Set<String> done)
	{
		SwingUtilities.invokeLater(() ->
		{
			todoBody.removeAll();
			if (list == null || list.sections == null || list.sections.isEmpty())
			{
				todoHeader.setText("To-do");
				todoBody.add(wrap(new JLabel(html("No to-do list yet. Save one as todo.json in the folder shown below, then press Reload."))));
			}
			else
			{
				int total = 0;
				int finished = 0;
				for (TodoList.Section s : list.sections)
				{
					JLabel name = new JLabel(s.name == null ? "" : s.name);
					name.setFont(FontManager.getRunescapeSmallFont());
					name.setForeground(ColorScheme.BRAND_ORANGE);
					name.setBorder(BorderFactory.createEmptyBorder(6, 0, 2, 0));
					todoBody.add(wrap(name));
					if (s.items == null)
					{
						continue;
					}
					for (TodoList.Task t : s.items)
					{
						total++;
						boolean isDone = t.id != null && done.contains(t.id);
						if (isDone)
						{
							finished++;
						}
						todoBody.add(row(t, isDone));
					}
				}
				String title = list.title != null ? list.title : "To-do";
				todoHeader.setText(title + "  (" + finished + "/" + total + ")");
			}
			todoBody.revalidate();
			todoBody.repaint();
		});
	}

	private JPanel row(TodoList.Task t, boolean isDone)
	{
		JPanel row = new JPanel(new BorderLayout(4, 0));
		row.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		row.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
		row.setAlignmentX(LEFT_ALIGNMENT);

		JCheckBox box = new JCheckBox();
		box.setSelected(isDone);
		box.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		box.setEnabled(t.id != null);
		box.addActionListener(e -> onToggle.accept(t.id, box.isSelected()));
		row.add(box, BorderLayout.WEST);

		String text = "<b>" + escape(t.text == null ? "" : t.text) + "</b>";
		if (t.detail != null && !t.detail.isEmpty())
		{
			text += "<br><span style='color:#a5a5a5'>" + escape(t.detail) + "</span>";
		}
		JLabel label = new JLabel("<html><body style='width:120px'>" + text + "</body></html>");
		label.setForeground(isDone ? Color.GRAY : Color.WHITE);
		row.add(label, BorderLayout.CENTER);

		if (t.location != null)
		{
			JButton go = new JButton("Go");
			go.setToolTipText("Path there with Shortest Path" + (t.location.label != null ? ": " + t.location.label : ""));
			go.setPreferredSize(new Dimension(44, 24));
			go.addActionListener(e -> onGo.accept(t.location));
			JPanel east = new JPanel(new BorderLayout());
			east.setBackground(ColorScheme.DARKER_GRAY_COLOR);
			east.add(go, BorderLayout.NORTH);
			row.add(east, BorderLayout.EAST);
		}

		JPanel outer = new JPanel(new BorderLayout());
		outer.setBorder(BorderFactory.createEmptyBorder(0, 0, 3, 0));
		outer.setAlignmentX(LEFT_ALIGNMENT);
		outer.add(row);
		return outer;
	}

	private static JPanel wrap(JLabel l)
	{
		JPanel p = new JPanel(new BorderLayout());
		p.setAlignmentX(LEFT_ALIGNMENT);
		p.add(l);
		return p;
	}

	private static String html(String s)
	{
		return "<html><body style='width:190px'>" + escape(s) + "</body></html>";
	}

	private static String escape(String s)
	{
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}
}

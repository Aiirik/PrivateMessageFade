package com.privatemessagefade;

import java.awt.Canvas;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.GameState;
import net.runelite.api.events.BeforeRender;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.api.events.ScriptPreFired;
import net.runelite.api.gameval.InterfaceID.PmChat;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.gameval.VarClientID;
import net.runelite.api.vars.InputType;
import net.runelite.api.widgets.Widget;
import net.runelite.client.RuneLite;
import net.runelite.client.config.RuneLiteConfig;
import net.runelite.client.externalplugins.ExternalPluginManager;
import net.runelite.client.input.KeyListener;
import net.runelite.client.ui.overlay.components.LayoutableRenderableEntity;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class PrivateMessageFadePluginTest
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(PrivateMessageFadePlugin.class);
		RuneLite.main(args);
	}

	@Test
	public void onlyPlayerPmWidgetsFadeThenHide() throws Exception
	{
		final SplitChat chat = new SplitChat();
		final TestWidget broadcast = chat.addRow(0, 2064, "An event is starting soon!");
		final TestWidget countdown = chat.addRow(1, null, "System update in: 5:00");
		final TestWidget notice = chat.addRow(2, null, "Alice has logged in.");
		final TestWidget pmPrefix = chat.addRow(3, 88, "To Alice:");
		final TestWidget pmBody = chat.addText(13, "I saw the system update in chat");
		final TestWidget emptyRow = chat.addText(16, "");
		emptyRow.hidden = true;
		broadcast.opacity = 37;
		pmBody.opacity = 21;

		final PrivateMessageFadePlugin plugin = chat.createPlugin();
		setField(plugin, "lastActivityMillis", System.currentTimeMillis() - 15_000);
		plugin.onBeforeRender(new BeforeRender());

		assertFalse(pmPrefix.hidden);
		assertTrue(pmPrefix.opacity > 0);
		assertFalse(pmBody.hidden);
		assertTrue(pmBody.opacity > 21);

		setField(plugin, "lastActivityMillis", 0L);
		plugin.onBeforeRender(new BeforeRender());

		assertTrue(pmPrefix.hidden);
		assertTrue(pmBody.hidden);
		assertTrue(chat.rows[3].hidden);
		assertFalse(broadcast.hidden);
		assertEquals(37, broadcast.opacity);
		assertFalse(countdown.hidden);
		assertEquals(0, countdown.opacity);
		assertFalse(notice.hidden);
		assertEquals(0, notice.opacity);
		assertTrue(emptyRow.hidden);
		assertFalse(chat.container.hidden);
	}

	@Test
	public void broadcastCanReuseFadedPmWidgets() throws Exception
	{
		final SplitChat chat = new SplitChat();
		final TestWidget prefix = chat.addRow(0, 88, "From Alice:");
		final TestWidget body = chat.addText(1, "Hello");
		prefix.opacity = 24;
		final PrivateMessageFadePlugin plugin = chat.createPlugin();

		setField(plugin, "lastActivityMillis", System.currentTimeMillis() - 15_000);
		plugin.onBeforeRender(new BeforeRender());
		assertTrue(prefix.opacity > 24);
		setField(plugin, "lastActivityMillis", 0L);
		plugin.onBeforeRender(new BeforeRender());
		assertTrue(prefix.hidden);
		assertTrue(body.hidden);

		plugin.onChatMessage(message(ChatMessageType.BROADCAST));
		plugin.onScriptPreFired(new ScriptPreFired(89));
		assertFalse(chat.rows[0].hidden);
		assertFalse(prefix.hidden);
		assertEquals(24, prefix.opacity);
		assertFalse(body.hidden);

		// The client reuses the first child as broadcast text and hides the old second child.
		chat.rows[0].menuScript = 2064;
		prefix.text = "A broadcast from a plugin";
		body.hidden = true;
		plugin.onBeforeRender(new BeforeRender());

		assertFalse(prefix.hidden);
		assertEquals(24, prefix.opacity);
		assertTrue(body.hidden);
	}

	@Test
	public void broadcastArrivingAfterAnEmptyRebuildIsVisible() throws Exception
	{
		final SplitChat chat = new SplitChat();
		final TestWidget slot = chat.addText(0, "");
		slot.hidden = true;
		final PrivateMessageFadePlugin plugin = chat.createPlugin();
		plugin.onBeforeRender(new BeforeRender());

		plugin.onChatMessage(message(ChatMessageType.BROADCAST));
		plugin.onScriptPreFired(new ScriptPreFired(89));
		chat.rows[0].menuScript = 2064;
		slot.text = "A game broadcast";
		slot.hidden = false;
		plugin.onBeforeRender(new BeforeRender());

		assertFalse(slot.hidden);
		assertEquals(0, slot.opacity);
		assertEquals(0, plugin.getUnreadCount());
	}

	@Test
	public void friendNoticesLeaveTheUnreadCountAndPmTimerAlone() throws Exception
	{
		final SplitChat chat = new SplitChat();
		final TestWidget oldPm = chat.addRow(0, 88, "From Alice:");
		final PrivateMessageFadePlugin plugin = chat.createPlugin();

		plugin.onChatMessage(message(ChatMessageType.LOGINLOGOUTNOTIFICATION));
		plugin.onBeforeRender(new BeforeRender());
		assertEquals(0, plugin.getUnreadCount());
		assertTrue(oldPm.hidden);

		plugin.onChatMessage(message(ChatMessageType.PRIVATECHAT));
		setField(plugin, "lastActivityMillis", 0L);
		plugin.onChatMessage(message(ChatMessageType.LOGINLOGOUTNOTIFICATION));
		plugin.onBeforeRender(new BeforeRender());
		assertEquals(1, plugin.getUnreadCount());
		assertTrue(plugin.shouldShowUnreadIndicator());
		assertTrue(oldPm.hidden);

		plugin.onChatMessage(message(ChatMessageType.PRIVATECHAT));
		plugin.onBeforeRender(new BeforeRender());
		assertEquals(2, plugin.getUnreadCount());
		assertFalse(plugin.shouldShowUnreadIndicator());
		assertFalse(oldPm.hidden);

		plugin.onChatMessage(message(ChatMessageType.PRIVATECHATOUT));
		assertEquals(0, plugin.getUnreadCount());
	}

	@Test
	public void manualToggleOnlyHidesPlayerPms() throws Exception
	{
		final SplitChat chat = new SplitChat();
		final TestWidget broadcast = chat.addRow(0, 2064, "An event is starting soon!");
		final TestWidget pm = chat.addRow(1, 88, "From Alice:");
		final PrivateMessageFadePlugin plugin = chat.createPlugin();
		final Method toggle = PrivateMessageFadePlugin.class.getDeclaredMethod("toggleSplitChat");
		toggle.setAccessible(true);

		toggle.invoke(plugin);
		assertTrue(pm.hidden);
		assertFalse(broadcast.hidden);

		toggle.invoke(plugin);
		assertFalse(pm.hidden);
		assertFalse(broadcast.hidden);
	}

	@Test
	public void unreadIndicatorFollowsThePmVisibilityOverrides() throws Exception
	{
		final SplitChat chat = new SplitChat();
		final PrivateMessageFadePlugin plugin = chat.createPlugin();
		setField(plugin, "config", new PrivateMessageFadeConfig()
		{
			@Override
			public boolean keepSplitChatOpenOnPrivateTab()
			{
				return true;
			}
		});
		chat.chatView = 3;
		chat.addRow(0, 88, "From Alice:");
		plugin.onChatMessage(message(ChatMessageType.PRIVATECHAT));
		setField(plugin, "lastActivityMillis", 0L);
		plugin.onBeforeRender(new BeforeRender());
		assertFalse(plugin.shouldShowUnreadIndicator());

		final Method toggle = PrivateMessageFadePlugin.class.getDeclaredMethod("toggleSplitChat");
		toggle.setAccessible(true);
		toggle.invoke(plugin);
		assertTrue(plugin.shouldShowUnreadIndicator());
	}

	@Test
	public void toggleWithNoPmRowsPreservesUnreadMessages() throws Exception
	{
		final SplitChat chat = new SplitChat();
		final PrivateMessageFadePlugin plugin = chat.createPlugin();
		chat.addRow(0, 2064, "A game broadcast");
		plugin.onChatMessage(message(ChatMessageType.PRIVATECHAT));

		final Method toggle = PrivateMessageFadePlugin.class.getDeclaredMethod("toggleSplitChat");
		toggle.setAccessible(true);
		toggle.invoke(plugin);
		assertEquals(1, plugin.getUnreadCount());
	}

	@Test
	public void unrelatedKeysSkipClientChecksAndToggleKeyStillRespectsChatInput() throws Exception
	{
		final SplitChat chat = new SplitChat();
		final PrivateMessageFadePlugin plugin = chat.createPlugin();
		final Field keyListenerField = PrivateMessageFadePlugin.class.getDeclaredField("keyListener");
		keyListenerField.setAccessible(true);
		final KeyListener listener = (KeyListener) keyListenerField.get(plugin);
		final Canvas canvas = new Canvas();

		final KeyEvent unrelated = keyPress(canvas, 0, KeyEvent.VK_A, 'a');
		listener.keyPressed(unrelated);
		assertFalse(unrelated.isConsumed());
		assertEquals(0, chat.gameStateReads);

		chat.inputMode = InputType.PRIVATE_MESSAGE.getType();
		final KeyEvent hotkey = keyPress(canvas, InputEvent.CTRL_DOWN_MASK, KeyEvent.VK_V, 'v');
		listener.keyPressed(hotkey);
		assertFalse(hotkey.isConsumed());
		assertEquals(1, chat.gameStateReads);
	}

	@Test
	public void movableWidgetYieldsOnlyToVisibleSplitChatNotices() throws Exception
	{
		final SplitChat chat = new SplitChat();
		final PrivateMessageFadePlugin plugin = chat.createPlugin();
		plugin.onChatMessage(message(ChatMessageType.PRIVATECHAT));
		setField(plugin, "lastActivityMillis", 0L);
		plugin.onChatMessage(message(ChatMessageType.LOGINLOGOUTNOTIFICATION));
		assertTrue(plugin.shouldShowMovableWidgetIndicator());
		assertFalse(plugin.shouldHideMovableWidgetForFriendNotice());

		plugin.onScriptPreFired(new ScriptPreFired(89));
		chat.filterMessage(plugin, ChatMessageType.LOGINLOGOUTNOTIFICATION, 0);
		chat.filterMessage(plugin, ChatMessageType.PRIVATECHAT, 0);
		chat.drawLine(plugin, 0);
		plugin.onScriptPostFired(new ScriptPostFired(89));
		assertFalse(plugin.shouldHideMovableWidgetForFriendNotice()); // The notice was filtered out.

		plugin.onScriptPreFired(new ScriptPreFired(89));
		chat.addRow(1, null, "Alice has logged out.");
		chat.buildFriendNotice(plugin, 1, 0);
		plugin.onScriptPostFired(new ScriptPostFired(89));
		assertTrue(plugin.shouldHideMovableWidgetForFriendNotice());

		chat.container.hidden = true;
		assertFalse(plugin.shouldHideMovableWidgetForFriendNotice());
		chat.container.hidden = false;

		setField(plugin, "config", new PrivateMessageFadeConfig()
		{
			@Override
			public boolean hideWidgetDuringFriendNotices()
			{
				return false;
			}
		});
		assertFalse(plugin.shouldHideMovableWidgetForFriendNotice());

		setField(plugin, "config", config());
		assertTrue(plugin.shouldHideMovableWidgetForFriendNotice());
		plugin.onScriptPreFired(new ScriptPreFired(89));
		plugin.onScriptPostFired(new ScriptPostFired(89));
		assertFalse(plugin.shouldHideMovableWidgetForFriendNotice());
		assertEquals(1, plugin.getUnreadCount());
	}

	@Test
	public void temporaryFriendNoticesFadeBeforeNativeExpiryAndKeepTheirOwnAge() throws Exception
	{
		final SplitChat chat = new SplitChat();
		final PrivateMessageFadePlugin plugin = chat.createPlugin();
		setField(plugin, "config", new PrivateMessageFadeConfig() {});
		final TestWidget broadcast = chat.addRow(0, 2064, "A game broadcast");
		final TestWidget login = chat.addRow(1, null, "Alice has logged in.");
		final TestWidget logout = chat.addRow(2, null, "Bob has logged out.");

		plugin.onScriptPreFired(new ScriptPreFired(89));
		chat.drawLine(plugin, 0); // Native broadcast precedes the history rows.
		chat.buildFriendNotice(plugin, 1, 400);
		chat.buildFriendNotice(plugin, 2, 100);
		plugin.onScriptPostFired(new ScriptPostFired(89));

		chat.clientCycle = 400;
		plugin.onBeforeRender(new BeforeRender());
		assertEquals(0, login.opacity);
		assertEquals(0, logout.opacity);
		assertFalse(login.hidden);
		assertFalse(logout.hidden);

		chat.clientCycle = 575;
		plugin.onBeforeRender(new BeforeRender());
		assertEquals(0, login.opacity);
		assertEquals(127, logout.opacity);
		assertFalse(logout.hidden);
		final int noticeModeReads = chat.noticeModeReads;
		plugin.onBeforeRender(new BeforeRender());
		assertEquals(noticeModeReads, chat.noticeModeReads);

		plugin.onScriptPreFired(new ScriptPreFired(89));
		assertEquals(0, logout.opacity);
		chat.buildFriendNotice(plugin, 1, 400);
		chat.buildFriendNotice(plugin, 2, 100);
		plugin.onScriptPostFired(new ScriptPostFired(89));
		plugin.onBeforeRender(new BeforeRender());
		assertEquals(127, logout.opacity);

		chat.clientCycle = 600;
		plugin.onBeforeRender(new BeforeRender());
		assertTrue(logout.hidden);
		assertFalse(login.hidden);
		assertFalse(broadcast.hidden);
		assertEquals(0, broadcast.opacity);

		chat.clientCycle = 900;
		plugin.onBeforeRender(new BeforeRender());
		assertTrue(login.hidden);
		assertFalse(plugin.shouldHideMovableWidgetForFriendNotice());

		plugin.onScriptPreFired(new ScriptPreFired(89));
		chat.drawLine(plugin, 1); // The client can reuse the old notice slot for a broadcast.
		plugin.onScriptPostFired(new ScriptPostFired(89));
		plugin.onBeforeRender(new BeforeRender());
		assertEquals(0, login.opacity);
		assertFalse(login.hidden);
	}

	@Test
	public void permanentFriendNoticeHonorsConfiguredInstantHide() throws Exception
	{
		final SplitChat chat = new SplitChat();
		final PrivateMessageFadePlugin plugin = chat.createPlugin();
		setField(plugin, "config", new PrivateMessageFadeConfig()
		{
			@Override
			public int fadeDelaySeconds()
			{
				return 15;
			}

			@Override
			public boolean enableFadeEffect()
			{
				return false;
			}
		});
		chat.permanentFriendNotices = true;
		final TestWidget notice = chat.addRow(0, null, "Alice has logged out.");
		plugin.onScriptPreFired(new ScriptPreFired(89));
		chat.buildFriendNotice(plugin, 0, 100);
		plugin.onScriptPostFired(new ScriptPostFired(89));

		chat.clientCycle = 849;
		plugin.onBeforeRender(new BeforeRender());
		assertEquals(0, notice.opacity);
		assertFalse(notice.hidden);
		chat.clientCycle = 850;
		plugin.onBeforeRender(new BeforeRender());
		assertTrue(notice.hidden);
	}

	@Test
	public void movableWidgetFadesOutForNoticesAndBackInForUnreadMessages()
	{
		final PrivateMessageFadeWidgetOverlay overlay = new PrivateMessageFadeWidgetOverlay(
			new PrivateMessageFadePlugin(), config(), null);

		assertEquals(0.0f, overlay.updateOpacity(0, 1, false), 0.0f);
		assertEquals(1.0f, overlay.updateOpacity(300, 1, false), 0.0f);
		assertEquals(1.0f, overlay.updateOpacity(400, 2, true), 0.0f);
		assertEquals(0.5f, overlay.updateOpacity(550, 2, true), 0.0f);
		assertEquals(0.0f, overlay.updateOpacity(700, 3, true), 0.0f);
		assertEquals(0.0f, overlay.updateOpacity(1_000, 3, true), 0.0f);
		assertEquals(0.0f, overlay.updateOpacity(1_100, 3, false), 0.0f);
		assertEquals(0.5f, overlay.updateOpacity(1_250, 3, false), 0.0f);
		assertEquals(0.5f, overlay.updateOpacity(1_250, 4, true), 0.0f);
		assertEquals(0.0f, overlay.updateOpacity(1_550, 4, true), 0.0f);
		assertEquals(0.0f, overlay.updateOpacity(1_600, 4, false), 0.0f);
		assertEquals(1.0f, overlay.updateOpacity(1_900, 4, false), 0.0f);
		assertEquals(0.0f, overlay.updateOpacity(2_000, 0, false), 0.0f);
	}

	@Test
	public void movableWidgetReusesItsTitleAndRespondsToInfoboxSizeChanges() throws Exception
	{
		final SplitChat chat = new SplitChat();
		final PrivateMessageFadePlugin plugin = chat.createPlugin();
		plugin.onChatMessage(message(ChatMessageType.PRIVATECHAT));
		plugin.onChatMessage(message(ChatMessageType.PRIVATECHAT));
		setField(plugin, "lastActivityMillis", 0L);

		final AtomicInteger infoboxSize = new AtomicInteger(30);
		final RuneLiteConfig runeLiteConfig = new RuneLiteConfig()
		{
			@Override
			public int infoBoxSize()
			{
				return infoboxSize.get();
			}
		};
		final PrivateMessageFadeConfig overlayConfig = new PrivateMessageFadeConfig()
		{
			@Override
			public int widgetSize()
			{
				return 30;
			}
		};
		final PrivateMessageFadeWidgetOverlay overlay = new PrivateMessageFadeWidgetOverlay(plugin, overlayConfig, runeLiteConfig);
		overlay.updateOpacity(0, 2, false);
		final Graphics2D graphics = new BufferedImage(100, 100, BufferedImage.TYPE_INT_ARGB).createGraphics();
		try
		{
			final Dimension initial = overlay.render(graphics);
			final LayoutableRenderableEntity title = overlay.getPanelComponent().getChildren().get(0);
			infoboxSize.set(20);
			final Dimension resized = overlay.render(graphics);
			assertTrue(resized.width > initial.width);
			assertEquals(1, overlay.getPanelComponent().getChildren().size());
			assertSame(title, overlay.getPanelComponent().getChildren().get(0));
		}
		finally
		{
			graphics.dispose();
		}
	}

	private static ChatMessage message(ChatMessageType type)
	{
		final ChatMessage message = new ChatMessage();
		message.setType(type);
		return message;
	}

	private static KeyEvent keyPress(Canvas canvas, int modifiers, int keyCode, char keyChar)
	{
		return new KeyEvent(canvas, KeyEvent.KEY_PRESSED, 0, modifiers, keyCode, keyChar)
		{
			@Override
			public int getExtendedKeyCode()
			{
				return getKeyCode();
			}
		};
	}

	private static PrivateMessageFadeConfig config()
	{
		return new PrivateMessageFadeConfig()
		{
			@Override
			public int fadeDurationSeconds()
			{
				return 20;
			}
		};
	}

	private static void setField(PrivateMessageFadePlugin plugin, String name, Object value) throws Exception
	{
		final Field field = PrivateMessageFadePlugin.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(plugin, value);
	}

	private static <T> T proxy(Class<T> type, InvocationHandler handler)
	{
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
	}

	private static final class SplitChat
	{
		private final TestWidget[] rows = {new TestWidget(), new TestWidget(), new TestWidget(), new TestWidget(), new TestWidget()};
		private final TestWidget container = new TestWidget(new TestWidget[20]);
		private int[] scriptStack = {};
		private int clientCycle;
		private boolean permanentFriendNotices;
		private int chatView;
		private int inputMode;
		private int gameStateReads;
		private int noticeModeReads;

		private void buildFriendNotice(PrivateMessageFadePlugin plugin, int row, int messageCycle)
		{
			filterMessage(plugin, ChatMessageType.LOGINLOGOUTNOTIFICATION, messageCycle);
			drawLine(plugin, row);
		}

		private void filterMessage(PrivateMessageFadePlugin plugin, ChatMessageType type, int messageCycle)
		{
			scriptStack = new int[]{type.getType(), messageCycle, 1};
			plugin.onScriptPreFired(new ScriptPreFired(91));
		}

		private void drawLine(PrivateMessageFadePlugin plugin, int row)
		{
			scriptStack = new int[]{row, PmChat.PM1 + row, PmChat.CONTAINER, 0, 0, 13, 0, 0, 103, 0, 1};
			plugin.onScriptPreFired(new ScriptPreFired(199));
		}

		private TestWidget addRow(int index, Integer menuScript, String text)
		{
			rows[index].menuScript = menuScript;
			return addText(index * 4, text);
		}

		private TestWidget addText(int childIndex, String text)
		{
			final TestWidget child = new TestWidget();
			child.text = text;
			container.children[childIndex] = child;
			return child;
		}

		private PrivateMessageFadePlugin createPlugin() throws Exception
		{
			final EnumComposition rowEnum = proxy(EnumComposition.class, (proxy, method, args) ->
			{
				switch (method.getName())
				{
					case "size": return rows.length;
					case "getIntValue": return PmChat.PM1 + (int) args[0];
					default: throw new UnsupportedOperationException(method.getName());
				}
			});
			final Client client = proxy(Client.class, (proxy, method, args) ->
			{
				switch (method.getName())
				{
					case "getGameState":
						gameStateReads++;
						return GameState.LOGGED_IN;
					case "getGameCycle": return clientCycle;
					case "getVarcIntValue":
						return (int) args[0] == VarClientID.CHAT_VIEW ? chatView : inputMode;
					case "getVarbitValue":
						noticeModeReads++;
						return permanentFriendNotices && (int) args[0] == VarbitID.LOGINLOGOUT_PERMANENT ? 1 : 0;
					case "getIntStack": return scriptStack;
					case "getIntStackSize": return scriptStack.length;
					case "getEnum": return rowEnum;
					case "getWidget":
						final int id = (int) args[0];
						return id == PmChat.CONTAINER ? container.widget : rows[id - PmChat.PM1].widget;
					default: throw new UnsupportedOperationException(method.getName());
				}
			});
			final PrivateMessageFadePlugin plugin = new PrivateMessageFadePlugin();
			setField(plugin, "client", client);
			setField(plugin, "config", config());
			return plugin;
		}
	}

	private static final class TestWidget
	{
		private final Widget widget;
		private final TestWidget[] children;
		private Integer menuScript;
		private String text;
		private int opacity;
		private boolean hidden;

		private TestWidget(TestWidget... children)
		{
			this.children = children;
			widget = proxy(Widget.class, (proxy, method, args) ->
			{
				switch (method.getName())
				{
					case "getText": return text;
					case "getChild":
						final TestWidget child = children[(int) args[0]];
						return child == null ? null : child.widget;
					case "getOnOpListener": return menuScript == null ? null : new Object[]{menuScript};
					case "isHidden":
					case "isSelfHidden": return hidden;
					case "setHidden": hidden = (boolean) args[0]; return proxy;
					case "getOpacity": return opacity;
					case "setOpacity": opacity = (int) args[0]; return proxy;
					default: throw new UnsupportedOperationException(method.getName());
				}
			});
		}
	}
}

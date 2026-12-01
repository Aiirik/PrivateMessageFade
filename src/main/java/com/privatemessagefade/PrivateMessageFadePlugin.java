package com.privatemessagefade;

import com.google.inject.Provides;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.inject.Inject;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.GameState;
import net.runelite.api.ScriptID;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarClientID;
import net.runelite.api.events.BeforeRender;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.events.ScriptPreFired;
import net.runelite.api.events.VarClientIntChanged;
import net.runelite.api.widgets.Widget;
import net.runelite.api.vars.InputType;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.chat.ChatMessageManager;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.input.KeyListener;
import net.runelite.client.input.KeyManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.overlay.OverlayManager;

@PluginDescriptor(
	name = "Private Message Fade",
	description = "Hides split private messages after a configurable idle delay",
	tags = {"private", "pm", "chat", "split"}
)
public class PrivateMessageFadePlugin extends Plugin
{
	private static final int CHAT_VIEW_PRIVATE = 3;
	private static final int SPLIT_CHAT_BUILD_SCRIPT = 89;
	private static final int PRIVATE_MESSAGE_MENU_SCRIPT = 88;
	private static final int SPLIT_CHAT_ROWS_ENUM = 580;
	private static final int WIDGETS_PER_SPLIT_CHAT_ROW = 4;
	private static final int HIDDEN_OPACITY = 255;

	private static final Set<ChatMessageType> PRIVATE_MESSAGE_TYPES = EnumSet.of(
		ChatMessageType.PRIVATECHAT,
		ChatMessageType.PRIVATECHATOUT,
		ChatMessageType.MODPRIVATECHAT
	);

	private static final Set<Integer> PRIVATE_TAB_COMPONENT_IDS = Set.of(
		InterfaceID.Chatbox.CHAT_PRIVATE,
		InterfaceID.Chatbox.CHAT_PRIVATE_GRAPHIC,
		InterfaceID.Chatbox.CHAT_PRIVATE_TEXT1,
		InterfaceID.Chatbox.CHAT_PRIVATE_FILTER
	);

	@Inject
	private Client client;

	@Inject
	private PrivateMessageFadeConfig config;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private KeyManager keyManager;

	@Inject
	private ClientThread clientThread;

	@Inject
	private ConfigManager configManager;

	@Inject
	private ChatMessageManager chatMessageManager;

	@Inject
	private PrivateMessageFadeOverlay overlay;

	@Inject
	private PrivateMessageFadeWidgetOverlay widgetOverlay;

	private final Map<Widget, Integer> originalWidgetOpacities = new IdentityHashMap<>();
	private long lastActivityMillis;
	private boolean privateReplyInputOpen;
	private int unreadMessageCount;
	private boolean pendingInitialization;
	private int lastAppliedOpacity;
	private boolean initializeOnNextLoggedIn;
	private boolean splitChatPinnedOpenByKeybind;
	private boolean splitChatManuallyHiddenByKeybind;

	private final KeyListener keyListener = new KeyListener()
	{
		@Override
		public void keyTyped(KeyEvent e)
		{
		}

		@Override
		public void keyPressed(KeyEvent e)
		{
			if (client.getGameState() == GameState.LOGGED_IN
				&& !privateReplyInputOpen
				&& !shouldIgnoreHotkeys()
				&& config.toggleSplitChatKeybind().matches(e))
			{
				e.consume();
				clientThread.invoke(PrivateMessageFadePlugin.this::toggleSplitChat);
				return;
			}

			if (!config.escClosesPrivateMessage()
				|| e.getKeyCode() != KeyEvent.VK_ESCAPE
				|| !privateReplyInputOpen)
			{
				return;
			}

			e.consume();
			clientThread.invoke(() -> client.runScript(ScriptID.MESSAGE_LAYER_CLOSE, 1, 1, 0));
		}

		@Override
		public void keyReleased(KeyEvent e)
		{
		}
	};

	@Override
	protected void startUp()
	{
		unreadMessageCount = 0;
		pendingInitialization = true;
		initializeOnNextLoggedIn = client.getGameState() != GameState.LOGGED_IN;
		clearKeybindToggleState();
		overlayManager.add(overlay);
		overlayManager.add(widgetOverlay);
		keyManager.registerKeyListener(keyListener);
		PrivateMessageFadeUpdateNotice.announceIfNeeded(configManager, chatMessageManager);
	}

	@Override
	protected void shutDown()
	{
		overlayManager.remove(overlay);
		overlayManager.remove(widgetOverlay);
		keyManager.unregisterKeyListener(keyListener);
		unreadMessageCount = 0;
		pendingInitialization = false;
		initializeOnNextLoggedIn = false;
		clearKeybindToggleState();
		clientThread.invokeLater(this::restorePrivateMessageWidgets);
	}

	@Subscribe
	public void onChatMessage(ChatMessage chatMessage)
	{
		final ChatMessageType messageType = chatMessage.getType();
		if (messageType == ChatMessageType.LOGINLOGOUTNOTIFICATION)
		{
			if (config.loginLogoutUnreadAlert()
				&& !isNotificationsSuppressedByPrivateTab()
				&& !privateReplyInputOpen)
			{
				unreadMessageCount++;
			}
			return;
		}

		if (!isPrivateMessage(messageType))
		{
			return;
		}

		if (isIncomingPrivateMessage(messageType))
		{
			if (isNotificationsSuppressedByPrivateTab() || privateReplyInputOpen)
			{
				clearUnreadMessages();
			}
			else
			{
				unreadMessageCount++;
			}
		}
		else
		{
			clearUnreadMessages();
		}

		resetActivity();
	}

	@Subscribe
	public void onGameTick(GameTick gameTick)
	{
		if (client.getGameState() != GameState.LOGGED_IN)
		{
			return;
		}

		if (pendingInitialization)
		{
			privateReplyInputOpen = isPrivateReplyInputOpen();
			lastActivityMillis = System.currentTimeMillis();
			pendingInitialization = false;
		}

		if (isNotificationsSuppressedByPrivateTab())
		{
			clearUnreadMessages();
		}

		if (shouldKeepSplitChatOpenOnPrivateTab())
		{
			lastActivityMillis = System.currentTimeMillis();
		}
	}

	@Subscribe
	public void onBeforeRender(BeforeRender beforeRender)
	{
		if (client.getGameState() == GameState.LOGGED_IN && !pendingInitialization)
		{
			applyPrivateMessageOpacity(getPrivateMessageOpacity(System.currentTimeMillis()));
		}
	}

	@Subscribe
	public void onScriptPreFired(ScriptPreFired event)
	{
		if (event.getScriptId() == SPLIT_CHAT_BUILD_SCRIPT)
		{
			// The builder can reuse a PM's widgets for a broadcast, countdown, or other notice.
			restorePrivateMessageWidgets();
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged gameStateChanged)
	{
		final GameState currentGameState = gameStateChanged.getGameState();
		if (shouldInitializeOnFutureLoggedIn(currentGameState))
		{
			restorePrivateMessageWidgets();
			initializeOnNextLoggedIn = true;
			return;
		}

		if (currentGameState == GameState.LOGGED_IN && initializeOnNextLoggedIn)
		{
			clearUnreadMessages();
			clearKeybindToggleState();
			pendingInitialization = true;
			initializeOnNextLoggedIn = false;
		}
	}

	@Subscribe
	public void onVarClientIntChanged(VarClientIntChanged varClientIntChanged)
	{
		if (varClientIntChanged.getIndex() != VarClientID.MESLAYERMODE)
		{
			return;
		}

		final boolean replyInputNowOpen = isPrivateReplyInputOpen();
		if (replyInputNowOpen != privateReplyInputOpen)
		{
			privateReplyInputOpen = replyInputNowOpen;
			if (replyInputNowOpen)
			{
				clearUnreadMessages();
				resetActivity();
			}
		}
	}

	@Subscribe
	public void onMenuOptionClicked(MenuOptionClicked event)
	{
		final Widget widget = event.getMenuEntry().getWidget();
		if (widget == null)
		{
			return;
		}

		final int widgetId = widget.getId();
		if (!isChatTabWidget(widgetId))
		{
			return;
		}

		final boolean clickedPrivateTab = isPrivateTabWidget(widgetId);
		if (clickedPrivateTab && config.privateTabClickMarksRead())
		{
			clearUnreadMessages();
		}

		if (clickedPrivateTab && config.openSplitChatOnPrivateTab())
		{
			clearKeybindToggleState();
			resetActivity();
		}
	}

	private void resetActivity()
	{
		clearKeybindToggleState();
		lastActivityMillis = System.currentTimeMillis();
		restorePrivateMessageWidgets();
	}

	boolean shouldShowUnreadIndicator()
	{
		return unreadMessageCount > 0
			&& !privateReplyInputOpen
			&& !isNotificationsSuppressedByPrivateTab()
			&& isPrivateMessageFullyHidden(System.currentTimeMillis());
	}

	boolean shouldShowPrivateTabIndicator()
	{
		return shouldShowUnreadIndicator() && config.privateTabDisplay() != PrivateMessageFadeConfig.IndicatorDisplayOption.OFF;
	}

	boolean shouldShowMovableWidgetIndicator()
	{
		return shouldShowUnreadIndicator() && config.movableWidgetDisplay() != PrivateMessageFadeConfig.IndicatorDisplayOption.OFF;
	}

	boolean shouldRenderPrivateTabCount()
	{
		return config.privateTabDisplay() == PrivateMessageFadeConfig.IndicatorDisplayOption.COUNT && unreadMessageCount > 1;
	}

	boolean shouldRenderMovableWidgetCount()
	{
		return config.movableWidgetDisplay() == PrivateMessageFadeConfig.IndicatorDisplayOption.COUNT && unreadMessageCount > 1;
	}

	int getUnreadCount()
	{
		return unreadMessageCount;
	}

	private int getPrivateMessageOpacity(long now)
	{
		if (privateReplyInputOpen)
		{
			return 0;
		}

		if (splitChatManuallyHiddenByKeybind)
		{
			return HIDDEN_OPACITY;
		}

		if (splitChatPinnedOpenByKeybind || shouldKeepSplitChatOpenOnPrivateTab())
		{
			return 0;
		}

		if (config.fadeDelaySeconds() <= 0)
		{
			return HIDDEN_OPACITY;
		}

		final long fadeElapsedMillis = now - getHideAtMillis();
		if (fadeElapsedMillis < 0)
		{
			return 0;
		}

		final long fadeDurationMillis = Math.max(1L, config.fadeDurationSeconds() * 1000L);
		if (!config.enableFadeEffect() || fadeElapsedMillis >= fadeDurationMillis)
		{
			return HIDDEN_OPACITY;
		}

		return (int) (fadeElapsedMillis * HIDDEN_OPACITY / fadeDurationMillis);
	}

	private void toggleSplitChat()
	{
		if (client.getGameState() != GameState.LOGGED_IN || privateReplyInputOpen)
		{
			return;
		}

		final Widget container = client.getWidget(InterfaceID.PmChat.CONTAINER);
		if (container == null)
		{
			return;
		}

		if (splitChatPinnedOpenByKeybind || !getVisiblePrivateMessageWidgets(container).isEmpty())
		{
			splitChatPinnedOpenByKeybind = false;
			splitChatManuallyHiddenByKeybind = true;
			applyPrivateMessageOpacity(HIDDEN_OPACITY);
			return;
		}

		splitChatPinnedOpenByKeybind = true;
		splitChatManuallyHiddenByKeybind = false;
		clearUnreadMessages();
		restorePrivateMessageWidgets();
	}

	private void applyPrivateMessageOpacity(int opacity)
	{
		if (opacity == lastAppliedOpacity)
		{
			return;
		}

		if (opacity == 0)
		{
			restorePrivateMessageWidgets();
			return;
		}

		if (lastAppliedOpacity == 0)
		{
			final Widget container = client.getWidget(InterfaceID.PmChat.CONTAINER);
			if (container == null)
			{
				return;
			}
			for (Widget widget : getVisiblePrivateMessageWidgets(container))
			{
				originalWidgetOpacities.put(widget, widget.getOpacity());
			}
		}

		for (Map.Entry<Widget, Integer> entry : originalWidgetOpacities.entrySet())
		{
			final Widget widget = entry.getKey();
			final int originalOpacity = entry.getValue();
			if (opacity == HIDDEN_OPACITY || lastAppliedOpacity == HIDDEN_OPACITY)
			{
				widget.setHidden(opacity == HIDDEN_OPACITY);
			}
			if (opacity < HIDDEN_OPACITY)
			{
				widget.setOpacity(originalOpacity + (HIDDEN_OPACITY - originalOpacity) * opacity / HIDDEN_OPACITY);
			}
		}
		lastAppliedOpacity = opacity;
	}

	private boolean isPrivateMessageFullyHidden(long now)
	{
		if (config.fadeDelaySeconds() <= 0)
		{
			return false;
		}

		final long hideAtMillis = getHideAtMillis();
		if (now < hideAtMillis)
		{
			return false;
		}

		if (!config.enableFadeEffect())
		{
			return true;
		}

		final long fadeDurationMillis = Math.max(1L, config.fadeDurationSeconds() * 1000L);
		return now - hideAtMillis >= fadeDurationMillis;
	}

	private long getHideAtMillis()
	{
		return lastActivityMillis + config.fadeDelaySeconds() * 1000L;
	}

	private void restorePrivateMessageWidgets()
	{
		for (Map.Entry<Widget, Integer> entry : originalWidgetOpacities.entrySet())
		{
			final Widget widget = entry.getKey();
			if (lastAppliedOpacity == HIDDEN_OPACITY)
			{
				widget.setHidden(false);
			}
			widget.setOpacity(entry.getValue());
		}
		originalWidgetOpacities.clear();
		lastAppliedOpacity = 0;
	}

	private boolean isPrivateReplyInputOpen()
	{
		return client.getVarcIntValue(VarClientID.MESLAYERMODE) == InputType.PRIVATE_MESSAGE.getType();
	}

	private boolean shouldIgnoreHotkeys()
	{
		final int inputType = client.getVarcIntValue(VarClientID.MESLAYERMODE);
		final String chatInput = client.getVarcStrValue(VarClientID.CHATINPUT);
		return inputType != InputType.NONE.getType()
			|| client.getVarcIntValue(VarClientID.WORLDMAP_SEARCHING) != 0
			|| client.getFocusedInputFieldWidget() != null
			|| (chatInput != null && !chatInput.isEmpty())
			|| isPublicChatInputOpen();
	}

	private boolean isPublicChatInputOpen()
	{
		final Widget chatInputWidget = client.getWidget(InterfaceID.Chatbox.INPUT);
		if (chatInputWidget == null)
		{
			return false;
		}

		final String text = chatInputWidget.getText();
		return text != null && text.contains("*");
	}

	private boolean isNotificationsSuppressedByPrivateTab()
	{
		return config.privateTabClickMarksRead() && isPrivateTabSelected();
	}

	private boolean shouldKeepSplitChatOpenOnPrivateTab()
	{
		return isPrivateTabSelected() && config.keepSplitChatOpenOnPrivateTab();
	}

	private boolean isPrivateTabSelected()
	{
		return client.getVarcIntValue(VarClientID.CHAT_VIEW) == CHAT_VIEW_PRIVATE;
	}

	private boolean isChatTabWidget(int widgetId)
	{
		return widgetId >= InterfaceID.Chatbox.CHAT_ALL && widgetId <= InterfaceID.Chatbox.CHAT_TRADE_FILTER;
	}

	private boolean isPrivateTabWidget(int widgetId)
	{
		return PRIVATE_TAB_COMPONENT_IDS.contains(widgetId);
	}

	private void clearUnreadMessages()
	{
		unreadMessageCount = 0;
	}

	private void clearKeybindToggleState()
	{
		splitChatPinnedOpenByKeybind = false;
		splitChatManuallyHiddenByKeybind = false;
	}

	private static boolean shouldInitializeOnFutureLoggedIn(GameState gameState)
	{
		return gameState == GameState.UNKNOWN
			|| gameState == GameState.LOGIN_SCREEN
			|| gameState == GameState.LOGGING_IN
			|| gameState == GameState.CONNECTION_LOST
			|| gameState == GameState.HOPPING;
	}

	private static boolean isPrivateMessage(ChatMessageType messageType)
	{
		return PRIVATE_MESSAGE_TYPES.contains(messageType);
	}

	private static boolean isIncomingPrivateMessage(ChatMessageType messageType)
	{
		return messageType == ChatMessageType.PRIVATECHAT || messageType == ChatMessageType.MODPRIVATECHAT;
	}

	private List<Widget> getVisiblePrivateMessageWidgets(Widget container)
	{
		final List<Widget> widgets = new ArrayList<>();
		final EnumComposition rows = client.getEnum(SPLIT_CHAT_ROWS_ENUM);
		for (int index = 0; index < rows.size(); index++)
		{
			final Widget row = client.getWidget(rows.getIntValue(index));
			if (row == null || row.isHidden())
			{
				continue;
			}

			// The split chat builder assigns this menu script only to incoming and outgoing PMs.
			final Object[] listener = row.getOnOpListener();
			if (listener == null || listener.length == 0 || !Integer.valueOf(PRIVATE_MESSAGE_MENU_SCRIPT).equals(listener[0]))
			{
				continue;
			}

			widgets.add(row); // The right-click hitbox is separate from the two text widgets.
			final int firstChild = index * WIDGETS_PER_SPLIT_CHAT_ROW;
			for (int child = firstChild; child < firstChild + 2; child++)
			{
				final Widget text = container.getChild(child);
				if (text != null && !text.isHidden())
				{
					widgets.add(text);
				}
			}
		}
		return widgets;
	}

	@Provides
	PrivateMessageFadeConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(PrivateMessageFadeConfig.class);
	}
}

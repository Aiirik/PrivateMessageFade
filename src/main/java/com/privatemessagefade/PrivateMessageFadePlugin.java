package com.privatemessagefade;

import com.google.inject.Provides;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.inject.Inject;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.Constants;
import net.runelite.api.EnumComposition;
import net.runelite.api.GameState;
import net.runelite.api.ScriptID;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.gameval.VarClientID;
import net.runelite.api.events.BeforeRender;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.events.ScriptPostFired;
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
	private static final int SPLIT_CHAT_FILTER_SCRIPT = 91;
	private static final int SPLIT_CHAT_DRAW_SINGLE_LINE_SCRIPT = 199;
	private static final int SPLIT_CHAT_DRAW_SINGLE_LINE_INT_ARGS = 11;
	private static final int SPLIT_CHAT_ROWS_ENUM = 580;
	private static final int WIDGETS_PER_SPLIT_CHAT_ROW = 4;
	private static final int HIDDEN_OPACITY = 255;
	private static final long TEMPORARY_NOTICE_LIFETIME_MS = 500L * Constants.CLIENT_TICK_LENGTH;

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
	private final Map<Widget, Integer> originalFriendNoticeOpacities = new IdentityHashMap<>();
	private final Map<Integer, Integer> friendNoticeCyclesByRow = new HashMap<>();
	private long lastActivityMillis;
	private volatile boolean privateReplyInputOpen;
	private boolean buildingSplitChat;
	private Integer pendingFriendNoticeCycle;
	private int lastFriendNoticeFadeCycle = -1;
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
			if (config.toggleSplitChatKeybind().matches(e)
				&& client.getGameState() == GameState.LOGGED_IN
				&& !privateReplyInputOpen
				&& !shouldIgnoreHotkeys())
			{
				e.consume();
				clientThread.invoke(PrivateMessageFadePlugin.this::toggleSplitChat);
				return;
			}

			if (e.getKeyCode() != KeyEvent.VK_ESCAPE
				|| !privateReplyInputOpen
				|| !config.escClosesPrivateMessage())
			{
				return;
			}

			e.consume();
			clientThread.invoke(() ->
			{
				if (client.getGameState() == GameState.LOGGED_IN && isPrivateReplyInputOpen())
				{
					client.runScript(ScriptID.MESSAGE_LAYER_CLOSE, 1, 1, 0);
				}
			});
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
		privateReplyInputOpen = false;
		buildingSplitChat = false;
		friendNoticeCyclesByRow.clear();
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
		privateReplyInputOpen = false;
		pendingInitialization = false;
		initializeOnNextLoggedIn = false;
		clearKeybindToggleState();
		clientThread.invokeLater(this::restoreSplitChatWidgets);
	}

	@Subscribe
	public void onChatMessage(ChatMessage chatMessage)
	{
		final ChatMessageType messageType = chatMessage.getType();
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
			applyFriendNoticeFading();
		}
	}

	@Subscribe
	public void onScriptPreFired(ScriptPreFired event)
	{
		if (event.getScriptId() == SPLIT_CHAT_BUILD_SCRIPT)
		{
			buildingSplitChat = true;
			pendingFriendNoticeCycle = null;
			friendNoticeCyclesByRow.clear();
			lastFriendNoticeFadeCycle = -1;
			// The builder can reuse a PM's widgets for a broadcast, countdown, or other notice.
			restoreSplitChatWidgets();
		}
		else if (buildingSplitChat && event.getScriptId() == SPLIT_CHAT_FILTER_SCRIPT)
		{
			// The split chat filter receives the message type, its original client cycle, and the friend status.
			final int size = client.getIntStackSize();
			final int[] stack = client.getIntStack();
			pendingFriendNoticeCycle = size >= 3 && stack[size - 3] == ChatMessageType.LOGINLOGOUTNOTIFICATION.getType()
				? stack[size - 2]
				: null;
		}
		else if (buildingSplitChat && event.getScriptId() == SPLIT_CHAT_DRAW_SINGLE_LINE_SCRIPT && pendingFriendNoticeCycle != null)
		{
			// Only messages accepted by the client and RuneLite filters reach the row drawing script.
			final int firstArg = client.getIntStackSize() - SPLIT_CHAT_DRAW_SINGLE_LINE_INT_ARGS;
			final int[] stack = client.getIntStack();
			if (firstArg >= 0 && stack[firstArg + 2] == InterfaceID.PmChat.CONTAINER)
			{
				friendNoticeCyclesByRow.put(stack[firstArg], pendingFriendNoticeCycle);
			}
			pendingFriendNoticeCycle = null;
		}
	}

	@Subscribe
	public void onScriptPostFired(ScriptPostFired event)
	{
		if (event.getScriptId() == SPLIT_CHAT_BUILD_SCRIPT)
		{
			buildingSplitChat = false;
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged gameStateChanged)
	{
		final GameState currentGameState = gameStateChanged.getGameState();
		if (shouldInitializeOnFutureLoggedIn(currentGameState))
		{
			privateReplyInputOpen = false;
			buildingSplitChat = false;
			friendNoticeCyclesByRow.clear();
			restoreSplitChatWidgets();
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
		if (widgetId < InterfaceID.Chatbox.CHAT_ALL || widgetId > InterfaceID.Chatbox.CHAT_TRADE_FILTER
			|| !PRIVATE_TAB_COMPONENT_IDS.contains(widgetId))
		{
			return;
		}

		if (config.privateTabClickMarksRead())
		{
			clearUnreadMessages();
		}

		if (config.openSplitChatOnPrivateTab())
		{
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
			&& getPrivateMessageOpacity(System.currentTimeMillis()) == HIDDEN_OPACITY;
	}

	boolean shouldShowPrivateTabIndicator()
	{
		return shouldShowUnreadIndicator() && config.privateTabDisplay() != PrivateMessageFadeConfig.IndicatorDisplayOption.OFF;
	}

	boolean shouldShowMovableWidgetIndicator()
	{
		return shouldShowUnreadIndicator() && config.movableWidgetDisplay() != PrivateMessageFadeConfig.IndicatorDisplayOption.OFF;
	}

	boolean shouldHideMovableWidgetForFriendNotice()
	{
		if (friendNoticeCyclesByRow.isEmpty() || !config.hideWidgetDuringFriendNotices())
		{
			return false;
		}

		final Widget container = client.getWidget(InterfaceID.PmChat.CONTAINER);
		if (container != null && !container.isHidden())
		{
			for (int row : friendNoticeCyclesByRow.keySet())
			{
				final Widget text = container.getChild(row * WIDGETS_PER_SPLIT_CHAT_ROW);
				if (text != null && !text.isHidden())
				{
					return true;
				}
			}
		}
		return false;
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

		final long elapsedMillis = now - lastActivityMillis - config.fadeDelaySeconds() * 1000L;
		return elapsedMillis < 0 ? 0 : getFadeOpacity(elapsedMillis, getFadeDurationMillis());
	}

	private static int getFadeOpacity(long elapsedMillis, long fadeDurationMillis)
	{
		if (elapsedMillis < 0)
		{
			return 0;
		}
		if (elapsedMillis >= fadeDurationMillis)
		{
			return HIDDEN_OPACITY;
		}
		return (int) (elapsedMillis * HIDDEN_OPACITY / fadeDurationMillis);
	}

	private void toggleSplitChat()
	{
		if (client.getGameState() != GameState.LOGGED_IN || privateReplyInputOpen)
		{
			return;
		}

		final Widget container = client.getWidget(InterfaceID.PmChat.CONTAINER);
		if (container == null || container.isHidden())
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

		if (originalWidgetOpacities.isEmpty())
		{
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
			applyWidgetFade(entry.getKey(), entry.getValue(), opacity);
		}
		lastAppliedOpacity = opacity;
	}

	private void applyFriendNoticeFading()
	{
		if (friendNoticeCyclesByRow.isEmpty())
		{
			return;
		}
		final int currentCycle = client.getGameCycle();
		if (currentCycle == lastFriendNoticeFadeCycle)
		{
			return;
		}
		final Widget container = client.getWidget(InterfaceID.PmChat.CONTAINER);
		if (container == null || container.isHidden())
		{
			return;
		}
		lastFriendNoticeFadeCycle = currentCycle;

		final int permanent = client.getVarbitValue(VarbitID.LOGINLOGOUT_PERMANENT);
		final int noticeMode = permanent == 0 ? client.getVarbitValue(VarbitID.LOGINLOGOUT_SETTING) : permanent;
		final long lifetime = noticeMode == 0 ? TEMPORARY_NOTICE_LIFETIME_MS : Long.MAX_VALUE;
		final long fadeDuration = Math.min(getFadeDurationMillis(), lifetime);
		final long fadeAt = Math.min(config.fadeDelaySeconds() * 1000L, lifetime - fadeDuration);
		for (Map.Entry<Integer, Integer> notice : friendNoticeCyclesByRow.entrySet())
		{
			final Widget text = container.getChild(notice.getKey() * WIDGETS_PER_SPLIT_CHAT_ROW);
			if (text == null)
			{
				continue;
			}
			final long age = (currentCycle - notice.getValue()) * (long) Constants.CLIENT_TICK_LENGTH;
			final int opacity = getFadeOpacity(age - fadeAt, fadeDuration);
			final Integer originalOpacity = originalFriendNoticeOpacities.get(text);
			if (originalOpacity != null)
			{
				applyWidgetFade(text, originalOpacity, opacity);
			}
			else if (opacity > 0 && !text.isHidden())
			{
				final int baseOpacity = text.getOpacity();
				originalFriendNoticeOpacities.put(text, baseOpacity);
				applyWidgetFade(text, baseOpacity, opacity);
			}
		}
	}

	private long getFadeDurationMillis()
	{
		return config.enableFadeEffect() ? Math.max(1L, config.fadeDurationSeconds() * 1000L) : 0;
	}

	private void restorePrivateMessageWidgets()
	{
		originalWidgetOpacities.forEach((widget, opacity) -> applyWidgetFade(widget, opacity, 0));
		originalWidgetOpacities.clear();
		lastAppliedOpacity = 0;
	}

	private void restoreSplitChatWidgets()
	{
		restorePrivateMessageWidgets();
		originalFriendNoticeOpacities.forEach((widget, opacity) -> applyWidgetFade(widget, opacity, 0));
		originalFriendNoticeOpacities.clear();
	}

	private static void applyWidgetFade(Widget widget, int originalOpacity, int opacity)
	{
		final boolean hide = opacity == HIDDEN_OPACITY;
		if (widget.isSelfHidden() != hide)
		{
			widget.setHidden(hide);
		}
		if (!hide)
		{
			final int fadedOpacity = originalOpacity + (HIDDEN_OPACITY - originalOpacity) * opacity / HIDDEN_OPACITY;
			if (widget.getOpacity() != fadedOpacity)
			{
				widget.setOpacity(fadedOpacity);
			}
		}
	}

	private boolean isPrivateReplyInputOpen()
	{
		return client.getVarcIntValue(VarClientID.MESLAYERMODE) == InputType.PRIVATE_MESSAGE.getType();
	}

	private boolean shouldIgnoreHotkeys()
	{
		if (client.getVarcIntValue(VarClientID.MESLAYERMODE) != InputType.NONE.getType()
			|| client.getVarcIntValue(VarClientID.WORLDMAP_SEARCHING) != 0
			|| client.getFocusedInputFieldWidget() != null)
		{
			return true;
		}

		final String chatInput = client.getVarcStrValue(VarClientID.CHATINPUT);
		return (chatInput != null && !chatInput.isEmpty()) || isPublicChatInputOpen();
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
		return config.keepSplitChatOpenOnPrivateTab() && isPrivateTabSelected();
	}

	private boolean isPrivateTabSelected()
	{
		return client.getVarcIntValue(VarClientID.CHAT_VIEW) == CHAT_VIEW_PRIVATE;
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

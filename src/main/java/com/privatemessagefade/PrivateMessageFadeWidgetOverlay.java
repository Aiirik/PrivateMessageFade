package com.privatemessagefade;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import javax.inject.Inject;
import static net.runelite.api.MenuAction.RUNELITE_OVERLAY_CONFIG;
import net.runelite.client.config.RuneLiteConfig;
import static net.runelite.client.ui.overlay.OverlayManager.OPTION_CONFIGURE;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPanel;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.components.TitleComponent;

public class PrivateMessageFadeWidgetOverlay extends OverlayPanel
{
	private static final int TEXT_PADDING = 4;
	private static final long FADE_DURATION_MS = 300;

	private final PrivateMessageFadePlugin plugin;
	private final PrivateMessageFadeConfig config;
	private final RuneLiteConfig runeLiteConfig;
	private final TitleComponent title = TitleComponent.builder().text("!").build();
	private final Dimension panelSize = new Dimension();
	private String titleText = "!";
	private int titleCount;
	private int titleSpacing;
	private Font widgetFont;
	private Font cachedBaseFont;
	private int cachedBoxSize = -1;
	private int cachedInfoboxSize = -1;
	private boolean cachedBoldText;
	private long fadeStartTime;
	private float fadeStartOpacity;
	private float targetOpacity;
	private int previousUnreadCount;

	@Inject
	PrivateMessageFadeWidgetOverlay(
		PrivateMessageFadePlugin plugin,
		PrivateMessageFadeConfig config,
		RuneLiteConfig runeLiteConfig)
	{
		super(plugin);
		this.plugin = plugin;
		this.config = config;
		this.runeLiteConfig = runeLiteConfig;

		setLayer(OverlayLayer.ABOVE_WIDGETS);
		setPosition(OverlayPosition.ABOVE_CHATBOX_RIGHT);
		setClearChildren(false);
		panelComponent.getChildren().add(title);
		addMenuEntry(RUNELITE_OVERLAY_CONFIG, OPTION_CONFIGURE, "Private message fade overlay");
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		final int currentUnreadCount = plugin.shouldShowMovableWidgetIndicator() ? plugin.getUnreadCount() : 0;
		final boolean hideForNotice = currentUnreadCount > 0 && plugin.shouldHideMovableWidgetForFriendNotice();
		final float opacity = updateOpacity(System.currentTimeMillis(), currentUnreadCount, hideForNotice);
		if (opacity == 0.0f)
		{
			return null;
		}

		final int displayedCount = plugin.shouldRenderMovableWidgetCount() ? currentUnreadCount : 0;
		final int spacing = displayedCount == 0 ? 0 : config.widgetCountSpacing();
		if (displayedCount != titleCount || spacing != titleSpacing)
		{
			titleText = displayedCount == 0 ? "!" : "!" + " ".repeat(spacing) + displayedCount;
			title.setText(titleText);
			titleCount = displayedCount;
			titleSpacing = spacing;
		}

		final int infoboxSize = runeLiteConfig.infoBoxSize();
		final int configuredSize = config.widgetSize();
		final int boxSize = configuredSize > 0 ? configuredSize : infoboxSize;
		final Font originalFont = graphics.getFont();
		final Font currentWidgetFont = getWidgetFont(boxSize, infoboxSize);
		final int textWidth = graphics.getFontMetrics(currentWidgetFont).stringWidth(titleText);

		graphics.setFont(currentWidgetFont);
		title.setColor(config.widgetTextColor());
		panelComponent.setBackgroundColor(config.widgetBackgroundColor());
		panelSize.setSize(textWidth + TEXT_PADDING, boxSize);
		panelComponent.setPreferredSize(panelSize);

		final Composite originalComposite = graphics.getComposite();
		try
		{
			if (opacity < 1.0f)
			{
				graphics.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, opacity));
			}

			return super.render(graphics);
		}
		finally
		{
			graphics.setComposite(originalComposite);
			graphics.setFont(originalFont);
		}
	}

	float updateOpacity(long now, int unreadCount, boolean hideForNotice)
	{
		if (unreadCount == 0)
		{
			previousUnreadCount = 0;
			fadeStartOpacity = 0.0f;
			targetOpacity = 0.0f;
			return 0.0f;
		}

		final float nextTarget = hideForNotice ? 0.0f : 1.0f;
		if (nextTarget != targetOpacity)
		{
			fadeStartOpacity = getOpacity(now);
			fadeStartTime = now;
			targetOpacity = nextTarget;
		}
		else if (!hideForNotice && unreadCount != previousUnreadCount)
		{
			fadeStartOpacity = 0.0f;
			fadeStartTime = now;
		}
		previousUnreadCount = unreadCount;
		return getOpacity(now);
	}

	private float getOpacity(long now)
	{
		final long elapsed = Math.max(0, now - fadeStartTime);
		final float progress = Math.min(1.0f, (float) elapsed / FADE_DURATION_MS);
		return fadeStartOpacity + (targetOpacity - fadeStartOpacity) * progress;
	}

	private Font getWidgetFont(int boxSize, int infoboxSize)
	{
		final Font baseFont = runeLiteConfig.infoboxFont().getFont();
		final boolean boldText = config.widgetBoldText();

		if (widgetFont == null
			|| cachedBoxSize != boxSize
			|| cachedInfoboxSize != infoboxSize
			|| cachedBoldText != boldText
			|| cachedBaseFont != baseFont)
		{
			final float scaledFontSize = Math.max(10f, baseFont.getSize2D() * boxSize / Math.max(1f, infoboxSize));
			widgetFont = baseFont.deriveFont(boldText ? Font.BOLD : Font.PLAIN, scaledFontSize);
			cachedBaseFont = baseFont;
			cachedBoxSize = boxSize;
			cachedInfoboxSize = infoboxSize;
			cachedBoldText = boldText;
		}

		return widgetFont;
	}
}

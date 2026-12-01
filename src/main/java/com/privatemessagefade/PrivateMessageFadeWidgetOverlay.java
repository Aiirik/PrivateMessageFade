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
	private Font widgetFont;
	private int cachedBoxSize = -1;
	private boolean cachedBoldText;
	private float cachedBaseFontSize = -1f;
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

		// Build text with configurable spacing
		final String spacing = " ".repeat(config.widgetCountSpacing());
		final String text = plugin.shouldRenderMovableWidgetCount()
			? "!" + spacing + currentUnreadCount
			: "!";

		final int boxSize = config.widgetSize() > 0
			? config.widgetSize()
			: runeLiteConfig.infoBoxSize();
		final Font originalFont = graphics.getFont();
		final Font currentWidgetFont = getWidgetFont(boxSize);
		final int textWidth = graphics.getFontMetrics(currentWidgetFont).stringWidth(text);
		final int preferredWidth = textWidth + TEXT_PADDING;

		graphics.setFont(currentWidgetFont);
		panelComponent.setBackgroundColor(config.widgetBackgroundColor());
		panelComponent.getChildren().add(TitleComponent.builder()
			.text(text)
			.color(config.widgetTextColor())
			.preferredSize(new Dimension(preferredWidth, boxSize))
			.build());

		panelComponent.setPreferredSize(new Dimension(preferredWidth, boxSize));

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

	private Font getWidgetFont(int boxSize)
	{
		final Font baseFont = runeLiteConfig.infoboxFont().getFont();
		final boolean boldText = config.widgetBoldText();
		final int style = boldText ? Font.BOLD : Font.PLAIN;
		final float baseFontSize = baseFont.getSize2D();

		if (widgetFont == null
			|| cachedBoxSize != boxSize
			|| cachedBoldText != boldText
			|| cachedBaseFontSize != baseFontSize)
		{
			final float scaledFontSize = Math.max(10f, baseFontSize * boxSize / Math.max(1f, runeLiteConfig.infoBoxSize()));
			widgetFont = baseFont.deriveFont(style, scaledFontSize);
			cachedBoxSize = boxSize;
			cachedBoldText = boldText;
			cachedBaseFontSize = baseFontSize;
		}

		return widgetFont;
	}
}

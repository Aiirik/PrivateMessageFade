package com.privatemessagefade;

import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import javax.inject.Inject;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.components.TextComponent;

public class PrivateMessageFadeOverlay extends Overlay
{
	private static final int RIGHT_PADDING = 3;
	private static final int TOP_PADDING = 3;

	private final Client client;
	private final PrivateMessageFadePlugin plugin;
	private final PrivateMessageFadeConfig config;
	private final TextComponent textComponent = new TextComponent();
	private Font bangFont;
	private Font countFont;
	private int bangFontSize = -1;
	private int countFontSize = -1;
	private int displayedCount;
	private int displayedSpacing;
	private String countText;

	@Inject
	private PrivateMessageFadeOverlay(Client client, PrivateMessageFadePlugin plugin, PrivateMessageFadeConfig config)
	{
		this.client = client;
		this.plugin = plugin;
		this.config = config;

		setLayer(OverlayLayer.ABOVE_WIDGETS);
		setPosition(OverlayPosition.DYNAMIC);
		textComponent.setOutline(true);
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		if (!plugin.shouldShowPrivateTabIndicator())
		{
			return null;
		}

		final Widget privateTab = client.getWidget(InterfaceID.Chatbox.CHAT_PRIVATE);
		if (privateTab == null || privateTab.isHidden())
		{
			return null;
		}
		final Rectangle privateTabBounds = privateTab.getBounds();
		if (privateTabBounds == null || privateTabBounds.isEmpty())
		{
			return null;
		}

		updateFonts();

		final FontMetrics bangMetrics = graphics.getFontMetrics(bangFont);
		final int x = privateTabBounds.x + privateTabBounds.width - RIGHT_PADDING + config.indicatorOffsetX();
		final int y = privateTabBounds.y - TOP_PADDING + config.indicatorOffsetY();
		final int baselineY = y + bangMetrics.getAscent();

		textComponent.setColor(config.privateTabTextColor());
		textComponent.setFont(bangFont);
		textComponent.setText("!");
		final int bangX = x - bangMetrics.stringWidth("!");
		textComponent.setPosition(bangX, baselineY);
		Dimension dimension = textComponent.render(graphics);

		if (plugin.shouldRenderPrivateTabCount())
		{
			final int spacing = config.privateTabCountSpacing();
			final int unreadCount = plugin.getUnreadCount();
			if (unreadCount != displayedCount || spacing != displayedSpacing)
			{
				countText = " ".repeat(spacing) + unreadCount;
				displayedCount = unreadCount;
				displayedSpacing = spacing;
			}

			final int countX = x + 2;
			textComponent.setPosition(countX, baselineY);
			textComponent.setFont(countFont);
			textComponent.setText(countText);
			final Dimension countDimension = textComponent.render(graphics);
			dimension = new Dimension(dimension.width + 2 + countDimension.width, Math.max(dimension.height, countDimension.height));
		}

		return dimension;
	}

	private void updateFonts()
	{
		final int nextBangFontSize = config.indicatorBangSize();
		if (bangFont == null || bangFontSize != nextBangFontSize)
		{
			bangFont = new Font("SansSerif", Font.BOLD, nextBangFontSize);
			bangFontSize = nextBangFontSize;
		}

		final int nextCountFontSize = config.indicatorCountSize();
		if (countFont == null || countFontSize != nextCountFontSize)
		{
			countFont = new Font("SansSerif", Font.BOLD, nextCountFontSize);
			countFontSize = nextCountFontSize;
		}
	}
}

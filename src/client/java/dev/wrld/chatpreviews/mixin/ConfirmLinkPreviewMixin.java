package dev.wrld.chatpreviews.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import dev.wrld.chatpreviews.ChatPreviews;
import dev.wrld.chatpreviews.ChatPreviewsConfig;
import dev.wrld.chatpreviews.ChromiumPlayer;
import dev.wrld.chatpreviews.GifDecoder;
import dev.wrld.chatpreviews.VinylRenderer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.net.URI;

@Mixin(ConfirmLinkScreen.class)
public abstract class ConfirmLinkPreviewMixin extends ConfirmScreen {
	@Shadow
	@Final
	private URI url;

	@Unique
	private ChatPreviews.PreviewState chatpreviews$preview;
	@Unique
	private int chatpreviews$cardX, chatpreviews$cardY, chatpreviews$cardW, chatpreviews$cardH;
	@Unique
	private boolean chatpreviews$zoomed;

	protected ConfirmLinkPreviewMixin() {
		super(b -> {}, Component.empty(), Component.empty());
	}

	@Override
	protected void init() {
		chatpreviews$zoomed = false;
		chatpreviews$preview = ChatPreviews.load(this.url);
		if (ChatPreviewsConfig.get().directOpenLinks && chatpreviews$preview != null) {
			this.callback.accept(true);
			return;
		}
		super.init();
	}

	@Override
	protected void repositionElements() {
		super.repositionElements();
		if (chatpreviews$preview == null || this.layout == null) {
			return;
		}
		int prefH = chatpreviews$previewHeight();
		int targetY = Math.min(this.height - this.layout.getHeight() - 12,
			Math.max(this.layout.getY(), 24 + prefH + 14));
		if (targetY > this.layout.getY()) {
			this.layout.setY(targetY);
			this.layout.arrangeElements();
		}
	}

	@Unique
	private int chatpreviews$previewHeight() {
		int base = switch (ChatPreviewsConfig.get().previewSize) {
			case 0 -> 108;
			case 2 -> 168;
			default -> 138;
		};
		return Math.min(base, Math.max(84, this.height - 148));
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float delta) {
		super.extractRenderState(g, mx, my, delta);
		ChatPreviews.PreviewState st = chatpreviews$preview;
		if (st == null) return;

		int ph = chatpreviews$previewHeight();
		int pw = Math.min(this.width - 36, (int) Math.round(ph * 16.0 / 9.0) + 12);
		int x = (this.width - pw) / 2;
		int y = Math.max(16, (this.layout != null ? this.layout.getY() : this.height / 2) - ph - 12);
		chatpreviews$cardX = x;
		chatpreviews$cardY = y;
		chatpreviews$cardW = pw;
		chatpreviews$cardH = ph;

		boolean hover = mx >= x && mx < x + pw && my >= y && my < y + ph;
		int borderCol = hover ? (0xFF000000 | (st.platform.accent & 0xFFFFFF)) : 0xFF555555;
		g.fill(x - 2, y - 2, x + pw + 2, y + ph + 2, 0xD8121216);
		g.outline(x - 2, y - 2, pw + 4, ph + 4, borderCol);

		int footerH = (st.title.isEmpty() && st.author.isEmpty()) ? 0 : 22;
		int mediaH = ph - footerH;

		GifDecoder.DecodedMedia dm = st.media;
		Identifier tex = dm != null && dm.ready() ? dm.currentTexture(false) : null;
		Identifier liveTex = ChromiumPlayer.currentTexture(st.url);
		if (st.platform.isAudio) {
			int discSize = Math.max(48, Math.min(pw - 24, mediaH - 12));
			VinylRenderer.draw(g, this.font, st, tex, x + pw / 2, y + mediaH / 2, discSize, hover && !chatpreviews$zoomed);
		} else if (liveTex != null) {
			g.blit(RenderPipelines.GUI_TEXTURED, liveTex, x, y, 0f, 0f, pw, mediaH, pw, mediaH);
		} else if (tex != null) {
			double scale = Math.min((double) pw / dm.width, (double) mediaH / dm.height);
			int dw = Math.max(1, (int) Math.round(dm.width * scale));
			int dh = Math.max(1, (int) Math.round(dm.height * scale));
			int dx = x + (pw - dw) / 2;
			int dy = y + (mediaH - dh) / 2;
			g.blit(RenderPipelines.GUI_TEXTURED, tex, dx, dy, 0f, 0f, dw, dh, dw, dh);
		} else if (st.loading) {
			g.centeredText(this.font, "Loading preview...", x + pw / 2, y + mediaH / 2 - 4, 0xFFCCCCCC);
		} else {
			g.centeredText(this.font, st.platform.label + " · " + "Preview unavailable", x + pw / 2, y + mediaH / 2 - 4, 0xFFAAAAAA);
		}

		// Plattform-Abzeichen oben links
		String badge = st.platform.label + (dm != null && dm.animated() ? " · GIF" : "");
		int bw = this.font.width(badge) + 8;
		g.fill(x + 4, y + 4, x + 4 + bw, y + 17, 0xCC101014);
		g.outline(x + 4, y + 4, bw, 13, 0xCC000000 | (st.platform.accent & 0xFFFFFF));
		g.text(this.font, badge, x + 8, y + 7, 0xFFFFFFFF);

		// Fullscreen/Zoom button top-right
		int zbw = 16, zbh = 13;
		int zbx = x + pw - zbw - 4, zby = y + 4;
		boolean zHov = !chatpreviews$zoomed && mx >= zbx && mx < zbx + zbw && my >= zby && my < zby + zbh;
		g.fill(zbx, zby, zbx + zbw, zby + zbh, zHov ? (0xEE000000 | (st.platform.accent & 0xFFFFFF)) : 0xCC101014);
		g.outline(zbx, zby, zbw, zbh, 0xCC000000 | (st.platform.accent & 0xFFFFFF));
		g.centeredText(this.font, "⛶", zbx + zbw / 2, zby + 3, 0xFFFFFFFF);

		// Always-visible YouTube-style Play button for video (audio uses spinning VinylRenderer above)
		if (!chatpreviews$zoomed && st.platform.isVideo) {
			int pW = 36, pH = 24;
			int pX = x + (pw - pW) / 2;
			int pY = y + (mediaH - pH) / 2;
			boolean pHov = mx >= pX && mx < pX + pW && my >= pY && my < pY + pH;
			boolean playing = ChromiumPlayer.isPlaying(st.url);
			int playBg = pHov ? 0xFFFF1F1F : (hover ? 0xEECC1818 : 0xD8CC1818);
			if (hover) g.fill(x, y, x + pw, y + mediaH, 0x33000000);
			g.fill(pX, pY, pX + pW, pY + pH, playBg);
			g.outline(pX, pY, pW, pH, pHov ? 0xFFFFFFFF : 0xAAFFFFFF);
			g.centeredText(this.font, playing ? "❚❚" : "▶", pX + pW / 2 + (playing ? 0 : 1), pY + 8, 0xFFFFFFFF);
		} else if (!st.platform.isAudio && hover && !chatpreviews$zoomed) {
			g.fill(x, y, x + pw, y + mediaH, 0x44000000);
			String icon = "⊕ Zoom";
			int iw = this.font.width(icon) + 14;
			int ix = x + (pw - iw) / 2;
			int iy = y + (mediaH - 18) / 2;
			g.fill(ix, iy, ix + iw, iy + 18, 0xDD141418);
			g.outline(ix, iy, iw, 18, 0xFF000000 | (st.platform.accent & 0xFFFFFF));
			g.centeredText(this.font, icon, x + pw / 2, iy + 5, 0xFFFFFFFF);
		}

		// Titel & Autor unten im Rahmen
		if (footerH > 0) {
			int fy = y + mediaH;
			g.fill(x, fy, x + pw, y + ph, 0xEE18181E);
			String line = st.title.isEmpty() ? st.author : (st.author.isEmpty() ? st.title : st.title + " — " + st.author);
			String cut = this.font.plainSubstrByWidth(line, pw - 12);
			if (cut.length() < line.length() && cut.length() > 1) cut = cut.substring(0, cut.length() - 1) + "…";
			g.text(this.font, cut, x + 6, fy + 7, 0xFFF2F2F6);
		}

		if (chatpreviews$zoomed && (tex != null || liveTex != null)) {
			g.fill(0, 0, this.width, this.height, 0xD8000000);
			int maxW = this.width - 48;
			int maxH = this.height - 76;
			int srcW = liveTex != null ? ChromiumPlayer.VIEW_W : dm.width;
			int srcH = liveTex != null ? ChromiumPlayer.VIEW_H : dm.height;
			double scale = Math.min((double) maxW / srcW, (double) maxH / srcH);
			int dw = Math.max(120, (int) Math.round(srcW * scale));
			int dh = Math.max(80, (int) Math.round(srcH * scale));
			int dx = (this.width - dw) / 2;
			int dy = (this.height - dh) / 2 - 10;
			int accent = 0xFF000000 | (st.platform.accent & 0xFFFFFF);
			g.fill(dx - 3, dy - 3, dx + dw + 3, dy + dh + 26, 0xFF101016);
			g.outline(dx - 3, dy - 3, dw + 6, dh + 29, accent);
			Identifier shown = liveTex != null ? liveTex : tex;
			g.blit(RenderPipelines.GUI_TEXTURED, shown, dx, dy, 0f, 0f, dw, dh, dw, dh);
			if (liveTex == null && (st.platform.isVideo || st.platform.isAudio)) {
				int pW = 46, pH = 30;
				int pX = dx + (dw - pW) / 2, pY = dy + (dh - pH) / 2;
				boolean pHov = mx >= pX && mx < pX + pW && my >= pY && my < pY + pH;
				g.fill(pX, pY, pX + pW, pY + pH, pHov ? 0xFFFF1F1F : 0xDDCC1818);
				g.outline(pX, pY, pW, pH, 0xFFFFFFFF);
				g.centeredText(this.font, "▶", pX + pW / 2 + 1, pY + 11, 0xFFFFFFFF);
			}
			String cap = st.title.isEmpty() ? st.platform.label : st.title;
			g.text(this.font, this.font.plainSubstrByWidth(cap, Math.max(40, dw - 104)), dx + 4, dy + dh + 9, 0xFFF2F2F8);
			int obw = 94, obh = 16, obx = dx + dw - obw - 2, oby = dy + dh + 5;
			boolean obHov = mx >= obx && mx < obx + obw && my >= oby && my < oby + obh;
			g.fill(obx, oby, obx + obw, oby + obh, obHov ? accent : 0xFF282838);
			g.outline(obx, oby, obw, obh, accent);
			g.centeredText(this.font, ChromiumPlayer.isPlaying(st.url) ? "❚❚ Stop" : "▶ Play In-Game", obx + obw / 2, oby + 4, 0xFFFFFFFF);
			g.centeredText(this.font, "Click outside or press ESC to close", this.width / 2, dy + dh + 32, 0xFFCCCCCC);
		}
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
		ChatPreviews.PreviewState st = chatpreviews$preview;
		if (st != null && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
			double mx = event.x(), my = event.y();
			if (chatpreviews$zoomed && st.media != null && st.media.ready()) {
				GifDecoder.DecodedMedia dm = st.media;
				int maxW = this.width - 48, maxH = this.height - 76;
				double scale = Math.min((double) maxW / dm.width, (double) maxH / dm.height);
				int dw = Math.max(120, (int) Math.round(dm.width * scale));
				int dh = Math.max(80, (int) Math.round(dm.height * scale));
				int dx = (this.width - dw) / 2, dy = (this.height - dh) / 2 - 10;
				int obw = 94, obh = 16, obx = dx + dw - obw - 2, oby = dy + dh + 5;
				int pW = 46, pH = 30, pX = dx + (dw - pW) / 2, pY = dy + (dh - pH) / 2;
				boolean hitOpen = (mx >= obx && mx < obx + obw && my >= oby && my < oby + obh)
					|| ((st.platform.isVideo || st.platform.isAudio) && mx >= pX && mx < pX + pW && my >= pY && my < pY + pH);
				if (hitOpen) {
					ChromiumPlayer.toggle(st.platform, st.url);
					return true;
				}
				chatpreviews$zoomed = false;
				return true;
			}
			if (mx >= chatpreviews$cardX && mx < chatpreviews$cardX + chatpreviews$cardW
					&& my >= chatpreviews$cardY && my < chatpreviews$cardY + chatpreviews$cardH) {
				int zbw = 16, zbh = 13;
				int zbx = chatpreviews$cardX + chatpreviews$cardW - zbw - 4;
				int zby = chatpreviews$cardY + 4;
				if (mx >= zbx && mx < zbx + zbw && my >= zby && my < zby + zbh && st.media != null && st.media.ready()) {
					chatpreviews$zoomed = true;
					return true;
				}
				if (st.platform.isAudio) {
					ChromiumPlayer.toggle(st.platform, st.url);
				} else if (st.platform.isVideo) {
					int footerH = (st.title.isEmpty() && st.author.isEmpty()) ? 0 : 22;
					int mediaH = chatpreviews$cardH - footerH;
					int pW = 36, pH = 24;
					int pX = chatpreviews$cardX + (chatpreviews$cardW - pW) / 2;
					int pY = chatpreviews$cardY + (mediaH - pH) / 2;
					if (mx >= pX && mx < pX + pW && my >= pY && my < pY + pH) {
						ChromiumPlayer.toggle(st.platform, st.url);
					} else if (st.media != null && st.media.ready()) {
						chatpreviews$zoomed = true;
					} else {
						ChromiumPlayer.toggle(st.platform, st.url);
					}
				} else if (st.media != null && st.media.ready()) {
					chatpreviews$zoomed = true;
				}
				return true;
			}
		}
		return super.mouseClicked(event, doubled);
	}
}

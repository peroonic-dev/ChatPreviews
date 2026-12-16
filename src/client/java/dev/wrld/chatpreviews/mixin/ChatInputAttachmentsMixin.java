package dev.wrld.chatpreviews.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import dev.wrld.chatpreviews.ChatPreviews;
import dev.wrld.chatpreviews.ChatPreviewsConfig;
import dev.wrld.chatpreviews.ChromiumPlayer;
import dev.wrld.chatpreviews.GifDecoder;
import dev.wrld.chatpreviews.VinylRenderer;
import java.awt.Desktop;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Mixin(ChatScreen.class)
public abstract class ChatInputAttachmentsMixin extends Screen {
	@Shadow
	protected EditBox input;

	@Unique
	private static final Pattern URL_PAT = Pattern.compile("(?i)\\bhttps?://[^\\s<>\"']+");
	@Unique
	private static final int CARD_W = 112, CARD_H = 50, CARD_GAP = 5;

	@Unique
	private String cp$lastText = "";
	@Unique
	private final List<String> cp$urls = new ArrayList<>();
	@Unique
	private int cp$scrollX;
	@Unique
	private ChatPreviews.PreviewState cp$lightbox;
	@Unique
	private String cp$lightboxUrl;

	protected ChatInputAttachmentsMixin() {
		super(Component.empty());
	}

	@Unique
	private void cp$syncUrls() {
		if (!ChatPreviewsConfig.get().enabled || !ChatPreviewsConfig.get().showInputAttachments || this.input == null) {
			cp$urls.clear();
			return;
		}
		String val = this.input.getValue();
		if (val == null) val = "";
		if (val.equals(cp$lastText)) return;
		cp$lastText = val;
		cp$urls.clear();
		LinkedHashSet<String> seen = new LinkedHashSet<>();
		Matcher m = URL_PAT.matcher(val);
		while (m.find()) {
			String raw = m.group().replaceAll("[.,;:!?)]+$", "");
			if (!seen.add(raw)) continue;
			try {
				URI uri = URI.create(raw);
				if (ChatPreviews.load(uri) != null) {
					cp$urls.add(raw);
				}
			} catch (Throwable ignored) {}
		}
		if (cp$urls.isEmpty()) cp$scrollX = 0;
	}

	@Unique
	private int[] cp$stripRect() {
		int x = 4;
		int w = Math.max(120, this.width - 56);
		int h = CARD_H + 8;
		int y = this.height - 16 - h;
		return new int[] {x, y, w, h};
	}

	@Inject(method = "extractRenderState", at = @At("TAIL"))
	private void cp$renderAttachments(GuiGraphicsExtractor g, int mx, int my, float delta, CallbackInfo ci) {
		cp$syncUrls();
		if (!cp$urls.isEmpty()) {
			int[] sr = cp$stripRect();
			int sx = sr[0], sy = sr[1], sw = sr[2], sh = sr[3];
			int totalW = cp$urls.size() * (CARD_W + CARD_GAP) - CARD_GAP;
			int maxScroll = Math.max(0, totalW - (sw - 8));
			cp$scrollX = Math.max(0, Math.min(cp$scrollX, maxScroll));

			g.fill(sx, sy, sx + sw, sy + sh, 0xCC101016);
			g.outline(sx, sy, sw, sh, 0xFF3E3A54);

			g.enableScissor(sx + 3, sy + 2, sx + sw - 3, sy + sh - 2);
			int cx = sx + 4 - cp$scrollX;
			int cy = sy + 4;
			for (String url : cp$urls) {
				if (cx + CARD_W >= sx && cx <= sx + sw) {
					ChatPreviews.PreviewState st = null;
					try { st = ChatPreviews.load(URI.create(url)); } catch (Throwable ignored) {}
					boolean hov = cp$lightbox == null && mx >= cx && mx < cx + CARD_W && my >= cy && my < cy + CARD_H;
					g.fill(cx, cy, cx + CARD_W, cy + CARD_H, 0xEE181822);
					int accent = st != null ? (0xFF000000 | (st.platform.accent & 0xFFFFFF)) : 0xFF8B5CF6;
					g.outline(cx, cy, CARD_W, CARD_H, hov ? accent : 0xFF383848);

					// Thumbnail links (44x44)
					int tx = cx + 3, ty = cy + 3, ts = CARD_H - 6;
					g.fill(tx, ty, tx + ts, ty + ts, 0xFF0E0E14);
					GifDecoder.DecodedMedia dm = st != null ? st.media : null;
					Identifier tex = dm != null && dm.ready() ? dm.currentTexture(false) : null;
					if (tex != null) {
						double sc = Math.min((double) ts / dm.width, (double) ts / dm.height);
						int dw = Math.max(1, (int) Math.round(dm.width * sc));
						int dh = Math.max(1, (int) Math.round(dm.height * sc));
						g.blit(RenderPipelines.GUI_TEXTURED, tex, tx + (ts - dw) / 2, ty + (ts - dh) / 2, 0f, 0f, dw, dh, dw, dh);
					} else {
						g.centeredText(this.font, st != null && st.loading ? "…" : "▶", tx + ts / 2, ty + ts / 2 - 4, 0xFF9999AA);
					}

					// Plattform + Titel rechts
					int rx = tx + ts + 5, rw = CARD_W - ts - 18;
					String plat = st != null ? st.platform.label : "Link";
					g.text(this.font, this.font.plainSubstrByWidth(plat, rw), rx, cy + 6, accent);
					String title = (st != null && !st.title.isEmpty()) ? st.title : url.replaceFirst("^https?://", "");
					g.text(this.font, this.font.plainSubstrByWidth(title, rw), rx, cy + 18, 0xFFE8E8F0);
					g.text(this.font, "Click = view", rx, cy + 32, 0xFF8C8CA0);

					// × Entfernen-Knopf oben rechts
					int xx = cx + CARD_W - 12, xy = cy + 2;
					boolean xhov = cp$lightbox == null && mx >= xx && mx < xx + 10 && my >= xy && my < xy + 10;
					g.fill(xx, xy, xx + 10, xy + 10, xhov ? 0xCCEF4444 : 0x99262632);
					g.centeredText(this.font, "×", xx + 5, xy + 1, 0xFFFFFFFF);
				}
				cx += CARD_W + CARD_GAP;
			}
			g.disableScissor();
		}

		// Vollbild-Lightbox wenn ein Anhang angeklickt wurde
		if (cp$lightbox != null) {
			g.nextStratum();
			g.fill(0, 0, this.width, this.height, 0xD808080E);
			GifDecoder.DecodedMedia dm = cp$lightbox.media;
			Identifier tex = dm != null && dm.ready() ? dm.currentTexture(false) : null;
			int maxW = this.width - 64;
			int maxH = this.height - 90;
			int dw = Math.min(maxW, 320), dh = Math.min(maxH, 180);
			if (tex != null) {
				double sc = Math.min((double) maxW / dm.width, (double) maxH / dm.height);
				dw = Math.max(40, (int) Math.round(dm.width * sc));
				dh = Math.max(40, (int) Math.round(dm.height * sc));
			}
			int dx = (this.width - dw) / 2;
			int dy = (this.height - dh) / 2 - 10;
			int accent = 0xFF000000 | (cp$lightbox.platform.accent & 0xFFFFFF);
			g.fill(dx - 4, dy - 4, dx + dw + 4, dy + dh + 26, 0xF514141C);
			g.outline(dx - 4, dy - 4, dw + 8, dh + 30, accent);
			Identifier liveTex = ChromiumPlayer.currentTexture(cp$lightbox.url);
			if (cp$lightbox.platform.isAudio) {
				int discSize = Math.max(64, Math.min(dw - 20, dh - 16));
				boolean discHov = mx >= dx && mx < dx + dw && my >= dy && my < dy + dh;
				VinylRenderer.draw(g, this.font, cp$lightbox, tex, dx + dw / 2, dy + dh / 2, discSize, discHov);
			} else if (liveTex != null) {
				g.blit(RenderPipelines.GUI_TEXTURED, liveTex, dx, dy, 0f, 0f, dw, dh, dw, dh);
			} else if (tex != null) {
				g.blit(RenderPipelines.GUI_TEXTURED, tex, dx, dy, 0f, 0f, dw, dh, dw, dh);
				if (cp$lightbox.platform.isVideo) {
					int pW = 46, pH = 30, pX = dx + (dw - pW) / 2, pY = dy + (dh - pH) / 2;
					boolean pHov = mx >= pX && mx < pX + pW && my >= pY && my < pY + pH;
					boolean playing = ChromiumPlayer.isPlaying(cp$lightbox.url);
					g.fill(pX, pY, pX + pW, pY + pH, pHov ? 0xFFFF1F1F : 0xDDCC1818);
					g.outline(pX, pY, pW, pH, 0xFFFFFFFF);
					g.centeredText(this.font, playing ? "❚❚" : "▶", pX + pW / 2 + (playing ? 0 : 1), pY + 11, 0xFFFFFFFF);
				}
			} else {
				g.centeredText(this.font, cp$lightbox.loading ? "Loading preview..." : cp$lightbox.platform.label, this.width / 2, dy + dh / 2 - 4, 0xFFCCCCCC);
			}
			String cap = cp$lightbox.title.isEmpty() ? cp$lightboxUrl : cp$lightbox.title;
			g.text(this.font, this.font.plainSubstrByWidth(cap, dw - 96), dx + 4, dy + dh + 9, 0xFFF2F2F8);

			// Play / Open button bottom right inside Lightbox
			int bx = dx + dw - 86, by = dy + dh + 5, bw = 82, bh = 16;
			boolean bhov = mx >= bx && mx < bx + bw && my >= by && my < by + bh;
			g.fill(bx, by, bx + bw, by + bh, bhov ? accent : 0xFF282838);
			g.outline(bx, by, bw, bh, accent);
			boolean isMedia = cp$lightbox.platform.isVideo || cp$lightbox.platform.isAudio;
			String btnLbl = isMedia ? (ChromiumPlayer.isPlaying(cp$lightbox.url) ? "❚❚ Stop" : "▶ Play") : "Open Link";
			g.centeredText(this.font, btnLbl, bx + bw / 2, by + 4, 0xFFFFFFFF);
			g.centeredText(this.font, "Click outside or press ESC to close", this.width / 2, dy + dh + 32, 0xFF9999AA);
		}
	}

	@Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
	private void cp$onClick(MouseButtonEvent event, boolean doubled, CallbackInfoReturnable<Boolean> cir) {
		if (event.button() != InputConstants.MOUSE_BUTTON_LEFT) return;
		double mx = event.x(), my = event.y();

		if (cp$lightbox != null) {
			GifDecoder.DecodedMedia dm = cp$lightbox.media;
			int maxW = this.width - 64, maxH = this.height - 90;
			int dw = Math.min(maxW, 320), dh = Math.min(maxH, 180);
			if (dm != null && dm.ready()) {
				double sc = Math.min((double) maxW / dm.width, (double) maxH / dm.height);
				dw = Math.max(40, (int) Math.round(dm.width * sc));
				dh = Math.max(40, (int) Math.round(dm.height * sc));
			}
			int dx = (this.width - dw) / 2, dy = (this.height - dh) / 2 - 10;
			int bx = dx + dw - 86, by = dy + dh + 5, bw = 82, bh = 16;
			boolean hitBtn = mx >= bx && mx < bx + bw && my >= by && my < by + bh;
			boolean hitMedia = (cp$lightbox.platform.isVideo || cp$lightbox.platform.isAudio)
				&& mx >= dx && mx < dx + dw && my >= dy && my < dy + dh;
			if ((hitBtn || hitMedia) && cp$lightboxUrl != null) {
				if (cp$lightbox.platform.isVideo || cp$lightbox.platform.isAudio) {
					ChromiumPlayer.toggle(cp$lightbox.platform, cp$lightboxUrl);
					cir.setReturnValue(true);
					return;
				}
				try {
					if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
						Desktop.getDesktop().browse(URI.create(cp$lightboxUrl));
					} else {
						new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", cp$lightboxUrl).start();
					}
				} catch (Throwable ignored) {}
			}
			cp$lightbox = null;
			cp$lightboxUrl = null;
			cir.setReturnValue(true);
			return;
		}

		if (cp$urls.isEmpty()) return;
		int[] sr = cp$stripRect();
		int sx = sr[0], sy = sr[1], sw = sr[2], sh = sr[3];
		if (mx < sx || mx >= sx + sw || my < sy || my >= sy + sh) return;

		int cx = sx + 4 - cp$scrollX;
		int cy = sy + 4;
		for (String url : new ArrayList<>(cp$urls)) {
			if (mx >= cx && mx < cx + CARD_W && my >= cy && my < cy + CARD_H) {
				int xx = cx + CARD_W - 12, xy = cy + 2;
				if (mx >= xx && mx < xx + 10 && my >= xy && my < xy + 10) {
					// Link sauber aus dem Textfeld entfernen
					if (this.input != null) {
						String updated = this.input.getValue().replace(url, "").replaceAll("  +", " ").trim();
						this.input.setValue(updated);
						cp$lastText = "";
					}
					cir.setReturnValue(true);
					return;
				}
				try {
					ChatPreviews.PreviewState st = ChatPreviews.load(URI.create(url));
					if (st != null) {
						cp$lightbox = st;
						cp$lightboxUrl = url;
						cir.setReturnValue(true);
						return;
					}
				} catch (Throwable ignored) {}
			}
			cx += CARD_W + CARD_GAP;
		}
		cir.setReturnValue(true);
	}

	@Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
	private void cp$onKey(KeyEvent event, CallbackInfoReturnable<Boolean> cir) {
		if (cp$lightbox != null && event.key() == InputConstants.KEY_ESCAPE) {
			cp$lightbox = null;
			cp$lightboxUrl = null;
			cir.setReturnValue(true);
		}
	}

	@Inject(method = "mouseScrolled", at = @At("HEAD"), cancellable = true)
	private void cp$onScroll(double mx, double my, double sx, double sy, CallbackInfoReturnable<Boolean> cir) {
		if (!cp$urls.isEmpty() && cp$lightbox == null) {
			int[] sr = cp$stripRect();
			if (mx >= sr[0] && mx < sr[0] + sr[2] && my >= sr[1] && my < sr[1] + sr[3]) {
				int totalW = cp$urls.size() * (CARD_W + CARD_GAP) - CARD_GAP;
				int maxScroll = Math.max(0, totalW - (sr[2] - 8));
				cp$scrollX = Math.max(0, Math.min(maxScroll, cp$scrollX - (int) (Math.signum(sy) * 48)));
				cir.setReturnValue(true);
			}
		}
	}
}

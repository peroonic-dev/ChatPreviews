package dev.wrld.chatpreviews;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class VinylRenderer {
	private static final Map<String, Float> ANGLES = new ConcurrentHashMap<>();
	private static final Map<String, Long> LAST_NS = new ConcurrentHashMap<>();
	private static Identifier vinylRingTex;

	private VinylRenderer() {}

	private static Identifier ensureVinylRing() {
		if (vinylRingTex != null) return vinylRingTex;
		try {
			int sz = 128;
			NativeImage img = new NativeImage(sz, sz, true);
			float half = sz / 2f;
			for (int y = 0; y < sz; y++) {
				for (int x = 0; x < sz; x++) {
					float dx = x + 0.5f - half;
					float dy = y + 0.5f - half;
					float r = (float) Math.sqrt(dx * dx + dy * dy);
					if (r > half - 1f) {
						img.setPixel(x, y, 0x00000000);
					} else if (r > half - 2.2f) {
						img.setPixel(x, y, 0xFF3A3A48);
					} else if (r > half * 0.54f) {
						// Vinyl grooves + subtle diagonal sheen
						boolean groove = ((int) r) % 4 == 0;
						float sheen = Math.abs(dx + dy) < 16f ? 1.35f : 1.0f;
						int v = Math.min(255, Math.round((groove ? 28 : 16) * sheen));
						int abgr = 0xFF000000 | (v << 16) | (v << 8) | v;
						img.setPixel(x, y, abgr);
					} else if (r > half * 0.50f) {
						img.setPixel(x, y, 0xFF555566);
					} else if (r < 5.5f) {
						img.setPixel(x, y, 0xFF0E0E14);
					} else {
						img.setPixel(x, y, 0x00000000);
					}
				}
			}
			Identifier id = Identifier.fromNamespaceAndPath("chatpreviews", "vinyl_ring");
			Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "chatpreviews_vinyl", img));
			vinylRingTex = id;
		} catch (Throwable ignored) {}
		return vinylRingTex;
	}

	public static void draw(GuiGraphicsExtractor g, Font font, ChatPreviews.PreviewState st, Identifier albumTex, int cx, int cy, int diameter, boolean hovered) {
		boolean playing = ChromiumPlayer.isPlaying(st.url);
		long now = System.nanoTime();
		long prev = LAST_NS.getOrDefault(st.url, now);
		LAST_NS.put(st.url, now);
		float angle = ANGLES.getOrDefault(st.url, 0f);
		if (playing) {
			float dt = Math.min(0.1f, Math.max(0.001f, (now - prev) / 1_000_000_000f));
			angle = (angle + dt * 1.9f) % ((float) (Math.PI * 2.0));
			ANGLES.put(st.url, angle);
		}

		int r = diameter / 2;
		int artSize = Math.max(16, (int) Math.round(diameter * 0.56));
		int artHalf = artSize / 2;

		g.pose().pushMatrix();
		g.pose().translate(cx, cy);
		g.pose().rotate(angle);
		if (albumTex != null) {
			g.blit(RenderPipelines.GUI_TEXTURED, albumTex, -artHalf, -artHalf, 0f, 0f, artSize, artSize, artSize, artSize);
		} else {
			g.fill(-artHalf, -artHalf, artHalf, artHalf, 0xFF000000 | (st.platform.accent & 0xFFFFFF));
		}
		Identifier ring = ensureVinylRing();
		if (ring != null) {
			g.blit(RenderPipelines.GUI_TEXTURED, ring, -r, -r, 0f, 0f, diameter, diameter, diameter, diameter);
		}
		g.pose().popMatrix();

		// Center Play / Pause button overlay
		int bW = 24, bH = 20;
		int bx = cx - bW / 2, by = cy - bH / 2;
		int accent = 0xFF000000 | (st.platform.accent & 0xFFFFFF);
		g.fill(bx, by, bx + bW, by + bH, hovered ? accent : (playing ? 0xDD141418 : 0xCC101016));
		g.outline(bx, by, bW, bH, accent);
		g.centeredText(font, playing ? "❚❚" : "▶", cx + (playing ? 0 : 1), by + 6, 0xFFFFFFFF);
	}
}

package dev.wrld.chatpreviews;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageInputStream;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public final class GifDecoder {
	private static final int MAX_GIF_FRAMES = 48;
	private static final int MAX_CACHE = 24;
	private static final AtomicInteger SEQ = new AtomicInteger(1);

	private static final Map<String, DecodedMedia> CACHE = new LinkedHashMap<>(32, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, DecodedMedia> eldest) {
			if (size() > MAX_CACHE) {
				DecodedMedia old = eldest.getValue();
				if (old != null) {
					old.releaseAsync();
				}
				return true;
			}
			return false;
		}
	};

	private GifDecoder() {}

	public static synchronized DecodedMedia getCached(String key) {
		return CACHE.get(key);
	}

	public static synchronized void putCached(String key, DecodedMedia media) {
		if (media != null) {
			CACHE.put(key, media);
		}
	}

	public static DecodedMedia decode(byte[] data, int maxW, int maxH) {
		if (data == null || data.length < 16) {
			return null;
		}
		try {
			boolean isGif = data.length >= 6 && data[0] == 'G' && data[1] == 'I' && data[2] == 'F';
			List<RawFrame> rawFrames = isGif ? decodeGif(data, maxW, maxH) : decodeStatic(data, maxW, maxH);
			if (rawFrames == null || rawFrames.isEmpty()) {
				return null;
			}
			int w = rawFrames.get(0).image.getWidth();
			int h = rawFrames.get(0).image.getHeight();
			DecodedMedia media = new DecodedMedia(w, h, rawFrames.size());
			for (int i = 0; i < rawFrames.size(); i++) {
				media.delays[i] = rawFrames.get(i).delayMs;
			}
			Minecraft mc = Minecraft.getInstance();
			mc.execute(() -> media.uploadOnRenderThread(rawFrames));
			return media;
		} catch (Throwable ignored) {
			return null;
		}
	}

	private static List<RawFrame> decodeStatic(byte[] data, int maxW, int maxH) throws Exception {
		BufferedImage src = ImageIO.read(new ByteArrayInputStream(data));
		if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) {
			return null;
		}
		BufferedImage scaled = scaleToFit(src, maxW, maxH);
		List<RawFrame> out = new ArrayList<>(1);
		out.add(new RawFrame(toNative(scaled), 1000));
		return out;
	}

	private static List<RawFrame> decodeGif(byte[] data, int maxW, int maxH) throws Exception {
		Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("gif");
		if (!readers.hasNext()) {
			return decodeStatic(data, maxW, maxH);
		}
		ImageReader reader = readers.next();
		List<RawFrame> out = new ArrayList<>();
		try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
			reader.setInput(iis, false);
			int count = Math.min(reader.getNumImages(true), MAX_GIF_FRAMES);
			if (count <= 0) {
				return decodeStatic(data, maxW, maxH);
			}
			int canvasW = 0, canvasH = 0;
			IIOMetadata streamMeta = reader.getStreamMetadata();
			if (streamMeta != null) {
				Node root = streamMeta.getAsTree("javax_imageio_gif_stream_1.0");
				Node lsd = findChild(root, "LogicalScreenDescriptor");
				if (lsd != null) {
					canvasW = attrInt(lsd, "logicalScreenWidth", 0);
					canvasH = attrInt(lsd, "logicalScreenHeight", 0);
				}
			}
			BufferedImage first = reader.read(0);
			if (canvasW <= 0) canvasW = first.getWidth();
			if (canvasH <= 0) canvasH = first.getHeight();

			BufferedImage master = new BufferedImage(canvasW, canvasH, BufferedImage.TYPE_INT_ARGB);
			BufferedImage backup = null;

			for (int i = 0; i < count; i++) {
				BufferedImage frame = i == 0 ? first : reader.read(i);
				int fx = 0, fy = 0, delayMs = 90;
				String disposal = "none";
				IIOMetadata meta = reader.getImageMetadata(i);
				if (meta != null) {
					Node root = meta.getAsTree("javax_imageio_gif_image_1.0");
					Node imgDesc = findChild(root, "ImageDescriptor");
					if (imgDesc != null) {
						fx = attrInt(imgDesc, "imageLeftPosition", 0);
						fy = attrInt(imgDesc, "imageTopPosition", 0);
					}
					Node gce = findChild(root, "GraphicControlExtension");
					if (gce != null) {
						int d = attrInt(gce, "delayTime", 9) * 10;
						delayMs = Math.max(30, d <= 10 ? 90 : d);
						String disp = attrStr(gce, "disposalMethod");
						if (disp != null) disposal = disp;
					}
				}
				if ("restoreToPrevious".equals(disposal)) {
					backup = copyOf(master);
				}
				Graphics2D g2 = master.createGraphics();
				g2.drawImage(frame, fx, fy, null);
				g2.dispose();

				BufferedImage scaled = scaleToFit(master, maxW, maxH);
				out.add(new RawFrame(toNative(scaled), delayMs));

				if ("restoreToBackgroundColor".equals(disposal)) {
					Graphics2D clr = master.createGraphics();
					clr.setComposite(AlphaComposite.Clear);
					clr.setColor(new Color(0, 0, 0, 0));
					clr.fillRect(fx, fy, frame.getWidth(), frame.getHeight());
					clr.dispose();
				} else if ("restoreToPrevious".equals(disposal) && backup != null) {
					master = backup;
					backup = null;
				}
			}
		} finally {
			reader.dispose();
		}
		return out;
	}

	private static BufferedImage copyOf(BufferedImage src) {
		BufferedImage c = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = c.createGraphics();
		g.drawImage(src, 0, 0, null);
		g.dispose();
		return c;
	}

	private static BufferedImage scaleToFit(BufferedImage src, int maxW, int maxH) {
		int w = src.getWidth(), h = src.getHeight();
		double scale = Math.min(1.0, Math.min((double) maxW / w, (double) maxH / h));
		int nw = Math.max(1, (int) Math.round(w * scale));
		int nh = Math.max(1, (int) Math.round(h * scale));
		if (nw == w && nh == h && src.getType() == BufferedImage.TYPE_INT_ARGB) {
			return src;
		}
		BufferedImage out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = out.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.drawImage(src, 0, 0, nw, nh, null);
		g.dispose();
		return out;
	}

	private static NativeImage toNative(BufferedImage bi) {
		int w = bi.getWidth(), h = bi.getHeight();
		NativeImage img = new NativeImage(w, h, false);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				img.setPixel(x, y, bi.getRGB(x, y));
			}
		}
		return img;
	}

	private static Node findChild(Node parent, String name) {
		if (parent == null) return null;
		for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
			if (name.equals(n.getNodeName())) return n;
		}
		return null;
	}

	private static int attrInt(Node n, String key, int def) {
		String s = attrStr(n, key);
		if (s == null) return def;
		try { return Integer.parseInt(s); } catch (Exception e) { return def; }
	}

	private static String attrStr(Node n, String key) {
		NamedNodeMap m = n.getAttributes();
		if (m == null) return null;
		Node a = m.getNamedItem(key);
		return a == null ? null : a.getNodeValue();
	}

	private record RawFrame(NativeImage image, int delayMs) {}

	public static final class DecodedMedia {
		public final int width, height, frameCount;
		final int[] delays;
		private final Identifier[] ids;
		private final DynamicTexture[] textures;
		private volatile boolean ready;
		private volatile boolean released;
		private int totalDurationMs;
		private final long createdAt = System.currentTimeMillis();

		DecodedMedia(int width, int height, int frameCount) {
			this.width = width;
			this.height = height;
			this.frameCount = frameCount;
			this.delays = new int[frameCount];
			this.ids = new Identifier[frameCount];
			this.textures = new DynamicTexture[frameCount];
		}

		void uploadOnRenderThread(List<RawFrame> frames) {
			if (released) {
				for (RawFrame rf : frames) rf.image.close();
				return;
			}
			Minecraft mc = Minecraft.getInstance();
			int sum = 0;
			int seq = SEQ.getAndIncrement();
			for (int i = 0; i < frames.size(); i++) {
				RawFrame rf = frames.get(i);
				sum += rf.delayMs;
				Identifier id = Identifier.fromNamespaceAndPath("chatpreviews", "media_prev_" + seq + "_" + i);
				final int idx = i;
				DynamicTexture tex = new DynamicTexture(() -> "chatpreviews media " + seq + "_" + idx, rf.image);
				mc.getTextureManager().register(id, tex);
				tex.upload();
				ids[i] = id;
				textures[i] = tex;
			}
			totalDurationMs = Math.max(1, sum);
			ready = true;
		}

		public boolean ready() {
			return ready && !released;
		}

		public boolean animated() {
			return frameCount > 1;
		}

		public Identifier currentTexture(boolean paused) {
			if (!ready || released || ids.length == 0) return null;
			if (frameCount == 1 || paused) return ids[0];
			long t = (System.currentTimeMillis() - createdAt) % totalDurationMs;
			int acc = 0;
			for (int i = 0; i < frameCount; i++) {
				acc += delays[i];
				if (t < acc) return ids[i];
			}
			return ids[0];
		}

		public void releaseAsync() {
			if (released) return;
			released = true;
			ready = false;
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) {
				mc.execute(() -> {
					for (int i = 0; i < ids.length; i++) {
						if (ids[i] != null) {
							try { mc.getTextureManager().release(ids[i]); } catch (Throwable ignored) {}
							ids[i] = null;
						}
						textures[i] = null;
					}
				});
			}
		}
	}
}

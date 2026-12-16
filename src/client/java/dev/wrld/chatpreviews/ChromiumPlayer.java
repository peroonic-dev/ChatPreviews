package dev.wrld.chatpreviews;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ChromiumPlayer {
	private static final Pattern YT_ID = Pattern.compile(
		"(?i)(?:youtu\\.be/|youtube\\.com/(?:watch\\?.*v=|shorts/|embed/|live/))([A-Za-z0-9_-]{11})");
	private static final Pattern SPOTIFY_PATH = Pattern.compile(
		"(?i)open\\.spotify\\.com/(?:intl-[a-z]+/)?(track|album|playlist|episode)/([A-Za-z0-9]+)");
	private static final Pattern TWITCH_CHAN = Pattern.compile(
		"(?i)twitch\\.tv/([A-Za-z0-9_]+)");

	public static final int VIEW_W = 640;
	public static final int VIEW_H = 360;

	private static final HttpClient HTTP = HttpClient.newBuilder()
		.connectTimeout(Duration.ofSeconds(3))
		.build();
	private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "chatpreviews-cdp");
		t.setDaemon(true);
		return t;
	});
	private static final AtomicInteger MSG_ID = new AtomicInteger(10);

	private static volatile Process activeProcess;
	private static volatile WebSocket activeWs;
	private static volatile String activeUrl = "";
	private static volatile boolean connecting;
	private static volatile NativeImage pendingFrame;
	private static volatile boolean frameReady;
	private static Identifier texId;
	private static DynamicTexture dynTex;

	static {
		Runtime.getRuntime().addShutdownHook(new Thread(ChromiumPlayer::stop, "chatpreviews-chromium-cleanup"));
	}

	private ChromiumPlayer() {}

	public static boolean isPlaying(String url) {
		Process p = activeProcess;
		return (p != null && p.isAlive() || connecting) && url != null && url.equals(activeUrl);
	}

	public static boolean isAnyPlaying() {
		Process p = activeProcess;
		return (p != null && p.isAlive()) || connecting;
	}

	public static Identifier currentTexture(String url) {
		if (!isPlaying(url)) return null;
		NativeImage next = pendingFrame;
		if (next != null) {
			pendingFrame = null;
			try {
				if (dynTex != null) {
					try { dynTex.close(); } catch (Throwable ignored) {}
				}
				if (texId == null) {
					texId = Identifier.fromNamespaceAndPath("chatpreviews", "chromium_frame");
				}
				dynTex = new DynamicTexture(() -> "chatpreviews_chromium", next);
				Minecraft.getInstance().getTextureManager().register(texId, dynTex);
				frameReady = true;
			} catch (Throwable e) {
				try { next.close(); } catch (Throwable ignored) {}
			}
		}
		return frameReady ? texId : null;
	}

	public static void clickAt(float normX, float normY) {
		WebSocket ws = activeWs;
		if (ws == null) return;
		int x = Math.max(1, Math.min(VIEW_W - 1, Math.round(normX * VIEW_W)));
		int y = Math.max(1, Math.min(VIEW_H - 1, Math.round(normY * VIEW_H)));
		send(ws, "{\"id\":" + MSG_ID.incrementAndGet() + ",\"method\":\"Input.dispatchMouseEvent\",\"params\":{\"type\":\"mousePressed\",\"x\":" + x + ",\"y\":" + y + ",\"button\":\"left\",\"clickCount\":1}}");
		send(ws, "{\"id\":" + MSG_ID.incrementAndGet() + ",\"method\":\"Input.dispatchMouseEvent\",\"params\":{\"type\":\"mouseReleased\",\"x\":" + x + ",\"y\":" + y + ",\"button\":\"left\",\"clickCount\":1}}");
	}

	public static void stop() {
		connecting = false;
		activeUrl = "";
		frameReady = false;
		NativeImage p = pendingFrame;
		pendingFrame = null;
		if (p != null) {
			try { p.close(); } catch (Throwable ignored) {}
		}
		WebSocket ws = activeWs;
		activeWs = null;
		if (ws != null) {
			try { ws.sendClose(WebSocket.NORMAL_CLOSURE, "stop"); } catch (Throwable ignored) {}
		}
		Process proc = activeProcess;
		activeProcess = null;
		if (proc != null && proc.isAlive()) {
			try {
				proc.descendants().forEach(ProcessHandle::destroyForcibly);
				proc.destroyForcibly();
			} catch (Throwable ignored) {}
		}
	}

	public static boolean toggle(ChatPreviews.Platform platform, String url) {
		if (isPlaying(url)) {
			stop();
			return false;
		}
		play(platform, url);
		return true;
	}

	public static void play(ChatPreviews.Platform platform, String url) {
		stop();
		String browser = findChromium();
		if (browser == null) return;
		activeUrl = url;
		connecting = true;
		String embed = toEmbedUrl(platform, url);

		EXEC.execute(() -> {
			try {
				int port = pickFreePort();
				String profile = System.getProperty("java.io.tmpdir") + File.separator + "chatpreviews-cdp-" + port;
				Process proc = new ProcessBuilder(
					browser,
					"--headless=new",
					"--remote-debugging-port=" + port,
					"--window-size=" + VIEW_W + "," + VIEW_H,
					"--user-data-dir=" + profile,
					"--no-first-run",
					"--no-default-browser-check",
					"--autoplay-policy=no-user-gesture-required",
					"--mute-audio=false",
					embed
				).start();
				activeProcess = proc;

				String wsUrl = waitForWsUrl(port, url);
				if (wsUrl == null || !url.equals(activeUrl)) {
					if (url.equals(activeUrl)) stop();
					return;
				}

				StringBuilder msgBuf = new StringBuilder();
				WebSocket ws = HTTP.newWebSocketBuilder()
					.connectTimeout(Duration.ofSeconds(4))
					.buildAsync(URI.create(wsUrl), new WebSocket.Listener() {
						@Override
						public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
							msgBuf.append(data);
							if (last) {
								String full = msgBuf.toString();
								msgBuf.setLength(0);
								handleCdpMessage(webSocket, full, url);
							}
							webSocket.request(1);
							return null;
						}
					}).join();
				activeWs = ws;
				connecting = false;

				send(ws, "{\"id\":1,\"method\":\"Emulation.setDeviceMetricsOverride\",\"params\":{\"width\":" + VIEW_W + ",\"height\":" + VIEW_H + ",\"deviceScaleFactor\":1,\"mobile\":false}}");
				send(ws, "{\"id\":2,\"method\":\"Page.enable\"}");
				send(ws, "{\"id\":3,\"method\":\"Page.startScreencast\",\"params\":{\"format\":\"jpeg\",\"quality\":72,\"maxWidth\":" + VIEW_W + ",\"maxHeight\":" + VIEW_H + ",\"everyNthFrame\":1}}");
			} catch (Throwable ignored) {
				if (url.equals(activeUrl)) stop();
			}
		});
	}

	private static void handleCdpMessage(WebSocket ws, String json, String expectedUrl) {
		if (!expectedUrl.equals(activeUrl)) return;
		if (!json.contains("\"Page.screencastFrame\"")) return;
		try {
			JsonObject root = JsonParser.parseString(json).getAsJsonObject();
			JsonObject params = root.getAsJsonObject("params");
			if (params == null) return;
			int sessionId = params.get("sessionId").getAsInt();
			send(ws, "{\"id\":" + MSG_ID.incrementAndGet() + ",\"method\":\"Page.screencastFrameAck\",\"params\":{\"sessionId\":" + sessionId + "}}");

			String b64 = params.get("data").getAsString();
			byte[] jpeg = Base64.getDecoder().decode(b64);
			BufferedImage bi = ImageIO.read(new ByteArrayInputStream(jpeg));
			if (bi == null) return;
			int w = bi.getWidth(), h = bi.getHeight();
			NativeImage ni = new NativeImage(w, h, false);
			for (int y = 0; y < h; y++) {
				for (int x = 0; x < w; x++) {
					int argb = bi.getRGB(x, y);
					int r = (argb >> 16) & 0xFF;
					int g = (argb >> 8) & 0xFF;
					int b = argb & 0xFF;
					ni.setPixel(x, y, 0xFF000000 | (b << 16) | (g << 8) | r);
				}
			}
			NativeImage old = pendingFrame;
			pendingFrame = ni;
			if (old != null) {
				try { old.close(); } catch (Throwable ignored) {}
			}
		} catch (Throwable ignored) {}
	}

	private static void send(WebSocket ws, String text) {
		try { ws.sendText(text, true); } catch (Throwable ignored) {}
	}

	private static String waitForWsUrl(int port, String expectedUrl) {
		for (int i = 0; i < 30; i++) {
			if (!expectedUrl.equals(activeUrl)) return null;
			try {
				HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/json/list"))
					.timeout(Duration.ofSeconds(1)).GET().build();
				HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
				if (res.statusCode() == 200) {
					JsonArray arr = JsonParser.parseString(res.body()).getAsJsonArray();
					for (int k = 0; k < arr.size(); k++) {
						JsonObject obj = arr.get(k).getAsJsonObject();
						if (obj.has("webSocketDebuggerUrl") && "page".equals(obj.get("type").getAsString())) {
							return obj.get("webSocketDebuggerUrl").getAsString();
						}
					}
				}
			} catch (Throwable ignored) {}
			try { Thread.sleep(150); } catch (InterruptedException e) { return null; }
		}
		return null;
	}

	private static int pickFreePort() throws Exception {
		try (ServerSocket s = new ServerSocket(0)) {
			return s.getLocalPort();
		}
	}

	public static String toEmbedUrl(ChatPreviews.Platform platform, String url) {
		if (url == null) return "";
		Matcher yt = YT_ID.matcher(url);
		if (yt.find()) {
			return "https://www.youtube.com/embed/" + yt.group(1) + "?autoplay=1&rel=0";
		}
		Matcher sp = SPOTIFY_PATH.matcher(url);
		if (sp.find()) {
			return "https://open.spotify.com/embed/" + sp.group(1).toLowerCase(Locale.ROOT) + "/" + sp.group(2) + "?utm_source=generator&theme=0";
		}
		if (platform == ChatPreviews.Platform.SOUNDCLOUD) {
			return "https://w.soundcloud.com/player/?url=" + URLEncoder.encode(url, StandardCharsets.UTF_8) + "&auto_play=true&visual=true";
		}
		if (platform == ChatPreviews.Platform.TWITCH) {
			Matcher tw = TWITCH_CHAN.matcher(url);
			if (tw.find()) {
				return "https://player.twitch.tv/?channel=" + tw.group(1) + "&parent=localhost&autoplay=true";
			}
		}
		return url;
	}

	private static String findChromium() {
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		if (os.contains("win")) {
			String[] paths = {
				"C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
				"C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe",
				"C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
				"C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
				System.getenv("LOCALAPPDATA") + "\\Google\\Chrome\\Application\\chrome.exe",
				System.getenv("LOCALAPPDATA") + "\\BraveSoftware\\Brave-Browser\\Application\\brave.exe"
			};
			for (String p : paths) {
				if (p != null && new File(p).isFile()) return p;
			}
		} else if (os.contains("mac")) {
			String[] paths = {
				"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
				"/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
				"/Applications/Brave Browser.app/Contents/MacOS/Brave Browser"
			};
			for (String p : paths) {
				if (new File(p).isFile()) return p;
			}
		} else {
			String[] paths = {"/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge"};
			for (String p : paths) {
				if (new File(p).isFile()) return p;
			}
		}
		return null;
	}
}

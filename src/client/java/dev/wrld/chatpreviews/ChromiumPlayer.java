package dev.wrld.chatpreviews;

import java.awt.Desktop;
import java.io.File;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ChromiumPlayer {
	private static final Pattern YT_ID = Pattern.compile(
		"(?i)(?:youtu\\.be/|youtube\\.com/(?:watch\\?.*v=|shorts/|embed/|live/))([A-Za-z0-9_-]{11})");
	private static final Pattern SPOTIFY_PATH = Pattern.compile(
		"(?i)open\\.spotify\\.com/(?:intl-[a-z]+/)?(track|album|playlist|episode)/([A-Za-z0-9]+)");
	private static final Pattern TWITCH_CHAN = Pattern.compile(
		"(?i)twitch\\.tv/([A-Za-z0-9_]+)");

	private static volatile Process activeProcess;
	private static volatile String activeUrl = "";

	static {
		Runtime.getRuntime().addShutdownHook(new Thread(ChromiumPlayer::stop, "chatpreviews-chromium-cleanup"));
	}

	private ChromiumPlayer() {}

	public static boolean isPlaying(String url) {
		Process p = activeProcess;
		return p != null && p.isAlive() && url != null && url.equals(activeUrl);
	}

	public static void stop() {
		Process p = activeProcess;
		activeProcess = null;
		activeUrl = "";
		if (p != null && p.isAlive()) {
			try {
				p.descendants().forEach(ProcessHandle::destroyForcibly);
				p.destroyForcibly();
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
		String embed = toEmbedUrl(platform, url);
		boolean audio = platform != null && platform.isAudio;
		int w = audio ? 420 : 880;
		int h = audio ? 220 : 520;
		String browser = findChromium();
		if (browser != null) {
			try {
				// Isolated temp profile so each player window can be cleanly closed on Stop/Pause
				String profile = System.getProperty("java.io.tmpdir") + File.separator + "chatpreviews-player";
				Process p = new ProcessBuilder(
					browser,
					"--app=" + embed,
					"--window-size=" + w + "," + h,
					"--user-data-dir=" + profile,
					"--no-first-run",
					"--no-default-browser-check",
					"--autoplay-policy=no-user-gesture-required"
				).start();
				activeProcess = p;
				activeUrl = url;
				return;
			} catch (Throwable ignored) {}
		}
		openFallbackBrowser(url);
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

	private static void openFallbackBrowser(String url) {
		try {
			if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
				Desktop.getDesktop().browse(URI.create(url));
			} else if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
				new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start();
			}
		} catch (Throwable ignored) {}
	}
}

package dev.wrld.chatpreviews;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ChatPreviews {
	public enum Platform {
		YOUTUBE("YouTube", 0xFFFF3333, true, false),
		YT_MUSIC("YT Music", 0xFFFF2E55, false, true),
		TWITCH("Twitch", 0xFF9146FF, true, false),
		KICK("Kick", 0xFF53FC18, true, false),
		MEDAL("Medal", 0xFFFFB800, true, false),
		IMGUR("Imgur", 0xFF1BB76E, false, false),
		GIPHY("Giphy", 0xFF00CCFF, false, false),
		TENOR("Tenor", 0xFF4285F4, false, false),
		SPOTIFY("Spotify", 0xFF1DB954, false, true),
		SOUNDCLOUD("SoundCloud", 0xFFFF5500, false, true),
		IMAGE("Image", 0xFF8B5CF6, false, false);

		public final String label;
		public final int accent;
		public final boolean isVideo;
		public final boolean isAudio;

		Platform(String label, int accent, boolean isVideo, boolean isAudio) {
			this.label = label;
			this.accent = accent;
			this.isVideo = isVideo;
			this.isAudio = isAudio;
		}
	}

	public static final class PreviewState {
		public final Platform platform;
		public final String url;
		public volatile boolean loading = true;
		public volatile boolean failed;
		public volatile String title = "";
		public volatile String author = "";
		public volatile GifDecoder.DecodedMedia media;

		PreviewState(Platform platform, String url) {
			this.platform = platform;
			this.url = url;
		}
	}

	private static final Pattern URL_PATTERN = Pattern.compile(
		"(?i)\\b((?:https?://|www\\.)[\\w\\-]+(?:\\.[\\w\\-]+)+(?::\\d+)?(?:/[^\\s<>\"'\\)\\]]*)?)");
	private static final Pattern YT_ID = Pattern.compile(
		"(?i)(?:youtu\\.be/|youtube\\.com/(?:watch\\?.*v=|shorts/|embed/|live/))([A-Za-z0-9_-]{11})");
	private static final Pattern GIPHY_ID = Pattern.compile(
		"(?i)(?:giphy\\.com/(?:gifs|media|embed)/(?:[A-Za-z0-9-]+-)?|i\\.giphy\\.com/media/)([A-Za-z0-9]+)");

	private static final ExecutorService POOL = Executors.newFixedThreadPool(8, r -> {
		Thread t = new Thread(r, "wrld-chat-previews");
		t.setDaemon(true);
		return t;
	});
	private static final HttpClient HTTP = HttpClient.newBuilder()
		.followRedirects(HttpClient.Redirect.NORMAL)
		.connectTimeout(Duration.ofSeconds(3))
		.build();
	private static final Map<String, PreviewState> STATES = java.util.Collections.synchronizedMap(
		new java.util.LinkedHashMap<>(48, 0.75f, true) {
			@Override
			protected boolean removeEldestEntry(Map.Entry<String, PreviewState> eldest) {
				return size() > 48;
			}
		});

	private ChatPreviews() {}

	public static Platform match(URI uri) {
		if (uri == null || !ChatPreviewsConfig.get().enabled) return null;
		String scheme = uri.getScheme();
		if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return null;
		String host = uri.getHost();
		if (host == null || host.isBlank()) return null;
		host = host.toLowerCase(Locale.ROOT);
		String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);

		if (host.equals("music.youtube.com")) {
			return ChatPreviewsConfig.get().music ? Platform.YT_MUSIC : null;
		}
		if (host.equals("youtube.com") || host.equals("www.youtube.com") || host.equals("m.youtube.com") || host.equals("youtu.be")) {
			return ChatPreviewsConfig.get().youtube ? Platform.YOUTUBE : null;
		}
		if (host.equals("twitch.tv") || host.equals("www.twitch.tv") || host.equals("clips.twitch.tv") || host.equals("m.twitch.tv")) {
			return ChatPreviewsConfig.get().twitch ? Platform.TWITCH : null;
		}
		if (host.equals("kick.com") || host.equals("www.kick.com")) {
			return ChatPreviewsConfig.get().kick ? Platform.KICK : null;
		}
		if (host.equals("medal.tv") || host.equals("www.medal.tv")) {
			return ChatPreviewsConfig.get().medal ? Platform.MEDAL : null;
		}
		if (host.equals("open.spotify.com")) {
			return ChatPreviewsConfig.get().music ? Platform.SPOTIFY : null;
		}
		if (host.equals("soundcloud.com") || host.equals("www.soundcloud.com") || host.equals("on.soundcloud.com")) {
			return ChatPreviewsConfig.get().music ? Platform.SOUNDCLOUD : null;
		}
		if (host.equals("giphy.com") || host.equals("www.giphy.com") || host.equals("i.giphy.com")
				|| host.equals("media.giphy.com") || host.matches("media\\d+\\.giphy\\.com")) {
			return ChatPreviewsConfig.get().giphyTenor ? Platform.GIPHY : null;
		}
		if (host.equals("tenor.com") || host.equals("www.tenor.com") || host.equals("media.tenor.com") || host.equals("c.tenor.com")) {
			return ChatPreviewsConfig.get().giphyTenor ? Platform.TENOR : null;
		}
		if (host.equals("imgur.com") || host.equals("www.imgur.com") || host.equals("i.imgur.com") || host.equals("m.imgur.com")) {
			return ChatPreviewsConfig.get().images ? Platform.IMGUR : null;
		}
		boolean trustedImageHost = host.equals("cdn.discordapp.com") || host.equals("media.discordapp.net")
			|| host.equals("i.ytimg.com") || host.equals("i.scdn.co")
			|| host.equals("i.redd.it") || host.equals("preview.redd.it")
			|| host.equals("i.gyazo.com") || host.equals("i.postimg.cc")
			|| host.equals("files.catbox.moe") || host.equals("pbs.twimg.com");
		boolean imageExt = path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".gif") || path.endsWith(".webp");
		if ((trustedImageHost && imageExt) || imageExt) {
			return ChatPreviewsConfig.get().images ? Platform.IMAGE : null;
		}
		return null;
	}

	public static Component linkify(Component msg) {
		if (!ChatPreviewsConfig.get().enabled || !ChatPreviewsConfig.get().clickableLinks || msg == null) {
			return msg;
		}
		String plain = msg.getString();
		if (!plain.contains("http://") && !plain.contains("https://") && !plain.contains("www.")) {
			return msg;
		}
		MutableComponent out = Component.empty();
		boolean[] changed = {false};
		msg.visit((style, text) -> {
			if (style.getClickEvent() != null) {
				out.append(Component.literal(text).withStyle(style));
				return Optional.empty();
			}
			Matcher m = URL_PATTERN.matcher(text);
			int last = 0;
			while (m.find()) {
				String raw = m.group(1);
				while (raw.length() > 4 && (raw.endsWith(".") || raw.endsWith(",") || raw.endsWith("!") || raw.endsWith("?"))) {
					raw = raw.substring(0, raw.length() - 1);
				}
				String fullUrl = raw.toLowerCase(Locale.ROOT).startsWith("http") ? raw : "https://" + raw;
				URI uri;
				try {
					uri = URI.create(fullUrl);
				} catch (Exception e) {
					continue;
				}
				if (m.start() > last) {
					out.append(Component.literal(text.substring(last, m.start())).withStyle(style));
				}
				Platform p = match(uri);
				String hover = p != null
					? p.label + " · " + "Click to preview"
					: "Click to open";
				Style linkStyle = style
					.withUnderlined(true)
					.withColor(style.getColor() != null ? style.getColor() : net.minecraft.network.chat.TextColor.fromLegacyFormat(ChatFormatting.AQUA))
					.withClickEvent(new ClickEvent.OpenUrl(uri))
					.withHoverEvent(new HoverEvent.ShowText(Component.literal(hover)));
				out.append(Component.literal(raw).withStyle(linkStyle));
				last = m.start() + raw.length();
				changed[0] = true;
			}
			if (last < text.length()) {
				out.append(Component.literal(text.substring(last)).withStyle(style));
			}
			return Optional.empty();
		}, Style.EMPTY);
		return changed[0] ? out : msg;
	}

	public static PreviewState load(URI uri) {
		Platform platform = match(uri);
		if (platform == null) return null;
		String key = uri.toString();
		PreviewState existing = STATES.get(key);
		if (existing != null && !existing.failed) {
			if (existing.media != null && !existing.media.ready() && !existing.loading) {
				STATES.remove(key);
			} else {
				return existing;
			}
		}
		PreviewState st = new PreviewState(platform, key);
		STATES.put(key, st);
		POOL.execute(() -> fetchAsync(uri, st));
		return st;
	}

	private static void fetchAsync(URI uri, PreviewState st) {
		try {
			String url = uri.toString();
			String thumbUrl = null;
			switch (st.platform) {
				case YOUTUBE, YT_MUSIC -> {
					String oeUrl = url.replaceFirst("(?i)://music\\.youtube\\.com/", "://www.youtube.com/");
					JsonObject oe = fetchJson("https://www.youtube.com/oembed?format=json&url=" + enc(oeUrl));
					if (oe != null) {
						st.title = str(oe, "title");
						st.author = str(oe, "author_name");
						thumbUrl = str(oe, "thumbnail_url");
					}
					if (thumbUrl == null || thumbUrl.isEmpty()) {
						Matcher m = YT_ID.matcher(url);
						if (m.find()) {
							thumbUrl = "https://i.ytimg.com/vi/" + m.group(1) + "/hqdefault.jpg";
						}
					}
				}
				case TWITCH -> {
					JsonObject oe = fetchJson("https://noembed.com/embed?url=" + enc(url));
					if (oe != null) {
						st.title = str(oe, "title");
						st.author = str(oe, "author_name");
						thumbUrl = str(oe, "thumbnail_url");
					}
				}
				case KICK -> {
					String p = uri.getPath() == null ? "" : uri.getPath().replaceAll("^/+|/+$", "");
					String slug = p.contains("/") ? p.substring(0, p.indexOf('/')) : p;
					if (!slug.isEmpty()) {
						JsonObject ch = fetchJson("https://kick.com/api/v2/channels/" + enc(slug));
						if (ch != null) {
							st.author = slug;
							if (ch.has("livestream") && ch.get("livestream").isJsonObject()) {
								JsonObject ls = ch.getAsJsonObject("livestream");
								st.title = str(ls, "session_title");
								if (ls.has("thumbnail") && ls.get("thumbnail").isJsonObject()) {
									thumbUrl = str(ls.getAsJsonObject("thumbnail"), "url");
								}
							}
							if ((thumbUrl == null || thumbUrl.isEmpty()) && ch.has("user") && ch.get("user").isJsonObject()) {
								thumbUrl = str(ch.getAsJsonObject("user"), "profile_pic");
							}
						}
					}
				}
				case MEDAL -> {
					JsonObject oe = fetchJson("https://medal.tv/oembed?url=" + enc(url));
					if (oe != null) {
						st.title = str(oe, "title");
						st.author = str(oe, "author_name");
						thumbUrl = str(oe, "thumbnail_url");
					}
				}
				case SPOTIFY -> {
					JsonObject oe = fetchJson("https://open.spotify.com/oembed?url=" + enc(url));
					if (oe != null) {
						st.title = str(oe, "title");
						st.author = str(oe, "provider_name");
						thumbUrl = str(oe, "thumbnail_url");
					}
				}
				case SOUNDCLOUD -> {
					JsonObject oe = fetchJson("https://soundcloud.com/oembed?format=json&url=" + enc(url));
					if (oe != null) {
						st.title = str(oe, "title");
						st.author = str(oe, "author_name");
						thumbUrl = str(oe, "thumbnail_url");
					}
				}
				case GIPHY -> {
					if (url.toLowerCase(Locale.ROOT).endsWith(".gif")) {
						thumbUrl = url;
					} else {
						Matcher m = GIPHY_ID.matcher(url);
						if (m.find()) {
							thumbUrl = "https://i.giphy.com/media/" + m.group(1) + "/giphy.gif";
						} else {
							JsonObject oe = fetchJson("https://giphy.com/services/oembed?url=" + enc(url));
							if (oe != null) {
								st.title = str(oe, "title");
								thumbUrl = str(oe, "url");
							}
						}
					}
				}
				case TENOR -> {
					if (url.toLowerCase(Locale.ROOT).endsWith(".gif")) {
						thumbUrl = url;
					} else {
						JsonObject oe = fetchJson("https://tenor.com/oembed?url=" + enc(url));
						if (oe != null) {
							st.title = str(oe, "title");
							thumbUrl = str(oe, "url");
						}
					}
				}
				case IMGUR -> {
					String lower = url.toLowerCase(Locale.ROOT);
					if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".gif") || lower.endsWith(".webp")) {
						thumbUrl = url;
					} else {
						JsonObject oe = fetchJson("https://api.imgur.com/oembed.json?url=" + enc(url));
						if (oe != null) {
							st.title = str(oe, "title");
							thumbUrl = str(oe, "thumbnail_url");
						}
						if (thumbUrl == null || thumbUrl.isEmpty()) {
							String html = fetchHtml(url);
							if (html != null) {
								Matcher og = Pattern.compile("(?i)property=[\"']og:image[\"'][^>]*content=[\"']([^\"']+)[\"']|content=[\"']([^\"']+)[\"'][^>]*property=[\"']og:image[\"']").matcher(html);
								if (og.find()) {
									thumbUrl = og.group(1) != null ? og.group(1) : og.group(2);
								}
								Matcher ot = Pattern.compile("(?i)property=[\"']og:title[\"'][^>]*content=[\"']([^\"']+)[\"']").matcher(html);
								if (st.title.isEmpty() && ot.find()) {
									st.title = ot.group(1);
								}
							}
						}
						if (thumbUrl == null || thumbUrl.isEmpty()) {
							Matcher idm = Pattern.compile("(?i)imgur\\.com/(?:a/|gallery/)?([A-Za-z0-9]{5,12})").matcher(url);
							if (idm.find()) {
								thumbUrl = "https://i.imgur.com/" + idm.group(1) + ".jpg";
							}
						}
					}
				}
				case IMAGE -> thumbUrl = url;
			}

			if (thumbUrl != null && !thumbUrl.isEmpty()) {
				GifDecoder.DecodedMedia cached = GifDecoder.getCached(thumbUrl);
				if (cached != null) {
					st.media = cached;
				} else {
					byte[] bytes = fetchBytes(thumbUrl, 6 * 1024 * 1024);
					if (bytes != null) {
						GifDecoder.DecodedMedia dm = GifDecoder.decode(bytes, 480, 270);
						if (dm != null) {
							GifDecoder.putCached(thumbUrl, dm);
							st.media = dm;
						}
					}
				}
			}
			st.failed = st.media == null && st.title.isEmpty();
		} catch (Throwable ignored) {
			st.failed = true;
		} finally {
			st.loading = false;
		}
	}

	static byte[] fetchBytes(String url, int maxBytes) {
		try {
			HttpRequest req = HttpRequest.newBuilder(URI.create(url))
				.timeout(Duration.ofSeconds(5))
				.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36")
				.GET().build();
			HttpResponse<byte[]> res = HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
			if (res.statusCode() >= 200 && res.statusCode() < 300 && res.body() != null && res.body().length <= maxBytes) {
				return res.body();
			}
		} catch (Throwable ignored) {}
		return null;
	}

	static String fetchHtml(String url) {
		try {
			HttpRequest req = HttpRequest.newBuilder(URI.create(url))
				.timeout(Duration.ofSeconds(4))
				.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36")
				.GET().build();
			HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (res.statusCode() >= 200 && res.statusCode() < 300) return res.body();
		} catch (Throwable ignored) {}
		return null;
	}

	static JsonObject fetchJson(String url) {
		try {
			HttpRequest req = HttpRequest.newBuilder(URI.create(url))
				.timeout(Duration.ofSeconds(5))
				.header("User-Agent", "ChatPreviews/1.0")
				.header("Accept", "application/json")
				.GET().build();
			HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (res.statusCode() >= 200 && res.statusCode() < 300 && res.body() != null) {
				JsonElement el = JsonParser.parseString(res.body());
				if (el.isJsonObject()) return el.getAsJsonObject();
			}
		} catch (Throwable ignored) {}
		return null;
	}

	private static String str(JsonObject obj, String key) {
		if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
		try { return obj.get(key).getAsString(); } catch (Exception e) { return ""; }
	}

	private static String enc(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8);
	}
}

package dev.wrld.chatpreviews;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

public final class ChatPreviewsConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("chatpreviews.json");

	public boolean enabled = true;
	public boolean clickableLinks = true;
	public boolean showInputAttachments = true;
	public boolean directOpenLinks = false;
	public int previewSize = 1; // 0 = Small, 1 = Medium, 2 = Large
	public boolean youtube = true;
	public boolean twitch = true;
	public boolean kick = true;
	public boolean medal = true;
	public boolean images = true;
	public boolean giphyTenor = true;
	public boolean music = true;

	private static ChatPreviewsConfig instance = new ChatPreviewsConfig();

	public static ChatPreviewsConfig get() {
		return instance;
	}

	public static void load() {
		try {
			if (Files.exists(FILE)) {
				ChatPreviewsConfig loaded = GSON.fromJson(Files.readString(FILE), ChatPreviewsConfig.class);
				if (loaded != null) instance = loaded;
			}
		} catch (Throwable ignored) {}
	}

	public static void save() {
		try {
			Files.writeString(FILE, GSON.toJson(instance));
		} catch (Throwable ignored) {}
	}
}

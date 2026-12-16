package dev.wrld.chatpreviews;

import net.fabricmc.api.ClientModInitializer;

public final class ChatPreviewsMod implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		ChatPreviewsConfig.load();
	}
}

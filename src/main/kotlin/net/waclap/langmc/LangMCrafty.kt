// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.server.MinecraftServer
import org.slf4j.Logger
import org.slf4j.LoggerFactory

object LangMCrafty : ModInitializer {
	val logger: Logger = LoggerFactory.getLogger("langmc")

	/** mod の中の、すべての言語の文言。 */
	val languages: Languages =
		readLanguages(FabricLoader.getInstance().getModContainer("langmc").orElseThrow().findPath("assets/langmc/lang").orElseThrow())

	override fun onInitialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(::load)
	}

	private fun load(server: MinecraftServer) {
		val loaded = loadScripts(server)
		for (error in loaded.errors) logger.error(languages.translate(error))
		loaded.runLoad(server.createCommandSourceStack())
	}
}

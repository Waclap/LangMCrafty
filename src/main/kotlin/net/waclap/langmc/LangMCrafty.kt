// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.event.Event
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.resources.Identifier
import net.minecraft.server.MinecraftServer
import org.slf4j.Logger
import org.slf4j.LoggerFactory

object LangMCrafty : ModInitializer {
	val logger: Logger = LoggerFactory.getLogger("langmc")

	/** mod の中の、すべての言語の文言。 */
	val languages: Languages =
		readLanguages(FabricLoader.getInstance().getModContainer("langmc").orElseThrow().findPath("assets/langmc/lang").orElseThrow())

	/** 今の内容。サーバーが動いていなければ null。 */
	private var scripts: LoadedScripts? = null

	override fun onInitialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(::load)
		ServerLifecycleEvents.SERVER_STOPPED.register { scripts = null }

		// MCraftyVM は、同じイベントの既定のフェーズで、命令数を数え直すためのティックの番号を進める。必ずその後に実行する。
		val tickPhase = Identifier.fromNamespaceAndPath("langmc", "tick")
		ServerTickEvents.START_SERVER_TICK.addPhaseOrdering(Event.DEFAULT_PHASE, tickPhase)
		ServerTickEvents.START_SERVER_TICK.register(tickPhase, ::tick)
	}

	private fun load(server: MinecraftServer) {
		val loaded = loadScripts(server)
		scripts = loaded
		for (error in loaded.errors) logger.error(languages.translate(error))
		loaded.runLoad(server.createCommandSourceStack())
	}

	private fun tick(server: MinecraftServer) {
		scripts?.runTick(server.createCommandSourceStack())
	}
}

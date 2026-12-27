// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback
import net.fabricmc.fabric.api.event.Event
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.resources.Identifier
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import org.slf4j.Logger
import org.slf4j.LoggerFactory

object LangMCrafty : ModInitializer {
	val logger: Logger = LoggerFactory.getLogger("langmc")

	/** mod の中の、すべての言語の文言。 */
	val languages: Languages =
		readLanguages(FabricLoader.getInstance().getModContainer("langmc").orElseThrow().findPath("assets/langmc/lang").orElseThrow())

	/** 今の内容。サーバーが動いていなければ null。 */
	private var scripts: LoadedScripts? = null

	/** スクリプトの実行中に `/reload` が終わり、次のティックの最初に読み込むなら true。 */
	private var isReloadPending = false

	private val command = LmcCommand(languages, ::languageOf) { scripts }

	override fun onInitialize() {
		registerStringArgument()
		CommandRegistrationCallback.EVENT.register { dispatcher, _, _ -> command.register(dispatcher) }

		ServerLifecycleEvents.SERVER_STARTED.register(::load)
		// データパックの再読み込みに失敗したときも、スクリプトは読み込み直す。
		ServerLifecycleEvents.END_DATA_PACK_RELOAD.register { server, _, _ ->
			if (scripts?.isExecuting == true) isReloadPending = true else load(server)
		}
		ServerLifecycleEvents.SERVER_STOPPED.register {
			scripts = null
			isReloadPending = false
		}
		ServerPlayConnectionEvents.JOIN.register { listener, _, _ -> sendLoadErrors(listOf(listener.player)) }

		// MCraftyVM は、同じイベントの既定のフェーズで、命令数を数え直すためのティックの番号を進める。必ずその後に実行する。
		val tickPhase = Identifier.fromNamespaceAndPath("langmc", "tick")
		ServerTickEvents.START_SERVER_TICK.addPhaseOrdering(Event.DEFAULT_PHASE, tickPhase)
		ServerTickEvents.START_SERVER_TICK.register(tickPhase, ::tick)
	}

	private fun load(server: MinecraftServer) {
		isReloadPending = false
		val loaded = loadScripts(server, command)
		scripts = loaded
		for (error in loaded.errors) logger.error(languages.translate(error))
		sendLoadErrors(server.playerList.players)
		loaded.runLoad(server.createCommandSourceStack())
	}

	/** 直前の読み込みで見つかった間違いを、[players] のうち権限レベル 2 以上のプレイヤーのチャットに表示する。 */
	private fun sendLoadErrors(players: List<ServerPlayer>) {
		for (error in scripts?.errors.orEmpty()) sendErrorToOperators(players) { languages.translate(error, it) }
	}

	private fun tick(server: MinecraftServer) {
		if (isReloadPending) load(server)
		scripts?.runTick(server.createCommandSourceStack())
	}
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.context.ContextChain
import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.brigadier.tree.LiteralCommandNode
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.execution.CustomModifierExecutor
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.minecraft.world.level.storage.LevelResource
import net.waclap.langmc.compiler.CompileError
import net.waclap.langmc.compiler.Compiler
import net.waclap.langmc.compiler.CompilerHost
import net.waclap.langmc.compiler.ParsedScript
import net.waclap.langmc.compiler.SourceFile
import net.waclap.langmc.compiler.SourceProject
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.minecraft.currentSource

/**
 * 1 ティックに実行できる命令数の上限。
 *
 * 計算だけの処理なら数ミリ秒、コマンドを繰り返す処理でも、軽いものならおよそ 1 ティック（50 ms）に収まる。
 */
internal const val MAX_INSTRUCTIONS = 262_144

/**
 * すべてのプロジェクトを読み込み、`/lmc` の構文を [command] で差し替えて、参加中のプレイヤーに送る。`load` の項目は実行しない。
 *
 * サーバースレッドから、スクリプトの実行中でないときに呼ぶ。間違いは、例外にせずに [LoadedScripts.errors] に入れる。
 */
fun loadScripts(server: MinecraftServer, command: LmcCommand): LoadedScripts {
	val vm = Mcvm.create(maxInstruction = MAX_INSTRUCTIONS)
	val projects = findProjects(FabricLoader.getInstance().gameDir, server.getWorldPath(LevelResource.ROOT))
	val repeatFilter = RepeatFilter { System.nanoTime() / 1_000_000 }
	val loaded = compileProjects(
		projects,
		vm,
		createHost(server, vm, repeatFilter),
		repeatFilter,
		registerScripts = { command.register(server.commands.dispatcher, it) },
		log = { LangMCrafty.logger.error(LangMCrafty.languages.translate(it)) },
		notifyOperators = { message ->
			sendErrorToOperators(server.playerList.players) { LangMCrafty.languages.translate(message, it) }
		},
	)
	for (player in server.playerList.players) server.commands.sendCommands(player)
	return loaded
}

private fun createHost(server: MinecraftServer, vm: Mcvm, repeatFilter: RepeatFilter): CompilerHost {
	val dispatcher = server.commands.dispatcher
	val source = server.createCommandSourceStack().withPermission(LevelBasedPermissionSet.GAMEMASTER)
	return CompilerHost(
		commandExists = { dispatcher.root.getChild(it) != null },
		findCommandError = { findCommandError(dispatcher, source, it) },
		findModifierError = { findModifierError(dispatcher, source, it) },
		print = { text ->
			val player = vm.currentSource?.player
			if (player != null) player.sendSystemMessage(Component.literal(text)) else LangMCrafty.logger.info(text)
		},
		warn = { path, line, message ->
			if (repeatFilter.shouldShow(Triple(path, line, message))) LangMCrafty.logger.warn("$path:$line: $message")
		},
	)
}

/** [command] を [source] の権限で調べ、間違いの内容を返す。正しければ null。 */
internal fun findCommandError(
	dispatcher: CommandDispatcher<CommandSourceStack>,
	source: CommandSourceStack,
	command: String,
): String? = findSyntaxError(dispatcher, source, command) { context ->
	// `time query` のように、途中で終わっているコマンドと、空のコマンドは、実行する処理を持たない。
	ContextChain.tryFlatten(context).isPresent
}

/**
 * `execute` に続けて書く [modifiers] を [source] の権限で調べ、間違いの内容を返す。正しければ null。修飾は適用しない。
 *
 * MCraftyVM が修飾を拒否する条件と同じにする。
 */
internal fun findModifierError(
	dispatcher: CommandDispatcher<CommandSourceStack>,
	source: CommandSourceStack,
	modifiers: String,
): String? = findSyntaxError(dispatcher, source, "execute $modifiers") { context ->
	generateSequence(context) { it.child }.all { stage ->
		// `run` と、途中で終わった修飾は、修飾の処理を持たない。`if function` と `unless function` は、独自の仕組みで動く。
		val modifier = stage.redirectModifier
		val isStore = stage.nodes.any { (it.node as? LiteralCommandNode<*>)?.literal == "store" }
		modifier != null && modifier !is CustomModifierExecutor<*> && !isStore
	}
}

/** [input] を [source] の権限で解析し、間違いの内容を返す。解析できても、[isComplete] が false なら間違いとする。 */
private fun findSyntaxError(
	dispatcher: CommandDispatcher<CommandSourceStack>,
	source: CommandSourceStack,
	input: String,
	isComplete: (CommandContext<CommandSourceStack>) -> Boolean,
): String? {
	val parsed = dispatcher.parse(input, source)
	return try {
		Commands.validateParseResults(parsed)
		if (!isComplete(parsed.context.build(input))) {
			throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().createWithContext(parsed.reader)
		}
		null
	} catch (exception: CommandSyntaxException) {
		exception.message
	}
}

/** `permissions` に指定の無いスクリプトを、`/lmc` で実行するのに必要な権限レベル。 */
private const val DEFAULT_PERMISSION_LEVEL = 2

/** 構文解析を終えたプロジェクト。[errors] は、コンパイルの前に見つかった間違い。 */
private class ParsedProject(val settings: Settings, val source: SourceProject, val errors: List<LoadError>) {
	fun load(script: ParsedScript): LoadedScript {
		val name = script.source.className
		return LoadedScript(name, script.parameters, settings.permissions[name] ?: DEFAULT_PERMISSION_LEVEL)
	}
}

/**
 * [projects] を、確定前の [vm] にコンパイルして確定する。エラーのあるプロジェクトのスクリプトは、結果に入れない。
 *
 * [repeatFilter]、[log]、[notifyOperators] は、[LoadedScripts] に渡す。
 *
 * [registerScripts] は、`/lmc` の構文を、渡されたスクリプトのものに差し替える。2 回呼ぶ。
 * - コマンド行の検査の前: 構文エラーの無いすべてのスクリプト。`lmc` を呼び出すコマンド行の検査の結果が、読み込む順番によって変わらないようにする。
 * - 検査の後: 実行できるスクリプト。
 */
internal fun compileProjects(
	projects: List<Project>,
	vm: Mcvm,
	host: CompilerHost,
	repeatFilter: RepeatFilter,
	registerScripts: (Collection<LoadedScript>) -> Unit,
	log: (Message) -> Unit,
	notifyOperators: (Message) -> Unit,
): LoadedScripts {
	val compiler = Compiler(vm, host)
	val duplicates = findDuplicates(projects).associateBy { it.path }
	// どのファイルの `args` も分かっている状態でコマンド行を検査するため、すべての構文解析を先に終える。
	val parsedProjects = projects.map { parseProject(it, duplicates, vm, compiler) }
	registerScripts(parsedProjects.flatMap { project -> project.source.scripts.filterNot { it.hasErrors }.map(project::load) })
	val result = compiler.compile(parsedProjects.map { it.source })
	vm.confirm()

	val errors = parsedProjects.associateWith { project ->
		project.errors + result.errors[project.source].orEmpty().map(::toLoadError)
	}
	// エラーのあるプロジェクトでは、どのスクリプトも実行しない。
	val running = parsedProjects.filter { errors[it].isNullOrEmpty() }
	val scripts = running.flatMap { project -> project.source.scripts.map(project::load) }.associateBy { it.name }
	registerScripts(scripts.values)
	return LoadedScripts(
		vm,
		compiler,
		repeatFilter,
		log,
		notifyOperators,
		scripts,
		running.flatMap { it.settings.load }.map(scripts::getValue),
		running.flatMap { it.settings.tick }.map(scripts::getValue),
		result.libraryErrors.map(::toLoadError) + errors.values.flatten(),
	)
}

private fun toLoadError(error: CompileError) = LoadError(error.path, error.line, error.kind.translationKey, error.args)

private fun parseProject(
	project: Project,
	duplicates: Map<String, LoadError>,
	vm: Mcvm,
	compiler: Compiler,
): ParsedProject {
	val errors = project.errors.toMutableList()
	val settingsPath = "${project.path}/settings.json"
	val settings = project.settingsText?.let { text ->
		readSettings(text, project.scripts.map { it.name }.toSet()) { key, args ->
			errors += LoadError(settingsPath, null, key, args)
		}
	} ?: Settings()

	val scripts = project.scripts.mapNotNull { script ->
		val nameError = duplicates[script.path]
			?: LoadError(script.path, null, "langmc.file.reserved_script", listOf(script.name))
				.takeIf { vm.findClass(script.name) != null }
		if (nameError != null) errors += nameError
		if (nameError != null || script.text == null) return@mapNotNull null
		compiler.parse(SourceFile(script.name, script.path, script.text, settings.externalCommands))
	}

	val needArgs = scripts.filter { script -> script.parameters.any { !it.hasDefault } }.map { it.source.className }.toSet()
	for ((item, names) in listOf("load" to settings.load, "tick" to settings.tick)) {
		names.distinct().filter { it in needArgs }.mapTo(errors) {
			LoadError(settingsPath, null, "langmc.settings.required_args", listOf(item, it))
		}
	}
	val unknownScripts = project.scripts.map { it.name }.toSet() - scripts.map { it.source.className }.toSet()
	val source = SourceProject(project.path, project.isShared, scripts, unknownScripts, hasErrors = errors.isNotEmpty())
	return ParsedProject(settings, source, errors)
}

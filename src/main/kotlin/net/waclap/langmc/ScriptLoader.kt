// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import com.mojang.brigadier.context.ContextChain
import com.mojang.brigadier.exceptions.CommandSyntaxException
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.commands.Commands
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.minecraft.world.level.storage.LevelResource
import net.waclap.langmc.compiler.CompileResult
import net.waclap.langmc.compiler.Compiler
import net.waclap.langmc.compiler.CompilerHost
import net.waclap.langmc.compiler.ParsedScript
import net.waclap.langmc.compiler.SourceFile
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.minecraft.currentSource

/**
 * すべてのプロジェクトを読み込む。`load` の項目は実行しない。
 *
 * サーバースレッドから、スクリプトの実行中でないときに呼ぶ。間違いは、例外にせずに [LoadedScripts.errors] に入れる。
 */
fun loadScripts(server: MinecraftServer): LoadedScripts {
	val vm = Mcvm.create()
	val projects = findProjects(FabricLoader.getInstance().gameDir, server.getWorldPath(LevelResource.ROOT))
	val repeatFilter = RepeatFilter { System.nanoTime() / 1_000_000 }
	return compileProjects(projects, vm, createHost(server, vm, repeatFilter), repeatFilter) { message ->
		LangMCrafty.logger.error(LangMCrafty.languages.translate(message))
		sendErrorToOperators(server.playerList.players) { LangMCrafty.languages.translate(message, it) }
	}
}

private fun createHost(server: MinecraftServer, vm: Mcvm, repeatFilter: RepeatFilter): CompilerHost {
	val dispatcher = server.commands.dispatcher
	val source = server.createCommandSourceStack().withPermission(LevelBasedPermissionSet.GAMEMASTER)

	fun findCommandError(command: String): String? {
		val parsed = dispatcher.parse(command, source)
		return try {
			Commands.validateParseResults(parsed)
			// `time query` のように、途中で終わっているコマンドと、空のコマンド。
			if (ContextChain.tryFlatten(parsed.context.build(command)).isEmpty) {
				throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().createWithContext(parsed.reader)
			}
			null
		} catch (exception: CommandSyntaxException) {
			exception.message
		}
	}

	return CompilerHost(
		commandExists = { dispatcher.root.getChild(it) != null },
		findCommandError = ::findCommandError,
		print = { text ->
			val player = vm.currentSource?.player
			if (player != null) player.sendSystemMessage(Component.literal(text)) else LangMCrafty.logger.info(text)
		},
		warn = { path, line, message ->
			if (repeatFilter.shouldShow(Triple(path, line, message))) LangMCrafty.logger.warn("$path:$line: $message")
		},
	)
}

/** [errors] が空でなければ、プロジェクトのどのスクリプトも実行しない。 */
private class ParsedProject(val settings: Settings, val scripts: List<ParsedScript>, val errors: MutableList<LoadError>)

/**
 * [projects] を、確定前の [vm] にコンパイルして確定する。エラーのあるプロジェクトのスクリプトは、結果に入れない。
 *
 * [repeatFilter] と [report] は、[LoadedScripts] に渡す。
 */
internal fun compileProjects(
	projects: List<Project>,
	vm: Mcvm,
	host: CompilerHost,
	repeatFilter: RepeatFilter,
	report: (Message) -> Unit,
): LoadedScripts {
	val compiler = Compiler(vm, host)
	val duplicates = findDuplicates(projects).associateBy { it.path }
	// どのファイルの `args` も分かっている状態でコマンド行を検査するため、すべての構文解析を先に終える。
	val parsedProjects = projects.map { parseProject(it, duplicates, vm, compiler) }
	for (project in parsedProjects) {
		for (script in project.scripts) {
			val result = compiler.compile(script)
			if (result is CompileResult.Failure) {
				result.errors.mapTo(project.errors) { LoadError(it.path, it.line, it.kind.translationKey, it.args) }
			}
		}
	}
	vm.confirm()

	val running = parsedProjects.filter { it.errors.isEmpty() }
	return LoadedScripts(
		vm,
		compiler,
		repeatFilter,
		report,
		running.flatMap { it.settings.load },
		running.flatMap { it.settings.tick },
		parsedProjects.flatMap { it.errors },
	)
}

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
	return ParsedProject(settings, scripts, errors)
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.tree.LiteralCommandNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.waclap.langmc.compiler.CompilerHost
import net.waclap.mcvm.interpreter.Mcvm

class ScriptLoaderTest {
	private val checkedCommands = mutableListOf<String>()

	/** `say` だけがあるサーバーの代わり。 */
	private val host = CompilerHost(
		commandExists = { it == "say" },
		findCommandError = { command ->
			checkedCommands += command
			if (command.startsWith("say ")) null else "unknown command"
		},
		print = {},
		warn = { _, _, _ -> },
	)

	@Test
	fun `load と tick を、プロジェクトの順、配列の順につなげる`() {
		val loaded = load(
			project("b", "Main" to "say b", "Sub" to "say b", settings = """{"load": ["Sub", "Main"], "tick": ["Main"]}"""),
			project("a", "a.Main" to "package a\nsay a", settings = """{"load": ["a.Main"], "tick": ["a.Main"]}"""),
		)

		assertEquals(emptyList(), loaded.errors)
		assertEquals(listOf("Sub", "Main", "a.Main"), loaded.load.map { it.name })
		assertEquals(listOf("Main", "a.Main"), loaded.tick.map { it.name })
	}

	@Test
	fun `プロジェクトが無くても読み込める`() {
		assertEquals(emptyList(), load().errors)
	}

	@Test
	fun `エラーのあるプロジェクトだけを止め、すべてのエラーを集める`() {
		val loaded = load(
			project(
				"broken",
				"A" to "say ok\nunknown a",
				"B" to "val x: int = \"1\"\nunknown b",
				"C" to "say ok",
				settings = """{"load": ["C"], "tick": ["C"]}""",
			),
			project("good", "D" to "say ok", settings = """{"load": ["D"], "tick": ["D"]}"""),
			project("settings", "E" to "unknown e", "F" to "say ok", settings = """{"load": ["F", "None"]}"""),
		)

		assertEquals(
			listOf(
				"lmc/broken/A.lmc:2 langmc.error.invalid_command",
				"lmc/broken/B.lmc:1 langmc.error.type_mismatch",
				"lmc/broken/B.lmc:2 langmc.error.invalid_command",
				"lmc/settings/settings.json:null langmc.settings.unknown_script",
				"lmc/settings/E.lmc:1 langmc.error.invalid_command",
			),
			loaded.errors.map { "${it.path}:${it.line} ${it.key}" },
		)
		assertEquals(listOf("D"), loaded.load.map { it.name })
		assertEquals(listOf("D"), loaded.tick.map { it.name })
	}

	@Test
	fun `読み取れないファイルがあるプロジェクトを止め、残りのファイルも調べる`() {
		val unreadable = LoadError("lmc/a/A.lmc", null, "langmc.file.not_utf8")
		val project = Project(
			"a",
			"lmc/a",
			listOf(ScriptFile("A", "lmc/a/A.lmc", null), ScriptFile("B", "lmc/a/B.lmc", "unknown")),
			"""{"load": ["A", "B"]}""",
			listOf(unreadable),
		)

		val loaded = load(project)

		assertEquals(listOf("langmc.file.not_utf8", "langmc.error.invalid_command"), loaded.errors.map { it.key })
		assertEquals(emptyList(), loaded.load.map { it.name })
	}

	@Test
	fun `同じスクリプト名のファイルがあれば、どちらのプロジェクトも止める`() {
		val loaded = load(
			project("a", "Main" to "unknown", "Other" to "say ok", settings = """{"load": ["Other"]}"""),
			project("b", "Main" to "say ok", settings = """{"load": ["Main"]}"""),
			project("c", "Third" to "say ok", settings = """{"load": ["Third"]}"""),
		)

		assertEquals(
			listOf("lmc/a/Main.lmc", "lmc/b/Main.lmc").map { it to "langmc.file.duplicate_script" },
			loaded.errors.map { it.path to it.key },
		)
		assertEquals(listOf("Third"), loaded.load.map { it.name })
	}

	@Test
	fun `VM の組み込みのクラスと同じ名前のスクリプトを、エラーにする`() {
		val loaded = load(project("a", "mcvm.lang.Exception" to "package mcvm.lang\nsay ok"))

		assertEquals(
			listOf(LoadError("lmc/a/mcvm/lang/Exception.lmc", null, "langmc.file.reserved_script", listOf("mcvm.lang.Exception"))),
			loaded.errors,
		)
	}

	@Test
	fun `必須の引数があるスクリプトは、load と tick に書けない`() {
		val loaded = load(
			project(
				"a",
				"Required" to "args: (a: int, b: int = 1)\nsay ok",
				"Optional" to "args: (a: int = 1)\nsay ok",
				settings = """{"load": ["Optional", "Required"], "tick": ["Required"], "permissions": {"Required": 0}}""",
			),
		)

		assertEquals(
			listOf("load", "tick").map {
				LoadError("lmc/a/settings.json", null, "langmc.settings.required_args", listOf(it, "Required"))
			},
			loaded.errors,
		)
		assertEquals(emptyList(), loaded.load.map { it.name })
	}

	@Test
	fun `externalCommands は、書いたプロジェクトのすべてのファイルだけに使う`() {
		val loaded = load(
			project("a", "A" to "other run", "B" to "other §{1 + 1}", settings = """{"externalCommands": ["other"]}"""),
			project("b", "C" to "other run"),
		)

		assertEquals(listOf("lmc/b/C.lmc"), loaded.errors.map { it.path })
		assertEquals(listOf("other run"), checkedCommands)
	}

	@Test
	fun `互いに lmc で呼び出すファイルを、名前の順番によらずコンパイルする`() {
		for ((first, second) in listOf("A" to "B", "B" to "A")) {
			val (loaded, _) = loadWithCommands(
				project("a", first to "args: (a: int)\nlmc $second text", second to "args: (a: string)\nlmc $first 1"),
			)
			assertEquals(emptyList(), loaded.errors)
		}
	}

	@Test
	fun `lmc の引数の型の間違いを、名前の順番によらずエラーにする`() {
		for ((caller, called) in listOf("A" to "B", "B" to "A")) {
			val (loaded, _) = loadWithCommands(project("a", caller to "say ok\nlmc $called text", called to "args: (a: int)\nsay ok"))
			assertEquals(
				listOf("lmc/a/$caller.lmc:2 langmc.error.invalid_command"),
				loaded.errors.map { "${it.path}:${it.line} ${it.key}" },
			)
		}
	}

	@Test
	fun `検査でエラーになるファイルの呼び出しは検査し、構文エラーのファイルの呼び出しは受け付ける`() {
		val (loaded, _) = loadWithCommands(
			project("a", "Caller" to "lmc Wrong text\nlmc Broken text"),
			project("b", "Wrong" to "args: (a: int)\nval b: int = \"\"", "Broken" to "args: (a: int)\nif"),
		)

		assertEquals(listOf("lmc/a/Caller.lmc:1"), loaded.errors.filter { it.path.startsWith("lmc/a") }.map { "${it.path}:${it.line}" })
	}

	@Test
	fun `名前の間違ったファイルがあっても、存在しない名前の呼び出しを受け付ける`() {
		val (loaded, _) = loadWithCommands(project("a", "Caller" to "lmc None 1"), project("b", "script-name" to "say ok"))

		assertEquals(listOf("lmc/b/script-name.lmc"), loaded.errors.map { it.path })
	}

	@Test
	fun `検査の後は、実行できるスクリプトだけの構文にする`() {
		val (_, names) = loadWithCommands(
			project("a", "Good" to "say ok", "Other" to "say ok"),
			project("b", "Stopped" to "say ok", "Wrong" to "val b: int = \"\""),
		)

		assertEquals(listOf("Good", "Other"), names)
	}

	/** `say` と `lmc` があるコマンドツリーで検査し、読み込みの結果と、最後に登録されたスクリプトの名前を返す。 */
	private fun loadWithCommands(vararg projects: Project): Pair<LoadedScripts, List<String>> {
		startMinecraft()
		val dispatcher = CommandDispatcher<CommandSourceStack>()
		dispatcher.register(Commands.literal("say").then(Commands.argument("text", StringArgumentType.greedyString()).executes { 1 }))
		val source = createSource(permissions = LevelBasedPermissionSet.GAMEMASTER)
		val command = LmcCommand(Languages(emptyMap()), { "en_us" }) { null }
		val host = CompilerHost(
			commandExists = { dispatcher.root.getChild(it) != null },
			findCommandError = { findCommandError(dispatcher, source, it) },
			print = {},
			warn = { _, _, _ -> },
		)
		val register = { scripts: Collection<LoadedScript> -> command.register(dispatcher, scripts) }
		val loaded = compileProjects(projects.toList(), Mcvm.create(), host, RepeatFilter { 0 }, register, {}, {})
		return loaded to dispatcher.root.getChild("lmc").children.filterIsInstance<LiteralCommandNode<*>>().map { it.name }
	}

	/** 読み込み、エラーの文言がすべての言語にあることを確かめる。 */
	private fun load(vararg projects: Project): LoadedScripts {
		val vm = Mcvm.create()
		return compileProjects(projects.toList(), vm, host, RepeatFilter { 0 }, {}, {}, {}).also { loaded ->
			assertTrue(vm.isConfirmed)
			for (error in loaded.errors) assertTextsUse(error.key, error.args)
		}
	}

	private fun project(name: String, vararg scripts: Pair<String, String>, settings: String? = null) = Project(
		name,
		"lmc/$name",
		scripts.map { (script, text) -> ScriptFile(script, "lmc/$name/${script.replace('.', '/')}.lmc", text.replace('§', '$')) },
		settings,
		emptyList(),
	)
}

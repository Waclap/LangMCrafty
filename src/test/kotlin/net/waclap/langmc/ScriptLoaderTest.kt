// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.RedirectModifier
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.ContextChain
import com.mojang.brigadier.tree.LiteralCommandNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.execution.ChainModifiers
import net.minecraft.commands.execution.CustomModifierExecutor
import net.minecraft.commands.execution.ExecutionControl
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
		findModifierError = { null },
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
			isShared = true,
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
	fun `止めたプロジェクトのクラスを使うプロジェクトも止め、関係の無いプロジェクトを動かす`() {
		val loaded = load(
			project("settings", "A" to "say ok", settings = """{"load": ["None"]}"""),
			project("middle", "B" to "say ok\n§ A.main()", settings = """{"load": ["B"]}"""),
			project("user", "C" to "§ B.main()", settings = """{"tick": ["C"]}""", isShared = false),
			project("good", "D" to "§ E.main()", settings = """{"load": ["D"]}""", isShared = false),
			project("base", "E" to "say ok"),
		)

		val stopped = "langmc.error.project_stopped"
		assertEquals(
			listOf(
				LoadError("lmc/settings/settings.json", null, "langmc.settings.unknown_script", listOf("load", "None")),
				LoadError("lmc/middle/B.lmc", 2, stopped, listOf("A", "lmc/settings")),
				LoadError("lmc/user/C.lmc", 1, stopped, listOf("B", "lmc/settings")),
			),
			loaded.errors,
		)
		assertEquals(listOf("D"), loaded.load.map { it.name })
		assertEquals(emptyList(), loaded.tick.map { it.name })
	}

	@Test
	fun `重複したファイルと読み取れないファイルのクラスを使うプロジェクトも止める`() {
		val unreadable = Project(
			"u", "lmc/u", isShared = true, listOf(ScriptFile("U", "lmc/u/U.lmc", null)), null,
			listOf(LoadError("lmc/u/U.lmc", null, "langmc.file.not_utf8")),
		)
		val loaded = load(
			project("a", "Main" to "say ok"),
			project("b", "Main" to "say ok"),
			project("c", "C" to "§ Main.main(1)"),
			project("d", "D" to "§ U.main(1)"),
			unreadable,
		)

		assertEquals(
			listOf(listOf("Main", "lmc/a"), listOf("U", "lmc/u")),
			loaded.errors.filter { it.key == "langmc.error.project_stopped" }.map { it.args },
		)
		assertEquals(5, loaded.errors.size)
	}

	@Test
	fun `共通側からワールド側のクラスを使うと、共通側だけを止める`() {
		val loaded = load(
			project("shared", "A" to "§ B.main()", settings = """{"load": ["A"]}"""),
			project("world", "B" to "say ok", settings = """{"load": ["B"]}""", isShared = false),
		)

		assertEquals(listOf(LoadError("lmc/shared/A.lmc", 1, "langmc.error.shared_uses_world", listOf("B"))), loaded.errors)
		assertEquals(listOf("B"), loaded.load.map { it.name })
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
	fun `標準クラスと同じ名前のスクリプトをエラーにし、ほかのプロジェクトは標準クラスを使える`() {
		val loaded = load(
			project("a", "lmc.lang.Exception" to "package lmc.lang\nsay ok", "lmc.lang.Object" to "package lmc.lang\nsay ok"),
			project("b", "B" to "val x: Object = new Object()\nval e: Exception = new Exception()", settings = """{"load": ["B"]}"""),
		)

		assertEquals(
			listOf("Exception", "Object").map {
				LoadError("lmc/a/lmc/lang/$it.lmc", null, "langmc.file.reserved_script", listOf("lmc.lang.$it"))
			},
			loaded.errors,
		)
		assertEquals(listOf("B"), loaded.load.map { it.name })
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

	@Test
	fun `正しい修飾には、間違いが無い`() {
		val names = listOf("run", "store", "function")
		// `if entity` は、修飾としてもコマンドとしても使える。
		for (modifiers in listOf("as Alex", "as Alex at Steve", "if entity Alex", "as Alex if entity Alex") + names.map { "as $it" }) {
			assertNull(modifierError(modifiers), modifiers)
		}
	}

	@Test
	fun `途中で終わる修飾と、使えない修飾を、不明または不完全なコマンドとする`() {
		val incomplete = listOf("as", "as Alex at", "if entity", "as Alex ")
		val unsupported = listOf(
			"run",
			"run say hi",
			"as Alex run say hi",
			"store result",
			"store result as Alex",
			"if function",
			"unless function",
			"as Alex if function at Alex",
		)
		for (modifiers in incomplete + unsupported) {
			val error = assertNotNull(modifierError(modifiers), modifiers)
			assertTrue(error.startsWith("Unknown or incomplete command"), "$modifiers: $error")
		}
	}

	@Test
	fun `空の修飾、存在しない修飾、権限の足りない修飾を、間違いとする`() {
		for (modifiers in listOf("", " ", "unknown", "as Alex unknown", "as Alex run unknown", "admin", "as Alex admin")) {
			assertNotNull(modifierError(modifiers), modifiers)
		}
		val error = modifierError("unknown").orEmpty()
		assertTrue(error.startsWith("Incorrect argument for command"), error)
		assertNull(modifierError("admin", LevelBasedPermissionSet.ADMIN))
	}

	/** `execute` に似せたコマンドツリーで [modifiers] を調べる。どの修飾も、適用するとテストが失敗する。 */
	private fun modifierError(
		modifiers: String,
		permissions: LevelBasedPermissionSet = LevelBasedPermissionSet.GAMEMASTER,
	): String? {
		startMinecraft()
		val dispatcher = CommandDispatcher<CommandSourceStack>()
		dispatcher.register(Commands.literal("say").then(Commands.argument("text", StringArgumentType.greedyString()).executes { 1 }))
		val execute = dispatcher.register(Commands.literal("execute"))
		val modifier = RedirectModifier<CommandSourceStack> { error("must not be applied") }
		val target = { Commands.argument("target", StringArgumentType.word()).fork(execute, modifier) }
		val function = { Commands.literal("function").fork(execute, FunctionModifier) }
		dispatcher.register(
			Commands.literal("execute")
				.then(Commands.literal("run").redirect(dispatcher.root))
				.then(Commands.literal("as").then(target()))
				.then(Commands.literal("at").then(target()))
				.then(Commands.literal("if").then(Commands.literal("entity").then(target().executes { 1 })).then(function()))
				.then(Commands.literal("unless").then(function()))
				.then(Commands.literal("store").then(Commands.literal("result").fork(execute, modifier)))
				.then(
					Commands.literal("admin").requires(Commands.hasPermission(Commands.LEVEL_ADMINS)).fork(execute, modifier),
				),
		)
		return findModifierError(dispatcher, createSource(permissions = permissions), modifiers)
	}

	/** `if function` と同じ仕組みで動く修飾。 */
	private object FunctionModifier : CustomModifierExecutor.ModifierAdapter<CommandSourceStack> {
		override fun apply(
			source: CommandSourceStack,
			sources: List<CommandSourceStack>,
			chain: ContextChain<CommandSourceStack>,
			modifiers: ChainModifiers,
			control: ExecutionControl<CommandSourceStack>,
		) = error("must not be applied")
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
			findModifierError = { findModifierError(dispatcher, source, it) },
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

	private fun project(
		name: String,
		vararg scripts: Pair<String, String>,
		settings: String? = null,
		isShared: Boolean = true,
	) = Project(
		name,
		"lmc/$name",
		isShared,
		scripts.map { (script, text) -> ScriptFile(script, "lmc/$name/${script.replace('.', '/')}.lmc", text.replace('§', '$')) },
		settings,
		emptyList(),
	)
}

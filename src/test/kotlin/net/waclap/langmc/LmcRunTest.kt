// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import net.minecraft.commands.CommandResultCallback
import net.minecraft.commands.CommandSource
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.execution.TraceCallbacks
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.server.commands.ReturnCommand
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.minecraft.server.permissions.PermissionLevel
import net.minecraft.world.phys.Vec3
import net.waclap.langmc.compiler.CompilerHost
import net.waclap.langmc.compiler.languages
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.minecraft.currentSource
import org.junit.jupiter.api.BeforeAll

/** `/lmc` の実行と結果を、サーバーと同じキューで確かめる。 */
class LmcRunTest {
	private var scripts: LoadedScripts? = null
	private var language = "en_us"
	private val command = LmcCommand(
		Languages(languages.mapKeys { (file) -> file.removeSuffix(".json") }),
		languageOf = { language },
		currentScripts = { scripts },
	)
	private val printed = mutableListOf<String>()
	private val printPositions = mutableListOf<Vec3?>()

	/** ログに出した、実行が止まった理由。 */
	private val logged = mutableListOf<Message>()

	/** 入力した人に表示したエラー。 */
	private val shown = mutableListOf<String>()

	/** コマンドの結果。失敗は null。 */
	private val results = mutableListOf<Int?>()

	/** `runOrThrow` で例外になるメッセージ。 */
	private val traced = mutableListOf<String>()
	private val tracer = object : TraceCallbacks {
		override fun onCommand(depth: Int, command: String) = Unit
		override fun onReturn(depth: Int, command: String, result: Int) = Unit
		override fun onCall(depth: Int, function: Identifier, size: Int) = Unit
		override fun close() = Unit
		override fun onError(message: String) {
			traced += message
		}
	}

	private val typist = object : CommandSource {
		override fun sendSystemMessage(message: Component) {
			shown += message.string
		}

		override fun acceptsSuccess() = true
		override fun acceptsFailure() = true
		override fun shouldInformAdmins() = false
	}
	private val source = createSource(typist).withCallback(results.asCallback())

	/** `lmc` と、2 つの位置で続きを実行する `twice`、`return` だけがあるコマンドツリー。 */
	private val dispatcher = CommandDispatcher<CommandSourceStack>().also { dispatcher ->
		command.register(dispatcher)
		ReturnCommand.register(dispatcher)
		dispatcher.register(
			LiteralArgumentBuilder.literal<CommandSourceStack>("twice").fork(dispatcher.root) { context ->
				listOf(1.0, 2.0).map { context.source.withPosition(Vec3(it, 0.0, 0.0)) }
			},
		)
	}

	@Test
	fun `引数を渡して実行し、戻り値をコマンドの結果にする`() {
		load("a.Main" to "package a\nargs: (text: string, size: int, flag: bool = true)\n§ print(\"§text §size §flag\")\nreturn size * 2")

		execute("lmc a.Main \"x y\" 3")
		execute("lmc a.Main あ -4 false")

		assertEquals(listOf("x y 3 true", "あ -4 false"), printed)
		assertEquals(listOf<Int?>(6, -8), results)
		assertEquals(emptyList(), shown)
	}

	@Test
	fun `6 つの型の引数を渡す`() {
		load("Main" to "args: (a: string, b: int, c: long, d: float, e: double, f: bool)\n§ print(\"§a §b §c §d §e §f\")")

		execute("lmc Main a 1 3000000000 0.5 1.25 true")

		assertEquals(listOf("a 1 3000000000 0.5 1.25 true"), printed)
	}

	@Test
	fun `値を返さなければ、結果を 1 とする`() {
		load("Main" to "§ print(\"a\")")

		execute("lmc Main")

		assertEquals(listOf<Int?>(1), results)
	}

	@Test
	fun `複数の対象から呼び出すと、対象ごとの位置で 1 回ずつ実行する`() {
		load("Main" to "§ print(\"a\")")

		execute("twice lmc Main")

		assertEquals(listOf<Vec3?>(Vec3(1.0, 0.0, 0.0), Vec3(2.0, 0.0, 0.0)), printPositions)
		assertEquals(listOf<Int?>(1, 1), results)
	}

	@Test
	fun `return run に結果を伝え、複数の対象では最初の対象だけを実行する`() {
		load("Main" to "§ print(\"a\")\nreturn 5", "Error" to "val zero = 0\n§ print(1 / zero)")
		val returned = mutableListOf<Int?>()

		execute("return run lmc Main", returned)
		execute("return run lmc Error", returned)
		execute("return run lmc None", returned)
		assertEquals(listOf(5, null, null), returned)
		assertEquals(listOf(5, null, null), results)

		execute("return run twice lmc Main", returned)
		assertEquals(listOf(5, null, null, 5), returned)
		assertEquals(2, printed.size)
	}

	@Test
	fun `実行できない名前では、入力した人の言語でエラーを表示する`() {
		execute("lmc Main")
		load("Main" to "§ print(\"a\")")
		language = "ja_jp"
		execute("lmc None 1")

		assertEquals(emptyList(), printed)
		assertEquals(listOf<Int?>(null, null), results)
		assertEquals(
			listOf("Main" to "en_us.json", "None" to "ja_jp.json").map { (name, file) ->
				languages.getValue(file).getValue("langmc.command.unknown_script").format(name)
			},
			shown,
		)
	}

	@Test
	fun `エラーで止めているプロジェクトのスクリプトは実行できない`() {
		load("A" to "§ print(\"a\")", "B" to "val a: int = \"\"", allowErrors = true)

		execute("lmc A")

		assertEquals(emptyList(), printed)
		assertEquals(listOf<Int?>(null), results)
		assertEquals(1, shown.size)
	}

	@Test
	fun `必要な権限レベルを満たさなければ、実行せずにエラーを表示する`() {
		load(
			"Default" to "§ print(\"default\")", "Everyone" to "§ print(\"everyone\")", "Admin" to "§ print(\"admin\")",
			settings = """{"permissions": {"Everyone": 0, "Admin": 3}}""",
		)

		fun runAll(permissions: LevelBasedPermissionSet): List<String> {
			printed.clear()
			for (name in listOf("Default", "Everyone", "Admin")) execute("lmc $name", source = source.withPermission(permissions))
			return printed.toList()
		}
		assertEquals(listOf("everyone"), runAll(LevelBasedPermissionSet.forLevel(PermissionLevel.ALL)))
		assertEquals(listOf("everyone"), runAll(LevelBasedPermissionSet.MODERATOR))
		assertEquals(listOf("default", "everyone"), runAll(LevelBasedPermissionSet.GAMEMASTER))
		assertEquals(listOf("default", "everyone", "admin"), runAll(LevelBasedPermissionSet.ADMIN))

		val text = languages.getValue("en_us.json").getValue("langmc.command.no_permission")
		assertEquals(listOf(text.format("Default", "2"), text.format("Admin", "3")), shown.take(2))
		assertEquals(5, shown.size)
		assertEquals(5, results.count { it == null })
	}

	@Test
	fun `引数の間違いでは、実行せずに、間違いと場所を表示する`() {
		load("Main" to "args: (a: int)\n§ print(a)")

		for (arguments in listOf("", " a", " 1 2", " 2147483648")) execute("lmc Main$arguments")

		assertEquals(emptyList(), printed)
		assertEquals(List<Int?>(4) { null }, results)
		assertTrue(shown[1].startsWith("Expected integer\n"), shown[1])
		assertTrue(shown.all { it.endsWith("<--[HERE]") }, "$shown")
	}

	@Test
	fun `例外と命令数の上限で止まったら、失敗とし、理由をログと、入力した人の言語のチャットに出す`() {
		load("Error" to ERROR, "Loop" to LOOP)
		language = "ja_jp"

		execute("lmc Error")
		execute("lmc Loop")

		assertEquals(listOf<Int?>(null, null), results)
		assertEquals(listOf("langmc.run.exception", "langmc.run.instruction_limit"), logged.map { it.key })
		val limitText = languages.getValue("ja_jp.json").getValue("langmc.run.instruction_limit")
		assertEquals(
			listOf("[lmc] ArithmeticException: division by zero\n  lmc/a/Error.lmc:2", limitText.format("Loop", "262144")),
			shown,
		)
	}

	@Test
	fun `1 分以内の同じ例外は、ログにもチャットにも出さず、失敗だけを伝える`() {
		load("Error" to ERROR)

		execute("twice lmc Error")

		assertEquals(1, logged.size)
		assertEquals(1, shown.size)
		assertEquals(listOf<Int?>(null, null), results)
		// 表示しなくても、`runOrThrow` で例外にするためのメッセージは渡す。
		assertEquals(List(2) { "[lmc] ArithmeticException: division by zero\n  lmc/a/Error.lmc:2" }, traced)
	}

	@Test
	fun `出力を抑止した文脈では、例外をログにだけ出す`() {
		load("Error" to ERROR)

		execute("lmc Error", source = source.withSuppressedOutput())

		assertEquals(1, logged.size)
		assertEquals(emptyList(), shown)
	}

	@Test
	fun `実行できない名前、権限、引数の間違いも、runOrThrow に伝える`() {
		load("Main" to "§ print(\"a\")", "Admin" to "§ print(\"a\")", settings = """{"permissions": {"Admin": 3}}""")
		language = "ja_jp"

		execute("lmc None")
		execute("lmc Admin", source = source.withPermission(LevelBasedPermissionSet.GAMEMASTER))
		execute("lmc Main 1")

		val texts = languages.getValue("en_us.json")
		assertEquals(
			listOf(
				texts.getValue("langmc.command.unknown_script").format("None"),
				texts.getValue("langmc.command.no_permission").format("Admin", "3"),
			),
			traced.take(2),
		)
		assertEquals(3, traced.size)
	}

	@Test
	fun `内側の例外は、内側の失敗として報告し、外側は次の行へ進む`() {
		load("Outer" to "§ print(\"/lmc Inner\")\n§ print(\"after\")\nreturn 7", "Inner" to ERROR)

		execute("lmc Outer")

		assertEquals(listOf("after"), printed)
		assertEquals(listOf(null, 7), results)
		assertEquals(listOf(listOf("ArithmeticException: division by zero\n  lmc/a/Inner.lmc:2")), logged.map { it.args })
		// スクリプトの中のコマンドは出力を抑止しているが、例外は `/lmc` を入力した人に表示する。
		assertEquals(listOf("[lmc] ArithmeticException: division by zero\n  lmc/a/Inner.lmc:2"), shown)
	}

	@Test
	fun `出力を抑止した文脈から実行すると、内側の例外もログにだけ出す`() {
		load("Outer" to "§ print(\"/lmc Inner\")", "Inner" to ERROR)

		execute("lmc Outer", source = source.withSuppressedOutput())

		assertEquals(1, logged.size)
		assertEquals(emptyList(), shown)
	}

	@Test
	fun `内側で命令数の上限に達したら、外側も止め、外側の名前で 1 回だけ報告する`() {
		load("Outer" to "§ print(\"/lmc Inner\")\n§ print(\"after\")", "Inner" to LOOP)

		execute("lmc Outer")

		assertEquals(emptyList(), printed)
		assertEquals(listOf<Int?>(null), results)
		assertEquals(listOf(listOf("Outer", "262144")), logged.map { it.args })
		assertEquals(1, shown.size)
	}

	@Test
	fun `読み込み直す前に解析したコマンドからも、新しい内容を実行する`() {
		load("Main" to "args: (a: int)\n§ print(\"old §a\")")
		val parsed = dispatcher.parseCommand("lmc Main 1", source)

		load("Main" to "args: (a: string)\n§ print(\"new §a\")")
		parsed.execute(source)

		assertEquals(listOf("new 1"), printed)
	}

	private fun MutableList<Int?>.asCallback() = CommandResultCallback { success, value -> add(value.takeIf { success }) }

	private fun execute(command: String, returned: MutableList<Int?> = mutableListOf(), source: CommandSourceStack = this.source) =
		dispatcher.parseCommand(command, source).execute(source, returned.asCallback(), tracer)

	/**
	 * [files] を 1 つのプロジェクトとして読み込み、今の内容にする。
	 *
	 * コマンド行の実行にはサーバーが必要なので、`/` で始まる値の `print` を、コマンドの実行の代わりにする。
	 */
	private fun load(vararg files: Pair<String, String>, settings: String? = null, allowErrors: Boolean = false) {
		val vm = Mcvm.create(maxInstruction = MAX_INSTRUCTIONS)
		val host = CompilerHost(
			commandExists = { true },
			findCommandError = { null },
			findModifierError = { null },
			print = {
				if (it.startsWith('/')) {
					execute(it.drop(1), source = checkNotNull(vm.currentSource))
				} else {
					printed += it
					printPositions += vm.currentSource?.position
				}
			},
			warn = { _, _, _ -> },
		)
		val project = Project(
			"a",
			"lmc/a",
			isShared = true,
			files.map { (name, text) -> ScriptFile(name, "lmc/a/$name.lmc", text.replace('§', '$')) },
			settings,
			emptyList(),
		)
		// 構文は差し替えず、読み込みの前に解析された mcfunction と同じように、どの名前も受け付けるノードで解析する。
		val loaded = compileProjects(listOf(project), vm, host, RepeatFilter { 0 }, {}, { logged += it }) {}
		if (!allowErrors) assertEquals(emptyList(), loaded.errors)
		scripts = loaded
	}

	companion object {
		private const val ERROR = "val zero = 0\n§ print(1 / zero)"
		private const val LOOP = "while true:\n\tvar x = 1"

		@BeforeAll
		@JvmStatic
		fun start() = startMinecraft()
	}
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import net.minecraft.commands.CommandSourceStack
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.waclap.langmc.compiler.CompilerHost
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmTickClock
import net.waclap.mcvm.minecraft.currentSource

/** コマンドを使わないスクリプトの実行を確かめる。コマンドの実行には、サーバーが必要になる。 */
class LoadedScriptsTest {
	private var now = 0L
	private val vm = Mcvm.create(maxInstruction = MAX_INSTRUCTIONS)
	private val printed = mutableListOf<String>()
	private val reported = mutableListOf<Message>()
	private val printSources = mutableListOf<CommandSourceStack?>()

	/** 管理者に知らせた、実行が止まった理由。 */
	private val notified = mutableListOf<Message>()

	private val source = createSource()

	@Test
	fun `load の項目を順に実行し、例外と打ち切りの後も残りを実行する`() {
		val scripts = load(
			"First" to "§ print(\"first\")",
			"Error" to "§ print(\"error\")\nval zero = 0\n§ print(1 / zero)\n§ print(\"after\")",
			"Loop" to "§ print(\"loop\")\nwhile true:\n\tvar x = 1",
			"Last" to "§ print(\"last\")",
		)

		scripts.runLoad(source)

		assertEquals(listOf("first", "error", "loop", "last"), printed)
		assertEquals(
			listOf(
				"langmc.run.exception" to listOf("ArithmeticException: division by zero\n  lmc/a/Error.lmc:3"),
				"langmc.run.instruction_limit" to listOf("Loop", "262144"),
			),
			reported.map { it.key to it.args },
		)
		assertEquals(reported, notified)
	}

	@Test
	fun `捕まえなかった例外を、パッケージを除いたクラス名で表示し、空のメッセージでは区切りを付けない`() {
		val scripts = load(
			"Custom" to "throw new GameError(\"no game\")",
			"Empty" to "§ print(\"a\")\nthrow new GameError(\"\")",
			"Standard" to "throw new Exception()",
			"GameError" to "class:\n\tL extends Exception\n\tconstructor(text: string):\n\t\t§ super(text)",
		)

		scripts.runLoad(source)

		assertEquals(
			listOf(
				"GameError: no game\n  lmc/a/Custom.lmc:1",
				"GameError\n  lmc/a/Empty.lmc:2",
				"Exception\n  lmc/a/Standard.lmc:1",
			),
			reported.map { it.args.single() },
		)
		assertEquals(reported, notified)
	}

	@Test
	fun `捕まえた例外は、ログにもチャットにも表示しない`() {
		val scripts = load(
			"Caught" to "val zero = 0\ntry:\n\t§ print(1 / zero)\ncatch (e: Exception):\n\t§ print(e.message)\n§ print(\"next\")",
			"Thrown" to "try:\n\tthrow new Exception(\"a\")\ncatch (e: ArithmeticException):\n\tpass\ncatch (e: Exception):\n\tpass",
		)

		scripts.runLoad(source)
		scripts.runTick(source)

		assertEquals(listOf("division by zero", "next", "division by zero", "next"), printed)
		assertEquals(emptyList(), reported)
		assertEquals(emptyList(), notified)
	}

	@Test
	fun `load の項目ごとと、最後の項目の後に、命令数を数え直す`() {
		// 1 つだけなら上限に達しないが、2 つの合計では上限を超える。
		val heavy = "var i = 0\nwhile i < 4000:\n\t§ i += 1"
		val scripts = load("A" to heavy, "B" to heavy, "C" to heavy, "D" to heavy)

		scripts.runLoad(source)

		assertEquals(emptyList(), reported)
		assertEquals(0, vm.instructionCount)
	}

	@Test
	fun `tick の項目を順に実行し、例外で止まった項目も、次のティックで再び実行する`() {
		val scripts = load("Error" to "§ print(\"error\")\nval zero = 0\n§ print(1 / zero)", "Last" to "§ print(\"last\")")

		scripts.runTick(source)
		scripts.runTick(source)

		assertEquals(listOf("error", "last", "error", "last"), printed)
		assertEquals(listOf("langmc.run.exception"), reported.map { it.key })
	}

	@Test
	fun `tick の項目が命令数の上限に達したら、残りの項目を実行せず、1 件だけ報告する`() {
		val scripts = load(
			"First" to "§ print(\"first\")",
			"Loop" to "while true:\n\tvar x = 1",
			"Last" to "§ print(\"last\")",
		)
		var tick = 0L
		vm.tickClock = McvmTickClock { tick }

		scripts.runTick(source)
		assertEquals(listOf("first"), printed)
		assertEquals(listOf("Loop"), reported.map { it.args.first() })

		// 次のティックでは、命令数を数え直して、最初の項目から実行する。
		tick++
		scripts.runTick(source)
		assertEquals(listOf("first", "first"), printed)
		assertEquals(1, reported.size)
	}

	@Test
	fun `同じ例外と打ち切りは、1 分に 1 回だけ報告する`() {
		val scripts = load("Error" to "val zero = 0\n§ print(1 / zero)", "Loop" to "while true:\n\tvar x = 1")

		scripts.runLoad(source)
		now = 59_999
		scripts.runLoad(source)
		assertEquals(2, reported.size)

		now = 60_000
		scripts.runLoad(source)
		assertEquals(4, reported.size)
	}

	@Test
	fun `実行者、位置、向きを変えず、権限レベル 2 で、出力を抑止して実行する`() {
		load("Main" to "§ print(\"a\")").runLoad(source)

		val actual = printSources.single()
		assertEquals(source.position, actual?.position)
		assertEquals(source.rotation, actual?.rotation)
		assertEquals(source.textName, actual?.textName)
		assertEquals(LevelBasedPermissionSet.GAMEMASTER, actual?.permissions())
		assertEquals(true, actual?.isSilent)
		assertNull(vm.currentSource)
	}

	/** [scripts] を 1 つのプロジェクトとして読み込み、すべてを `load` に書いた順に入れる。 */
	private fun load(vararg scripts: Pair<String, String>): LoadedScripts {
		val host = CompilerHost(
			commandExists = { true },
			findCommandError = { null },
			findModifierError = { null },
			print = {
				printed += it
				printSources += vm.currentSource
			},
			warn = { _, _, _ -> },
		)
		val names = scripts.joinToString { (name) -> "\"$name\"" }
		val project = Project(
			"a",
			"lmc/a",
			isShared = true,
			scripts.map { (name, text) -> ScriptFile(name, "lmc/a/$name.lmc", text.replace('§', '$')) },
			"""{"load": [$names], "tick": [$names]}""",
			emptyList(),
		)
		val log = { message: Message ->
			assertTextsUse(message.key, message.args)
			reported += message
		}
		val loaded = compileProjects(listOf(project), vm, host, RepeatFilter { now }, {}, log) { notified += it }
		assertEquals(emptyList(), loaded.errors)
		return loaded
	}
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import net.waclap.langmc.compiler.ScriptTestKit.Expansion
import net.waclap.mcvm.interpreter.McvmRuntimeException

/** 言語ガイドの例外処理の例と、例外処理をほかの機能と組み合わせたプロジェクト。 */
class ExceptionIntegrationTest : ClassTestKit() {
	private val sample = arrayOf(
		"User" to """
			import game.*
			fun play(stage: int) -> string, int:
			    try:
			        § Stage.enter(stage)
			        if stage == 1:
			            return "early", Stage.depth
			        return "score §{10 / (stage - 2)}", Stage.depth
			    catch (e: StageError):
			        return "§{e.message}/§{e.stage}/§{StageError.LIMIT}", Stage.depth
			    catch (e: GameError):
			        return "game §{e.message}", Stage.depth
			    finally:
			        § Stage.leave()
			var stage = 0
			while@stages true:
			    try:
			        as("@a"):
			            try:
			                val text, depth = play(stage)
			                say §text §depth
			                if stage == 1:
			                    continue@stages
			                if stage == 4:
			                    break@stages
			            finally:
			                say leave §stage
			    catch (e: ArithmeticException):
			        say §{e.message}
			    finally:
			        § stage++
			say end §stage §{Stage.depth} §{StageError.count}
			§ Stage.enter(5)
		""",
		"game.GameError" to """
			package game
			class open:
			    L extends Exception
			    constructor(message: string):
			        § super(message)
		""",
		"game.StageError" to """
			package game
			class:
			    L extends GameError
			    const LIMIT = 3
			    var static count: int = 0
			    val stage: int
			    constructor(stage: int):
			        § super("closed")
			        § this.stage = stage
			        § count++
		""",
		"game.Stage" to """
			package game
			class:
			    var static depth: int = 0
			    fun static enter(stage: int):
			        § depth++
			        try:
			            if stage == 0:
			                throw new StageError(stage)
			            if stage == 5:
			                throw new GameError("broken")
			        catch (e: CommandException):
			            say never
			        finally:
			            if stage == 5:
			                say check
			    fun static leave():
			        § depth--
		""",
	)

	@Test
	fun `言語ガイドの例を実行する`() {
		// 配列と list の範囲外の代わりに、同じ例外を投げる。
		fun handle(statement: String) = """
			try:
			    $statement
			catch (e: IndexOutOfBoundsException):
			    say §{e.message}
			catch (e: Exception):
			    say other error
			finally:
			    say end
		"""
		assertEquals(
			listOf("say index 5, size 3", "say end"),
			run("Test" to handle("throw new IndexOutOfBoundsException(\"index 5, size 3\")")),
		)
		assertEquals(listOf("say other error", "say end"), run("Test" to handle("§ 1 / 0")))
		assertEquals(listOf("say a", "say end"), run("Test" to handle("say a")))
		assertEquals(emptyList(), run("Test" to "try:\n    throw new IndexOutOfBoundsException()\ncatch (e: IndexOutOfBoundsException):\n    pass"))
		assertEquals(
			ScriptError("Exception", "ゲームが始まっていません", "lmc/p/Test.lmc", 1),
			load("Test" to "throw new Exception(\"ゲームが始まっていません\")").runError(),
		)
	}

	@Test
	fun `独自の例外、execute 的構文、ラベル、finally、static を組み合わせたプロジェクトは、ファイルの順番によらず同じ結果になる`() {
		for (files in listOf(sample, sample.reversedArray())) {
			val kit = ScriptTestKit().apply { expansions["as @a"] = Expansion.Targets("alice", "bob") }
			load(*files, kit = kit)

			val error = kit.compiler.describe(assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic("User", "main()I") })

			assertEquals(
				listOf(
					"server/alice" to "say closed/0/3 1", "server/alice" to "say leave 0",
					"server/bob" to "say closed/0/3 1", "server/bob" to "say leave 0",
					"server/alice" to "say early 1", "server/alice" to "say leave 1",
					"server/alice" to "say leave 2", "server" to "say division by zero",
					"server/alice" to "say score 10 1", "server/alice" to "say leave 3",
					"server/bob" to "say score 10 1", "server/bob" to "say leave 3",
					"server/alice" to "say score 5 1", "server/alice" to "say leave 4",
					"server" to "say end 5 0 2",
					"server" to "say check",
				),
				kit.sourcedEvents,
			)
			assertEquals(ScriptError("GameError", "broken", "lmc/p/game/Stage.lmc", 10), error)
			assertEquals(0, kit.sourceDepth)
		}
	}

	@Test
	fun `途中で切れたソースや、行が抜けたソースでも、コンパイラが異常終了しない`() {
		val source = """
			fun f(n: int) -> int:
			    while true:
			        try:
			            if n == 0:
			                throw new Exception("a")
			            return n
			        catch (e: ArithmeticException):
			            continue
			        catch (e: Exception):
			            say §{e.message}
			            break
			        finally:
			            try:
			                § n
			            finally:
			                say b
			    return 0
			§ f(0)
		""".trimIndent()
		val lines = source.lines()
		val broken = source.indices.map(source::take) +
			lines.indices.map { index -> lines.filterIndexed { i, _ -> i != index }.joinToString("\n") } +
			lines.indices.map { index -> lines.mapIndexed { i, line -> if (i == index) line.trimStart() else line }.joinToString("\n") }
		// 間違いの内容は問わない。例外が出ず、間違いが無ければ VM が受け付けることだけを確かめる。
		for (text in broken) {
			val kit = ScriptTestKit()
			val result = runCatching { if (kit.compile(text.withDollars()).isEmpty()) kit.vm.confirm() }
			assertNull(result.exceptionOrNull(), text)
		}
	}
}

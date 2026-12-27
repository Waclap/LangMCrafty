// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import net.waclap.langmc.compiler.ScriptTestKit.Expansion
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I
import net.waclap.mcvm.model.FrameImage

class SourceBlockTest {
	private val kit = ScriptTestKit().apply {
		expansions["as @a"] = Expansion.Targets("alice", "bob")
		expansions["at @s"] = Expansion.Targets("here")
		expansions["as @e[limit=0]"] = Expansion.Targets()
		expansions["as"] = Expansion.Invalid("incomplete")
		expansions["in none"] = Expansion.Failed("no such world")
	}

	@Test
	fun `展開した対象ごとの文脈で、コマンドと表示を記録する`() {
		kit.loadCode {
			appendCommand("before")
			appendSourceBlock("as @a") {
				appendCommand("outer")
				appendSourceBlock("at @s") { appendPrint("inner") }
				appendCommand("restored")
			}
			appendSourceBlock("as @e[limit=0]") { appendCommand("never") }
			appendCommand("after")
		}
		kit.run()

		assertEquals(
			listOf(
				"server" to "before",
				"server/alice" to "outer",
				"server/alice/here" to "print: inner",
				"server/alice" to "restored",
				"server/bob" to "outer",
				"server/bob/here" to "print: inner",
				"server/bob" to "restored",
				"server" to "after",
			),
			kit.sourcedEvents,
		)
		assertEquals(listOf("as @a", "at @s", "at @s", "as @e[limit=0]"), kit.expandedModifiers)
		assertEquals(0, kit.sourceDepth)
	}

	@Test
	fun `src_pop で抜けると、残りの対象を飛ばして元の文脈に戻る`() {
		kit.loadCode {
			val after = createAnchor()
			appendSourceBlock("as @a") {
				appendCommand("first")
				append(I.SRC_POP, I.JMP)
				appendIndex(after)
			}
			placeAnchor(after)
			appendCommand("after")
		}
		kit.run()

		assertEquals(listOf("server/alice" to "first", "server" to "after"), kit.sourcedEvents)
		assertEquals(0, kit.sourceDepth)
	}

	@Test
	fun `展開の失敗は CommandException になり、元の文脈に戻る`() {
		for ((modifiers, message) in listOf("as" to "incomplete", "in none" to "no such world")) {
			val kit = ScriptTestKit().apply { expansions += this@SourceBlockTest.kit.expansions }
			kit.loadCode { appendSourceBlock(modifiers) { appendCommand("never") } }

			val error = kit.runError()

			assertEquals("CommandException" to "command failed: $modifiers: $message", error.kind to error.message)
			assertEquals(listOf(modifiers), kit.expandedModifiers)
			assertEquals(emptyList(), kit.commands)
			assertEquals(0, kit.sourceDepth)
		}
	}

	@Test
	fun `ブロックの中の例外で止まった後は、元の文脈に戻る`() {
		kit.loadCode {
			appendCommand("start")
			appendSourceBlock("as @a") {
				appendSourceBlock("at @s") { appendCommand("crash") }
			}
		}

		repeat(2) {
			kit.sourcedEvents.clear()

			assertEquals("ArithmeticException", kit.runError().kind)
			assertEquals(listOf("server" to "start", "server/alice/here" to "crash"), kit.sourcedEvents)
			assertEquals(0, kit.sourceDepth)
		}
	}
}

/** コンパイラを通さず、[appendCode] が出力するコードをトップレベルに持つスクリプトを実行できる状態にする。 */
private fun ScriptTestKit.loadCode(appendCode: FrameImage.() -> Unit) {
	vm.createClass(ScriptTestKit.CLASS_NAME).createNormalFun("main()I").apply {
		appendCode()
		append(I.PUSH_1, 0, I.RET)
	}
	vm.confirm()
}

private fun FrameImage.appendCommand(command: String) {
	append(I.RUND)
	appendIndex(addStringPool(command))
}

private fun FrameImage.appendPrint(text: String) {
	append(I.STR_EX)
	appendConst4(addStringPool(text))
	append(I.FUN)
	appendIndex(addClassPool("^$RUNTIME_CLASS"))
	appendIndex(addSignaturePool("print(T)"))
}

/** [modifiers] の対象ごとに、[appendBody] が出力するコードを実行する。 */
private fun FrameImage.appendSourceBlock(modifiers: String, appendBody: FrameImage.() -> Unit) {
	val start = createAnchor()
	val end = createAnchor()
	append(I.SRC_WITHD)
	appendIndex(addStringPool(modifiers))
	placeAnchor(start)
	append(I.SRC_NEXT)
	appendIndex(end)
	appendBody()
	append(I.JMP)
	appendIndex(start)
	placeAnchor(end)
}

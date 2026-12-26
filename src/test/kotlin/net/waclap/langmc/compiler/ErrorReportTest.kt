// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.McvmRuntimeException

class ErrorReportTest {
	private val kit = ScriptTestKit()

	@Test
	fun `コマンドを書いた順に 1 回ずつ実行する`() {
		kit.load(THREE_COMMANDS)
		assertEquals(emptyList(), kit.commands, "コンパイルしただけでは実行しない")

		kit.run()

		assertEquals(EXPECTED_COMMANDS, kit.commands)
	}

	@Test
	fun `続けて実行すると、同じコマンドをもう一度実行する`() {
		kit.load(THREE_COMMANDS)

		kit.run()
		kit.run()

		assertEquals(EXPECTED_COMMANDS + EXPECTED_COMMANDS, kit.commands)
	}

	@Test
	fun `空のファイルは、何も実行せずに終わる`() {
		kit.load("")

		kit.run()

		assertEquals(emptyList(), kit.commands)
	}

	@Test
	fun `エラーがあるときは、行番号つきで報告し、VM に登録しない`() {
		val errors = kit.compileErrors(
			"""
			say first

			for 0..<10: (i)
			say last
			""".trimIndent(),
		)

		assertEquals(listOf(CompileError("Test.lmc", 3, ErrorKind.UNSUPPORTED_LINE, listOf("for"))), errors)
		assertNull(kit.vm.findClass(ScriptTestKit.CLASS_NAME))
	}

	@Test
	fun `例外で止まったとき、内容と行を返し、それより前のコマンドは残る`() {
		kit.load("say first\nval zero = 0\nsay second\n\$ print(1 / zero)\nsay last")

		val error = kit.runError()

		assertEquals(ScriptError("ArithmeticException", "division by zero", "Test.lmc", 4), error)
		assertEquals(listOf("say first", "say second"), kit.commands)
		assertEquals(emptyList(), kit.printed)
	}

	@Test
	fun `複数行の式では、例外が起きた演算子の行を返す`() = assertErrorLines(
		"\$ print(\n1\n/\n0\n)" to 3,
		"\$ print(1 +\n2 +\n3 / 0)" to 3,
		"\$ print(1 / 0 +\n2 +\n3)" to 1,
		// 別の行にある値を計算した後で、演算子の行に戻る。
		"\$ print(1 / (\n2 -\n2\n))" to 1,
		"\$ print((\n1\n) / (0 *\n2))" to 3,
		"\$ print(2 **\n(0 -\n1))" to 1,
		"\$ print(1 +\n2 ** (\n-1\n))" to 2,
		"\$ print((long) (\n1 /\n0\n))" to 2,
		"\$ print(-(\n1\n) %\n0)" to 3,
		"\$ print(true &&\n(1\n/ 0 == 0))" to 3,
		"\$ print((false ||\ntrue) &&\n1 / 0 == 0)" to 3,
	)

	@Test
	fun `宣言と代入で起きた例外の行を返す`() = assertErrorLines(
		"val x = 1 / 0" to 1,
		"val x = (\n1l / 0l\n)" to 2,
		"var x = 1\n\$ x /= (\n0\n)" to 2,
		"var x = 1\n\$ print(\nx %=\n0)" to 3,
		"var x = 0\n\$ print(1 +\nx++ +\n1 / --x)" to 4,
	)

	@Test
	fun `続きの行、コメント、複数行の文字列の後でも、元の行を返す`() = assertErrorLines(
		"\$ print(1 +\n2)\n\$ 1 / 0" to 3,
		"\n# comment\n\n\$ 1 /* a\nb */ / 0" to 5,
		"\$ 1 // comment\n\n    # comment\n\$ 1 / 0" to 4,
		"say first\r\n\r\n\$ print(1 +\r\n1 / 0)\r\n" to 4,
		"say a \\\n  b \\\n  c\n\$ 1 / 0" to 4,
		"\$ print(\"\"\"\n  a\n\n  b\n  \"\"\")\n\$ 1 / 0" to 6,
		"\$ print(\"\"\"\n  a\n  \"\"\" + \"\${1 / 0}\")" to 3,
	)

	@Test
	fun `埋め込みの式で起きた例外は、式が書かれた行を返す`() = assertErrorLines(
		"say \${1 / 0}" to 1,
		"say a \\\n  b \${1} \\\n  \${1 / 0} \\\n  \${2}" to 3,
		"say \$\\\n{1 / 0}" to 2,
		"\$ print(\"\${1 / 0}\")" to 1,
		"\$ print(\"\"\"\n  a\n  \${1}\n  \${1 / 0}\n  \"\"\")" to 4,
	)

	@Test
	fun `1 つの VM に登録した複数のファイルを区別する`() {
		val sources = listOf(
			SourceFile("First", "a/first.lmc", "\$ 1 / 0"),
			SourceFile("Second", "second.lmc", "\n\n\$ 2 ** -1"),
		)
		for (source in sources) assertEquals(CompileResult.Success, kit.compiler.compile(source))
		kit.vm.confirm()

		val errors = sources.map { source ->
			kit.compiler.describe(assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic(source.className, "main()") })
		}

		val expected = listOf(
			ScriptError("ArithmeticException", "division by zero", "a/first.lmc", 1),
			ScriptError("ArithmeticException", "negative exponent", "second.lmc", 3),
		)
		assertEquals(expected, errors)
	}

	@Test
	fun `スクリプトの外で起きた例外では、ファイル名と行が無い`() {
		kit.load("say first")

		val exception = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic("Missing", "main()") }
		val error = kit.compiler.describe(exception)

		assertEquals(ScriptError("MethodNotFoundException", exception.exceptionMessage, null, null), error)
	}

	@Test
	fun `例外のオブジェクトが無いときも、VM のメッセージを返す`() {
		kit.load("say first")

		val exception = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic(ScriptTestKit.CLASS_NAME, "main(") }
		val error = kit.compiler.describe(exception)

		assertNull(exception.exception)
		assertEquals(ScriptError("McvmRuntimeException", exception.message, null, null), error)
	}

	@Test
	fun `コマンドの中で起きた、コマンドの失敗ではない例外は、警告にせず、元の行で止まる`() {
		val sources = mapOf(
			"say a\ncrash\nsay b" to 2,
			"val x = 1\nsay a\ncrash \$x \\\n  \$x\nsay b" to 3,
			"say a\n\$ print(1 +\nrun(\n\"crash\"))\nsay b" to 3,
			"say a\n\$ print(1 +\nrunOrThrow(\n\"crash\"))\nsay b" to 3,
			"say a\n\$ print(\ntest(\n\"crash\"))\nsay b" to 3,
		)
		for ((source, line) in sources) {
			val kit = ScriptTestKit()
			kit.load(source)

			assertEquals(ScriptError("ArithmeticException", "crashed", "Test.lmc", line), kit.runError(), source)
			assertEquals(2, kit.commands.size, source)
			assertEquals(emptyList(), kit.warnings, source)
		}
	}

	/** それぞれのソースの実行が、対応する行の例外で止まることを確かめる。 */
	private fun assertErrorLines(vararg expected: Pair<String, Int>) {
		for ((source, line) in expected) {
			val kit = ScriptTestKit()
			kit.load(source)
			val error = kit.runError()
			assertEquals(listOf("ArithmeticException", "Test.lmc", line), listOf(error.kind, error.path, error.line), source)
		}
	}

	@Test
	fun `まだ対応していない構文は、コマンドとして実行せずにエラーにする`() {
		val expectedKinds = mapOf(
			"\$ count === 1" to ErrorKind.UNSUPPORTED_SYNTAX,
			"as(\"@a\"):" to ErrorKind.UNSUPPORTED_LINE,
			"data(message: string)" to ErrorKind.UNSUPPORTED_LINE,
		)

		for ((source, kind) in expectedKinds) {
			val error = ScriptTestKit().compileErrors(source).first()
			assertEquals(1 to kind, error.line to error.kind, source)
		}
	}

	@Test
	fun `言語ファイルに、すべてのエラーの文言がある`() {
		assertTrue(languages.keys.containsAll(listOf("en_us.json", "ja_jp.json")))

		for ((file, texts) in languages) {
			val errorKeys = texts.keys.filter { it.startsWith("langmc.error.") }.toSet()
			assertEquals(ErrorKind.entries.map { it.translationKey }.toSet(), errorKeys, file)
		}
	}

	@Test
	fun `文言が使う値の番号を数える`() {
		assertEquals(emptySet(), placeholderNumbers("100%%s"))
		assertEquals(setOf(1, 2), placeholderNumbers("%s と %s"))
		assertEquals(setOf(1, 2), placeholderNumbers("%2\$s, %1\$s"))
		assertEquals(setOf(2), placeholderNumbers("%2\$s"))
	}

	private companion object {
		val EXPECTED_COMMANDS = listOf("say first", "kill @e[type=zombie]", "say first")

		// 空行と Windows の改行を含む。
		const val THREE_COMMANDS = "say first\r\n\r\nkill @e[type=zombie]\r\nsay first\r\n"
	}
}

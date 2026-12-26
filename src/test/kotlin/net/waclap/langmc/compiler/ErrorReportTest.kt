// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
	fun `まだ対応していない構文は、コマンドとして実行せずにエラーにする`() {
		val expectedKinds = mapOf(
			"\$ count === 1" to ErrorKind.UNSUPPORTED_SYNTAX,
			"as(\"@a\"):" to ErrorKind.UNSUPPORTED_LINE,
			"data(message: string)" to ErrorKind.UNSUPPORTED_LINE,
			"say \$name" to ErrorKind.UNSUPPORTED_EMBEDDING,
			"say \${name}" to ErrorKind.UNSUPPORTED_EMBEDDING,
			"say \\\$name" to ErrorKind.UNSUPPORTED_EMBEDDING,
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

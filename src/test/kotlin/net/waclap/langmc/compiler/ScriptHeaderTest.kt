// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScriptHeaderTest {
	@Test
	fun `構文解析だけでは、コマンドを調べず、VM に登録しない`() {
		val checks = mutableListOf<String>()
		val kit = ScriptTestKit(
			commandExists = { checks += it; true },
			findCommandError = { checks += it; null },
		)

		val script = kit.compiler.parse(SourceFile(ScriptTestKit.CLASS_NAME, "Test.lmc", "val x = 1\nsay a\nsay §x".withDollars()))

		assertFalse(script.hasErrors)
		assertEquals(emptyList(), checks)
		assertNull(kit.vm.findClass(ScriptTestKit.CLASS_NAME))
		assertEquals(CompileResult.Success, kit.compiler.compile(script))
		assertEquals(listOf("say a", "say"), checks)
	}

	@Test
	fun `構文エラーと検査のエラーを合わせて、行番号の順に返す`() {
		val kit = ScriptTestKit()
		val source = "§ x\n§ 1 2\n§ y\n§ 3 4".withDollars()

		assertTrue(kit.compiler.parse(SourceFile(ScriptTestKit.CLASS_NAME, "Test.lmc", source)).hasErrors)
		assertEquals(
			listOf(
				error(1, ErrorKind.UNKNOWN_VARIABLE, "x"), error(2, ErrorKind.UNEXPECTED_TOKEN, "2"),
				error(3, ErrorKind.UNKNOWN_VARIABLE, "y"), error(4, ErrorKind.UNEXPECTED_TOKEN, "4"),
			),
			kit.compileErrors(source),
		)
	}

	@Test
	fun `外部のコマンドの行では、コマンドを調べない`() {
		val checks = mutableListOf<String>()
		val kit = ScriptTestKit(
			commandExists = { checks += "head: $it"; true },
			findCommandError = { checks += "command: $it"; null },
		)

		kit.load(
			"""
			const NAME = "othermod"
			val x = 1
			othermod
			othermod a b
			othermod §x
			*othermod a
			§NAME a §x
			othermod2 a
			othermod:a §x
			say othermod
			""".trimIndent().withDollars(),
			externalCommands = setOf("othermod", "unused"),
		)
		kit.run()

		assertEquals(listOf("command: othermod2 a", "head: othermod:a", "command: say othermod"), checks)
		assertEquals(
			listOf(
				"othermod", "othermod a b", "othermod 1", "othermod a", "othermod a 1",
				"othermod2 a", "othermod:a 1", "say othermod",
			),
			kit.commands,
		)
	}

	@Test
	fun `外部のコマンドの行でも、埋め込んだ式は調べる`() {
		val source = "othermod §{1 + true} §x".withDollars()

		val errors = ScriptTestKit().compile(source, externalCommands = setOf("othermod"))

		assertEquals(
			CompileResult.Failure(
				listOf(error(1, ErrorKind.INVALID_OPERANDS, "+", "int", "bool"), error(1, ErrorKind.UNKNOWN_VARIABLE, "x")),
			),
			errors,
		)
	}

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())
}

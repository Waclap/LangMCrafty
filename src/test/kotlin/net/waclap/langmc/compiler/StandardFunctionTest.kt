// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class StandardFunctionTest {
	@Test
	fun `print とコマンドを、書いた順に実行する`() {
		val kit = ScriptTestKit()
		kit.load("\$ print(1)\nsay a\n\$ print( 2.0d )\n\$\tprint(true)")

		kit.run()

		assertEquals(listOf("1", "2.0", "true"), kit.printed)
		assertEquals(listOf("say a"), kit.commands)
	}

	@Test
	fun `print の引数の数が違うと、エラーにする`() {
		assertEquals(
			listOf(
				error(1, ErrorKind.WRONG_ARGUMENT_COUNT, "print", "1", "0"),
				error(2, ErrorKind.WRONG_ARGUMENT_COUNT, "print", "1", "2"),
			),
			compileErrors("\$ print()\n\$ print(1, 2)"),
		)
	}

	@Test
	fun `値を返さない関数の呼び出しを、値として使えない`() {
		assertEquals(listOf(error(1, ErrorKind.NO_RETURN_VALUE)), compileErrors("\$ print(print(1))"))
	}

	private fun compileErrors(source: String): List<CompileError> = ScriptTestKit().compileErrors(source)

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())
}

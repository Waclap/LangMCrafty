// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class ImportTest {
	private val kit = ScriptTestKit()

	@Test
	fun `複数のファイルの間違いを、ファイルの順、行番号の順に、それぞれのパスで報告する`() {
		val errors = kit.compile(
			kit.project("lmc/p", "B" to "§ x\n§ 1 2", "Good" to "say ok", "a.A" to "package a\nval y: int = true\n§ z"),
		)

		assertEquals(
			mapOf(
				"lmc/p" to listOf(
					CompileError("lmc/p/B.lmc", 1, ErrorKind.UNKNOWN_VARIABLE, listOf("x")),
					CompileError("lmc/p/B.lmc", 2, ErrorKind.UNEXPECTED_TOKEN, listOf("2")),
					CompileError("lmc/p/a/A.lmc", 2, ErrorKind.TYPE_MISMATCH, listOf("int", "bool")),
					CompileError("lmc/p/a/A.lmc", 3, ErrorKind.UNKNOWN_VARIABLE, listOf("z")),
				),
			),
			errors,
		)
	}
}

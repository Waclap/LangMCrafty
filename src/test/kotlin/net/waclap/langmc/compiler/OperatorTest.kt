// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class OperatorTest {
	@Test
	fun `int から float と double、float から double へ、自動で変換する`() {
		val source = """
			val i = 16777217
			val f = 0.1
			var toFloat: float = i
			var toDouble: double = i
			${'$'} print(toFloat)
			${'$'} print(toDouble)
			${'$'} toFloat = -3
			${'$'} toDouble = f
			${'$'} print(toFloat)
			${'$'} print(toDouble)
			val n = -7
			${'$'} toFloat = n
			${'$'} toDouble = n
			${'$'} print(toFloat)
			${'$'} print(toDouble)
		""".trimIndent()
		val kit = ScriptTestKit()
		kit.load(source)

		kit.run()

		assertEquals(
			listOf("16777216.0", "16777217.0", "-3.0", "0.10000000149011612", "-7.0", "-7.0"),
			kit.printed,
		)
	}

	@Test
	fun `ほかの型の変換が必要な代入を、エラーにする`() {
		val values = mapOf(
			"bool" to "true", "char" to "'a'", "byte" to "1b", "short" to "1s", "int" to "1",
			"long" to "1l", "float" to "1.0f", "double" to "1.0d", "string" to "\"1\"",
		)
		val allowed = setOf("int" to "float", "int" to "double", "float" to "double")

		for ((from, value) in values) {
			for (to in values.keys) {
				val source = "val from = $value\nval a: $to = from\nvar b = ${values[to]}\n\$ b = from\nval c: $to = $value"
				if (from == to || from to to in allowed) {
					ScriptTestKit().load(source)
				} else {
					assertEquals(
						listOf(2, 4, 5).map { CompileError("Test.lmc", it, ErrorKind.TYPE_MISMATCH, listOf(to, from)) },
						ScriptTestKit().compileErrors(source),
						"$from から $to",
					)
				}
			}
		}
	}
}

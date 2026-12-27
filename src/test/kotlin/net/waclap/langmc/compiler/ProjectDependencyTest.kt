// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class ProjectDependencyTest {
	private val kit = ScriptTestKit()

	@Test
	fun `間違いのあるプロジェクトのクラスは 1 つも登録せず、残りのプロジェクトを動かす`() {
		val large = "say a\n".repeat(11_000)
		val errors = kit.compile(
			kit.project("lmc/broken", "A" to "say a", "B" to "§ x"),
			kit.project("lmc/good", "C" to "say c", "D" to "say d"),
			kit.project("lmc/settings", "E" to "say e", "F" to "§ y", hasErrors = true),
			kit.project("lmc/large", "G" to large, "H" to "§ z", "I" to "say i"),
		)

		assertEquals(
			mapOf(
				"lmc/broken" to listOf(CompileError("lmc/broken/B.lmc", 1, ErrorKind.UNKNOWN_VARIABLE, listOf("x"))),
				"lmc/good" to emptyList(),
				"lmc/settings" to listOf(CompileError("lmc/settings/F.lmc", 1, ErrorKind.UNKNOWN_VARIABLE, listOf("y"))),
				"lmc/large" to listOf(
					CompileError("lmc/large/G.lmc", 1, ErrorKind.TOP_LEVEL_TOO_LARGE),
					CompileError("lmc/large/H.lmc", 1, ErrorKind.UNKNOWN_VARIABLE, listOf("z")),
				),
			),
			errors,
		)
		assertEquals(listOf("C", "D"), registeredScripts('A'..'I'))
		kit.vm.confirm()
		for (name in listOf("C", "D")) kit.vm.invokeStatic(name, "main()I")
		assertEquals(listOf("say c", "say d"), kit.commands)
	}

	/** 1 文字の [names] のうち、VM に登録されているもの。 */
	private fun registeredScripts(names: Iterable<Char>): List<String> =
		names.map { "$it" }.filter { kit.vm.findClass(it) != null }
}

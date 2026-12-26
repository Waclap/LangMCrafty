// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class CompilerDependencyTest {
	@Test
	fun `コンパイラのソースは Minecraft に依存しない`() {
		val sources = File("src/main/kotlin/net/waclap/langmc/compiler").walk().filter { it.isFile }.toList()
		// ディレクトリが無いとき、walk は何も返さない。
		assertContains(sources.map { it.name }, "Compiler.kt")
		val violations = sources
			.flatMap { file -> forbiddenImports(file.readText()).map { "${file.invariantSeparatorsPath}: $it" } }
			.sorted()

		assertEquals("", violations.joinToString("\n"), "コンパイラのソースに、禁止した import があります")
	}

	@Test
	fun `禁止した import だけを検出する`() {
		val source = """
			package net.waclap.langmc.compiler

			import net.minecraft.resources.Identifier
			import net.fabricmc.api.ModInitializer as Initializer
			  import com.mojang.brigadier.*
			import net.waclap.mcvm.interpreter.Mcvm
			import net.minecraftforge.Example
			import kotlin.math.max

			// import net.minecraft.Commented
			val name = "net.minecraft.Text"
		""".trimIndent()

		assertEquals(
			listOf(
				"import net.minecraft.resources.Identifier",
				"import net.fabricmc.api.ModInitializer as Initializer",
				"import com.mojang.brigadier.*",
			),
			forbiddenImports(source),
		)
	}

	private fun forbiddenImports(source: String): List<String> =
		source.lines().map(String::trim).filter(FORBIDDEN_IMPORT::containsMatchIn)

	private companion object {
		val FORBIDDEN_IMPORT = Regex("""^import\s+(net\.minecraft|net\.fabricmc|com\.mojang)\.""")
	}
}

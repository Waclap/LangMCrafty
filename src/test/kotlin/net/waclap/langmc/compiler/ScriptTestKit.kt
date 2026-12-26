// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import com.google.gson.JsonParser
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmCommandExecutor
import net.waclap.mcvm.interpreter.McvmRuntimeException

/** 実行時の警告。 */
data class Warning(val path: String, val line: Int, val message: String)

/** 言語ファイルの名前と、その中のキーと文言。 */
val languages: Map<String, Map<String, String>> =
	File("src/main/resources/assets/langmc/lang").listFiles().orEmpty().associate { file ->
		file.name to JsonParser.parseString(file.readText()).asJsonObject.asMap().mapValues { it.value.asString }
	}

private val PLACEHOLDER = Regex("""%(?:(\d+)\$)?s""")

/** [text] の `%s` と `%1$s` が使う値の番号。1 から数える。 */
fun placeholderNumbers(text: String): Set<Int> {
	var next = 1
	return PLACEHOLDER.findAll(text.replace("%%", ""))
		.map { it.groupValues[1].toIntOrNull() ?: next++ }
		.toSet()
}

/** ソースを `Test.lmc` としてコンパイルして実行し、実行したコマンド、表示、警告を記録する。 */
class ScriptTestKit {
	val commands = mutableListOf<String>()
	val printed = mutableListOf<String>()
	val warnings = mutableListOf<Warning>()

	val vm: Mcvm = Mcvm.create().apply {
		commandExecutor = McvmCommandExecutor { command ->
			commands += command
			1
		}
	}

	val compiler = Compiler(
		vm,
		CompilerHost(
			commandExists = { true },
			findCommandError = { null },
			print = { printed += it },
			warn = { path, line, message -> warnings += Warning(path, line, message) },
		),
	)

	/** [source] をコンパイルし、[run] で実行できる状態にする。 */
	fun load(source: String) {
		assertEquals(CompileResult.Success, compile(source))
		vm.confirm()
	}

	fun run() = vm.invokeStatic(CLASS_NAME, "main()")

	/** 実行が例外で止まることを確かめ、その例外を返す。 */
	fun runError(): ScriptError = compiler.describe(assertFailsWith<McvmRuntimeException> { run() })

	/** [source] のコンパイルが失敗し、すべての言語の文言がエラーの値を過不足なく使うことを確かめ、エラーを返す。 */
	fun compileErrors(source: String): List<CompileError> =
		assertIs<CompileResult.Failure>(compile(source)).errors.onEach { error ->
			for ((file, texts) in languages) {
				val text = texts.getValue(error.kind.translationKey)
				assertEquals((1..error.args.size).toSet(), placeholderNumbers(text), "$file の ${error.kind}")
			}
		}

	private fun compile(source: String): CompileResult =
		compiler.compile(SourceFile(CLASS_NAME, "Test.lmc", source))

	companion object {
		const val CLASS_NAME = "Test"
	}
}

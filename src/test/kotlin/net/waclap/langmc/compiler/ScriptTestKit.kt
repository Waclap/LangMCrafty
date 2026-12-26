// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import com.google.gson.JsonParser
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import net.waclap.mcvm.interpreter.BuiltinExceptionKind
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmCommandException
import net.waclap.mcvm.interpreter.McvmCommandExecutor
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.interpreter.throwException
import net.waclap.mcvm.memory.pushDouble
import net.waclap.mcvm.memory.pushFloat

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

/** `§` を `$` に置き換える。Kotlin の埋め込みと区別するため、テストのソースでは `$` の代わりに `§` と書く。 */
fun String.withDollars(): String = replace('§', '$')

/** [ScriptTestKit] で失敗するコマンドと、`runOrThrow` で実行したときの例外のメッセージ。 */
val COMMAND_FAILURES = mapOf(
	"fail" to "command failed: fail: nothing changed",
	"invalid" to "unknown command: invalid",
)

/**
 * ソースを `Test.lmc` としてコンパイルして実行し、実行したコマンド、表示、警告を記録する。
 *
 * コマンドの結果は、最初の語で決まる。`execute if` があれば、その次の語を使う。
 * - `return 5`: 結果は 5。
 * - `fail`: 対象が見つからないときのように、実行時に失敗する。
 * - `invalid`: 構文の間違いか権限の不足で、実行できない。
 * - `crash`: コマンドの失敗ではない例外が起きる。
 * - ほかの語: 結果は 1。
 *
 * コンパイル時のコマンドの検査は、[commandExists] と [findCommandError] で決める。省略すると、すべて正しいとみなす。
 */
class ScriptTestKit(
	commandExists: (name: String) -> Boolean = { true },
	findCommandError: (command: String) -> String? = { null },
	vm: Mcvm = Mcvm.create(),
) {
	val commands = mutableListOf<String>()
	val printed = mutableListOf<String>()
	val warnings = mutableListOf<Warning>()

	/** コマンド、表示、警告を、起きた順に並べたもの。 */
	val events = mutableListOf<String>()

	val vm: Mcvm = vm.apply {
		commandExecutor = McvmCommandExecutor { command ->
			commands += command
			events += command
			val words = command.removePrefix("execute if ").split(' ')
			when (words.first()) {
				"return" -> words[1].toInt()
				"fail" -> throw McvmCommandException("nothing changed")
				"invalid" -> throwException(BuiltinExceptionKind.COMMAND, "unknown command: $command")
				"crash" -> throwException(BuiltinExceptionKind.ARITHMETIC, "crashed")
				else -> 1
			}
		}
	}

	val compiler = Compiler(
		vm,
		CompilerHost(
			commandExists,
			findCommandError,
			print = {
				printed += it
				events += "print: $it"
			},
			warn = { path, line, message ->
				warnings += Warning(path, line, message)
				events += "warn $path:$line: $message"
			},
		),
	)

	/** [source] をコンパイルし、[run] で実行できる状態にする。 */
	fun load(source: String, externalCommands: Set<String> = emptySet()) {
		assertEquals(CompileResult.Success, compile(source, externalCommands), source.take(1000))
		vm.confirm()
	}

	/** `args` に [arguments] を渡して実行し、戻り値を返す。 */
	fun run(vararg arguments: Any): Int {
		val types = arguments.map { argument ->
			when (argument) {
				is String -> Type.STRING.also { vm.pushString(argument) }
				is Int -> Type.INT.also { vm.pushInt(argument) }
				is Long -> Type.LONG.also { vm.pushLong(argument) }
				is Float -> Type.FLOAT.also { vm.pushFloat(argument) }
				is Double -> Type.DOUBLE.also { vm.pushDouble(argument) }
				is Boolean -> Type.BOOL.also { vm.pushInt(if (argument) 1 else 0) }
				else -> error("Unknown argument: $argument")
			}
		}
		vm.invokeStatic(CLASS_NAME, "main(${types.joinToString(";") { it.signature }})I")
		return vm.popInt()
	}

	/** 実行が例外で止まることを確かめ、その例外を返す。 */
	fun runError(vararg arguments: Any): ScriptError =
		compiler.describe(assertFailsWith<McvmRuntimeException> { run(*arguments) })

	/** [source] のコンパイルが失敗し、すべての言語の文言がエラーの値を過不足なく使うことを確かめ、エラーを返す。 */
	fun compileErrors(source: String, className: String = CLASS_NAME): List<CompileError> =
		assertIs<CompileResult.Failure>(compile(SourceFile(className, "Test.lmc", source))).errors.onEach { error ->
			for ((file, texts) in languages) {
				val text = texts.getValue(error.kind.translationKey)
				assertEquals((1..error.args.size).toSet(), placeholderNumbers(text), "$file の ${error.kind}")
			}
		}

	fun compile(source: String, externalCommands: Set<String> = emptySet()): CompileResult =
		compile(SourceFile(CLASS_NAME, "Test.lmc", source, externalCommands))

	fun compile(source: SourceFile): CompileResult = compiler.compile(compiler.parse(source))

	companion object {
		const val CLASS_NAME = "Test"
	}
}

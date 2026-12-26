// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import net.waclap.mcvm.interpreter.Mcvm

/**
 * コンパイルするファイル。
 *
 * @property className VM に登録するクラス名。
 * @property path エラーの表示に使うパス。
 */
class SourceFile(val className: String, val path: String, val text: String)

/**
 * コンパイルと実行に必要で、Minecraft が無いとできない処理。
 *
 * @property commandExists 行頭の語が、コマンドとして存在するか。
 * @property findCommandError 固定のコマンドの構文と権限を調べ、間違いの内容を返す。正しければ null。
 * @property print `print` の出力先。
 * @property warn 実行時の警告の出力先。
 */
class CompilerHost(
	val commandExists: (name: String) -> Boolean,
	val findCommandError: (command: String) -> String?,
	val print: (text: String) -> Unit,
	val warn: (path: String, line: Int, message: String) -> Unit,
)

/** コンパイルエラーの種類。文言は、言語ファイルの [translationKey] にある。 */
enum class ErrorKind {
	MIXED_INDENT,
	INCONSISTENT_INDENT,
	MISSING_CONTINUATION,
	UNSUPPORTED_LINE,
	UNSUPPORTED_EMBEDDING;

	val translationKey: String = "langmc.error.${name.lowercase()}"
}

/** [args] は、文言の `%s` に順に入れる値。 */
data class CompileError(val path: String, val line: Int, val kind: ErrorKind, val args: List<String> = emptyList())

sealed interface CompileResult {
	data object Success : CompileResult

	/** [errors] は 1 件以上で、行番号の順に並ぶ。 */
	data class Failure(val errors: List<CompileError>) : CompileResult
}

/** `.lmc` のファイルをコンパイルし、確定前の [vm] に登録する。1 つの [vm] に対して 1 つだけ作る。 */
class Compiler(private val vm: Mcvm, private val host: CompilerHost) {
	/**
	 * [source] を、トップレベルのコードを `main()` に持つクラスとして登録する。
	 *
	 * ソースに間違いがあるときは、何も登録しない。
	 */
	fun compile(source: SourceFile): CompileResult {
		val parser = Parser(source)
		val script = parser.parse()
		if (parser.errors.isNotEmpty()) return CompileResult.Failure(parser.errors)

		generate(vm, source.className, script)
		return CompileResult.Success
	}
}

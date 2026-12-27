// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.model.McvmFunction

/**
 * コンパイルするファイル。
 *
 * @property className VM に登録するクラス名。
 * @property path エラーの表示に使うパス。
 * @property externalCommands コンパイル時に調べないコマンドの名前。
 */
class SourceFile(
	val className: String,
	val path: String,
	val text: String,
	val externalCommands: Set<String> = emptySet(),
)

/** 構文解析を終えたファイル。[errors] は、構文エラー。 */
class ParsedScript internal constructor(
	val source: SourceFile,
	internal val script: Script,
	internal val errors: List<CompileError>,
) {
	/** `args` の引数。`args` が無いか、読み取れなければ空。 */
	val parameters: List<ScriptParameter> = script.parameters.map { parameter ->
		// 使えない型の引数は、構文木に残らない。
		val type = parameter.type?.let { findBuiltInType(it.name) } ?: Type.UNKNOWN
		ScriptParameter(parameter.name, type, parameter.default != null)
	}

	val hasErrors: Boolean
		get() = errors.isNotEmpty()
}

/**
 * まとめて止めるかどうかを決める、ファイルの集まり。
 *
 * @property path エラーに表示するパス。
 * @property isShared 共通側のプロジェクトなら true。
 * @property unknownScripts ファイルはあるが、読み取れないか重複していて、内容の分からないスクリプト名。空でなければ、[hasErrors] を true にする。
 * @property hasErrors コンパイルの前に見つかった間違いがあり、止めることが決まっているか。
 */
class SourceProject(
	val path: String,
	val isShared: Boolean,
	val scripts: List<ParsedScript>,
	val unknownScripts: Set<String> = emptySet(),
	val hasErrors: Boolean = false,
)

/** スクリプトを実行するときに値を渡す引数。 */
class ScriptParameter(val name: String, val type: Type, val hasDefault: Boolean)

/**
 * コンパイルと実行に必要で、Minecraft が無いとできない処理。
 *
 * @property commandExists 行頭の語が、コマンドとして存在するか。
 * @property findCommandError 固定のコマンドの構文と権限を調べ、間違いの内容を返す。正しければ null。空のコマンドも渡す。
 * @property findModifierError `execute` に続けて書く修飾の構文と権限を調べ、間違いの内容を返す。正しければ null。修飾は適用しない。
 * @property print `print` の出力先。
 * @property warn 実行時の警告の出力先。
 */
class CompilerHost(
	val commandExists: (name: String) -> Boolean,
	val findCommandError: (command: String) -> String?,
	val findModifierError: (modifiers: String) -> String?,
	val print: (text: String) -> Unit,
	val warn: (path: String, line: Int, message: String) -> Unit,
)

/** コンパイルエラーの種類。文言は、言語ファイルの [translationKey] にある。 */
enum class ErrorKind {
	MIXED_INDENT,
	INCONSISTENT_INDENT,
	MISSING_CONTINUATION,
	MISSING_BLOCK_COLON,
	BLOCK_ON_SAME_LINE,
	EMPTY_BLOCK,
	ELSE_WITHOUT_IF,
	MISSING_CASE,
	INVALID_WHEN_LINE,
	CASE_AFTER_ELSE,
	WRONG_CASE_SEPARATOR,
	WHEN_NOT_AT_LINE_END,
	JUMP_OUTSIDE_LOOP,
	SPACED_LABEL,
	UNKNOWN_LABEL,
	DUPLICATE_LABEL,
	UNSUPPORTED_LINE,
	UNSUPPORTED_SYNTAX,
	UNEXPECTED_TOKEN,
	UNEXPECTED_END,
	NESTING_TOO_DEEP,
	MISSING_ELSE_VALUE,
	MISSING_TERNARY_SPACE,
	INVALID_NUMBER,
	NUMBER_OUT_OF_RANGE,
	UNCLOSED_QUOTE,
	UNCLOSED_BRACKET,
	UNCLOSED_COMMENT,
	UNCLOSED_EMBEDDING,
	EMPTY_EMBEDDING,
	INVALID_ESCAPE,
	INVALID_CHAR,
	STRING_INDENT_MISMATCH,
	NESTED_FUNCTION,
	RESERVED_FUNCTION_NAME,
	DUPLICATE_FUNCTION,
	MISSING_RETURN,
	WRONG_RETURN_COUNT,
	UNKNOWN_FUNCTION,
	MISSING_DEFAULT_VALUE,
	PARAMETER_IN_DEFAULT_VALUE,
	MISSING_ARGUMENT,
	TOO_MANY_ARGUMENTS,
	UNKNOWN_ARGUMENT,
	DUPLICATE_ARGUMENT,
	NO_RETURN_VALUE,
	MULTIPLE_RETURN_VALUES,
	WRONG_VARIABLE_COUNT,
	TYPE_MISMATCH,
	INVALID_OPERAND,
	INVALID_OPERANDS,
	CHAINED_COMPARISON,
	INVALID_CAST,
	BRANCH_TYPE_MISMATCH,
	UNKNOWN_CLASS,
	INVALID_NAME,
	UNKNOWN_VARIABLE,
	TOP_LEVEL_VARIABLE,
	DUPLICATE_VARIABLE,
	UNASSIGNED_VARIABLE,
	READ_ONLY_VARIABLE,
	PARAMETER_ASSIGNMENT,
	INVALID_ASSIGNMENT_TARGET,
	MISSING_TYPE_AND_VALUE,
	MISSING_CONSTANT_VALUE,
	CONSTANT_ASSIGNMENT,
	NOT_CONSTANT,
	DIVISION_BY_ZERO,
	NEGATIVE_EXPONENT,
	CONSTANT_TEXT_TOO_LONG,
	INVALID_COMMAND,
	UNKNOWN_COMMAND,
	INVALID_MODIFIER,
	FUNCTION_TOO_LARGE,
	TOP_LEVEL_TOO_LARGE,
	TOO_MANY_SCRIPT_RESULTS,
	INVALID_SCRIPT_NAME,
	PACKAGE_MISMATCH,
	UNEXPECTED_PACKAGE,
	MISSING_PACKAGE,
	MISPLACED_HEADER,
	DUPLICATE_HEADER,
	UNSUPPORTED_ARGS_TYPE;

	val translationKey: String = "langmc.error.${name.lowercase()}"
}

/** [args] は、文言の `%s` に順に入れる値。 */
data class CompileError(val path: String, val line: Int, val kind: ErrorKind, val args: List<String> = emptyList())

/** [errors] は、渡したすべてのプロジェクトのエラー。プロジェクトごとに、ファイルの順、行番号の順に並ぶ。 */
class CompileResult(val errors: Map<SourceProject, List<CompileError>>)

/**
 * 実行時の例外。位置が分からないときは、[path] と [line] が null になる。
 *
 * @property kind 例外のクラス名。VM の組み込みの例外では、`mcvm.lang.` を除く。
 */
data class ScriptError(val kind: String, val message: String?, val path: String?, val line: Int?)

/** `.lmc` のファイルをコンパイルし、確定前の [vm] に登録する。1 つの [vm] に対して 1 つだけ作る。 */
class Compiler(private val vm: Mcvm, private val host: CompilerHost) {
	/** 登録した関数ごとの、行番号の対応表。 */
	private val lineTables = mutableMapOf<McvmFunction, LineTable>()

	init {
		registerRuntime(vm, host)
	}

	/** [source] を構文木にする。VM は変更しない。 */
	fun parse(source: SourceFile): ParsedScript {
		val parser = Parser(source)
		return ParsedScript(source, parser.parse(), parser.errors)
	}

	/**
	 * [projects] のすべてのファイルを調べ、構文エラーも含めて、見つかったエラーを返す。
	 *
	 * [SourceProject.hasErrors] が false で、エラーが 1 件も無いプロジェクトのファイルだけを、VM に登録する。ファイルごとに、
	 * トップレベルのコードを `main(<args の型>)I` に持つクラスになる。デフォルト値のある引数があれば、後ろから省略できる数ごとに、
	 * 短い引数の `main` も登録する。
	 *
	 * 登録は取り消せないので、1 回だけ呼ぶ。スクリプト名は、すべてのプロジェクトを通して重複しないようにする。
	 */
	fun compile(projects: List<SourceProject>): CompileResult {
		val checked = projects.associateWith { project -> project.scripts.map(::check) }
		val running = checked.filter { (project, files) -> !project.hasErrors && files.all { it.errors.isEmpty() } }.values.flatten()
		val classes = running.map { vm.createClass(it.source.className) }
		for ((file, scriptClass) in running.zip(classes)) lineTables += generate(scriptClass, file.source, file.functions)
		return CompileResult(checked.mapValues { (_, files) -> files.flatMap { it.errors } })
	}

	/** 検査を終えたファイル。[errors] が空でなければ、[functions] は出力できない。 */
	private class CheckedFile(val source: SourceFile, val functions: List<CheckedFunction>, val errors: List<CompileError>)

	private fun check(script: ParsedScript): CheckedFile {
		val source = script.source
		val checker = Checker(source, host)
		val functions = checker.check(script.script)
		// 1 つの行の複数の場所で同じ間違いが見つかったときは、1 件にまとめる。
		val errors = (script.errors + checker.errors).distinct().sortedBy { it.line }
		return CheckedFile(source, functions, errors.ifEmpty { findSizeErrors(source, functions) })
	}

	/** [functions] のうち、大きすぎて実行できない関数のエラー。 */
	private fun findSizeErrors(source: SourceFile, functions: List<CheckedFunction>): List<CompileError> {
		// デフォルト値を計算する関数の名前は、`関数名:引数名`。これだけが大きすぎるときも、元の関数の行のエラーにする。
		val largeNames = findTooLarge(vm.config, source, functions).map { it.function.name.substringBefore(':') }.toSet()
		// 省略できる引数の数ごとの `main` も、1 件にまとめる。
		return functions.filter { it.function.name in largeNames }
			.distinctBy { it.function.name }
			.map { sizeError(source, it) }
			.sortedBy { it.line }
	}

	private fun sizeError(source: SourceFile, large: CheckedFunction): CompileError {
		val name = large.function.name
		return if (name == "main") {
			CompileError(source.path, large.line, ErrorKind.TOP_LEVEL_TOO_LARGE)
		} else {
			CompileError(source.path, large.line, ErrorKind.FUNCTION_TOO_LARGE, listOf(name))
		}
	}

	/** 実行を止めた [exception] の内容と、起きた行を返す。命令数の上限による例外は渡さない。 */
	fun describe(exception: McvmRuntimeException): ScriptError {
		val lines = lineTables[exception.originFunction]
		return ScriptError(
			// クラス名が無いのは、呼び出す関数の指定が正しくないときなど、例外のオブジェクトが無い場合だけ。
			exception.exceptionClassName?.removePrefix("mcvm.lang.") ?: "McvmRuntimeException",
			if (exception.exception == null) exception.message else exception.exceptionMessage,
			lines?.path,
			lines?.lineAt(exception.originPc),
		)
	}
}

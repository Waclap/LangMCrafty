// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import net.waclap.mcvm.interpreter.BuiltinExceptionKind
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
	TRY_WITHOUT_CATCH,
	CATCH_WITHOUT_TRY,
	CATCH_AFTER_FINALLY,
	MISSING_CASE,
	INVALID_WHEN_LINE,
	CASE_AFTER_ELSE,
	WRONG_CASE_SEPARATOR,
	WHEN_NOT_AT_LINE_END,
	INVALID_CLASS_LINE,
	MULTIPLE_CLASSES,
	MULTIPLE_INITS,
	MISPLACED_INIT,
	DUPLICATE_MEMBER,
	DUPLICATE_MODIFIER,
	CONFLICTING_MODIFIERS,
	MISPLACED_MODIFIER,
	INVALID_ACCESSOR,
	INVALID_DATA_MEMBER,
	MISSING_ENTRY_END,
	ENUM_TYPE_PARAMETERS,
	JUMP_OUTSIDE_LOOP,
	SPACED_LABEL,
	UNKNOWN_LABEL,
	JUMP_OUT_OF_FINALLY,
	DUPLICATE_LABEL,
	UNSUPPORTED_LINE,
	UNSUPPORTED_SYNTAX,
	UNEXPECTED_TOKEN,
	UNEXPECTED_END,
	NESTING_TOO_DEEP,
	MISSING_ELSE_VALUE,
	MISSING_ENUM_CASES,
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
	AMBIGUOUS_FUNCTION,
	NO_MATCHING_FUNCTION,
	NULLABLE_RECEIVER,
	INTERFACE_EXTENSION,
	MISPLACED_EXTENSION_PROPERTY,
	STORED_EXTENSION_PROPERTY,
	MISSING_PROPERTY_TYPE,
	MISSING_ACCESSOR,
	DUPLICATE_EXTENSION_PROPERTY,
	AMBIGUOUS_EXTENSION_PROPERTY,
	INVALID_INFIX,
	MISSING_FUNCTION_MODIFIER,
	UNKNOWN_OPERATOR_FUNCTION,
	INVALID_OPERATOR_SIGNATURE,
	INVALID_EQUALS_OPERATOR,
	INVALID_LITERAL,
	MISSING_DEFAULT_VALUE,
	MISSING_PREPOSITION_DEFAULT,
	DUPLICATE_PREPOSITION,
	PARAMETER_IN_DEFAULT_VALUE,
	MISSING_ARGUMENT,
	TOO_MANY_ARGUMENTS,
	UNKNOWN_ARGUMENT,
	UNKNOWN_PREPOSITION,
	DUPLICATE_ARGUMENT,
	NO_RETURN_VALUE,
	MULTIPLE_RETURN_VALUES,
	WRONG_VARIABLE_COUNT,
	NOT_DESTRUCTURABLE,
	MISSING_DESTRUCTURE_PARENTHESES,
	TYPE_MISMATCH,
	INVALID_OPERAND,
	INVALID_OPERANDS,
	EMPTY_INDEX,
	CHAINED_COMPARISON,
	INVALID_CAST,
	BRANCH_TYPE_MISMATCH,
	NULLABLE_PRIMITIVE,
	UNKNOWN_NULL_TYPE,
	NULLABLE_VALUE,
	MISSING_NULL_VALUE,
	INVALID_TYPE_CHECK,
	UNKNOWN_CLASS,
	UNKNOWN_PACKAGE,
	AMBIGUOUS_CLASS,
	DUPLICATE_IMPORT,
	UNKNOWN_MEMBER,
	MISSING_CLASS_DEFINITION,
	CLASS_NOT_OPEN,
	MULTIPLE_PARENTS,
	INVALID_PARENT,
	EXTENDS_NOT_ALLOWED,
	CIRCULAR_INHERITANCE,
	EXCEPTION_INTERFACE,
	EXCEPTION_AS_TEXT,
	EXCEPTION_COMPONENT,
	INVALID_CATCH_TYPE,
	UNREACHABLE_CATCH,
	INHERITED_NAME,
	MISSING_SUPER_CALL,
	MISPLACED_SUPER_CALL,
	MISSING_OVERRIDE,
	MISSING_MODIFIER,
	NOTHING_TO_OVERRIDE,
	OVERRIDE_NOT_OPEN,
	OVERRIDE_MISMATCH,
	OVERRIDE_DEFAULT_VALUE,
	ENUM_OVERRIDE,
	NARROWER_ACCESS,
	ABSTRACT_INSTANCE,
	ENUM_INSTANCE,
	NOT_IMPLEMENTED,
	ABSTRACT_IN_CONCRETE_CLASS,
	UNEXPECTED_BODY,
	MISSING_BODY,
	ABSTRACT_SUPER_CALL,
	ABSTRACT_STATIC_CALL,
	NATIVE_IN_SCRIPT,
	MISSING_NATIVE,
	INSTANCE_IN_STATIC,
	INVALID_INSTANCE,
	MISSING_CLASS_NAME,
	STATIC_THROUGH_INSTANCE,
	INACCESSIBLE_CLASS,
	INACCESSIBLE_MEMBER,
	UNKNOWN_FIELD_TYPE,
	MISSING_FIELD_VALUE,
	UNASSIGNED_FIELD,
	USE_BEFORE_ASSIGNED,
	SHARED_USES_WORLD,
	PROJECT_STOPPED,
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
	CIRCULAR_CONSTANT,
	INVALID_CONSTANT_TYPE,
	AMBIGUOUS_CONSTANT,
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

/**
 * [errors] は、渡したすべてのプロジェクトのエラー。プロジェクトごとに、ファイルの順、行番号の順に並ぶ。
 *
 * [libraryErrors] は、標準クラスのエラー。mod に間違いが無ければ空。
 */
class CompileResult(val errors: Map<SourceProject, List<CompileError>>, val libraryErrors: List<CompileError>)

/**
 * 実行時の例外。位置が分からないときは、[path] と [line] が null になる。
 *
 * @property kind パッケージを除いた、例外のクラス名。
 * @property message 例外のメッセージ。空なら null。
 */
data class ScriptError(val kind: String, val message: String?, val path: String?, val line: Int?)

/** `.lmc` のファイルをコンパイルし、確定前の [vm] に登録する。1 つの [vm] に対して 1 つだけ作る。 */
class Compiler internal constructor(
	private val vm: Mcvm,
	private val host: CompilerHost,
	private val library: StandardLibrary,
) {
	constructor(vm: Mcvm, host: CompilerHost) : this(vm, host, STANDARD_LIBRARY)

	/** 登録した関数ごとの、行番号の対応表。 */
	private val lineTables = mutableMapOf<McvmFunction, LineTable>()

	init {
		registerRuntime(vm, host)
	}

	/** [className] が、標準クラスか VM のクラスの名前で、スクリプト名には使えないか。[compile] より前に使う。 */
	fun isReserved(className: String): Boolean =
		vm.findClass(className) != null || isStandardException(className) || library.sources.any { it.className == className }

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
		val libraryProject = SourceProject("langmc/library", isShared = true, library.sources.map(::parse))
		val table = ClassTable(listOf(libraryProject) + projects, createStandardExceptions(libraryProject))
		val scopes = table.files.map { (script, file) -> FileScope(table, script, file) }
		// ほかのファイルの `main` も呼び出せるように、すべてのファイルの宣言を調べてから、中身を調べる。
		val parentsFirst = resolveParents(scopes)
		val declarations = parentsFirst.associateWith { scope ->
			ClassChecker(scope, library.natives.keys.takeIf { scope.file.project == libraryProject }).check()
		}
		val createChecker = { scope: FileScope, declared: Declarations -> Checker(scope, declared, host) }
		evaluateConstants(declarations, createChecker)
		inferFieldTypes(declarations, createChecker)
		val implementationCheckers = declarations.mapValues { (scope, declared) -> ImplementationChecker(scope, declared) }
		for (checker in implementationCheckers.values) checker.check()
		val checkedFiles = scopes.associateWith { Checker(it, declarations.getValue(it), host).check() }
			.map { (scope, functions) -> createCheckedFile(scope, functions) }
		for (scope in parentsFirst) scope.file.indexFields()
		val files = checkSizes(checkedFiles).associateBy { it.symbol }
		val filesByProject = files.values.groupBy { it.project }
		val checked = (listOf(libraryProject) + projects).associateWith { filesByProject[it].orEmpty() }

		val scopeOf = scopes.associateBy { it.file }
		val causes = findStopCauses(checked)
		val running = parentsFirst.map { files.getValue(it.file) }.filter { it.project !in causes }
		val classes = running.map { file ->
			val symbol = file.symbol
			vm.createClass(symbol.vmName, symbol.parent?.let { vm.findClass(it.vmName) }, symbol.staticFields.size, symbol.storedFields.size)
		}
		for ((file, scriptClass) in running.zip(classes)) {
			val scope = scopeOf.getValue(file.symbol)
			for ((_, function) in declarations.getValue(scope).functions) {
				if (function.isNative) scriptClass.createNativeFun(function.signature).setProcess(library.natives.getValue(function.nativeKey))
			}
			val bridges = implementationCheckers.getValue(scope).createBridges()
			lineTables += generate(scriptClass, file.source, file.functions, bridges)
		}
		val errors = checked.mapValues { (project, files) ->
			val isStoppedByOther = causes.getOrDefault(project, project) != project
			files.flatMap { file -> if (isStoppedByOther) findStoppedUse(file, causes) else file.errors }
		}
		return CompileResult(errors - libraryProject, errors[libraryProject].orEmpty())
	}

	/**
	 * 止めるプロジェクトと、その原因の、最初にエラーがあったプロジェクト。
	 *
	 * エラーのあるプロジェクトと、そのクラスを使うプロジェクトを、間に別のプロジェクトを挟む場合も含めて止める。
	 */
	private fun findStopCauses(checked: Map<SourceProject, List<CheckedFile>>): Map<SourceProject, SourceProject> {
		val users = mutableMapOf<SourceProject, MutableSet<SourceProject>>()
		// 原因が複数あるときも、渡された順によらず同じ結果になるように、パスの順に調べる。
		for (project in checked.keys.sortedBy { it.path }) {
			for (use in checked.getValue(project).flatMap { it.uses }) users.getOrPut(use.symbol.project, ::mutableSetOf) += project
		}
		val broken = checked.filter { (project, files) -> project.hasErrors || files.any { it.errors.isNotEmpty() } }.keys
		val causes = broken.associateWith { it }.toMutableMap()
		val queue = ArrayDeque(broken.sortedBy { it.path })
		while (queue.isNotEmpty()) {
			val stopped = queue.removeFirst()
			for (user in users[stopped].orEmpty()) {
				if (user in causes) continue
				causes[user] = causes.getValue(stopped)
				queue += user
			}
		}
		return causes
	}

	/** [file] が、ほかの止めるプロジェクトのクラスを使っていれば、最初の 1 か所のエラー。 */
	private fun findStoppedUse(file: CheckedFile, causes: Map<SourceProject, SourceProject>): List<CompileError> {
		val use = file.uses.filter { it.symbol.project != file.project && it.symbol.project in causes }.minByOrNull { it.line }
			?: return emptyList()
		val cause = causes.getValue(use.symbol.project)
		return listOf(CompileError(file.source.path, use.line, ErrorKind.PROJECT_STOPPED, listOf(use.symbol.name, cause.path)))
	}

	/** 検査を終えたファイル。[errors] が空でなければ、[functions] は出力できない。 */
	private class CheckedFile(
		val symbol: ClassSymbol,
		val source: SourceFile,
		val uses: List<ClassUse>,
		val functions: List<CheckedFunction>,
		val errors: List<CompileError>,
	) {
		val project: SourceProject
			get() = symbol.project
	}

	/** [scope] のファイルの結果。すべてのファイルの中身を調べた後に使う。 */
	private fun createCheckedFile(scope: FileScope, functions: List<CheckedFunction>): CheckedFile {
		// 1 つの行の複数の場所で同じ間違いが見つかったときは、1 件にまとめる。
		val errors = (scope.script.errors + scope.findRemainingErrors()).distinct().sortedBy { it.line }
		return CheckedFile(scope.file, scope.script.source, scope.uses, functions, errors)
	}

	/** 間違いの無いファイルに、大きすぎて実行できない関数のエラーを加える。 */
	private fun checkSizes(files: List<CheckedFile>): List<CheckedFile> {
		val users = mutableMapOf<ClassSymbol, MutableList<ClassSymbol>>()
		for (file in files) for (use in file.uses) users.getOrPut(use.symbol, ::mutableListOf) += file.symbol
		// ほかのファイルの間違いのために調べられなかった式は、出力できない。使っているクラスが使うクラスの間違いも影響する。
		val broken = files.filter { it.errors.isNotEmpty() }.map { it.symbol }.toMutableSet()
		broken += users.keys.filter { it.main == null && !it.isBuiltIn }
		val queue = ArrayDeque(broken)
		while (queue.isNotEmpty()) {
			for (user in users[queue.removeFirst()].orEmpty()) if (broken.add(user)) queue += user
		}
		return files.map { file ->
			if (file.symbol in broken) return@map file
			CheckedFile(file.symbol, file.source, file.uses, file.functions, findSizeErrors(file.source, file.functions))
		}
	}

	/** [functions] のうち、大きすぎて実行できない関数のエラー。 */
	private fun findSizeErrors(source: SourceFile, functions: List<CheckedFunction>): List<CompileError> {
		// デフォルト値を計算する関数や、省略できる引数の数ごとの `main` だけが大きすぎるときも、元の関数の行の 1 件のエラーにまとめる。
		return findTooLarge(vm.config, source, functions).groupBy { it.source }.map { (original, large) ->
			// 本体の無い関数は、デフォルト値の行で報告する。
			sizeError(source, original, functions.find { it.function == original }?.line ?: large.first().line)
		}.sortedBy { it.line }
	}

	private fun sizeError(source: SourceFile, large: Function, line: Int): CompileError {
		val name = large.sourceName
		return if (name == "main") {
			CompileError(source.path, line, ErrorKind.TOP_LEVEL_TOO_LARGE)
		} else {
			CompileError(source.path, line, ErrorKind.FUNCTION_TOO_LARGE, listOf(name))
		}
	}

	/** 実行を止めた [exception] の内容と、起きた行を返す。命令数の上限による例外は渡さない。 */
	fun describe(exception: McvmRuntimeException): ScriptError {
		val lines = lineTables[exception.originFunction]
		// クラス名が無いのは、呼び出す関数の指定が正しくないときなど、例外のオブジェクトが無い場合だけ。
		val className = exception.exceptionClassName ?: "McvmRuntimeException"
		val message = if (exception.exception == null) exception.message else exception.exceptionMessage
		val isInitializationFailure = className == BuiltinExceptionKind.CLASS_INIT.className
		return ScriptError(
			className.substringAfterLast('.'),
			(if (isInitializationFailure) message?.let(::removeCausePackage) else message)?.ifEmpty { null },
			lines?.path,
			lines?.lineAt(exception.originPc),
		)
	}
}

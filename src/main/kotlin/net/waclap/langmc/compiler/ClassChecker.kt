// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/**
 * 1 つのファイルの宣言を調べた結果。
 *
 * @property functions `fun` の宣言と、その関数。書かれた順に並ぶ。
 * @property callableFunctions 名前だけで呼び出せる関数。間違いがあって呼び出し方が分からないものは null。
 */
internal class Declarations(
	val main: Function,
	val functions: List<Pair<FunctionDeclaration, Function>>,
	val callableFunctions: Map<String, Function?>,
)

/** [scope] のファイルの宣言を調べ、ほかのファイルからも使えるようにする。関数の中身は [Checker] が調べる。 */
internal class ClassChecker(private val scope: FileScope) {
	private val functions = mutableMapOf<String, Function?>()

	fun check(): Declarations {
		val script = scope.script.script
		checkPackage(script.packageDeclaration)
		val declared = script.functions.map { it to declareFunction(it) }
		val main = createFunction("main", script.parameters, listOf(Type.INT))
		val isCallable = checkParameters(script.parameters)
		scope.file.main = main.takeIf { isCallable && !scope.file.hasUnknownMembers }
		return Declarations(main, declared, functions)
	}

	/** スクリプト名が名前の規則に合い、[declaration] がフォルダの構成と一致することを確かめる。 */
	private fun checkPackage(declaration: PackageDeclaration?) {
		val names = scope.script.source.className.split('.')
		for (name in names) {
			if (!isValidName(name)) scope.report(1, ErrorKind.INVALID_SCRIPT_NAME, name)
		}
		val folders = names.dropLast(1)
		val expected = folders.joinToString(".")
		when {
			folders.isEmpty() -> if (declaration != null) scope.report(declaration.line, ErrorKind.UNEXPECTED_PACKAGE)
			// フォルダの名前を直すと、正しい `package` も変わる。
			!folders.all(::isValidName) -> {}
			declaration == null -> scope.report(1, ErrorKind.MISSING_PACKAGE, expected)
			declaration.name != null && declaration.name != expected ->
				scope.report(declaration.line, ErrorKind.PACKAGE_MISMATCH, expected)
		}
	}

	/** [declaration] の引数と戻り値の型を決め、名前で呼び出せるようにする。 */
	private fun declareFunction(declaration: FunctionDeclaration): Function {
		val header = declaration.header
		val returnTypes = header.returnTypes?.map(scope::resolveType) ?: listOf(Type.UNKNOWN)
		val function = createFunction(header.name.orEmpty(), header.parameters, returnTypes)
		// どの名前のつもりか分からないので、どれを呼び出してもエラーを追加しない。
		for (name in header.otherNames) functions.putIfAbsent(name, null)
		val name = header.name ?: return function
		val isReserved = name == "main" || name in STANDARD_FUNCTIONS
		val isDuplicate = name in functions
		if (isReserved) {
			scope.report(declaration.line, ErrorKind.RESERVED_FUNCTION_NAME, name)
		} else if (isDuplicate) {
			scope.report(declaration.line, ErrorKind.DUPLICATE_FUNCTION, name)
		}
		val hasValidParameters = checkParameters(header.parameters)
		// どの定義や引数のつもりか分からないときは、呼び出しの間違いを報告しない。
		val isUnknown = isReserved || isDuplicate || Type.UNKNOWN in function.returnTypes || !hasValidParameters
		functions[name] = if (isUnknown) null else function
		return function
	}

	/** [parameters] に値を渡す方法が決まれば true。デフォルト値の無い引数が、デフォルト値のある引数より後にあれば報告する。 */
	private fun checkParameters(parameters: List<Parameter>): Boolean {
		val required = parameters.dropWhile { it.default == null }.find { it.default == null }
			// 名前の重複は、引数を変数として宣言するときに報告する。
			?: return parameters.distinctBy { it.name }.size == parameters.size
		scope.report(required.line, ErrorKind.MISSING_DEFAULT_VALUE, required.name)
		return false
	}

	private fun createFunction(name: String, declarations: List<Parameter>, returnTypes: List<Type>): Function {
		val parameters = declarations.map { parameter ->
			val type = scope.resolveType(parameter.type)
			// `:` は言語の名前に使えないので、スクリプトの関数と重ならない。
			val default = parameter.default?.let { Function(scope.file, "$name:${parameter.name}", emptyList(), listOf(type)) }
			FunctionParameter(parameter.name, type, default)
		}
		return Function(scope.file, name, parameters, returnTypes)
	}
}

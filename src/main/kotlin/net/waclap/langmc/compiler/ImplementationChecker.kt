// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/**
 * [scope] のクラスに、抽象メソッドとインターフェースの実装がそろっていることを確かめる。
 *
 * すべてのファイルの宣言を調べ、フィールドの型を決めた後に使う。メソッドの上書きの間違いは、[ClassChecker] が調べる。
 */
internal class ImplementationChecker(private val scope: FileScope, private val declarations: Declarations) {
	private val file = scope.file

	fun check() {
		val definition = scope.script.script.classDeclaration ?: return
		if (file.kind == ClassKind.INTERFACE) return
		// 名前の重複は報告済みなので、最初の宣言だけを調べる。
		declarations.fields.distinctBy { it.symbol.name }.forEach(::checkProperty)
		if (file.hasUnknownMembers) return
		checkStaticImplemented(definition.line)
		if (!file.isAbstract) checkImplemented(definition.line)
	}

	/** このクラスに登録するブリッジ関数。このファイルに間違いが無いときだけ使う。 */
	fun createBridges(): List<BridgeFunction> {
		val definition = scope.script.script.classDeclaration ?: return emptyList()
		if (file.kind == ClassKind.INTERFACE) return emptyList()
		val functions = declarations.functions.map { (declaration, function) -> declaration.line to function } +
			declarations.generated.map { definition.line to it.function }
		val own = functions.filter { (_, function) -> function.kind == FunctionKind.VIRTUAL && !function.isAbstract }
			.flatMap { (line, function) ->
				val originals = file.lineage.drop(1).flatMap { it.functions[function.name].orEmpty() }
					.filter { it.access != Access.PRIVATE && it hasSameParameters function }
				createBridges(line, function, originals)
			}
		// 継承した関数がインターフェースを実装していることは、継承した関数のクラスでは分からない。
		val inherited = file.interfaces.flatMap { it.knownFunctions }.groupBy(::findImplementation).flatMap { (function, originals) ->
			if (function == null || function.owner == file) return@flatMap emptyList()
			createBridges(definition.line, function, originals.filter { function implements it }.asSequence())
		}
		return own + inherited
	}

	/** [originals] のうち、[target] とシグネチャが違うもののブリッジ関数。 */
	private fun createBridges(line: Int, target: Function, originals: Sequence<Function>): List<BridgeFunction> =
		originals.map { it.signature }.distinct().filter { it != target.signature }.map { BridgeFunction(line, it, target) }.toList()

	/** [field] が、インターフェースのプロパティを正しく実装していることを確かめる。 */
	private fun checkProperty(field: DeclaredField) {
		val (declaration, symbol, getter) = field
		val line = declaration.line
		val name = symbol.name
		// プロパティと同じ名前の要素は、報告済み。
		if (symbol.isEnumEntry) return
		val originals = file.allInterfaces.mapNotNull { it.fields[name] }.toList()
		// データクラスの定義フィールドと、列挙型の `name` と `ordinal` は、`override` と `get` を書かなくても実装になる。
		if (symbol in file.components || symbol in declarations.enumFields) return checkPropertyType(line, symbol, originals)
		val isOverride = Modifier.OVERRIDE in declaration.modifiers
		// `override` の付いた `var` は、報告済み。
		if (isOverride && !symbol.isReadOnly) return
		// 親クラスのフィールドと同じ名前は、`override` を付けても使えないので、報告済み。
		if (file.superclasses.drop(1).any { name in it.fields }) return
		val original = originals.firstOrNull()
		if (original == null) {
			if (isOverride && !file.hasUnknownInheritance) scope.report(line, ErrorKind.NOTHING_TO_OVERRIDE, name)
			return
		}
		// `override` を付けても実装できないので、先に調べる。
		if (symbol.isStatic) {
			return scope.report(line, ErrorKind.MISPLACED_MODIFIER, Modifier.STATIC.keyword, declaration.kind.keyword)
		}
		if (!isOverride) return scope.report(line, ErrorKind.MISSING_OVERRIDE, name, original.owner.name)
		if (getter == null) return scope.report(line, ErrorKind.NOT_IMPLEMENTED, name, original.owner.name)
		if (symbol.access != Access.PUBLIC) scope.report(line, ErrorKind.NARROWER_ACCESS, name, Access.PUBLIC.name.lowercase())
		checkPropertyType(line, symbol, originals)
	}

	/** [line] の行で宣言された [symbol] の型が、実装するプロパティ [originals] と同じであることを確かめる。 */
	private fun checkPropertyType(line: Int, symbol: FieldSymbol, originals: List<FieldSymbol>) {
		val name = symbol.name
		originals.find { it.type != symbol.type && it.type != Type.UNKNOWN && symbol.type != Type.UNKNOWN }
			?.let { scope.report(line, ErrorKind.OVERRIDE_MISMATCH, name, it.owner.name, "$name: ${it.type.sourceName}") }
	}

	/**
	 * 直接実装するインターフェースの `fun static` のうち、実装していないものを、クラスの定義の [line] の行で報告する。
	 *
	 * 子クラスの関数に置き換わることは無いので、抽象クラスでも実装する必要がある。
	 */
	private fun checkStaticImplemented(line: Int) {
		file.interfaces.flatMap { it.knownFunctions }
			.filter { it.kind == FunctionKind.STATIC && !isImplemented(it) }
			.distinctBy { it.name }
			.forEach { scope.report(line, ErrorKind.NOT_IMPLEMENTED, it.name, it.owner.name) }
	}

	/** `static` ではないもののうち、実装していないものを、クラスの定義の [line] の行で報告する。 */
	private fun checkImplemented(line: Int) {
		val abstractParents = file.superclasses.drop(1).takeWhile { it.isAbstract }
		// 抽象クラスではない親クラスに不足しているものは、そのクラスで報告する。
		val checked = file.superclasses.drop(1).find { !it.isAbstract }?.allInterfaces?.toSet().orEmpty()
		val interfaces = file.allInterfaces.filter { it !in checked }
		val functions = (abstractParents + interfaces).flatMap { it.knownFunctions }
			.filter { it.isAbstract && it.kind != FunctionKind.STATIC && it.access != Access.PRIVATE && !isImplemented(it) }.map { it.name to it.owner }
		val properties = interfaces.flatMap { it.fields.values }.filterNot(::isImplemented).map { it.name to it.owner }
		for ((name, owner) in functions.distinctBy { it.first } + properties.distinctBy { it.first }) {
			scope.report(line, ErrorKind.NOT_IMPLEMENTED, name, owner.name)
		}
	}

	/** [original] の実装があるか。このクラスか親クラスの定義に間違いがあって、報告済みの場合も true。 */
	private fun isImplemented(original: Function): Boolean {
		val name = original.name
		// 呼び出し方の分からない関数が、実装のつもりだったかもしれない。
		if (file.superclasses.any { name in it.functions && it.functions[name] == null }) return true
		// 上書きか実装に間違いがあれば、そのクラスで報告済み。
		val isChecked = file.superclasses.filter { original.owner in it.lineage.drop(1) }.any { symbol ->
			val function = symbol.functions[name]?.find { it hasSameParameters original }
			name in symbol.mismatchedFunctions || function != null && (symbol == file || !function.isAbstract)
		}
		if (isChecked) return true
		val function = findImplementation(original) ?: return false
		return !function.isAbstract && function implements original
	}

	/** [original] と名前と引数の型が同じ、このクラスで使える関数。無ければ null。 */
	private fun findImplementation(original: Function): Function? =
		file.findFunctions(original.name).functions.find { it hasSameParameters original && (it.owner == file || it.access != Access.PRIVATE) }

	private fun isImplemented(original: FieldSymbol): Boolean {
		val field = file.superclasses.mapNotNull { it.fields[original.name] }
			.find { it.owner == file || it.access != Access.PRIVATE } ?: return false
		if (field.owner == file || original.owner in field.owner.lineage) return true
		if (field.type == Type.UNKNOWN || original.type == Type.UNKNOWN) return true
		return !field.isStatic && field.getter != null && field.access == Access.PUBLIC && field.type == original.type
	}

	/** 親クラスから継承した関数を、インターフェースの [original] の実装に使えるか。 */
	private infix fun Function.implements(original: Function): Boolean =
		access == Access.PUBLIC && (kind == FunctionKind.STATIC) == (original.kind == FunctionKind.STATIC) && this matches original
}

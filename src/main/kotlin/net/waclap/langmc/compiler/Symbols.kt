// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** ファイルに書かれた定義の種類。[NONE] は、定義の無いファイル。 */
internal enum class ClassKind { CLASS, INTERFACE, NONE }

/**
 * 1 つのファイルが表すクラス。
 *
 * @property name パッケージから書いた名前。
 * @property access `private` なら、同じパッケージの中だけで使える。
 * @property isOpen 継承できるか。`abstract` でも true。
 * @property isAbstract 抽象クラスかインターフェースで、`new` で作れないか。
 * @property isUnreadable 構文エラーがあるか、内容が分からず、このファイルに書かれているメンバーがすべて分かるとは限らないか。
 */
internal class ClassSymbol(
	val name: String,
	val project: SourceProject,
	val kind: ClassKind,
	val access: Access,
	val isOpen: Boolean,
	val isAbstract: Boolean,
	val isUnreadable: Boolean,
) {
	val packageName: String
		get() = name.substringBeforeLast('.', "")

	/** 親クラス。[resolveParents] が決める。書かれていないクラスと、インターフェースでは [OBJECT_CLASS]。[OBJECT_CLASS] とクラスの定義の無いファイルと、間違いがあって分からないときは null。 */
	var parent: ClassSymbol? = null

	/** 直接実装するインターフェース。[resolveParents] が決め、書かれた順に並べる。 */
	var interfaces = emptyList<ClassSymbol>()

	/** `L` の行に書かれているもののうち、間違いがあって [parent] にも [interfaces] にも入れられなかったものがあるか。 */
	var hasUnknownParent = false

	/** このクラスから、親クラスを近い順に並べたもの。 */
	val superclasses: Sequence<ClassSymbol>
		get() = generateSequence(this) { it.parent }

	/** 親クラスが実装するものも含むインターフェース。 */
	val allInterfaces: Sequence<ClassSymbol>
		get() = superclasses.flatMap { it.interfaces }.distinct()

	/** [superclasses] の後に、[allInterfaces] を並べたもの。同じ名前のメンバーは、先のものを優先する。 */
	val lineage: Sequence<ClassSymbol>
		get() = superclasses + allInterfaces

	/** 継承したメンバーが、すべて分かるとは限らないか。 */
	val hasUnknownInheritance: Boolean
		get() = hasUnknownParent || lineage.drop(1).any { it.isUnreadable || it.hasUnknownParent }

	/** 継承したものも含めて、メンバーがすべて分かるとは限らないか。 */
	val hasUnknownMembers: Boolean
		get() = isUnreadable || hasUnknownInheritance

	/** トップレベルのコード。[ClassChecker] が決める。間違いがあって呼び出し方が分からなければ null。 */
	var main: Function? = null

	/** コンストラクター。クラスの定義が無いか、間違いがあって呼び出し方が分からなければ null。 */
	var constructor: Function? = null

	/** クラスの中で定義されたフィールド。 */
	var fields = emptyMap<String, FieldSymbol>()

	/** インスタンスに値を保存する、このクラスのフィールド。ファイルの検査が終わると決まる。 */
	var storedFields = emptyList<FieldSymbol>()

	/** 親クラスのものも含む、インスタンスに値を保存するフィールドの数。[indexFields] が決める。 */
	private var instanceFieldCount = 0

	/** クラスの中で定義された関数。間違いがあって呼び出し方が分からないものは null。 */
	var functions = emptyMap<String, Function?>()

	/** [other] か、その子クラスか、[other] を実装するクラスか。親クラスに分からないものがあれば、[other] かもしれないので true にする。 */
	infix fun isChildOf(other: ClassSymbol): Boolean = hasUnknownInheritance || lineage.any { it === other }

	/** 継承したものも含むフィールド [name]。ほかのファイルからは使えないものも返す。無ければ null。 */
	fun findField(name: String): FieldSymbol? = lineage.firstNotNullOfOrNull { it.fields[name] }

	/** 継承したものも含む関数 [name] が定義されたクラス。ほかのファイルからは使えないものも返す。無ければ null。 */
	fun findFunctionOwner(name: String): ClassSymbol? = if (name in functions) this else findParentFunctionOwner(name)

	/** [findFunctionOwner] と同じだが、このクラスの関数を除いて探す。 */
	fun findParentFunctionOwner(name: String): ClassSymbol? {
		val owners = lineage.drop(1).filter { name in it.functions }
		// `private` の関数は継承しないので、ほかにあればそちらを優先する。
		return owners.find { it.functions[name]?.access != Access.PRIVATE } ?: owners.firstOrNull()
	}

	/** [storedFields] の番号を、親クラスのフィールドに続けて決める。親クラスから順に呼び出す。 */
	fun indexFields() {
		val start = parent?.instanceFieldCount ?: 0
		storedFields.forEachIndexed { index, field -> field.index = start + index }
		instanceFieldCount = start + storedFields.size
	}
}

/** 型を省略したフィールド [field] の型が、まだ決まっていない。 */
internal class UnknownFieldTypeException(val field: FieldSymbol) : Exception(null, null, false, false)

/**
 * クラスのフィールド。
 *
 * @param getterKind 処理の書かれた `get` の種類。無ければ null。
 * @param setterKind 処理の書かれた `set` の種類。無ければ null。
 * @param setterParameter `set` の引数の名前。
 * @property setterAccess 書き込める範囲。
 */
internal class FieldSymbol(
	val owner: ClassSymbol,
	val name: String,
	val access: Access,
	val setterAccess: Access,
	val isReadOnly: Boolean,
	getterKind: FunctionKind? = null,
	setterKind: FunctionKind? = null,
	setterParameter: String? = null,
) {
	/** ソースに書かれた型か、初期値から決めた型。まだ決まっていなければ null。 */
	var knownType: Type? = null

	/** 型。まだ決まっていなければ [UnknownFieldTypeException] を投げる。 */
	val type: Type
		get() = knownType ?: throw UnknownFieldTypeException(this)

	/** 読み取るときに呼び出す `get`。無ければ null。 */
	val getter: Function? by lazy { getterKind?.let { Function(owner, "get::$name", emptyList(), listOf(type), it) } }

	/** 書き込むときに呼び出す `set`。無ければ null。 */
	val setter: Function? by lazy {
		setterKind?.let { Function(owner, "set::$name", listOf(FunctionParameter(setterParameter.orEmpty(), type)), emptyList(), it) }
	}

	/** 値をオブジェクトに保存するか。[Checker] が `get` と `set` の中で `field` を見つけると、true に変える。 */
	var isStored = false

	/** オブジェクトの中での番号。値を保存しないか、[ClassSymbol.indexFields] で決めていなければ null。 */
	var index: Int? = null
}

/** 関数の種類。呼び出しに使う VM の命令が決まる。[STATIC] のほかは、インスタンスに対して呼び出す。 */
internal enum class FunctionKind { STATIC, VIRTUAL, PRIVATE, CONSTRUCTOR }

/**
 * 呼び出せる関数。
 *
 * @property owner 関数を登録するクラス。
 * @property parameters 引数。`this` は含まない。
 * @property returnTypes 戻り値の型を返す順に並べたもの。戻り値が無ければ空。
 * @property isOpen 子クラスで上書きできるか。`abstract` でも true。
 * @property isAbstract 本体が無く、子クラスで上書きする必要があるか。
 * @property isNative 本体が無く、[StandardLibrary.natives] の処理を実行するか。
 */
internal class Function(
	val owner: ClassSymbol,
	val name: String,
	val parameters: List<FunctionParameter>,
	val returnTypes: List<Type>,
	val kind: FunctionKind = FunctionKind.STATIC,
	val access: Access = Access.PUBLIC,
	val isOpen: Boolean = false,
	val isAbstract: Boolean = false,
	val isNative: Boolean = false,
) {
	/** VM に登録するシグネチャ。 */
	val signature = (if (kind == FunctionKind.CONSTRUCTOR) "" else name) +
		"(${parameters.joinToString(";") { it.type?.signature.orEmpty() }})" +
		returnTypes.joinToString(";") { it.signature }

	/** [StandardLibrary.natives] でのキー。 */
	val nativeKey: String
		get() = "${owner.name}.$signature"

	/** エラーに表示する名前。`get` と `set` では、フィールドの名前。 */
	val sourceName: String
		get() = name.substringAfter("::")

	/** エラーに表示する、名前、引数、戻り値の型。 */
	val sourceSignature: String
		get() {
			val parameters = parameters.joinToString { "${it.name}: ${it.type?.sourceName}" }
			val returnType = if (returnTypes.isEmpty()) "" else " -> ${returnTypes.joinToString { it.sourceName }}"
			return "$sourceName($parameters)$returnType"
		}

	/** 引数と戻り値の型が、[original] を上書きできるものか。戻り値の型は、子クラスにもできる。間違いのある型は調べない。 */
	infix fun matches(original: Function): Boolean {
		fun isSame(type: Type?, other: Type?) = type == other || type == Type.UNKNOWN || other == Type.UNKNOWN
		return parameters.size == original.parameters.size && returnTypes.size == original.returnTypes.size &&
			parameters.zip(original.parameters).all { (parameter, other) -> isSame(parameter.type, other.type) } &&
			returnTypes.zip(original.returnTypes).all { (type, other) -> isSame(type, other) || type is Type.Reference && type widensTo other }
	}
}

/**
 * 呼び出すときに値を渡す引数。
 *
 * @property type どの型の値も渡せる標準関数の引数では null。
 * @property default 引数が省略されたときに呼び出し、デフォルト値を計算する関数。省略できなければ null。
 */
internal class FunctionParameter(val name: String, val type: Type?, val default: Function? = null)

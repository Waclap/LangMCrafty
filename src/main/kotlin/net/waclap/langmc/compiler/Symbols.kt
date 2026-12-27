// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** ファイルに書かれた定義の種類。[NONE] は、クラスの定義の無いファイル。 */
internal enum class ClassKind { CLASS, NONE }

/**
 * 1 つのファイルが表すクラス。
 *
 * @property name パッケージから書いた名前。
 * @property access `private` なら、同じパッケージの中だけで使える。
 * @property hasUnknownMembers 構文エラーがあるか、内容が分からず、書かれているメンバーがすべて分かるとは限らないか。
 */
internal class ClassSymbol(
	val name: String,
	val project: SourceProject,
	val kind: ClassKind,
	val access: Access,
	val hasUnknownMembers: Boolean,
) {
	val packageName: String
		get() = name.substringBeforeLast('.', "")

	/** トップレベルのコード。[ClassChecker] が決める。間違いがあって呼び出し方が分からなければ null。 */
	var main: Function? = null

	/** コンストラクター。クラスの定義が無いか、間違いがあって呼び出し方が分からなければ null。 */
	var constructor: Function? = null

	/** クラスの中で定義されたフィールド。 */
	var fields = emptyMap<String, FieldSymbol>()

	/** インスタンスに値を保存するフィールドの数。ファイルの検査が終わると決まる。 */
	var storedFieldCount = 0

	/** クラスの中で定義された関数。間違いがあって呼び出し方が分からないものは null。 */
	var functions = emptyMap<String, Function?>()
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

	/** オブジェクトの中での番号。値を保存しないか、ファイルの検査が終わっていなければ null。 */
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
 */
internal class Function(
	val owner: ClassSymbol,
	val name: String,
	val parameters: List<FunctionParameter>,
	val returnTypes: List<Type>,
	val kind: FunctionKind = FunctionKind.STATIC,
	val access: Access = Access.PUBLIC,
) {
	/** VM に登録するシグネチャ。 */
	val signature = (if (kind == FunctionKind.CONSTRUCTOR) "" else name) +
		"(${parameters.joinToString(";") { it.type?.signature.orEmpty() }})" +
		returnTypes.joinToString(";") { it.signature }

	/** エラーに表示する名前。`get` と `set` では、フィールドの名前。 */
	val sourceName: String
		get() = name.substringAfter("::")
}

/**
 * 呼び出すときに値を渡す引数。
 *
 * @property type どの型の値も渡せる標準関数の引数では null。
 * @property default 引数が省略されたときに呼び出し、デフォルト値を計算する関数。省略できなければ null。
 */
internal class FunctionParameter(val name: String, val type: Type?, val default: Function? = null)

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/**
 * 1 つのファイルが表すクラス。
 *
 * @property name パッケージから書いた名前。
 * @property hasUnknownMembers 構文エラーがあるか、内容が分からず、書かれているメンバーがすべて分かるとは限らないか。
 */
internal class ClassSymbol(val name: String, val project: SourceProject, val hasUnknownMembers: Boolean) {
	val packageName: String
		get() = name.substringBeforeLast('.', "")

	/** トップレベルのコード。[ClassChecker] が決める。間違いがあって呼び出し方が分からなければ null。 */
	var main: Function? = null
}

/**
 * 呼び出せる関数。
 *
 * @property owner 関数を登録するクラス。
 * @property returnTypes 戻り値の型を返す順に並べたもの。戻り値が無ければ空。
 */
internal class Function(
	val owner: ClassSymbol,
	val name: String,
	val parameters: List<FunctionParameter>,
	val returnTypes: List<Type>,
) {
	/** VM に登録するシグネチャ。 */
	val signature = "$name(${parameters.joinToString(";") { it.type?.signature.orEmpty() }})" +
		returnTypes.joinToString(";") { it.signature }
}

/**
 * 呼び出すときに値を渡す引数。
 *
 * @property type どの型の値も渡せる標準関数の引数では null。
 * @property default 引数が省略されたときに呼び出し、デフォルト値を計算する関数。省略できなければ null。
 */
internal class FunctionParameter(val name: String, val type: Type?, val default: Function? = null)

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** 1 つのファイルが表すクラス。[name] は、パッケージから書いた名前。 */
internal class ClassSymbol(val name: String)

/** 呼び出せる関数。[returnTypes] は、戻り値の型を返す順に並べたもので、戻り値が無ければ空。 */
internal class Function(val name: String, val parameters: List<FunctionParameter>, val returnTypes: List<Type>) {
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

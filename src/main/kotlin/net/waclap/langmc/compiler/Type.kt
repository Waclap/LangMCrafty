// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** 式の型。[signature] は、VM のシグネチャでの表記。[sourceName] は、ソースでの表記。 */
sealed class Type(val signature: String, val sourceName: String) {
	data object BOOL : Type("Z", "bool")
	data object CHAR : Type("C", "char")
	data object BYTE : Type("B", "byte")
	data object SHORT : Type("S", "short")
	data object INT : Type("I", "int")
	data object LONG : Type("L", "long")
	data object FLOAT : Type("F", "float")
	data object DOUBLE : Type("D", "double")
	data object STRING : Type("T", "string")

	/** 値を返さない関数の呼び出し。 */
	data object NONE : Type("", "none")

	/** 複数の値を返す関数の呼び出し。1 つの値としては使えない。 */
	data object MULTIPLE : Type("", "multiple")

	/** 間違いがあって型を決められなかった式。この型が関わる検査では、エラーを追加しない。 */
	data object UNKNOWN : Type("", "unknown")

	/** クラスの値。同じ [symbol] なら等しい。子クラスの値は、親クラスの型にも変換できる。 */
	@ConsistentCopyVisibility
	data class Reference internal constructor(internal val symbol: ClassSymbol) : Type("^${symbol.name}", symbol.name)

	/** キャストを書かなくても、[target] の値に変換できるか。同じ型では false。 */
	infix fun widensTo(target: Type): Boolean = when (this) {
		INT -> target == FLOAT || target == DOUBLE
		FLOAT -> target == DOUBLE
		is Reference -> target is Reference && this != target && symbol isChildOf target.symbol
		else -> false
	}

	val isInteger: Boolean
		get() = this == BYTE || this == SHORT || this == INT || this == LONG

	val isNumber: Boolean
		get() = isInteger || this == FLOAT || this == DOUBLE

	/** 自動変換で [other] と揃えた型。揃えられなければ null。 */
	infix fun commonWith(other: Type): Type? = when {
		this == other || other widensTo this -> this
		this widensTo other -> other
		else -> null
	}
}

/** ソースに [name] と書く組み込みの型。無ければ null。 */
internal fun findBuiltInType(name: String): Type? = BUILT_IN_TYPES[name]

private val BUILT_IN_TYPES = listOf(
	Type.BOOL, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT, Type.LONG, Type.FLOAT, Type.DOUBLE, Type.STRING,
).associateBy { it.sourceName }

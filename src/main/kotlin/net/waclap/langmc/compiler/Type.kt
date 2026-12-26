// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** 式の型。[signature] は、VM のシグネチャでの表記。 */
internal enum class Type(val signature: String) {
	BOOL("Z"),
	CHAR("C"),
	BYTE("B"),
	SHORT("S"),
	INT("I"),
	LONG("L"),
	FLOAT("F"),
	DOUBLE("D"),
	STRING("T"),

	/** 値を返さない関数の呼び出し。 */
	NONE(""),

	/** 複数の値を返す関数の呼び出し。1 つの値としては使えない。 */
	MULTIPLE(""),

	/** 間違いがあって型を決められなかった式。この型が関わる検査では、エラーを追加しない。 */
	UNKNOWN("");

	/** ソースでの表記。 */
	val sourceName: String = name.lowercase()

	/** キャストを書かなくても、[target] の値に変換できるか。同じ型では false。 */
	infix fun widensTo(target: Type): Boolean = when (this) {
		INT -> target == FLOAT || target == DOUBLE
		FLOAT -> target == DOUBLE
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

	companion object {
		/** ソースに [name] と書く型。無ければ null。 */
		fun named(name: String): Type? = entries.find { it.sourceName == name && it.signature.isNotEmpty() }
	}
}

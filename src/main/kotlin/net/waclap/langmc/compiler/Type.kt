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

	companion object {
		/** ソースに [name] と書く型。無ければ null。 */
		fun named(name: String): Type? = entries.find { it.sourceName == name && it != NONE && it != UNKNOWN }
	}
}

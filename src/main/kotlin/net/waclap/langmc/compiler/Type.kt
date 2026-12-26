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
}

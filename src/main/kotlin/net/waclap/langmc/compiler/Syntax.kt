// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** 構文木の文。 */
internal sealed interface Statement {
	val line: Int

	/** Minecraft のコマンドとして実行する行。 */
	class Command(override val line: Int, val command: String) : Statement

	/** 式を実行し、値を捨てる行。 */
	class Evaluate(override val line: Int, val expression: Expression) : Statement

	/** 変数の宣言。[type] は、省略されていれば null。 */
	class Declare(
		override val line: Int,
		val name: String,
		val isReadOnly: Boolean,
		val type: Type?,
		val value: Expression,
	) : Statement

	/** 間違いがあって読み取れなかった宣言。[names] を使う後の行で、エラーを追加しないために残す。 */
	class InvalidDeclare(override val line: Int, val names: List<String>) : Statement

	class Assign(override val line: Int, val name: String, val value: Expression) : Statement
}

/** 構文木の式。 */
internal sealed interface Expression {
	val line: Int

	/** [text] は、直接付いた `-` と接尾辞を含む表記。[suffix] は小文字で、無ければ空。 */
	class NumberLiteral(
		override val line: Int,
		val text: String,
		val suffix: String,
		val isDecimal: Boolean,
	) : Expression

	class BoolLiteral(override val line: Int, val value: Boolean) : Expression

	class StringLiteral(override val line: Int, val value: String) : Expression

	class CharLiteral(override val line: Int, val value: Char) : Expression

	class Variable(override val line: Int, val name: String) : Expression

	class Call(override val line: Int, val name: String, val arguments: List<Expression>) : Expression
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** 検査済みの木の文。 */
internal sealed interface CheckedStatement {
	val line: Int

	class Command(override val line: Int, val command: String) : CheckedStatement

	/** 式を実行し、値を捨てる。 */
	class Evaluate(override val line: Int, val expression: CheckedExpression) : CheckedStatement
}

/** 検査済みの木の式。 */
internal sealed interface CheckedExpression {
	val line: Int
	val type: Type

	/** [value] は、[type] に対応する Kotlin の型の値。 */
	class Constant(override val line: Int, override val type: Type, val value: Any) : CheckedExpression

	/** [value] を、埋め込みと同じ規則で文字列にする。 */
	class ToText(override val line: Int, val value: CheckedExpression) : CheckedExpression {
		override val type = Type.STRING
	}

	class Print(override val line: Int, val text: CheckedExpression) : CheckedExpression {
		override val type = Type.NONE
	}

	/** 間違いのある式。エラーがあれば出力しないので、[generate] には渡らない。 */
	class Invalid(override val line: Int) : CheckedExpression {
		override val type = Type.UNKNOWN
	}
}

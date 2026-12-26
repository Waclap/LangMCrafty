// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.math.pow

/** `const` の値を決められない間違い。[line] は、原因になった式の行。 */
internal class ConstantException(val line: Int, val kind: ErrorKind) : Exception()

/**
 * 検査済みの [expression] を、実行時と同じ規則で計算する。
 *
 * すでに報告した間違いを含むときは null を返す。値を決められないときは [ConstantException] を投げる。
 */
internal fun evaluateConstant(expression: CheckedExpression): Any? {
	// `false && x` のように計算しない部分も調べる。
	findNonConstant(expression)?.let { throw ConstantException(it.line, ErrorKind.NOT_CONSTANT) }
	return evaluate(expression)
}

/** [expression] の中で、実行しないと値が決まらない最初の式。型が不明な式は、間違いを報告済みなので除く。 */
private fun findNonConstant(expression: CheckedExpression): CheckedExpression? = when (expression) {
	is CheckedExpression.Constant, is CheckedExpression.Invalid -> null
	is CheckedExpression.Variable, is CheckedExpression.Assign, is CheckedExpression.Call,
	is CheckedExpression.WithTemporaries, is CheckedExpression.Run, is CheckedExpression.RunOrThrow,
	is CheckedExpression.Print, is CheckedExpression.Calculate, is CheckedExpression.Format,
	-> expression.takeIf { it.type != Type.UNKNOWN }
	is CheckedExpression.Unary -> findNonConstant(expression.value)
	is CheckedExpression.Binary -> findNonConstant(expression.left) ?: findNonConstant(expression.right)
	is CheckedExpression.Conditional -> findNonConstant(expression.condition)
		?: findNonConstant(expression.whenTrue)
		?: findNonConstant(expression.whenFalse)
	is CheckedExpression.When -> findNonConstant(expression.selection.subject)
		?: expression.selection.cases.firstNotNullOfOrNull { case ->
			(case.values.orEmpty() + case.content).firstNotNullOfOrNull { findNonConstant(it) }
		}
	is CheckedExpression.Convert -> findNonConstant(expression.value)
	is CheckedExpression.ToText -> findNonConstant(expression.value)
	is CheckedExpression.Template -> expression.parts.firstNotNullOfOrNull { findNonConstant(it) }
}

private fun evaluate(expression: CheckedExpression): Any? = when (expression) {
	is CheckedExpression.Constant -> expression.value
	is CheckedExpression.Unary -> evaluate(expression.value)?.let { calculate(expression.operator, it, expression.type) }
	is CheckedExpression.Binary -> evaluateBinary(expression)
	is CheckedExpression.Conditional -> evaluate(expression.condition)?.let {
		evaluate(if (it == true) expression.whenTrue else expression.whenFalse)
	}
	is CheckedExpression.When -> evaluateWhen(expression.selection)
	is CheckedExpression.Convert -> evaluate(expression.value)?.let { convert(it, expression.type) }
	is CheckedExpression.ToText -> evaluate(expression.value)?.let { toText(it) }
	is CheckedExpression.Template -> {
		val texts = expression.parts.map { evaluate(it) }
		if (null in texts) null else texts.joinToString("")
	}
	// `findNonConstant` で調べたので、間違いのある式だけが残っている。
	is CheckedExpression.Variable, is CheckedExpression.Assign, is CheckedExpression.Call,
	is CheckedExpression.WithTemporaries, is CheckedExpression.Run, is CheckedExpression.RunOrThrow,
	is CheckedExpression.Print, is CheckedExpression.Calculate, is CheckedExpression.Format,
	is CheckedExpression.Invalid,
	-> null
}

private fun evaluateWhen(selection: Selection<CheckedExpression>): Any? {
	val subject = evaluate(selection.subject) ?: return null
	for (case in selection.cases) {
		// 実行時と同じく、最初に合った値より後の値を計算しない。
		val isMatched = case.values == null || case.values.any { value ->
			val operand = if (value.type == selection.subject.type) subject else convert(subject, value.type)
			compare(BinaryOperator.EQUAL, operand, evaluate(value) ?: return null)
		}
		if (isMatched) return evaluate(case.content)
	}
	return null
}

private fun evaluateBinary(binary: CheckedExpression.Binary): Any? {
	val operator = binary.operator
	val left = evaluate(binary.left) ?: return null
	// 実行時と同じく、左側だけで決まるなら右側を計算しない。
	if (operator == BinaryOperator.LOGICAL_AND && left == false) return false
	if (operator == BinaryOperator.LOGICAL_OR && left == true) return true

	val right = evaluate(binary.right) ?: return null
	return when {
		operator == BinaryOperator.LOGICAL_AND || operator == BinaryOperator.LOGICAL_OR -> right
		operator.isComparison -> compare(operator, left, right)
		left is String && right is String -> left + right
		left is Float && right is Float -> calculate(operator, left, right)
		left is Double && right is Double -> calculate(operator, left, right)
		else -> {
			val operand = (right as Number).toLong()
			val error = when (operator) {
				BinaryOperator.DIVIDE, BinaryOperator.REMAINDER -> ErrorKind.DIVISION_BY_ZERO.takeIf { operand == 0L }
				BinaryOperator.POWER -> ErrorKind.NEGATIVE_EXPONENT.takeIf { operand < 0 }
				else -> null
			}
			if (error != null) throw ConstantException(binary.line, error)
			calculate(operator, (left as Number).toLong(), operand, binary.type)
		}
	}
}

/** 前置の [operator] を [type] の値 [value] に適用する。 */
private fun calculate(operator: UnaryOperator, value: Any, type: Type): Any = when {
	value is Boolean -> !value
	value is Float -> -value
	value is Double -> -value
	else -> {
		val number = (value as Number).toLong()
		convert(if (operator == UnaryOperator.NEGATE) -number else number.inv(), type)
	}
}

/** `long` で計算し、下位のビットを取り出して整数型 [type] の値にする。結果は [type] のまま計算した場合と同じになる。 */
private fun calculate(operator: BinaryOperator, left: Long, right: Long, type: Type): Any {
	val distance = right.toInt() and if (type == Type.LONG) 63 else 31
	val result = when (operator) {
		BinaryOperator.ADD -> left + right
		BinaryOperator.SUBTRACT -> left - right
		BinaryOperator.MULTIPLY -> left * right
		BinaryOperator.DIVIDE -> left / right
		BinaryOperator.REMAINDER -> left % right
		BinaryOperator.POWER -> pow(left, right)
		BinaryOperator.SHIFT_LEFT -> left shl distance
		BinaryOperator.SHIFT_RIGHT -> left shr distance
		BinaryOperator.UNSIGNED_SHIFT_RIGHT -> {
			val unsigned = when (type) {
				Type.BYTE -> left and 0xFF
				Type.SHORT -> left and 0xFFFF
				Type.INT -> left and 0xFFFFFFFF
				else -> left
			}
			unsigned ushr distance
		}
		BinaryOperator.AND -> left and right
		BinaryOperator.XOR -> left xor right
		BinaryOperator.OR -> left or right
		else -> error("$operator is not arithmetic")
	}
	return convert(result, type)
}

private fun calculate(operator: BinaryOperator, left: Float, right: Float): Float = when (operator) {
	BinaryOperator.ADD -> left + right
	BinaryOperator.SUBTRACT -> left - right
	BinaryOperator.MULTIPLY -> left * right
	BinaryOperator.DIVIDE -> left / right
	BinaryOperator.REMAINDER -> left % right
	BinaryOperator.POWER -> left.pow(right)
	else -> error("$operator cannot be applied to float")
}

private fun calculate(operator: BinaryOperator, left: Double, right: Double): Double = when (operator) {
	BinaryOperator.ADD -> left + right
	BinaryOperator.SUBTRACT -> left - right
	BinaryOperator.MULTIPLY -> left * right
	BinaryOperator.DIVIDE -> left / right
	BinaryOperator.REMAINDER -> left % right
	BinaryOperator.POWER -> left.pow(right)
	else -> error("$operator cannot be applied to double")
}

/** 同じ型の 2 つの値を比べる。 */
private fun compare(operator: BinaryOperator, left: Any, right: Any): Boolean {
	// どちらかが NaN なら null。
	val order = when {
		left is Char && right is Char -> left.compareTo(right)
		left is Float && right is Float -> compareDecimals(left.toDouble(), right.toDouble())
		left is Double && right is Double -> compareDecimals(left, right)
		left is Number && right is Number -> left.toLong().compareTo(right.toLong())
		else -> if (left == right) 0 else 1
	}
	return when (operator) {
		BinaryOperator.EQUAL -> order == 0
		BinaryOperator.NOT_EQUAL -> order != 0
		BinaryOperator.LESS -> order != null && order < 0
		BinaryOperator.LESS_OR_EQUAL -> order != null && order <= 0
		BinaryOperator.GREATER -> order != null && order > 0
		BinaryOperator.GREATER_OR_EQUAL -> order != null && order >= 0
		else -> error("$operator is not a comparison")
	}
}

/** `compareTo` と違い、`-0.0` と `0.0` を等しいとし、どちらかが NaN なら null を返す。 */
private fun compareDecimals(left: Double, right: Double): Int? = when {
	left < right -> -1
	left > right -> 1
	left == right -> 0
	else -> null
}

/** 数値か `char` の [value] を、キャストと同じ規則で [type] の値にする。 */
private fun convert(value: Any, type: Type): Any {
	val number = if (value is Char) value.code else value as Number
	return when (type) {
		Type.CHAR -> number.toInt().toChar()
		Type.BYTE -> number.toInt().toByte()
		Type.SHORT -> number.toInt().toShort()
		Type.INT -> number.toInt()
		Type.LONG -> number.toLong()
		Type.FLOAT -> number.toFloat()
		Type.DOUBLE -> number.toDouble()
		else -> error("$value cannot be converted to $type")
	}
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.math.BigInteger

/** 構文木の型と名前を調べ、検査済みの木にする。間違いは [errors] に集める。 */
internal class Checker(private val source: SourceFile) {
	val errors = mutableListOf<CompileError>()

	fun check(script: List<Statement>): List<CheckedStatement> = script.map { statement ->
		when (statement) {
			is Statement.Command -> CheckedStatement.Command(statement.line, statement.command)
			is Statement.Evaluate -> CheckedStatement.Evaluate(statement.line, checkExpression(statement.expression))
		}
	}

	/** 値の無い式も受け付ける。値が必要な場所では [checkValue] を使う。 */
	private fun checkExpression(expression: Expression): CheckedExpression = when (expression) {
		is Expression.BoolLiteral -> CheckedExpression.Constant(expression.line, Type.BOOL, expression.value)
		is Expression.StringLiteral -> CheckedExpression.Constant(expression.line, Type.STRING, expression.value)
		is Expression.CharLiteral -> CheckedExpression.Constant(expression.line, Type.CHAR, expression.value)
		is Expression.NumberLiteral -> checkNumber(expression)
		is Expression.Call -> checkCall(expression)
	}

	private fun checkValue(expression: Expression): CheckedExpression {
		val checked = checkExpression(expression)
		if (checked.type != Type.NONE) return checked
		return invalid(expression.line, ErrorKind.NO_RETURN_VALUE)
	}

	private fun checkNumber(literal: Expression.NumberLiteral): CheckedExpression {
		val type = when (literal.suffix) {
			"b" -> Type.BYTE
			"s" -> Type.SHORT
			"l" -> Type.LONG
			"f" -> Type.FLOAT
			"d" -> Type.DOUBLE
			else -> if (literal.isDecimal) Type.FLOAT else Type.INT
		}
		val value = parseNumber(literal.text.dropLast(literal.suffix.length), type)
			?: return invalid(literal.line, ErrorKind.NUMBER_OUT_OF_RANGE, literal.text, type.sourceName)
		return CheckedExpression.Constant(literal.line, type, value)
	}

	private fun checkCall(call: Expression.Call): CheckedExpression {
		val arguments = call.arguments.map { checkValue(it) }
		return when (call.name) {
			"print" -> {
				val value = arguments.singleOrNull() ?: return invalid(
					call.line, ErrorKind.WRONG_ARGUMENT_COUNT, call.name, "1", "${arguments.size}",
				)
				CheckedExpression.Print(call.line, CheckedExpression.ToText(value.line, value))
			}
			else -> invalid(call.line, ErrorKind.UNSUPPORTED_SYNTAX, call.name)
		}
	}

	private fun invalid(line: Int, kind: ErrorKind, vararg args: String): CheckedExpression {
		errors += CompileError(source.path, line, kind, args.toList())
		return CheckedExpression.Invalid(line)
	}
}

/**
 * 接尾辞の無い数値の表記 [text] を、[type] の値にする。範囲に収まらなければ null。
 *
 * 0 ではない小数が、小さすぎて 0 に丸められるときも null を返す。
 */
private fun parseNumber(text: String, type: Type): Any? = when (type) {
	Type.BYTE -> parseInteger(text)?.takeIf { it in Byte.MIN_VALUE..Byte.MAX_VALUE }?.toByte()
	Type.SHORT -> parseInteger(text)?.takeIf { it in Short.MIN_VALUE..Short.MAX_VALUE }?.toShort()
	Type.INT -> parseInteger(text)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
	Type.LONG -> parseInteger(text)
	Type.FLOAT -> toDecimalNotation(text).toFloat().takeIf { it.isFinite() && (it != 0f || ZERO.matches(text)) }
	Type.DOUBLE -> toDecimalNotation(text).toDouble().takeIf { it.isFinite() && (it != 0.0 || ZERO.matches(text)) }
	else -> error("$type is not a number")
}

private fun parseInteger(text: String): Long? = when {
	"0x" in text -> text.replaceFirst("0x", "").toLongOrNull(16)
	"0b" in text -> text.replaceFirst("0b", "").toLongOrNull(2)
	else -> text.toLongOrNull()
}

/** 小数の表記 [text] を、Java が小数として読める表記にする。Java は 2 進数を読めず、16 進数では指数を省けない。 */
private fun toDecimalNotation(text: String): String {
	val sign = if (text.startsWith("-")) "-" else ""
	val unsigned = text.removePrefix("-")
	val mantissa = unsigned.substringBefore('p')
	// 16 進数の数字にも `0b` という並びがあるので、先頭だけで見分ける。
	val hexDigits = when {
		unsigned.startsWith("0x") -> mantissa.removePrefix("0x")
		unsigned.startsWith("0b") -> BigInteger(mantissa.removePrefix("0b"), 2).toString(16)
		else -> return text
	}
	return "${sign}0x${hexDigits}p${unsigned.substringAfter('p', "0")}"
}

private val ZERO = Regex("""-?(?:0[xb]0+(?:p.*)?|[0.]+(?:e.*)?)""")

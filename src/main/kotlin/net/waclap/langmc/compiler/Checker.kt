// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.math.BigInteger

/** 構文木の型と名前を調べ、検査済みの木にする。間違いは [errors] に集める。 */
internal class Checker(private val source: SourceFile) {
	val errors = mutableListOf<CompileError>()

	private val locals = Locals()

	/** 今の行で使える変数。 */
	private val variables = mutableMapOf<String, LocalVariable>()

	fun check(script: List<Statement>) = CheckedBody(script.mapNotNull { checkStatement(it) }, locals)

	private fun checkStatement(statement: Statement): CheckedStatement? = when (statement) {
		is Statement.Command -> CheckedStatement.Command(statement.line, statement.command)
		is Statement.Evaluate -> CheckedStatement.Evaluate(statement.line, checkExpression(statement.expression))
		is Statement.Declare -> checkDeclare(statement)
		is Statement.InvalidDeclare -> {
			for (name in statement.names) addUnknownVariable(name)
			null
		}
		is Statement.Assign -> checkAssign(statement)
	}

	private fun checkDeclare(statement: Statement.Declare): CheckedStatement? {
		val value = checkValue(statement.value, statement.type)
		val name = statement.name
		if (name in variables) {
			report(statement.line, ErrorKind.DUPLICATE_VARIABLE, name)
			addUnknownVariable(name)
			return null
		}
		val variable = locals.add(statement.type ?: value.type, statement.isReadOnly)
		variables[name] = variable
		return CheckedStatement.Assign(statement.line, variable, value)
	}

	/** 宣言に間違いがある変数を、どの型としても読み書きできるようにする。 */
	private fun addUnknownVariable(name: String) {
		variables[name] = locals.add(Type.UNKNOWN, isReadOnly = false)
	}

	private fun checkAssign(statement: Statement.Assign): CheckedStatement? {
		val variable = findVariable(statement.line, statement.name)
		val value = checkValue(statement.value, variable?.type)
		if (variable == null) return null

		if (variable.isReadOnly) report(statement.line, ErrorKind.READ_ONLY_VARIABLE, statement.name)
		return CheckedStatement.Assign(statement.line, variable, value)
	}

	private fun findVariable(line: Int, name: String): LocalVariable? {
		val variable = variables[name]
		if (variable == null) report(line, ErrorKind.UNKNOWN_VARIABLE, name)
		return variable
	}

	/**
	 * 値の無い式も受け付ける。値が必要な場所では [checkValue] を使う。
	 *
	 * [required] は、この場所に必要な型。リテラルの型を選ぶためだけに使い、式の型が違ってもエラーにしない。
	 */
	private fun checkExpression(expression: Expression, required: Type? = null): CheckedExpression = when (expression) {
		is Expression.BoolLiteral -> CheckedExpression.Constant(expression.line, Type.BOOL, expression.value)
		is Expression.StringLiteral -> CheckedExpression.Constant(expression.line, Type.STRING, expression.value)
		is Expression.CharLiteral -> CheckedExpression.Constant(expression.line, Type.CHAR, expression.value)
		is Expression.NumberLiteral -> checkNumber(expression, required)
		is Expression.Variable -> findVariable(expression.line, expression.name)
			?.let { CheckedExpression.Variable(expression.line, it) }
			?: CheckedExpression.Invalid(expression.line)
		is Expression.Call -> checkCall(expression)
	}

	/** 値のある式を調べる。[required] があれば、その型の値にする。 */
	private fun checkValue(expression: Expression, required: Type? = null): CheckedExpression {
		val value = checkExpression(expression, required)
		return when {
			value.type == Type.NONE -> invalid(expression.line, ErrorKind.NO_RETURN_VALUE)
			required == null || value.type == required -> value
			required == Type.UNKNOWN || value.type == Type.UNKNOWN -> value
			value.type widensTo required -> CheckedExpression.Convert(expression.line, required, value)
			else -> invalid(expression.line, ErrorKind.TYPE_MISMATCH, required.sourceName, value.type.sourceName)
		}
	}

	private fun checkNumber(literal: Expression.NumberLiteral, required: Type?): CheckedExpression {
		val type = when (literal.suffix) {
			"b" -> Type.BYTE
			"s" -> Type.SHORT
			"l" -> Type.LONG
			"f" -> Type.FLOAT
			"d" -> Type.DOUBLE
			else -> {
				val default = if (literal.isDecimal) Type.FLOAT else Type.INT
				required?.takeIf { default widensTo it } ?: default
			}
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
		report(line, kind, *args)
		return CheckedExpression.Invalid(line)
	}

	private fun report(line: Int, kind: ErrorKind, vararg args: String) {
		errors += CompileError(source.path, line, kind, args.toList())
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

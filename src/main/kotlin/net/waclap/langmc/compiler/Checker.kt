// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.math.BigInteger

/** 構文木の型と名前を調べ、検査済みの木にする。間違いは [errors] に集める。 */
internal class Checker(private val source: SourceFile, private val host: CompilerHost) {
	val errors = mutableListOf<CompileError>()

	private val locals = Locals()

	/** 今の行で使える変数。 */
	private var variables = mutableMapOf<String, LocalVariable>()

	/** 今の行で使える定数。[variables] と同じ名前は入らない。 */
	private var constants = mutableMapOf<String, CheckedExpression.Constant>()

	/** 今の行を囲むループ。内側のものほど後に並ぶ。 */
	private val loops = mutableListOf<Loop>()

	fun check(script: List<Statement>) = CheckedBody(checkBlock(script), locals)

	/** [statements] を調べ、その中で宣言された変数と定数を、使えない状態に戻す。 */
	private fun checkBlock(statements: List<Statement>): List<CheckedStatement> {
		val outerVariables = variables
		val outerConstants = constants
		variables = outerVariables.toMutableMap()
		constants = outerConstants.toMutableMap()
		val checked = statements.mapNotNull { checkStatement(it) }
		variables = outerVariables
		constants = outerConstants
		return checked
	}

	private fun checkStatement(statement: Statement): CheckedStatement? = when (statement) {
		is Statement.Command -> checkCommand(statement)
		is Statement.Evaluate -> CheckedStatement.Evaluate(statement.line, checkExpression(statement.expression))
		is Statement.Declare -> checkDeclare(statement)
		is Statement.If -> {
			val branches = statement.branches.map { branch ->
				CheckedBranch(branch.condition?.let { checkValue(it, Type.BOOL) }, checkBlock(branch.body))
			}
			CheckedStatement.If(statement.line, branches)
		}
		is Statement.When ->
			CheckedStatement.When(statement.line, checkSelection(statement.subject, statement.cases) { checkBlock(it) })
		is Statement.While -> checkWhile(statement)
		is Statement.Jump -> checkJump(statement)
		is Statement.Pass -> null
		is Statement.InvalidDeclare -> {
			for (name in statement.names) addUnknownVariable(name)
			null
		}
	}

	private fun checkWhile(statement: Statement.While): CheckedStatement {
		val line = statement.line
		val label = statement.label
		if (label != null && loops.any { it.label == label }) report(line, ErrorKind.DUPLICATE_LABEL, label)
		val condition = statement.condition?.let { checkValue(it, Type.BOOL) } ?: CheckedExpression.Invalid(line)
		val loop = Loop(label)
		loops += loop
		val body = checkBlock(statement.body)
		loops.removeLast()
		return CheckedStatement.While(line, loop, condition, body)
	}

	private fun checkJump(statement: Statement.Jump): CheckedStatement? {
		val label = statement.label
		val loop = loops.lastOrNull { label == null || it.label == label }
		when {
			loop != null -> return CheckedStatement.Jump(statement.line, statement.kind, loop)
			label == null || loops.isEmpty() -> report(statement.line, ErrorKind.JUMP_OUTSIDE_LOOP, statement.kind.keyword)
			else -> report(statement.line, ErrorKind.UNKNOWN_LABEL, label)
		}
		return null
	}

	private fun checkCommand(statement: Statement.Command): CheckedStatement {
		val line = statement.line
		val command = checkExpression(statement.command)
		if (command is CheckedExpression.Constant) {
			host.findCommandError(toText(command.value))?.let { report(line, ErrorKind.INVALID_COMMAND, it) }
		} else if (command is CheckedExpression.Template) {
			val leading = command.parts.takeWhile { it is CheckedExpression.Constant }
			val start = leading.filterIsInstance<CheckedExpression.Constant>().joinToString("") { toText(it.value) }
			val head = start.substringBefore(' ')
			// 直後に値が埋め込まれていれば、語の一部しか分からない。コマンドの名前に使わない文字があるときだけ調べる。
			val isChecked = head.length < start.length || !COMMAND_NAME.matches(head)
			if (isChecked && !host.commandExists(head)) report(line, ErrorKind.UNKNOWN_COMMAND, head)
		}
		return CheckedStatement.Command(line, command, locals.commandText)
	}

	private fun checkDeclare(statement: Statement.Declare): CheckedStatement? {
		val value = checkValue(statement.value, statement.type)
		val constant = if (statement.kind == DeclarationKind.CONST) checkConstant(value) else null
		val name = statement.name
		if (name in variables || name in constants) {
			report(statement.line, ErrorKind.DUPLICATE_VARIABLE, name)
			addUnknownVariable(name)
			return null
		}
		if (statement.kind == DeclarationKind.CONST) {
			if (constant != null) constants[name] = constant else addUnknownVariable(name)
			return null
		}
		val variable = locals.add(statement.type ?: value.type, isReadOnly = statement.kind == DeclarationKind.VAL)
		variables[name] = variable
		return CheckedStatement.Evaluate(statement.line, CheckedExpression.Assign(statement.line, variable, value))
	}

	/** 定数の値 [value] を計算する。計算できなければ null。 */
	private fun checkConstant(value: CheckedExpression): CheckedExpression.Constant? {
		val result = try {
			evaluateConstant(value)
		} catch (e: ConstantException) {
			report(e.line, e.kind)
			null
		}
		return result?.let { CheckedExpression.Constant(value.line, value.type, it) }
	}

	/** 宣言に間違いがある変数か定数を、どの型としても読み書きできるようにする。 */
	private fun addUnknownVariable(name: String) {
		constants -= name
		variables[name] = locals.add(Type.UNKNOWN, isReadOnly = false)
	}

	private fun findVariable(line: Int, name: String): LocalVariable? {
		val variable = variables[name]
		if (variable == null) report(line, ErrorKind.UNKNOWN_VARIABLE, name)
		return variable
	}

	/** 代入か増減の対象の変数。代入できない名前なら、エラーを報告して null を返す。`val` はここでは調べない。 */
	private fun findTarget(target: Expression.Variable): LocalVariable? {
		if (target.name !in constants) return findVariable(target.line, target.name)
		report(target.line, ErrorKind.CONSTANT_ASSIGNMENT, target.name)
		return null
	}

	/**
	 * 値の無い式も受け付ける。値が必要な場所では [checkValue] か [checkOperand] を使う。
	 *
	 * [required] は、この場所に必要な型。リテラルの型を選ぶためだけに使い、式の型が違ってもエラーにしない。
	 */
	private fun checkExpression(expression: Expression, required: Type? = null): CheckedExpression = when (expression) {
		is Expression.BoolLiteral -> CheckedExpression.Constant(expression.line, Type.BOOL, expression.value)
		is Expression.StringLiteral -> CheckedExpression.Constant(expression.line, Type.STRING, expression.value)
		is Expression.Template -> checkTemplate(expression)
		is Expression.CharLiteral -> CheckedExpression.Constant(expression.line, Type.CHAR, expression.value)
		is Expression.NumberLiteral -> checkNumber(expression, required)
		is Expression.Variable -> constants[expression.name]
			?.let { CheckedExpression.Constant(expression.line, it.type, it.value) }
			?: findVariable(expression.line, expression.name)?.let { CheckedExpression.Variable(expression.line, it) }
			?: CheckedExpression.Invalid(expression.line)
		is Expression.Call -> checkCall(expression)
		is Expression.Unary -> checkUnary(expression, required)
		is Expression.Binary -> checkBinary(expression)
		is Expression.Conditional -> checkConditional(expression, required)
		is Expression.When -> checkWhen(expression, required)
		is Expression.Cast -> checkCast(expression)
		is Expression.Assign -> checkAssign(expression)
		is Expression.Increment -> checkIncrement(expression)
	}

	/** 値のある式を調べる。[required] があれば、その型の値にする。 */
	private fun checkValue(expression: Expression, required: Type? = null): CheckedExpression {
		val value = checkOperand(expression, required)
		return when {
			required == null || value.type == required -> value
			required == Type.UNKNOWN || value.type == Type.UNKNOWN -> value
			value.type widensTo required -> value.convertTo(required)
			else -> invalid(expression.line, ErrorKind.TYPE_MISMATCH, required.sourceName, value.type.sourceName)
		}
	}

	private fun checkTemplate(template: Expression.Template): CheckedExpression {
		val parts = template.parts.map { checkValue(it) }
		// 定数だけを埋め込んだ結果は、埋め込みの無い文字列と同じように扱う。
		val constants = parts.filterIsInstance<CheckedExpression.Constant>()
		if (constants.size == parts.size) {
			return CheckedExpression.Constant(template.line, Type.STRING, constants.joinToString("") { toText(it.value) })
		}
		if (parts.any { it.type == Type.UNKNOWN }) return CheckedExpression.Invalid(template.line)
		val texts = parts.map { part ->
			if (part is CheckedExpression.Constant) {
				CheckedExpression.Constant(part.line, Type.STRING, toText(part.value))
			} else {
				CheckedExpression.ToText(part.line, part)
			}
		}
		return CheckedExpression.Template(template.line, texts)
	}

	private fun checkNumber(literal: Expression.NumberLiteral, required: Type?): CheckedExpression {
		val default = literal.defaultType
		val type = required?.takeIf { literal.suffix.isEmpty() && default widensTo it } ?: default
		val value = parseNumber(literal.text.dropLast(literal.suffix.length), type)
		return when {
			value != null -> CheckedExpression.Constant(literal.line, type, value)
			// 必要な型が分かれば、範囲に収まるかもしれない。
			literal.suffix.isEmpty() && required == Type.UNKNOWN -> CheckedExpression.Invalid(literal.line)
			else -> invalid(literal.line, ErrorKind.NUMBER_OUT_OF_RANGE, literal.text, type.sourceName)
		}
	}

	private fun checkUnary(unary: Expression.Unary, required: Type?): CheckedExpression {
		val operator = unary.operator
		val value = checkOperand(unary.value, required.takeIf { operator.isSign })
		return when {
			value.type == Type.UNKNOWN -> CheckedExpression.Invalid(unary.line)
			!operator.accepts(value.type) ->
				invalid(unary.line, ErrorKind.INVALID_OPERAND, operator.symbol, value.type.sourceName)
			operator == UnaryOperator.PLUS -> value
			else -> CheckedExpression.Unary(unary.line, operator, value)
		}
	}

	private fun checkBinary(binary: Expression.Binary): CheckedExpression {
		val operator = binary.operator
		// 整数だけの演算では、リテラルを相手の型に合わせない。
		val canWiden = operator.accepts(Type.FLOAT)
		val left: CheckedExpression
		val right: CheckedExpression
		val rightLiteral = binary.right.literalType
		if (!canWiden || binary.left.literalType == null || rightLiteral != null) {
			left = checkOperand(binary.left, rightLiteral.takeIf { canWiden })
			right = checkOperand(binary.right, left.type.takeIf { canWiden })
		} else {
			// 左のリテラルの型は、右の型で決まる。
			right = checkOperand(binary.right)
			left = checkOperand(binary.left, right.type)
		}
		if (left.type == Type.UNKNOWN || right.type == Type.UNKNOWN) return CheckedExpression.Invalid(binary.line)

		// シフトでは、右側は `int` のままで、結果は左側の型になる。
		val type = when {
			!operator.isShift -> left.type commonWith right.type
			right.type == Type.INT -> left.type
			else -> null
		}
		if (type == null || !operator.accepts(type)) {
			return invalid(
				binary.line, ErrorKind.INVALID_OPERANDS,
				operator.symbol, left.type.sourceName, right.type.sourceName,
			)
		}
		val convertedRight = if (operator.isShift) right else right.convertTo(type)
		return CheckedExpression.Binary(binary.line, operator, left.convertTo(type), convertedRight)
	}

	private fun checkConditional(conditional: Expression.Conditional, required: Type?): CheckedExpression {
		val line = conditional.line
		val condition = checkValue(conditional.condition, Type.BOOL)
		val whenTrue = checkExpression(conditional.whenTrue, required)
		val whenFalse = checkExpression(conditional.whenFalse, required)
		return when {
			whenTrue.type == Type.UNKNOWN || whenFalse.type == Type.UNKNOWN -> CheckedExpression.Invalid(line)
			whenTrue.type == whenFalse.type -> CheckedExpression.Conditional(line, condition, whenTrue, whenFalse)
			// 片方だけに値が無い。
			whenTrue.type == Type.NONE -> invalid(whenTrue.line, ErrorKind.NO_RETURN_VALUE)
			whenFalse.type == Type.NONE -> invalid(whenFalse.line, ErrorKind.NO_RETURN_VALUE)
			else -> invalid(
				line, ErrorKind.BRANCH_TYPE_MISMATCH,
				whenTrue.type.sourceName, whenFalse.type.sourceName,
			)
		}
	}

	private fun checkWhen(expression: Expression.When, required: Type?): CheckedExpression {
		val errorCount = errors.size
		val selection = checkSelection(expression.subject, expression.cases) { content ->
			content?.let { checkExpression(it, required) } ?: CheckedExpression.Invalid(expression.line)
		}
		val contents = selection.cases.map { it.content }
		val known = contents.filter { it.type != Type.UNKNOWN }
		// 一部にだけ値が無いときは、値のあるほうに揃える。
		val type = (known.find { it.type != Type.NONE } ?: known.firstOrNull())?.type
		for (content in known) {
			if (type == null || content.type == type) continue
			if (content.type == Type.NONE) {
				report(content.line, ErrorKind.NO_RETURN_VALUE)
			} else {
				report(content.line, ErrorKind.BRANCH_TYPE_MISMATCH, type.sourceName, content.type.sourceName)
			}
		}
		val operands = selection.cases.flatMap { it.values.orEmpty() } + selection.subject
		// 前の行の間違いで型が不明な変数があれば、この式のエラーは増えない。
		val isInvalid = errors.size > errorCount || (contents + operands).any { it.type == Type.UNKNOWN }
		if (type == null || isInvalid) return CheckedExpression.Invalid(expression.line)
		return CheckedExpression.When(expression.line, type, selection)
	}

	/** `when` の [subject] と [cases] の値を、`==` と同じ規則で比べられるようにする。中身は [checkContent] で調べる。 */
	private fun <T, R> checkSelection(
		subject: Expression?,
		cases: List<Case<T>>,
		checkContent: (T) -> R,
	): Selection<R> {
		// 調べる値のリテラルの型は `case` の値で決まるので、先に調べる。
		val literalType = subject?.literalType
		val values = cases.flatMap { it.values.orEmpty() }
		val checkedValues = values
			.filter { literalType != null && it.literalType == null }
			.associateWith { checkOperand(it) }
		val subjectTypes = values.mapNotNull { value ->
			val type = value.literalType ?: checkedValues[value]?.type
			if (type == Type.UNKNOWN) type else type?.let { literalType?.commonWith(it) }
		}.distinct()
		// 複数の型と比べるリテラルは、どの型とも比べられる `double` にする。
		val required = if (subjectTypes.size > 1) Type.DOUBLE else subjectTypes.singleOrNull()
		val checkedSubject = subject?.let { checkOperand(it, required) } ?: CheckedExpression.Invalid(0)
		val subjectType = checkedSubject.type

		val checkedCases = cases.map { case ->
			val operands = case.values?.map { value ->
				val operand = checkedValues[value] ?: checkOperand(value, subjectType)
				if (subjectType == Type.UNKNOWN || operand.type == Type.UNKNOWN) return@map operand

				val type = subjectType commonWith operand.type
				type?.let { operand.convertTo(it) } ?: invalid(
					value.line, ErrorKind.INVALID_OPERANDS,
					BinaryOperator.EQUAL.symbol, subjectType.sourceName, operand.type.sourceName,
				)
			}
			CheckedCase(operands, checkContent(case.content))
		}
		return Selection(checkedSubject, locals.add(subjectType, isReadOnly = true), checkedCases)
	}

	/** 値のある式を調べる。[checkValue] と違い、[required] の型の値にはしない。 */
	private fun checkOperand(expression: Expression, required: Type? = null): CheckedExpression {
		val value = checkExpression(expression, required)
		return if (value.type == Type.NONE) invalid(expression.line, ErrorKind.NO_RETURN_VALUE) else value
	}

	private fun checkCast(cast: Expression.Cast): CheckedExpression {
		val value = checkValue(cast.value)
		val from = value.type
		val to = cast.type
		return when {
			from == Type.UNKNOWN -> CheckedExpression.Invalid(cast.line)
			from == to || from.isCastable && to.isCastable -> value.convertTo(to)
			else -> invalid(cast.line, ErrorKind.INVALID_CAST, from.sourceName, to.sourceName)
		}
	}

	private fun checkAssign(assign: Expression.Assign): CheckedExpression {
		val target = assign.target
		val variable = findTarget(target)
		if (variable == null) {
			checkValue(assign.value, Type.UNKNOWN)
			return CheckedExpression.Invalid(assign.line)
		}

		if (variable.isReadOnly) report(target.line, ErrorKind.READ_ONLY_VARIABLE, target.name)
		val value = assign.operator?.let { Expression.Binary(assign.line, it, target, assign.value) } ?: assign.value
		return CheckedExpression.Assign(assign.line, variable, checkValue(value, variable.type))
	}

	private fun checkIncrement(increment: Expression.Increment): CheckedExpression {
		val line = increment.line
		val target = increment.target
		val operator = increment.operator
		val variable = findTarget(target) ?: return CheckedExpression.Invalid(line)
		val type = variable.type
		if (type == Type.UNKNOWN) return CheckedExpression.Invalid(line)
		if (!type.isNumber) return invalid(line, ErrorKind.INVALID_OPERAND, operator.symbol.repeat(2), type.sourceName)

		if (variable.isReadOnly) report(target.line, ErrorKind.READ_ONLY_VARIABLE, target.name)
		val one = CheckedExpression.Constant(line, type, parseNumber("1", type) ?: return CheckedExpression.Invalid(line))
		val value = CheckedExpression.Binary(line, operator, CheckedExpression.Variable(line, variable), one)
		return CheckedExpression.Assign(line, variable, value, increment.isPostfix)
	}

	private fun checkCall(call: Expression.Call): CheckedExpression {
		val line = call.line
		return when (call.name) {
			"print" -> checkArgument(call)?.let { CheckedExpression.Print(line, CheckedExpression.ToText(it.line, it)) }
			"run" -> checkArgument(call, Type.STRING)?.let { CheckedExpression.Run(line, it, locals.commandText) }
			"runOrThrow" -> checkArgument(call, Type.STRING)?.let { CheckedExpression.RunOrThrow(line, it) }
			"test" -> checkArgument(call, Type.STRING)?.let { checkTest(line, it) }
			else -> {
				for (argument in call.arguments) checkValue(argument)
				report(line, ErrorKind.UNSUPPORTED_SYNTAX, call.name)
				null
			}
		} ?: CheckedExpression.Invalid(line)
	}

	private fun checkTest(line: Int, condition: CheckedExpression): CheckedExpression {
		val prefix = CheckedExpression.Constant(line, Type.STRING, "execute if ")
		val command = CheckedExpression.Template(line, listOf(prefix, condition))
		val result = CheckedExpression.Run(line, command, locals.commandText)
		val zero = CheckedExpression.Constant(line, Type.INT, 0)
		return CheckedExpression.Binary(line, BinaryOperator.NOT_EQUAL, result, zero)
	}

	/** 引数を 1 つだけ受け取る関数の引数を調べる。数が違えば、エラーを報告して null を返す。 */
	private fun checkArgument(call: Expression.Call, required: Type? = null): CheckedExpression? {
		val argument = call.arguments.singleOrNull()
		if (argument != null) return checkValue(argument, required)

		for (extra in call.arguments) checkValue(extra)
		report(call.line, ErrorKind.WRONG_ARGUMENT_COUNT, call.name, "1", "${call.arguments.size}")
		return null
	}

	private fun invalid(line: Int, kind: ErrorKind, vararg args: String): CheckedExpression {
		report(line, kind, *args)
		return CheckedExpression.Invalid(line)
	}

	private fun report(line: Int, kind: ErrorKind, vararg args: String) {
		errors += CompileError(source.path, line, kind, args.toList())
	}
}

private fun CheckedExpression.convertTo(target: Type): CheckedExpression =
	if (type == target) this else CheckedExpression.Convert(line, target, this)

/** ほかの式に合わせずに読んだときの型。 */
private val Expression.NumberLiteral.defaultType: Type
	get() = when (suffix) {
		"b" -> Type.BYTE
		"s" -> Type.SHORT
		"l" -> Type.LONG
		"f" -> Type.FLOAT
		"d" -> Type.DOUBLE
		else -> if (isDecimal) Type.FLOAT else Type.INT
	}

/** 符号だけが付いた数値リテラルか、それを選ぶことのある式なら、最初のリテラルの型。ほかの式では null。 */
private val Expression.literalType: Type?
	get() = when (this) {
		is Expression.NumberLiteral -> defaultType
		is Expression.Unary -> if (operator.isSign) value.literalType else null
		is Expression.Conditional -> whenTrue.literalType ?: whenFalse.literalType
		is Expression.When -> cases.firstNotNullOfOrNull { it.content?.literalType }
		else -> null
	}

private val UnaryOperator.isSign: Boolean
	get() = this == UnaryOperator.NEGATE || this == UnaryOperator.PLUS

private fun UnaryOperator.accepts(type: Type): Boolean = when (this) {
	UnaryOperator.NOT -> type == Type.BOOL
	UnaryOperator.COMPLEMENT -> type.isInteger
	UnaryOperator.NEGATE, UnaryOperator.PLUS -> type.isNumber
}

private val BinaryOperator.isShift: Boolean
	get() = when (this) {
		BinaryOperator.SHIFT_LEFT, BinaryOperator.SHIFT_RIGHT, BinaryOperator.UNSIGNED_SHIFT_RIGHT -> true
		else -> false
	}

/** 自動変換で両側を [type] に揃えた後、計算できるか。シフトでは、[type] は左側の型。 */
private fun BinaryOperator.accepts(type: Type): Boolean = when (this) {
	BinaryOperator.ADD -> type.isNumber || type == Type.STRING
	BinaryOperator.SUBTRACT, BinaryOperator.MULTIPLY, BinaryOperator.DIVIDE, BinaryOperator.REMAINDER,
	BinaryOperator.POWER,
	-> type.isNumber
	BinaryOperator.SHIFT_LEFT, BinaryOperator.SHIFT_RIGHT, BinaryOperator.UNSIGNED_SHIFT_RIGHT,
	BinaryOperator.AND, BinaryOperator.XOR, BinaryOperator.OR,
	-> type.isInteger
	BinaryOperator.EQUAL, BinaryOperator.NOT_EQUAL -> true
	BinaryOperator.LESS, BinaryOperator.LESS_OR_EQUAL, BinaryOperator.GREATER, BinaryOperator.GREATER_OR_EQUAL,
	-> type.isNumber || type == Type.CHAR
	BinaryOperator.LOGICAL_AND, BinaryOperator.LOGICAL_OR -> type == Type.BOOL
}

/** 互いにキャストできる型か。 */
private val Type.isCastable: Boolean
	get() = isNumber || this == Type.CHAR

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

/** 行頭の語が、これに一致する文字だけなら、直後に埋め込んだ値と合わせて 1 つのコマンドの名前になりうる。 */
private val COMMAND_NAME = Regex("[A-Za-z0-9_.:-]*")

private val ZERO = Regex("""-?(?:0[xb]0+(?:p.*)?|[0.]+(?:e.*)?)""")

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

	fun check(script: List<Statement>): CheckedBody {
		val statements = checkBlock(script)
		AssignmentChecker(::report).checkBlock(statements)
		return CheckedBody(statements, locals)
	}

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
		is Statement.Invalid -> unreadable(statement.line)
	}

	/** 代入や `break` が書かれていたかもしれない、間違いのある文。 */
	private fun unreadable(line: Int) = CheckedStatement.Evaluate(line, CheckedExpression.Invalid(line, parts = null))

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

	private fun checkJump(statement: Statement.Jump): CheckedStatement {
		val label = statement.label
		val loop = loops.lastOrNull { label == null || it.label == label }
		when {
			loop != null -> return CheckedStatement.Jump(statement.line, statement.kind, loop)
			label == null || loops.isEmpty() -> report(statement.line, ErrorKind.JUMP_OUTSIDE_LOOP, statement.kind.keyword)
			else -> report(statement.line, ErrorKind.UNKNOWN_LABEL, label)
		}
		return unreadable(statement.line)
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
		val line = statement.line
		val name = statement.name
		val value = statement.value?.let { checkValue(it, statement.type) }
		val constant = if (statement.kind == DeclarationKind.CONST) value?.let { checkConstant(it) } else null
		if (name in variables || name in constants) {
			report(line, ErrorKind.DUPLICATE_VARIABLE, name)
			addUnknownVariable(name)
			// 宣言済みの変数への代入のつもりだったかもしれない。
			return unreadable(line)
		}
		if (constant != null) {
			constants[name] = constant
			return null
		}
		if (statement.kind == DeclarationKind.CONST) {
			addUnknownVariable(name)
			return CheckedStatement.Evaluate(line, CheckedExpression.Invalid(line, listOfNotNull(value)))
		}
		val type = statement.type ?: value?.type ?: Type.UNKNOWN
		val variable = locals.add(type, isReadOnly = statement.kind == DeclarationKind.VAL, hasInitialValue = value != null)
		variables[name] = variable
		return if (value == null) {
			CheckedStatement.Declare(line, name, variable)
		} else {
			CheckedStatement.Evaluate(line, CheckedExpression.Assign(line, variable, value))
		}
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
			else -> invalid(
				expression.line, ErrorKind.TYPE_MISMATCH, required.sourceName, value.type.sourceName,
				parts = listOf(value),
			)
		}
	}

	private fun checkTemplate(template: Expression.Template): CheckedExpression {
		val parts = template.parts.map { checkValue(it) }
		// 定数だけを埋め込んだ結果は、埋め込みの無い文字列と同じように扱う。
		val constants = parts.filterIsInstance<CheckedExpression.Constant>()
		if (constants.size == parts.size) {
			return CheckedExpression.Constant(template.line, Type.STRING, constants.joinToString("") { toText(it.value) })
		}
		if (parts.any { it.type == Type.UNKNOWN }) return CheckedExpression.Invalid(template.line, parts)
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
			value.type == Type.UNKNOWN -> CheckedExpression.Invalid(unary.line, listOf(value))
			!operator.accepts(value.type) ->
				invalid(unary.line, ErrorKind.INVALID_OPERAND, operator.symbol, value.type.sourceName, parts = listOf(value))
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
		val operands = listOf(left, right)
		if (operands.any { it.type == Type.UNKNOWN }) return CheckedExpression.Invalid(binary.line, operands)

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
				parts = operands,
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
		val result = CheckedExpression.Conditional(line, condition, whenTrue, whenFalse)
		val parts = listOf(result)
		return when {
			whenTrue.type == Type.UNKNOWN || whenFalse.type == Type.UNKNOWN -> CheckedExpression.Invalid(line, parts)
			whenTrue.type == whenFalse.type -> result
			// 片方だけに値が無い。
			whenTrue.type == Type.NONE -> invalid(whenTrue.line, ErrorKind.NO_RETURN_VALUE, parts = parts)
			whenFalse.type == Type.NONE -> invalid(whenFalse.line, ErrorKind.NO_RETURN_VALUE, parts = parts)
			else -> invalid(
				line, ErrorKind.BRANCH_TYPE_MISMATCH,
				whenTrue.type.sourceName, whenFalse.type.sourceName,
				parts = parts,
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
		val result = CheckedExpression.When(expression.line, type ?: Type.UNKNOWN, selection)
		return if (type == null || isInvalid) CheckedExpression.Invalid(expression.line, listOf(result)) else result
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
					parts = listOf(operand),
				)
			}
			CheckedCase(operands, checkContent(case.content))
		}
		return Selection(checkedSubject, locals.add(subjectType, isReadOnly = true), checkedCases)
	}

	/** 値のある式を調べる。[checkValue] と違い、[required] の型の値にはしない。 */
	private fun checkOperand(expression: Expression, required: Type? = null): CheckedExpression {
		val value = checkExpression(expression, required)
		if (value.type != Type.NONE) return value
		return invalid(expression.line, ErrorKind.NO_RETURN_VALUE, parts = listOf(value))
	}

	private fun checkCast(cast: Expression.Cast): CheckedExpression {
		val value = checkValue(cast.value)
		val from = value.type
		val to = cast.type
		return when {
			from == Type.UNKNOWN -> CheckedExpression.Invalid(cast.line, listOf(value))
			from == to || from.isCastable && to.isCastable -> value.convertTo(to)
			else -> invalid(cast.line, ErrorKind.INVALID_CAST, from.sourceName, to.sourceName, parts = listOf(value))
		}
	}

	private fun checkAssign(assign: Expression.Assign): CheckedExpression {
		val target = assign.target
		val variable = findTarget(target)
		if (variable == null) {
			checkValue(assign.value, Type.UNKNOWN)
			return CheckedExpression.Invalid(assign.line, parts = null)
		}

		if (variable.isReadOnly && variable.hasInitialValue) report(target.line, ErrorKind.READ_ONLY_VARIABLE, target.name)
		val value = assign.operator?.let { Expression.Binary(assign.line, it, target, assign.value) } ?: assign.value
		return CheckedExpression.Assign(target.line, variable, checkValue(value, variable.type))
	}

	private fun checkIncrement(increment: Expression.Increment): CheckedExpression {
		val line = increment.line
		val target = increment.target
		val operator = increment.operator
		val variable = findTarget(target) ?: return CheckedExpression.Invalid(line)
		val type = variable.type
		if (type == Type.UNKNOWN) return CheckedExpression.Invalid(line)
		if (!type.isNumber) return invalid(line, ErrorKind.INVALID_OPERAND, operator.symbol.repeat(2), type.sourceName)

		if (variable.isReadOnly && variable.hasInitialValue) report(target.line, ErrorKind.READ_ONLY_VARIABLE, target.name)
		val one = CheckedExpression.Constant(line, type, parseNumber("1", type) ?: return CheckedExpression.Invalid(line))
		val value = CheckedExpression.Binary(line, operator, CheckedExpression.Variable(target.line, variable), one)
		return CheckedExpression.Assign(target.line, variable, value, increment.isPostfix)
	}

	private fun checkCall(call: Expression.Call): CheckedExpression {
		val line = call.line
		return when (call.name) {
			"print" -> checkArgument(call) { CheckedExpression.Print(line, CheckedExpression.ToText(it.line, it)) }
			"run" -> checkArgument(call, Type.STRING) { CheckedExpression.Run(line, it, locals.commandText) }
			"runOrThrow" -> checkArgument(call, Type.STRING) { CheckedExpression.RunOrThrow(line, it) }
			"test" -> checkArgument(call, Type.STRING) { checkTest(line, it) }
			else -> {
				val arguments = call.arguments.map { checkValue(it) }
				invalid(line, ErrorKind.UNSUPPORTED_SYNTAX, call.name, parts = arguments)
			}
		}
	}

	private fun checkTest(line: Int, condition: CheckedExpression): CheckedExpression {
		val prefix = CheckedExpression.Constant(line, Type.STRING, "execute if ")
		val command = CheckedExpression.Template(line, listOf(prefix, condition))
		val result = CheckedExpression.Run(line, command, locals.commandText)
		val zero = CheckedExpression.Constant(line, Type.INT, 0)
		return CheckedExpression.Binary(line, BinaryOperator.NOT_EQUAL, result, zero)
	}

	/** 引数を 1 つだけ受け取る関数の引数を調べ、[create] に渡す。数が違えば、エラーを報告する。 */
	private fun checkArgument(
		call: Expression.Call,
		required: Type? = null,
		create: (CheckedExpression) -> CheckedExpression,
	): CheckedExpression {
		val argument = call.arguments.singleOrNull()
		if (argument != null) return create(checkValue(argument, required))

		val arguments = call.arguments.map { checkValue(it) }
		return invalid(call.line, ErrorKind.WRONG_ARGUMENT_COUNT, call.name, "1", "${arguments.size}", parts = arguments)
	}

	/** エラーを報告する。[parts] は [CheckedExpression.Invalid.parts] になる。 */
	private fun invalid(
		line: Int,
		kind: ErrorKind,
		vararg args: String,
		parts: List<CheckedExpression> = emptyList(),
	): CheckedExpression {
		report(line, kind, *args)
		return CheckedExpression.Invalid(line, parts)
	}

	private fun report(line: Int, kind: ErrorKind, vararg args: String) {
		errors += CompileError(source.path, line, kind, args.toList())
	}
}

/**
 * 初期値の無い変数の、ある場所まで来たときの状態。変数を宣言する前は、どちらの集合にも入らない。
 *
 * @property unassigned 値が入っていない可能性のある変数。ほかの変数には、必ず値が入っている。
 * @property assigned 値が入っている可能性のある変数。
 */
private class Assignments(val unassigned: Set<LocalVariable>, val assigned: Set<LocalVariable>)

/** 2 つの道筋が合流した後の状態。到達しない道筋は null で表し、結果に影響しない。 */
private infix fun Assignments?.or(other: Assignments?): Assignments? = when {
	this == null || this === other -> other
	other == null -> this
	else -> Assignments(unassigned + other.unassigned, assigned + other.assigned)
}

/**
 * 1 つの関数の中身を実行する順にたどり、値が入っていない可能性のある変数の使用と、`val` への 2 回目の代入を調べる。
 *
 * [Checker] はリテラルの型を決めるために実行と違う順で式を調べることがあるので、検査済みの木を別にたどる。
 */
private class AssignmentChecker(private val report: (line: Int, kind: ErrorKind, name: String) -> Unit) {
	/** 今の場所の状態。到達しない場所では null で、間違いを報告しない。 */
	private var state: Assignments? = NOTHING_DECLARED

	/** 一番内側のループの外で宣言された変数。ループの中で代入すると、2 回以上実行される可能性がある。 */
	private var outerVariables = emptySet<LocalVariable>()

	/** ループを `break` で抜けるときの状態。 */
	private val breakStates = mutableMapOf<Loop, Assignments?>()

	private val names = mutableMapOf<LocalVariable, String>()

	fun checkBlock(statements: List<CheckedStatement>) {
		for (statement in statements) checkStatement(statement)
	}

	private fun checkStatement(statement: CheckedStatement) {
		when (statement) {
			is CheckedStatement.Command -> checkExpression(statement.command)
			is CheckedStatement.Evaluate -> checkExpression(statement.expression)
			is CheckedStatement.Declare -> {
				names[statement.variable] = statement.name
				state = state?.let { Assignments(it.unassigned + statement.variable, it.assigned) }
			}
			is CheckedStatement.If -> {
				var end: Assignments? = null
				for (branch in statement.branches) {
					if (branch.condition != null) checkExpression(branch.condition)
					val next = state.takeIf { branch.condition != null }
					checkBlock(branch.body)
					end = end or state
					state = next
				}
				state = end or state
			}
			is CheckedStatement.When -> checkSelection(statement.selection) { checkBlock(it) }
			is CheckedStatement.While -> checkWhile(statement)
			is CheckedStatement.Jump -> {
				if (statement.kind == JumpKind.BREAK) breakStates[statement.loop] = breakStates[statement.loop] or state
				state = null
			}
		}
	}

	private fun checkWhile(statement: CheckedStatement.While) {
		val previousOuterVariables = outerVariables
		outerVariables = state?.let { it.unassigned + it.assigned }.orEmpty()
		val condition = statement.condition
		checkExpression(condition)
		// 条件が定数の true なら、`break` でしか抜けない。
		val end = state.takeUnless { condition is CheckedExpression.Constant && condition.value == true }
		checkBlock(statement.body)
		outerVariables = previousOuterVariables
		state = end or breakStates[statement.loop]
	}

	private fun <T> checkSelection(selection: Selection<T>, checkContent: (T) -> Unit) {
		checkExpression(selection.subject)
		var end: Assignments? = null
		for (case in selection.cases) {
			// 値が合うと、その後の値は計算しない。
			val matched = case.values.orEmpty().map { value ->
				checkExpression(value)
				state
			}
			val next = state.takeIf { case.values != null }
			if (matched.isNotEmpty()) state = matched.reduce { first, second -> first or second }
			checkContent(case.content)
			end = end or state
			state = next
		}
		state = end or state
	}

	private fun checkExpression(expression: CheckedExpression) {
		when (expression) {
			is CheckedExpression.Constant -> {}
			is CheckedExpression.Variable -> checkUse(expression)
			is CheckedExpression.Unary -> checkExpression(expression.value)
			is CheckedExpression.Binary -> {
				checkExpression(expression.left)
				val skipped = state
				checkExpression(expression.right)
				val operator = expression.operator
				if (operator == BinaryOperator.LOGICAL_AND || operator == BinaryOperator.LOGICAL_OR) state = skipped or state
			}
			is CheckedExpression.Conditional -> {
				checkExpression(expression.condition)
				val start = state
				checkExpression(expression.whenTrue)
				val end = state
				state = start
				checkExpression(expression.whenFalse)
				state = end or state
			}
			is CheckedExpression.When -> checkSelection(expression.selection) { checkExpression(it) }
			is CheckedExpression.Assign -> {
				checkExpression(expression.value)
				assign(expression)
			}
			is CheckedExpression.Convert -> checkExpression(expression.value)
			is CheckedExpression.ToText -> checkExpression(expression.value)
			is CheckedExpression.Template -> for (part in expression.parts) checkExpression(part)
			is CheckedExpression.Run -> checkExpression(expression.command)
			is CheckedExpression.RunOrThrow -> checkExpression(expression.command)
			is CheckedExpression.Print -> checkExpression(expression.text)
			is CheckedExpression.Invalid -> {
				val parts = expression.parts
				if (parts != null) {
					for (part in parts) checkExpression(part)
				} else if (state != null) {
					// どの変数に値が入ったか分からないので、ここまでに宣言した変数については、以後の間違いを報告しない。
					state = NOTHING_DECLARED
				}
			}
		}
	}

	private fun checkUse(use: CheckedExpression.Variable) {
		val current = state ?: return
		val variable = use.variable
		if (variable !in current.unassigned) return
		report(use.line, ErrorKind.UNASSIGNED_VARIABLE, names.getValue(variable))
		// 同じ原因の間違いを、後の行で繰り返さない。
		state = Assignments(current.unassigned - variable, current.assigned)
	}

	private fun assign(assign: CheckedExpression.Assign) {
		val current = state ?: return
		val variable = assign.variable
		if (variable !in current.unassigned && variable !in current.assigned) return
		if (variable.isReadOnly && (variable in current.assigned || variable in outerVariables)) {
			report(assign.line, ErrorKind.READ_ONLY_VARIABLE, names.getValue(variable))
		}
		state = Assignments(current.unassigned - variable, current.assigned + variable)
	}

	private companion object {
		val NOTHING_DECLARED = Assignments(emptySet(), emptySet())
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

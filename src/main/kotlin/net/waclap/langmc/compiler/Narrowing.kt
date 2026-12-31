// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/**
 * ある場所で確認できている、ローカル変数の値の型。
 *
 * [types] に無い変数は、宣言した型のままとする。確認の書かれた式に間違いがあった変数は、[Type.UNKNOWN] にする。
 * [isReachable] が false なら、処理はこの場所に到達しない。
 */
internal class Flow(val types: Map<LocalVariable, Type> = emptyMap(), val isReachable: Boolean = true) {
	/** 処理が到達しない場所の状態。 */
	val unreachable: Flow
		get() = Flow(types, isReachable = false)

	/** [variable] の値が [type] であると確認した後の状態。 */
	fun narrow(variable: LocalVariable, type: Type): Flow = Flow(types + (variable to type), isReachable)

	/** [variables] に代入した後の状態。 */
	operator fun minus(variables: Set<LocalVariable>): Flow = Flow(types - variables, isReachable)

	/** この状態か [other] から合流した後の状態。両方で確認できている変数だけを残す。 */
	infix fun or(other: Flow): Flow {
		if (isReachable != other.isReachable) return if (isReachable) this else other
		val merged = (types.keys + other.types.keys).mapNotNull { variable ->
			val type = types[variable]
			val otherType = other.types[variable]
			when {
				type == Type.UNKNOWN || otherType == Type.UNKNOWN -> variable to Type.UNKNOWN
				type == null || otherType == null -> null
				type == otherType || otherType widensTo type -> variable to type
				type widensTo otherType -> variable to otherType
				// 確認した型には null が含まれないので、違うクラスでも、null ではないことは分かる。
				else -> variable to variable.type.withoutNull
			}
		}
		return Flow(merged.toMap(), isReachable)
	}
}

/** 条件の [value] と、その値が true のときと false のときの状態。 */
internal class Condition(val value: CheckedExpression, val whenTrue: Flow, val whenFalse: Flow)

/** 文と式の中で代入される変数の名前を集める。 */
internal class AssignedNames {
	private val collected = mutableSetOf<String>()

	val names: Set<String>
		get() = collected

	fun addAll(statements: List<Statement>) = statements.forEach(::add)

	private fun add(statement: Statement) {
		when (statement) {
			is Statement.Command -> add(statement.command)
			is Statement.Evaluate -> add(statement.expression)
			is Statement.Declare -> add(statement.value)
			is Statement.Receive -> add(statement.value)
			is Statement.Destructure -> add(statement.value)
			is Statement.If -> for (branch in statement.branches) {
				add(branch.condition)
				addAll(branch.body)
			}
			is Statement.When -> addSelection(statement.subject, statement.cases, ::addAll)
			is Statement.While -> {
				add(statement.condition)
				addAll(statement.body)
			}
			is Statement.SourceBlock -> {
				for (modifier in statement.modifiers) add(modifier.argument)
				addAll(statement.body)
			}
			is Statement.Return -> statement.values.forEach(::add)
			is Statement.Try -> {
				addAll(statement.body)
				for (clause in statement.catches) addAll(clause.body)
				addAll(statement.finallyBody.orEmpty())
			}
			is Statement.Throw -> add(statement.value)
			is Statement.Jump, is Statement.Pass, is Statement.InvalidDeclare, is Statement.Invalid -> {}
		}
	}

	private fun <T> addSelection(subject: Expression?, cases: List<Case<T>>, addContent: (T) -> Unit) {
		add(subject)
		for (case in cases) {
			case.values?.forEach(::add)
			addContent(case.content)
		}
	}

	fun add(expression: Expression?) {
		when (expression) {
			is Expression.Assign -> {
				addTarget(expression.target)
				add(expression.value)
			}
			is Expression.Increment -> addTarget(expression.target)
			is Expression.Template -> expression.parts.forEach(::add)
			is Expression.New -> addArguments(expression.arguments)
			is Expression.SuperCall -> addArguments(expression.arguments)
			is Expression.Member -> add(expression.receiver)
			is Expression.Call -> {
				add(expression.receiver)
				addArguments(expression.arguments)
			}
			is Expression.Index -> {
				add(expression.receiver)
				expression.indices.forEach(::add)
			}
			is Expression.Invoke -> {
				add(expression.target)
				addArguments(expression.arguments)
			}
			is Expression.Literal -> expression.values.forEach(::add)
			is Expression.Unary -> add(expression.value)
			is Expression.Binary -> {
				add(expression.left)
				add(expression.right)
			}
			is Expression.Infix -> {
				add(expression.left)
				add(expression.right)
			}
			is Expression.IsNull -> add(expression.value)
			is Expression.Elvis -> {
				add(expression.left)
				add(expression.right)
			}
			is Expression.Conditional -> {
				add(expression.condition)
				add(expression.whenTrue)
				add(expression.whenFalse)
			}
			is Expression.When -> addSelection(expression.subject, expression.cases, ::add)
			is Expression.Cast -> add(expression.value)
			is Expression.Is -> add(expression.value)
			is Expression.NumberLiteral, is Expression.BoolLiteral, is Expression.StringLiteral, is Expression.CharLiteral,
			is Expression.Null, is Expression.Variable, is Expression.This, is Expression.Instance, is Expression.TypePattern, null,
			-> {}
		}
	}

	private fun addTarget(target: Expression) {
		if (target is Expression.Variable) collected += target.name else add(target)
	}

	private fun addArguments(arguments: List<Argument>) {
		for (argument in arguments) add(argument.value)
	}
}

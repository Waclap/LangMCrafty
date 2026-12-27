// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.util.BitSet

/**
 * 初期値の無い変数の、ある場所まで来たときの状態。変数を宣言する前は、どちらの集合にも入らない。
 *
 * 集合の要素は [LocalVariable.index]。変数が多くても複製に時間がかからないように、ビットで表す。作った後は変更しない。
 *
 * @property unassigned 値が入っていない可能性のある変数。ほかの変数には、必ず値が入っている。
 * @property assigned 値が入っている可能性のある変数。
 */
private class Assignments(val unassigned: BitSet, val assigned: BitSet)

private operator fun BitSet.contains(variable: LocalVariable): Boolean = this[variable.index]

private operator fun BitSet.plus(variable: LocalVariable): BitSet = copy().apply { set(variable.index) }

private operator fun BitSet.minus(variable: LocalVariable): BitSet = copy().apply { clear(variable.index) }

private operator fun BitSet.plus(other: BitSet): BitSet = copy().apply { or(other) }

private fun BitSet.copy() = clone() as BitSet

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
internal class AssignmentChecker(private val report: (line: Int, kind: ErrorKind, name: String) -> Unit) {
	/** 今の場所の状態。到達しない場所では null で、間違いを報告しない。 */
	private var state: Assignments? = NOTHING_DECLARED

	/** 一番内側の `while` か execute 的構文の外で宣言された変数。ブロックの中で代入すると、2 回以上実行される可能性がある。 */
	private var outerVariables = BitSet()

	/** `while` か execute 的構文を `break` で抜けるときの状態。 */
	private val breakStates = mutableMapOf<Loop, Assignments?>()

	private val names = mutableMapOf<LocalVariable, String>()

	/** 間違いを報告済みの定数の式を調べているか。 */
	private var isInInvalidConstant = false

	/** [checkBlock] で調べた文の後に到達する可能性があるか。 */
	val isEndReached: Boolean
		get() = state != null

	fun checkBlock(statements: List<CheckedStatement>) {
		for (statement in statements) checkStatement(statement)
	}

	private fun checkStatement(statement: CheckedStatement) {
		when (statement) {
			is CheckedStatement.Command -> checkExpression(statement.command)
			is CheckedStatement.Evaluate -> checkExpression(statement.expression)
			is CheckedStatement.InvalidConstant -> {
				isInInvalidConstant = true
				checkExpression(statement.value)
				isInInvalidConstant = false
			}
			is CheckedStatement.Receive -> checkExpression(statement.value)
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
			is CheckedStatement.SourceBlock -> {
				checkExpression(statement.modifiers)
				val end = state
				checkRepeated { checkBlock(statement.body) }
				state = end or breakStates[statement.loop]
			}
			is CheckedStatement.Jump -> {
				if (statement.kind == JumpKind.BREAK) breakStates[statement.loop] = breakStates[statement.loop] or state
				state = null
			}
			is CheckedStatement.Return -> {
				for (value in statement.values) checkExpression(value)
				state = null
			}
		}
	}

	private fun checkWhile(statement: CheckedStatement.While) {
		var end: Assignments? = null
		checkRepeated {
			val condition = statement.condition
			checkExpression(condition)
			// 条件が定数の true なら、`break` でしか抜けない。条件に間違いがあれば、true のつもりだったかもしれない。
			val isEndless = condition is CheckedExpression.Constant && condition.value == true
			end = state.takeUnless { isEndless || condition.type == Type.UNKNOWN }
			checkBlock(statement.body)
		}
		state = end or breakStates[statement.loop]
	}

	/** 2 回以上実行される可能性のある部分を、[check] で調べる。 */
	private inline fun checkRepeated(check: () -> Unit) {
		val previousOuterVariables = outerVariables
		outerVariables = state?.let { it.unassigned + it.assigned } ?: BitSet()
		check()
		outerVariables = previousOuterVariables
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
			is CheckedExpression.Call -> for (argument in expression.arguments) checkExpression(argument)
			is CheckedExpression.WithTemporaries -> {
				for (temporary in expression.temporaries) checkExpression(temporary)
				checkExpression(expression.value)
			}
			is CheckedExpression.Run -> checkExpression(expression.command)
			is CheckedExpression.RunOrThrow -> checkExpression(expression.command)
			is CheckedExpression.Print -> checkExpression(expression.text)
			is CheckedExpression.Calculate -> {
				checkExpression(expression.left)
				checkExpression(expression.right)
			}
			is CheckedExpression.Format -> {
				checkExpression(expression.value)
				checkExpression(expression.digits)
			}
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
		if (variable !in current.unassigned || isInInvalidConstant) return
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
		val NOTHING_DECLARED = Assignments(BitSet(), BitSet())
	}
}

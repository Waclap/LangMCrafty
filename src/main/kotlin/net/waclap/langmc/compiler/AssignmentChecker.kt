// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.util.BitSet

/**
 * 初期値の無い変数とフィールドの、ある場所まで来たときの状態。変数を宣言する前は、どちらの集合にも入らない。
 *
 * 集合の要素は、[LocalVariable.index] か、[ConstructorFields] が割り当てた番号。変数が多くても複製に時間がかからないように、ビットで表す。作った後は変更しない。
 *
 * @property unassigned 値が入っていない可能性のある変数。ほかの変数には、必ず値が入っている。
 * @property assigned 値が入っている可能性のある変数。
 */
private class Assignments(val unassigned: BitSet, val assigned: BitSet)

private operator fun BitSet.contains(index: Int): Boolean = this[index]

private operator fun BitSet.plus(index: Int): BitSet = copy().apply { set(index) }

private operator fun BitSet.minus(index: Int): BitSet = copy().apply { clear(index) }

private operator fun BitSet.plus(other: BitSet): BitSet = copy().apply { or(other) }

private infix fun BitSet.intersect(other: BitSet): BitSet = copy().apply { and(other) }

private fun BitSet.copy() = clone() as BitSet

/** 2 つの道筋が合流した後の状態。到達しない道筋は null で表し、結果に影響しない。 */
private infix fun Assignments?.or(other: Assignments?): Assignments? = when {
	this == null || this === other -> other
	other == null -> this
	else -> Assignments(unassigned + other.unassigned, assigned + other.assigned)
}

/**
 * 調べるコンストラクターで値を入れるフィールド。
 *
 * @param fields 値を保存するフィールド。
 * @param firstIndex [fields] に順に割り当てる番号の最初のもの。ローカル変数の番号と重ならないようにする。
 * @property self `this` の値を入れた変数。
 * @property required 初期値の無いフィールドと、値を入れ忘れたときに報告する行。
 */
internal class ConstructorFields(
	val self: LocalVariable,
	fields: List<FieldSymbol>,
	val required: Map<FieldSymbol, Int>,
	firstIndex: Int,
) {
	private val indices = fields.withIndex().associate { (index, field) -> field to firstIndex + index }

	/** [field] に割り当てた番号。このコンストラクターで調べないフィールドでは null。 */
	operator fun get(field: FieldSymbol): Int? = indices[field]

	/** すべてのフィールドの番号。 */
	val all: BitSet = BitSet().apply { for (index in indices.values) set(index) }
}

/**
 * 1 つの関数の中身を実行する順にたどり、値が入っていない可能性のある変数の使用と、`val` への 2 回目の代入を調べる。
 *
 * コンストラクターでは、[fields] のフィールドも変数と同じように調べる。
 * [Checker] はリテラルの型を決めるために実行と違う順で式を調べることがあるので、検査済みの木を別にたどる。
 */
internal class AssignmentChecker(
	private val report: (line: Int, kind: ErrorKind, args: Array<out String>) -> Unit,
	private val fields: ConstructorFields? = null,
) {
	/** 今の場所の状態。到達しない場所では null で、間違いを報告しない。 */
	private var state: Assignments? = if (fields == null) NOTHING_DECLARED else Assignments(fields.all, BitSet())

	/** 一番内側の `while` か execute 的構文の外で宣言された変数と、フィールド。ブロックの中で代入すると、2 回以上実行される可能性がある。 */
	private var outerVariables = BitSet()

	/** `while` か execute 的構文を `break` で抜けるときの状態。`finally` のある `try` 文の中では、その `finally` へ進むときの状態を別に集める。 */
	private var breakStates = mutableMapOf<Loop, Assignments?>()

	/** 囲んでいる `try` 文に、`return` で戻る前に実行する `finally` があるか。 */
	private var returnsThroughFinally = false

	/** `return` で、一番内側の `finally` へ進むときの状態。 */
	private var returnState: Assignments? = null

	/** 一番内側の `try` 文でここまでに代入した変数とフィールド。その後で到達しなくなった道筋での代入も含む。 */
	private var assignedInTry = BitSet()

	private val names = mutableMapOf<LocalVariable, String>()

	/** 間違いを報告済みの定数の式を調べているか。 */
	private var isInInvalidConstant = false

	/** [checkBlock] で調べた文の後に到達する可能性があるか。 */
	val isEndReached: Boolean
		get() = state != null

	fun checkBlock(statements: List<CheckedStatement>) {
		for (statement in statements) checkStatement(statement)
	}

	/** コンストラクターがここで終わるとき、値を入れていない可能性のあるフィールドを報告する。 */
	fun checkMissingFields() {
		for ((field, line) in fields?.required.orEmpty()) {
			if (!isUnassigned(field)) continue
			reportError(line, ErrorKind.MISSING_FIELD_VALUE, field.name)
			markReported(field)
		}
	}

	private fun reportError(line: Int, kind: ErrorKind, vararg args: String) = report(line, kind, args)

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
				state = state?.let { Assignments(it.unassigned + statement.variable.index, it.assigned) }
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
				leaveFunction()
			}
			is CheckedStatement.Try -> {
				val finallyBody = statement.finallyBody
				if (finallyBody == null) checkCatches(statement) else checkFinally(statement, finallyBody)
			}
			is CheckedStatement.Throw -> {
				checkExpression(statement.value)
				state = null
			}
		}
	}

	/** `return` の値を計算した後の状態で、関数から戻る。 */
	private fun leaveFunction() {
		if (returnsThroughFinally) returnState = returnState or state else checkMissingFields()
		state = null
	}

	/** [statement] の `try` と `catch` を調べる。 */
	private fun checkCatches(statement: CheckedStatement.Try) {
		val start = state
		val outerAssigned = assignedInTry
		assignedInTry = BitSet()
		checkBlock(statement.body)
		var end = state
		// `try` の途中のどこからでも、`catch` へ進むことがある。
		val caught = start?.let { Assignments(it.unassigned, it.assigned + assignedInTry) }
		assignedInTry = outerAssigned + assignedInTry
		for (clause in statement.catches) {
			state = caught
			checkBlock(clause.body)
			end = end or state
		}
		state = end
	}

	/** [statement] の `try` と `catch` の後に、`finally` の [body] を調べ、抜けた先ごとの状態に反映する。 */
	private fun checkFinally(statement: CheckedStatement.Try, body: List<CheckedStatement>) {
		val start = state
		val outerBreakStates = breakStates
		val outerReturnsThroughFinally = returnsThroughFinally
		val outerReturnState = returnState
		val outerAssigned = assignedInTry
		breakStates = mutableMapOf()
		returnsThroughFinally = true
		returnState = null
		assignedInTry = BitSet()
		checkCatches(statement)
		val end = state
		val innerBreakStates = breakStates
		val innerReturnState = returnState
		val assignedInContent = assignedInTry
		breakStates = outerBreakStates
		returnsThroughFinally = outerReturnsThroughFinally
		returnState = outerReturnState

		// `try` と `catch` の途中のどこからでも、`finally` へ進むことがある。
		state = start?.let { Assignments(it.unassigned, it.assigned + assignedInContent) }
		assignedInTry = BitSet()
		checkBlock(body)
		val finallyEnd = state
		val assignedInFinally = assignedInTry
		assignedInTry = outerAssigned + assignedInContent + assignedInFinally

		// `finally` の終わりに到達しなければ、抜けた先へも進まない。
		fun afterFinally(exit: Assignments?): Assignments? {
			if (exit == null || finallyEnd == null) return null
			return Assignments(exit.unassigned intersect finallyEnd.unassigned, exit.assigned + assignedInFinally)
		}
		for ((loop, exit) in innerBreakStates) breakStates[loop] = breakStates[loop] or afterFinally(exit)
		state = afterFinally(innerReturnState)
		leaveFunction()
		state = afterFinally(end)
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
		state = if (selection.isExhaustive) end else end or state
	}

	private fun checkExpression(expression: CheckedExpression) {
		when (expression) {
			is CheckedExpression.Constant, is CheckedExpression.Null, is CheckedExpression.CaseType -> {}
			is CheckedExpression.Variable -> checkUse(expression)
			is CheckedExpression.Unary -> checkExpression(expression.value)
			is CheckedExpression.IsNull -> checkExpression(expression.value)
			is CheckedExpression.IsSame -> {
				checkExpression(expression.left)
				checkExpression(expression.right)
			}
			is CheckedExpression.Is -> checkExpression(expression.value)
			is CheckedExpression.CaseCondition -> checkExpression(expression.condition)
			is CheckedExpression.Cast -> checkExpression(expression.value)
			is CheckedExpression.Binary -> {
				checkExpression(expression.left)
				val operator = expression.operator
				val isOptional = operator == BinaryOperator.LOGICAL_AND || operator == BinaryOperator.LOGICAL_OR
				if (isOptional) checkOptional(expression.right) else checkExpression(expression.right)
			}
			is CheckedExpression.SafeAccess -> {
				checkExpression(expression.receiver)
				checkOptional(expression.access)
			}
			is CheckedExpression.Elvis -> {
				checkExpression(expression.left)
				checkOptional(expression.right)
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
				val variable = expression.variable
				assign(expression.line, variable.index, variable.isReadOnly) { names.getValue(variable) }
			}
			is CheckedExpression.Field -> {
				val receiver = expression.receiver
				if (isSelf(receiver)) checkFieldUse(expression) else if (receiver != null) checkExpression(receiver)
			}
			is CheckedExpression.AssignField -> {
				val field = expression.field
				val receiver = expression.receiver
				val isOwnField = isSelf(receiver)
				if (!isOwnField && receiver != null) checkExpression(receiver)
				checkExpression(expression.value)
				if (isOwnField) assignField(expression.line, field)
			}
			is CheckedExpression.New -> for (argument in expression.arguments) checkExpression(argument)
			is CheckedExpression.Convert -> checkExpression(expression.value)
			is CheckedExpression.ToText -> checkExpression(expression.value)
			is CheckedExpression.Hash -> checkExpression(expression.value)
			is CheckedExpression.Template -> for (part in expression.parts) checkExpression(part)
			is CheckedExpression.Call -> {
				val isOwnMethod = expression.function.kind != FunctionKind.STATIC && isSelf(expression.arguments.first())
				for (argument in if (isOwnMethod) expression.arguments.drop(1) else expression.arguments) checkExpression(argument)
				// 親クラスのコンストラクターは、このクラスのフィールドに値を入れる前に実行する。
				val isConstructor = expression.function.kind == FunctionKind.CONSTRUCTOR
				if (isOwnMethod && !isConstructor) checkSelfUse(expression.line, expression.function.sourceName)
			}
			is CheckedExpression.WithTemporaries -> {
				for (step in expression.steps) checkExpression(step)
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

	/** 実行されないことのある [expression] を調べる。 */
	private fun checkOptional(expression: CheckedExpression) {
		val skipped = state
		checkExpression(expression)
		state = skipped or state
	}

	private fun checkUse(use: CheckedExpression.Variable) {
		if (isSelf(use)) return checkSelfUse(use.line, "this")
		val current = state ?: return
		val variable = use.variable
		if (variable.index !in current.unassigned || isInInvalidConstant) return
		reportError(use.line, ErrorKind.UNASSIGNED_VARIABLE, names.getValue(variable))
		// 同じ原因の間違いを、後の行で繰り返さない。
		state = Assignments(current.unassigned - variable.index, current.assigned)
	}

	/** 調べているコンストラクターの `this` か。 */
	private fun isSelf(expression: CheckedExpression?): Boolean =
		expression is CheckedExpression.Variable && expression.variable === fields?.self

	private fun isUnassigned(field: FieldSymbol): Boolean {
		val index = fields?.get(field)
		if (index == null || isInInvalidConstant) return false
		return state?.let { index in it.unassigned } == true
	}

	/** 同じ原因の間違いを繰り返さないように、報告した [field] を、値が入っているものとして扱う。 */
	private fun markReported(field: FieldSymbol) {
		val index = fields?.get(field) ?: return
		state = state?.let { Assignments(it.unassigned - index, it.assigned) }
	}

	private fun checkFieldUse(use: CheckedExpression.Field) {
		if (!isUnassigned(use.field)) return
		reportError(use.line, ErrorKind.UNASSIGNED_FIELD, use.field.name)
		markReported(use.field)
	}

	/** 自分のフィールドを読み取るかもしれない [name] の使用の前に、初期値の無いフィールドのすべてに値が入っていることを確かめる。 */
	private fun checkSelfUse(line: Int, name: String) {
		val field = fields?.required?.keys?.find(::isUnassigned) ?: return
		reportError(line, ErrorKind.USE_BEFORE_ASSIGNED, name, field.name)
		markReported(field)
	}

	private fun assignField(line: Int, field: FieldSymbol) {
		val index = fields?.get(field)
		if (index != null) {
			assign(line, index, field.isReadOnly) { field.name }
		} else if (field.isReadOnly && !field.isStored && state != null) {
			// 値を保存しない `val` に、値を入れる方法は無い。
			reportError(line, ErrorKind.READ_ONLY_VARIABLE, field.name)
		}
	}

	/** [index] の番号の変数かフィールドに、[line] の行で値を入れる。 */
	private inline fun assign(line: Int, index: Int, isReadOnly: Boolean, name: () -> String) {
		val current = state ?: return
		if (index !in current.unassigned && index !in current.assigned) return
		if (isReadOnly && (index in current.assigned || index in outerVariables)) {
			reportError(line, ErrorKind.READ_ONLY_VARIABLE, name())
		}
		state = Assignments(current.unassigned - index, current.assigned + index)
		assignedInTry += index
	}

	private companion object {
		val NOTHING_DECLARED = Assignments(BitSet(), BitSet())
	}
}

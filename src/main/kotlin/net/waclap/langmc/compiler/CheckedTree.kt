// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** 1 つの関数の中身と、その実行に必要なローカル変数の領域。 */
internal class CheckedBody(val statements: List<CheckedStatement>, val locals: Locals)

/**
 * ローカル変数。
 *
 * @property index 変数リストの番号。
 * @property holder 値を置くホルダーの番号。値を変数リストに直接置く型では使わない。
 */
internal class LocalVariable(val type: Type, val isReadOnly: Boolean, val index: Int, val holder: Int)

/** 1 つの関数のローカル変数に、専用の番号を割り当てる。 */
internal class Locals {
	var variableCount = 0
		private set
	var longCount = 0
		private set
	var stringCount = 0
		private set

	/**
	 * 実行する直前のコマンドを置く一時変数。
	 *
	 * 入れた値はすぐに読み出すので、`run("${run("a")}")` のような入れ子も含め、関数ごとに 1 つを共用できる。
	 */
	val commandText: LocalVariable by lazy { add(Type.STRING, isReadOnly = false) }

	fun add(type: Type, isReadOnly: Boolean): LocalVariable {
		val holder = when (type) {
			Type.LONG, Type.DOUBLE -> longCount++
			Type.STRING -> stringCount++
			else -> 0
		}
		return LocalVariable(type, isReadOnly, variableCount++, holder)
	}
}

/** 検査済みの木の文。 */
internal sealed interface CheckedStatement {
	val line: Int

	/** [command] の型は `string`。定数でなければ、値を一時変数 [text] に置いてから実行する。 */
	class Command(
		override val line: Int,
		val command: CheckedExpression,
		val text: LocalVariable,
	) : CheckedStatement

	/** 式を実行し、値を捨てる。 */
	class Evaluate(override val line: Int, val expression: CheckedExpression) : CheckedStatement

	/** [branches] を上から順に調べ、最初に条件に合ったものだけを実行する。 */
	class If(override val line: Int, val branches: List<CheckedBranch>) : CheckedStatement

	class When(override val line: Int, val selection: Selection<List<CheckedStatement>>) : CheckedStatement

	/** `bool` の [condition] が true の間、[body] を繰り返す。 */
	class While(
		override val line: Int,
		val loop: Loop,
		val condition: CheckedExpression,
		val body: List<CheckedStatement>,
	) : CheckedStatement

	/** [loop] を抜けるか、[loop] の条件の確認に進む。[loop] は、この文を囲むループのどれか。 */
	class Jump(override val line: Int, val kind: JumpKind, val loop: Loop) : CheckedStatement
}

/** 1 つのループを表し、[CheckedStatement.Jump] の対象を示す。[label] は、無ければ null。 */
internal class Loop(val label: String?)

/** `bool` の [condition] が true のときに実行するブロック。`else` では、[condition] が null。 */
internal class CheckedBranch(val condition: CheckedExpression?, val body: List<CheckedStatement>)

/**
 * `when` の、調べる値と `case`。[cases] を上から順に調べ、最初に合ったものだけを使う。
 *
 * [subject] の値は 1 回だけ計算し、同じ型の一時変数 [variable] に置く。
 */
internal class Selection<T>(val subject: CheckedExpression, val variable: LocalVariable, val cases: List<CheckedCase<T>>)

/**
 * `when` の `case` か `else`。`else` では、[values] が null。
 *
 * 調べる値は、[values] のそれぞれの型に変換してから比べる。
 */
internal class CheckedCase<T>(val values: List<CheckedExpression>?, val content: T)

/** 検査済みの木の式。 */
internal sealed interface CheckedExpression {
	val line: Int
	val type: Type

	/** [value] は、[type] に対応する Kotlin の型の値。 */
	class Constant(override val line: Int, override val type: Type, val value: Any) : CheckedExpression

	class Variable(override val line: Int, val variable: LocalVariable) : CheckedExpression {
		override val type = variable.type
	}

	/** [value] の型は [type] と同じ。[operator] は [UnaryOperator.PLUS] にならない。 */
	class Unary(
		override val line: Int,
		val operator: UnaryOperator,
		val value: CheckedExpression,
	) : CheckedExpression {
		override val type = value.type
	}

	/** [right] の型は、`int` になるシフトを除いて [left] と同じ。[type] も、`bool` になる比較を除いて同じ。 */
	class Binary(
		override val line: Int,
		val operator: BinaryOperator,
		val left: CheckedExpression,
		val right: CheckedExpression,
	) : CheckedExpression {
		override val type = if (operator.isComparison) Type.BOOL else left.type
	}

	/** `bool` の [condition] で選んだ側だけを計算する。[whenTrue] と [whenFalse] の型は同じ。値が無いこともある。 */
	class Conditional(
		override val line: Int,
		val condition: CheckedExpression,
		val whenTrue: CheckedExpression,
		val whenFalse: CheckedExpression,
	) : CheckedExpression {
		override val type = whenTrue.type
	}

	/** [selection] で選んだ値だけを計算する。最後に `else` があり、値の型はすべて [type]。値が無いこともある。 */
	class When(
		override val line: Int,
		override val type: Type,
		val selection: Selection<CheckedExpression>,
	) : CheckedExpression

	/**
	 * 変数の初期化、代入、増減。[value] の型は、[variable] の型と同じ。
	 *
	 * 式の値は、代入した後の [variable] の値。[isPostfix] が true なら、[value] を計算する前の値。
	 */
	class Assign(
		override val line: Int,
		val variable: LocalVariable,
		val value: CheckedExpression,
		val isPostfix: Boolean = false,
	) : CheckedExpression {
		override val type = variable.type
	}

	/** [value] を [type] に変換する。 */
	class Convert(
		override val line: Int,
		override val type: Type,
		val value: CheckedExpression,
	) : CheckedExpression

	/** [value] を、埋め込みと同じ規則で文字列にする。 */
	class ToText(override val line: Int, val value: CheckedExpression) : CheckedExpression {
		override val type = Type.STRING
	}

	/** [parts] の値を順につなげた文字列。[parts] は 1 つ以上で、型はすべて `string`。 */
	class Template(override val line: Int, val parts: List<CheckedExpression>) : CheckedExpression {
		override val type = Type.STRING
	}

	/** `string` の [command] をコマンドとして実行した結果。失敗すれば 0。[text] は、[command] の値を置く一時変数。 */
	class Run(
		override val line: Int,
		val command: CheckedExpression,
		val text: LocalVariable,
	) : CheckedExpression {
		override val type = Type.INT
	}

	/** `string` の [command] をコマンドとして実行した結果。失敗すれば例外になる。 */
	class RunOrThrow(override val line: Int, val command: CheckedExpression) : CheckedExpression {
		override val type = Type.INT
	}

	class Print(override val line: Int, val text: CheckedExpression) : CheckedExpression {
		override val type = Type.NONE
	}

	/** 間違いのある式。エラーがあれば出力しないので、[generate] には渡らない。 */
	class Invalid(override val line: Int) : CheckedExpression {
		override val type = Type.UNKNOWN
	}
}

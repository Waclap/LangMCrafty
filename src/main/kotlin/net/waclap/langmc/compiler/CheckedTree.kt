// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/**
 * 検査済みの関数。[line] は定義の行。[parameters] は、`this` があれば最初に含む。[locals] は、引数の値を入れる [parameters] も含む。
 *
 * [source] は、ソースに書かれた元の関数。デフォルト値を計算する関数と、短い引数の `main` でだけ、[function] と違う。
 */
internal class CheckedFunction(
	val line: Int,
	val function: Function,
	val parameters: List<LocalVariable>,
	val statements: List<CheckedStatement>,
	val locals: Locals,
	val source: Function = function,
)

/**
 * 上書きか実装をした元の関数の [signature] で呼び出されたときに、戻り値の型が違う [target] を呼び出す関数。
 *
 * VM は、戻り値の型も含むシグネチャで関数を探すので、[target] と同じクラスか、その子クラスに登録する。[line] は、エラーに表示する行。
 */
internal class BridgeFunction(val line: Int, val signature: String, val target: Function)

/**
 * ローカル変数。
 *
 * @property hasInitialValue 宣言で値が入るか。false なら、`val` でも後から 1 回だけ代入できる。
 * @property index 変数リストの番号。
 * @property holder 値を置くホルダーの番号。値を変数リストに直接置く型では使わない。
 */
internal class LocalVariable(
	val type: Type,
	val isReadOnly: Boolean,
	val hasInitialValue: Boolean,
	val index: Int,
	val holder: Int,
)

/** 1 つの関数のローカル変数に、専用の番号を割り当てる。 */
internal class Locals {
	var variableCount = 0
		private set
	var longCount = 0
		private set
	var stringCount = 0
		private set
	var objectCount = 0
		private set

	/**
	 * 実行する直前のコマンドと、適用する直前の修飾を置く一時変数。
	 *
	 * 入れた値はすぐに読み出すので、`run("${run("a")}")` のような入れ子も含め、関数ごとに 1 つを共用できる。
	 */
	val commandText: LocalVariable by lazy { add(Type.STRING, isReadOnly = false) }

	fun add(type: Type, isReadOnly: Boolean, hasInitialValue: Boolean = true): LocalVariable {
		val holder = when (type) {
			Type.LONG, Type.DOUBLE -> longCount++
			Type.STRING -> stringCount++
			is Type.Reference, Type.NULL -> objectCount++
			else -> 0
		}
		return LocalVariable(type, isReadOnly, hasInitialValue, variableCount++, holder)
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

	/** 値を決められない定数の宣言。エラーを報告済みなので、[generate] には渡らない。 */
	class InvalidConstant(override val line: Int, val value: CheckedExpression) : CheckedStatement

	/** 複数の値を返す [value] を計算し、結果を順に [variables] に入れる。null に対応する値は捨てる。 */
	class Receive(
		override val line: Int,
		val value: CheckedExpression,
		val variables: List<LocalVariable?>,
	) : CheckedStatement

	/** 初期値の無い [variable] の、[name] という名前での宣言。 */
	class Declare(override val line: Int, val name: String, val variable: LocalVariable) : CheckedStatement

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

	/** [modifiers] の修飾を適用した対象ごとに、[body] を実行する。[text] は、定数ではない修飾の値を置く一時変数。 */
	class SourceBlock(
		override val line: Int,
		val loop: Loop,
		val modifiers: CheckedExpression,
		val text: LocalVariable,
		val body: List<CheckedStatement>,
	) : CheckedStatement

	/** [loop] を抜けるか、[loop] の条件の確認か次の対象に進む。[loop] は、この文を囲むループのどれか。 */
	class Jump(override val line: Int, val kind: JumpKind, val loop: Loop) : CheckedStatement

	/** 関数から戻る。[values] の型は、[Function.returnTypes] と同じ。[saved] は、`finally` を実行する間、[values] を残す変数。`finally` を通らなければ null。 */
	class Return(
		override val line: Int,
		val values: List<CheckedExpression>,
		val saved: List<LocalVariable>? = null,
	) : CheckedStatement

	/**
	 * [body] で起きた例外を、[catches] のうち、最初に型の合うもので捕まえる。[body] と [catches] をどのように抜けても、[finallyBody] を実行する。
	 *
	 * [caught] は捕まえた例外を、[origin] はその例外が最初に起きた位置を、[exit] は抜けた理由を置く一時変数。[finallyBody] と [exit] は、`finally` が無ければ null。
	 */
	class Try(
		override val line: Int,
		val body: List<CheckedStatement>,
		val catches: List<CheckedCatch>,
		val finallyBody: List<CheckedStatement>?,
		val caught: LocalVariable,
		val origin: LocalVariable,
		val exit: LocalVariable?,
	) : CheckedStatement

	/** 例外 [value] を投げる。[value] は null にならない。 */
	class Throw(override val line: Int, val value: CheckedExpression) : CheckedStatement
}

/**
 * `while` か execute 的構文を表し、[CheckedStatement.Jump] の対象を示す。
 *
 * [labels] は、execute 的構文では空で、`while` でも間違いのあるものを除いて 1 つ以下。
 */
internal class Loop(val labels: List<String>)

/** `bool` の [condition] が true のときに実行するブロック。`else` では、[condition] が null。 */
internal class CheckedBranch(val condition: CheckedExpression?, val body: List<CheckedStatement>)

/** [variable] の型の例外を捕まえ、[variable] に入れて [body] を実行する `catch`。 */
internal class CheckedCatch(val variable: LocalVariable, val body: List<CheckedStatement>)

/**
 * `when` の、調べる値と `case`。[cases] を上から順に調べ、最初に合ったものだけを使う。
 *
 * [subject] の値は 1 回だけ計算し、同じ型の一時変数 [variable] に置く。
 *
 * [isExhaustive] なら、必ずどれかの [cases] に合う。`else` があるか、値としての `when` で true にする。値としての `when` に場合が足りなければ、[Checker] が報告する。
 */
internal class Selection<T>(
	val subject: CheckedExpression,
	val variable: LocalVariable,
	val cases: List<CheckedCase<T>>,
	val isExhaustive: Boolean,
)

/**
 * `when` の `case` か `else`。`else` では、[values] が null。
 *
 * 調べる値は、[values] のそれぞれの型に変換してから比べる。[CheckedExpression.Null] と [CheckedExpression.CaseType] では、変換せずに、null かどうかとクラスだけを調べる。
 * [CheckedExpression.CaseCondition] では、条件だけを調べる。
 */
internal class CheckedCase<T>(val values: List<CheckedExpression>?, val content: T)

/** 同じ型の 2 つの数値から、同じ型の値を計算する標準関数。 */
internal enum class NumberFunction {
	MAX,
	MIN,
	FLOOR_DIV,
	FLOOR_MOD;

	/** 整数だけを計算できるか。 */
	val isIntegerOnly: Boolean
		get() = this == FLOOR_DIV || this == FLOOR_MOD
}

/** 検査済みの木の式。 */
internal sealed interface CheckedExpression {
	val line: Int
	val type: Type

	/** 計算した結果の値の型を、スタックに積む順に並べたもの。値が無ければ空。 */
	val valueTypes: List<Type>
		get() = if (type == Type.NONE) emptyList() else listOf(type)

	/** [value] は、[type] に対応する Kotlin の型の値。 */
	class Constant(override val line: Int, override val type: Type, val value: Any) : CheckedExpression

	class Null(override val line: Int) : CheckedExpression {
		override val type = Type.NULL
	}

	/** [variable] の値。[type] は、[variable] の型か、確認によって絞り込んだ型。 */
	class Variable(override val line: Int, val variable: LocalVariable, override val type: Type = variable.type) : CheckedExpression

	/** [type] は、`int` になる文字列の長さを除いて、[value] の型と同じ。[operator] は [UnaryOperator.PLUS] にならない。 */
	class Unary(
		override val line: Int,
		val operator: UnaryOperator,
		val value: CheckedExpression,
	) : CheckedExpression {
		override val type = if (value.type == Type.STRING) Type.INT else value.type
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

	/** オブジェクトの [value] が null か。 */
	class IsNull(override val line: Int, val value: CheckedExpression) : CheckedExpression {
		override val type = Type.BOOL
	}

	/** オブジェクトの [left] と [right] が、同じインスタンスか、どちらも null か。 */
	class IsSame(override val line: Int, val left: CheckedExpression, val right: CheckedExpression) : CheckedExpression {
		override val type = Type.BOOL
	}

	/** オブジェクトの [value] が、[checkedType] のクラスか、その子クラスのインスタンスか。null なら false。 */
	class Is(override val line: Int, val value: CheckedExpression, val checkedType: Type.Reference) : CheckedExpression {
		override val type = Type.BOOL
	}

	/** [CheckedCase.values] にだけあり、調べる値が、[type] のクラスか、その子クラスのインスタンスのときに合う。 */
	class CaseType(override val line: Int, override val type: Type.Reference) : CheckedExpression

	/** [CheckedCase.values] にだけあり、`bool` の [condition] が true のときに合う。[condition] は、[Selection.variable] の値を使う。[entry] は、`case` に列挙型の要素そのものが書かれていれば、その要素。 */
	class CaseCondition(override val line: Int, val condition: CheckedExpression, val entry: FieldSymbol?) : CheckedExpression {
		override val type = Type.BOOL
	}

	/** オブジェクトの [value] を、そのまま [type] の値として返す。null でも [type] のインスタンスでもなければ、例外になる。 */
	class Cast(override val line: Int, override val type: Type.Reference, val value: CheckedExpression) : CheckedExpression

	/**
	 * `?.` の後のメンバーの使用。[receiver] の値を [variable] に入れ、null でなければ [access] を計算する。
	 *
	 * [access] の値が無いか、オブジェクトなら、どこにでも書ける。ほかの型なら、[Elvis.left] か、結果を捨てる文にだけある。
	 */
	class SafeAccess(
		override val line: Int,
		val receiver: CheckedExpression,
		val variable: LocalVariable,
		val access: CheckedExpression,
	) : CheckedExpression {
		override val type = access.type.withNull
		override val valueTypes = access.valueTypes.map { it.withNull }
	}

	/** [left] が null なら [right]、そうでなければ [left] の値。プリミティブ型なら、[left] は [SafeAccess] で、両側の型は [type] と同じ。 */
	class Elvis(
		override val line: Int,
		override val type: Type,
		val left: CheckedExpression,
		val right: CheckedExpression,
	) : CheckedExpression

	/** `bool` の [condition] で選んだ側だけを計算する。[whenTrue] と [whenFalse] の型は同じ。値が無いこともある。 */
	class Conditional(
		override val line: Int,
		val condition: CheckedExpression,
		val whenTrue: CheckedExpression,
		val whenFalse: CheckedExpression,
	) : CheckedExpression {
		override val type = whenTrue.type
	}

	/** [selection] で選んだ値だけを計算する。値の型はすべて [type]。値が無いこともある。 */
	class When(
		override val line: Int,
		override val type: Type,
		val selection: Selection<CheckedExpression>,
	) : CheckedExpression

	/**
	 * 変数の初期化、代入、増減。[value] の型は、[variable] の型と同じ。
	 *
	 * [line] は、代入先が書かれた行。式の値は、代入した後の [variable] の値。[isPostfix] が true なら、[value] を計算する前の値。
	 */
	class Assign(
		override val line: Int,
		val variable: LocalVariable,
		val value: CheckedExpression,
		val isPostfix: Boolean = false,
	) : CheckedExpression {
		override val type = variable.type
	}

	/** インスタンス [receiver] に保存されている、[field] の値。`get` は通さない。`static` 変数では、[receiver] は null。 */
	class Field(override val line: Int, val receiver: CheckedExpression?, val field: FieldSymbol) : CheckedExpression {
		override val type = field.type
	}

	/**
	 * インスタンス [receiver] に保存する [field] の値の変更。`set` は通さない。`static` 変数では、[receiver] は null。[value] の型は、[field] の型と同じ。
	 *
	 * [line] は、代入先が書かれた行。[receiver] は [value] より後に読み出すので、[value] の計算で変わらない変数にする。
	 */
	class AssignField(
		override val line: Int,
		val receiver: Variable?,
		val field: FieldSymbol,
		val value: CheckedExpression,
	) : CheckedExpression {
		override val type = field.type
	}

	/** [constructor] のクラスのインスタンスの作成。[arguments] の型は、[Function.parameters] と同じ。 */
	class New(override val line: Int, val constructor: Function, val arguments: List<CheckedExpression>) : CheckedExpression {
		override val type = Type.Reference(constructor.owner)
	}

	/** [value] を [type] に変換する。オブジェクトでは、値を変えずに、親クラスか nullable 型として扱う。 */
	class Convert(
		override val line: Int,
		override val type: Type,
		val value: CheckedExpression,
	) : CheckedExpression

	/** プリミティブ型の [value] を、埋め込みと同じ規則で文字列にする。オブジェクトでは、代わりに [TO_STRING] を呼び出す。 */
	class ToText(override val line: Int, val value: CheckedExpression) : CheckedExpression {
		override val type = Type.STRING
	}

	/** プリミティブ型の [value] のハッシュ値。`==` で等しい値では、同じになる。オブジェクトでは、代わりに [HASH] を呼び出す。 */
	class Hash(override val line: Int, val value: CheckedExpression) : CheckedExpression {
		override val type = Type.INT
	}

	/** [parts] の値を順につなげた文字列。[parts] は 1 つ以上で、型はすべて `string`。 */
	class Template(override val line: Int, val parts: List<CheckedExpression>) : CheckedExpression {
		override val type = Type.STRING
	}

	/**
	 * [function] の呼び出し。[arguments] の型は、[Function.parameters] と同じ。インスタンスの関数では、その前に `this` の値を加える。
	 *
	 * 親クラスのコンストラクターなら、`this` のインスタンスに対して実行する。
	 * [isSuper] なら、`this` の実際のクラスで上書きされていても、[function] を実行する。
	 */
	class Call(
		override val line: Int,
		val function: Function,
		val arguments: List<CheckedExpression>,
		val isSuper: Boolean = false,
	) : CheckedExpression {
		override val valueTypes = function.returnTypes
		override val type = when (valueTypes.size) {
			0 -> Type.NONE
			1 -> valueTypes.single()
			else -> Type.MULTIPLE
		}
	}

	/** 一時変数への代入などの [steps] を順に実行して、その値を捨ててから、[value] を計算する。値が無いことも、複数のこともある。 */
	class WithTemporaries(
		override val line: Int,
		val steps: List<CheckedExpression>,
		val value: CheckedExpression,
	) : CheckedExpression {
		override val type = value.type
		override val valueTypes = value.valueTypes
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

	/** [function] の計算。[left] と [right] の型は同じで、[function] で計算できる型。 */
	class Calculate(
		override val line: Int,
		val function: NumberFunction,
		val left: CheckedExpression,
		val right: CheckedExpression,
	) : CheckedExpression {
		override val type = left.type
	}

	/** `float` か `double` の [value] の小数部を、`int` の [digits] 桁にした文字列。 */
	class Format(
		override val line: Int,
		val value: CheckedExpression,
		val digits: CheckedExpression,
	) : CheckedExpression {
		override val type = Type.STRING
	}

	/**
	 * 間違いのある式。エラーがあれば出力しないので、[generate] には渡らない。
	 *
	 * [parts] は、間違いを除いて調べられた部分で、実行する順に並ぶ。どの変数に代入するつもりだったか分からないときは null。
	 */
	class Invalid(override val line: Int, val parts: List<CheckedExpression>? = emptyList()) : CheckedExpression {
		override val type = Type.UNKNOWN
	}
}

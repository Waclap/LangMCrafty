// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** この演算子で実行する `operator` 関数の名前。`operator` 関数では定義できない演算子では null。 */
internal val BinaryOperator.functionName: String?
	get() = when (this) {
		BinaryOperator.POWER -> "pow"
		BinaryOperator.MULTIPLY -> "mul"
		BinaryOperator.DIVIDE -> "div"
		BinaryOperator.REMAINDER -> "rem"
		BinaryOperator.SHIFT_LEFT -> "shl"
		BinaryOperator.SHIFT_RIGHT -> "shr"
		BinaryOperator.UNSIGNED_SHIFT_RIGHT -> "ushr"
		BinaryOperator.ADD -> "plus"
		BinaryOperator.SUBTRACT -> "minus"
		BinaryOperator.AND -> "and"
		BinaryOperator.XOR -> "xor"
		BinaryOperator.OR -> "or"
		BinaryOperator.RANGE -> "rangeTo"
		BinaryOperator.RANGE_UNTIL -> "rangeUntil"
		BinaryOperator.IN, BinaryOperator.NOT_IN -> "contains"
		BinaryOperator.LESS, BinaryOperator.LESS_OR_EQUAL, BinaryOperator.GREATER, BinaryOperator.GREATER_OR_EQUAL -> "compareTo"
		BinaryOperator.EQUAL, BinaryOperator.NOT_EQUAL, BinaryOperator.SAME, BinaryOperator.NOT_SAME,
		BinaryOperator.LOGICAL_AND, BinaryOperator.LOGICAL_OR,
		-> null
	}

/** この演算子で実行する `operator` 関数の名前。`operator` 関数では定義できない演算子では null。 */
internal val UnaryOperator.functionName: String?
	get() = when (this) {
		UnaryOperator.LENGTH -> "length"
		UnaryOperator.COMPLEMENT -> "inv"
		UnaryOperator.NOT -> null
		UnaryOperator.NEGATE -> "minusUnary"
		UnaryOperator.PLUS -> "plusUnary"
	}

/** `+=` のような複合代入で、代入の代わりに実行する `operator` 関数の名前。複合代入に使えない演算子では null。 */
internal val BinaryOperator.assignFunctionName: String?
	get() = if (hasAssignment) "${functionName}Assign" else null

/** `:{...}` で呼び出す `operator` 関数の名前。 */
internal const val LITERAL = "literal"

/** `operator` 関数の条件。[signature] は、エラーに表示する書き方。[accepts] は、引数と戻り値が条件に合えば true を返す。 */
internal class OperatorRule(val signature: String, val accepts: (Function) -> Boolean)

/** `operator` を付けられる関数の名前と、その条件。条件の違う [EQUALS] と [LITERAL] は含まない。 */
internal val OPERATOR_RULES: Map<String, OperatorRule> = buildMap {
	fun add(name: String, parameters: String, returns: String, accepts: (Function) -> Boolean) {
		put(name, OperatorRule("$name($parameters)$returns", accepts))
	}
	for (name in BinaryOperator.entries.mapNotNull { it.functionName }) {
		add(name, "b: B", " -> C") { it.parameters.size == 1 && it.returnTypes.size == 1 }
	}
	add("compareTo", "b: B", " -> int") { it.parameters.size == 1 && it.returnTypes == listOf(Type.INT) }
	add("contains", "a: A", " -> bool") { it.parameters.size == 1 && it.returnTypes == listOf(Type.BOOL) }
	for (name in BinaryOperator.entries.mapNotNull { it.assignFunctionName }) {
		add(name, "b: B", "") { it.parameters.size == 1 && it.returnTypes.size <= 1 }
	}
	for (name in UnaryOperator.entries.mapNotNull { it.functionName } + listOf("inc", "dec")) {
		add(name, "", " -> B") { it.parameters.isEmpty() && it.returnTypes.size == 1 }
	}
	add("get", "i: I, ...", " -> V") { it.parameters.isNotEmpty() && it.returnTypes.size == 1 }
	add("set", "i: I, ..., v: V", "") { function ->
		function.parameters.size >= 2 && function.returnTypes.size <= 1 && function.returnTypes.all { it isSameOrNarrowerThan function.parameters.last().type }
	}
	add("invoke", "...", "") { true }
}

/** [other] と同じ型か、[other] の値をそのまま入れられる、より狭いオブジェクトの型か。 */
private infix fun Type.isSameOrNarrowerThan(other: Type?): Boolean = this == other || other != null && isObject && this widensTo other

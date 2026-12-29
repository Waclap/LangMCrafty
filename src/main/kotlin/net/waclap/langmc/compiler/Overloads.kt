// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** 当てはめの間違い。報告するときの内容だけを持つ。 */
internal class MatchError(val line: Int, val kind: ErrorKind, vararg val args: String)

/** 引数と、渡す先の対応。当てはめられなければ、[errors] に間違いを入れる。 */
internal class ArgumentMatch(val parameters: Map<Argument, FunctionParameter>, val errors: List<MatchError>)

/** [line] の行での [name] の呼び出しの [arguments] を、[parameters] に当てはめる。名前か前置詞の付いた引数を先に、残りを順に当てはめる。 */
internal fun matchArguments(line: Int, name: String, arguments: List<Argument>, parameters: List<FunctionParameter>): ArgumentMatch {
	val errors = mutableListOf<MatchError>()
	val matched = mutableMapOf<Argument, FunctionParameter>()
	val (positional, specified) = arguments.partition { it.name == null && it.preposition == null }
	for (argument in specified) {
		val preposition = argument.preposition
		val parameter = parameters.find { if (preposition == null) it.name == argument.name else it.preposition == preposition }
		if (parameter == null) {
			val kind = if (preposition == null) ErrorKind.UNKNOWN_ARGUMENT else ErrorKind.UNKNOWN_PREPOSITION
			errors += MatchError(argument.line, kind, name, preposition ?: argument.name.orEmpty())
		} else if (parameter in matched.values) {
			errors += MatchError(argument.line, ErrorKind.DUPLICATE_ARGUMENT, name, parameter.name)
		} else {
			matched[argument] = parameter
		}
	}

	val rest = parameters - matched.values.toSet()
	val extra = positional.getOrNull(rest.size)
	if (extra != null) errors += MatchError(extra.line, ErrorKind.TOO_MANY_ARGUMENTS, name, "${parameters.size}", "${arguments.size}")
	matched += positional.zip(rest)
	val missing = rest.drop(positional.size).filter { it.default == null && it.copiedField == null }
	// 名前か前置詞の間違いがあれば、その引数に渡すつもりだったかもしれない。
	if (missing.isNotEmpty() && errors.isEmpty()) {
		errors += MatchError(line, ErrorKind.MISSING_ARGUMENT, name, missing.joinToString { it.name })
	}
	return ArgumentMatch(matched, errors)
}

/** 選択の候補。[parameterTypes] は、書かれた値の順に並べた、渡す先の型。拡張関数では、最初に [Function.receiver] を含む。 */
internal class Candidate(val function: Function, val parameterTypes: List<Type>)

/** [selectFunction] の結果。 */
internal sealed interface SelectionResult {
	class Selected(val function: Function) : SelectionResult

	/** 1 つに決まらない。[functions] は、残った候補。 */
	class Ambiguous(val functions: List<Function>) : SelectionResult

	/** 渡せる関数が無い。 */
	data object None : SelectionResult
}

/**
 * [candidates] から、[argumentTypes] の型の値を渡せる関数を選ぶ。
 *
 * 型の変換をせずに渡せるもの、数値の自動変換をすれば渡せるものの順に探し、2 つ以上あれば、より具体的な型の引数を持つものを選ぶ。
 * 接尾辞の無い数値リテラルの型は、`int` か `float` とする。型の分からない値は、どの型の引数にも渡せるとみなす。
 */
internal fun selectFunction(candidates: List<Candidate>, argumentTypes: List<Type>): SelectionResult {
	fun findAccepting(accepts: (Type, Type) -> Boolean) = candidates.filter { candidate ->
		argumentTypes.zip(candidate.parameterTypes).all { (type, target) -> type == target || type == Type.UNKNOWN || accepts(type, target) }
	}

	val accepting = findAccepting { type, target -> type.isObject && type widensTo target }
		.ifEmpty { findAccepting { type, target -> type widensTo target } }
	val best = accepting.filter { candidate -> accepting.none { it isMoreSpecificThan candidate } }
	return when (best.size) {
		0 -> SelectionResult.None
		1 -> SelectionResult.Selected(best.single().function)
		else -> SelectionResult.Ambiguous(best.map { it.function })
	}
}

/** すべての引数で [other] と同じかより具体的な型を持ち、少なくとも 1 つの引数でより具体的な型を持つか。数値の型どうしは比べない。 */
private infix fun Candidate.isMoreSpecificThan(other: Candidate): Boolean {
	val types = parameterTypes.zip(other.parameterTypes).filter { (type, otherType) -> type != otherType }
	return types.isNotEmpty() && types.all { (type, otherType) -> type.isObject && type widensTo otherType }
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.math.BigDecimal

/** [base] の [exponent] 乗。桁あふれは循環する。[exponent] は 0 以上。 */
internal fun pow(base: Long, exponent: Long): Long {
	var result = 1L
	var factor = base
	var rest = exponent
	while (rest > 0) {
		if (rest and 1L == 1L) result *= factor
		factor *= factor
		rest = rest shr 1
	}
	return result
}

/** 定数の値 [value] を、実行時の埋め込みと同じ文字にする。 */
internal fun toText(value: Any): String = when (value) {
	is Float -> toText(value)
	is Double -> toText(value)
	else -> value.toString()
}

/** 指数表記を使わず、小数部を省かずに文字にする。 */
internal fun toText(value: Float): String = withoutExponent(value.toString())

internal fun toText(value: Double): String = withoutExponent(value.toString())

private fun withoutExponent(text: String): String {
	if ('E' !in text) return text

	val plain = BigDecimal(text).stripTrailingZeros().toPlainString()
	return if ('.' in plain) plain else "$plain.0"
}

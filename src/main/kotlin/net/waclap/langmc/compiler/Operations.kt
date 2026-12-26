// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.math.BigDecimal

/** 指数表記を使わず、小数部を省かずに文字にする。 */
internal fun toText(value: Float): String = withoutExponent(value.toString())

internal fun toText(value: Double): String = withoutExponent(value.toString())

private fun withoutExponent(text: String): String {
	if ('E' !in text) return text

	val plain = BigDecimal(text).stripTrailingZeros().toPlainString()
	return if ('.' in plain) plain else "$plain.0"
}

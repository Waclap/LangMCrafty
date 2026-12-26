// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** ソースの 1 行。[number] は 1 から数える。[text] は行末の空白を含まない。 */
internal class SourceLine(val number: Int, val text: String) {
	val isIndented: Boolean get() = text.first().isWhitespace()

	/** 行頭の語。記号で始まる行では、その記号 1 文字。 */
	val head: String = text.takeWhile { it.isNameChar }.ifEmpty { text.take(1) }

	/** プログラムとして読む行なら true。それ以外はコマンド行。 */
	val isCode: Boolean
		get() {
			val next = text.getOrNull(head.length)
			return when (head) {
				in TOP_KEYWORDS -> true
				in SOURCE_KEYWORDS -> next == '('
				"$" -> next == null || next.isWhitespace()
				"data" -> next == '(' || next == '<'
				else -> false
			}
		}

	private companion object {
		val TOP_KEYWORDS = setOf(
			"package", "import", "args", "const", "val", "var", "if", "else", "elif", "when", "while", "for",
			"continue", "break", "fun", "return", "try", "catch", "finally", "throw", "pass", "command", "class",
			"struct", "enum", "interface", "constructor", "L", "^", "#", "*",
		)

		/** 実行者や位置を変える構文。同じ名前のコマンドと区別するため、直後が `(` のときだけキーワードになる。 */
		val SOURCE_KEYWORDS = setOf(
			"as", "at", "positioned", "rotated", "facing", "anchored", "in", "align", "on", "summon",
		)
	}
}

/** 名前に使える文字か。 */
internal val Char.isNameChar: Boolean
	get() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '_'

/** 空行を除いた行を、元の行番号つきで返す。 */
internal fun readLines(source: String): List<SourceLine> =
	source.lines()
		.mapIndexed { index, text -> SourceLine(index + 1, text.trimEnd()) }
		.filter { it.text.isNotEmpty() }

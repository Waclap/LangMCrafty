// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** ソースの 1 行。[number] は 1 から数え、[source] は空白も含む行全体。 */
internal class SourceLine(val number: Int, val source: String) {
	/** 行頭のスペースとタブ。 */
	val indent: String = source.takeWhile { it.isSpaceOrTab }

	/** インデントと行末の空白を除いた内容。 */
	val text: String = source.substring(indent.length).trimEnd()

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

	/** 式の途中には書けない語で始まる行か。閉じられていない括弧の後でも、続きの行ではなく次の文とみなす。 */
	val startsStatement: Boolean
		get() = isCode && head in STATEMENT_KEYWORDS

	private companion object {
		val TOP_KEYWORDS = setOf(
			"package", "import", "args", "const", "val", "var", "if", "else", "elif", "when", "while", "for",
			"continue", "break", "fun", "return", "try", "catch", "finally", "throw", "pass", "command", "class",
			"struct", "enum", "interface", "constructor", "L", "^",
		)

		val STATEMENT_KEYWORDS = setOf("$", "const", "val", "var", "fun", "return", "class", "constructor")
	}
}

/** 実行者や位置を変える構文。同じ名前のコマンドと区別するため、直後が `(` のときだけキーワードになる。 */
internal val SOURCE_KEYWORDS = setOf(
	"as", "at", "positioned", "rotated", "facing", "anchored", "in", "align", "on", "summon",
)

/** 名前に使える文字か。 */
internal val Char.isNameChar: Boolean
	get() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '_'

/** インデントと、トークンの区切りに使える空白か。 */
internal val Char.isSpaceOrTab: Boolean
	get() = this == ' ' || this == '\t'

/** ソースを、文の単位で先頭から読む。 */
internal class LineReader(source: String) {
	// 末尾の改行の後ろは、行として数えない。先頭の BOM は、エディターが付けることがある。
	private val lines = source.removePrefix("\uFEFF").lines().let { if (it.last().isEmpty()) it.dropLast(1) else it }
	private var index = 0

	/** 閉じられていないと分かった括弧の、行番号と行の中での位置。読み直した行で、もう一度ファイルの最後まで探さないために使う。 */
	val unclosedBrackets = mutableSetOf<Pair<Int, Int>>()

	/** この番号の行から後では、次の行に続くコメントは閉じられていない。まだ見つかっていなければ null。 */
	var unclosedCommentLine: Int? = null

	/** この番号より前の行には、[skipToClosing] で探す行が無い。 */
	private var closingSearchEnd = 0

	/** 次の文の最初の行を、読み進めずに返す。空行とコメントの行は飛ばす。残っていなければ null。 */
	fun peek(): SourceLine? {
		while (index < lines.size) {
			val line = SourceLine(index + 1, lines[index])
			if (line.text.isNotEmpty() && line.head != "#") return line
			index++
		}
		return null
	}

	fun next(): SourceLine? = peek()?.also { index++ }

	/** 直前に読んだ行のすぐ次の行を返す。空行とコメントの行も飛ばさない。残っていなければ null。 */
	fun nextRaw(): SourceLine? = lines.getOrNull(index)?.let { SourceLine(++index, it) }

	/** 残りの行を読み飛ばす。 */
	fun skipToEnd() {
		index = lines.size
	}

	/** 次に読む行を、[line] の次の行に戻す。 */
	fun rewindTo(line: SourceLine) {
		index = line.number
	}

	/**
	 * 閉じられていない括弧か埋め込みの続きの行を、閉じ括弧か `:` で始まる行まで読み飛ばす。
	 *
	 * プログラムとして読む行より前に無ければ、続きの行は無かったとみなして何もしない。
	 */
	fun skipToClosing() {
		// 間違いのある行ごとに同じ範囲を探すと、時間が行数の 2 乗に比例する。
		if (index < closingSearchEnd) return
		for (position in index..<lines.size) {
			val line = SourceLine(position + 1, lines[position])
			if (line.head in CLOSING_HEADS) {
				index = position + 1
				return
			}
			closingSearchEnd = position + 1
			if (line.isCode) return
		}
	}

	/**
	 * 直前に読んだ行の内容 [first] と、行末の `\` でつながる続きの行を返す。
	 *
	 * `\` は残す。最後の要素が `\` で終わるのは、続きの行が無いときだけ。
	 */
	fun readContinued(first: String): List<String> {
		val parts = mutableListOf(first)
		while (parts.last().endsWith('\\')) {
			parts += nextRaw()?.text ?: break
		}
		return parts
	}

	private companion object {
		val CLOSING_HEADS = setOf(")", "]", "}", ":")
	}
}

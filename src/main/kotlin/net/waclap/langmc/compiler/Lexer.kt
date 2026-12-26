// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** 文の途中で見つかった構文エラー。その文の残りを読むのをやめるために投げる。 */
internal class SyntaxException(val line: Int, val kind: ErrorKind, vararg val args: String) : Exception()

internal sealed interface Token {
	val line: Int

	/** ソースでの表記。`"""` の文字列では、開始の `"""` だけになる。 */
	val text: String

	class Name(override val line: Int, override val text: String) : Token

	/** 型と値は、必要な型が分かる [Checker] で決める。[suffix] は小文字で、無ければ空。 */
	class Number(
		override val line: Int,
		override val text: String,
		val suffix: String,
		val isDecimal: Boolean,
	) : Token

	/** [value] は、エスケープを変換した後の内容。 */
	class StringLiteral(override val line: Int, override val text: String, val value: String) : Token

	class CharLiteral(override val line: Int, override val text: String, val value: Char) : Token

	class Symbol(override val line: Int, override val text: String) : Token

	/** 文の終わり。 */
	class End(override val line: Int) : Token {
		override val text = ""
	}
}

/**
 * [line] の [index] 文字目から始まる文を、トークンに分ける。
 *
 * 文が次の行に続くときは、その行を [reader] から読み進める。
 */
internal class Lexer(private val reader: LineReader, private var line: SourceLine, private var index: Int) {
	private val text: String
		get() = line.source

	/** [tokenize] で見つかった最初の間違い。 */
	var error: SyntaxException? = null
		private set

	/** まだ閉じられていない括弧。 */
	private val openBrackets = mutableListOf<OpenBracket>()

	private class OpenBracket(val token: Token) {
		/** 次の行に進む前の、最後の行。まだ進んでいなければ null。 */
		var lastLine: SourceLine? = null

		/** [lastLine] までに見つかった最初の間違い。 */
		var error: SyntaxException? = null
	}

	/**
	 * 最後の要素は [Token.End]。
	 *
	 * 間違いがあっても、続きの行が別の文として読まれないように、文の終わりまで読む。
	 */
	fun tokenize(): List<Token> {
		val tokens = mutableListOf<Token>()
		var isReading = true
		while (isReading) {
			when {
				// 行末の空白は、トークンとして読まない。
				index >= line.indent.length + line.text.length -> isReading = continueToNextLine()
				text[index].isSpaceOrTab -> index++
				text.startsWith("//", index) -> index = text.length
				text.startsWith("/*", index) -> skipBlockComment()
				else -> {
					val token = readToken()
					tokens += token
					isReading = checkBracket(token)
				}
			}
		}
		return tokens + Token.End(line.number)
	}

	/** 文が次の行に続いていれば、その行に進んで true を返す。 */
	private fun continueToNextLine(): Boolean {
		val next = reader.peek()
		if (openBrackets.isEmpty()) {
			if (next == null || !next.text.startsWith(".") && !next.text.startsWith("?.")) return false
		} else if (next == null) {
			reportUnclosed(openBrackets.first())
			return false
		}

		for (bracket in openBrackets.asReversed()) {
			// これより外側の括弧には、すでに記録してある。
			if (bracket.lastLine != null) break
			bracket.lastLine = line
			bracket.error = error
		}
		line = reader.next() ?: return false
		index = line.indent.length
		return true
	}

	/** [token] が括弧なら、対応を調べる。対応しない括弧で閉じられていれば、文の終わりとして false を返す。 */
	private fun checkBracket(token: Token): Boolean {
		if (token !is Token.Symbol) return true
		if (token.text in BRACKETS) openBrackets += OpenBracket(token)
		if (token.text !in BRACKETS.values) return true

		// 余分な閉じ括弧は、Parser がエラーにする。
		val bracket = openBrackets.removeLastOrNull() ?: return true
		if (BRACKETS[bracket.token.text] == token.text) return true
		reportUnclosed(bracket)
		return false
	}

	/**
	 * [bracket] が閉じられていないことを報告する。
	 *
	 * 後の行はこの文の続きではなかったとみなし、そこで見つかった間違いを取り消して、行を読み直せるようにする。
	 */
	private fun reportUnclosed(bracket: OpenBracket) {
		bracket.lastLine?.let {
			error = bracket.error
			reader.rewindTo(it)
		}
		report(bracket.token.line, ErrorKind.UNCLOSED_BRACKET, bracket.token.text)
	}

	private fun skipBlockComment() {
		val firstLine = line.number
		index += 2
		while (true) {
			val end = text.indexOf("*/", index)
			if (end >= 0) {
				index = end + 2
				return
			}

			val next = reader.nextRaw()
			if (next == null) {
				report(firstLine, ErrorKind.UNCLOSED_COMMENT)
				index = text.length
				return
			}
			line = next
			index = 0
		}
	}

	private fun readToken(): Token {
		val char = text[index]
		return when {
			text.startsWith(MULTILINE_QUOTE, index) -> readMultilineString()
			char == '"' -> readString()
			char == '\'' -> readChar()
			char in '0'..'9' -> readNumber()
			char.isNameChar -> Token.Name(line.number, text.nameAt(index)).also { index += it.text.length }
			else -> {
				val symbol = OPERATOR.matchAt(text, index)?.value ?: text.characterAt(index)
				Token.Symbol(line.number, symbol).also { index += symbol.length }
			}
		}
	}

	private fun readNumber(): Token.Number {
		val decimal = DECIMAL_NUMBER.matchAt(text, index)
		val match = decimal ?: INTEGER_NUMBER.matchAt(text, index)
		val number = match?.value.orEmpty()
		val rest = text.nameAt(index + number.length)
		if (match == null || rest.isNotEmpty()) report(line.number, ErrorKind.INVALID_NUMBER, number + rest)
		index += number.length + rest.length
		val suffix = match?.groupValues.orEmpty().drop(1).joinToString("").lowercase()
		return Token.Number(line.number, number, suffix, decimal != null)
	}

	private fun readString(): Token.StringLiteral {
		val start = index++
		val content = readUntil("\"")
		if (content == null) report(line.number, ErrorKind.UNCLOSED_QUOTE, "\"")
		val value = unescape(content.orEmpty(), line.number, canEmbed = true)
		return Token.StringLiteral(line.number, text.substring(start, index), value)
	}

	private fun readMultilineString(): Token.StringLiteral {
		val firstLine = line.number
		index += MULTILINE_QUOTE.length
		val contents = mutableListOf<String>()
		while (true) {
			val start = index
			val content = readUntil(MULTILINE_QUOTE)
			contents += content ?: text.substring(start)
			if (content != null) break

			val next = reader.nextRaw()
			if (next == null) {
				report(firstLine, ErrorKind.UNCLOSED_QUOTE, MULTILINE_QUOTE)
				break
			}
			line = next
			index = 0
		}
		return Token.StringLiteral(firstLine, MULTILINE_QUOTE, joinLines(firstLine, contents))
	}

	/** `"""` の中の各行 [contents] から字下げを取り除き、エスケープを変換して、1 つの文字列にする。 */
	private fun joinLines(firstLine: Int, contents: List<String>): String {
		val last = contents.lastIndex
		// 閉じる `"""` の前が空白だけなら、その空白を基準の字下げにする。
		val indent = contents.last().takeIf { last > 0 && it.isBlankLine }
		return contents.mapIndexedNotNull { offset, content ->
			val number = firstLine + offset
			when {
				last > 0 && offset == 0 && content.isEmpty() -> null
				indent == null -> content
				offset == last -> null
				content.isBlankLine -> ""
				// 開始の `"""` と同じ行には、字下げが無い。
				offset == 0 -> content
				else -> {
					if (!content.startsWith(indent)) report(number, ErrorKind.STRING_INDENT_MISMATCH)
					content.removePrefix(indent)
				}
			}?.let { unescape(it, number, canEmbed = true) }
		}.joinToString("\n")
	}

	private fun readChar(): Token.CharLiteral {
		val start = index++
		val content = readUntil("'")
		if (content == null) report(line.number, ErrorKind.UNCLOSED_QUOTE, "'")
		val literal = text.substring(start, index)
		val value = unescape(content.orEmpty(), line.number, canEmbed = false).singleOrNull()
		if (value == null) report(line.number, ErrorKind.INVALID_CHAR, literal)
		return Token.CharLiteral(line.number, literal, value ?: ' ')
	}

	/** [quote] の前までを返し、[quote] の次に進む。この行に [quote] が無ければ、行の終わりに進んで null を返す。 */
	private fun readUntil(quote: String): String? {
		val start = index
		while (index < text.length) {
			when {
				text[index] == '\\' -> index += 2
				text.startsWith(quote, index) -> {
					// `"""` の直前の `"` は文字として扱うので、`"` が 4 つ以上続くときは最後の 3 つで閉じる。
					while (quote == MULTILINE_QUOTE && text.startsWith(quote, index + 1)) index++
					index += quote.length
					return text.substring(start, index - quote.length)
				}
				else -> index++
			}
		}
		index = text.length
		return null
	}

	/** [content] のエスケープを変換する。[canEmbed] が true なら、値の埋め込みをエラーにする。 */
	private fun unescape(content: String, number: Int, canEmbed: Boolean): String = buildString {
		var position = 0
		while (position < content.length) {
			val embedding = if (canEmbed) EMBEDDING.matchAt(content, position) else null
			if (embedding != null) report(number, ErrorKind.UNSUPPORTED_SYNTAX, embedding.value)

			val char = content[position++]
			if (char != '\\') {
				append(char)
				continue
			}

			val escape = UNICODE_ESCAPE.matchAt(content, position)?.value ?: content.characterAt(position)
			position += escape.length
			val unescaped = if (escape.length == 5) escape.drop(1).toInt(16).toChar() else ESCAPES[escape]
			if (unescaped == null) report(number, ErrorKind.INVALID_ESCAPE, "\\$escape") else append(unescaped)
		}
	}

	private fun report(line: Int, kind: ErrorKind, vararg args: String) {
		error = error ?: SyntaxException(line, kind, *args)
	}

	private companion object {
		/** `$名前` か、`${式}` の始まり。 */
		val EMBEDDING = Regex("""\$(?:\{|[A-Za-z_][A-Za-z0-9_]*)""")

		/** 2 文字以上の演算子。長いものを先に調べる。 */
		val OPERATOR = Regex("""(?:>>>|>>|<<|\*\*|[-+*/%&|^])=|>>>|>>|<<|\*\*|[=!]==?|[<>]=|&&|\|\||\+\+|--""")

		/** 開く括弧と、対応する閉じる括弧。 */
		val BRACKETS = mapOf("(" to ")", "[" to "]", "{" to "}")

		const val MULTILINE_QUOTE = "\"\"\""

		/** `\` の後の文字と、変換した後の文字。 */
		val ESCAPES = mapOf(
			"n" to '\n', "t" to '\t', "r" to '\r', "\"" to '"', "'" to '\'', "\\" to '\\', "$" to '$',
		)

		/** `\uXXXX` の `\` より後。桁が足りないものも、エラーに表記を入れるために読む。 */
		val UNICODE_ESCAPE = Regex("u[0-9a-fA-F]{0,4}")
	}
}

private val String.isBlankLine: Boolean
	get() = all { it.isSpaceOrTab }

private fun String.nameAt(start: Int): String {
	var end = start
	while (end < length && this[end].isNameChar) end++
	return substring(start, end)
}

/** [start] にある 1 文字。サロゲートペアは分けない。行の終わりなら空。 */
private fun String.characterAt(start: Int): String =
	if (start < length) String(Character.toChars(codePointAt(start))) else ""

private val DECIMAL_NUMBER =
	Regex("""(?:0x[0-9a-fA-F]+p[+-]?\d+|0b[01]+p[+-]?\d+|\d+\.\d+(?:e[+-]?\d+)?|\d+e[+-]?\d+)([fFdD]?)""")

/** 16 進数の `b` `d` `f` は、接尾辞ではなく数字として読む。 */
private val INTEGER_NUMBER = Regex("""0x[0-9a-fA-F]+([lLsS]?)|(?:0b[01]+|\d+)([lLbBsSfFdD]?)""")

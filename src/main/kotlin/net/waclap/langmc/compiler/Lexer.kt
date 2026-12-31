// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** 文の途中で見つかった構文エラー。その文の残りを読むのをやめるために投げる。 */
internal class SyntaxException(val line: Int, val kind: ErrorKind, vararg val args: String) : Exception()

/** 式とブロックを合わせた入れ子の上限。コンパイラの再帰で、スレッドのスタックが足りなくなることを防ぐ。 */
internal const val MAX_NESTING = 256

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

	class StringLiteral(override val line: Int, override val text: String, val parts: List<TextPart>) : Token

	class CharLiteral(override val line: Int, override val text: String, val value: Char) : Token

	/** [isSpaced] は、前後の両方に空白か改行があれば true。 */
	class Symbol(override val line: Int, override val text: String, val isSpaced: Boolean) : Token

	/** 文の終わり。 */
	class End(override val line: Int) : Token {
		override val text = ""
	}
}

/** 文字列かコマンド行の一部。 */
internal sealed interface TextPart {
	/** [value] は、エスケープを変換した後の文字。 */
	class Literal(val value: String) : TextPart

	/** `$名前`。名前に使えない語のこともある。 */
	class Name(val name: Token.Name) : TextPart

	/** `${式}`。[tokens] は `${` より後の部分で、最後の要素は `}`。 */
	class Embedded(val tokens: List<Token>) : TextPart
}

/** 続いている文字を 1 つの [TextPart.Literal] にまとめながら、[TextPart] の並びを作る。 */
private class TextBuilder {
	private val parts = mutableListOf<TextPart>()
	private val literal = StringBuilder()

	operator fun plusAssign(text: String) {
		literal.append(text)
	}

	operator fun plusAssign(char: Char) {
		literal.append(char)
	}

	operator fun plusAssign(part: TextPart) {
		if (part is TextPart.Literal) {
			this += part.value
		} else {
			flush()
			parts += part
		}
	}

	fun build(): List<TextPart> {
		flush()
		return parts
	}

	private fun flush() {
		if (literal.isNotEmpty()) parts += TextPart.Literal(literal.toString())
		literal.clear()
	}
}

/**
 * [line] の [index] 文字目から始まる文を、トークンに分ける。
 *
 * 文が次の行に続くときは、その行を [reader] から読み進める。[depth] は、文を囲むブロックの段数。
 */
internal class Lexer(
	private val reader: LineReader,
	private var line: SourceLine,
	private var index: Int,
	private val depth: Int,
) {
	private val text: String
		get() = line.source

	/** [tokenize] か [readCommand] で見つかった間違い。閉じられていないものがあれば、その後の間違いは含まない。 */
	val errors: List<SyntaxException>
		get() {
			val last = foundErrors.lastOrNull() ?: return emptyList()
			// `'don't'` の最後の `'` は、2 つ目の `'` で文字が終わったために余ったもの。
			val isLeftover = last.kind == ErrorKind.UNCLOSED_QUOTE && last.args.contentEquals(arrayOf("'")) && last.line == splitCharLine
			return if (isLeftover) foundErrors.dropLast(1) else foundErrors
		}
	private val foundErrors = mutableListOf<SyntaxException>()

	/** データクラスの定義の行を読んでいるか。 */
	private val isDataDefinition = line.head == "data" && line.isCode

	/** `'don't'` のように、正しくない文字の後に語が続いている行。 */
	private var splitCharLine: Int? = null

	/** まだ閉じられていない括弧。 */
	private val openBrackets = mutableListOf<OpenBracket>()

	/** 今の位置を囲む `${}` の数。 */
	private var embeddingDepth = 0

	/** 埋め込みを閉じる `}` を、この位置より前で探す。`\` でつないだコマンド行では、元の行の終わり。 */
	private var embeddingLimit = Int.MAX_VALUE

	/** 閉じられていない `${` があった行。この行の後の `${` は、文字として読む。 */
	private var unclosedLine: SourceLine? = null

	/** [start] は、行の中での位置。 */
	private class OpenBracket(val token: Token, val start: Int) {
		/** 次の行に進む前の、最後の行。まだ進んでいなければ null。 */
		var lastLine: SourceLine? = null

		/** [lastLine] までに見つかった間違いの数。 */
		var errorCount = 0

		val position: Pair<Int, Int>
			get() = token.line to start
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
				index >= line.indent.length + line.text.length ->
					isReading = continueToNextLine(hasBackslash = tokens.lastOrNull()?.text == "\\")
				skipSpaceOrComment() -> {}
				else -> {
					val start = index
					val token = readToken()
					tokens += token
					isReading = checkBracket(token, start)
				}
			}
		}
		return tokens + Token.End(line.number)
	}

	/**
	 * [index] から始まるコマンド行を、`\` でつながる続きの行も含めて読む。
	 *
	 * 間違いがあっても、続きの行をすべて読み進める。
	 */
	fun readCommand(): List<TextPart> {
		val firstLine = line.number
		val lines = reader.readContinued(text.substring(index).trim())
		if (lines.last().endsWith('\\')) {
			report(firstLine + lines.lastIndex, ErrorKind.MISSING_CONTINUATION)
			return emptyList()
		}

		val contents = lines.map { it.removeSuffix("\\") }
		val command = contents.joinToString("").trimEnd()
		// つないだ後の、元の行ごとの終わりの位置。
		val ends = contents.runningFold(0) { end, content -> end + content.length }.drop(1)
		var offset = 0
		line = SourceLine(firstLine, command)
		index = 0

		val builder = TextBuilder()
		while (index < command.length) {
			when {
				command.startsWith("\\$", index) -> {
					builder += '$'
					index += 2
				}
				command[index] == '$' -> {
					// `$` の直後で行が分かれているときは、次の行に書かれた埋め込みとして扱う。
					while (offset < ends.lastIndex && ends[offset] <= index + 1) offset++
					if (line.number != firstLine + offset) line = SourceLine(firstLine + offset, command)
					embeddingLimit = ends[offset]
					builder += readDollar()
				}
				else -> builder += command[index++]
			}
		}
		return builder.build()
	}

	/** 文が次の行に続いていれば、その行に進んで true を返す。[hasBackslash] は、行末に `\` があれば true。 */
	private fun continueToNextLine(hasBackslash: Boolean): Boolean {
		val next = reader.peek()
		val outermost = openBrackets.firstOrNull()
		if (outermost == null) {
			// `\` は Parser がエラーにする。続けて書いたつもりのすぐ次の行は、別の文として読まない。
			val isContinued = hasBackslash && next?.number == line.number + 1
			if (next == null || !isContinued && !next.text.startsWith(".") && !next.text.startsWith("?.")) return false
		} else if (next == null || next.startsStatement && !isComponent(next) || outermost.position in reader.unclosedBrackets) {
			reader.unclosedBrackets += openBrackets.map { it.position }
			reportUnclosed(outermost)
			return false
		}

		for (bracket in openBrackets.asReversed()) {
			// これより外側の括弧には、すでに記録してある。
			if (bracket.lastLine != null) break
			bracket.lastLine = line
			bracket.errorCount = foundErrors.size
		}
		line = reader.next() ?: return false
		index = line.indent.length
		return true
	}

	/** [next] が、`data(` のすぐ中に書かれた定義フィールドの行か。 */
	private fun isComponent(next: SourceLine): Boolean =
		isDataDefinition && openBrackets.size == 1 && (next.head == "val" || next.head == "var")

	/** 行の [start] 文字目にある [token] が括弧なら、対応を調べる。対応しない括弧で閉じられていれば、文の終わりとして false を返す。 */
	private fun checkBracket(token: Token, start: Int): Boolean {
		if (token !is Token.Symbol) return true
		if (token.text in BRACKETS) openBrackets += OpenBracket(token, start)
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
		val lastLine = bracket.lastLine
		if (lastLine != null) reader.rewindTo(lastLine)
		val errorCount = if (lastLine == null) foundErrors.size else bracket.errorCount
		replaceErrors(errorCount, bracket.token.line, ErrorKind.UNCLOSED_BRACKET, bracket.token.text)
	}

	/** [index] に空白かコメントがあれば、読み飛ばして true を返す。 */
	private fun skipSpaceOrComment(): Boolean {
		when {
			text[index].isSpaceOrTab -> index++
			text.startsWith("//", index) -> index = text.length
			text.startsWith("/*", index) -> skipBlockComment()
			else -> return false
		}
		return true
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

			val isKnownUnclosed = embeddingDepth == 0 && reader.unclosedCommentLine?.let { line.number >= it } == true
			if (isKnownUnclosed) reader.skipToEnd()
			if (!moveToNextRawLine()) {
				if (embeddingDepth == 0) reader.unclosedCommentLine = reader.unclosedCommentLine ?: firstLine
				report(firstLine, ErrorKind.UNCLOSED_COMMENT)
				return
			}
		}
	}

	/** コメントか文字列の途中で、次の行に進む。続きの行が無いときと、`${}` の中では、行の終わりに進んで false を返す。 */
	private fun moveToNextRawLine(): Boolean {
		val next = if (embeddingDepth > 0) null else reader.nextRaw()
		line = next ?: line
		index = if (next == null) text.length else 0
		return next != null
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
				val end = index + symbol.length
				val isSpaced = text.getOrNull(index - 1)?.isSpaceOrTab != false && text.getOrNull(end)?.isSpaceOrTab != false
				index = end
				Token.Symbol(line.number, symbol, isSpaced)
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
		val errorCount = foundErrors.size
		val builder = TextBuilder()
		if (!readText("\"", builder)) replaceErrors(errorCount, line.number, ErrorKind.UNCLOSED_QUOTE, "\"")
		return Token.StringLiteral(line.number, text.substring(start, index), builder.build())
	}

	/** `"""` の文字列の 1 行。[indent] は、行頭のスペースとタブ。 */
	private class StringLine(val number: Int, val indent: String, val parts: List<TextPart>)

	private fun readMultilineString(): Token.StringLiteral {
		val firstLine = line.number
		val errorCount = foundErrors.size
		index += MULTILINE_QUOTE.length
		val lines = mutableListOf<StringLine>()
		while (true) {
			val start = index
			while (index < text.length && text[index].isSpaceOrTab) index++
			val indent = text.substring(start, index)
			val builder = TextBuilder()
			val isClosed = readText(MULTILINE_QUOTE, builder)
			lines += StringLine(line.number, indent, builder.build())
			if (isClosed || isTooDeep) break

			if (!moveToNextRawLine()) {
				replaceErrors(errorCount, firstLine, ErrorKind.UNCLOSED_QUOTE, MULTILINE_QUOTE)
				break
			}
		}
		return Token.StringLiteral(firstLine, MULTILINE_QUOTE, joinLines(lines))
	}

	/** `"""` の中の各行 [lines] から字下げを取り除き、つなげる。 */
	private fun joinLines(lines: List<StringLine>): List<TextPart> {
		val first = lines.first()
		val last = lines.last()
		// 閉じる `"""` の前が空白だけなら、その空白を基準の字下げにする。
		val margin = last.indent.takeIf { last !== first && last.parts.isEmpty() }
		val contents = lines.toMutableList()
		if (margin != null) contents.removeLast()
		if (last !== first && first.indent.isEmpty() && first.parts.isEmpty()) contents.removeFirst()

		val builder = TextBuilder()
		var hasMismatch = false
		for ((index, content) in contents.withIndex()) {
			if (index > 0) builder += '\n'
			when {
				margin == null -> builder += content.indent
				content.parts.isEmpty() -> {}
				// 開始の `"""` と同じ行には、字下げが無い。
				content === first -> builder += content.indent
				else -> {
					// 閉じる `"""` の字下げだけが間違っていることもあるので、最初の行だけを報告する。
					if (!content.indent.startsWith(margin) && !hasMismatch) {
						report(content.number, ErrorKind.STRING_INDENT_MISMATCH)
						hasMismatch = true
					}
					builder += content.indent.removePrefix(margin)
				}
			}
			for (part in content.parts) builder += part
		}
		return builder.build()
	}

	private fun readChar(): Token.CharLiteral {
		val start = index++
		val errorCount = foundErrors.size
		val builder = TextBuilder()
		if (!readText("'", builder)) replaceErrors(errorCount, line.number, ErrorKind.UNCLOSED_QUOTE, "'")
		val literal = text.substring(start, index)
		val value = (builder.build().singleOrNull() as? TextPart.Literal)?.value?.singleOrNull()
		// 中のエスケープの間違いは、報告済み。
		if (value == null && foundErrors.size == errorCount) {
			report(line.number, ErrorKind.INVALID_CHAR, literal)
			val next = (index..<text.length).firstOrNull { !text[it].isSpaceOrTab }
			if (next != null && text[next].isNameChar) splitCharLine = line.number
		}
		return Token.CharLiteral(line.number, literal, value ?: ' ')
	}

	/** この行を [quote] の次まで読み、内容を [builder] に加える。[quote] が無ければ、行の終わりまで読んで false を返す。 */
	private fun readText(quote: String, builder: TextBuilder): Boolean {
		while (index < text.length) {
			val char = text[index]
			when {
				char == '\\' -> readEscape()?.let { builder += it }
				text.startsWith(quote, index) -> {
					// `"""` の直前の `"` は文字として扱うので、`"` が 4 つ以上続くときは最後の 3 つで閉じる。
					while (quote == MULTILINE_QUOTE && text.startsWith(quote, index + 1)) builder += text[index++]
					index += quote.length
					return true
				}
				char == '$' && quote != "'" -> builder += readDollar()
				else -> {
					builder += char
					index++
				}
			}
		}
		return false
	}

	/** [index] の `\` から始まるエスケープを読み、対応する文字を返す。正しくなければ null。 */
	private fun readEscape(): Char? {
		index++
		val escape = UNICODE_ESCAPE.matchAt(text, index)?.value ?: text.characterAt(index)
		index += escape.length
		val char = if (escape.length == 5) escape.drop(1).toInt(16).toChar() else ESCAPES[escape]
		if (char == null) report(line.number, ErrorKind.INVALID_ESCAPE, "\\$escape")
		return char
	}

	/** [index] の `$` から始まる埋め込みを読む。埋め込みでなければ、`$` を文字として読む。 */
	private fun readDollar(): TextPart {
		index++
		val name = text.nameAt(index)
		if (name.isNotEmpty() && name.first() !in '0'..'9') {
			index += name.length
			return TextPart.Name(Token.Name(line.number, name))
		}
		if (text.getOrNull(index) != '{' || line === unclosedLine) return TextPart.Literal("$")

		if (depth + embeddingDepth >= MAX_NESTING) {
			report(line.number, ErrorKind.NESTING_TOO_DEEP, "$MAX_NESTING")
			// 外側の埋め込みは閉じられないまま終わるが、入れ子の間違いだけを残す。
			index = text.length
			return TextPart.Literal("")
		}

		val start = ++index
		val errorCount = foundErrors.size
		embeddingDepth++
		val tokens = readEmbeddedTokens()
		embeddingDepth--
		if (tokens != null) {
			if (tokens.size == 1) report(line.number, ErrorKind.EMPTY_EMBEDDING)
			return TextPart.Embedded(tokens)
		}

		if (isTooDeep) return TextPart.Literal("")
		// 閉じる `}` を探す間に、文字列の終わりまで読んでいるかもしれないので、`${` の次から文字として読み直す。
		replaceErrors(errorCount, line.number, ErrorKind.UNCLOSED_EMBEDDING)
		unclosedLine = line
		index = start
		return TextPart.Literal("\${")
	}

	/** `${` の次から、対応する `}` までを読む。同じ行に `}` が無ければ null。 */
	private fun readEmbeddedTokens(): List<Token>? {
		val tokens = mutableListOf<Token>()
		val brackets = mutableListOf<Token>()
		while (index < minOf(text.length, embeddingLimit)) {
			if (skipSpaceOrComment()) continue

			val token = readToken()
			tokens += token
			if (token !is Token.Symbol) continue
			if (token.text in BRACKETS) brackets += token
			if (token.text !in BRACKETS.values) continue

			val bracket = brackets.removeLastOrNull()
			if (bracket == null) {
				// ほかの余分な閉じ括弧は、Parser がエラーにする。
				if (token.text == "}") return tokens
			} else if (BRACKETS[bracket.text] != token.text) {
				report(bracket.line, ErrorKind.UNCLOSED_BRACKET, bracket.text)
				return tokens
			}
		}
		return null
	}

	/** 埋め込みの入れ子が上限を超えたか。その行の残りは読まない。 */
	private val isTooDeep: Boolean
		get() = foundErrors.lastOrNull()?.kind == ErrorKind.NESTING_TOO_DEEP

	/** 閉じられていないことを報告する。その中で見つかった、[errorCount] 件目より後の間違いは取り消す。 */
	private fun replaceErrors(errorCount: Int, line: Int, kind: ErrorKind, vararg args: String) {
		if (isTooDeep) return
		foundErrors.subList(errorCount, foundErrors.size).clear()
		report(line, kind, *args)
	}

	/** 閉じられていないものの後は、書かれたとおりに区切れていないので、間違いを報告しない。 */
	private fun report(line: Int, kind: ErrorKind, vararg args: String) {
		if (foundErrors.lastOrNull()?.kind !in UNCLOSED_KINDS) foundErrors += SyntaxException(line, kind, *args)
	}

	private companion object {
		/** 2 文字以上の演算子。長いものを先に調べる。 */
		val OPERATOR = Regex("""(?:>>>|>>|<<|\*\*|[-+*/%&|^])=|>>>|>>|<<|\*\*|[=!]==?|[<>]=|&&|\|\||\+\+|--|->|\?[.:?]|\.\.<?""")

		/** 開く括弧と、対応する閉じる括弧。 */
		val BRACKETS = mapOf("(" to ")", "[" to "]", "{" to "}")

		const val MULTILINE_QUOTE = "\"\"\""

		val UNCLOSED_KINDS = setOf(
			ErrorKind.UNCLOSED_QUOTE, ErrorKind.UNCLOSED_BRACKET, ErrorKind.UNCLOSED_COMMENT, ErrorKind.UNCLOSED_EMBEDDING,
			ErrorKind.NESTING_TOO_DEEP,
		)

		/** `\` の後の文字と、変換した後の文字。 */
		val ESCAPES = mapOf(
			"n" to '\n', "t" to '\t', "r" to '\r', "\"" to '"', "'" to '\'', "\\" to '\\', "$" to '$',
		)

		/** `\uXXXX` の `\` より後。桁が足りないものも、エラーに表記を入れるために読む。 */
		val UNICODE_ESCAPE = Regex("u[0-9a-fA-F]{0,4}")
	}
}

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

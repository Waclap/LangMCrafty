// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** [source] を構文木にする。間違いは [errors] に集める。 */
internal class Parser(private val source: SourceFile) {
	val errors = mutableListOf<CompileError>()

	private val reader = LineReader(source.text)

	/** ファイルで最初に使われたインデントの文字。 */
	private var indentChar: Char? = null
	private var hasMixedIndent = false

	fun parse(): List<Statement> {
		val script = mutableListOf<Statement>()
		val width = reader.peek()?.indent?.length ?: 0
		var previousWidth = width
		while (true) {
			val line = reader.next() ?: return script
			// スペースとタブの幅は比べられないので、混在した行では幅を調べない。
			if (checkIndentChars(line)) {
				val lineWidth = line.indent.length
				// 同じ幅でずれた行が続くときは、最初の行だけを報告する。
				if (lineWidth != width && lineWidth != previousWidth) {
					report(line.number, ErrorKind.INCONSISTENT_INDENT, "$width", "$lineWidth")
				}
				previousWidth = lineWidth
			}
			parseLine(line)?.let { script += it }
		}
	}

	/** [line] のインデントが、ファイルで最初に使われた文字だけなら true。混在は最初の 1 か所だけを報告する。 */
	private fun checkIndentChars(line: SourceLine): Boolean {
		val expected = indentChar ?: line.indent.firstOrNull()
		indentChar = expected
		if (line.indent.all { it == expected }) return true

		if (!hasMixedIndent) report(line.number, ErrorKind.MIXED_INDENT)
		hasMixedIndent = true
		return false
	}

	private fun parseLine(line: SourceLine): Statement? = when {
		line.head == "*" -> parseCommand(line.number, line.text.drop(1).trimStart())
		line.head == "$" && line.isCode -> parseEvaluate(line)
		line.isCode -> {
			report(line.number, ErrorKind.UNSUPPORTED_LINE, line.head)
			skipContinued(line)
			skipBlock(line)
			null
		}
		else -> parseCommand(line.number, line.text)
	}

	private fun parseEvaluate(line: SourceLine): Statement? = try {
		val tokens = Lexer(reader, line, line.indent.length + 1).tokenize()
		Statement.Evaluate(line.number, ExpressionParser(tokens).parse())
	} catch (e: SyntaxException) {
		report(e.line, e.kind, *e.args)
		skipBlock(line)
		null
	}

	private fun parseCommand(number: Int, text: String): Statement? {
		val parts = reader.readContinued(text)
		if (parts.last().endsWith('\\')) {
			report(number + parts.lastIndex, ErrorKind.MISSING_CONTINUATION)
			return null
		}

		val command = parts.joinToString("") { it.removeSuffix("\\") }.trimEnd()
		val embedding = EMBEDDING.find(command) ?: return Statement.Command(number, command)
		var end = 0
		val part = parts.indexOfFirst {
			end += it.removeSuffix("\\").length
			embedding.range.first < end
		}
		report(number + part, ErrorKind.UNSUPPORTED_EMBEDDING)
		return null
	}

	/** [owner] より深くインデントされた行を読み飛ばす。中の間違いは報告しない。 */
	private fun skipBlock(owner: SourceLine) {
		while (true) {
			val line = reader.peek() ?: return
			if (line.indent.length <= owner.indent.length) return
			reader.next()
			// 続きの行は、インデントが浅くてもブロックの一部になる。
			skipContinued(line)
		}
	}

	/** [line] から始まる文の、続きの行を読み飛ばす。中の間違いは報告しない。 */
	private fun skipContinued(line: SourceLine) {
		if (!line.isCode) {
			reader.readContinued(line.text)
			return
		}
		try {
			Lexer(reader, line, line.indent.length).tokenize()
		} catch (_: SyntaxException) {
			// 対応していない行の間違いは調べない。
		}
	}

	private fun report(line: Int, kind: ErrorKind, vararg args: String) {
		errors += CompileError(source.path, line, kind, args.toList())
	}

	private companion object {
		/** `$名前`、`${式}`、`\$` のどれか。 */
		val EMBEDDING = Regex("""\$[A-Za-z_{]|\\\$""")
	}
}

/** 1 つの式を表す [tokens] を構文木にする。間違いは [SyntaxException] で伝える。 */
private class ExpressionParser(private val tokens: List<Token>) {
	private var index = 0
	private val current: Token
		get() = tokens[index]

	fun parse(): Expression {
		val expression = parseExpression()
		if (current !is Token.End) fail()
		return expression
	}

	private fun parseExpression(): Expression {
		val token = current
		return when {
			token is Token.Number -> {
				index++
				numberLiteral(token, token.text)
			}
			token is Token.StringLiteral -> {
				index++
				Expression.StringLiteral(token.line, token.value)
			}
			token is Token.CharLiteral -> {
				index++
				Expression.CharLiteral(token.line, token.value)
			}
			token is Token.Name -> parseName(token)
			accept("(") -> parseExpression().also { expect(")") }
			token.text == "-" -> parseNegativeNumber()
			else -> fail()
		}
	}

	private fun parseName(name: Token.Name): Expression {
		index++
		if (name.text == "true" || name.text == "false") {
			return Expression.BoolLiteral(name.line, name.text == "true")
		}
		// `if (` と `when (` を、関数の呼び出しとして読まない。
		if (name.text in UNSUPPORTED_KEYWORDS || !accept("(")) throw SyntaxException(name.line, ErrorKind.UNSUPPORTED_SYNTAX, name.text)
		return Expression.Call(name.line, name.text, parseArguments())
	}

	/** `(` の次から `)` までを読む。 */
	private fun parseArguments(): List<Expression> {
		if (accept(")")) return emptyList()

		val arguments = mutableListOf(parseExpression())
		while (accept(",")) arguments += parseExpression()
		expect(")")
		return arguments
	}

	/** 最小値も読めるように、`-` が直接付いた数値は、符号も含めて 1 つのリテラルにする。 */
	private fun parseNegativeNumber(): Expression {
		val number = tokens[index + 1] as? Token.Number ?: fail()
		index += 2
		return numberLiteral(number, "-${number.text}")
	}

	private fun numberLiteral(number: Token.Number, text: String) =
		Expression.NumberLiteral(number.line, text, number.suffix, number.isDecimal)

	private fun accept(symbol: String): Boolean {
		val accepted = current.let { it is Token.Symbol && it.text == symbol }
		if (accepted) index++
		return accepted
	}

	private fun expect(symbol: String) {
		if (!accept(symbol)) fail()
	}

	/** [current] が、ここに書けないことを伝える。 */
	private fun fail(): Nothing {
		val token = current
		if (token is Token.End) throw SyntaxException(token.line, ErrorKind.UNEXPECTED_END)
		val kind = if (token.text in UNSUPPORTED_OPERATORS) ErrorKind.UNSUPPORTED_SYNTAX else ErrorKind.UNEXPECTED_TOKEN
		throw SyntaxException(token.line, kind, token.text)
	}

	private companion object {
		/** まだ対応していない演算子の、最初の 1 文字または語。 */
		val UNSUPPORTED_OPERATORS = "+-*/%&|^~!<>=?:.[]{}#".map { "$it" }.toSet() + setOf("in", "is")

		val UNSUPPORTED_KEYWORDS = setOf("if", "when")
	}
}

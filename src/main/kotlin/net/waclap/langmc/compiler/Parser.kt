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
		line.isCode -> parseCode(line)
		else -> parseCommand(line.number, line.text)
	}

	private fun parseCode(line: SourceLine): Statement? {
		val lexer = Lexer(reader, line, line.indent.length + line.head.length)
		val parser = StatementParser(line, lexer.tokenize())
		return try {
			if (line.head !in SUPPORTED_HEADS) {
				throw SyntaxException(line.number, ErrorKind.UNSUPPORTED_LINE, line.head)
			}
			lexer.error?.let { throw it }
			parser.parse()
		} catch (e: SyntaxException) {
			report(e.line, e.kind, *e.args)
			skipBlock(line)
			if (line.head in DECLARATION_HEADS) Statement.InvalidDeclare(line.number, parser.declaredNames()) else null
		}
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
		if (line.isCode) Lexer(reader, line, line.indent.length).tokenize() else reader.readContinued(line.text)
	}

	private fun report(line: Int, kind: ErrorKind, vararg args: String) {
		errors += CompileError(source.path, line, kind, args.toList())
	}

	private companion object {
		/** `$名前`、`${式}`、`\$` のどれか。 */
		val EMBEDDING = Regex("""\$[A-Za-z_{]|\\\$""")

		val DECLARATION_HEADS = setOf("val", "var", "const")

		val SUPPORTED_HEADS = setOf("$", "val", "var")
	}
}

/** コードの行 [line] の文を構文木にする。[tokens] は、行頭の語より後の部分。間違いは [SyntaxException] で伝える。 */
private class StatementParser(private val line: SourceLine, private val tokens: List<Token>) {
	private var index = 0
	private val current: Token
		get() = tokens[index]

	fun parse(): Statement {
		val statement = if (line.head == "$") parseEvaluate() else parseDeclare()
		if (current !is Token.End) fail()
		return statement
	}

	/** 宣言の途中に間違いがあっても読み取れる、変数の名前。 */
	fun declaredNames(): List<String> = tokens
		.takeWhile { it is Token.Name || it.text == "," || it.text == "(" }
		.filter { it is Token.Name && it.text !in INVALID_NAMES }
		.map { it.text }

	private fun parseEvaluate(): Statement {
		val name = current
		if (name !is Token.Name || tokens[index + 1].text != "=") {
			return Statement.Evaluate(line.number, parseExpression())
		}
		checkName(name)
		index += 2
		return Statement.Assign(line.number, name.text, parseExpression())
	}

	private fun parseDeclare(): Statement {
		val name = current
		if (name !is Token.Name) {
			// クラスの分解。
			if (name.text == "(") unsupported(name)
			fail(COMMENT_START)
		}
		index++
		// 複数の値の受け取り。
		if (current.text == ",") unsupported(current)
		checkName(name)

		val type = if (accept(":")) parseType() else null
		if (current is Token.End) {
			if (type == null) throw SyntaxException(name.line, ErrorKind.MISSING_TYPE_AND_VALUE, name.text)
			val declaration = "${line.head} ${name.text}: ${type.sourceName}"
			throw SyntaxException(name.line, ErrorKind.UNSUPPORTED_SYNTAX, declaration)
		}
		// 型の後には、`?` や `[]` のように、まだ対応していない記号が続くことがある。
		if (!accept("=")) fail(if (type == null) COMMENT_START else UNSUPPORTED_OPERATORS)
		return Statement.Declare(line.number, name.text, line.head == "val", type, parseExpression())
	}

	private fun parseType(): Type {
		val token = current
		val type = Type.named(token.text)
		if (type == null) {
			// クラスか関数型。
			if (token.text == "(" || token is Token.Name && token.text !in INVALID_NAMES) unsupported(token)
			fail(COMMENT_START)
		}
		index++
		return type
	}

	private fun checkName(name: Token.Name) {
		if (name.text in INVALID_NAMES) throw SyntaxException(name.line, ErrorKind.INVALID_NAME, name.text)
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
			accept("(") -> parseParenthesized()
			token.text == "-" -> parseNegativeNumber()
			else -> fail()
		}
	}

	/** `(` の次から `)` までを読む。 */
	private fun parseParenthesized(): Expression {
		val type = Type.named(current.text)
		// キャスト。
		if (type != null && tokens[index + 1].text == ")") {
			throw SyntaxException(current.line, ErrorKind.UNSUPPORTED_SYNTAX, "(${type.sourceName})")
		}
		return parseExpression().also { expect(")") }
	}

	private fun parseName(name: Token.Name): Expression {
		index++
		if (name.text == "true" || name.text == "false") {
			return Expression.BoolLiteral(name.line, name.text == "true")
		}
		if (name.text in UNSUPPORTED_KEYWORDS) unsupported(name)
		checkName(name)
		return if (accept("(")) {
			Expression.Call(name.line, name.text, parseArguments())
		} else {
			Expression.Variable(name.line, name.text)
		}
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

	/** [current] が、ここに書けないことを伝える。[unsupported] は、対応すればここに書ける記号と語。 */
	private fun fail(unsupported: Set<String> = UNSUPPORTED_OPERATORS): Nothing {
		val token = current
		if (token is Token.End) throw SyntaxException(token.line, ErrorKind.UNEXPECTED_END)
		if (token.text in unsupported) unsupported(token)
		throw SyntaxException(token.line, ErrorKind.UNEXPECTED_TOKEN, token.text)
	}

	private fun unsupported(token: Token): Nothing =
		throw SyntaxException(token.line, ErrorKind.UNSUPPORTED_SYNTAX, token.text)

	private companion object {
		/** まだ対応していない演算子の、最初の 1 文字または語。 */
		val UNSUPPORTED_OPERATORS = "+-*/%&|^~!<>=?:.[]{}#".map { "$it" }.toSet() + setOf("==", "===", "in", "is")

		/** まだ対応していないコメントの、最初の 1 文字。 */
		val COMMENT_START = setOf("/")

		/** まだ対応していない式を始める語。 */
		val UNSUPPORTED_KEYWORDS = setOf("if", "when", "new", "this", "super", "instance", "null")

		/** 変数と関数の名前に使えない語。 */
		val INVALID_NAMES = setOf(
			"_", "if", "else", "elif", "when", "case", "while", "for", "continue", "break", "return", "try", "catch",
			"finally", "throw", "pass", "package", "import", "const", "val", "var", "fun", "class", "struct", "enum",
			"interface", "constructor", "new", "this", "super", "instance", "is", "in", "true", "false", "null", "bool",
			"char", "byte", "short", "int", "long", "float", "double", "string",
		)
	}
}

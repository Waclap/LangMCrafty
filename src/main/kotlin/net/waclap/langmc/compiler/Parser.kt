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
			fail(emptySet())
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
		if (!accept("=")) fail(if (type == null) emptySet() else UNSUPPORTED_TYPE_SUFFIXES)
		return Statement.Declare(line.number, name.text, line.head == "val", type, parseExpression())
	}

	private fun parseType(): Type {
		val token = current
		val type = Type.named(token.text)
		if (type == null) {
			// クラスか関数型。
			if (token.text == "(" || token is Token.Name && token.text !in INVALID_NAMES) unsupported(token)
			fail(emptySet())
		}
		index++
		return type
	}

	private fun checkName(name: Token.Name) {
		if (name.text in INVALID_NAMES) throw SyntaxException(name.line, ErrorKind.INVALID_NAME, name.text)
	}

	/** 優先順位が [weakestRank] かそれより強い演算子だけを、1 つの式として読む。 */
	private fun parseExpression(weakestRank: Int = Int.MAX_VALUE): Expression {
		var left = parseOperand()
		while (true) {
			val token = current
			val operator = BinaryOperator.entries.find { it.symbol == token.text }
			if (operator == null || operator.rank > weakestRank) return left
			index++
			val right = parseExpression(if (operator.isRightAssociative) operator.rank else operator.rank - 1)
			left = Expression.Binary(token.line, operator, left, right)
		}
	}

	/** 前置の演算子とキャストも含めて、二項演算子の片側を読む。 */
	private fun parseOperand(): Expression {
		val token = current
		val operator = UnaryOperator.entries.find { it.symbol == token.text }
		return when {
			operator != null -> {
				index++
				parseUnary(token.line, operator)
			}
			token is Token.Number -> {
				index++
				Expression.NumberLiteral(token.line, token.text, token.suffix, token.isDecimal)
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
			accept("(") -> parseParenthesized(token.line)
			else -> fail(UNSUPPORTED_PREFIXES)
		}
	}

	/** [operator] の次から読む。 */
	private fun parseUnary(line: Int, operator: UnaryOperator): Expression {
		val next = current
		val value = parseExpression(operator.rank)
		// 最小値も読めるように、`-` が直接付いた数値は、符号も含めて 1 つのリテラルにする。
		if (operator == UnaryOperator.NEGATE && next is Token.Number && value is Expression.NumberLiteral) {
			return Expression.NumberLiteral(value.line, "-${value.text}", value.suffix, value.isDecimal)
		}
		return Expression.Unary(line, operator, value)
	}

	/** `(` の次から、`)` か、キャストする値までを読む。 */
	private fun parseParenthesized(line: Int): Expression {
		val name = current
		val next = tokens[index + 1]
		if (name is Token.Name && next.text == ")") {
			val type = Type.named(name.text)
			if (type != null) {
				index += 2
				return Expression.Cast(line, type, parseExpression(CAST_RANK))
			}
			// クラスへのキャスト。`(x) - 1` は計算として読む。
			if (name.text !in INVALID_NAMES && tokens[index + 2].startsCastValue) {
				throw SyntaxException(line, ErrorKind.UNSUPPORTED_SYNTAX, "(${name.text})")
			}
		}
		// 配列型か nullable 型へのキャスト。
		if (Type.named(name.text) != null && next.text in UNSUPPORTED_TYPE_SUFFIXES) unsupported(next)
		return parseExpression().also { expect(")") }
	}

	/** `(名前)` の直後にあるとき、`(名前)` をクラスへのキャストとして読むトークンか。 */
	private val Token.startsCastValue: Boolean
		get() = when (this) {
			is Token.Name -> text !in INVALID_NAMES || text in UNSUPPORTED_KEYWORDS || text == "true" || text == "false"
			is Token.Symbol -> text in CAST_VALUE_START
			is Token.End -> false
			else -> true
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
		const val CAST_RANK = 4

		/** 式の後に続くもののうち、まだ対応していないものの最初の記号または語。 */
		val UNSUPPORTED_OPERATORS = setOf(
			"=", "+=", "-=", "*=", "/=", "%=", "**=", "&=", "|=", "^=", "<<=", ">>=", ">>>=", "==", "!=", "===", "!==",
			"<", "<=", ">", ">=", "&&", "||", "++", "--", "?", ".", "[", "{", "!", "in", "is",
		)

		/** 式を始めるもののうち、まだ対応していないものの最初の記号。 */
		val UNSUPPORTED_PREFIXES = setOf("!", "++", "--", "#", "[", "{", ":")

		/** 型の名前の後に続くもののうち、まだ対応していないものの最初の記号。 */
		val UNSUPPORTED_TYPE_SUFFIXES = setOf("?", "[")

		/** クラスへキャストする値を始める記号。ほかの記号は、括弧で囲んだ変数の後にも続くことがある。 */
		val CAST_VALUE_START = setOf("(", "~", "!", "#")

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

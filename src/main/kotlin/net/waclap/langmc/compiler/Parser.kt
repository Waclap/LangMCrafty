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

	fun parse(): List<Statement> = parseBlock(owner = null)

	/** [owner] のブロックの中身を読む。[owner] が null なら、ファイルの最後まで読む。 */
	private fun parseBlock(owner: SourceLine?): List<Statement> {
		val statements = mutableListOf<Statement>()
		readBlock(owner) { line, isAligned ->
			val errorCount = errors.size
			// インデントがずれた行では、対応する `if` や `when` が無い原因もずれにあるとみなす。
			if (line.head in BRANCH_HEADS && isAligned) report(line.number, ErrorKind.ELSE_WITHOUT_IF, line.head)
			val statement = if (line.head == "case" && !isAligned) {
				skipStatement(line)
				null
			} else {
				parseLine(line)
			}
			if (errors.size > errorCount || !isAligned) statements += Statement.Invalid(line.number)
			if (statement != null) statements += statement
		}
		return statements
	}

	/** [owner] のブロックにある文の最初の行を、1 つずつ [parse] に渡す。`isAligned` は、インデントの幅が揃っていれば true。 */
	private fun readBlock(owner: SourceLine?, parse: (line: SourceLine, isAligned: Boolean) -> Unit) {
		var width: Int? = null
		var previousWidth: Int? = null
		while (true) {
			val line = reader.peek() ?: return
			if (owner != null && !isInBlock(line, owner)) return
			reader.next()

			var isAligned = false
			// スペースとタブの幅は比べられないので、混在した行では幅を調べない。
			if (checkIndentChars(line)) {
				val lineWidth = line.indent.length
				val expected = width ?: lineWidth
				width = expected
				isAligned = lineWidth == expected
				// 同じ幅でずれた行が続くときは、最初の行だけを報告する。
				if (!isAligned && lineWidth != previousWidth) {
					report(line.number, ErrorKind.INCONSISTENT_INDENT, "$expected", "$lineWidth")
				}
				previousWidth = lineWidth
			}
			parse(line, isAligned)
		}
	}

	/** [line] が、[owner] のブロックの中にあるか。 */
	private fun isInBlock(line: SourceLine, owner: SourceLine): Boolean = when {
		owner.indent.startsWith(line.indent) -> false
		line.indent.startsWith(owner.indent) -> true
		// スペースとタブが混在していて、深さを比べられない。混在のほかにエラーが出にくいように、中にあるとみなす。
		else -> line.head !in BRANCH_HEADS && line.head != "case"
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
		line.head == "*" -> parseCommand(line, line.indent.length + line.head.length)
		line.head == "if" || line.head in BRANCH_HEADS -> parseIf(line)
		line.head == "when" -> parseWhen(line)
		line.head == "while" -> parseWhile(line)
		line.isCode -> parseCode(line)
		else -> parseCommand(line, line.indent.length)
	}

	/** [first] の行から、それに続く `elif` と `else` のブロックまでを読む。 */
	private fun parseIf(first: SourceLine): Statement {
		val branches = mutableListOf(parseBranch(first))
		var last = first
		while (last.head != "else") {
			val next = reader.peek() ?: break
			val isShallower = next.indent != last.indent && last.indent.startsWith(next.indent)
			if (next.head !in BRANCH_HEADS || isShallower) break
			reader.next()
			checkIndentChars(next)
			branches += parseBranch(next)
			last = next
		}
		return Statement.If(first.number, branches)
	}

	/** [line] の `if` か `elif` か `else` と、そのブロックを読む。[line] に間違いがあっても、ブロックは読む。 */
	private fun parseBranch(line: SourceLine): Branch {
		val errorCount = errors.size
		val condition = parseBlockStart(line) { parseBranchStart(line) }
		return Branch(condition, parseContent(line, errorCount))
	}

	/** `while` と、そのブロックを読む。[line] に間違いがあっても、ブロックは読む。 */
	private fun parseWhile(line: SourceLine): Statement {
		val errorCount = errors.size
		val lexer = Lexer(reader, line, line.indent.length + line.head.length)
		val parser = StatementParser(lexer.tokenize())
		val condition = parseBlockStart(line, lexer, parser) {
			skipLabel(line)
			parseBranchStart(line)
		}
		return Statement.While(line.number, parser.label, condition, parseContent(line, errorCount))
	}

	/** ブロックを始める [line] を、[parse] で読む。[isCase] は、`when` の中の行なら true。間違いがあれば、報告して null を返す。 */
	private fun <T> parseBlockStart(
		line: SourceLine,
		lexer: Lexer = Lexer(reader, line, line.indent.length + line.head.length),
		parser: StatementParser = StatementParser(lexer.tokenize()),
		isCase: Boolean = false,
		parse: StatementParser.() -> T,
	): T? {
		return try {
			// 同じ行の中身は式とは限らないので、字句の間違いより先に調べる。
			if (isCase) parser.checkCaseSeparator(":")
			parser.checkBlockContent()
			lexer.error?.let { throw it }
			parser.parse().also { parser.expectEnd() }
		} catch (e: SyntaxException) {
			report(e)
			null
		}
	}

	/** [line] のブロックの中身を読む。[line] を読む前の間違いの数 [errorCount] から増えていなければ、中身が無いことも報告する。 */
	private fun parseContent(line: SourceLine, errorCount: Int): List<Statement> {
		val isEmpty = reader.peek()?.let { isInBlock(it, line) } != true
		if (isEmpty && errors.size == errorCount) report(line.number, ErrorKind.EMPTY_BLOCK)
		return parseBlock(line)
	}

	/** 文としての `when` を読む。[line] に間違いがあっても、`case` は読む。 */
	private fun parseWhen(line: SourceLine): Statement {
		val errorCount = errors.size
		val subject = parseBlockStart(line) { parseBranchStart(line) }
		return Statement.When(line.number, subject, readCases(line, line.number, errorCount, isValue = false, ::parseBlockCase))
	}

	/** 値としての `when` を、[parseSubject] で行の終わりまで読み、続けて [owner] のブロックにある `case` を読む。 */
	private fun parseWhenValue(owner: SourceLine, line: Int, parseSubject: () -> Expression): Expression {
		val errorCount = errors.size
		val subject = try {
			parseSubject()
		} catch (e: SyntaxException) {
			report(e)
			null
		}
		return Expression.When(line, subject, readCases(owner, line, errorCount, isValue = true, ::parseValueCase))
	}

	/**
	 * [owner] のブロックにある `case` と `else` を、[parse] で読む。
	 *
	 * [whenLine] は `when` のある行、[errorCount] は `when` を読む前の間違いの数。
	 */
	private fun <T> readCases(
		owner: SourceLine,
		whenLine: Int,
		errorCount: Int,
		isValue: Boolean,
		parse: (SourceLine) -> Case<T>,
	): List<Case<T>> {
		val cases = mutableListOf<Case<T>>()
		var hasElse = false
		var hasInvalidLine = false
		readBlock(owner) { line, _ ->
			if (line.head == "case" || line.head == "else") {
				if (hasElse) report(line.number, ErrorKind.CASE_AFTER_ELSE, line.head)
				hasElse = hasElse || line.head == "else"
				cases += parse(line)
			} else {
				hasInvalidLine = true
				report(line.number, ErrorKind.INVALID_WHEN_LINE)
				// `if` に続く `else` を、`when` のものとして読まないようにする。
				if (line.head == "if") parseIf(line) else skipStatement(line)
			}
		}
		if (hasInvalidLine) return cases

		if (cases.isEmpty()) {
			if (errors.size == errorCount) report(whenLine, ErrorKind.MISSING_CASE)
		} else if (isValue && !hasElse) {
			report(whenLine, ErrorKind.MISSING_ELSE_VALUE, "when", "else")
		}
		return cases
	}

	/** 文としての `when` の `case` か `else` と、そのブロックを読む。 */
	private fun parseBlockCase(line: SourceLine): Case<List<Statement>> {
		val errorCount = errors.size
		val values = parseBlockStart(line, isCase = true) { parseCaseStart(line, ":") }
		// 対応していない `case` の中身は、書かれたとおりには調べられない。
		if (values == null && errors.last().kind == ErrorKind.UNSUPPORTED_SYNTAX) skipBlock(line)
		return Case(line.caseValues(values), parseContent(line, errorCount))
	}

	/** 値としての `when` の `case` か `else` の行を読む。 */
	private fun parseValueCase(line: SourceLine): Case<Expression?> {
		val lexer = Lexer(reader, line, line.indent.length + line.head.length)
		val parser = createParser(line, lexer.tokenize())
		return try {
			parser.checkCaseSeparator("->")
			lexer.error?.let { throw it }
			Case(line.caseValues(parser.parseCaseStart(line, "->")), parser.parseLast())
		} catch (e: SyntaxException) {
			report(e)
			skipBlock(line)
			Case(line.caseValues(null), null)
		}
	}

	/** `case` か `else` の行から読んだ [values] を、[Case.values] の形にする。 */
	private fun SourceLine.caseValues(values: List<Expression>?): List<Expression>? =
		if (head == "else") null else values.orEmpty()

	/** 値としての `when` も読める、[line] の [StatementParser] を作る。 */
	private fun createParser(line: SourceLine, tokens: List<Token>) =
		StatementParser(tokens) { number, parseSubject -> parseWhenValue(line, number, parseSubject) }

	private fun parseCode(line: SourceLine): Statement? {
		val lexer = Lexer(reader, line, line.indent.length + line.head.length)
		val parser = createParser(line, lexer.tokenize())
		return try {
			if (line.head !in SUPPORTED_HEADS) {
				throw SyntaxException(line.number, ErrorKind.UNSUPPORTED_LINE, line.head)
			}
			lexer.error?.let { throw it }
			parser.parseStatement(line)
		} catch (e: SyntaxException) {
			report(e)
			skipBlock(line)
			DeclarationKind.of(line.head)?.let { Statement.InvalidDeclare(line.number, parser.declaredNames()) }
		}
	}

	/** [line] の [start] 文字目から始まるコマンドを読む。 */
	private fun parseCommand(line: SourceLine, start: Int): Statement? {
		val lexer = Lexer(reader, line, start)
		val parts = lexer.readCommand()
		return try {
			lexer.error?.let { throw it }
			Statement.Command(line.number, parseText(line.number, parts))
		} catch (e: SyntaxException) {
			report(e)
			null
		}
	}

	/** [line] から始まる文を、そのブロックも含めて読み飛ばす。中の間違いは報告しない。 */
	private fun skipStatement(line: SourceLine) {
		skipContinued(line)
		skipBlock(line)
	}

	/** [owner] のブロックの行と、閉じ括弧で始まる行を読み飛ばす。中の間違いは報告しない。 */
	private fun skipBlock(owner: SourceLine) {
		while (true) {
			val line = reader.peek() ?: return
			// 閉じ括弧で始まるコマンドは無いので、閉じられていない括弧がある文の続きとみなす。
			if (!isInBlock(line, owner) && line.head !in CLOSING_BRACKETS) return
			reader.next()
			// 続きの行は、インデントが浅くてもブロックの一部になる。
			skipContinued(line)
		}
	}

	/** [line] から始まる文の、続きの行を読み飛ばす。中の間違いは報告しない。 */
	private fun skipContinued(line: SourceLine) {
		if (line.isCode || line.head == "case") Lexer(reader, line, line.indent.length).tokenize() else reader.readContinued(line.text)
	}

	private fun report(exception: SyntaxException) = report(exception.line, exception.kind, *exception.args)

	private fun report(line: Int, kind: ErrorKind, vararg args: String) {
		errors += CompileError(source.path, line, kind, args.toList())
	}

	private companion object {
		val CLOSING_BRACKETS = setOf(")", "]", "}")
		val BRANCH_HEADS = setOf("elif", "else")
		val SUPPORTED_HEADS =
			setOf("$", "pass") + DeclarationKind.entries.map { it.keyword } + JumpKind.entries.map { it.keyword }
	}
}

/** 文字列かコマンド行の内容 [parts] を、1 つの式にする。 */
private fun parseText(line: Int, parts: List<TextPart>): Expression {
	val expressions = parts.map { part ->
		when (part) {
			is TextPart.Literal -> Expression.StringLiteral(line, part.value)
			is TextPart.Name -> {
				checkName(part.name)
				Expression.Variable(part.name.line, part.name.text)
			}
			is TextPart.Embedded -> StatementParser(part.tokens).parseEmbedded()
		}
	}
	return when {
		parts.isEmpty() -> Expression.StringLiteral(line, "")
		parts.all { it is TextPart.Literal } -> expressions.single()
		else -> Expression.Template(line, expressions)
	}
}

private fun checkName(name: Token.Name) {
	if (name.text in INVALID_NAMES) throw SyntaxException(name.line, ErrorKind.INVALID_NAME, name.text)
}

/** 変数と関数の名前に使えない語。 */
private val INVALID_NAMES = setOf(
	"_", "if", "else", "elif", "when", "case", "while", "for", "continue", "break", "return", "try", "catch",
	"finally", "throw", "pass", "package", "import", "const", "val", "var", "fun", "class", "struct", "enum",
	"interface", "constructor", "new", "this", "super", "instance", "is", "in", "true", "false", "null", "bool",
	"char", "byte", "short", "int", "long", "float", "double", "string",
)

/**
 * 1 つの文か式を構文木にする。[tokens] は、文では行頭の語より後の部分。間違いは [SyntaxException] で伝える。
 *
 * [parseWhenValue] は、値としての `when` を、その行番号と、調べる値を行の終わりまで読む処理から読む。`when` を書けない場所では null。
 */
private class StatementParser(
	private val tokens: List<Token>,
	private val parseWhenValue: ((line: Int, parseSubject: () -> Expression) -> Expression)? = null,
) {
	private var index = 0
	private val current: Token
		get() = tokens[index]

	fun parseStatement(line: SourceLine): Statement {
		val declaration = DeclarationKind.of(line.head)
		val jump = JumpKind.of(line.head)
		val statement = when {
			declaration != null -> parseDeclare(line.number, declaration)
			jump != null -> {
				skipLabel(line)
				Statement.Jump(line.number, jump, label)
			}
			line.head == "pass" -> Statement.Pass(line.number)
			else -> Statement.Evaluate(line.number, parseExpression())
		}
		expectEnd()
		return statement
	}

	/** 行頭の語に付けた `@` の後の名前。`@` の前後に間違いがあっても読み取る。無ければ null。 */
	val label: String?
		get() = tokens.getOrNull(1)?.takeIf { it is Token.Name && tokens.first().text == "@" }?.text

	/** [line] の行頭の語に付けたラベルがあれば、正しいことを確かめて読み飛ばす。 */
	fun skipLabel(line: SourceLine) {
		if (current.text != "@") return
		index++
		val name = current
		if (name !is Token.Name) fail(emptySet())
		if (!line.text.startsWith("@${name.text}", line.head.length)) {
			throw SyntaxException(line.number, ErrorKind.SPACED_LABEL)
		}
		checkName(name)
		index++
	}

	fun expectEnd() {
		if (current !is Token.End) fail()
	}

	/** 文の最後の式を読む。 */
	fun parseLast(): Expression = parseExpression().also { expectEnd() }

	/**
	 * ブロックを始める `:` か、`case` の値を始める `->` のうち、最初のもの。
	 *
	 * 括弧の中のもの、三項演算子のもの、`:{` で値を始めるものは除く。無ければ null。
	 */
	private val separator: IndexedValue<Token>? by lazy {
		var depth = 0
		var ternaryCount = 0
		// ラベルの `@名前` は、値として数えない。
		val start = if (label == null) 0 else 2
		tokens.withIndex().find { (index, token) ->
			when (token.text) {
				"(", "[", "{" -> depth++
				")", "]", "}" -> depth = maxOf(depth - 1, 0)
				"?" -> if (depth == 0) ternaryCount++
			}
			val isAfterValue = index > start && tokens[index - 1].let { it !is Token.Symbol || it.text in VALUE_ENDS }
			val startsValue = !isAfterValue && tokens.getOrNull(index + 1)?.text == "{"
			depth == 0 && (token.text == "->" || token.text == ":" && !startsValue && ternaryCount-- == 0)
		}
	}

	/** ブロックを始める `:` と同じ行に、中身が無いことを確かめる。 */
	fun checkBlockContent() {
		val (index, colon) = separator ?: return
		if (colon.text == ":") checkBlockContent(index)
	}

	/** [colonIndex] 番目の `:` と同じ行に、中身が無いことを確かめる。 */
	private fun checkBlockContent(colonIndex: Int) {
		val line = tokens[colonIndex].line
		val next = tokens[colonIndex + 1]
		if (next !is Token.End && next.line == line) throw SyntaxException(line, ErrorKind.BLOCK_ON_SAME_LINE)
	}

	/** `case` か `else` の値と中身を分ける記号が、[expected] ではないほうの記号でないことを確かめる。 */
	fun checkCaseSeparator(expected: String) {
		val token = separator?.value ?: return
		if (token.text != expected) {
			throw SyntaxException(token.line, ErrorKind.WRONG_CASE_SEPARATOR, token.text, expected)
		}
	}

	/** `case` か `else` の行を、[separator] まで読み、比べる値を返す。`else` では空。 */
	fun parseCaseStart(line: SourceLine, separator: String): List<Expression> {
		val values = mutableListOf<Expression>()
		if (line.head == "case") {
			do {
				val token = current
				if (token.text == "in" || token.text == "is") {
					throw SyntaxException(token.line, ErrorKind.UNSUPPORTED_SYNTAX, "case ${token.text}")
				}
				values += parseExpression()
			} while (accept(","))
		}
		if (separator == ":" && current is Token.End) throw missingBlockColon()
		expect(separator)
		return values
	}

	/** `if` か `elif` か `else` か `when` か `while` の行を、行末の `:` まで読み、条件か調べる値を返す。`else` では null。 */
	fun parseBranchStart(line: SourceLine): Expression? {
		var condition: Expression? = null
		if (line.head != "else") {
			// `(a) b` をキャストとして読む前に、`:` が無いことを伝える。`?` があれば、三項演算子の間違いかもしれない。
			if (separator == null && tokens.none { it.text == "?" }) throw missingBlockColon()
			condition = parseExpression()
		}
		if (current is Token.End) throw missingBlockColon()
		expect(":")
		return condition
	}

	private fun missingBlockColon() = SyntaxException(tokens.last().line, ErrorKind.MISSING_BLOCK_COLON)

	/** `${` の次から `}` までを読む。 */
	fun parseEmbedded(): Expression = parseExpression().also { expect("}") }

	/** 宣言の途中に間違いがあっても読み取れる、変数の名前。 */
	fun declaredNames(): List<String> = tokens
		.takeWhile { it is Token.Name || it.text == "," || it.text == "(" }
		.filter { it is Token.Name && it.text !in INVALID_NAMES }
		.map { it.text }

	private fun parseDeclare(line: Int, kind: DeclarationKind): Statement {
		val isConst = kind == DeclarationKind.CONST
		val name = current
		if (name !is Token.Name) {
			// クラスの分解。定数にはできない。
			if (name.text == "(" && !isConst) unsupported(name)
			fail(emptySet())
		}
		index++
		// 複数の値の受け取り。関数の結果なので、定数にはできない。
		if (current.text == ",") {
			if (isConst) fail(emptySet())
			unsupported(current)
		}
		checkName(name)

		val type = if (accept(":")) parseType() else null
		if (current is Token.End) {
			if (isConst) throw SyntaxException(name.line, ErrorKind.MISSING_CONSTANT_VALUE, name.text)
			if (type == null) throw SyntaxException(name.line, ErrorKind.MISSING_TYPE_AND_VALUE, name.text)
			return Statement.Declare(line, name.text, kind, type, value = null)
		}
		if (!accept("=")) fail(if (type == null) emptySet() else UNSUPPORTED_TYPE_SUFFIXES)
		return Statement.Declare(line, name.text, kind, type, parseExpression())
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

	/** 優先順位が [weakestRank] かそれより強い演算子だけを、1 つの式として読む。 */
	private fun parseExpression(weakestRank: Int = ASSIGNMENT_RANK): Expression {
		var left = parseOperand()
		var previous: BinaryOperator? = null
		while (true) {
			val token = current
			if (token.text in ASSIGNMENTS && weakestRank >= ASSIGNMENT_RANK) {
				val target = checkTarget(left, token)
				index++
				return Expression.Assign(token.line, target, ASSIGNMENTS[token.text], parseExpression())
			}
			if (token.text == "?" && weakestRank >= CONDITIONAL_RANK) {
				checkSpaces(token)
				index++
				left = parseChoices(token, left, ":")
				continue
			}
			val operator = BinaryOperator.entries.find { it.symbol == token.text }
			if (operator == null || operator.rank > weakestRank) return left
			if (operator.isComparison && operator.rank == previous?.rank) {
				throw SyntaxException(token.line, ErrorKind.CHAINED_COMPARISON, token.text)
			}
			previous = operator
			index++
			val right = parseExpression(if (operator.isRightAssociative) operator.rank else operator.rank - 1)
			left = Expression.Binary(token.line, operator, left, right)
		}
	}

	/** [opener] の `if` か `?` で選ぶ 2 つの値を、間の [separator] も含めて読む。 */
	private fun parseChoices(opener: Token, condition: Expression, separator: String): Expression {
		val whenTrue = parseExpression()
		val token = current
		if (token.text == separator) index++ else if (!isAtValueEnd()) fail()
		if (isAtValueEnd()) throw SyntaxException(opener.line, ErrorKind.MISSING_ELSE_VALUE, opener.text, separator)
		if (separator == ":") checkSpaces(token)
		return Expression.Conditional(opener.line, condition, whenTrue, parseExpression(CONDITIONAL_RANK))
	}

	/** 式を囲む括弧、引数、ブロックを始める行などが、[current] で終わるか。 */
	private fun isAtValueEnd(): Boolean =
		current is Token.End || current.text in VALUE_ENDS || current.text == "->" ||
			current.text == ":" && tokens[index + 1] is Token.End

	/** 三項演算子の [symbol] の前後に、空白があることを確かめる。 */
	private fun checkSpaces(symbol: Token) {
		if (symbol is Token.Symbol && !symbol.isSpaced) {
			throw SyntaxException(symbol.line, ErrorKind.MISSING_TERNARY_SPACE, symbol.text)
		}
	}

	/** [operator] で値を変える対象の [expression] が変数なら、その変数を返す。 */
	private fun checkTarget(expression: Expression, operator: Token): Expression.Variable =
		expression as? Expression.Variable
			?: throw SyntaxException(operator.line, ErrorKind.INVALID_ASSIGNMENT_TARGET, operator.text)

	/** 前置と後置の演算子とキャストも含めて、二項演算子の片側を読む。 */
	private fun parseOperand(): Expression {
		val prefix = current
		val prefixOperator = INCREMENTS[prefix.text]
		if (prefixOperator != null) {
			index++
			val target = checkTarget(parseOperand(), prefix)
			return Expression.Increment(prefix.line, target, prefixOperator, isPostfix = false)
		}

		var operand = parsePrefixed()
		while (true) {
			val postfix = current
			val operator = INCREMENTS[postfix.text] ?: return operand
			operand = Expression.Increment(postfix.line, checkTarget(operand, postfix), operator, isPostfix = true)
			index++
		}
	}

	/** [INCREMENTS] を除く前置の演算子とキャストも含めて、1 つの値を読む。 */
	private fun parsePrefixed(): Expression {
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
				parseText(token.line, token.parts)
			}
			token is Token.CharLiteral -> {
				index++
				Expression.CharLiteral(token.line, token.value)
			}
			token is Token.Name -> parseName(token)
			accept("(") -> parseParenthesized(token.line)
			// `:{` ではない `:` は、値を始めるものではなく、ブロックの始まりか三項演算子の一部。
			token.text == ":" && tokens[index + 1].text != "{" -> fail(emptySet())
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
			is Token.Name -> text !in INVALID_NAMES || text in UNSUPPORTED_KEYWORDS || text in VALUE_KEYWORDS
			is Token.Symbol -> text in CAST_VALUE_START
			is Token.End -> false
			else -> true
		}

	private fun parseName(name: Token.Name): Expression {
		index++
		if (current.text == "=") checkName(name)
		if (name.text == "true" || name.text == "false") {
			return Expression.BoolLiteral(name.line, name.text == "true")
		}
		if (name.text == "if") {
			expect("(")
			val condition = parseExpression()
			expect(")")
			return parseChoices(name, condition, "else")
		}
		if (name.text == "when") return parseWhen(name)
		if (name.text in UNSUPPORTED_KEYWORDS) unsupported(name)
		checkName(name)
		return if (accept("(")) {
			Expression.Call(name.line, name.text, parseArguments())
		} else {
			Expression.Variable(name.line, name.text)
		}
	}

	/** 値としての `when` の、[name] の次から、`case` の最後までを読む。 */
	private fun parseWhen(name: Token.Name): Expression {
		val previous = tokens.subList(0, index - 1)
		val isInBrackets = previous.count { it.text in setOf("(", "[", "{") } > previous.count { it.text in setOf(")", "]", "}") }
		// 前にある `when` は、この `when` を調べる値に含む。
		if (parseWhenValue == null || isInBrackets || previous.any { it is Token.Name && it.text == "when" }) {
			throw SyntaxException(name.line, ErrorKind.WHEN_NOT_AT_LINE_END)
		}
		return parseWhenValue(name.line) {
			try {
				parseSubject()
			} finally {
				index = tokens.lastIndex
			}
		}
	}

	/** 値としての `when` の調べる値を、行末の `:` まで読む。 */
	private fun parseSubject(): Expression {
		val subject = parseExpression()
		if (current is Token.End) throw missingBlockColon()
		if (current.text == ":") checkBlockContent(index)
		expect(":")
		expectEnd()
		return subject
	}

	/** `(` の次から `)` までを読む。 */
	private fun parseArguments(): List<Expression> {
		if (accept(")")) return emptyList()

		val arguments = mutableListOf(parseArgument())
		while (accept(",")) arguments += parseArgument()
		expect(")")
		return arguments
	}

	private fun parseArgument(): Expression {
		// 名前付き引数。代入の式は、括弧で囲めば渡せる。
		if (current is Token.Name && tokens[index + 1].text == "=") unsupported(tokens[index + 1])
		return parseExpression()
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
		// `!in` と `!is`。
		if (token.text == "!" && tokens[index + 1].text in unsupported) unsupported(token)
		throw SyntaxException(token.line, ErrorKind.UNEXPECTED_TOKEN, token.text)
	}

	private fun unsupported(token: Token): Nothing =
		throw SyntaxException(token.line, ErrorKind.UNSUPPORTED_SYNTAX, token.text)

	private companion object {
		const val CAST_RANK = 4
		const val CONDITIONAL_RANK = 14
		const val ASSIGNMENT_RANK = 15

		val VALUE_ENDS = setOf(")", "]", "}", ",")

		/** 代入の記号と、複合代入で計算に使う演算子。 */
		val ASSIGNMENTS: Map<String, BinaryOperator?> =
			mapOf("=" to null) + BinaryOperator.entries.filter { it.rank <= BinaryOperator.OR.rank }.associateBy { "${it.symbol}=" }

		val INCREMENTS = mapOf("++" to BinaryOperator.ADD, "--" to BinaryOperator.SUBTRACT)

		/** 式の後に続くもののうち、まだ対応していないものの最初の記号または語。 */
		val UNSUPPORTED_OPERATORS = setOf("===", "!==", "?.", "?:", "??", ".", "[", "{", "in", "is")

		/** 式を始めるもののうち、まだ対応していないものの最初の記号。 */
		val UNSUPPORTED_PREFIXES = setOf("#", "[", "{", ":")

		/** 型の名前の後に続くもののうち、まだ対応していないものの最初の記号。 */
		val UNSUPPORTED_TYPE_SUFFIXES = setOf("?", "[")

		/** クラスへキャストする値を始める記号。ほかの記号は、括弧で囲んだ変数の後にも続くことがある。 */
		val CAST_VALUE_START = setOf("(", "~", "!", "#")

		/** まだ対応していない式を始める語。 */
		val UNSUPPORTED_KEYWORDS = setOf("new", "this", "super", "instance", "null")

		/** 式を始める語のうち、対応しているもの。 */
		val VALUE_KEYWORDS = setOf("if", "when", "true", "false")
	}
}

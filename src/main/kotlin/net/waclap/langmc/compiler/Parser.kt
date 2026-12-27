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

	/** 今の行を囲むブロックと、`when` の `case` と式の段数。 */
	private var depth = 0

	/** 最後に読んだ `if` か `elif` に、ブロックの中身が無かったか。 */
	private var isBranchEmpty = false

	/** 読み終えた関数。ブロックの中で定義されたものも含む。 */
	private val functions = mutableListOf<FunctionDeclaration>()

	private var packageDeclaration: PackageDeclaration? = null

	/** `args` の引数。 */
	private var parameters = emptyList<Parameter>()

	/** これまでに読んだ `package` と `args`。 */
	private val readHeaders = mutableSetOf<String>()

	/** `package` と `args` のうち、次の行に書けるもの。 */
	private var allowedHeaders = setOf("package", "args")

	fun parse(): Script {
		val statements = parseBlock(owner = null)
		return Script(packageDeclaration, parameters, statements, functions)
	}

	/** [owner] のブロックの中身を読む。[owner] が null なら、ファイルの最後まで読む。 */
	private fun parseBlock(owner: SourceLine?): List<Statement> {
		val statements = mutableListOf<Statement>()
		// 中身を字下げしていない `if` があり、後に `elif` か `else` が続くかもしれなければ true。
		var isIfOpen = false
		readBlock(owner) { line, isAligned ->
			val errorCount = errors.size
			val isAllowed = line.head in allowedHeaders
			// `import` には対応していないが、`args` より前に書くもの。
			allowedHeaders = if (line.head == "package" || line.head == "import") allowedHeaders - "package" else emptySet()
			// インデントがずれた行では、対応する `if` や `when` が無い原因もずれにあるとみなす。
			val isBranch = line.head in BRANCH_HEADS && isAligned
			val isOrphan = isBranch && !isIfOpen
			if (isOrphan) report(line.number, ErrorKind.ELSE_WITHOUT_IF, line.head)
			val statement = when {
				isBranch -> parseIf(line, isOrphan).also { isIfOpen = isBranchEmpty }
				line.head == "if" -> parseIf(line).also { isIfOpen = isIfOpen || isBranchEmpty }
				line.head == "fun" -> {
					functions += parseFunction(line, isTopLevel = owner == null)
					null
				}
				line.head == "package" -> {
					parsePackage(line, isAllowed)
					null
				}
				line.head == "args" -> parseArgs(line, isAllowed)
				line.head == "case" && !isAligned -> {
					skipStatement(line)
					null
				}
				else -> parseLine(line)
			}
			// 関数の中の間違いは、外側の代入や `break` に影響しない。
			if (errors.size > errorCount && line.head != "fun" || !isAligned) statements += Statement.Invalid(line.number)
			if (statement != null) statements += statement
		}
		return statements
	}

	/** [owner] のブロックにある文の最初の行を、1 つずつ [parse] に渡す。`isAligned` は、インデントの幅が揃っていれば true。 */
	private inline fun readBlock(owner: SourceLine?, parse: (line: SourceLine, isAligned: Boolean) -> Unit) {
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
		line.head in BRANCH_HEADS -> parseIf(line)
		line.head == "when" -> parseWhen(line)
		line.head == "while" -> parseWhile(line)
		line.isCode && line.head in SOURCE_KEYWORDS -> parseSourceBlock(line)
		line.isCode -> parseCode(line)
		else -> parseCommand(line, line.indent.length)
	}

	/** `package` か `args` の [line] が、2 回目か、[isAllowed] ではない位置にあれば報告する。 */
	private fun checkHeaderPosition(line: SourceLine, isAllowed: Boolean) {
		if (!readHeaders.add(line.head)) {
			report(line.number, ErrorKind.DUPLICATE_HEADER, line.head)
		} else if (!isAllowed) {
			report(line.number, ErrorKind.MISPLACED_HEADER, line.head)
		}
	}

	private fun parsePackage(line: SourceLine, isAllowed: Boolean) {
		checkHeaderPosition(line, isAllowed)
		val lexer = createLexer(line)
		val parser = StatementParser(lexer.tokenize(), depth)
		val name = parseHeader(line, lexer, parser) { parsePackageName() }
		if (packageDeclaration == null) packageDeclaration = PackageDeclaration(line.number, name)
	}

	/** `args` の行を読む。間違いがあれば、引数の名前を使う後の行でエラーを追加しないための宣言を返す。 */
	private fun parseArgs(line: SourceLine, isAllowed: Boolean): Statement? {
		val errorCount = errors.size
		checkHeaderPosition(line, isAllowed)
		val lexer = createLexer(line)
		val parser = StatementParser(lexer.tokenize(), depth)
		val declared = parseHeader(line, lexer, parser) { parseArgs() }
		parser.typeErrors.forEach(::report)
		if (declared == null || errors.size > errorCount) {
			return Statement.InvalidDeclare(line.number, parser.readableHeader(line.number).parameters.map { it.name })
		}
		parameters = declared
		return null
	}

	/** ブロックの無い [line] を、[parse] で行の終わりまで読む。間違いがあれば、報告して null を返す。 */
	private fun <T> parseHeader(line: SourceLine, lexer: Lexer, parser: StatementParser, parse: StatementParser.() -> T): T? = try {
		checkErrors(lexer)
		parser.parse().also { parser.expectEnd() }
	} catch (e: SyntaxException) {
		report(e)
		skipBlock(line)
		null
	}

	/** `fun` と、そのブロックを読む。[line] に間違いがあっても、ブロックは読む。 */
	private fun parseFunction(line: SourceLine, isTopLevel: Boolean): FunctionDeclaration {
		val errorCount = errors.size
		val lexer = createLexer(line)
		val parser = StatementParser(lexer.tokenize(), depth)
		val header = parseBlockStart(line, lexer, parser, { checkFunctionStart() }) { parseFunctionStart() }
		// 対応していない書き方の関数の中身は、書かれたとおりには調べられない。
		if (header == null && errors.last().kind == ErrorKind.UNSUPPORTED_SYNTAX) skipBlock(line)
		val body = parseContent(line, errorCount)
		val hasSyntaxError = errors.size > errorCount
		if (header != null && !isTopLevel) report(line.number, ErrorKind.NESTED_FUNCTION, header.name.orEmpty())
		return FunctionDeclaration(line.number, header ?: parser.readableHeader(line.number), body, hasSyntaxError)
	}

	/** [first] の行から、それに続く `elif` と `else` のブロックまでを読む。[isOrphan] は、[first] に対応する `if` が無ければ true。 */
	private fun parseIf(first: SourceLine, isOrphan: Boolean = false): Statement {
		val branches = mutableListOf(parseBranch(first, isOrphan))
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

	/**
	 * [line] の `if` か `elif` か `else` と、そのブロックを読む。[line] に間違いがあっても、ブロックは読む。
	 *
	 * [isOrphan] なら、対応する `if` が無いことを報告済みなので、[line] のほかの間違いは報告しない。
	 */
	private fun parseBranch(line: SourceLine, isOrphan: Boolean = false): Branch {
		val errorCount = errors.size
		val condition = parseBlockStart(line) { parseBranchStart(line) }
		if (isOrphan) errors.subList(errorCount, errors.size).clear()
		val isEmpty = !hasContent(line)
		val body = parseContent(line, if (isOrphan) NO_EMPTY_CHECK else errorCount)
		// 中身の `if` を読んだ後の値を、この行のものに戻す。
		isBranchEmpty = isEmpty && line.head != "else"
		return Branch(condition, body)
	}

	/** `while` と、そのブロックを読む。[line] に間違いがあっても、ブロックは読む。 */
	private fun parseWhile(line: SourceLine): Statement {
		val errorCount = errors.size
		val lexer = createLexer(line)
		val parser = StatementParser(lexer.tokenize(), depth)
		val condition = parseBlockStart(line, lexer, parser) {
			skipLabel(line)
			parseBranchStart(line)
		}
		return Statement.While(line.number, parser.labels, condition, parseContent(line, errorCount))
	}

	/** execute 的構文と、そのブロックを読む。[line] に間違いがあっても、ブロックは読む。 */
	private fun parseSourceBlock(line: SourceLine): Statement {
		val errorCount = errors.size
		val modifiers = parseBlockStart(line) { parseSourceModifiers(line) }.orEmpty()
		return Statement.SourceBlock(line.number, modifiers, parseContent(line, errorCount))
	}

	/** ブロックを始める [line] を、[parse] で読む。[check] は、同じ行の中身より先に調べる処理。間違いがあれば、報告して null を返す。 */
	private fun <T> parseBlockStart(
		line: SourceLine,
		lexer: Lexer = createLexer(line),
		parser: StatementParser = StatementParser(lexer.tokenize(), depth),
		check: StatementParser.() -> Unit = {},
		parse: StatementParser.() -> T,
	): T? {
		return try {
			// 同じ行の中身は式とは限らないので、字句の間違いより先に調べる。
			parser.check()
			parser.checkBlockContent()
			checkErrors(lexer)
			parser.parse().also { parser.expectEnd() }
		} catch (e: SyntaxException) {
			report(e)
			null
		}
	}

	/** [line] のブロックの中身を読む。[line] を読む前の間違いの数 [errorCount] から増えていなければ、中身が無いことも報告する。 */
	private fun parseContent(line: SourceLine, errorCount: Int): List<Statement> {
		if (!hasContent(line) && errors.size == errorCount) report(line.number, ErrorKind.EMPTY_BLOCK)
		return nest(line, line.number) { parseBlock(line) }
	}

	/** 次の行が、[owner] のブロックの中にあるか。 */
	private fun hasContent(owner: SourceLine): Boolean = reader.peek()?.let { isInBlock(it, owner) } == true

	/**
	 * [owner] のブロックを、1 段深いところとして [parse] で読む。
	 *
	 * 上限を超えるなら、[line] の行のエラーにして読み飛ばし、空のリストを返す。
	 * スレッドのスタックの使用量を抑えるため、再帰の途中にある、関数を受け取る関数はインライン展開する。
	 */
	private inline fun <T> nest(owner: SourceLine, line: Int, parse: () -> List<T>): List<T> {
		if (depth == MAX_NESTING) {
			report(line, ErrorKind.NESTING_TOO_DEEP, "$MAX_NESTING")
			skipBlock(owner)
			return emptyList()
		}
		depth++
		return parse().also { depth-- }
	}

	/** 文としての `when` を読む。[line] に間違いがあっても、`case` は読む。 */
	private fun parseWhen(line: SourceLine): Statement {
		val errorCount = errors.size
		val subject = parseBlockStart(line) { parseBranchStart(line) }
		return Statement.When(line.number, subject, readCases(line, line.number, errorCount, isValue = false, ::parseBlockCase))
	}

	/**
	 * 値としての `when` を、[parseSubject] で行の終わりまで読み、続けて [owner] のブロックにある `case` を読む。
	 *
	 * [whenDepth] は、`when` の式の段数。
	 */
	private fun parseWhenValue(owner: SourceLine, line: Int, whenDepth: Int, parseSubject: () -> Expression): Expression {
		val errorCount = errors.size
		val subject = try {
			parseSubject()
		} catch (e: SyntaxException) {
			report(e)
			null
		}
		val ownerDepth = depth
		depth = whenDepth
		val cases = readCases(owner, line, errorCount, isValue = true, ::parseValueCase)
		depth = ownerDepth
		return Expression.When(line, subject, cases)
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
	): List<Case<T>> = nest(owner, whenLine) {
		val cases = mutableListOf<Case<T>>()
		var hasElse = false
		var hasInvalidLine = false
		readBlock(owner) { line, _ ->
			if (line.head in CASE_HEADS) {
				if (hasElse) report(line.number, ErrorKind.CASE_AFTER_ELSE, line.head)
				hasElse = hasElse || line.head == "else"
				cases += parse(line)
			} else {
				hasInvalidLine = true
				report(line.number, ErrorKind.INVALID_WHEN_LINE)
				when (line.head) {
					// `if` に続く `else` を、`when` のものとして読まないようにする。
					"if" -> parseIf(line)
					// ほかの場所からの呼び出しに、エラーを追加しない。
					"fun" -> functions += parseFunction(line, isTopLevel = true)
					else -> skipStatement(line)
				}
			}
		}
		if (hasInvalidLine) return@nest cases

		if (cases.isEmpty()) {
			if (errors.size == errorCount) report(whenLine, ErrorKind.MISSING_CASE)
			// `case` を字下げしていないときも、中身は `case` として調べる。
			while (true) {
				val line = reader.peek()?.takeIf { it.indent == owner.indent && it.head in CASE_HEADS } ?: break
				reader.next()
				cases += parse(line)
			}
		} else if (isValue && !hasElse) {
			report(whenLine, ErrorKind.MISSING_ELSE_VALUE, "when", "else")
		}
		cases
	}

	/** 文としての `when` の `case` か `else` と、そのブロックを読む。 */
	private fun parseBlockCase(line: SourceLine): Case<List<Statement>> {
		val errorCount = errors.size
		val values = parseBlockStart(line, check = { checkCaseSeparator(":") }) { parseCaseStart(line, ":") }
		// 対応していない `case` の中身は、書かれたとおりには調べられない。
		if (values == null && errors.last().kind == ErrorKind.UNSUPPORTED_SYNTAX) skipBlock(line)
		return Case(line.caseValues(values), parseContent(line, errorCount))
	}

	/** 値としての `when` の `case` か `else` の行を読む。 */
	private fun parseValueCase(line: SourceLine): Case<Expression?> {
		val lexer = createLexer(line)
		val parser = createParser(line, lexer.tokenize())
		return try {
			parser.checkCaseSeparator("->")
			checkErrors(lexer)
			Case(line.caseValues(parser.parseCaseStart(line, "->")), parser.parseContent())
		} catch (e: SyntaxException) {
			report(e)
			skipBlock(line)
			Case(line.caseValues(null), null)
		}
	}

	/** `case` か `else` の行から読んだ [values] を、[Case.values] の形にする。 */
	private fun SourceLine.caseValues(values: List<Expression>?): List<Expression>? =
		if (head == "else") null else values.orEmpty()

	/** [line] の、行頭の語より後を読む [Lexer] を作る。 */
	private fun createLexer(line: SourceLine) = Lexer(reader, line, line.indent.length + line.head.length, depth)

	/** 値としての `when` も読める、[line] の [StatementParser] を作る。 */
	private fun createParser(line: SourceLine, tokens: List<Token>) =
		StatementParser(tokens, depth) { number, depth, parseSubject -> parseWhenValue(line, number, depth, parseSubject) }

	private fun parseCode(line: SourceLine): Statement? {
		val lexer = createLexer(line)
		val parser = createParser(line, lexer.tokenize())
		return try {
			if (line.head !in SUPPORTED_HEADS) {
				throw SyntaxException(line.number, ErrorKind.UNSUPPORTED_LINE, line.head)
			}
			checkErrors(lexer)
			parser.parseStatement(line)
		} catch (e: SyntaxException) {
			report(e)
			skipBlock(line)
			// 値としての `if` の続きを、次の行に書いたとみなす。
			val next = reader.peek()
			if (e.kind == ErrorKind.MISSING_ELSE_VALUE && next?.head == "else" && next.indent == line.indent) {
				reader.next()
				skipStatement(next)
			}
			DeclarationKind.of(line.head)?.let { Statement.InvalidDeclare(line.number, parser.declaredNames()) }
		}
	}

	/** [line] の [start] 文字目から始まるコマンドを読む。 */
	private fun parseCommand(line: SourceLine, start: Int): Statement? {
		val lexer = Lexer(reader, line, start, depth)
		val parts = lexer.readCommand()
		return try {
			checkErrors(lexer)
			Statement.Command(line.number, StatementParser(emptyList(), depth).parseText(line.number, parts))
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
		if (line.isCode || line.head == "case") Lexer(reader, line, line.indent.length, depth).tokenize() else reader.readContinued(line.text)
	}

	/** [lexer] で見つかった間違いがあれば、最後の 1 件だけを残して報告し、残りを投げる。 */
	private fun checkErrors(lexer: Lexer) {
		val last = lexer.errors.lastOrNull() ?: return
		for (error in lexer.errors.dropLast(1)) report(error)
		throw last
	}

	private fun report(exception: SyntaxException) {
		report(exception.line, exception.kind, *exception.args)
		if (exception.kind == ErrorKind.UNCLOSED_BRACKET || exception.kind == ErrorKind.UNCLOSED_EMBEDDING) reader.skipToClosing()
	}

	private fun report(line: Int, kind: ErrorKind, vararg args: String) {
		errors += CompileError(source.path, line, kind, args.toList())
	}

	private companion object {
		val CLOSING_BRACKETS = setOf(")", "]", "}")
		val BRANCH_HEADS = setOf("elif", "else")
		val CASE_HEADS = setOf("case", "else")

		/** [parseContent] で、中身が無いことを報告しないときに渡す間違いの数。 */
		const val NO_EMPTY_CHECK = -1
		val SUPPORTED_HEADS =
			setOf("$", "pass", "return") + DeclarationKind.entries.map { it.keyword } + JumpKind.entries.map { it.keyword }
	}
}

private fun checkDepth(depth: Int, line: Int) {
	if (depth > MAX_NESTING) throw SyntaxException(line, ErrorKind.NESTING_TOO_DEEP, "$MAX_NESTING")
}

private fun checkName(name: Token.Name) {
	if (name.text in INVALID_NAMES) throw SyntaxException(name.line, ErrorKind.INVALID_NAME, name.text)
}

/**
 * 1 つの文か式を構文木にする。[tokens] は、文では行頭の語より後の部分。間違いは [SyntaxException] で伝える。
 *
 * [depth] は、この文か式を囲むブロックと式の段数。
 *
 * [parseWhenValue] は、値としての `when` を、その行番号と段数、調べる値を行の終わりまで読む処理から読む。`when` を書けない場所では null。
 */
private class StatementParser(
	private val tokens: List<Token>,
	private var depth: Int,
	private val parseWhenValue: ((line: Int, depth: Int, parseSubject: () -> Expression) -> Expression)? = null,
) {
	private var index = 0

	/** 今の [parseExpression] で読んだ部分の、一番深いところの段数。 */
	private var deepest = depth

	/** `case` の値を読んでいるか。 */
	private var isInCaseValue = false

	/** 今の括弧の中か文で、式の後に「,」と別の式を書けるか。 */
	private var isInList = false
	private val current: Token
		get() = tokens[index]

	/** 使えない型を書いた、`args` の引数の間違い。 */
	val typeErrors = mutableListOf<SyntaxException>()

	fun parseStatement(line: SourceLine): Statement {
		val declaration = DeclarationKind.of(line.head)
		val jump = JumpKind.of(line.head)
		val statement = when {
			declaration != null -> parseDeclare(line.number, declaration)
			jump != null -> {
				skipLabel(line)
				Statement.Jump(line.number, jump, labels.firstOrNull())
			}
			line.head == "pass" -> Statement.Pass(line.number)
			line.head == "return" -> {
				val values = mutableListOf<Expression>()
				isInList = true
				if (current !is Token.End) {
					do values += parseExpression() while (accept(","))
				}
				Statement.Return(line.number, values)
			}
			else -> {
				// 宣言済みの変数での、複数の値の受け取り。
				val targets = tokens.takeWhile { it is Token.Name || it.text == "," }
				if (tokens[targets.size].text == "=") targets.find { it.text == "," }?.let { unsupported(it) }
				Statement.Evaluate(line.number, parseExpression())
			}
		}
		expectEnd()
		return statement
	}

	/** `package` の後の、`.` で区切った名前。フォルダ名と比べるので、名前に使えない語も読む。 */
	fun parsePackageName(): String {
		val names = mutableListOf<String>()
		do {
			val name = current
			if (name !is Token.Name) fail(emptySet())
			names += name.text
			index++
		} while (accept("."))
		return names.joinToString(".")
	}

	/** `args` の行を、`:` から読む。 */
	fun parseArgs(): List<Parameter> {
		expect(":")
		expect("(")
		return parseParameters { parseArgsType() }
	}

	/** `args` の引数の型を読む。使えない型は [typeErrors] に加え、残りの引数を続けて読めるようにする。 */
	private fun parseArgsType(): Type {
		val start = index
		val name = current
		val type = Type.named(name.text)
		if (type == null && (name !is Token.Name || name.text in INVALID_NAMES)) return parseType()

		index++
		typeArgumentsEnd(index)?.let { index = it }
		while (current.text in UNSUPPORTED_TYPE_SUFFIXES) {
			if (accept("[")) expect("]") else index++
		}
		if (type in ARGS_TYPES && index == start + 1) return type ?: Type.UNKNOWN
		val text = tokens.subList(start, index).joinToString("") { it.text }
		typeErrors += SyntaxException(name.line, ErrorKind.UNSUPPORTED_ARGS_TYPE, text)
		return Type.UNKNOWN
	}

	/** 行頭の語に付けた `@` の後の名前。`@` の前後に間違いがあっても読み取り、`@a@b` のように続いていれば、すべて返す。 */
	val labels: List<String>
		get() = tokens.chunked(2)
			.takeWhile { it.size == 2 && it.first().text == "@" && it.last() is Token.Name }
			.map { it.last().text }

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
		// 呼び出しの後の `: (引数)` は、次の行からのブロックで渡すラムダ式の始まり。
		if (current.text == ":" && tokens.getOrNull(index - 1)?.text == ")" && tokens[index + 1].text == "(") unsupported(current)
		if (current !is Token.End) fail()
	}

	/** 値としての `when` の、`->` の後の値を、行の終わりまで読む。 */
	fun parseContent(): Expression = parseNested().also { expectEnd() }

	/**
	 * ブロックを始める `:` か、`case` の値を始める `->` のうち、最初のもの。
	 *
	 * 括弧の中のもの、三項演算子のもの、`:{` で値を始めるものは除く。無ければ null。
	 */
	private val separator: IndexedValue<Token>? by lazy { findSeparator("->", ":") }

	private fun findSeparator(vararg symbols: String): IndexedValue<Token>? {
		var depth = 0
		var ternaryCount = 0
		// ラベルの `@名前` は、値として数えない。
		val start = if (labels.isEmpty()) 0 else 2
		return tokens.withIndex().find { (index, token) ->
			when (token.text) {
				"(", "[", "{" -> depth++
				")", "]", "}" -> depth = maxOf(depth - 1, 0)
				"?" -> if (depth == 0) ternaryCount++
			}
			val isAfterValue = index > start && tokens[index - 1].let { it !is Token.Symbol || it.text in VALUE_ENDS }
			val startsValue = !isAfterValue && tokens.getOrNull(index + 1)?.text == "{"
			depth == 0 && token.text in symbols && (token.text != ":" || !startsValue && ternaryCount-- == 0)
		}
	}

	/** ブロックを始める `:` と同じ行に、中身が無いことを確かめる。 */
	fun checkBlockContent() {
		findSeparator(":")?.let { checkBlockContent(it.index) }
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
				val operator = if (token.text == "!") "!${tokens[index + 1].text}" else token.text
				if (operator.removePrefix("!") in setOf("in", "is")) {
					throw SyntaxException(token.line, ErrorKind.UNSUPPORTED_SYNTAX, "case $operator")
				}
				isInCaseValue = true
				isInList = true
				values += parseExpression()
				isInCaseValue = false
				isInList = false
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

	/** 1 行に並んだ execute 的構文を、行末の `:` まで読む。 */
	fun parseSourceModifiers(line: SourceLine): List<SourceModifier> {
		val modifiers = mutableListOf<SourceModifier>()
		var keywordLine = line.number
		var keyword = line.head
		while (true) {
			expect("(")
			val argument = parseInParentheses(isInList = false) { parseNested() }
			expect(")")
			modifiers += SourceModifier(keywordLine, keyword, argument)
			if (accept(":")) return modifiers

			val next = current
			if (next is Token.End) throw missingBlockColon()
			if (next.text !in SOURCE_KEYWORDS || tokens[index + 1].text != "(") fail(emptySet())
			keywordLine = next.line
			keyword = next.text
			index++
		}
	}

	/** `fun` の後が、まだ対応していない書き方の始まりではないことを確かめる。 */
	fun checkFunctionStart() {
		val name = current
		if (name.text in UNSUPPORTED_FUNCTION_STARTS) unsupported(name)
		if (name !is Token.Name) return
		val next = tokens[index + 1]
		// 修飾子は、関数の名前にも使える。
		if (name.text in MODIFIERS && next.text != "(") unsupported(name)
		// 拡張関数。
		if (next.text in UNSUPPORTED_RECEIVER_SUFFIXES) unsupported(next)
	}

	/** `fun` の行を、関数の名前から行末の `:` まで読む。 */
	fun parseFunctionStart(): FunctionHeader {
		val name = current
		if (name !is Token.Name) fail(emptySet())
		index++
		checkName(name)
		expect("(")
		val parameters = parseParameters { parseType() }
		val returnTypes = mutableListOf<Type>()
		if (accept("->")) {
			do returnTypes += parseType() while (accept(","))
		}
		if (current is Token.End) throw missingBlockColon()
		if (!accept(":")) fail(if (returnTypes.isEmpty()) emptySet() else UNSUPPORTED_RETURN_SUFFIXES)
		return FunctionHeader(name.text, parameters, returnTypes)
	}

	/** 引数を、`(` の次から `)` まで読む。型は [parseType] で読む。 */
	private fun parseParameters(parseType: () -> Type): List<Parameter> {
		if (accept(")")) return emptyList()

		val parameters = mutableListOf<Parameter>()
		do parameters += parseParameter(parseType) while (accept(","))
		if (!accept(")")) {
			if (parameters.last().default == null) fail(UNSUPPORTED_TYPE_SUFFIXES) else fail()
		}
		return parameters
	}

	private fun parseParameter(parseType: () -> Type): Parameter {
		val name = current
		// `[` は、前置詞付き引数の始まり。
		if (name !is Token.Name) fail(setOf("["))
		checkName(name)
		index++
		if (!accept(":")) fail(emptySet())
		val type = parseType()
		return Parameter(name.line, name.text, type, if (accept("=")) parseExpression() else null)
	}

	/** 間違いのある `fun` か `args` の行 [line] から、読み取れる名前だけを集める。 */
	fun readableHeader(line: Int): FunctionHeader {
		// 括弧が閉じられていなければ、後の行はこの文の一部ではない。
		var depth = 0
		val isClosed = tokens.any { token ->
			if (token.text == "(") depth++
			token.text == ")" && --depth == 0
		}
		val header = if (isClosed) tokens else tokens.filter { it.line == line }
		val open = header.indexOfFirst { it.text == "(" }
		// `fun f g(` のように名前が続いていれば、どれも関数の名前かもしれない。
		val names = header.take(maxOf(open, 1)).filterIsInstance<Token.Name>().map { it.text }
		val parameters = mutableListOf<Parameter>()
		if (open >= 0) {
			depth = 0
			var isBeforeType = true
			for ((previous, token) in header.drop(open).zipWithNext()) {
				if (previous.text == "(") depth++
				if (previous.text == ")") depth--
				if (depth == 0) break
				if (depth != 1) continue
				if (previous.text == "(" || previous.text == ",") isBeforeType = true
				if (token.text == ":" || token.text == "=") isBeforeType = false
				// `int a` や `val a` のように余分な語があれば、名前に使える語はどれも引数の名前かもしれない。
				if (isBeforeType && token is Token.Name && token.text !in INVALID_NAMES) {
					parameters += Parameter(token.line, token.text, Type.UNKNOWN, default = null)
				}
			}
		}
		return FunctionHeader(names.lastOrNull(), parameters, listOf(Type.UNKNOWN), names.dropLast(1))
	}

	private fun missingBlockColon() = SyntaxException(tokens.last().line, ErrorKind.MISSING_BLOCK_COLON)

	/** 文字列かコマンド行の内容 [parts] を、1 つの式にする。 */
	fun parseText(line: Int, parts: List<TextPart>): Expression {
		val expressions = parts.map { part ->
			when (part) {
				is TextPart.Literal -> Expression.StringLiteral(line, part.value)
				is TextPart.Name -> {
					checkName(part.name)
					Expression.Variable(part.name.line, part.name.text)
				}
				is TextPart.Embedded -> {
					checkDepth(depth + 1, part.tokens.first().line)
					val parser = StatementParser(part.tokens, depth + 1)
					val expression = parser.parseExpression()
					parser.expect("}")
					deepest = maxOf(deepest, parser.deepest)
					expression
				}
			}
		}
		return when {
			parts.isEmpty() -> Expression.StringLiteral(line, "")
			parts.all { it is TextPart.Literal } -> expressions.single()
			else -> Expression.Template(line, expressions)
		}
	}

	/** 宣言の途中に間違いがあっても読み取れる、変数の名前。 */
	fun declaredNames(): List<String> = tokens
		.takeWhile { it is Token.Name || it.text in setOf(",", "(", ":") }
		// `:` の後は型の名前。
		.filterIndexed { index, token ->
			token is Token.Name && token.text !in INVALID_NAMES && tokens.getOrNull(index - 1)?.text != ":"
		}
		.map { it.text }

	private fun parseDeclare(line: Int, kind: DeclarationKind): Statement {
		val isConst = kind == DeclarationKind.CONST
		val name = current
		if (name !is Token.Name) {
			// クラスの分解。定数にはできない。
			if (name.text == "(" && !isConst) unsupported(name)
			fail(emptySet())
		}
		// 修飾子は、変数の名前にも使える。
		if (name.text in MODIFIERS && tokens[index + 1] is Token.Name) unsupported(name)
		index++
		if (current.text == ",") {
			// 関数の結果は、定数にはできない。
			if (isConst) fail(emptySet())
			index--
			return parseReceive(line, kind)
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

	/** 複数の値の受け取りを、最初の名前から読む。 */
	private fun parseReceive(line: Int, kind: DeclarationKind): Statement {
		val names = mutableListOf<String?>()
		do {
			val name = current
			if (name !is Token.Name) fail(emptySet())
			if (name.text != "_") checkName(name)
			names += name.text.takeIf { it != "_" }
			index++
		} while (accept(","))
		if (!accept("=")) fail(emptySet())
		return Statement.Receive(line, names, kind, parseExpression())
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

	/** [parseExpression] と同じように、今の式より 1 段深い式を読む。 */
	private fun parseNested(weakestRank: Int = ASSIGNMENT_RANK): Expression {
		checkDepth(++depth, current.line)
		val outerDeepest = deepest
		val expression = parseExpression(weakestRank)
		deepest = maxOf(outerDeepest, deepest)
		depth--
		return expression
	}

	/** ここまでに読んだ左側の式が、[operator] によって 1 段深くなることを数える。 */
	private fun deepen(operator: Token) = checkDepth(++deepest, operator.line)

	/** 優先順位が [weakestRank] かそれより強い演算子だけを、1 つの式として読む。 */
	private fun parseExpression(weakestRank: Int = ASSIGNMENT_RANK): Expression {
		deepest = depth
		var left = parseOperand()
		var previous: BinaryOperator? = null
		while (true) {
			val token = current
			if (token.text in ASSIGNMENTS && weakestRank >= ASSIGNMENT_RANK) {
				val target = checkTarget(left, token)
				index++
				return Expression.Assign(token.line, target, ASSIGNMENTS[token.text], parseNested())
			}
			if (token.text == "?" && weakestRank >= CONDITIONAL_RANK) {
				checkSpaces(token)
				deepen(token)
				index++
				left = parseChoices(token, left, ":")
				continue
			}
			// infix 関数の呼び出し。
			if (token is Token.Name && token.text !in INVALID_NAMES && (tokens[index + 1].text in SIGNS || startsValue(index + 1))) {
				unsupported(token)
			}
			val operator = BinaryOperator.entries.find { it.symbol == token.text }
			if (operator == null || operator.rank > weakestRank) return left
			if (operator.isComparison && operator.rank == previous?.rank) {
				throw SyntaxException(token.line, ErrorKind.CHAINED_COMPARISON, token.text)
			}
			previous = operator
			deepen(token)
			index++
			val right = parseNested(if (operator.isRightAssociative) operator.rank else operator.rank - 1)
			left = Expression.Binary(token.line, operator, left, right)
		}
	}

	/** [opener] の `if` か `?` で選ぶ 2 つの値を、間の [separator] も含めて読む。 */
	private fun parseChoices(opener: Token, condition: Expression, separator: String): Expression {
		val whenTrue = parseNested()
		val token = current
		if (token.text == separator) index++ else if (!isAtValueEnd()) fail()
		if (isAtValueEnd()) throw SyntaxException(opener.line, ErrorKind.MISSING_ELSE_VALUE, opener.text, separator)
		if (separator == ":") checkSpaces(token)
		return Expression.Conditional(opener.line, condition, whenTrue, parseNested(CONDITIONAL_RANK))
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
			val target = checkTarget(parseNested(OPERAND_RANK), prefix)
			return Expression.Increment(prefix.line, target, prefixOperator, isPostfix = false)
		}

		var operand = parsePrefixed()
		while (true) {
			val postfix = current
			val operator = INCREMENTS[postfix.text]
			if (operator != null) {
				operand = Expression.Increment(postfix.line, checkTarget(operand, postfix), operator, isPostfix = true)
				index++
			} else if (isAtFormat()) {
				val name = tokens[index + 1]
				deepen(name)
				index += 3
				operand = Expression.Call(name.line, name.text, parseArguments(name.text), receiver = operand)
			} else if (postfix.text == "(" && operand is Expression.Call) {
				// 関数の結果の呼び出し。
				unsupported(postfix)
			} else {
				return operand
			}
		}
	}

	/** [current] から `.format(` が続くか。`.` の後のほかの関数やフィールドには、まだ対応していない。 */
	private fun isAtFormat(): Boolean =
		current.text == "." && tokens[index + 1].text == "format" && tokens[index + 2].text == "("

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
		val value = parseNested(operator.rank)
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
		// 関数型へのキャスト。
		if (name.text == "(") findClosing(index)?.let { tokens[it + 1] }?.takeIf { it.text == "->" }?.let { unsupported(it) }
		if (name is Token.Name && next.text == ")") {
			val type = Type.named(name.text)
			if (type != null) {
				index += 2
				return Expression.Cast(line, type, parseNested(CAST_RANK))
			}
			// クラスへのキャスト。`(x) - 1` は計算として読む。
			if (name.text !in INVALID_NAMES && startsValue(index + 2)) {
				throw SyntaxException(line, ErrorKind.UNSUPPORTED_SYNTAX, "(${name.text})")
			}
		}
		// 配列型、nullable 型、型引数の付いた型へのキャスト。`(a ? b : c)` は計算として読む。
		if (Type.named(name.text) != null && next.text in UNSUPPORTED_TYPE_SUFFIXES) unsupported(next)
		if (name is Token.Name) {
			if (next.text == "?" && tokens[index + 2].text in setOf(")", "[")) unsupported(next)
			val end = typeArgumentsEnd(index + 1)
			if (end != null && tokens[end].text in setOf(")", "?", "[")) unsupported(next)
		}
		return parseInParentheses(isInList = false) { parseNested() }.also { expect(")") }
	}

	/** 括弧の中を [parse] で読む。 */
	private inline fun <T> parseInParentheses(isInList: Boolean, parse: () -> T): T {
		val outer = this.isInList
		this.isInList = isInList
		return parse().also { this.isInList = outer }
	}

	/** [open] 番目の `(` を閉じる `)` の番号。 */
	private fun findClosing(open: Int): Int? {
		var depth = 0
		return (open..tokens.lastIndex).find {
			if (tokens[it].text == "(") depth++
			tokens[it].text == ")" && --depth == 0
		}
	}

	/** [start] 番目の `<` から `>` までを型引数の並びとして読めるなら、その次の番号。 */
	private fun typeArgumentsEnd(start: Int): Int? {
		var depth = 0
		for (index in start..tokens.lastIndex) {
			val token = tokens[index]
			when {
				token.text == "<" -> depth++
				token.text in setOf(">", ">>", ">>>") -> depth -= token.text.length
				token !is Token.Name && token.text != "," -> return null
			}
			if (depth == 0) return (index + 1).takeIf { index > start }
			// 上限は、壊れたソースを調べる時間を抑えるため。
			if (depth !in 1..MAX_NESTING) return null
		}
		return null
	}

	/** [index] 番目の `<` から、呼び出しの型引数が始まるか。`a < b, c > (d)` は、式を並べて書ける場所では比較として読む。 */
	private fun startsTypeArguments(index: Int): Boolean {
		val end = typeArgumentsEnd(index) ?: return false
		if (tokens[end].text != "(") return false
		if (!isInList) return true
		// 比較を続けて書くことはできないので、「,」で区切った部分のどれかに 2 つ以上あれば、比較ではない。
		var count = 0
		return (index..<end).any {
			if (tokens[it].text == ",") count = 0
			tokens[it].text in setOf("<", ">") && ++count == 2
		}
	}

	/** `(名前)` の直後にあるとき、`(名前)` をクラスへのキャストとして読むトークンか。 */
	private val Token.startsCastValue: Boolean
		get() = when (this) {
			is Token.Name -> text !in INVALID_NAMES || text in UNSUPPORTED_KEYWORDS || text in VALUE_KEYWORDS
			is Token.Symbol -> text in CAST_VALUE_START
			is Token.End -> false
			else -> true
		}

	/** [index] 番目のトークンから、値が始まるか。`-` と `+` は、二項演算子としても読めるので含めない。 */
	private fun startsValue(index: Int): Boolean =
		tokens[index].startsCastValue || tokens[index].text == "{" || tokens[index].text == ":" && tokens[index + 1].text == "{"

	private fun parseName(name: Token.Name): Expression {
		index++
		if (current.text == "=") checkName(name)
		if (name.text == "true" || name.text == "false") {
			return Expression.BoolLiteral(name.line, name.text == "true")
		}
		if (name.text == "if") {
			expect("(")
			val condition = parseInParentheses(isInList = false) { parseNested() }
			expect(")")
			return parseChoices(name, condition, "else")
		}
		if (name.text == "when") return parseWhen(name)
		if (name.text in UNSUPPORTED_KEYWORDS) unsupported(name)
		checkName(name)
		if (current.text == "<" && startsTypeArguments(index)) unsupported(current)
		return if (accept("(")) {
			Expression.Call(name.line, name.text, parseArguments(name.text))
		} else {
			Expression.Variable(name.line, name.text)
		}
	}

	/** 値としての `when` の、[name] の次から、`case` の最後までを読む。 */
	private fun parseWhen(name: Token.Name): Expression {
		val previous = tokens.subList(0, index - 1)
		val isInBrackets = previous.count { it.text in setOf("(", "[", "{") } > previous.count { it.text in setOf(")", "]", "}") }
		// 前にある `when` は、この `when` を調べる値に含む。
		if (parseWhenValue == null || isInCaseValue || isInBrackets || previous.any { it is Token.Name && it.text == "when" }) {
			throw SyntaxException(name.line, ErrorKind.WHEN_NOT_AT_LINE_END)
		}
		return parseWhenValue(name.line, depth) {
			try {
				parseSubject()
			} finally {
				index = tokens.lastIndex
			}
		}
	}

	/** 値としての `when` の調べる値を、行末の `:` まで読む。 */
	private fun parseSubject(): Expression {
		val subject = parseNested()
		if (current is Token.End) throw missingBlockColon()
		if (current.text == ":") checkBlockContent(index)
		expect(":")
		expectEnd()
		return subject
	}

	/** 関数 [name] の引数を、`(` の次から `)` まで読む。 */
	private fun parseArguments(name: String): List<Argument> {
		if (accept(")")) return emptyList()

		val arguments = mutableListOf<Argument>()
		parseInParentheses(isInList = true) {
			do {
				// 標準関数には、前置詞付き引数が無い。
				if (name !in STANDARD_FUNCTIONS && isAtPreposition()) unsupported(current)
				arguments += parseArgument()
			} while (accept(","))
		}
		expect(")")
		return arguments
	}

	/** [current] が、引数の前置詞か。`at (x)` は関数の呼び出し、`x !in y` は計算として読む。 */
	private fun isAtPreposition(): Boolean {
		if (current !is Token.Name || current.text in INVALID_NAMES || tokens[index + 1].text == "(") return false
		val isOperator = tokens[index + 1].text == "!" && tokens[index + 2].text in setOf("in", "is")
		return !isOperator && startsValue(index + 1)
	}

	private fun parseArgument(): Argument {
		val name = current
		// 代入の式は、括弧で囲めば渡せる。
		if (name !is Token.Name || tokens[index + 1].text != "=") return Argument(name.line, null, parseNested())
		checkName(name)
		index += 2
		return Argument(name.line, name.text, parseNested())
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
		/** `args` の引数に使える型。 */
		val ARGS_TYPES = setOf(Type.STRING, Type.INT, Type.LONG, Type.FLOAT, Type.DOUBLE, Type.BOOL)

		/** 二項演算子より強く結び付く。 */
		const val OPERAND_RANK = 0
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

		/** `fun` の後に続くもののうち、まだ対応していないものの最初の記号。型引数と、関数型の拡張関数。 */
		val UNSUPPORTED_FUNCTION_STARTS = setOf("<", "(")

		/** 拡張関数の型の名前の後に続く記号。 */
		val UNSUPPORTED_RECEIVER_SUFFIXES = setOf(".", "?.", "?", "[", "<")

		/** 戻り値の型の後に続くもののうち、まだ対応していないものの最初の記号。`?:` は、nullable 型とブロックの始まり。 */
		val UNSUPPORTED_RETURN_SUFFIXES = UNSUPPORTED_TYPE_SUFFIXES + "?:"

		/** 関数や変数の名前の前に書く修飾子。まだ対応していない。 */
		val MODIFIERS = setOf(
			"public", "protected", "private", "static", "abstract", "override", "open", "operator", "infix",
			"source", "native", "literal",
		)

		/** クラスへキャストする値を始める記号。ほかの記号は、括弧で囲んだ変数の後にも続くことがある。 */
		val CAST_VALUE_START = setOf("(", "~", "!", "#")

		/** 値を始める符号。 */
		val SIGNS = setOf("-", "+")

		/** まだ対応していない式を始める語。 */
		val UNSUPPORTED_KEYWORDS = setOf("new", "this", "super", "instance", "null")

		/** 式を始める語のうち、対応しているもの。 */
		val VALUE_KEYWORDS = setOf("if", "when", "true", "false")
	}
}

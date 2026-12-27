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

	private val imports = mutableListOf<ImportDeclaration>()

	/** `args` の引数。 */
	private var parameters = emptyList<Parameter>()

	/** これまでに読んだ `package` と `args`。 */
	private val readHeaders = mutableSetOf<String>()

	/** `package`、`import`、`args` のうち、次の行に書けるもの。 */
	private var allowedHeaders = setOf("package", "import", "args")

	fun parse(): Script {
		val statements = parseBlock(owner = null)
		return Script(packageDeclaration, imports, parameters, statements, functions)
	}

	/** [owner] のブロックの中身を読む。[owner] が null なら、ファイルの最後まで読む。 */
	private fun parseBlock(owner: SourceLine?): List<Statement> {
		val statements = mutableListOf<Statement>()
		// 中身を字下げしていない `if` があり、後に `elif` か `else` が続くかもしれなければ true。
		var isIfOpen = false
		readBlock(owner) { line, isAligned ->
			val errorCount = errors.size
			val isAllowed = line.head in allowedHeaders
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
				line.head == "import" -> {
					imports += parseImport(line, isAllowed)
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

	/** `package`、`import`、`args` の [line] が、[isAllowed] ではない位置にあるか、`import` 以外で 2 回目なら報告する。 */
	private fun checkHeaderPosition(line: SourceLine, isAllowed: Boolean) {
		if (line.head != "import" && !readHeaders.add(line.head)) {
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

	private fun parseImport(line: SourceLine, isAllowed: Boolean): ImportDeclaration {
		checkHeaderPosition(line, isAllowed)
		val lexer = createLexer(line)
		val parser = StatementParser(lexer.tokenize(), depth)
		return parseHeader(line, lexer, parser) { parseImport(line.number) }
			?: ImportDeclaration(line.number, name = null, isPackage = false)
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

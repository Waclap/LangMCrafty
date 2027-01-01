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

	/** 最後に読んだ `if`、`elif`、`try`、`catch` に、ブロックの中身が無かったか。 */
	private var isBranchEmpty = false

	/** 読み終えた関数。ブロックの中で定義されたものも含む。クラスの中を読んでいる間は、クラスの関数だけを集める。 */
	private var functions = mutableListOf<FunctionDeclaration>()

	/** [Script.extensionProperties] になるもの。 */
	private val extensionProperties = mutableListOf<FieldDeclaration>()

	private var classDeclaration: ClassDeclaration? = null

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
		return Script(packageDeclaration, imports, parameters, statements, functions, extensionProperties, classDeclaration)
	}

	/** [owner] のブロックの中身を読む。[owner] が null なら、ファイルの最後まで読む。 */
	private fun parseBlock(owner: SourceLine?): List<Statement> {
		val statements = mutableListOf<Statement>()
		// 中身を字下げしていない `if` があり、後に `elif` か `else` が続くかもしれなければ true。
		var isIfOpen = false
		// 同じように、後に `catch` か `finally` が続くかもしれなければ true。
		var isTryOpen = false
		readBlock(owner) { line, isAligned ->
			val errorCount = errors.size
			val isAllowed = line.head in allowedHeaders
			allowedHeaders = if (line.head == "package" || line.head == "import") allowedHeaders - "package" else emptySet()
			// インデントがずれた行では、対応する `if` や `when` が無い原因もずれにあるとみなす。
			val isBranch = line.head in BRANCH_HEADS && isAligned
			val isOrphan = isBranch && !isIfOpen
			if (isOrphan) report(line.number, ErrorKind.ELSE_WITHOUT_IF, line.head)
			val isHandler = line.head in HANDLER_HEADS && isAligned
			if (isHandler && !isTryOpen) report(line.number, ErrorKind.CATCH_WITHOUT_TRY, line.head)
			val statement = when {
				isBranch -> parseIf(line, isOrphan).also { isIfOpen = isBranchEmpty }
				line.head == "if" -> parseIf(line).also { isIfOpen = isIfOpen || isBranchEmpty }
				isHandler -> parseTry(line, isOrphan = !isTryOpen).also { isTryOpen = isBranchEmpty }
				line.head == "try" -> parseTry(line).also { isTryOpen = isTryOpen || isBranchEmpty }
				line.head == "fun" -> {
					functions += parseFunction(line, isTopLevel = owner == null)
					null
				}
				line.classKind != null -> {
					parseClass(line, isTopLevel = owner == null)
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
				else -> parseLine(line, isTopLevel = owner == null)
			}
			// 関数、クラス、拡張プロパティの中の間違いは、外側の代入や `break` に影響しない。
			val isDefinition = line.isDefinition || extensionProperties.lastOrNull()?.line == line.number && statement == null
			if (errors.size > errorCount && !isDefinition || !isAligned) statements += Statement.Invalid(line.number)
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
		else -> line.head !in BRANCH_HEADS && line.head !in HANDLER_HEADS && line.head != "case"
	}

	/** この行のインデントが、[other] の行より浅いか。 */
	private fun SourceLine.isShallowerThan(other: SourceLine): Boolean = indent != other.indent && other.indent.startsWith(indent)

	/** [line] のインデントが、ファイルで最初に使われた文字だけなら true。混在は最初の 1 か所だけを報告する。 */
	private fun checkIndentChars(line: SourceLine): Boolean {
		val expected = indentChar ?: line.indent.firstOrNull()
		indentChar = expected
		if (line.indent.all { it == expected }) return true

		if (!hasMixedIndent) report(line.number, ErrorKind.MIXED_INDENT)
		hasMixedIndent = true
		return false
	}

	private fun parseLine(line: SourceLine, isTopLevel: Boolean = false): Statement? = when {
		line.head == "*" -> parseCommand(line, line.indent.length + line.head.length)
		line.head in BRANCH_HEADS -> parseIf(line)
		line.head in HANDLER_HEADS -> parseTry(line)
		line.head == "when" -> parseWhen(line)
		line.head == "while" -> parseWhile(line)
		line.isCode && line.head in SOURCE_KEYWORDS -> parseSourceBlock(line)
		line.isCode -> parseCode(line, isTopLevel)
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
		parser.recoveredErrors.forEach(::report)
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

	/** この行から始まるクラスの種類。クラスの定義でなければ null。コマンドの `data` は含まない。 */
	private val SourceLine.classKind: ClassKind?
		get() = if (isCode) ClassKind.of(head) else null

	/** 関数かクラスの定義の行か。 */
	private val SourceLine.isDefinition: Boolean
		get() = head == "fun" || classKind != null

	/** [ClassKind] のどれかの定義と、そのブロックを読む。[line] に間違いがあっても、ブロックは読む。 */
	private fun parseClass(line: SourceLine, isTopLevel: Boolean) {
		val kind = line.classKind ?: error("Line ${line.number} is not a class")
		if (!isTopLevel || classDeclaration != null) {
			if (isTopLevel) report(line.number, ErrorKind.MULTIPLE_CLASSES) else report(line.number, ErrorKind.UNEXPECTED_TOKEN, line.head)
			skipStatement(line)
			return
		}
		val errorCount = errors.size
		val lexer = createLexer(line)
		val parser = StatementParser(lexer.tokenize(), depth)
		val start = parseBlockStart(line, lexer, parser, { if (kind == ClassKind.ENUM) checkEnumStart() }) {
			if (kind == ClassKind.DATA) parseDataStart(canOmitBlock = !hasContent(line)) else parseClassStart()
		}
		// 型引数のあるクラスの中身は、書かれたとおりには調べられない。
		if (start == null && errors.last().kind in TYPE_PARAMETER_ERRORS) skipBlock(line)
		// 続く行は、閉じられていない `(` の中の定義フィールドかもしれない。
		if (start == null && kind == ClassKind.DATA && errors.last().kind == ErrorKind.UNCLOSED_BRACKET) skipBlock(line)
		if (start?.hasBlock != false && !hasContent(line) && errors.size == errorCount) report(line.number, ErrorKind.EMPTY_BLOCK)

		val components = when {
			start != null -> start.components
			kind == ClassKind.DATA -> parser.readableHeader(line.number).parameters.map { unreadableField(line, it.name) }
			else -> emptyList()
		}
		val members = Members()
		val topLevelFunctions = functions
		functions = mutableListOf()
		nest(line, line.number) {
			parseMembers(line, kind, members)
			emptyList<Nothing>()
		}
		val modifiers = parser.modifiers.takeIf { start != null }
		classDeclaration = ClassDeclaration(
			line.number, kind, modifiers, members.parents, components, members.entries.orEmpty(),
			members.fields, members.constructors, members.init, functions,
		)
		functions = topLevelFunctions
	}

	/** クラスのブロックから読んだ、関数のほかの内容。[parents] は、`L` の行のクラス。[entries] は、要素の並びが無ければ null。[fields] は、定数も含む。 */
	private class Members {
		val parents = mutableListOf<ParentReference?>()
		var entries: List<EnumEntry>? = null
		val fields = mutableListOf<FieldDeclaration>()
		val constructors = mutableListOf<ConstructorDeclaration>()
		var init: InitDeclaration? = null
	}

	/** [owner] の [kind] のクラスのブロックを読み、関数を [functions]、ほかの内容を [members] に加える。 */
	private fun parseMembers(owner: SourceLine, kind: ClassKind, members: Members) {
		val isInterface = kind == ClassKind.INTERFACE
		var continuedHeads = emptySet<String>()
		val memberHeads = mutableSetOf<String>()
		readBlock(owner) { line, _ ->
			if (kind == ClassKind.ENUM && members.entries == null && !line.isEnumMember) {
				members.entries = parseEntries(owner, line, isMisplaced = memberHeads.any { it != "L" })
				return@readBlock
			}
			memberHeads += line.head
			// `if` に続く `elif` と `else` や、`try` に続く `catch` と `finally` は、同じ間違いとみなす。
			val isContinued = line.head in continuedHeads
			when (line.head.takeUnless { isInterface && it in CLASS_ONLY_HEADS }) {
				"val", "var" -> members.fields += if (isInterface) parseProperty(line) else parseField(line)
				"constructor" -> if (kind == ClassKind.DATA) {
					report(line.number, ErrorKind.INVALID_DATA_MEMBER, line.head)
					skipStatement(line)
				} else {
					members.constructors += parseConstructor(line)
				}
				"init" -> if (kind != ClassKind.DATA || members.init != null) {
					report(line.number, if (kind == ClassKind.DATA) ErrorKind.MULTIPLE_INITS else ErrorKind.MISPLACED_INIT)
					skipStatement(line)
				} else {
					members.init = parseInit(line)
				}
				"fun" -> functions += parseFunction(line, isTopLevel = true, isMember = true, isInterface)
				"pass" -> parseLine(line)
				"L" -> members.parents += parseParents(line)
				"const" -> members.fields += parseConstant(line)
				else -> {
					if (!isContinued) report(line.number, ErrorKind.INVALID_CLASS_LINE)
					skipStatement(line)
				}
			}
			if (!isContinued) {
				continuedHeads = when (line.head) {
					"if" -> BRANCH_HEADS
					"try" -> HANDLER_HEADS
					else -> emptySet()
				}
			}
		}
		if (kind == ClassKind.ENUM && members.entries == null && memberHeads.isNotEmpty()) report(owner.number, ErrorKind.MISSING_ENTRY_END)
	}

	/** 列挙型の要素の並びより前にあるこの行が、要素ではなく、ほかのメンバーの行か。`L` と `init` は、要素の名前にも使える。 */
	private val SourceLine.isEnumMember: Boolean
		get() {
			val next = text.removePrefix(head).trimStart().firstOrNull()
			return when (head) {
				"L" -> next !in ENTRY_NAME_ENDS
				"init" -> next == ':'
				else -> head in ENUM_MEMBER_HEADS
			}
		}

	/**
	 * [owner] の列挙型の要素の並びを、[first] の行から `;` まで読む。[isMisplaced] は、ほかのメンバーより後に書かれていれば true。
	 *
	 * 並びの終わりが分からなくなった後は、使う場所でエラーを追加しないように名前だけを読み、間違いを報告しない。
	 */
	private fun parseEntries(owner: SourceLine, first: SourceLine, isMisplaced: Boolean): List<EnumEntry> {
		if (isMisplaced) report(first.number, ErrorKind.MISSING_ENTRY_END)
		val entries = mutableListOf<EnumEntry>()
		var isUncertain = isMisplaced
		var line = first
		while (true) {
			val lexer = Lexer(reader, line, line.indent.length, depth)
			val tokens = lexer.tokenize()
			val parser = StatementParser(tokens, depth)
			val read = if (isUncertain) null else parseEntryLine(lexer, parser)
			entries += read ?: parser.entryNames().map { EnumEntry(line.number, it, emptyList(), isValid = false) }
			val unread = reader.peek()
			// 閉じられていない括弧があれば、その中として読んだ後の行を、次に読み直す。
			val readTokens = tokens.filter { it !is Token.End && (unread == null || it.line < unread.number) }
			if (readTokens.any { it.text == ";" }) return entries

			val isContinued = readTokens.lastOrNull()?.text == ","
			if (!isUncertain && read == null && !isContinued) skipBlock(line)
			val next = reader.peek()?.takeIf { isInBlock(it, owner) && !it.isEnumMember }
			if (read != null && (!isContinued || next == null)) report(tokens.last().line, ErrorKind.MISSING_ENTRY_END)
			if (!isContinued) isUncertain = true
			line = next ?: return entries
			reader.next()
			checkIndentChars(line)
		}
	}

	/** 要素の並びの 1 行を読む。間違いがあれば、報告して null を返す。 */
	private fun parseEntryLine(lexer: Lexer, parser: StatementParser): List<EnumEntry>? = try {
		checkErrors(lexer)
		parser.parseEntries()
	} catch (e: SyntaxException) {
		report(e)
		null
	}

	private fun parseParents(line: SourceLine): List<ParentReference?> {
		val lexer = createLexer(line)
		return parseHeader(line, lexer, StatementParser(lexer.tokenize(), depth)) { parseParents() } ?: listOf(null)
	}

	/**
	 * フィールド、定数、拡張プロパティのどれかの宣言と、その `get` と `set` を読む。間違いがあれば、名前かもしれない語のすべてを、読み取れなかった宣言として返す。
	 *
	 * [isMisplaced] なら、書けない場所の拡張プロパティとして報告し、読み取れなかった宣言にする。
	 */
	private fun parseField(
		line: SourceLine,
		lexer: Lexer = createLexer(line),
		parser: StatementParser = createParser(line, lexer.tokenize()),
		isMisplaced: Boolean = false,
	): List<FieldDeclaration> {
		val isExtension = parser.isExtensionProperty(line)
		val statement = try {
			checkErrors(lexer)
			if (isExtension) parser.parseExtensionProperty(line) else parser.parseField(line)
		} catch (e: SyntaxException) {
			report(e)
			skipBlock(line)
			// 拡張する型を読み取れなければ、`val a b.c` のような、普通の宣言の間違いかもしれない。
			val fields = if (parser.receiver == null) unreadableFields(line, parser) else emptyList()
			return if (isExtension) fields + listOfNotNull(parser.unreadableExtensionProperty(line)) else fields
		}
		if (isMisplaced) {
			report(line.number, ErrorKind.MISPLACED_EXTENSION_PROPERTY, statement.name)
		} else {
			parser.recoveredErrors.forEach(::report)
		}
		val accessors = nest(line, line.number) { parseAccessors(line) }
		if (isMisplaced) return listOfNotNull(parser.unreadableExtensionProperty(line))
		return listOf(
			FieldDeclaration(
				line.number, statement.name, statement.kind, parser.modifiers, statement.type, statement.value, accessors,
				receiver = parser.receiver,
			),
		)
	}

	/** インターフェースの `val` か `var` の行を読む。プロパティに値か処理が書かれていれば、報告して、読み取れなかった宣言にする。 */
	private fun parseProperty(line: SourceLine): List<FieldDeclaration> {
		val lexer = createLexer(line)
		val parser = createParser(line, lexer.tokenize())
		if (parser.isExtensionProperty(line)) return parseField(line, lexer, parser, isMisplaced = true)
		if (line.head == "var") {
			report(line.number, ErrorKind.INVALID_CLASS_LINE)
			skipBlock(line)
			return emptyList()
		}
		return parseField(line, lexer, parser).map { field ->
			val invalidLine = if (field.value != null) field.line else field.accessors.firstOrNull()?.line
			if (invalidLine == null) return@map field
			report(invalidLine, ErrorKind.INVALID_CLASS_LINE)
			unreadableField(line, field.name)
		}
	}

	/** クラスの中の定数の宣言を読む。`get` か `set` が書かれていれば報告する。 */
	private fun parseConstant(line: SourceLine): List<FieldDeclaration> = parseField(line).onEach { constant ->
		constant.accessors.firstOrNull()?.let { report(it.line, ErrorKind.INVALID_CLASS_LINE) }
	}

	private fun unreadableFields(line: SourceLine, parser: StatementParser): List<FieldDeclaration> =
		parser.declaredNames().map { unreadableField(line, it) }

	private fun unreadableField(line: SourceLine, name: String) =
		FieldDeclaration(line.number, name, DeclarationKind.VAR, emptySet(), type = null, value = null, emptyList(), isValid = false)

	/** フィールドの宣言 [owner] のブロックにある `get` と `set` を読む。 */
	private fun parseAccessors(owner: SourceLine): List<AccessorDeclaration> {
		val accessors = mutableListOf<AccessorDeclaration>()
		readBlock(owner) { line, _ ->
			val kind = AccessorKind.of(line.head)
			if (kind == null) {
				report(line.number, ErrorKind.INVALID_CLASS_LINE)
				skipStatement(line)
			} else {
				accessors += parseAccessor(line, kind)
			}
		}
		return accessors
	}

	private fun parseAccessor(line: SourceLine, kind: AccessorKind): AccessorDeclaration {
		val errorCount = errors.size
		val lexer = createLexer(line)
		val parser = createParser(line, lexer.tokenize())
		val start = parseBlockStart(line, lexer, parser) { parseAccessorStart(kind) }
		val value = start?.value
		val body = when {
			start == null || start.hasBlock -> parseContent(line, errorCount)
			value != null -> listOf(Statement.Return(value.line, listOf(value)))
			else -> null
		}
		val parameters = if (start != null) listOfNotNull(start.parameter) else parser.readableHeader(line.number).parameters.map { it.name }.distinct()
		return AccessorDeclaration(line.number, kind, parser.modifiers, parameters, body, errors.size > errorCount)
	}

	/** コンストラクターと、そのブロックを読む。[line] に間違いがあっても、ブロックは読む。 */
	private fun parseConstructor(line: SourceLine): ConstructorDeclaration {
		val errorCount = errors.size
		val lexer = createLexer(line)
		val parser = StatementParser(lexer.tokenize(), depth)
		val parameters = parseBlockStart(line, lexer, parser) { parseConstructorStart() }
		val body = parseContent(line, errorCount)
		return ConstructorDeclaration(
			line.number,
			parser.modifiers,
			parameters ?: parser.readableHeader(line.number).parameters,
			body,
			hasSyntaxError = errors.size > errorCount,
		)
	}

	/** `init` と、そのブロックを読む。[line] に間違いがあっても、ブロックは読む。 */
	private fun parseInit(line: SourceLine): InitDeclaration {
		val errorCount = errors.size
		parseBlockStart(line) { parseBranchStart(line) }
		val body = parseContent(line, errorCount)
		return InitDeclaration(line.number, body, hasSyntaxError = errors.size > errorCount)
	}

	/** `fun` と、あればそのブロックを読む。[line] に間違いがあっても、ブロックは読む。[isMember] は、クラスかインターフェースの関数なら true。 */
	private fun parseFunction(
		line: SourceLine,
		isTopLevel: Boolean,
		isMember: Boolean = false,
		isInterface: Boolean = false,
	): FunctionDeclaration {
		val errorCount = errors.size
		val lexer = createLexer(line)
		val parser = StatementParser(lexer.tokenize(), depth)
		val hasContent = hasContent(line)
		val header = parseBlockStart(line, lexer, parser, { checkFunctionStart() }) {
			// 本体を書けない関数なら、`:` ではなく本体の間違いとみなす。
			parseFunctionStart(canOmitBody = Modifier.NATIVE in modifiers || isMember && (isInterface || !hasContent || Modifier.ABSTRACT in modifiers))
		}
		// 対応していない書き方の関数の中身は、書かれたとおりには調べられない。
		if (header == null && errors.last().kind == ErrorKind.UNSUPPORTED_SYNTAX) skipBlock(line)
		// 書けない本体なら、中身を書くように求めない。
		val hasNoBody = isInterface || Modifier.ABSTRACT in parser.modifiers || Modifier.NATIVE in parser.modifiers
		val emptyCheck = if (hasNoBody) NO_EMPTY_CHECK else errorCount
		val body = if (header?.hasBlock == false && !hasContent) null else parseContent(line, emptyCheck)
		val hasSyntaxError = errors.size > errorCount
		if (header != null && !isTopLevel) report(line.number, ErrorKind.NESTED_FUNCTION, header.name.orEmpty())
		return FunctionDeclaration(line.number, parser.modifiers, header ?: parser.readableHeader(line.number), body, hasSyntaxError)
	}

	/** [first] の行から、それに続く `elif` と `else` のブロックまでを読む。[isOrphan] は、[first] に対応する `if` が無ければ true。 */
	private fun parseIf(first: SourceLine, isOrphan: Boolean = false): Statement {
		val branches = mutableListOf(parseBranch(first, isOrphan))
		var last = first
		while (last.head != "else") {
			val next = reader.peek() ?: break
			if (next.head !in BRANCH_HEADS || next.isShallowerThan(last)) break
			reader.next()
			checkIndentChars(next)
			branches += parseBranch(next)
			last = next
		}
		return Statement.If(first.number, branches)
	}

	/** [first] の行から、それに続く `catch` と `finally` のブロックまでを読む。[isOrphan] は、[first] に対応する `try` が無ければ true。 */
	private fun parseTry(first: SourceLine, isOrphan: Boolean = false): Statement {
		val errorCount = errors.size
		var body = emptyList<Statement>()
		val catches = mutableListOf<CatchClause>()
		var finallyBody: List<Statement>? = null
		var isMisplaced = isOrphan
		var last = first
		while (true) {
			when {
				last.head == "try" -> body = parseBranch(last).body
				last.head == "catch" -> catches += parseCatch(last, isMisplaced)
				// 2 つ目の `finally` は、中の間違いを調べるためだけに残す。
				finallyBody != null -> catches += CatchClause(last.number, emptyList(), type = null, parseBranch(last, isMisplaced).body)
				else -> finallyBody = parseBranch(last, isMisplaced).body
			}
			val next = reader.peek() ?: break
			if (next.head !in HANDLER_HEADS || next.isShallowerThan(last)) break
			reader.next()
			checkIndentChars(next)
			isMisplaced = finallyBody != null
			if (isMisplaced) report(next.number, ErrorKind.CATCH_AFTER_FINALLY, next.head)
			last = next
		}
		if (first.head == "try" && last == first && !isBranchEmpty) {
			// インデントに間違いがあれば、ブロックの中に読んだ `catch` が、この `try` のものかもしれない。
			val isUncertain = errors.subList(errorCount, errors.size).any { it.kind in INDENT_ERRORS }
			if (!isUncertain) report(first.number, ErrorKind.TRY_WITHOUT_CATCH)
		}
		return Statement.Try(first.number, body, catches, finallyBody)
	}

	/** `catch` と、そのブロックを読む。[line] に間違いがあっても、ブロックは読む。[isMisplaced] は、[parseBranchContent] と同じ。 */
	private fun parseCatch(line: SourceLine, isMisplaced: Boolean): CatchClause {
		val errorCount = errors.size
		val lexer = createLexer(line)
		val parser = StatementParser(lexer.tokenize(), depth)
		val type = parseBlockStart(line, lexer, parser, { checkCatchStart() }) { parseCatchStart() }
		val body = parseBranchContent(line, errorCount, isMisplaced)
		return CatchClause(line.number, parser.declaredNames(), type.takeUnless { isMisplaced }, body)
	}

	/** [line] の `if` か `elif` か `else` か `try` か `finally` と、そのブロックを読む。[line] に間違いがあっても、ブロックは読む。[isMisplaced] は、[parseBranchContent] と同じ。 */
	private fun parseBranch(line: SourceLine, isMisplaced: Boolean = false): Branch {
		val errorCount = errors.size
		val condition = parseBlockStart(line) { parseBranchStart(line) }
		return Branch(condition, parseBranchContent(line, errorCount, isMisplaced))
	}

	/**
	 * [line] のブロックの中身を読む。[errorCount] は、[line] を読む前の間違いの数。
	 *
	 * [isMisplaced] なら、対応する `if` か `try` が無いなど、書けない位置にあることを報告済みなので、[line] のほかの間違いは報告しない。
	 */
	private fun parseBranchContent(line: SourceLine, errorCount: Int, isMisplaced: Boolean): List<Statement> {
		if (isMisplaced) errors.subList(errorCount, errors.size).clear()
		val isEmpty = !hasContent(line)
		val body = parseContent(line, if (isMisplaced) NO_EMPTY_CHECK else errorCount)
		// 中身の `if` や `try` を読んだ後の値を、この行のものに戻す。
		isBranchEmpty = isEmpty && line.head != "else" && line.head != "finally"
		return body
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
			parser.parse().also {
				parser.expectEnd()
				parser.recoveredErrors.forEach(::report)
			}
		} catch (e: SyntaxException) {
			parser.recoveredErrors.forEach(::report)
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
		return Statement.When(line.number, subject, readCases(line, line.number, errorCount, parse = ::parseBlockCase))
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
		var isMissingElse = false
		val cases = readCases(owner, line, errorCount, onMissingElse = { isMissingElse = true }, ::parseValueCase)
		depth = ownerDepth
		return Expression.When(line, subject, cases, isMissingElse)
	}

	/**
	 * [owner] のブロックにある `case` と `else` を、[parse] で読む。
	 *
	 * [whenLine] は `when` のある行、[errorCount] は `when` を読む前の間違いの数。すべての行を読み取れて、`else` が無ければ、[onMissingElse] を呼び出す。
	 */
	private fun <T> readCases(
		owner: SourceLine,
		whenLine: Int,
		errorCount: Int,
		onMissingElse: () -> Unit = {},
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
					// 続く `catch` と `finally` も、同じ間違いとみなす。
					"try" -> parseTry(line)
					// ほかの場所からの呼び出しに、エラーを追加しない。
					"fun" -> functions += parseFunction(line, isTopLevel = true)
					"val", "var" -> {
						val parser = createParser(line, createLexer(line).tokenize())
						if (parser.isExtensionProperty(line)) extensionProperties += listOfNotNull(parser.unreadableExtensionProperty(line))
						skipBlock(line)
					}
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
		} else if (!hasElse) {
			onMissingElse()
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

	/**
	 * `$` や `val` などの行を読む。拡張プロパティは [extensionProperties] に加え、[isTopLevel] でなければ、書けない場所にあることを報告する。
	 * 普通の変数の宣言の間違いかもしれなければ、読み取れなかった変数の宣言も返す。
	 */
	private fun parseCode(line: SourceLine, isTopLevel: Boolean): Statement? {
		val lexer = createLexer(line)
		val parser = createParser(line, lexer.tokenize())
		if (parser.isExtensionProperty(line)) {
			val (properties, variables) = parseField(line, lexer, parser, isMisplaced = !isTopLevel).partition { it.receiver != null }
			extensionProperties += properties
			return if (variables.isEmpty()) null else Statement.InvalidDeclare(line.number, variables.map { it.name })
		}
		return try {
			if (line.head == "constructor" || line.head == "L") throw SyntaxException(line.number, ErrorKind.UNEXPECTED_TOKEN, line.head)
			if (line.head !in SUPPORTED_HEADS) {
				throw SyntaxException(line.number, ErrorKind.UNSUPPORTED_LINE, line.head)
			}
			checkErrors(lexer)
			parser.parseStatement(line).also { parser.recoveredErrors.forEach(::report) }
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
		val HANDLER_HEADS = setOf("catch", "finally")
		val CASE_HEADS = setOf("case", "else")

		/** クラスには書けて、インターフェースには書けない行の、行頭の語。`var` は、[parseProperty] が調べる。 */
		val CLASS_ONLY_HEADS = setOf("L", "constructor")

		/** 列挙型に書ける、要素とは違う行の、行頭の語。どれも要素の名前には使えない。 */
		val ENUM_MEMBER_HEADS = setOf("val", "var", "const", "constructor", "fun", "pass")

		/** 要素の名前のすぐ後に続く文字。 */
		val ENTRY_NAME_ENDS = setOf(',', '(', ';')

		/** クラスの定義の行に、型引数が書かれているときの間違い。 */
		val TYPE_PARAMETER_ERRORS = setOf(ErrorKind.UNSUPPORTED_SYNTAX, ErrorKind.ENUM_TYPE_PARAMETERS)

		val INDENT_ERRORS = setOf(ErrorKind.INCONSISTENT_INDENT, ErrorKind.MIXED_INDENT)

		/** [parseContent] で、中身が無いことを報告しないときに渡す間違いの数。 */
		const val NO_EMPTY_CHECK = -1
		val SUPPORTED_HEADS =
			setOf("$", "pass", "return", "throw") + DeclarationKind.entries.map { it.keyword } + JumpKind.entries.map { it.keyword }
	}
}

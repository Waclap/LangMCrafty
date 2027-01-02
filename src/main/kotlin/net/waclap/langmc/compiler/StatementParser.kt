// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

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
internal class StatementParser(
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

	/** データクラスの定義の行を読んでいるか。デフォルト値の後の `get` と `set` を、infix 関数として読まない。 */
	private var isDataStart = false
	private val current: Token
		get() = tokens[index]

	/** 残りを続けて読める間違い。 */
	val recoveredErrors = mutableListOf<SyntaxException>()

	/** 読み終えた修飾子。書かれた順に並ぶ。 */
	var modifiers = emptySet<Modifier>()
		private set

	/** [checkFunctionStart] か [parseExtensionProperty] で読んだ、拡張する型。拡張関数でも拡張プロパティでもなければ null。 */
	var receiver: TypeReference? = null
		private set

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
			line.head == "throw" -> Statement.Throw(line.number, parseExpression())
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

	/** [line] の行の `import` の後の、クラスの名前か、パッケージの名前と `.*`。 */
	fun parseImport(line: Int): ImportDeclaration {
		val names = mutableListOf<String>()
		var isPackage = false
		do {
			isPackage = names.isNotEmpty() && accept("*")
			if (isPackage) {
				if (current !is Token.End) fail(emptySet())
				break
			}
			val name = current
			if (name !is Token.Name) fail(emptySet())
			names += name.text
			index++
		} while (accept("."))
		return ImportDeclaration(line, names.joinToString("."), isPackage)
	}

	/** `args` の行を、`:` から読む。 */
	fun parseArgs(): List<Parameter> {
		expect(":")
		expect("(")
		return parseList({ parseParameter(::parseArgsType) }) { it.default }
	}

	/** `args` の引数の型を読む。使えない型は [recoveredErrors] に加え、残りの引数を続けて読めるようにする。 */
	private fun parseArgsType(): TypeReference {
		val start = index
		val name = current
		val type = findBuiltInType(name.text)
		if (type == null && (name !is Token.Name || name.text in INVALID_NAMES)) return parseType()

		index = qualifiedNameEnd(start)
		typeArgumentsEnd(index)?.let { index = it }
		while (true) if (accept("[")) expect("]") else if (!accept("?")) break
		val text = tokens.subList(start, index).joinToString("") { it.text }
		if (type !in ARGS_TYPES || index > start + 1) {
			recoveredErrors += SyntaxException(name.line, ErrorKind.UNSUPPORTED_ARGS_TYPE, text)
		}
		return TypeReference(name.line, text, isNullable = false)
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
				"?" -> if (depth == 0 && !isNullableMark(index)) ternaryCount++
			}
			val isAfterValue = index > start && tokens[index - 1].let { (it !is Token.Symbol || it.text in VALUE_ENDS) && it.text !in setOf(",", "in", "else") }
			val startsValue = tokens.getOrNull(index + 1)?.text == "{" && (!isAfterValue || hasSeparatorAfter(index, symbols))
			depth == 0 && token.text in symbols && (token.text != ":" || !startsValue && ternaryCount-- == 0)
		}
	}

	/**
	 * [index] 番目の `:{` の後に、[symbols] の区切りがあるか。
	 *
	 * `a dot :{1}` や `(Foo) :{1}` のように、値を始める `:{` が値の後にあるように見えることがある。後に区切りがあれば、ブロックは始まっていない。
	 */
	private fun hasSeparatorAfter(index: Int, symbols: Array<out String>): Boolean {
		var depth = 0
		return (index + 1..tokens.lastIndex).any {
			when (tokens[it].text) {
				"(", "[", "{" -> depth++
				")", "]", "}" -> depth--
			}
			depth == 0 && tokens[it].text in symbols && tokens.getOrNull(it + 1)?.text != "{"
		}
	}

	/** [index] 番目の `?` が、三項演算子ではなく、nullable 型の一部か。三項演算子の `?` の後には、値がある。 */
	private fun isNullableMark(index: Int): Boolean {
		val next = tokens[index + 1].text
		return next == "," || next == "=" || next == ":" && tokens[index + 2].text != "{"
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
				if (token.text == "is") {
					index++
					values += Expression.TypePattern(token.line, parseCheckedType())
					continue
				}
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

	/** `if` か `elif` か `else` か `when` か `while` か `try` か `finally` か `init` の行を、行末の `:` まで読み、条件か調べる値を返す。書かない行では null。 */
	fun parseBranchStart(line: SourceLine): Expression? {
		var condition: Expression? = null
		if (line.head !in UNCONDITIONAL_HEADS) {
			// `(a) b` をキャストとして読む前に、`:` が無いことを伝える。`?` があれば、三項演算子の間違いかもしれない。
			if (separator == null && tokens.none { it.text == "?" }) throw missingBlockColon()
			condition = parseExpression()
		}
		if (current is Token.End) throw missingBlockColon()
		expect(":")
		return condition
	}

	/** `catch` の直後に `(` があることを確かめる。無いときに、型の前の `:` を、ブロックを始めるものとして調べないようにする。 */
	fun checkCatchStart() {
		if (current.text != "(") fail(emptySet())
	}

	/** `catch` の行を、`(` から行末の `:` まで読み、型を返す。名前は [declaredNames] で読み取る。 */
	fun parseCatchStart(): TypeReference {
		expect("(")
		val name = current
		if (name !is Token.Name) fail(emptySet())
		checkName(name)
		index++
		if (!accept(":")) fail(emptySet())
		val type = parseType()
		if (!accept(")")) fail(UNSUPPORTED_TYPE_SUFFIXES)
		if (current is Token.End) throw missingBlockColon()
		expect(":")
		return type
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

	/** クラスの定義の行から読んだ内容。[components] は、データクラスの定義フィールド。[hasBlock] は、行末に `:` があり、本体が続くか。 */
	class ClassStart(val components: List<FieldDeclaration>, val hasBlock: Boolean)

	/** `enum` の行に、型引数が無いことを確かめる。 */
	fun checkEnumStart() {
		val token = tokens.first { it !is Token.Name }
		if (token.text == "<") throw SyntaxException(token.line, ErrorKind.ENUM_TYPE_PARAMETERS)
	}

	/** 列挙型の要素を、`;` か行の終わりまで読む。行の終わりの `,` の後には、次の行の要素が続く。 */
	fun parseEntries(): List<EnumEntry> {
		val entries = mutableListOf<EnumEntry>()
		do {
			val name = current
			if (name is Token.End && entries.isNotEmpty()) break
			if (name !is Token.Name) fail(emptySet())
			checkName(name)
			index++
			entries += EnumEntry(name.line, name.text, if (accept("(")) parseArguments() else emptyList())
		} while (accept(","))
		accept(";")
		if (current !is Token.End) fail(emptySet())
		return entries
	}

	/** 間違いのある行からも読み取れる、列挙型の要素の名前。 */
	fun entryNames(): List<String> {
		var depth = 0
		return tokens.filter { token ->
			if (token.text == "(") depth++
			if (token.text == ")") depth--
			depth == 0 && token is Token.Name && token.text !in INVALID_NAMES
		}.map { it.text }
	}

	/** `class` か `interface` か `enum` の行を、行末の `:` まで読む。修飾子は [modifiers] に入る。 */
	fun parseClassStart(): ClassStart {
		parseModifiers(unsupported = emptySet()) { true }
		if (current is Token.End) throw missingBlockColon()
		// `<` は、型引数の始まり。
		if (!accept(":")) fail(setOf("<"))
		return ClassStart(components = emptyList(), hasBlock = true)
	}

	/** `data` の行を、`(` から行末の `:` まで読む。`)` の後の修飾子は [modifiers] に入る。[canOmitBlock] なら、`:` が無ければ本体の無い定義とみなす。 */
	fun parseDataStart(canOmitBlock: Boolean): ClassStart {
		// `<` は、型引数の始まり。
		if (!accept("(")) fail(setOf("<"))
		isDataStart = true
		val components = parseList(::parseComponent) { it.value }
		parseModifiers(unsupported = emptySet()) { true }
		if (current is Token.End) {
			if (!canOmitBlock) throw missingBlockColon()
			return ClassStart(components, hasBlock = false)
		}
		if (!accept(":")) fail(emptySet())
		return ClassStart(components, hasBlock = true)
	}

	private fun parseComponent(): FieldDeclaration {
		val kind = DeclarationKind.of(current.text)
		// `[` は、前置詞付き引数の始まり。
		if (current !is Token.Name || kind == null || kind == DeclarationKind.CONST) fail(setOf("["))
		index++
		parseModifiers(unsupported = emptySet()) { it is Token.Name }
		val name = current
		if (name !is Token.Name) fail(setOf("["))
		checkName(name)
		index++
		if (!accept(":")) fail(emptySet())
		val type = parseType()
		val default = if (accept("=")) parseExpression() else null
		val accessor = current
		if (accessor is Token.Name && AccessorKind.of(accessor.text) != null) {
			throw SyntaxException(accessor.line, ErrorKind.INVALID_ACCESSOR, accessor.text)
		}
		return FieldDeclaration(name.line, name.text, kind, modifiers, type, default, accessors = emptyList())
	}

	/** `L` の行の、空白で区切ったクラス名を、行の終わりまで読む。 */
	fun parseParents(): List<ParentReference> {
		val parents = mutableListOf<ParentReference>()
		do {
			val isExtended = current is Token.Name && current.text == "extends"
			if (isExtended) index++
			val name = current
			// `<` は、型引数の始まり。
			if (name !is Token.Name) fail(setOf("<"))
			parents += ParentReference(name.line, parseClassName(name), isExtended)
		} while (current !is Token.End)
		return parents
	}

	/** フィールドか定数の宣言を、[line] の行頭の語の次から行の終わりまで読む。修飾子は [modifiers] に入る。 */
	fun parseField(line: SourceLine): Statement.Declare {
		val kind = DeclarationKind.of(line.head) ?: error("${line.head} is not a field")
		parseModifiers(unsupported = emptySet()) { it is Token.Name }
		return parseSingleDeclare(line.number, kind).also { expectEnd() }
	}

	/**
	 * [line] が、拡張プロパティの宣言か。最初の `:` か `=` より前に、型と名前を区切る `.` がある。
	 *
	 * `val a, b` や `val (a, b)` のような、2 つ以上の変数の宣言は除く。`Map<string, int>.x` の `,` は `<` の後に、
	 * `((int, int) -> int).x` の `.` は、最初の括弧のすぐ後にある。
	 */
	fun isExtensionProperty(line: SourceLine): Boolean {
		val separators = setOf(".", "?.")
		if (line.head != "val" && line.head != "var" || propertyStart.none { it.text in separators }) return false
		val start = tokens.indexOfFirst { it !is Token.Name }
		if (tokens[start].text == "(") return findClosing(start)?.let { tokens[it + 1].text } in separators
		return propertyStart.takeWhile { it.text != "," }.any { it.text in separators || it.text == "<" }
	}

	/** `val` か `var` の行の、型か値より前の部分。 */
	private val propertyStart: List<Token>
		get() = tokens.takeWhile { it.text != ":" && it.text != "=" }

	/**
	 * 拡張プロパティの宣言を、[parseField] と同じように読む。拡張する型は [receiver] に入る。
	 *
	 * 型も値も省略できる。過不足は、ほかの宣言の間違いと一緒に、後で調べる。
	 */
	fun parseExtensionProperty(line: SourceLine): Statement.Declare {
		val kind = DeclarationKind.of(line.head) ?: error("${line.head} is not a property")
		parseModifiers(unsupported = emptySet()) { it is Token.Name }
		receiver = parseReceiver()
		return parseSingleDeclare(line.number, kind).also { expectEnd() }
	}

	/** 間違いのある拡張プロパティの行 [line] から読み取れる、拡張する型かもしれない最初の名前と、プロパティの名前だけの宣言。名前が無ければ null。 */
	fun unreadableExtensionProperty(line: SourceLine): FieldDeclaration? {
		val names = propertyStart.filterIsInstance<Token.Name>()
		val first = names.firstOrNull() ?: return null
		return FieldDeclaration(
			line.number, names.last().text, DeclarationKind.VAR, emptySet(), type = null, value = null, accessors = emptyList(),
			isValid = false, receiver = TypeReference(first.line, first.text, isNullable = false),
		)
	}

	/** コンストラクターの行を、修飾子から行末の `:` まで読む。 */
	fun parseConstructorStart(): List<Parameter> {
		parseModifiers(unsupported = emptySet()) { true }
		expect("(")
		val parameters = parseParameters()
		if (current is Token.End) throw missingBlockColon()
		if (!accept(":")) fail(emptySet())
		return parameters
	}

	/** `get` か `set` の行から読んだ内容。[parameter] は、`set` の引数の名前。[value] は、`get -> 式` の式。 */
	class AccessorStart(val parameter: String?, val value: Expression?, val hasBlock: Boolean)

	/** `get` か `set` の行を、修飾子から、行の終わりまで読む。 */
	fun parseAccessorStart(kind: AccessorKind): AccessorStart {
		parseModifiers(unsupported = emptySet()) { true }
		var parameter: String? = null
		if (kind == AccessorKind.GET) {
			if (accept("->")) return AccessorStart(parameter = null, parseExpression(), hasBlock = false)
		} else {
			if (modifiers.isNotEmpty() && current is Token.End) return AccessorStart(parameter = null, value = null, hasBlock = false)
			expect("(")
			val name = current
			if (name !is Token.Name) fail(emptySet())
			checkName(name)
			parameter = name.text
			index++
			expect(")")
		}
		if (current is Token.End) throw missingBlockColon()
		expect(":")
		return AccessorStart(parameter, value = null, hasBlock = true)
	}

	/**
	 * 順番によらず書ける修飾子を [modifiers] に読む。重複と、2 つ以上のアクセス修飾子は、[recoveredErrors] に加える。
	 *
	 * 修飾子は名前にも使えるので、次のトークンから [isModifier] で見分ける。[unsupported] は、まだ対応していない修飾子。
	 */
	private fun parseModifiers(unsupported: Set<Modifier>, isModifier: (next: Token) -> Boolean) {
		val read = linkedSetOf<Modifier>()
		while (true) {
			val token = current
			val modifier = if (token is Token.Name) Modifier.of(token.text) else null
			if (modifier == null || !isModifier(tokens[index + 1])) break
			if (modifier in unsupported) unsupported(token)
			index++
			val otherAccess = read.find { it.access != null && modifier.access != null }
			when {
				modifier in read -> recoveredErrors += SyntaxException(token.line, ErrorKind.DUPLICATE_MODIFIER, modifier.keyword)
				otherAccess != null -> recoveredErrors +=
					SyntaxException(token.line, ErrorKind.CONFLICTING_MODIFIERS, otherAccess.keyword, modifier.keyword)
				else -> read += modifier
			}
		}
		modifiers = read
	}

	/** `fun` の後の修飾子を読み、その後が、まだ対応していない書き方の始まりではないことを確かめる。 */
	fun checkFunctionStart() {
		parseModifiers(UNSUPPORTED_FUNCTION_MODIFIERS) { it is Token.Name }
		receiver = parseReceiver()
	}

	/** 関数かプロパティの名前の前に書かれた、拡張する型を読む。書かれていなければ、何も読まずに null を返す。 */
	private fun parseReceiver(): TypeReference? {
		val start = current
		if (start.text in UNSUPPORTED_RECEIVER_STARTS) unsupported(start)
		if (start !is Token.Name) return null
		val end = qualifiedNameEnd(index)
		// 字句解析では、`Foo?.` の `?.` が 1 つの記号になる。
		val typeEnd = if (tokens[end].text == "?") end + 1 else end
		if (tokens[typeEnd].text in UNSUPPORTED_RECEIVER_SUFFIXES) unsupported(tokens[typeEnd])
		// `string.(` のように、後に名前の無い `.` か、nullable 型の後の `.`。
		val hasSeparator = tokens[end].text == "?." || tokens[typeEnd].text == "."
		// 最後の `.` の後は、関数かプロパティの名前。
		val nameEnd = if (hasSeparator) end else end - 2
		if (nameEnd <= index) return null
		if (start.text in INVALID_NAMES && findBuiltInType(start.text) == null) fail(emptySet())
		val name = tokens.subList(index, nameEnd).joinToString("") { it.text }
		index = if (hasSeparator) typeEnd + 1 else end - 1
		return TypeReference(start.line, name, isNullable = hasSeparator && tokens[end].text != ".")
	}

	/** `fun` の行を、関数の名前から行末の `:` まで読む。[canOmitBody] なら、`:` が無ければ本体の無い関数とみなす。 */
	fun parseFunctionStart(canOmitBody: Boolean): FunctionHeader {
		val name = current
		if (name !is Token.Name) fail(emptySet())
		index++
		checkName(name)
		if (!accept("(")) fail(emptySet())
		val parameters = parseParameters()
		val returnTypes = mutableListOf<TypeReference>()
		if (accept("->")) {
			do returnTypes += parseType() while (accept(","))
			// 字句解析では、`Foo?:` の `?:` が 1 つの記号になる。
			if (accept("?:")) {
				checkBlockContent(index - 1)
				val last = returnTypes.removeLast()
				returnTypes += TypeReference(last.line, last.name, isNullable = true)
				return FunctionHeader(name.text, parameters, returnTypes, receiver = receiver)
			}
		}
		if (current is Token.End) {
			if (!canOmitBody) throw missingBlockColon()
			return FunctionHeader(name.text, parameters, returnTypes, hasBlock = false, receiver = receiver)
		}
		if (!accept(":")) fail(if (returnTypes.isEmpty()) emptySet() else UNSUPPORTED_TYPE_SUFFIXES)
		return FunctionHeader(name.text, parameters, returnTypes, receiver = receiver)
	}

	/** 関数かコンストラクターの引数を、`(` の次から `)` まで読む。 */
	private fun parseParameters(): List<Parameter> =
		parseList({ parseParameter(::parseType, parsePreposition()) }) { it.default }

	/** 引数の名前の前の `[前置詞]` を読む。書かれていなければ、何も読まずに null を返す。 */
	private fun parsePreposition(): String? {
		if (!accept("[")) return null
		val name = current
		if (name !is Token.Name) fail(emptySet())
		checkName(name)
		index++
		if (!accept("]")) fail(emptySet())
		return name.text
	}

	/** `,` で区切った引数か定義フィールドを、[parse] で 1 つずつ、`(` の次から `)` まで読む。[default] は、読んだもののデフォルト値。 */
	private fun <T> parseList(parse: () -> T, default: (T) -> Expression?): List<T> {
		if (accept(")")) return emptyList()

		val items = mutableListOf<T>()
		do items += parse() while (accept(","))
		if (!accept(")")) {
			if (default(items.last()) == null) fail(UNSUPPORTED_TYPE_SUFFIXES) else fail()
		}
		return items
	}

	/** 引数を、名前から読む。型は [parseType] で読む。[preposition] は、名前の前に書かれた前置詞。 */
	private fun parseParameter(parseType: () -> TypeReference, preposition: String? = null): Parameter {
		val name = current
		// `[` は、前置詞付き引数の始まり。`args` では使えない。
		if (name !is Token.Name) fail(if (preposition == null) setOf("[") else emptySet())
		checkName(name)
		index++
		if (!accept(":")) fail(emptySet())
		val type = parseType()
		return Parameter(name.line, name.text, type, if (accept("=")) parseExpression() else null, preposition)
	}

	/** 間違いのある `fun` や `set` などの行 [line] から、読み取れる名前だけを集める。 */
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
				val isPreposition = previous.text == "["
				if (isBeforeType && !isPreposition && token is Token.Name && token.text !in INVALID_NAMES) {
					parameters += Parameter(token.line, token.text, type = null, default = null)
				}
			}
		}
		return FunctionHeader(names.lastOrNull(), parameters, returnTypes = null, names.dropLast(1), receiver = receiver)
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

	/** 宣言か `catch` の行の途中に間違いがあっても読み取れる、変数の名前。 */
	fun declaredNames(): List<String> = tokens
		.takeWhile { it is Token.Name || it.text in setOf(",", "(", ":") }
		// `:` の後は型の名前。
		.filterIndexed { index, token ->
			token is Token.Name && token.text !in INVALID_NAMES && tokens.getOrNull(index - 1)?.text != ":"
		}
		.map { it.text }

	private fun parseDeclare(line: Int, kind: DeclarationKind): Statement {
		val isConst = kind == DeclarationKind.CONST
		parseModifiers(unsupported = emptySet()) { it is Token.Name }
		for (modifier in modifiers) {
			recoveredErrors += SyntaxException(line, ErrorKind.MISPLACED_MODIFIER, modifier.keyword, kind.keyword)
		}
		val name = current
		if (name !is Token.Name) {
			// 定数は、分解では宣言できない。
			if (name.text == "(" && !isConst) return parseDestructure(line, kind)
			fail(emptySet())
		}
		// 関数の結果は、定数にはできない。
		return if (tokens[index + 1].text == "," && !isConst) parseReceive(line, kind) else parseSingleDeclare(line, kind)
	}

	/** 1 つの変数か定数の宣言を、名前から読む。 */
	private fun parseSingleDeclare(line: Int, kind: DeclarationKind): Statement.Declare {
		val isConst = kind == DeclarationKind.CONST
		val name = current
		if (name !is Token.Name) fail(emptySet())
		index++
		if (current.text == ",") fail(emptySet())
		checkName(name)

		val type = if (accept(":")) parseType() else null
		if (current is Token.End) {
			if (isConst) throw SyntaxException(name.line, ErrorKind.MISSING_CONSTANT_VALUE, name.text)
			if (type == null && receiver == null) throw SyntaxException(name.line, ErrorKind.MISSING_TYPE_AND_VALUE, name.text)
			return Statement.Declare(line, name.text, kind, type, value = null)
		}
		if (!accept("=")) fail(if (type == null) emptySet() else UNSUPPORTED_TYPE_SUFFIXES)
		return Statement.Declare(line, name.text, kind, type, parseExpression())
	}

	/** 複数の値の受け取りを、最初の名前から読む。 */
	private fun parseReceive(line: Int, kind: DeclarationKind): Statement {
		val names = parseReceivedNames()
		if (!accept("=")) fail(emptySet())
		return Statement.Receive(line, names, kind, parseExpression())
	}

	/** データクラスの分解を、`(` から読む。 */
	private fun parseDestructure(line: Int, kind: DeclarationKind): Statement {
		expect("(")
		val names = parseReceivedNames()
		if (!accept(")")) fail(emptySet())
		if (!accept("=")) fail(emptySet())
		return Statement.Destructure(line, names, kind, parseExpression())
	}

	/** 値を受け取る変数の名前を、`,` で区切って 1 つ以上読む。`_` は null にする。 */
	private fun parseReceivedNames(): List<String?> {
		val names = mutableListOf<String?>()
		do {
			val name = current
			if (name !is Token.Name) fail(emptySet())
			if (name.text != "_") checkName(name)
			names += name.text.takeIf { it != "_" }
			index++
		} while (accept(","))
		return names
	}

	private fun parseType(): TypeReference {
		val start = index
		val token = current
		val isBuiltIn = findBuiltInType(token.text) != null
		// `(` は、関数型の始まり。
		if (token !is Token.Name || !isBuiltIn && token.text in INVALID_NAMES) fail(setOf("("))
		index = if (isBuiltIn) start + 1 else qualifiedNameEnd(start)
		val name = tokens.subList(start, index).joinToString("") { it.text }
		// 型引数。
		if (!isBuiltIn && current.text == "<") unsupported(current)
		return TypeReference(token.line, name, isNullable = accept("?"))
	}

	/** [start] 番目の名前から `.` で続く名前を、すべて読んだ次の番号。 */
	private fun qualifiedNameEnd(start: Int): Int {
		var end = start + 1
		while (tokens[end].text == "." && tokens[end + 1] is Token.Name) end += 2
		return end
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
		var previousRank: Int? = null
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
			if (token.text == "??" && weakestRank >= NULL_CHECK_RANK) {
				checkChain(token, NULL_CHECK_RANK, previousRank)
				previousRank = NULL_CHECK_RANK
				deepen(token)
				index++
				left = Expression.IsNull(token.line, left)
				continue
			}
			val isNegatedCheck = token.text == "!" && tokens[index + 1].text == "is"
			if ((token.text == "is" || isNegatedCheck) && weakestRank >= TYPE_CHECK_RANK) {
				checkChain(token, TYPE_CHECK_RANK, previousRank, if (isNegatedCheck) "!is" else "is")
				previousRank = TYPE_CHECK_RANK
				deepen(token)
				index += if (isNegatedCheck) 2 else 1
				val check = Expression.Is(token.line, left, parseCheckedType())
				left = if (isNegatedCheck) Expression.Unary(token.line, UnaryOperator.NOT, check) else check
				continue
			}
			if (token.text == "?:" && weakestRank >= ELVIS_RANK) {
				previousRank = ELVIS_RANK
				deepen(token)
				index++
				left = Expression.Elvis(token.line, left, parseNested(ELVIS_RANK - 1))
				continue
			}
			if (isDataStart && AccessorKind.of(token.text) != null) return left
			if (token is Token.Name && token.text !in INVALID_NAMES && (tokens[index + 1].text in SIGNS || startsValue(index + 1))) {
				if (weakestRank < INFIX_RANK) return left
				previousRank = INFIX_RANK
				deepen(token)
				index++
				left = Expression.Infix(token.line, left, token.text, parseNested(INFIX_RANK - 1))
				continue
			}
			// `!in` は、2 つのトークンになる。
			val isNotIn = token.text == "!" && tokens[index + 1].text == BinaryOperator.IN.symbol
			val operator = if (isNotIn) BinaryOperator.NOT_IN else BinaryOperator.entries.find { it.symbol == token.text }
			if (operator == null || operator.rank > weakestRank) return left
			if (operator.isComparison) checkChain(token, operator.rank, previousRank, operator.symbol)
			previousRank = operator.rank
			deepen(token)
			index += if (isNotIn) 2 else 1
			val right = parseNested(if (operator.isRightAssociative) operator.rank else operator.rank - 1)
			left = Expression.Binary(token.line, operator, left, right)
		}
	}

	/** 続けて書けない [rank] の順位の [operator] が、同じ順位の演算子の後ではないことを確かめる。[text] は、演算子の表記。 */
	private fun checkChain(operator: Token, rank: Int, previousRank: Int?, text: String = operator.text) {
		if (rank == previousRank) throw SyntaxException(operator.line, ErrorKind.CHAINED_COMPARISON, text)
	}

	/** `is` の後の型を読む。`x is Foo ? a : b` の `?` は、三項演算子として残す。プリミティブ型は、[Checker] が報告する。 */
	private fun parseCheckedType(): TypeReference {
		val name = current
		if (name !is Token.Name) fail(emptySet())
		val typeName = if (findBuiltInType(name.text) == null) parseClassName(name) else name.text.also { index++ }
		if (current.text == "<" && typeArgumentsEnd(index) != null) unsupported(current)
		return TypeReference(name.line, typeName, isNullable = false)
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

	/** [operator] で値を変える対象の [expression] が、変数か、`.` の後のメンバーか、`a[i]` であることを確かめ、そのまま返す。 */
	private fun checkTarget(expression: Expression, operator: Token): Expression {
		if (expression is Expression.Variable || expression is Expression.Index || expression is Expression.Member && !expression.isSafe) return expression
		throw SyntaxException(operator.line, ErrorKind.INVALID_ASSIGNMENT_TARGET, operator.text)
	}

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
			} else if ((postfix.text == "." || postfix.text == "?.") && tokens[index + 1] is Token.Name) {
				index++
				operand = parseMember(operand, isSafe = postfix.text == "?.")
			} else if (postfix.text == "[") {
				deepen(postfix)
				index++
				operand = Expression.Index(postfix.line, operand, parseIndices(postfix.line))
			} else if (postfix.text == "(") {
				deepen(postfix)
				index++
				operand = Expression.Invoke(postfix.line, operand, parseArguments())
			} else {
				return operand
			}
		}
	}

	/** [line] の行の `[` の次から `]` までの、1 つ以上の値を読む。 */
	private fun parseIndices(line: Int): List<Expression> {
		if (current.text == "]") throw SyntaxException(line, ErrorKind.EMPTY_INDEX)
		return parseValues().also { expect("]") }
	}

	/** [receiver] のメンバーを、`.` か、[isSafe] なら `?.` の次の名前から読む。 */
	private fun parseMember(receiver: Expression, isSafe: Boolean): Expression {
		val name = current
		deepen(name)
		index++
		if (current.text == "<" && startsTypeArguments(index)) unsupported(current)
		return if (accept("(")) {
			Expression.Call(name.line, name.text, parseArguments(), receiver, isSafe)
		} else {
			Expression.Member(name.line, receiver, name.text, isSafe)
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
			token.text == ":" && tokens[index + 1].text == "{" -> {
				index += 2
				parseLiteral(token.line)
			}
			else -> fail(UNSUPPORTED_PREFIXES)
		}
	}

	/** [line] の行の `:{` の次から `}` までの、0 個以上の値を読む。 */
	private fun parseLiteral(line: Int): Expression {
		if (accept("}")) return Expression.Literal(line, emptyList())
		return Expression.Literal(line, parseValues()).also { expect("}") }
	}

	/** `,` で区切った、括弧の中の 1 つ以上の値を読む。 */
	private fun parseValues(): List<Expression> {
		val values = mutableListOf<Expression>()
		parseInParentheses(isInList = true) {
			do values += parseNested() while (accept(","))
		}
		return values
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
		val nameEnd = if (name is Token.Name) qualifiedNameEnd(index) else index + 1
		val next = tokens[nameEnd]
		// 関数型へのキャスト。
		if (name.text == "(") findClosing(index)?.let { tokens[it + 1] }?.takeIf { it.text == "->" }?.let { unsupported(it) }
		if (name is Token.Name) {
			val isBuiltIn = findBuiltInType(name.text) != null
			val isNullable = next.text == "?"
			val end = if (isNullable) nameEnd + 1 else nameEnd
			// `(x) - 1` は計算として読む。`(a ? b : c)` と違い、`(Foo?)` は型にしかならない。
			val isCast = isBuiltIn || name.text !in INVALID_NAMES && (isNullable || startsValue(end + 1))
			if (tokens[end].text == ")" && isCast) {
				val typeName = tokens.subList(index, nameEnd).joinToString("") { it.text }
				index = end + 1
				return Expression.Cast(line, TypeReference(name.line, typeName, isNullable), parseNested(CAST_RANK))
			}
			// 配列型へのキャスト。
			var arrayEnd = end
			while (tokens[arrayEnd].text == "[" && tokens[arrayEnd + 1].text == "]") {
				arrayEnd += if (tokens[arrayEnd + 2].text == "?") 3 else 2
			}
			val isArrayCast = arrayEnd > end && tokens[arrayEnd].text == ")" && startsValue(arrayEnd + 1)
			if (tokens[end].text == "[" && (isBuiltIn || isNullable || isArrayCast)) unsupported(tokens[end])
			// 型引数の付いた型へのキャスト。
			val argumentsEnd = typeArgumentsEnd(nameEnd)
			if (argumentsEnd != null && tokens[argumentsEnd].text in setOf(")", "?", "[")) unsupported(next)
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

	/** `(名前)` の直後にあるとき、`(名前)` をクラスへのキャストとして読むトークンか。`!in` と `!is` は、[startsValue] で除く。 */
	private val Token.startsCastValue: Boolean
		get() = when (this) {
			is Token.Name -> text !in INVALID_NAMES || text in VALUE_KEYWORDS
			is Token.Symbol -> text in CAST_VALUE_START
			is Token.End -> false
			else -> true
		}

	/** [index] 番目のトークンから、値が始まるか。`-` と `+` は、二項演算子としても読めるので含めない。 */
	private fun startsValue(index: Int): Boolean {
		val token = tokens[index]
		return when (token.text) {
			"{" -> true
			":" -> tokens[index + 1].text == "{"
			"!" -> tokens[index + 1].text !in setOf("in", "is")
			else -> token.startsCastValue
		}
	}

	private fun parseName(name: Token.Name): Expression {
		index++
		if (current.text == "=") checkName(name)
		if (name.text == "true" || name.text == "false") {
			return Expression.BoolLiteral(name.line, name.text == "true")
		}
		if (name.text == "null") return Expression.Null(name.line)
		if (name.text == "if") {
			expect("(")
			val condition = parseInParentheses(isInList = false) { parseNested() }
			expect(")")
			return parseChoices(name, condition, "else")
		}
		if (name.text == "when") return parseWhen(name)
		if (name.text == "this") return Expression.This(name.line)
		if (name.text == "new") return parseNew(name.line)
		if (name.text == "super") return parseSuper(name.line)
		if (name.text == "instance") return parseInstance(name.line)
		checkName(name)
		if (current.text == "<" && startsTypeArguments(index)) unsupported(current)
		return if (accept("(")) {
			Expression.Call(name.line, name.text, parseArguments())
		} else {
			Expression.Variable(name.line, name.text)
		}
	}

	/** `super` の次から、引数の `)` までを読む。 */
	private fun parseSuper(line: Int): Expression {
		if (accept("(")) return Expression.SuperCall(line, name = null, parseArguments())
		if (!accept(".")) fail(emptySet())
		val name = current
		if (name !is Token.Name) fail(emptySet())
		index++
		// 型引数。
		if (!accept("(")) fail(setOf("<"))
		return Expression.SuperCall(name.line, name.text, parseArguments())
	}

	/** `instance` の次から、定義フィールドの名前までを読む。 */
	private fun parseInstance(line: Int): Expression {
		if (!accept(".")) fail(emptySet())
		val name = current
		if (name !is Token.Name) fail(emptySet())
		index++
		if (current.text == "(") fail(emptySet())
		return Expression.Member(name.line, Expression.Instance(line), name.text, isSafe = false)
	}

	/** 短い名前か、パッケージから書いたクラス名を、[current] の [name] から読む。 */
	private fun parseClassName(name: Token.Name): String {
		checkName(name)
		val start = index
		index = qualifiedNameEnd(start)
		return tokens.subList(start, index).joinToString("") { it.text }
	}

	/** `new` の次から、引数の `)` までを読む。 */
	private fun parseNew(line: Int): Expression {
		val name = current
		if (name !is Token.Name) fail(emptySet())
		val className = parseClassName(name)
		// 型引数と、配列の作成。
		if (!accept("(")) fail(setOf("<", "["))
		return Expression.New(line, className, parseArguments())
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

	/** 呼び出しの引数を、`(` の次から `)` まで読む。 */
	private fun parseArguments(): List<Argument> {
		if (accept(")")) return emptyList()

		val arguments = mutableListOf<Argument>()
		parseInParentheses(isInList = true) {
			do arguments += parseArgument() while (accept(","))
		}
		expect(")")
		return arguments
	}

	/**
	 * [current] が、引数の前置詞か。
	 *
	 * 引数の先頭から、間に何も挟まずに並ぶ値を数える。infix 関数の式は「値、名前、値」なので奇数、前置詞の後に値があれば偶数になる。
	 * 名前の直後の `(` `[` `-` `+` は、`at (x)` や `x - y` のように、その名前に続く呼び出しや計算とみなす。
	 */
	private fun isAtPreposition(): Boolean {
		var end = index
		while (tokens[end].let { it is Token.Name && it.text !in INVALID_NAMES }) end++
		// 値の後には、infix 関数の名前も続くことがあるが、個数が奇数か偶数かは変わらない。
		val hasOtherValue = end > index && tokens[end].text != "(" && startsValue(end)
		val count = end - index + if (hasOtherValue) 1 else 0
		return count > 0 && count % 2 == 0
	}

	private fun parseArgument(): Argument {
		val start = current
		if (start is Token.Name && tokens[index + 1].text == "=") {
			// 代入の式は、括弧で囲めば渡せる。
			checkName(start)
			index += 2
			return Argument(start.line, start.text, parseNested())
		}
		val preposition = if (isAtPreposition()) start.text.also { index++ } else null
		return Argument(start.line, name = null, parseNested(), preposition)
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
		/** 条件も値も書かない、ブロックを始める行の行頭の語。 */
		val UNCONDITIONAL_HEADS = setOf("else", "try", "finally", "init")

		/** `args` の引数に使える型。 */
		val ARGS_TYPES = setOf(Type.STRING, Type.INT, Type.LONG, Type.FLOAT, Type.DOUBLE, Type.BOOL)

		/** 二項演算子より強く結び付く。 */
		const val OPERAND_RANK = 0
		const val CAST_RANK = 4

		/** `*` と同じ優先順位の、infix 関数。 */
		val INFIX_RANK = BinaryOperator.MULTIPLY.rank

		/** `<` と同じ優先順位の `is` と `!is`。 */
		val TYPE_CHECK_RANK = BinaryOperator.LESS.rank

		/** `..` より弱く、`<` より強い `?:`。 */
		const val ELVIS_RANK = 11

		/** `==` と同じ優先順位の `??`。 */
		val NULL_CHECK_RANK = BinaryOperator.EQUAL.rank
		const val CONDITIONAL_RANK = 16
		const val ASSIGNMENT_RANK = 17

		val VALUE_ENDS = setOf(")", "]", "}", ",")

		/** 代入の記号と、複合代入で計算に使う演算子。 */
		val ASSIGNMENTS: Map<String, BinaryOperator?> =
			mapOf("=" to null) + BinaryOperator.entries.filter { it.hasAssignment }.associateBy { "${it.symbol}=" }

		val INCREMENTS = mapOf("++" to BinaryOperator.ADD, "--" to BinaryOperator.SUBTRACT)

		/** 式の後に続くもののうち、まだ対応していないものの最初の記号または語。 */
		val UNSUPPORTED_OPERATORS = setOf(".", "[", "{")

		/** 式を始めるもののうち、まだ対応していないものの最初の記号。 */
		val UNSUPPORTED_PREFIXES = setOf("[", "{")

		/** 型の名前の後に続くもののうち、まだ対応していないものの最初の記号。 */
		val UNSUPPORTED_TYPE_SUFFIXES = setOf("[")

		/** 関数か、拡張する型の前に書くもののうち、まだ対応していないものの最初の記号。型引数と、関数型。 */
		val UNSUPPORTED_RECEIVER_STARTS = setOf("<", "(")

		/** 関数か、拡張する型の名前の後に続くもののうち、まだ対応していないものの最初の記号。型引数と、配列。 */
		val UNSUPPORTED_RECEIVER_SUFFIXES = setOf("[", "<")

		/** `fun` に書ける修飾子のうち、まだ対応していないもの。 */
		val UNSUPPORTED_FUNCTION_MODIFIERS = setOf(Modifier.SOURCE)

		/** クラスへキャストする値を始める記号。ほかの記号は、括弧で囲んだ変数の後にも続くことがある。 */
		val CAST_VALUE_START = setOf("(", "~", "!", "#")

		/** 値を始める符号。 */
		val SIGNS = setOf("-", "+")

		/** 式を始める語。 */
		val VALUE_KEYWORDS = setOf("if", "when", "true", "false", "null", "new", "this", "instance", "super")
	}
}

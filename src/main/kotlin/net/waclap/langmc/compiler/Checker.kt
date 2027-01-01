// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.math.BigInteger

/** [scope] のファイルの、[declarations] の関数の中身と式を調べ、検査済みの木にする。間違いは [scope] に報告する。 */
internal class Checker(
	private val scope: FileScope,
	private val declarations: Declarations,
	private val host: CompilerHost,
) {
	private val externalCommands = scope.script.source.externalCommands

	/** クラスの定義に書かれた関数。 */
	private val methods = scope.script.script.classDeclaration?.functions.orEmpty().toSet()

	/** クラスの定義の中を調べているか。 */
	private var isInClass = false

	/** 調べている関数。トップレベルのコードでは null。 */
	private var function: Function? = null

	/** 調べている関数の引数。 */
	private var parameters = emptyList<LocalVariable>()

	/** `this` の値を入れた変数。インスタンスの中のコードでなければ null。 */
	private var self: LocalVariable? = null

	/** 拡張関数と、拡張プロパティの `get` と `set` の中で、`this` の値を入れた変数。ほかの場所では null。名前だけで書いたメンバーは、この値のものとして探さない。 */
	private var extensionThis: LocalVariable? = null

	/** 調べている `get` か `set` のフィールド。拡張プロパティは値を保存しないので、その中と、ほかの場所では null。 */
	private var accessorField: FieldSymbol? = null

	/** 初期値を調べている、型を省略したフィールド。ほかの場所では null。初期値から型を決めるので、その中で呼び出せる値とはみなさない。 */
	private var untypedField: FieldSymbol? = null

	/** 調べているデフォルト値から使えない、同じ関数の引数の名前。デフォルト値の外では空。 */
	private var unusableParameters = emptySet<String>()

	private var locals = Locals()

	/** コマンド行と修飾に埋め込んだ定数の式を計算する。間違いを報告しないので、[FileScope.constantEvaluator] とは分ける。 */
	private val commandEvaluator = ConstantEvaluator()

	/** 関数の中から使えない、トップレベルの変数。トップレベルのコードを調べ終わるまでは空。 */
	private var topLevelVariables = emptyMap<String, LocalVariable>()

	/** トップレベルの定数。トップレベルのコードを調べ終わるまでは空。 */
	private var topLevelConstants = emptyMap<String, CheckedExpression.Constant>()

	/** 定数の値を決めるときに使える、トップレベルの定数。ほかの処理では空で、[topLevelConstants] を使う。 */
	private var unevaluatedConstants = emptyMap<String, ConstantSymbol>()

	/** [unevaluatedConstants] のうち、使えるものが宣言されている行。 */
	private var usableConstantLines = 1..Int.MAX_VALUE

	/** 今の行で使える変数。 */
	private var variables = mutableMapOf<String, LocalVariable>()

	/** 今の行で使える定数。[variables] と同じ名前は入らない。 */
	private var constants = mutableMapOf<String, CheckedExpression.Constant>()

	/** 今の行を囲む `while` と execute 的構文。内側のものほど後に並ぶ。 */
	private val loops = mutableListOf<Loop>()

	/** 今の場所の状態。 */
	private var flow = Flow()

	/** `while` を `break` で抜けるときの状態。`finally` のある `try` 文の中では、その `finally` へ進むときの状態を別に集める。 */
	private var breakFlows = mutableMapOf<Loop, Flow>()

	/** 今の行が `finally` の中なら、一番内側の `finally` を囲む [loops] の数。`break` と `continue` で、そのループへは抜けられない。 */
	private var loopCountOutsideFinally: Int? = null

	/** 今の行から `return` で戻る前に、`finally` を実行するか。 */
	private var returnsThroughFinally = false

	/** `finally` を通って戻るときに、戻り値を残す変数。関数ごとに 1 組だけ作る。 */
	private var savedResults: List<LocalVariable>? = null

	/** 最初の要素は、トップレベルのコードを持つ `main`。 */
	fun check(): List<CheckedFunction> {
		val script = scope.script.script
		val function = declarations.main
		parameters = addParameters(script.parameters, function)
		val statements = script.statements.mapNotNull { checkStatement(it) }
		AssignmentChecker(::report).checkBlock(statements)
		// 最後まで進んだときは、値の無い `return` と同じ値を返す。
		val main = CheckedFunction(1, function, parameters, statements + CheckedStatement.Return(1, listOf(defaultResult(1))), locals)

		// トップレベルの定数は、宣言の位置によらず、すべての関数で使える。
		topLevelVariables = variables
		topLevelConstants = constants
		val functions = listOf(main) + createShortMains(function) + checkDefaults(script.parameters, function, isInClass = false) +
			declarations.functions.flatMap { (declaration, function) -> checkFunction(declaration, function) } +
			(declarations.fields + declarations.extensionProperties).flatMap(::checkAccessors) + declarations.generated.mapNotNull(::createGenerated)
		// `field` を使うかどうかで、値を保存するフィールドが決まる。
		val (staticFields, storedFields) = declarations.fields.filter { it.symbol.isStored }.partition { it.symbol.isStatic }
		scope.file.staticFields = staticFields.map { it.symbol }
		scope.file.storedFields = storedFields.map { it.symbol }
		if (scope.file.kind == ClassKind.DATA) checkDataFields()
		val constructors = declarations.constructors.flatMap { (declaration, function) ->
			if (scope.file.kind == ClassKind.DATA) checkDataConstructor(function) else checkConstructor(declaration, function)
		}
		return functions + listOfNotNull(checkInitializer(staticFields)) + constructors
	}

	/** データクラスの本体に、値を保存するフィールドと、`set` のあるフィールドが無いことを確かめる。 */
	private fun checkDataFields() {
		for ((declaration, field) in declarations.fields) {
			if (field.isStatic || field in scope.file.components) continue
			// `val` の `set` は、報告済み。
			val hasSetter = !field.isReadOnly && declaration.accessors.any { it.kind == AccessorKind.SET }
			if (field.isStored || hasSetter) report(declaration.line, ErrorKind.INVALID_DATA_MEMBER, field.name)
		}
	}

	/** 列挙型の要素を作り、値を保存する `static` 変数 [fields] に、初期値を書かれた順に入れる関数。[fields] が空なら null。要素は、[fields] の最初に並んでいる。 */
	private fun checkInitializer(fields: List<DeclaredField>): CheckedFunction? {
		val line = fields.firstOrNull()?.declaration?.line ?: return null
		enter(FunctionKind.STATIC, isInClass = true)
		val initializer = Function(scope.file, INITIALIZER_NAME, emptyList(), emptyList(), FunctionKind.INITIALIZER)
		function = initializer
		parameters = emptyList()
		val (entryFields, otherFields) = fields.partition { it.symbol.isEnumEntry }
		val entries = scope.script.script.classDeclaration?.entries.orEmpty().filter { it.isValid }.zip(entryFields)
			.mapIndexed { ordinal, (entry, field) -> assignField(entry.line, self = null, field.symbol, createEntry(entry, ordinal)) }
		val values = otherFields.mapNotNull { (declaration, field) ->
			val value = declaration.value
			if (value == null) report(declaration.line, ErrorKind.MISSING_FIELD_VALUE, field.name)
			value?.let { assignField(declaration.line, self = null, field, checkFieldValue(declaration, field, it)) }
		}
		return CheckedFunction(line, initializer, parameters, clearTexts(line, self = null, fields) + entries + values, locals)
	}

	/** [ordinal] 番目の要素 [entry] のインスタンスを作る式。 */
	private fun createEntry(entry: EnumEntry, ordinal: Int): CheckedExpression {
		val line = entry.line
		val call = Expression.Call(line, entry.name, entry.arguments)
		// 構文エラーがあれば、`new` と同じように、コンストラクターの引数がすべて分かるとは限らないとみなす。
		val constructors = scope.file.constructors?.takeUnless { scope.file.isUnreadable }
			?: return CheckedExpression.Invalid(line, checkUnknownArguments(call))
		val values = listOf(CheckedExpression.Constant(line, Type.STRING, entry.name), CheckedExpression.Constant(line, Type.INT, ordinal))
		return selectCall(call, constructors) { constructor, operands -> createInstance(call, constructor, operands, values) }
	}

	/** [constructor] のインスタンスを作る式。[enumValues] は、列挙型の `name` と `ordinal` の値。ほかの種類では空。 */
	private fun createInstance(
		call: Expression.Call,
		constructor: Function,
		operands: List<Operand>?,
		enumValues: List<CheckedExpression> = emptyList(),
	): CheckedExpression = checkArguments(call, constructor.writtenParameters, operands = operands) {
		CheckedExpression.New(call.line, constructor, fillExtraParameters(call.line, constructor, enumValues + it))
	}

	/** [constructor] に渡す [values] の後に、[createExtraParameter] の引数の値を加える。 */
	private fun fillExtraParameters(line: Int, constructor: Function, values: List<CheckedExpression>): List<CheckedExpression> =
		values + List(constructor.parameters.size - values.size) { CheckedExpression.Constant(line, Type.INT, 0) }

	/** [field] の宣言に書かれた初期値 [value]。 */
	private fun checkFieldValue(declaration: FieldDeclaration, field: FieldSymbol, value: Expression): CheckedExpression {
		if (declaration.type != null) return checkValue(value, field.type)
		untypedField = field
		return checkValue(value).also { untypedField = null }
	}

	/** [fields] のうち、値を保存する文字列のものに、空の文字列を入れる。VM での最初の値は null で、文字列としては使えない。 */
	private fun clearTexts(line: Int, self: LocalVariable?, fields: List<DeclaredField>): List<CheckedStatement> =
		fields.map { it.symbol }.filter { it.isStored && it.type == Type.STRING }
			.map { assignField(line, self, it, CheckedExpression.Constant(line, Type.STRING, "")) }

	/**
	 * 型を省略した [field] の初期値 [value] の型。間違いがあれば [Type.UNKNOWN]。
	 *
	 * ほかのフィールドの型が必要で、まだ決まっていなければ、[UnknownFieldTypeException] を投げる。
	 * [check] より前に使い、間違いも報告することになるので、[check] とは違う [Checker] と [FileScope] を使う。
	 */
	fun inferType(value: Expression, field: FieldSymbol): Type {
		if (topLevelConstants.isEmpty()) checkTopLevelConstants()
		enter(if (field.isStatic) FunctionKind.STATIC else FunctionKind.VIRTUAL, isInClass = true)
		untypedField = field
		return checkValue(value).type
	}

	/**
	 * クラス定数 [constant] の値 [value] を計算する。間違いがあれば null。[type] は、書かれていなければ null。
	 *
	 * [topLevel] は、このファイルのトップレベルの定数。値の決まっていない定数が必要なら、[UnevaluatedConstantException] を投げる。
	 * 間違いを報告した後に投げることもあるが、[Compiler] が同じエラーを 1 件にまとめる。
	 */
	fun evaluateClassConstant(
		constant: ConstantSymbol,
		type: TypeReference?,
		value: Expression,
		topLevel: Map<String, ConstantSymbol>,
	): CheckedExpression.Constant? {
		unevaluatedConstants = topLevel
		topLevelVariables = declaredTopLevelVariables
		return evaluateConstant(constant.line, type, value, isInClass = true)
	}

	/** [evaluateClassConstant] と同じように、トップレベルの定数 [constant] の値を計算する。[topLevel] のうち、[constant] より前に書かれたものだけを使える。 */
	fun evaluateTopLevelConstant(
		constant: ConstantSymbol,
		type: TypeReference?,
		value: Expression,
		topLevel: Map<String, ConstantSymbol>,
	): CheckedExpression.Constant? {
		unevaluatedConstants = topLevel
		usableConstantLines = 1..<constant.line
		return evaluateConstant(constant.line, type, value, isInClass = false)
	}

	private fun evaluateConstant(line: Int, type: TypeReference?, value: Expression, isInClass: Boolean): CheckedExpression.Constant? {
		enter(FunctionKind.STATIC, isInClass)
		val declaredType = type?.let(scope::resolveType)
		val checked = try {
			scope.constantEvaluator.evaluateOrRestore { checkValue(value, declaredType) }
		} catch (_: UnknownFieldTypeException) {
			// フィールドは、定数の値には使えない。
			invalid(line, ErrorKind.NOT_CONSTANT)
		}
		if (declaredType == Type.UNKNOWN) return null
		val constantType = declaredType ?: checked.type
		if (!constantType.isObject) return checkConstant(checked)
		report(line, ErrorKind.INVALID_CONSTANT_TYPE, constantType.sourceName)
		return null
	}

	/** [unevaluatedConstants] のうち、今の場所で使えるもの。 */
	private fun findUnevaluatedConstant(name: String): ConstantSymbol? = unevaluatedConstants[name]?.takeIf { it.line in usableConstantLines }

	/** トップレベルのコードで宣言された変数。クラス定数の値では使えないので、間違いのある宣言のほかは、型を調べない。 */
	private val declaredTopLevelVariables: Map<String, LocalVariable> by lazy {
		val script = scope.script.script
		val locals = Locals()
		val known = locals.add(Type.NONE, isReadOnly = true)
		val unknown = locals.add(Type.UNKNOWN, isReadOnly = true)
		val names = script.statements.flatMap { statement ->
			when (statement) {
				is Statement.Declare -> if (statement.kind == DeclarationKind.CONST) emptyList() else listOf(statement.name to known)
				is Statement.Receive -> statement.names.filterNotNull().map { it to known }
				is Statement.Destructure -> statement.names.filterNotNull().map { it to known }
				is Statement.InvalidDeclare -> statement.names.map { it to unknown }
				else -> emptyList()
			}
		}
		script.parameters.associate { it.name to known } + names
	}

	/** トップレベルのコードのうち、定数の宣言だけを調べる。 */
	private fun checkTopLevelConstants() {
		variables = mutableMapOf()
		constants = mutableMapOf()
		for (statement in scope.script.script.statements) {
			if (statement !is Statement.Declare || statement.kind != DeclarationKind.CONST) continue
			try {
				checkStatement(statement)
			} catch (_: UnknownFieldTypeException) {
				// フィールドは、定数の値には使えない。
				addUnknownVariable(statement.name)
			}
		}
		topLevelConstants = constants
	}

	/** [kind] の関数の中身を調べ始める。[isInClass] は、クラスの中に書かれていれば true。[receiver] は、[Function.receiver] と同じ。 */
	private fun enter(kind: FunctionKind, isInClass: Boolean, receiver: Type? = null) {
		this.isInClass = isInClass
		locals = Locals()
		flow = Flow()
		variables = mutableMapOf()
		constants = topLevelConstants.toMutableMap()
		// クラスの中では、同じ名前のトップレベルの定数より、クラスのメンバーを優先する。
		if (isInClass) constants.keys.removeIf { name -> scope.file.findMembers(name).any(::isInherited) }
		self = if (kind == FunctionKind.STATIC) null else locals.add(Type.Reference(scope.file), isReadOnly = true)
		extensionThis = receiver?.let { locals.add(it, isReadOnly = true) }
		accessorField = null
		savedResults = null
	}

	/** [member] が、このファイルのクラスのメンバーか、継承して使えるメンバーか。 */
	private fun isInherited(member: MemberSymbol) = member.owner == scope.file || member.access != Access.PRIVATE

	/** [main] の引数を後ろから省略できる数ごとに、残りをデフォルト値にして [main] を呼ぶ、短い引数の `main` を作る。 */
	private fun createShortMains(main: Function): List<CheckedFunction> {
		val optionalCount = main.parameters.takeLastWhile { it.default != null }.size
		return (1..optionalCount).map { omittedCount ->
			val locals = Locals()
			val variables = main.parameters.dropLast(omittedCount).map { locals.add(it.type ?: Type.UNKNOWN, isReadOnly = true) }
			val defaults = main.parameters.takeLast(omittedCount).mapNotNull { it.default }
			val arguments = variables.map { CheckedExpression.Variable(1, it) } +
				defaults.map { CheckedExpression.Call(1, it, emptyList()) }
			val call = CheckedStatement.Return(1, listOf(CheckedExpression.Call(1, main, arguments)))
			val function = Function(main.owner, "main", main.parameters.dropLast(omittedCount), main.returnTypes)
			CheckedFunction(1, function, variables, listOf(call), locals, source = main)
		}
	}

	/** [declaration] の関数 [checked] と、そのデフォルト値を計算する関数を調べる。 */
	private fun checkFunction(declaration: FunctionDeclaration, checked: Function): List<CheckedFunction> {
		val parameters = declaration.header.parameters
		val isMethod = declaration in methods
		val defaults = checkDefaults(parameters, checked, isMethod)
		enter(checked.kind, isMethod, checked.receiver)
		val body = declaration.body
		if (body == null || checked.isAbstract || checked.isNative) {
			addParameters(parameters, checked)
			return defaults
		}
		return defaults + checkBody(declaration.line, checked, parameters, body, declaration.hasSyntaxError)
	}

	/** [enter] の後に、[line] の行で定義された関数 [checked] の引数と中身を調べる。 */
	private fun checkBody(
		line: Int,
		checked: Function,
		declarations: List<Parameter>,
		body: List<Statement>,
		hasSyntaxError: Boolean,
	): CheckedFunction {
		function = checked
		parameters = addParameters(declarations, checked)
		val statements = checkBlock(body)
		val assignmentChecker = AssignmentChecker(::report)
		assignmentChecker.checkBlock(statements)
		val needsReturn = checked.returnTypes.isNotEmpty() && Type.UNKNOWN !in checked.returnTypes
		if (needsReturn && assignmentChecker.isEndReached && !hasSyntaxError) {
			report(line, ErrorKind.MISSING_RETURN, checked.sourceName)
		}
		return CheckedFunction(line, checked, listOfNotNull(self ?: extensionThis) + parameters, statements, locals)
	}

	/** [field] の `get` と `set` を調べる。 */
	private fun checkAccessors(field: DeclaredField): List<CheckedFunction> {
		val symbol = field.symbol
		val isInClass = field.declaration !in scope.script.script.extensionProperties
		val errorCount = scope.fixedErrorCount
		val functions = listOfNotNull(
			field.getter?.let { it to symbol.getter },
			field.setter?.let { it to symbol.setter },
		).mapNotNull { (declaration, function) ->
			if (function == null) return@mapNotNull null
			enter(function.kind, isInClass, symbol.receiver)
			if (symbol.receiver == null) {
				constants -= STORED_VALUE_NAME
				accessorField = symbol
			}
			val parameters = declaration.parameters.map { Parameter(declaration.line, it, type = null, default = null) }
			checkBody(declaration.line, function, parameters, declaration.body.orEmpty(), declaration.hasSyntaxError)
		}
		// 後で除くかもしれない間違いだけでは、宣言に間違いがあるとは決められない。
		if (symbol.receiver != null && scope.fixedErrorCount > errorCount) symbol.hasInvalidDeclaration = true
		return functions
	}

	/** コンパイラが中身を作る [generated] の関数。 */
	private fun createGenerated(generated: GeneratedFunction): CheckedFunction? {
		val line = scope.script.script.classDeclaration?.line ?: return null
		enter(generated.function.kind, isInClass = true)
		val self = self
		function = generated.function
		val parameters = generated.function.parameters.map { locals.add(it.type ?: Type.UNKNOWN, isReadOnly = true) }
		val statements = if (self == null) createEntrySearch(line, parameters.single()) else when (generated.kind) {
			GeneratedKind.VALUE_OF, GeneratedKind.BY_ORDINAL -> error("${generated.kind} is not static")
			GeneratedKind.GETTER -> {
				val field = generated.field ?: return null
				listOf(returnValue(CheckedExpression.Field(line, CheckedExpression.Variable(line, self), field)))
			}
			GeneratedKind.EQUALS -> createEquals(line, self, parameters.single())
			GeneratedKind.HASH -> createHash(line, self)
			GeneratedKind.TO_STRING -> {
				val name = declarations.enumFields.firstOrNull()
				val text = name?.let { CheckedExpression.Field(line, CheckedExpression.Variable(line, self), it) } ?: createDataText(line, self)
				listOf(returnValue(text))
			}
			GeneratedKind.COPY -> {
				val (_, constructor) = declarations.constructors.single()
				listOf(returnValue(CheckedExpression.New(line, constructor, parameters.map { CheckedExpression.Variable(line, it) })))
			}
		}
		return CheckedFunction(line, generated.function, listOfNotNull(self) + parameters, statements, locals)
	}

	/** 名前か番号が [key] と同じ列挙型の要素を返す処理。無ければ null を返す。 */
	private fun createEntrySearch(line: Int, key: LocalVariable): List<CheckedStatement> {
		val type = Type.Reference(scope.file, isNullable = true)
		val searches = declarations.fields.map { it.symbol }.filter { it.isEnumEntry }.mapIndexed { ordinal, entry ->
			val entryKey = CheckedExpression.Constant(line, key.type, if (key.type == Type.STRING) entry.name else ordinal)
			val isFound = calculate(line, BinaryOperator.EQUAL, CheckedExpression.Variable(line, key), entryKey)
			val found = returnValue(CheckedExpression.Field(line, receiver = null, entry).convertTo(type))
			CheckedStatement.If(line, listOf(CheckedBranch(isFound, listOf(found))))
		}
		return searches + returnValue(CheckedExpression.Null(line).convertTo(type))
	}

	private fun returnValue(value: CheckedExpression) = CheckedStatement.Return(value.line, listOf(value))

	/** [other] が同じデータクラスで、すべての定義フィールドが `==` で等しいかを返す処理。 */
	private fun createEquals(line: Int, self: LocalVariable, other: LocalVariable): List<CheckedStatement> {
		val type = Type.Reference(scope.file)
		val otherValue = CheckedExpression.Variable(line, other)
		val same = locals.add(type, isReadOnly = true)
		fun returnBool(value: Boolean) = returnValue(CheckedExpression.Constant(line, Type.BOOL, value))
		fun returnFalseIf(condition: CheckedExpression) =
			CheckedStatement.If(line, listOf(CheckedBranch(condition, listOf(returnBool(false)))))

		val isOtherClass = calculate(line, UnaryOperator.NOT, CheckedExpression.Is(line, otherValue, type))
		val cast = CheckedStatement.Evaluate(line, CheckedExpression.Assign(line, same, CheckedExpression.Cast(line, type, otherValue)))
		val comparisons = scope.file.components.map { field ->
			val (left, right) = listOf(self, same).map { CheckedExpression.Field(line, CheckedExpression.Variable(line, it), field) }
			returnFalseIf(calculate(line, BinaryOperator.NOT_EQUAL, left, right))
		}
		return listOf(returnFalseIf(isOtherClass), cast) + comparisons + returnBool(true)
	}

	/** `val` の定義フィールドのハッシュ値を、書かれた順に合わせて返す処理。 */
	private fun createHash(line: Int, self: LocalVariable): List<CheckedStatement> {
		fun constant(value: Int) = CheckedExpression.Constant(line, Type.INT, value)
		val variable = locals.add(Type.INT, isReadOnly = false)
		val result = CheckedExpression.Variable(line, variable)
		fun assign(value: CheckedExpression) = CheckedStatement.Evaluate(line, CheckedExpression.Assign(line, variable, value))

		val steps = scope.file.components.filter { it.isReadOnly }.map { field ->
			val value = CheckedExpression.Field(line, CheckedExpression.Variable(line, self), field)
			val hash = if (field.type.isObject) callObjectFunction(line, HASH, value) else CheckedExpression.Hash(line, value)
			val term = if (field.type.isNullable) CheckedExpression.Conditional(line, CheckedExpression.IsNull(line, value), constant(0), hash) else hash
			assign(calculate(line, BinaryOperator.ADD, calculate(line, BinaryOperator.MULTIPLY, result, constant(HASH_FACTOR)), term))
		}
		return listOf(assign(constant(0))) + steps + returnValue(result)
	}

	/** `Log(message=abc, type=ERROR)` のように、クラス名と定義フィールドの値を並べた文字列。 */
	private fun createDataText(line: Int, self: LocalVariable): CheckedExpression {
		fun constant(text: String) = CheckedExpression.Constant(line, Type.STRING, text)
		val values = scope.file.components.flatMapIndexed { index, field ->
			val value = CheckedExpression.Field(line, CheckedExpression.Variable(line, self), field)
			val text = convertToText(value)
			val name = constant(if (index == 0) "${field.name}=" else ", ${field.name}=")
			listOf(name, if (field.type.isNullable) CheckedExpression.Conditional(line, CheckedExpression.IsNull(line, value), constant("null"), text) else text)
		}
		return CheckedExpression.Template(line, listOf(constant("${scope.file.shortName}(")) + values + constant(")"))
	}

	/** 親クラスのコンストラクターの呼び出し、フィールドの初期値、コンストラクター [checked] を調べる。[declaration] は、書かれていなければ null。 */
	private fun checkConstructor(declaration: ConstructorDeclaration?, checked: Function): List<CheckedFunction> {
		val line = declaration?.line ?: scope.script.script.classDeclaration?.line ?: 1
		val declarations = declaration?.parameters.orEmpty()
		val defaults = checkDefaults(declarations, checked, isInClass = true)
		enter(checked.kind, isInClass = true)
		val self = self ?: return defaults
		function = checked
		val enumFields = this.declarations.enumFields
		val enumParameters = enumFields.map { locals.add(it.type, isReadOnly = true) }
		val enumValues = enumFields.zip(enumParameters) { field, parameter ->
			assignField(line, self, field, CheckedExpression.Variable(line, parameter))
		}
		val instanceFields = this.declarations.fields.filterNot { it.symbol.isStatic }
		// 初期値の中では、コンストラクターの引数を使えない。
		val initializers = instanceFields.mapNotNull { (declaration, field) ->
			declaration.value?.let { assignField(declaration.line, self, field, checkFieldValue(declaration, field, it)) }
		}
		parameters = addParameters(declarations, checked)
		val extraParameters = checked.parameters.drop(enumParameters.size + parameters.size).map { locals.add(Type.INT, isReadOnly = true) }
		val body = declaration?.body.orEmpty()
		val errorCount = scope.errors.size
		val superCall = ((body.firstOrNull() as? Statement.Evaluate)?.expression as? Expression.SuperCall)?.takeIf { it.name == null }
		val checkedCall = superCall?.let { checkSuperConstructor(it.line, it.arguments, self) }
		val checkedBody = checkBlock(if (superCall == null) body else body.drop(1))
		// 別の行か、読み取れなかった行に、`super(...)` が書かれているかもしれない。
		val isMisplaced = scope.errors.drop(errorCount).any { it.kind == ErrorKind.MISPLACED_SUPER_CALL }
		val isOmitted = superCall == null && !isMisplaced && declaration?.hasSyntaxError != true
		val parentCall = if (isOmitted) createSuperCall(line, self) else checkedCall
		val statements = enumValues + listOfNotNull(parentCall) + initializers + checkedBody

		// 名前か型に間違いのあるフィールドは、代入されていても見つけられない。
		val stored = instanceFields.filter { (_, field) ->
			field.isStored && field.type != Type.UNKNOWN && scope.file.fields[field.name] == field
		}
		val required = stored.filter { it.declaration.value == null }.associate { it.symbol to (declaration?.line ?: it.declaration.line) }
		val fields = ConstructorFields(self, stored.map { it.symbol }, required, firstIndex = locals.variableCount)
		val assignmentChecker = AssignmentChecker(::report, fields)
		assignmentChecker.checkBlock(statements)
		if (declaration?.hasSyntaxError != true) assignmentChecker.checkMissingFields()

		val allParameters = listOf(self) + enumParameters + parameters + extraParameters
		return defaults + CheckedFunction(line, checked, allParameters, clearTexts(line, self, instanceFields) + statements, locals)
	}

	/** データクラスの定義フィールドに引数の値を入れ、`init:` を実行するコンストラクター [checked] を作り、デフォルト値と `init:` の中身を調べる。 */
	private fun checkDataConstructor(checked: Function): List<CheckedFunction> {
		val definition = scope.script.script.classDeclaration ?: return emptyList()
		val line = definition.line
		val defaults = checkDefaults(definition.components.map { it.toParameter() }, checked, isInClass = true)
		enter(checked.kind, isInClass = true)
		val self = self ?: return defaults
		val parameters = checked.parameters.map { locals.add(it.type ?: Type.UNKNOWN, isReadOnly = true) }
		val statements = scope.file.components.zip(parameters) { field, parameter ->
			assignField(line, self, field, CheckedExpression.Variable(line, parameter))
		}
		val init = declarations.init
		val initCall = init?.let { CheckedStatement.Evaluate(line, CheckedExpression.Call(line, it, listOf(CheckedExpression.Variable(line, self)))) }
		val constructor = CheckedFunction(line, checked, listOf(self) + parameters, statements + listOfNotNull(initCall), locals)
		return defaults + constructor + listOfNotNull(checkInit(definition.init, init))
	}

	/** `init:` の [declaration] を、関数 [checked] として調べる。無ければ、どちらも null。 */
	private fun checkInit(declaration: InitDeclaration?, checked: Function?): CheckedFunction? {
		if (declaration == null || checked == null) return null
		enter(checked.kind, isInClass = true)
		return checkBody(declaration.line, checked, emptyList(), declaration.body, declaration.hasSyntaxError)
	}

	/** [line] の行に書かれた、引数が [arguments] の `super(...)`。[OBJECT_CLASS] のコンストラクターには処理が無いので、呼び出さずに null を返す。 */
	private fun checkSuperConstructor(line: Int, arguments: List<Argument>, self: LocalVariable): CheckedStatement? {
		val parent = scope.file.parent
		val hasNoProcess = parent == scope.objectClass || parent == null && !scope.file.hasUnknownParent
		if (hasNoProcess && arguments.isEmpty()) return null
		val call = Expression.Call(line, "super", arguments)
		// 親クラスのフィールドにもまだ値が入っていないので、引数では `this` を使えない。
		this.self = null
		val constructors = parent?.constructors
		val checked = when {
			constructors != null -> selectCall(call, constructors) { constructor, operands ->
				checkArguments(call, constructor.writtenParameters, operands = operands) {
					val instance = CheckedExpression.Variable(line, self)
					CheckedExpression.Call(line, constructor, listOf(instance) + fillExtraParameters(line, constructor, it))
				}
			}
			parent == null && !scope.file.hasUnknownParent -> checkArguments(call, emptyList()) { CheckedExpression.Invalid(line, it) }
			else -> CheckedExpression.Invalid(line, checkUnknownArguments(call))
		}
		this.self = self
		return CheckedStatement.Evaluate(line, checked)
	}

	/** 省略された `super(...)`。[line] は、コンストラクターの行。引数なしで呼び出せなければ報告する。 */
	private fun createSuperCall(line: Int, self: LocalVariable): CheckedStatement? {
		val parent = scope.file.parent
		val constructors = parent?.constructors
		val canOmit = constructors == null || constructors.any { constructor -> constructor.writtenParameters.all { it.default != null } }
		if (canOmit) return checkSuperConstructor(line, emptyList(), self)
		report(line, ErrorKind.MISSING_SUPER_CALL, parent.name)
		return null
	}

	/** [self] は、`static` 変数では null。 */
	private fun assignField(line: Int, self: LocalVariable?, field: FieldSymbol, value: CheckedExpression) =
		CheckedStatement.Evaluate(line, CheckedExpression.AssignField(line, self?.let { CheckedExpression.Variable(line, it) }, field, value))

	/** [declarations] に書かれた [function] の引数を、読み取り専用の変数として使えるようにする。 */
	private fun addParameters(
		declarations: List<Parameter>,
		function: Function,
	): List<LocalVariable> = declarations.zip(function.writtenParameters) { declaration, parameter ->
		val isDuplicate = parameter.name in variables || parameter.name in constants
		if (isDuplicate) report(declaration.line, ErrorKind.DUPLICATE_VARIABLE, parameter.name)
		constants -= parameter.name
		val variable = locals.add(parameter.type?.takeUnless { isDuplicate } ?: Type.UNKNOWN, isReadOnly = true)
		variables[parameter.name] = variable
		variable
	}

	/**
	 * [declarations] に書かれた [function] のデフォルト値を、1 つずつ別の関数として調べる。[isInClass] は、クラスの中に書かれていれば true。
	 *
	 * 呼び出し元に式を展開すると、デフォルト値の中の呼び出しがさらにデフォルト値を使うときに、コードの量が際限なく増える。
	 */
	private fun checkDefaults(declarations: List<Parameter>, function: Function, isInClass: Boolean): List<CheckedFunction> {
		enter(FunctionKind.STATIC, isInClass)
		unusableParameters = declarations.map { it.name }.toSet()
		val defaults = declarations.zip(function.writtenParameters).mapNotNull { (declaration, parameter) ->
			val expression = declaration.default ?: return@mapNotNull null
			val default = parameter.default ?: return@mapNotNull null
			locals = Locals()
			val value = checkValue(expression, parameter.type)
			val statement = CheckedStatement.Return(expression.line, listOf(value))
			CheckedFunction(expression.line, default, emptyList(), listOf(statement), locals, source = function)
		}
		unusableParameters = emptySet()
		return defaults
	}

	/** [statements] を調べ、その中で宣言された変数と定数を、使えない状態に戻す。 */
	private fun checkBlock(statements: List<Statement>): List<CheckedStatement> =
		inNewScope { statements.mapNotNull { checkStatement(it) } }

	/** [check] の中で宣言された変数と定数を、終わった後に、使えない状態に戻す。 */
	private inline fun <T> inNewScope(check: () -> T): T {
		val outerVariables = variables
		val outerConstants = constants
		variables = outerVariables.toMutableMap()
		constants = outerConstants.toMutableMap()
		return check().also {
			variables = outerVariables
			constants = outerConstants
		}
	}

	private fun checkStatement(statement: Statement): CheckedStatement? = when (statement) {
		is Statement.Command -> checkCommand(statement)
		is Statement.Evaluate -> {
			val checked = when (val expression = statement.expression) {
				is Expression.Assign -> checkAssign(expression, isValueUsed = false)
				is Expression.Increment -> checkIncrement(expression, isValueUsed = false)
				else -> checkExpression(expression, canBeMissing = true)
			}
			CheckedStatement.Evaluate(statement.line, checked)
		}
		is Statement.Declare -> checkDeclare(statement)
		is Statement.Receive -> checkReceive(statement)
		is Statement.Destructure -> checkDestructure(statement)
		is Statement.If -> {
			var end = flow.unreachable
			val branches = statement.branches.map { branch ->
				val condition = branch.condition?.let { checkBoolean(it) }
				if (condition != null) flow = condition.whenTrue
				val body = checkBlock(branch.body)
				end = end or flow
				flow = condition?.whenFalse ?: flow.unreachable
				CheckedBranch(condition?.value, body)
			}
			flow = end or flow
			CheckedStatement.If(statement.line, branches)
		}
		is Statement.When -> {
			val hasElse = statement.cases.any { it.values == null }
			CheckedStatement.When(statement.line, checkSelection(statement.subject, statement.cases, isExhaustive = hasElse) { checkBlock(it) })
		}
		is Statement.While -> checkWhile(statement)
		is Statement.SourceBlock -> checkSourceBlock(statement)
		is Statement.Jump -> checkJump(statement)
		is Statement.Return -> {
			val values = checkReturnValues(statement)
			flow = flow.unreachable
			if (loopCountOutsideFinally != null) {
				reportLeavingFinally(statement.line, "return", values)
			} else {
				CheckedStatement.Return(statement.line, values, if (returnsThroughFinally) saveResults() else null)
			}
		}
		is Statement.Try -> checkTry(statement)
		is Statement.Throw -> {
			val value = checkValue(statement.value, Type.Reference(scope.exceptionClass))
			flow = flow.unreachable
			CheckedStatement.Throw(statement.line, value)
		}
		is Statement.Pass -> null
		is Statement.InvalidDeclare -> {
			for (name in statement.names) addUnknownVariable(name)
			null
		}
		is Statement.Invalid -> {
			// 確認が書かれていたかもしれない。
			for (variable in variables.values) {
				if (variable.type.isNullable && variable !in flow.types) flow = flow.narrow(variable, Type.UNKNOWN)
			}
			unreadable(statement.line)
		}
	}

	/** 代入や `break` が書かれていたかもしれない、間違いのある文。 */
	private fun unreadable(line: Int) = CheckedStatement.Evaluate(line, CheckedExpression.Invalid(line, parts = null))

	private fun checkWhile(statement: Statement.While): CheckedStatement {
		val line = statement.line
		for (label in statement.labels) {
			if (loops.any { label in it.labels }) report(line, ErrorKind.DUPLICATE_LABEL, label)
		}
		// 中で代入される変数は、2 回目以降の実行では、確認した値と違うかもしれない。
		flow -= findAssigned {
			add(statement.condition)
			addAll(statement.body)
		}
		val condition = statement.condition?.let { checkBoolean(it) } ?: Condition(CheckedExpression.Invalid(line), flow, flow)
		val value = condition.value
		val loop = Loop(statement.labels)
		loops += loop
		flow = condition.whenTrue
		val body = checkBlock(statement.body)
		loops.removeLast()
		val isEndless = value is CheckedExpression.Constant && value.value == true
		val end = if (isEndless) condition.whenFalse.unreachable else condition.whenFalse
		flow = breakFlows[loop]?.let { end or it } ?: end
		return CheckedStatement.While(line, loop, value, body)
	}

	/** [collect] で集めた名前のうち、今の場所で型を絞り込んでいる変数。 */
	private inline fun findAssigned(collect: AssignedNames.() -> Unit): Set<LocalVariable> {
		if (flow.types.isEmpty()) return emptySet()
		return AssignedNames().apply(collect).variables
	}

	/** 集めた名前の変数のうち、代入できるもの。`a += b` は、`val` の変数に対しては、代入せずに関数を実行する。 */
	private val AssignedNames.variables: Set<LocalVariable>
		get() = names.mapNotNull { this@Checker.variables[it] }.filterNot { it.isFixed }.toSet()

	private fun checkSourceBlock(statement: Statement.SourceBlock): CheckedStatement {
		val line = statement.line
		val parts = statement.modifiers.flatMapIndexed { index, modifier ->
			val argument = checkValue(modifier.argument, Type.STRING)
			val constant = evaluateOrNull(argument)
			if (constant != null) {
				host.findModifierError("${modifier.keyword} ${constant.value}")
					?.let { report(constant.line, ErrorKind.INVALID_MODIFIER, it) }
			}
			val separator = if (index == 0) "" else " "
			val keyword = CheckedExpression.Constant(modifier.line, Type.STRING, "$separator${modifier.keyword} ")
			listOf(keyword, constant ?: argument)
		}
		val modifiers = foldConstants(CheckedExpression.Template(line, parts))
		val loop = Loop(emptyList())
		loops += loop
		// 1 回も実行しないことも、2 回以上実行することもある。
		flow -= findAssigned { addAll(statement.body) }
		val end = flow
		val body = checkBlock(statement.body)
		flow = end
		loops.removeLast()
		return CheckedStatement.SourceBlock(line, loop, modifiers, locals.commandText, body)
	}

	private fun checkJump(statement: Statement.Jump): CheckedStatement {
		val label = statement.label
		val index = loops.indexOfLast { label == null || label in it.labels }
		val loop = loops.getOrNull(index)
		if (loop != null && index < (loopCountOutsideFinally ?: 0)) {
			flow = flow.unreachable
			return reportLeavingFinally(statement.line, statement.kind.keyword)
		}
		if (loop != null && statement.kind == JumpKind.BREAK) addBreak(loop, flow)
		flow = flow.unreachable
		when {
			loop != null -> return CheckedStatement.Jump(statement.line, statement.kind, loop)
			label == null || loops.isEmpty() -> report(statement.line, ErrorKind.JUMP_OUTSIDE_LOOP, statement.kind.keyword)
			else -> report(statement.line, ErrorKind.UNKNOWN_LABEL, label)
		}
		return unreadable(statement.line)
	}

	/** [state] の場所から、[loop] を `break` で抜けることを記録する。 */
	private fun addBreak(loop: Loop, state: Flow) {
		breakFlows[loop] = breakFlows[loop]?.let { it or state } ?: state
	}

	/**
	 * `finally` の外へ抜ける [keyword] の行を報告する。[values] は、抜ける前に計算する値。
	 *
	 * 余計なエラーを出さないように、行き先には進まず、後の行にも進まないものとして扱う。
	 */
	private fun reportLeavingFinally(line: Int, keyword: String, values: List<CheckedExpression> = emptyList()): CheckedStatement {
		report(line, ErrorKind.JUMP_OUT_OF_FINALLY, keyword)
		return CheckedStatement.Throw(line, CheckedExpression.Invalid(line, values))
	}

	/** [savedResults] を、まだ無ければ作って返す。 */
	private fun saveResults(): List<LocalVariable> {
		val types = function?.returnTypes ?: listOf(Type.INT)
		return savedResults ?: types.map { locals.add(it, isReadOnly = false) }.also { savedResults = it }
	}

	private fun checkTry(statement: Statement.Try): CheckedStatement {
		val finallyBody = statement.finallyBody
		val outerReturnsThroughFinally = returnsThroughFinally
		val outerBreakFlows = breakFlows
		if (finallyBody != null) {
			returnsThroughFinally = true
			breakFlows = mutableMapOf()
		}
		// `finally` へは、`try` と `catch` の途中のどこからでも進むことがある。
		val finallyStart = flow - findAssigned {
			addAll(statement.body)
			for (clause in statement.catches) addAll(clause.body)
		}
		// `try` の途中のどこからでも、`catch` へ進むことがある。
		val start = flow - findAssigned { addAll(statement.body) }
		val body = checkBlock(statement.body)
		var end = flow
		val caughtTypes = mutableListOf<Type.Reference>()
		val catches = statement.catches.map { clause ->
			flow = start
			checkCatch(clause, caughtTypes).also { end = end or flow }
		}
		returnsThroughFinally = outerReturnsThroughFinally
		val innerBreakFlows = breakFlows
		breakFlows = outerBreakFlows
		val checkedFinally = finallyBody?.let {
			flow = finallyStart
			val checked = checkFinally(it)
			val assigned = AssignedNames().apply { addAll(it) }.variables
			// `finally` の終わりに到達しなければ、抜けた先へも進まない。
			val isEndReached = flow.isReachable
			fun afterFinally(state: Flow) = (state - assigned).let { after -> if (isEndReached) after else after.unreachable }
			for ((loop, state) in innerBreakFlows) addBreak(loop, afterFinally(state))
			end = afterFinally(end)
			checked
		}
		flow = end
		return CheckedStatement.Try(
			statement.line, body, catches, checkedFinally,
			caught = locals.add(Type.NULL, isReadOnly = false),
			origin = locals.add(Type.NULL, isReadOnly = false),
			exit = if (finallyBody == null) null else locals.add(Type.INT, isReadOnly = false),
		)
	}

	private fun checkFinally(body: List<Statement>): List<CheckedStatement> {
		val outerLoopCount = loopCountOutsideFinally
		loopCountOutsideFinally = loops.size
		return checkBlock(body).also { loopCountOutsideFinally = outerLoopCount }
	}

	/** [clause] を調べ、その型を [caughtTypes] に加える。[caughtTypes] は、同じ `try` 文の前の `catch` の型。 */
	private fun checkCatch(clause: CatchClause, caughtTypes: MutableList<Type.Reference>): CheckedCatch {
		val line = clause.line
		val type = scope.resolveType(clause.type)
		val caughtType = (type as? Type.Reference)?.takeIf { !it.isNullable && it.symbol.isException }
		if (caughtType != null) {
			val previous = caughtTypes.find { caughtType.symbol isChildOf it.symbol }
			if (previous != null) report(line, ErrorKind.UNREACHABLE_CATCH, caughtType.sourceName, previous.sourceName)
			caughtTypes += caughtType
		} else if (type != Type.UNKNOWN) {
			report(line, ErrorKind.INVALID_CATCH_TYPE, type.sourceName)
		}

		val variable = locals.add(caughtType ?: Type.UNKNOWN, isReadOnly = true)
		val outerParameters = parameters
		// 引数と同じように、代入できない。
		parameters = parameters + variable
		val body = inNewScope {
			for (name in clause.names) {
				val isDuplicate = name in variables || name in constants
				// 行に間違いがあれば、変数の名前とは限らない。
				if (isDuplicate && clause.type != null) report(line, ErrorKind.DUPLICATE_VARIABLE, name)
				if (isDuplicate || clause.type == null) addUnknownVariable(name) else variables[name] = variable
			}
			checkBlock(clause.body)
		}
		parameters = outerParameters
		return CheckedCatch(variable, body)
	}

	private fun checkReturnValues(statement: Statement.Return): List<CheckedExpression> {
		val line = statement.line
		val expressions = statement.values
		val function = function
		if (function == null) {
			val value = expressions.firstOrNull() ?: return listOf(defaultResult(line))
			if (expressions.size == 1) return listOf(checkValue(value, Type.INT))
			report(line, ErrorKind.TOO_MANY_SCRIPT_RESULTS, "${expressions.size}")
			return expressions.map { checkValue(it, Type.UNKNOWN) }
		}

		val types = function.returnTypes
		if (Type.UNKNOWN in types) return expressions.map { checkValue(it, Type.UNKNOWN) }
		if (expressions.size == types.size) return expressions.zip(types) { value, type -> checkValue(value, type) }

		// どの戻り値のつもりか分からないので、型は調べない。
		val values = expressions.map { checkExpression(it, Type.UNKNOWN) }
		val multiple = values.find { it.type == Type.MULTIPLE }
		if (multiple != null && types.isNotEmpty()) {
			// 数が違う原因は、複数の戻り値をそのまま返そうとしたことにある。
			report(multiple.line, ErrorKind.MULTIPLE_RETURN_VALUES, "${multiple.valueTypes.size}")
		} else if (expressions.none { value -> value is Expression.When && value.cases.any { it.content == null } }) {
			// `when` に読み取れない値があれば、複数の値を選ぼうとしたのかもしれない。
			report(line, ErrorKind.WRONG_RETURN_COUNT, function.sourceName, "${types.size}", "${values.size}")
		}
		return values
	}

	/** トップレベルの `return` で、省略した値。 */
	private fun defaultResult(line: Int) = CheckedExpression.Constant(line, Type.INT, DEFAULT_RESULT)

	private fun checkCommand(statement: Statement.Command): CheckedStatement {
		val line = statement.line
		val command = foldConstants(checkExpression(statement.command))
		if (command is CheckedExpression.Constant) {
			val text = toText(command.value)
			if (text.substringBefore(' ') !in externalCommands) {
				host.findCommandError(text)?.let { report(line, ErrorKind.INVALID_COMMAND, it) }
			}
		} else if (command is CheckedExpression.Template) {
			val leading = command.parts.takeWhile { it is CheckedExpression.Constant }
			val start = leading.filterIsInstance<CheckedExpression.Constant>().joinToString("") { toText(it.value) }
			val head = start.substringBefore(' ')
			// 直後に値が埋め込まれていれば、語の一部しか分からない。コマンドの名前に使わない文字があるときだけ調べる。
			val isChecked = head !in externalCommands && (head.length < start.length || !COMMAND_NAME.matches(head))
			if (isChecked && !host.commandExists(head)) report(line, ErrorKind.UNKNOWN_COMMAND, head)
		}
		return CheckedStatement.Command(line, command, locals.commandText)
	}

	/**
	 * [text] に埋め込んだ式のうち、`const` の値として書けるものを計算する。
	 *
	 * 0 での割り算のように計算できない式は、実行時に例外にするため、そのまま残す。
	 */
	private fun foldConstants(text: CheckedExpression): CheckedExpression {
		if (text !is CheckedExpression.Template) return text

		val folded = CheckedExpression.Template(text.line, text.parts.map { evaluateOrNull(it) ?: it })
		return evaluateOrNull(folded) ?: folded
	}

	private fun evaluateOrNull(expression: CheckedExpression): CheckedExpression.Constant? = try {
		commandEvaluator.evaluate(expression)?.let { CheckedExpression.Constant(expression.line, expression.type, it) }
	} catch (_: ConstantException) {
		null
	}

	private fun checkDeclare(statement: Statement.Declare): CheckedStatement? {
		val line = statement.line
		val name = statement.name
		val declaredType = statement.type?.let(scope::resolveType)
		val value = statement.value?.let { checkValue(it, declaredType) }
		val isConstant = statement.kind == DeclarationKind.CONST
		// 型に間違いがあれば、値の型も決められない。
		val constant = if (isConstant && declaredType != Type.UNKNOWN) value?.let { checkConstant(it) } else null
		if (name in variables || name in constants) {
			report(line, ErrorKind.DUPLICATE_VARIABLE, name)
			addUnknownVariable(name)
			// 宣言済みの変数への代入のつもりだったかもしれない。
			return unreadable(line)
		}
		if (constant != null) {
			constants[name] = constant
			return null
		}
		if (isConstant) {
			addUnknownVariable(name)
			return CheckedStatement.InvalidConstant(line, value ?: CheckedExpression.Invalid(line))
		}
		val type = declaredType ?: value?.type ?: Type.UNKNOWN
		if (type == Type.NULL) {
			report(line, ErrorKind.UNKNOWN_NULL_TYPE, name)
			addUnknownVariable(name)
			return CheckedStatement.Evaluate(line, CheckedExpression.Invalid(line, listOfNotNull(value)))
		}
		val variable = locals.add(type, isReadOnly = statement.kind == DeclarationKind.VAL, hasInitialValue = value != null)
		variables[name] = variable
		return if (value == null) {
			CheckedStatement.Declare(line, name, variable)
		} else {
			CheckedStatement.Evaluate(line, CheckedExpression.Assign(line, variable, value))
		}
	}

	private fun checkReceive(statement: Statement.Receive): CheckedStatement {
		val line = statement.line
		val names = statement.names
		val errorCount = scope.errors.size
		val value = checkExpression(statement.value)
		val types = value.valueTypes
		val canBeNull = value is CheckedExpression.SafeAccess && value.type == Type.MULTIPLE
		if (value.type == Type.NONE) {
			report(value.line, ErrorKind.NO_RETURN_VALUE)
		} else if (canBeNull) {
			// 複数の値に、null のときの値を書く方法は無い。
			report(value.line, ErrorKind.NULLABLE_VALUE, value.receiver.type.withNull.sourceName)
		} else if (value.type != Type.UNKNOWN && types.size != names.size && scope.errors.size == errorCount) {
			// 式に間違いがあれば、直すと値の数も変わるかもしれない。
			if (value.type.dataClass != null) {
				report(line, ErrorKind.MISSING_DESTRUCTURE_PARENTHESES, value.type.sourceName)
			} else {
				report(line, ErrorKind.WRONG_VARIABLE_COUNT, "${types.size}", "${names.size}")
			}
		}

		val hasTypes = value.type == Type.MULTIPLE && types.size == names.size && !canBeNull
		val declared = declareVariables(line, names, statement.kind, types.takeIf { hasTypes })
		return when {
			// 宣言済みの変数への代入のつもりだったかもしれない。
			declared == null -> unreadable(line)
			!hasTypes -> CheckedStatement.Evaluate(line, CheckedExpression.Invalid(line, listOf(value)))
			else -> CheckedStatement.Receive(line, value, declared)
		}
	}

	private fun checkDestructure(statement: Statement.Destructure): CheckedStatement {
		val line = statement.line
		val names = statement.names
		val errorCount = scope.errors.size
		val value = checkOperand(statement.value)
		val type = value.type
		val symbol = type.dataClass
		val components = symbol?.components.orEmpty()
		// 定義に構文エラーがあれば、定義フィールドがすべて分かるとは限らない。
		val isKnown = type != Type.UNKNOWN && symbol?.isUnreadable != true
		// 式に間違いがあれば、直すと値の型も変わるかもしれない。
		if (isKnown && scope.errors.size == errorCount) {
			when {
				symbol == null -> report(value.line, ErrorKind.NOT_DESTRUCTURABLE, type.sourceName)
				type.isNullable -> report(value.line, ErrorKind.NULLABLE_VALUE, type.sourceName)
				components.size != names.size -> report(line, ErrorKind.WRONG_VARIABLE_COUNT, "${components.size}", "${names.size}")
			}
		}

		val hasTypes = isKnown && !type.isNullable && components.size == names.size
		val declared = declareVariables(line, names, statement.kind, components.map { it.type }.takeIf { hasTypes })
		// 宣言済みの変数への代入のつもりだったかもしれない。
		if (declared == null) return unreadable(line)
		if (!hasTypes) return CheckedStatement.Evaluate(line, CheckedExpression.Invalid(line, listOf(value)))

		val source = locals.add(type, isReadOnly = true)
		val instance = CheckedExpression.Variable(value.line, source)
		val assignments = components.zip(declared).mapNotNull { (field, variable) ->
			variable?.let { CheckedExpression.Assign(line, it, CheckedExpression.Field(line, instance, field)) }
		}
		val steps = listOf(CheckedExpression.Assign(value.line, source, value)) + assignments
		return CheckedStatement.Evaluate(line, CheckedExpression.WithTemporaries(line, steps, instance))
	}

	/** データクラスの型なら、そのクラス。ほかの型では null。 */
	private val Type.dataClass: ClassSymbol?
		get() = (this as? Type.Reference)?.symbol?.takeIf { it.kind == ClassKind.DATA }

	/**
	 * [names] の変数を、順に [types] の型で宣言する。null の名前には、変数を作らない。
	 *
	 * [types] が null なら、型の分からない変数として宣言し、結果には含めない。宣言済みの名前があれば、報告して null を返す。
	 */
	private fun declareVariables(line: Int, names: List<String?>, kind: DeclarationKind, types: List<Type>?): List<LocalVariable?>? {
		var hasDuplicate = false
		val declared = names.mapIndexed { index, name ->
			if (name == null) return@mapIndexed null
			val isDuplicate = name in variables || name in constants
			if (isDuplicate) report(line, ErrorKind.DUPLICATE_VARIABLE, name)
			hasDuplicate = hasDuplicate || isDuplicate
			if (isDuplicate || types == null) {
				addUnknownVariable(name)
				return@mapIndexed null
			}
			locals.add(types[index], isReadOnly = kind == DeclarationKind.VAL).also { variables[name] = it }
		}
		return declared.takeUnless { hasDuplicate }
	}

	/** 定数の値 [value] を計算する。計算できなければ null。 */
	private fun checkConstant(value: CheckedExpression): CheckedExpression.Constant? {
		val result = try {
			scope.constantEvaluator.evaluate(value)
		} catch (e: ConstantException) {
			report(e.line, e.kind, *e.args)
			null
		}
		return result?.let { CheckedExpression.Constant(value.line, value.type, it) }
	}

	/** 宣言に間違いがある変数か定数を、どの型としても読み書きできるようにする。 */
	private fun addUnknownVariable(name: String) {
		constants -= name
		variables[name] = locals.add(Type.UNKNOWN, isReadOnly = false)
	}

	private fun findVariable(line: Int, name: String): LocalVariable? {
		val variable = variables[name]
		if (variable != null) return variable
		if (name in unusableParameters) {
			report(line, ErrorKind.PARAMETER_IN_DEFAULT_VALUE, name)
			return null
		}

		val topLevelVariable = topLevelVariables[name]
		// 間違いのある宣言は、関数の中でも使える定数のつもりだったかもしれない。
		// トップレベルの変数の番号は、この関数の変数の番号と重なるので、そのままでは返さない。
		if (topLevelVariable?.type == Type.UNKNOWN || topLevelVariable == null && isUnknownInherited) return locals.add(Type.UNKNOWN, isReadOnly = false)
		report(line, if (topLevelVariable == null) ErrorKind.UNKNOWN_VARIABLE else ErrorKind.TOP_LEVEL_VARIABLE, name)
		return null
	}

	/** ここで名前だけで書いた、見つからないメンバーが、間違いのある親クラスのものかもしれないか。 */
	private val isUnknownInherited: Boolean
		get() = isInClass && scope.file.hasUnknownInheritance

	/**
	 * 名前だけで書いた [name] が表すかもしれない、自分のクラスのフィールドと定数。変数かトップレベルの定数があるか、メンバーが無ければ空。
	 *
	 * [self] が null のときのフィールドのように、使えないものも返す。クラスの外では、同じ名前のトップレベルの変数を優先する。`get` と `set` の中の `field` は含まない。
	 */
	private fun findOwnMembers(name: String): List<MemberSymbol> {
		if (name in variables || name in constants || name in unusableParameters || !isInClass && name in topLevelVariables) return emptyList()
		val members = scope.file.findMembers(name)
		return if (findUnevaluatedConstant(name) == null) members else members.filter(::isInherited)
	}

	/** [name] が表すかもしれない [members] が 2 つ以上あれば、報告して true を返す。 */
	private fun reportAmbiguous(line: Int, name: String, members: List<MemberSymbol>): Boolean {
		if (members.size < 2) return false
		report(line, ErrorKind.AMBIGUOUS_CONSTANT, name, members.joinToString { "${it.owner.name}.$name" })
		return true
	}

	/** [name] が、`get` と `set` の中で、フィールドに保存されている値を表すか。 */
	private fun isStoredValue(name: String): Boolean =
		name == STORED_VALUE_NAME && accessorField != null && name !in variables && name !in constants

	/** インスタンスの中でだけ使える [name] を、ほかの場所で使ったことを報告する。 */
	private fun reportInstanceUse(line: Int, name: String) = report(line, ErrorKind.INSTANCE_IN_STATIC, name)

	/** 名前だけで書いた変数、定数、フィールドの値。 */
	private fun checkName(line: Int, name: String): CheckedExpression {
		constants[name]?.let { return CheckedExpression.Constant(line, it.type, it.value) }
		findMemberByName(line, name)?.let { return readTarget(line, it) }
		findUnevaluatedConstant(name)?.let { return readConstant(line, it) }
		return findVariable(line, name)?.let { CheckedExpression.Variable(line, it, flow.types[it] ?: it.type) } ?: CheckedExpression.Invalid(line)
	}

	/** 名前だけで書いた [name] が表す、フィールドか `static` 変数かクラス定数。どれでもなければ null。ここで使えなければ、報告して [Target.Invalid] を返す。 */
	private fun findMemberByName(line: Int, name: String): Target? {
		val isStoredValue = isStoredValue(name)
		val members = if (isStoredValue) emptyList() else findOwnMembers(name)
		if (reportAmbiguous(line, name, members)) return Target.Invalid
		val member = (if (isStoredValue) accessorField else members.singleOrNull()) ?: return null
		if (isUncertain(scope.file, member.owner, member.access)) return Target.Invalid
		// 間違いのあるトップレベルの宣言は、クラスの中でも使える定数のつもりだったかもしれない。
		if (!canAccess(member.owner, member.access) && topLevelVariables[name]?.type == Type.UNKNOWN) return Target.Invalid
		val self = self
		if (member.isClassMember && !isInClass) {
			if (checkAccess(line, member.owner, name, member.access)) reportMissingClassName(line, name)
			return Target.Invalid
		}
		when (member) {
			is ConstantSymbol -> if (checkAccess(line, member.owner, name, member.access)) return Target.Constant(member)
			is FieldSymbol -> {
				if (isStoredValue) member.isStored = true
				if (member.isStatic) return Target.Field(receiver = null, member, isStoredValue)
				if (self != null) return Target.Field(CheckedExpression.Variable(line, self), member, isStoredValue)
				// 間違いのある宣言は、クラス定数のつもりだったかもしれない。
				if (member.knownType != Type.UNKNOWN) reportInstanceUse(line, name)
			}
		}
		return Target.Invalid
	}

	private fun readConstant(line: Int, constant: ConstantSymbol): CheckedExpression =
		constant.value?.let { CheckedExpression.Constant(line, it.type, it.value) } ?: CheckedExpression.Invalid(line)

	/** 値 [receiver] の、[line] の行に書かれたフィールドか拡張プロパティ [name]。使えなければ、報告済みの場合を除いて報告し、[Target.Invalid] を返す。 */
	private fun findFieldOf(line: Int, receiver: Operand, name: String): Target {
		val type = receiver.type
		val owner = (type as? Type.Reference)?.symbol
		val field = owner?.findField(name)
		val member = field ?: owner?.findMembers(name)?.firstOrNull()
		if (type != Type.UNKNOWN && !type.isNullable && findReadableField(type, name) == null) {
			val selection = selectExtensionProperty(name, type)
			// 分からない親クラスに、優先するフィールドがあるかもしれない。
			if (selection !is PropertySelection.None && owner != null && hasUnknownMembers(owner)) return Target.Invalid
			when (selection) {
				is PropertySelection.Selected -> {
					val property = selection.property
					scope.useFunctionOf(line, property.owner)
					val target = property.receiver ?: error("$name is not an extension property")
					return Target.Field(convertValue(line, readOperand(receiver, target), target), property, isStoredValue = false)
				}
				is PropertySelection.Ambiguous -> {
					val candidates = selection.properties.joinToString { describe(it.owner, "${it.receiver?.sourceName}.$name") }
					report(line, ErrorKind.AMBIGUOUS_EXTENSION_PROPERTY, name, candidates)
					return Target.Invalid
				}
				is PropertySelection.None -> {
					val found = selection.found
					// 使えないメンバーがあれば、同じ名前の宣言に間違いがあるときだけ、その拡張プロパティのつもりだったとみなす。
					if (selection.hasUnknownDeclaration || member == null && found.isUncertain) {
						useUncertainClasses(line, found.uncertainClasses)
						return Target.Invalid
					}
					val hidden = found.properties.firstOrNull()
					if (member == null && hidden != null) {
						if (owner?.hasUnknownMembers != true) checkAccess(line, hidden.owner, name, hidden.access)
						return Target.Invalid
					}
				}
			}
		}

		val value = readOperand(receiver, required = null)
		val symbol = findMemberOwner(line, value) ?: return Target.Invalid
		if (field?.isStatic == false && !isUncertain(symbol, field.owner, field.access)) return Target.Field(value, field, isStoredValue = false)
		if (member != null && isUncertain(symbol, member.owner, member.access)) return Target.Invalid
		if (member == null) {
			reportUnknownMember(line, symbol, name)
		} else if (checkAccess(line, member.owner, name, member.access)) {
			reportStaticThroughInstance(line, member.owner, name)
		}
		return Target.Invalid
	}

	/** [type] の値から、このファイルで読み取れるフィールド [name]。同じ名前の拡張プロパティより優先する。無ければ null。 */
	private fun findReadableField(type: Type, name: String): FieldSymbol? =
		(type as? Type.Reference)?.symbol?.findField(name)?.takeIf { !it.isStatic && canAccess(it.owner, it.access) }

	/** [type] の値から使える拡張プロパティ [name] を選んだ結果。報告はしない。 */
	private fun selectExtensionProperty(name: String, type: Type): PropertySelection {
		val topLevel = declarations.topLevelExtensionProperties
		val visible = scope.findExtensionProperties(name)
		val applicable = (topLevel[name].orEmpty() + visible.properties).filter { type isExtendedBy it.receiver }
		fun isUnknown(properties: Map<String, List<FieldSymbol>?>) = name in properties && properties[name] == null
		val isUnknownHere = isUnknown(topLevel) || isUnknown(scope.file.extensionProperties)
		val none = PropertySelection.None(
			FoundProperties(applicable, visible.isUncertain || isUnknownHere, visible.uncertainClasses),
			hasUnknownDeclaration = isUnknownHere || visible.uncertainClasses.any { isUnknown(it.extensionProperties) },
		)
		// このファイルの、読み取れなかった宣言の方を使うつもりだったかもしれない。
		if (isUnknownHere) return none
		val properties = applicable.filter { canAccess(it.owner, it.access) }
		val candidates = properties.mapNotNull { it.getter }.map { Candidate(it, listOfNotNull(it.receiver)) }
		return when (val result = selectFunction(candidates, listOf(type))) {
			is SelectionResult.Selected -> PropertySelection.Selected(properties.first { it.getter == result.function })
			is SelectionResult.Ambiguous -> PropertySelection.Ambiguous(properties.filter { it.getter in result.functions })
			SelectionResult.None -> none
		}
	}

	/** `instance.名前` の [expression] が表す定義フィールド。使えなければ、報告済みの場合を除いて報告し、[Target.Invalid] を返す。 */
	private fun findComponent(expression: Expression.Member): Target {
		val line = expression.receiver.line
		val name = expression.name
		if (scope.file.kind != ClassKind.DATA || !isInClass) {
			report(line, ErrorKind.INVALID_INSTANCE)
			return Target.Invalid
		}
		val self = self
		if (self == null) {
			reportInstanceUse(line, "instance")
			return Target.Invalid
		}
		// 重複した名前では、`fields` に、型の分からないフィールドが入っている。
		val field = scope.file.fields[name]?.takeIf { scope.file.components.any { component -> component.name == name } }
		if (field != null) return Target.Field(CheckedExpression.Variable(line, self), field, isStoredValue = true)
		reportUnknownMember(expression.line, scope.file, name)
		return Target.Invalid
	}

	/** [receiver] のメンバーを探すクラス。null かもしれない値か、クラスの値ではないものなら、報告済みの場合を除いて報告し、null を返す。 */
	private fun findMemberOwner(line: Int, receiver: CheckedExpression): ClassSymbol? {
		val type = receiver.type
		if (type.isNullable) {
			report(line, ErrorKind.NULLABLE_VALUE, type.sourceName)
			return null
		}
		if (type is Type.Reference) return type.symbol
		if (type != Type.UNKNOWN) report(line, ErrorKind.UNSUPPORTED_SYNTAX, ".")
		return null
	}

	private fun reportUnknownMember(line: Int, symbol: ClassSymbol, name: String) {
		if (!symbol.hasUnknownMembers) report(line, ErrorKind.UNKNOWN_MEMBER, symbol.name, name)
	}

	/** このファイルから、[access] の付いた [owner] のメンバー [name] を使えることを確かめる。使えなければ、報告して false を返す。 */
	private fun checkAccess(line: Int, owner: ClassSymbol, name: String, access: Access): Boolean {
		if (canAccess(owner, access)) return true
		report(line, ErrorKind.INACCESSIBLE_MEMBER, name, access.name.lowercase())
		return false
	}

	private fun canAccess(owner: ClassSymbol, access: Access): Boolean =
		access == Access.PUBLIC || owner == scope.file || access == Access.PROTECTED && scope.file isChildOf owner

	/**
	 * [symbol] から探して見つかった、[access] の付いた [owner] のメンバーが、使うつもりのメンバーとは違うかもしれないか。
	 *
	 * このファイルから使えない継承したメンバーのほかに、間違いがあって分からない、同じ名前のメンバーがあるかもしれない。
	 */
	private fun isUncertain(symbol: ClassSymbol, owner: ClassSymbol, access: Access): Boolean =
		hasUnknownMembers(symbol) && owner != symbol && !canAccess(owner, access)

	/** 間違いがあって、[symbol] のメンバーの名前がすべて分かるとは限らないか。このファイルの読み取れない宣言は、名前が分かる。 */
	private fun hasUnknownMembers(symbol: ClassSymbol): Boolean =
		if (symbol == scope.file) symbol.hasUnknownInheritance else symbol.hasUnknownMembers

	private fun readField(line: Int, target: Target.Field): CheckedExpression {
		val (receiver, field, isStoredValue) = target
		checkAccess(line, field.owner, field.name, field.access)
		if (field.type == Type.UNKNOWN) return CheckedExpression.Invalid(line, listOfNotNull(receiver).filterNot(::isSelf))
		val getter = field.getter
		// 列挙型の `name` と `ordinal` は、コンストラクターでほかのフィールドに値を入れる前にも読める。
		return if (getter == null || isStoredValue || field in declarations.enumFields) {
			CheckedExpression.Field(line, receiver, field)
		} else {
			CheckedExpression.Call(line, getter, listOfNotNull(receiver))
		}
	}

	/** [line] の行に書かれた、値 [receiver] のフィールドか拡張プロパティ [name] の値。 */
	private fun readFieldOf(line: Int, receiver: Operand, name: String): CheckedExpression {
		val target = findFieldOf(line, receiver, name)
		return if (target is Target.Field) readField(line, target) else invalidMember(line, readOperand(receiver, required = null))
	}

	private fun isSelf(expression: CheckedExpression?): Boolean =
		expression is CheckedExpression.Variable && expression.variable == self

	/**
	 * [target] に [value] を入れる。[target] の `receiver` は、[value] の計算で変わらない変数か定数にする。
	 *
	 * [isValueUsed] が false なら、式の値が無いことがある。
	 */
	private fun writeField(line: Int, target: Target.Field, value: CheckedExpression, isValueUsed: Boolean): CheckedExpression {
		val (receiver, field, isStoredValue) = target
		val setter = field.setter
		return when {
			// 拡張プロパティには保存先が無い。`set` が無いことは、[checkAssignable] が報告している。
			setter == null && field.receiver != null -> CheckedExpression.Invalid(line, listOfNotNull(receiver?.takeUnless(::isSelf), value))
			setter == null || isStoredValue -> {
				if (receiver != null && receiver !is CheckedExpression.Variable) error("The receiver of ${field.name} is not a variable")
				CheckedExpression.AssignField(line, receiver, field, value)
			}
			!isValueUsed -> CheckedExpression.Call(line, setter, listOfNotNull(receiver, value))
			else -> {
				// 式の値は、`get` で読み直さず、代入した値にする。
				val variable = locals.add(value.type, isReadOnly = true)
				val result = CheckedExpression.Variable(line, variable)
				val steps = listOf(
					CheckedExpression.Assign(line, variable, value),
					CheckedExpression.Call(line, setter, listOfNotNull(receiver, result)),
				)
				CheckedExpression.WithTemporaries(line, steps, result)
			}
		}
	}

	/** [target] に、[line] の行で書き込めることを確かめる。引数なら、[Target.Invalid] を返す。コンストラクターでの代入の回数は、[AssignmentChecker] が調べる。 */
	private fun checkAssignable(line: Int, target: Target): Target {
		if (target is Target.Variable) {
			if (target.variable in parameters) {
				report(line, ErrorKind.PARAMETER_ASSIGNMENT, target.name)
				return Target.Invalid
			}
			if (target.variable.isFixed) report(line, ErrorKind.READ_ONLY_VARIABLE, target.name)
		}
		if (target !is Target.Field) return target
		val field = target.field
		checkAccess(line, field.owner, field.name, field.setterAccess)
		val isInConstructor =
			function?.kind == FunctionKind.CONSTRUCTOR && isSelf(target.receiver) && field.owner == scope.file && field.receiver == null
		// `init:` の中では、定義フィールドの値を何回でも変えられる。
		val isInInit = function != null && function == declarations.init && isSelf(target.receiver) && field in scope.file.components
		if (field.isReadOnly && !isInConstructor && !isInInit) report(line, ErrorKind.READ_ONLY_VARIABLE, field.name)
		return target
	}

	/** 代入か増減の対象。間違いがあるか、定数なら報告し、[Target.Invalid] を返す。書き込めるかどうかは、[checkAssignable] で調べる。 */
	private fun findTarget(target: Expression): Target {
		val line = target.line
		if (target is Expression.Member) {
			val className = findClassName(target.receiver)
			val member = when {
				target.receiver is Expression.Instance -> findComponent(target)
				className == null -> findFieldOf(line, createOperand(target.receiver), target.name)
				else -> findClassMember(target, className)
			}
			return if (member is Target.Constant) invalidConstantTarget(line, target.name) else member
		}
		if (target is Expression.Index) return findElement(target)
		val name = (target as? Expression.Variable)?.name ?: error("Line $line is not assignable")
		if (name in constants) return invalidConstantTarget(line, name)
		val member = findMemberByName(line, name)
		if (member is Target.Constant || member == null && findUnevaluatedConstant(name) != null) return invalidConstantTarget(line, name)
		return member ?: findVariable(line, name)?.let { Target.Variable(it, name) } ?: Target.Invalid
	}

	private fun findElement(index: Expression.Index) = Target.Element(createOperand(index.receiver), index.indices.map { createOperand(it) })

	private fun invalidConstantTarget(line: Int, name: String): Target {
		report(line, ErrorKind.CONSTANT_ASSIGNMENT, name)
		return Target.Invalid
	}

	/**
	 * 値の無い式と、複数の値を返す呼び出しも受け付ける。値が必要な場所では [checkValue] か [checkOperand] を使う。
	 *
	 * [required] は、この場所に必要な型。リテラルの型を選ぶためだけに使い、式の型が違ってもエラーにしない。
	 * [canBeMissing] なら、結果がプリミティブ型の `?.` も受け付ける。
	 */
	private fun checkExpression(expression: Expression, required: Type? = null, canBeMissing: Boolean = false): CheckedExpression {
		val checked = checkAnyExpression(expression, required)
		val hasNoNull = checked is CheckedExpression.SafeAccess && checked.type.let { !it.isObject && it != Type.NONE && it != Type.MULTIPLE }
		if (canBeMissing || !hasNoNull) return checked
		return invalid(checked.line, ErrorKind.MISSING_NULL_VALUE, parts = listOf(checked))
	}

	/** [checkExpression] から使う。 */
	private fun checkAnyExpression(expression: Expression, required: Type?): CheckedExpression = when (expression) {
		is Expression.BoolLiteral -> CheckedExpression.Constant(expression.line, Type.BOOL, expression.value)
		is Expression.StringLiteral -> CheckedExpression.Constant(expression.line, Type.STRING, expression.value)
		is Expression.Template -> checkTemplate(expression)
		is Expression.CharLiteral -> CheckedExpression.Constant(expression.line, Type.CHAR, expression.value)
		is Expression.NumberLiteral -> checkNumber(expression, required)
		is Expression.Null -> CheckedExpression.Null(expression.line)
		is Expression.Variable -> checkName(expression.line, expression.name)
		is Expression.This -> {
			val self = self ?: extensionThis
			if (self == null) reportInstanceUse(expression.line, "this")
			if (self == null) CheckedExpression.Invalid(expression.line) else CheckedExpression.Variable(expression.line, self)
		}
		is Expression.New -> checkNew(expression)
		is Expression.SuperCall -> checkSuperCall(expression)
		is Expression.Call -> checkCall(expression)
		is Expression.Member -> {
			val className = if (expression.isSafe) null else findClassName(expression.receiver)
			if (expression.receiver is Expression.Instance) {
				readTarget(expression.line, findComponent(expression))
			} else if (className != null) {
				readTarget(expression.line, findClassMember(expression, className))
			} else if (expression.receiver.isNumberLiteral && !expression.isSafe) {
				// 数値リテラルは、選んだ拡張プロパティの型の値として読む。
				readFieldOf(expression.line, createOperand(expression.receiver), expression.name)
			} else {
				checkReceiver(expression.line, expression.receiver, expression.isSafe) { receiver ->
					readFieldOf(expression.line, createOperand(expression.receiver, receiver), expression.name)
				}
			}
		}
		is Expression.Index -> readTarget(expression.line, findElement(expression))
		is Expression.Invoke -> {
			val target = createOperand(expression.target)
			val call = Expression.Call(expression.line, INVOKE_NAME, expression.arguments, expression.target)
			callOperator(Modifier.OPERATOR, call, target, operands = null) ?: invalid(
				expression.line, ErrorKind.INVALID_OPERAND,
				"()", target.type.sourceName,
				parts = listOf(readOperand(target, required = null)) + readArguments(call, operands = null),
			)
		}
		is Expression.Literal -> checkLiteral(expression)
		is Expression.Unary -> checkUnary(expression, required)
		is Expression.Binary -> checkBinary(expression)
		is Expression.Infix -> {
			val left = createOperand(expression.left)
			val right = createOperand(expression.right)
			val name = expression.name
			callOperator(expression.line, Modifier.INFIX, name, left, right) ?: invalid(
				expression.line, ErrorKind.INVALID_OPERANDS,
				name, left.type.sourceName, right.type.sourceName,
				parts = listOf(left, right).map { readOperand(it, required = null) },
			)
		}
		is Expression.IsNull -> {
			val value = checkOperand(expression.value)
			when {
				value.type == Type.UNKNOWN -> CheckedExpression.Invalid(expression.line, listOf(value))
				value.type.isObject -> CheckedExpression.IsNull(expression.line, value)
				else -> invalid(expression.line, ErrorKind.INVALID_OPERAND, "??", value.type.sourceName, parts = listOf(value))
			}
		}
		is Expression.Elvis -> checkElvis(expression, required)
		is Expression.Conditional -> checkConditional(expression, required)
		is Expression.When -> checkWhen(expression, required)
		is Expression.Cast -> checkCast(expression)
		is Expression.Is -> {
			val value = checkOperand(expression.value)
			val type = resolveCheckedType(expression.line, expression.type, value.type)
			if (type == null) CheckedExpression.Invalid(expression.line, listOf(value)) else CheckedExpression.Is(expression.line, value, type)
		}
		is Expression.Instance, is Expression.TypePattern -> error("Line ${expression.line} is not a value")
		is Expression.Assign -> checkAssign(expression)
		is Expression.Increment -> checkIncrement(expression)
	}

	/**
	 * [receiver] のメンバーを使う式を、[create] で作る。[isSafe] なら、`?.` で使う。
	 *
	 * [isSafe] なら、[create] には、null ではないことを確かめた値を入れた変数を渡す。
	 */
	private fun checkReceiver(
		line: Int,
		receiver: Expression,
		isSafe: Boolean,
		create: (CheckedExpression) -> CheckedExpression,
	): CheckedExpression {
		val value = checkOperand(receiver)
		val type = value.type
		if (!isSafe || type == Type.UNKNOWN || type == Type.NULL) return create(value)
		if (!type.isObject) return create(invalid(line, ErrorKind.INVALID_OPERAND, "?.", type.sourceName, parts = listOf(value)))
		val variable = locals.add(type.withoutNull, isReadOnly = true)
		val access = checkOptional { create(CheckedExpression.Variable(value.line, variable)) }
		if (access.type == Type.UNKNOWN) return CheckedExpression.Invalid(line, listOf(value, access))
		return CheckedExpression.SafeAccess(line, value, variable, access)
	}

	/** 実行されないことのある式を、[check] で調べる。 */
	private inline fun checkOptional(check: () -> CheckedExpression): CheckedExpression {
		val skipped = flow
		return check().also { flow = skipped or flow }
	}

	private fun checkElvis(elvis: Expression.Elvis, required: Type?): CheckedExpression {
		val line = elvis.line
		val left = checkOperand(elvis.left, required?.withNull, canBeMissing = true)
		val leftType = left.type
		val right = checkOptional { checkOperand(elvis.right, if (leftType.isObject) required else leftType) }
		val operands = listOf(left, right)
		if (operands.any { it.type == Type.UNKNOWN }) return CheckedExpression.Invalid(line, operands)
		if (!leftType.isObject && left !is CheckedExpression.SafeAccess) {
			return invalid(line, ErrorKind.INVALID_OPERAND, "?:", leftType.sourceName, parts = operands)
		}
		val type = when {
			!leftType.isObject -> leftType commonWith right.type
			leftType == Type.NULL -> right.type.takeIf { it.isObject }
			else -> findObjectType(listOf(leftType.withoutNull, right.type), required)
		}
		return when {
			type == null -> invalid(
				line, ErrorKind.INVALID_OPERANDS,
				"?:", leftType.sourceName, right.type.sourceName,
				parts = operands,
			)
			left is CheckedExpression.SafeAccess && !leftType.isObject -> {
				val access = CheckedExpression.SafeAccess(left.line, left.receiver, left.variable, left.access.convertTo(type))
				CheckedExpression.Elvis(line, type, access, right.convertTo(type))
			}
			else -> CheckedExpression.Elvis(line, type, left, right.convertTo(type))
		}
	}

	/** 値のある式を調べる。[required] があれば、その型の値にする。 */
	private fun checkValue(expression: Expression, required: Type? = null): CheckedExpression {
		val value = checkOperand(expression, required)
		return if (required == null) value else convertValue(expression.line, value, required)
	}

	/** [line] の行に書かれた [value] を、[required] の型の値にする。 */
	private fun convertValue(line: Int, value: CheckedExpression, required: Type): CheckedExpression = when {
		value.type == required || required == Type.UNKNOWN || value.type == Type.UNKNOWN -> value
		value.type widensTo required -> value.convertTo(required)
		else -> invalid(
			line, ErrorKind.TYPE_MISMATCH, required.sourceName, value.type.sourceName,
			parts = listOf(value),
		)
	}

	private fun checkTemplate(template: Expression.Template): CheckedExpression {
		val parts = template.parts.map { checkValue(it) }
		// 定数だけを埋め込んだ結果は、埋め込みの無い文字列と同じように扱う。
		val constants = parts.filterIsInstance<CheckedExpression.Constant>()
		if (constants.size == parts.size) return joinConstants(template.line, constants)
		if (parts.any { it.type == Type.UNKNOWN }) return CheckedExpression.Invalid(template.line, parts)
		parts.find { it.type.isNullable }?.let { return invalid(it.line, ErrorKind.NULLABLE_VALUE, it.type.sourceName, parts = parts) }
		val texts = parts.map { part ->
			if (part is CheckedExpression.Constant) {
				CheckedExpression.Constant(part.line, Type.STRING, toText(part.value))
			} else {
				convertToText(part)
			}
		}
		if (texts.any { it.type == Type.UNKNOWN }) return CheckedExpression.Invalid(template.line, texts)
		return CheckedExpression.Template(template.line, texts)
	}

	/** null ではない [value] を、文字列にする式。例外なら報告する。 */
	private fun convertToText(value: CheckedExpression): CheckedExpression = when {
		value.type.isException -> invalid(value.line, ErrorKind.EXCEPTION_AS_TEXT, value.type.sourceName, parts = listOf(value))
		value.type.isObject -> callObjectFunction(value.line, TO_STRING, value)
		else -> CheckedExpression.ToText(value.line, value)
	}

	/** null ではない [receiver] に対する、[OBJECT_CLASS] の関数 [name] の呼び出し。 */
	private fun callObjectFunction(line: Int, name: String, receiver: CheckedExpression, vararg arguments: CheckedExpression): CheckedExpression {
		val values = listOf(receiver, *arguments)
		// 無いのは、標準クラスに間違いがあるときだけ。
		val function = scope.objectClass?.functions?.get(name)?.firstOrNull() ?: return CheckedExpression.Invalid(line, values)
		return CheckedExpression.Call(line, function, values.map { it.convertTo(Type.Reference(function.owner)) })
	}

	private fun joinConstants(line: Int, constants: List<CheckedExpression.Constant>): CheckedExpression {
		val text = try {
			scope.constantEvaluator.join(line, constants.map { toText(it.value) })
		} catch (e: ConstantException) {
			report(e.line, e.kind, *e.args)
			null
		}
		return if (text == null) CheckedExpression.Invalid(line) else CheckedExpression.Constant(line, Type.STRING, text)
	}

	private fun checkNumber(literal: Expression.NumberLiteral, required: Type?): CheckedExpression {
		val default = literal.defaultType
		val type = required?.takeIf { literal.suffix.isEmpty() && default widensTo it } ?: default
		val value = parseNumber(literal.text.dropLast(literal.suffix.length), type)
		return when {
			value != null -> CheckedExpression.Constant(literal.line, type, value)
			// 必要な型が分かれば、範囲に収まるかもしれない。
			literal.suffix.isEmpty() && required == Type.UNKNOWN -> CheckedExpression.Invalid(literal.line)
			else -> invalid(literal.line, ErrorKind.NUMBER_OUT_OF_RANGE, literal.text, type.sourceName)
		}
	}

	/** `if` などの条件の [expression] を、`bool` の値として調べる。 */
	private fun checkBoolean(expression: Expression): Condition {
		val condition = checkCondition(expression)
		return Condition(convertValue(expression.line, condition.value, Type.BOOL), condition.whenTrue, condition.whenFalse)
	}

	/** 値のある [expression] を調べ、その値が true のときと false のときの状態に分ける。[flow] は、どちらにも進まない。 */
	private fun checkCondition(expression: Expression): Condition {
		if (expression is Expression.Unary && expression.operator == UnaryOperator.NOT) {
			val condition = checkCondition(expression.value)
			return Condition(calculate(expression.line, expression.operator, condition.value), condition.whenFalse, condition.whenTrue)
		}
		val operator = (expression as? Expression.Binary)?.operator
		if (expression !is Expression.Binary || operator != BinaryOperator.LOGICAL_AND && operator != BinaryOperator.LOGICAL_OR) {
			return splitFlow(checkOperand(expression))
		}
		val isAnd = operator == BinaryOperator.LOGICAL_AND
		val left = checkCondition(expression.left)
		flow = if (isAnd) left.whenTrue else left.whenFalse
		val right = checkCondition(expression.right)
		val value = calculate(expression.line, operator, left.value, right.value)
		return if (isAnd) {
			Condition(value, right.whenTrue, left.whenFalse or right.whenFalse)
		} else {
			Condition(value, left.whenTrue or right.whenTrue, right.whenFalse)
		}
	}

	/** [value] を計算した後の [flow] を、[value] が true のときと false のときに分ける。 */
	private fun splitFlow(value: CheckedExpression): Condition {
		// 間違いのある比較は、変数の値を確認するつもりだったかもしれない。
		val unknown = (value as? CheckedExpression.Invalid)?.parts.orEmpty().filterIsInstance<CheckedExpression.Variable>()
		for (part in unknown) if (part.type.isObject) flow = flow.narrow(part.variable, Type.UNKNOWN)

		return when {
			value is CheckedExpression.IsNull -> Condition(value, flow, narrow(value.value, value.value.type.withoutNull))
			// `a != null` の結果。
			value is CheckedExpression.Unary && value.value is CheckedExpression.IsNull -> {
				val checked = value.value.value
				Condition(value, narrow(checked, checked.type.withoutNull), flow)
			}
			value is CheckedExpression.Is -> Condition(value, narrow(value.value, value.checkedType), flow)
			else -> Condition(value, flow, flow)
		}
	}

	/** [value] が [type] のインスタンスであることを確認した後の状態。変数でなければ、[flow] のまま。 */
	private fun narrow(value: CheckedExpression, type: Type): Flow {
		if (value !is CheckedExpression.Variable) return flow
		val known = value.type.withoutNull
		// 子クラスだと分かっている値を、親クラスの型に戻さない。
		return flow.narrow(value.variable, if (known widensTo type) known else type)
	}

	/** `is` の後の [reference] が表すクラスの型。[valueType] の値を調べられなければ、報告して null を返す。 */
	private fun resolveCheckedType(line: Int, reference: TypeReference, valueType: Type): Type.Reference? {
		val type = scope.resolveType(reference)
		val invalidType = when {
			type == Type.UNKNOWN -> return null
			type !is Type.Reference || type.symbol.kind == ClassKind.INTERFACE -> type
			valueType == Type.UNKNOWN -> return null
			!valueType.isObject -> valueType
			else -> return type
		}
		report(line, ErrorKind.INVALID_TYPE_CHECK, invalidType.sourceName)
		return null
	}

	/** 条件として使わない `!`、`&&`、`||` の [expression] を調べる。 */
	private fun checkLogical(expression: Expression): CheckedExpression {
		val start = flow
		val condition = checkCondition(expression)
		val end = condition.whenTrue or condition.whenFalse
		// 条件ではないので、間違いがあっても、後の処理の確認にはならない。
		flow = end - end.types.keys.filter { end.types[it] == Type.UNKNOWN && it !in start.types }.toSet()
		return condition.value
	}

	private fun checkUnary(unary: Expression.Unary, required: Type?): CheckedExpression {
		val operator = unary.operator
		if (operator == UnaryOperator.NOT) return checkLogical(unary)
		val operand = createOperand(unary.value)
		val name = operator.functionName
		if (name != null && operand.type != Type.UNKNOWN && !operator.accepts(operand.type)) {
			callOperator(unary.line, Modifier.OPERATOR, name, operand)?.let { return it }
		}
		return calculate(unary.line, operator, readOperand(operand, required.takeIf { operator.isSign }))
	}

	/** 検査済みの [value] の計算。 */
	private fun calculate(line: Int, operator: UnaryOperator, value: CheckedExpression): CheckedExpression =
		when {
			value.type == Type.UNKNOWN -> CheckedExpression.Invalid(line, listOf(value))
			!operator.accepts(value.type) ->
				invalid(line, ErrorKind.INVALID_OPERAND, operator.symbol, value.type.sourceName, parts = listOf(value))
			operator == UnaryOperator.PLUS -> value
			else -> CheckedExpression.Unary(line, operator, value)
		}

	private fun checkBinary(binary: Expression.Binary): CheckedExpression {
		val operator = binary.operator
		if (operator == BinaryOperator.LOGICAL_AND || operator == BinaryOperator.LOGICAL_OR) return checkLogical(binary)
		if (operator.isEquality && (binary.left is Expression.Null || binary.right is Expression.Null)) return checkNullComparison(binary)
		val left = createOperand(binary.left)
		val right = createOperand(binary.right, required = left.type.takeIf { operator.isEquality })
		val name = operator.functionName
		if (name != null && operator.findType(left.type, right.type) == null) {
			val line = binary.line
			val isContains = operator == BinaryOperator.IN || operator == BinaryOperator.NOT_IN
			val (receiver, argument) = if (isContains) listOf(right, left) else listOf(left, right)
			val call = callOperator(line, Modifier.OPERATOR, name, receiver, argument)
			if (call != null) {
				return when {
					operator == BinaryOperator.IN -> calculateArgumentFirst(call)
					operator == BinaryOperator.NOT_IN -> calculate(line, UnaryOperator.NOT, calculateArgumentFirst(call))
					// 比較の演算子は、`compareTo` の戻り値を 0 と比べる。
					operator.isComparison -> calculate(line, operator, call, CheckedExpression.Constant(line, Type.INT, 0))
					else -> call
				}
			}
		}
		// 整数だけの演算では、リテラルを相手の型に合わせない。
		val (first, second) = readOperands(left, right, canWiden = operator.accepts(Type.FLOAT))
		return calculate(binary.line, operator, first, second)
	}

	/** 引数が 1 つの [call] を、引数、レシーバーの順に計算してから呼び出す式にする。間違いのある式は、そのまま返す。 */
	private fun calculateArgumentFirst(call: CheckedExpression): CheckedExpression {
		if (call !is CheckedExpression.Call) return call
		val (receiver, argument) = call.arguments
		if (!receiver.dependsOnOrder || !argument.dependsOnOrder) return call
		return calculateInOrder(call.line, listOf(argument, receiver)) { CheckedExpression.Call(call.line, call.function, it.reversed()) }
	}

	/** 片方が `null` のリテラルの、等しさか参照の比較を調べる。 */
	private fun checkNullComparison(comparison: Expression.Binary): CheckedExpression {
		val line = comparison.line
		val operator = comparison.operator
		val left = checkOperand(comparison.left)
		val right = checkOperand(comparison.right)
		val value = if (right is CheckedExpression.Null) left else right
		return when {
			value.type == Type.UNKNOWN -> CheckedExpression.Invalid(line, listOf(value))
			!value.type.isObject -> invalid(
				line, ErrorKind.INVALID_OPERANDS,
				operator.symbol, left.type.sourceName, right.type.sourceName,
				parts = listOf(value),
			)
			else -> negateIfNeeded(operator, CheckedExpression.IsNull(line, value))
		}
	}

	/** 等しいときに true になる [result] を、[operator] の結果にする。 */
	private fun negateIfNeeded(operator: BinaryOperator, result: CheckedExpression): CheckedExpression {
		val isNegated = operator == BinaryOperator.NOT_EQUAL || operator == BinaryOperator.NOT_SAME
		return if (isNegated && result.type != Type.UNKNOWN) calculate(result.line, UnaryOperator.NOT, result) else result
	}

	/**
	 * オブジェクトの [left] と [right] を、`==` の規則で比べる式。どちらかが null なら、[EQUALS] を呼び出さない。
	 *
	 * [EQUALS] の無い例外なら、ソースに書かれた [operator] の間違いとして報告する。
	 */
	private fun compareObjects(line: Int, operator: BinaryOperator, left: CheckedExpression, right: CheckedExpression): CheckedExpression {
		if (left.type.isException || right.type.isException) {
			return invalid(
				line, ErrorKind.INVALID_OPERANDS,
				operator.symbol, left.type.sourceName, right.type.sourceName,
				parts = listOf(left, right),
			)
		}
		if (!left.type.isNullable && !right.type.isNullable) return callObjectFunction(line, EQUALS, left, right)

		val first = locals.add(left.type, isReadOnly = true)
		val second = locals.add(right.type, isReadOnly = true)
		fun isNull(variable: LocalVariable) = CheckedExpression.IsNull(line, CheckedExpression.Variable(line, variable))
		fun known(variable: LocalVariable) = CheckedExpression.Variable(line, variable, variable.type.withoutNull)
		val different = CheckedExpression.Constant(line, Type.BOOL, false)
		var result = callObjectFunction(line, EQUALS, known(first), known(second))
		if (result.type == Type.UNKNOWN) return CheckedExpression.Invalid(line, listOf(left, right))
		if (right.type.isNullable) result = CheckedExpression.Conditional(line, isNull(second), different, result)
		if (left.type.isNullable) {
			val whenNull = if (right.type.isNullable) isNull(second) else different
			result = CheckedExpression.Conditional(line, isNull(first), whenNull, result)
		}
		val steps = listOf(CheckedExpression.Assign(left.line, first, left), CheckedExpression.Assign(right.line, second, right))
		return CheckedExpression.WithTemporaries(line, steps, result)
	}

	/** 検査済みの [left] と [right] の計算。 */
	private fun calculate(line: Int, operator: BinaryOperator, left: CheckedExpression, right: CheckedExpression): CheckedExpression {
		val operands = listOf(left, right)
		if (operands.any { it.type == Type.UNKNOWN }) return CheckedExpression.Invalid(line, operands)

		if (operator.isEquality && operands.all { it.type.isObject }) {
			val isReference = operator == BinaryOperator.SAME || operator == BinaryOperator.NOT_SAME
			return negateIfNeeded(operator, if (isReference) CheckedExpression.IsSame(line, left, right) else compareObjects(line, operator, left, right))
		}

		val type = operator.findType(left.type, right.type) ?: return invalid(
			line, ErrorKind.INVALID_OPERANDS,
			operator.symbol, left.type.sourceName, right.type.sourceName,
			parts = operands,
		)
		val convertedRight = if (operator.isShift) right else right.convertTo(type)
		return CheckedExpression.Binary(line, operator, left.convertTo(type), convertedRight)
	}

	/** [receiver] の値の関数 [name] に、[arguments] を渡して呼び出す式を作る。 */
	private fun callOperator(
		line: Int,
		modifier: Modifier,
		name: String,
		receiver: Operand,
		vararg arguments: Operand,
		isOptional: Boolean = false,
	): CheckedExpression? {
		val call = Expression.Call(line, name, arguments.map { Argument(it.expression.line, name = null, it.expression) }, receiver.expression)
		return callOperator(modifier, call, receiver, arguments.asList(), isOptional)
	}

	/**
	 * [receiver] の値の、[call] の名前の関数のうち、[modifier] の `operator` か `infix` が付いたものから選んで呼び出す式を作る。
	 *
	 * 同じ名前のメソッドも拡張関数も無ければ、報告せずに null を返す。[isOptional] なら、使えるものか、渡せるものが無いときも null を返す。
	 * [operands] は、すでに調べた引数。まだなら null。
	 */
	private fun callOperator(
		modifier: Modifier,
		call: Expression.Call,
		receiver: Operand,
		operands: List<Operand>?,
		isOptional: Boolean = false,
	): CheckedExpression? {
		val line = call.line
		val name = call.name
		fun invalidCall(): CheckedExpression {
			val value = readOperand(receiver, Type.UNKNOWN)
			return CheckedExpression.Invalid(line, listOf(value).filterNot(::isSelf) + readArguments(call, operands))
		}

		val type = receiver.type
		if (type == Type.UNKNOWN || operands.orEmpty().any { it.type == Type.UNKNOWN }) return invalidCall()
		val symbol = (type as? Type.Reference)?.symbol
		val found = symbol?.findFunctions(name) ?: FoundFunctions(emptyList(), isUncertain = false)
		val extensions = findExtensions(name, type)
		val functions = found.functions.filter { it.kind != FunctionKind.STATIC } + extensions.functions
		val marked = functions.filter { if (modifier == Modifier.OPERATOR) it.isOperator else it.isInfix }
		val isUncertain = symbol != null && hasUnknownMembers(symbol)
		if (found.isUncertain || marked.isEmpty() && (isUncertain || extensions.isUncertain)) {
			useUncertainClasses(line, extensions.uncertainClasses)
			return invalidCall()
		}
		val usable = marked.filter { canAccess(it.owner, it.access) }
		when {
			functions.isEmpty() -> return null
			isOptional && (type.isNullable || usable.isEmpty() && !isUncertain) -> return null
			marked.isEmpty() -> report(line, ErrorKind.MISSING_FUNCTION_MODIFIER, modifier.keyword, name)
			type.isNullable -> report(line, ErrorKind.NULLABLE_VALUE, type.sourceName)
			usable.isEmpty() -> if (!isUncertain) checkAccess(line, marked.first().owner, name, marked.first().access)
			else -> {
				val (methods, usableExtensions) = usable.partition { it.receiver == null }
				val candidates = FoundFunctions(usableExtensions, extensions.isUncertain, extensions.uncertainClasses)
				var isUnmatched = false
				// ほかにも候補があるかもしれなければ、渡せるものが無いとは決められない。
				val createFallback = if (!isOptional || isUncertain || extensions.isUncertain) null else { _: List<Operand> ->
					isUnmatched = true
					CheckedExpression.Invalid(line)
				}
				val result = selectCall(call, methods, isUncertain, receiver, candidates, createFallback, operands) { function, operands ->
					callFunctionOf(call, receiver, function, operands)
				}
				return result.takeUnless { isUnmatched }
			}
		}
		return invalidCall()
	}

	/** [type] の値に、[name] というメソッドか拡張関数があるかもしれないか。型が分からなければ true。 */
	private fun mayHaveFunction(name: String, type: Type): Boolean {
		if (type == Type.UNKNOWN) return true
		val symbol = (type as? Type.Reference)?.symbol
		val found = symbol?.findFunctions(name)
		if (found != null && (found.isUncertain || found.functions.isNotEmpty() || hasUnknownMembers(symbol))) return true
		return findExtensions(name, type).let { it.isUncertain || it.functions.isNotEmpty() }
	}

	/** 1 つの計算で使う [left] と [right] の値を、この順に返す。[canWiden] なら、リテラルを相手の型に合わせて読む。 */
	private fun readOperands(left: Operand, right: Operand, canWiden: Boolean): List<CheckedExpression> {
		val checkedLeft = readOperand(left, right.type.takeIf { canWiden })
		return listOf(checkedLeft, readOperand(right, checkedLeft.type.takeIf { canWiden }))
	}

	/**
	 * [expression] を調べる。リテラルは、型だけを決めておき、必要な型が分かってから [readOperand] で読む。
	 *
	 * ほかの式は、[required] の型に合わせて調べる。
	 */
	private fun createOperand(expression: Expression, required: Type? = null): Operand {
		val start = flow
		val literalType = expression.literalType
		if (literalType == null) {
			val checked = checkOperand(expression, required)
			return Operand(expression, checked.type, checked, start, flow)
		}
		// 次の値は、この式を計算した後の状態で調べる。
		flow -= findAssigned { add(expression) }
		return Operand(expression, literalType, checked = null, start, flow)
	}

	/** 今の状態で [expression] を調べた結果の [checked]。 */
	private fun createOperand(expression: Expression, checked: CheckedExpression) = Operand(expression, checked.type, checked, flow)

	/** [operand] の値。リテラルは、[required] の型に合わせて読む。ほかの式の型は、変換しない。 */
	private fun readOperand(operand: Operand, required: Type?): CheckedExpression {
		if (operand.checked != null) return operand.checked
		val end = flow
		flow = operand.start
		val checked = checkOperand(operand.expression, required)
		// 後の値をまだ調べていなければ、この式を計算した後の状態をそのまま使える。
		if (end !== operand.end) flow = end
		return checked
	}

	private fun checkConditional(conditional: Expression.Conditional, required: Type?): CheckedExpression {
		val line = conditional.line
		val condition = checkBoolean(conditional.condition)
		flow = condition.whenTrue
		val firstChoice = checkChoice(conditional.whenTrue, required)
		val end = flow
		flow = condition.whenFalse
		val choices = listOf(firstChoice, checkChoice(conditional.whenFalse, required))
		flow = end or flow
		val (whenTrue, whenFalse) = alignObjects(choices, required)
		val result = CheckedExpression.Conditional(line, condition.value, whenTrue, whenFalse)
		val parts = listOf(result)
		return when {
			whenTrue.type == Type.UNKNOWN || whenFalse.type == Type.UNKNOWN -> CheckedExpression.Invalid(line, parts)
			whenTrue.type == whenFalse.type -> result
			// 片方だけに値が無い。
			whenTrue.type == Type.NONE -> invalid(whenTrue.line, ErrorKind.NO_RETURN_VALUE, parts = parts)
			whenFalse.type == Type.NONE -> invalid(whenFalse.line, ErrorKind.NO_RETURN_VALUE, parts = parts)
			else -> invalid(
				line, ErrorKind.BRANCH_TYPE_MISMATCH,
				whenTrue.type.sourceName, whenFalse.type.sourceName,
				parts = parts,
			)
		}
	}

	/**
	 * 値としての `if` か `when` で選ばれる [values] がすべてオブジェクトなら、同じ型に変換する。
	 *
	 * 揃えられる型が無ければ、そのまま返す。
	 */
	private fun alignObjects(values: List<CheckedExpression>, required: Type?): List<CheckedExpression> {
		val types = values.map { it.type }.filter { it != Type.UNKNOWN }.distinct()
		val target = findObjectType(types, required) ?: return values
		return values.map { if (it.type == Type.UNKNOWN) it else it.convertTo(target) }
	}

	/** [required]、[types] のどれか、それを nullable にした型のうち、[types] のすべての値を変換できる最初のオブジェクトの型。 */
	private fun findObjectType(types: List<Type>, required: Type?): Type.Reference? =
		(listOf(required) + types + types.map { it.withNull }).filterIsInstance<Type.Reference>()
			.find { target -> types.all { it == target || it widensTo target } }

	private fun checkWhen(expression: Expression.When, required: Type?): CheckedExpression {
		val errorCount = scope.errors.size
		val checked = checkSelection(expression.subject, expression.cases, isExhaustive = expression.cases.isNotEmpty()) { content ->
			content?.let { checkChoice(it, required) } ?: CheckedExpression.Invalid(expression.line)
		}
		val contents = alignObjects(checked.cases.map { it.content }, required)
		val cases = checked.cases.zip(contents) { case, content -> CheckedCase(case.values, content) }
		val selection = Selection(checked.subject, checked.variable, cases, checked.isExhaustive)
		val known = contents.filter { it.type != Type.UNKNOWN }
		// 一部にだけ値が無いときは、値のあるほうに揃える。
		val type = (known.find { it.type != Type.NONE } ?: known.firstOrNull())?.type
		for (content in known) {
			if (type == null || content.type == type) continue
			if (content.type == Type.NONE) {
				report(content.line, ErrorKind.NO_RETURN_VALUE)
			} else {
				report(content.line, ErrorKind.BRANCH_TYPE_MISMATCH, type.sourceName, content.type.sourceName)
			}
		}
		val operands = selection.cases.flatMap { it.values.orEmpty() } + selection.subject
		// 前の行の間違いで型が不明な変数があれば、この式のエラーは増えない。
		val isInvalid = scope.errors.size > errorCount || (contents + operands).any { it.type == Type.UNKNOWN }
		// 場合が足りなくても、値の型は決まるので、式全体は間違いとして扱わない。
		if (expression.isMissingElse) checkMissingElse(expression.line, selection)
		val result = CheckedExpression.When(expression.line, type ?: Type.UNKNOWN, selection)
		return if (type == null || isInvalid) CheckedExpression.Invalid(expression.line, listOf(result)) else result
	}

	/** `else` の無い、値としての `when` の [selection] に、列挙型のすべての場合が書かれていることを確かめる。 */
	private fun checkMissingElse(line: Int, selection: Selection<CheckedExpression>) {
		val type = selection.subject.type
		val values = selection.cases.flatMap { it.values.orEmpty() }
		// 間違いを直すと、書かれている場合も変わるかもしれない。
		val hasInvalidCase = selection.cases.any { it.values?.isEmpty() == true } || values.any { it.type == Type.UNKNOWN }
		if (type == Type.UNKNOWN || hasInvalidCase) return

		val symbol = (type as? Type.Reference)?.symbol
		if (symbol?.kind != ClassKind.ENUM) return report(line, ErrorKind.MISSING_ELSE_VALUE, "when", "else")
		// 定義に構文エラーがあれば、要素がすべて分かるとは限らない。
		if (symbol.isUnreadable) return
		val entries = values.mapNotNull { (it as? CheckedExpression.CaseCondition)?.entry }.toSet()
		val missing = symbol.fields.values.filter { it.isEnumEntry && it !in entries }.map { it.name }.toMutableList()
		if (type.isNullable && values.none { it is CheckedExpression.Null }) missing += "null"
		if (missing.isNotEmpty()) report(line, ErrorKind.MISSING_ENUM_CASES, missing.joinToString())
	}

	/**
	 * `when` の [subject] と [cases] の値を、`==` と同じ規則で比べられるようにする。中身は [checkContent] で調べる。
	 *
	 * [isExhaustive] は、[Selection.isExhaustive] になる。
	 */
	private fun <T, R> checkSelection(
		subject: Expression?,
		cases: List<Case<T>>,
		isExhaustive: Boolean,
		checkContent: (T) -> R,
	): Selection<R> {
		// 調べる値のリテラルの型は `case` の値で決まるので、先に調べる。
		val literalType = subject?.literalType
		val values = cases.flatMap { it.values.orEmpty() }
		val start = flow
		val checkedValues = mutableMapOf<Expression, CheckedExpression>()
		if (literalType != null) {
			// 先に計算する式での代入の後の状態で調べる。
			flow -= findAssigned { add(subject) }
			for (value in values) {
				if (value is Expression.TypePattern) continue
				if (value.literalType == null) checkedValues[value] = checkOperand(value) else flow -= findAssigned { add(value) }
			}
			flow = start
		}
		val subjectTypes = values.mapNotNull { value ->
			val type = value.literalType ?: checkedValues[value]?.type
			if (type == Type.UNKNOWN) type else type?.let { literalType?.commonWith(it) }
		}.distinct()
		// 複数の型と比べるリテラルは、どの型の値も表せる `double` で計算しておき、`float` とは `float` に変換して比べる。
		val hasManyTypes = subjectTypes.size > 1
		val required = if (hasManyTypes) Type.DOUBLE else subjectTypes.singleOrNull()
		val checkedSubject = subject?.let { checkOperand(it, required) } ?: CheckedExpression.Invalid(0)
		val subjectType = checkedSubject.type
		val variable = locals.add(subjectType, isReadOnly = true)

		var end = flow.unreachable
		val assigned = AssignedNames()
		val checkedCases = cases.map { case ->
			val operands = case.values?.map { value ->
				if (value is Expression.TypePattern) {
					val type = resolveCheckedType(value.line, value.type, subjectType)
					return@map if (type == null) CheckedExpression.Invalid(value.line) else CheckedExpression.CaseType(value.line, type)
				}
				assigned.add(value)
				val valueType = value.literalType ?: checkedValues[value]?.type
				val isFloat = hasManyTypes && valueType != null && literalType?.commonWith(valueType) == Type.FLOAT
				val comparedType = if (isFloat) Type.FLOAT else subjectType
				val checkedValue = checkedValues[value]
				if (checkedValue != null) flow -= findAssigned { add(value) }
				val operand = checkedValue ?: checkOperand(value, comparedType)
				if (subjectType == Type.UNKNOWN || operand.type == Type.UNKNOWN) return@map operand

				if (subjectType.isObject && operand.type.isObject) {
					if (operand is CheckedExpression.Null) return@map operand
					val condition = compareObjects(value.line, BinaryOperator.EQUAL, CheckedExpression.Variable(value.line, variable), operand)
					if (condition.type == Type.UNKNOWN) return@map condition
					val entry = (operand as? CheckedExpression.Field)?.field?.takeIf { it.isEnumEntry }
					return@map CheckedExpression.CaseCondition(value.line, condition, entry)
				}
				val type = comparedType commonWith operand.type
				type?.let { operand.convertTo(it) } ?: invalid(
					value.line, ErrorKind.INVALID_OPERANDS,
					BinaryOperator.EQUAL.symbol, subjectType.sourceName, operand.type.sourceName,
					parts = listOf(operand),
				)
			}
			// どの値に合っても、ここまでの値で代入した変数を除いた状態から始まる。
			val next = if (operands == null) flow.unreachable else flow
			// `subject` の変数にここまでの値で代入していれば、調べた値とは違うかもしれない。
			val pattern = operands?.singleOrNull()?.takeIf { case.values.single() is Expression.TypePattern }
			if (pattern != null && (subject as? Expression.Variable)?.let { variables[it.name] } !in assigned.variables) flow = narrow(checkedSubject, pattern.type)
			val content = checkContent(case.content)
			end = end or flow
			flow = next
			CheckedCase(operands, content)
		}
		flow = if (isExhaustive) end else end or flow
		return Selection(checkedSubject, variable, checkedCases, isExhaustive)
	}

	/** 値のある式を調べる。[checkValue] と違い、[required] の型の値にはしない。 */
	private fun checkOperand(expression: Expression, required: Type? = null, canBeMissing: Boolean = false): CheckedExpression {
		val value = checkChoice(expression, required, canBeMissing)
		if (value.type != Type.NONE) return value
		return invalid(expression.line, ErrorKind.NO_RETURN_VALUE, parts = listOf(value))
	}

	/** 値が 1 つか、値の無い式を調べる。 */
	private fun checkChoice(expression: Expression, required: Type?, canBeMissing: Boolean = false): CheckedExpression {
		val value = checkExpression(expression, required, canBeMissing)
		if (value.type != Type.MULTIPLE) return value
		return invalid(value.line, ErrorKind.MULTIPLE_RETURN_VALUES, "${value.valueTypes.size}", parts = listOf(value))
	}

	private fun checkCast(cast: Expression.Cast): CheckedExpression {
		val value = checkValue(cast.value)
		val from = value.type
		val to = scope.resolveType(cast.type)
		return when {
			from == Type.UNKNOWN || to == Type.UNKNOWN -> CheckedExpression.Invalid(cast.line, listOf(value))
			to is Type.Reference && to.symbol.kind == ClassKind.INTERFACE ->
				invalid(cast.line, ErrorKind.INVALID_TYPE_CHECK, to.sourceName, parts = listOf(value))
			from == to || from.isCastable && to.isCastable || from.isObject && from widensTo to -> value.convertTo(to)
			// 例外は `Object` ではないので、必ず失敗する。
			from.isException && to is Type.Reference && to.symbol == scope.objectClass ->
				invalid(cast.line, ErrorKind.INVALID_CAST, from.sourceName, to.sourceName, parts = listOf(value))
			from.isObject && to is Type.Reference && (to.isNullable || !from.isNullable) -> CheckedExpression.Cast(cast.line, to, value)
			else -> invalid(cast.line, ErrorKind.INVALID_CAST, from.sourceName, to.sourceName, parts = listOf(value))
		}
	}

	/** [isValueUsed] が false なら、式の値が無いことがある。 */
	private fun checkAssign(assign: Expression.Assign, isValueUsed: Boolean = true): CheckedExpression {
		val line = assign.target.line
		val operator = assign.operator
		val found = findTarget(assign.target)
		val target = if (operator == null) checkAssignable(line, found) else found
		if (target == Target.Invalid) return invalidAssign(assign)
		if (operator == null && target is Target.Element) return callSet(line, target, createOperand(assign.value))
		return updateTarget(line, target) { fixed ->
			if (operator == null) {
				assignTarget(assign, line, fixed, checkValue(assign.value, fixed.type), isValueUsed)
			} else {
				checkCompoundAssign(assign, operator, fixed, isValueUsed)
			}
		}
	}

	/** 何に代入するつもりだったか分からないか、代入できない [assign]。 */
	private fun invalidAssign(assign: Expression.Assign): CheckedExpression {
		checkValue(assign.value, Type.UNKNOWN)
		return CheckedExpression.Invalid(assign.line, parts = null)
	}

	/** `a += b` のような、[operator] の計算を伴う [assign] を調べる。[target] は、[updateTarget] が渡したもの。 */
	private fun checkCompoundAssign(assign: Expression.Assign, operator: BinaryOperator, target: Target, isValueUsed: Boolean): CheckedExpression {
		val line = assign.target.line
		val left = createOperand(assign.target, readTarget(line, target))
		val type = left.type
		val assignName = operator.assignFunctionName ?: error("${operator.symbol} has no assignment")
		// `plusAssign` があれば、代入するかどうかは、右側の型を調べるまで決まらない。
		val mayKeep = mayHaveFunction(assignName, type)
		if (!mayKeep && checkAssignable(line, target) == Target.Invalid) return invalidAssign(assign)

		val required = type.takeIf { operator.accepts(Type.FLOAT) && !it.isObject }
		val right = createOperand(assign.value, required)
		fun assign(value: CheckedExpression) =
			assignTarget(assign, line, if (mayKeep) checkAssignable(line, target) else target, value, isValueUsed)

		val isUnknown = type == Type.UNKNOWN || right.type == Type.UNKNOWN
		if (isUnknown || operator.findType(type, right.type) != null) {
			val value = calculate(assign.line, operator, readOperand(left, required = null), readOperand(right, required))
			return if (isUnknown && mayKeep) value else assign(value)
		}
		fun call(name: String, isOptional: Boolean = false) =
			callOperator(assign.line, Modifier.OPERATOR, name, left, right, isOptional = isOptional)
		call(assignName, isOptional = true)?.let { return it }
		operator.functionName?.let { call(it) }?.let { return if (it.type == Type.UNKNOWN) it else assign(it) }
		// 代入しない関数だけがあれば、それを使えない原因を報告する。
		return call(assignName) ?: calculate(assign.line, operator, readOperand(left, required = null), readOperand(right, required = null))
	}

	/** [isValueUsed] が false なら、式の値が無いことがある。 */
	private fun checkIncrement(increment: Expression.Increment, isValueUsed: Boolean = true): CheckedExpression {
		val line = increment.line
		val targetLine = increment.target.line
		val operator = increment.operator
		val target = checkAssignable(targetLine, findTarget(increment.target))
		if (target == Target.Invalid || target.type == Type.UNKNOWN) return CheckedExpression.Invalid(line)
		return updateTarget(targetLine, target) { fixed ->
			val previous = readTarget(targetLine, fixed)
			val type = previous.type
			if (type == Type.UNKNOWN) return@updateTarget CheckedExpression.Invalid(line, listOf(previous))
			if (type.isNumber && fixed is Target.Variable) {
				return@updateTarget CheckedExpression.Assign(targetLine, fixed.variable, addOne(line, operator, previous), increment.isPostfix)
			}

			val saved = if (increment.isPostfix && isValueUsed) locals.add(type, isReadOnly = true) else null
			val current = saved?.let { CheckedExpression.Variable(targetLine, it) } ?: previous
			val name = if (operator == BinaryOperator.ADD) "inc" else "dec"
			val value = when {
				type.isNumber -> addOne(line, operator, current)
				else -> callOperator(line, Modifier.OPERATOR, name, createOperand(increment.target, current))
					?: invalid(line, ErrorKind.INVALID_OPERAND, operator.symbol.repeat(2), type.sourceName, parts = listOf(current))
			}
			val result = assignTarget(increment, targetLine, fixed, value, isValueUsed && saved == null)
			if (saved == null) return@updateTarget result
			CheckedExpression.WithTemporaries(line, listOf(CheckedExpression.Assign(targetLine, saved, previous), result), current)
		}
	}

	/** 数値の [value] を、[operator] で 1 増やすか減らす計算。 */
	private fun addOne(line: Int, operator: BinaryOperator, value: CheckedExpression): CheckedExpression {
		val one = parseNumber("1", value.type) ?: return CheckedExpression.Invalid(line)
		return CheckedExpression.Binary(line, operator, value, CheckedExpression.Constant(line, value.type, one))
	}

	/** 代入できる値の型。[Target.Constant] と [Target.Invalid] と、`set` を選ぶまで決まらない [Target.Element] では null。 */
	private val Target.type: Type?
		get() = when (this) {
			is Target.Variable -> variable.type
			is Target.Field -> field.type
			is Target.Element, is Target.Constant, Target.Invalid -> null
		}

	/**
	 * [target] の値を変える式を、[create] で作る。
	 *
	 * [create] には、何回使っても 1 回だけ計算し、結果の変わらない [target] を渡す。
	 */
	private fun updateTarget(line: Int, target: Target, create: (Target) -> CheckedExpression): CheckedExpression = calculateOnce(line) { fix ->
		fun fixOperand(operand: Operand): Operand {
			// `get` と `set` のそれぞれの引数の型で読む。
			if (operand.checked == null && operand.expression.isNumberLiteral) return operand
			return createOperand(operand.expression, fix(readOperand(operand, operand.type)))
		}
		create(
			when (target) {
				is Target.Field -> target.copy(receiver = target.receiver?.let(fix))
				is Target.Element -> Target.Element(fixOperand(target.receiver), target.indices.map(::fixOperand))
				is Target.Variable, is Target.Constant, Target.Invalid -> target
			},
		)
	}

	/** [create] で式を作る。[create] に渡す関数は、受け取った値を先に 1 回だけ計算しておき、その結果を入れた変数を返す。 */
	private fun calculateOnce(line: Int, create: (fix: (CheckedExpression) -> CheckedExpression) -> CheckedExpression): CheckedExpression {
		val steps = mutableListOf<CheckedExpression>()
		val result = create { value ->
			if (value is CheckedExpression.Constant || value is CheckedExpression.Variable && value.variable.isReadOnly) return@create value
			val variable = locals.add(value.type, isReadOnly = true)
			steps += CheckedExpression.Assign(value.line, variable, value)
			CheckedExpression.Variable(value.line, variable)
		}
		return if (steps.isEmpty()) result else CheckedExpression.WithTemporaries(line, steps, result)
	}

	private fun readTarget(line: Int, target: Target): CheckedExpression = when (target) {
		is Target.Variable -> CheckedExpression.Variable(line, target.variable, flow.types[target.variable] ?: target.variable.type)
		is Target.Field -> readField(line, target)
		is Target.Element -> callOperator(line, Modifier.OPERATOR, "get", target.receiver, *target.indices.toTypedArray())
			?: invalidElement(line, target, "[]")
		is Target.Constant -> readConstant(line, target.constant)
		Target.Invalid -> CheckedExpression.Invalid(line)
	}

	/** [target] に [value] を入れる `set` の呼び出し。 */
	private fun callSet(line: Int, target: Target.Element, value: Operand): CheckedExpression =
		callOperator(line, Modifier.OPERATOR, "set", target.receiver, *target.indices.toTypedArray(), value) ?: invalidElement(line, target, "[]=", value)

	/** [operator] の関数が無い値に対する、`a[i]` の読み取りか代入。[value] は、代入する値。 */
	private fun invalidElement(line: Int, target: Target.Element, operator: String, value: Operand? = null): CheckedExpression {
		val parts = (listOf(target.receiver) + target.indices + listOfNotNull(value)).map { readOperand(it, Type.UNKNOWN) }
		return invalid(line, ErrorKind.INVALID_OPERAND, operator, target.receiver.type.sourceName, parts = parts)
	}

	/** [source] の式で計算した [value] を、代入先の型の値にして、[line] の行に書かれた [target] に入れる。[isValueUsed] が false なら、式の値が無いことがある。 */
	private fun assignTarget(source: Expression, line: Int, target: Target, value: CheckedExpression, isValueUsed: Boolean): CheckedExpression {
		val converted = target.type?.let { convertValue(source.line, value, it) } ?: value
		return when (target) {
			is Target.Variable -> {
				flow -= setOf(target.variable)
				CheckedExpression.Assign(line, target.variable, converted)
			}
			is Target.Field -> writeField(line, target, converted, isValueUsed)
			is Target.Element -> {
				if (!isValueUsed) return callSet(line, target, createOperand(source, converted))
				// 式の値は、`set` の戻り値ではなく、代入した値にする。
				calculateOnce(line) { fix ->
					val result = fix(converted)
					val call = callSet(line, target, createOperand(source, result))
					CheckedExpression.WithTemporaries(line, listOf(call), result)
				}
			}
			is Target.Constant, Target.Invalid -> CheckedExpression.Invalid(line, parts = null)
		}
	}

	private fun checkNew(expression: Expression.New): CheckedExpression {
		val line = expression.line
		val symbol = scope.resolveDefinedClass(line, expression.className)
		val constructors = symbol?.constructors
		if (symbol?.isAbstract == true) report(line, ErrorKind.ABSTRACT_INSTANCE, symbol.name)
		if (symbol?.kind == ClassKind.ENUM) report(line, ErrorKind.ENUM_INSTANCE, symbol.name)
		val call = Expression.Call(line, symbol?.name.orEmpty(), expression.arguments)
		if (constructors == null || symbol.kind == ClassKind.ENUM) return CheckedExpression.Invalid(line, checkUnknownArguments(call))
		return selectCall(call, constructors) { constructor, operands -> createInstance(call, constructor, operands) }
	}

	private fun checkLiteral(literal: Expression.Literal): CheckedExpression {
		val line = literal.line
		val call = Expression.Call(line, LITERAL, literal.values.map { Argument(it.line, name = null, it) })
		val found = scope.literals
		val usable = found.functions.filter { canAccess(it.owner, it.access) }
		if (usable.isEmpty() && !found.isUncertain) {
			val function = found.functions.firstOrNull()
			if (function == null) report(line, ErrorKind.UNKNOWN_FUNCTION, LITERAL) else checkAccess(line, function.owner, LITERAL, function.access)
			return CheckedExpression.Invalid(line, checkUnknownArguments(call))
		}
		val literals = FoundFunctions(usable, found.isUncertain, found.uncertainClasses)
		return selectCall(call, functions = emptyList(), extensions = literals) { function, operands ->
			scope.useFunctionOf(line, function.owner)
			checkFunctionCall(call, function, operands = operands)
		}
	}

	/**
	 * [functions] から、[call] の引数を渡せる関数を選び、[create] で呼び出す式を作る。
	 *
	 * [create] には、選ぶために調べた引数も渡す。1 つしか無ければ、原因の分かるエラーを報告できるように、選ばずに null を渡す。
	 * 渡せる関数が無ければ、[createFallback] の式を使う。それも null なら報告する。
	 * [isUncertain] は、[functions] のほかにも同じ名前の関数があるかもしれなければ true。このときは、選べなくても報告しない。
	 * [operands] は、すでに調べた引数。まだなら null。
	 * [receiver] は、引数の前に計算する値。[extensions] は、[functions] に渡せるものが無いときに使う、[receiver] の値の拡張関数か、`:{...}` で呼び出す関数。
	 */
	private fun selectCall(
		call: Expression.Call,
		functions: List<Function>,
		isUncertain: Boolean = false,
		receiver: Operand? = null,
		extensions: FoundFunctions = FoundFunctions(emptyList(), isUncertain = false),
		createFallback: ((List<Operand>) -> CheckedExpression?)? = null,
		operands: List<Operand>? = null,
		create: (Function, List<Operand>?) -> CheckedExpression,
	): CheckedExpression {
		val line = call.line
		val allFunctions = functions + extensions.functions
		val isIncomplete = isUncertain || extensions.isUncertain
		if (allFunctions.size == 1 && !isIncomplete && createFallback == null) return create(allFunctions.single(), operands)

		val operands = operands ?: call.arguments.map { createOperand(it.value) }
		val types = operands.map { it.type }
		fun findCandidates(functions: List<Function>) = functions.mapNotNull { function ->
			val match = matchArguments(line, call.name, call.arguments, function.writtenParameters)
			if (match.errors.isNotEmpty()) return@mapNotNull null
			Candidate(function, listOfNotNull(function.receiver) + call.arguments.map { match.parameters.getValue(it).type ?: Type.UNKNOWN })
		}
		var result = selectFunction(findCandidates(functions), types)
		if (result == SelectionResult.None) result = selectFunction(findCandidates(extensions.functions), listOfNotNull(receiver?.type) + types)
		if (result is SelectionResult.Selected) return create(result.function, operands)
		if (result == SelectionResult.None) createFallback?.invoke(operands)?.let { return it }
		useUncertainClasses(line, extensions.uncertainClasses)
		// 間違いを直すと、選べるようになるかもしれない。
		val isUnknown = isIncomplete || types.any { it == Type.UNKNOWN || (it as? Type.Reference)?.symbol?.hasUnknownInheritance == true }
		if (!isUnknown) {
			if (result is SelectionResult.Ambiguous) {
				report(line, ErrorKind.AMBIGUOUS_FUNCTION, call.name, describe(result.functions))
			} else {
				report(line, ErrorKind.NO_MATCHING_FUNCTION, call.name, types.joinToString { it.sourceName }, describe(allFunctions))
			}
		}
		val receiverValue = receiver?.let { readOperand(it, required = null) }
		return CheckedExpression.Invalid(line, listOfNotNull(receiverValue).filterNot(::isSelf) + operands.map { readOperand(it, Type.UNKNOWN) })
	}

	/** 使える拡張関数か拡張プロパティを定義しているかもしれない [classes] を、[line] の行で使ったことにする。そのクラスの間違いのために決められないので、このファイルも実行できない。 */
	private fun useUncertainClasses(line: Int, classes: List<ClassSymbol>) {
		scope.uses += classes.map { ClassUse(line, it) }
	}

	/** エラーに表示する、[functions] の一覧。 */
	private fun describe(functions: List<Function>): String = functions.joinToString { describe(it.owner, it.sourceSignature) }

	/** エラーに表示する、[owner] のメンバー [signature]。ほかのファイルのものには、クラス名を付ける。 */
	private fun describe(owner: ClassSymbol, signature: String): String = if (owner == scope.file) signature else "${owner.name}.$signature"

	/** 使えないメンバーの式。[parts] は、[receiver] の後に計算する式。 */
	private fun invalidMember(line: Int, receiver: CheckedExpression, parts: List<CheckedExpression> = emptyList()) =
		// 使えるメンバーなら、`this` を値として使うことにはならない。
		CheckedExpression.Invalid(line, listOf(receiver).filterNot(::isSelf) + parts)

	private fun checkCall(call: Expression.Call): CheckedExpression {
		val line = call.line
		if (call.receiver != null) {
			val className = if (call.isSafe) null else findClassName(call.receiver)
			if (className != null && (call.name != "format" || scope.isClassName(className))) return checkClassCall(call, className)
			// 数値リテラルは、選んだ拡張関数の型の値として読む。
			if (call.receiver.isNumberLiteral && !call.isSafe) return checkMemberCall(call, createOperand(call.receiver))
			return checkReceiver(line, call.receiver, call.isSafe) { checkMemberCall(call, createOperand(call.receiver, it)) }
		}
		val name = call.name
		val topLevel = declarations.topLevelFunctions
		val found = scope.file.findFunctions(name)
		if (name in topLevel && topLevel[name] == null || found.isUncertain) return CheckedExpression.Invalid(line, checkUnknownArguments(call))
		val functions = topLevel[name].orEmpty() + found.functions
		val usable = functions.filter { function ->
			when {
				function.isTopLevel -> true
				function.kind == FunctionKind.STATIC -> isInClass && !function.isAbstract && canAccess(function.owner, function.access)
				else -> self != null && canAccess(function.owner, function.access)
			}
		}
		val standardParameters = STANDARD_PARAMETERS[name]
		val hasFunction = functions.isNotEmpty() || standardParameters != null
		// 分からない親クラスに、優先する関数があるかもしれない。
		val invoke = if (isUnknownInherited) null else {
			createInvoke(call, findCallableType(name, isOptional = hasFunction), isOptional = hasFunction) { checkName(line, name) }
		}
		if (usable.isEmpty()) {
			// ほかの関数に渡せるかも調べるときは、先に引数の型を決める。
			val operands = if (invoke == null || !hasFunction) null else call.arguments.map { createOperand(it.value) }
			if (standardParameters != null && (operands == null || acceptsStandard(call, operands, standardParameters))) {
				return checkStandardCall(call, standardParameters, operands)
			}
			invoke?.invoke(operands)?.let { return it }
			if (standardParameters != null) return checkStandardCall(call, standardParameters, operands)
			// 使えない原因を報告する。
			if (functions.isNotEmpty()) return checkOwnCall(call, functions.first(), operands)
			val arguments = checkUnknownArguments(call)
			if (!isUnknownInherited) report(line, ErrorKind.UNKNOWN_FUNCTION, name)
			return CheckedExpression.Invalid(line, arguments)
		}
		val createFallback = if (standardParameters == null && invoke == null) null else { operands: List<Operand> ->
			if (standardParameters != null && acceptsStandard(call, operands, standardParameters)) {
				checkStandardCall(call, standardParameters, operands)
			} else {
				invoke?.invoke(operands)
			}
		}
		return selectCall(call, usable, isUnknownInherited, createFallback = createFallback) { function, operands -> checkOwnCall(call, function, operands) }
	}

	/**
	 * [call] の名前の値が、[type] の型で、`invoke` を持つかもしれなければ、それを呼び出す式を作る関数。持たなければ null。
	 *
	 * 作る関数には、すでに調べた引数を渡す。まだなら null を渡す。値は、[read] で、引数より先に調べたものとして読む。
	 * `invoke` が無ければ、作る関数は、報告せずに null を返す。[isOptional] なら、呼び出せないときも null を返す。
	 */
	private fun createInvoke(
		call: Expression.Call,
		type: Type?,
		isOptional: Boolean,
		read: () -> CheckedExpression,
	): ((List<Operand>?) -> CheckedExpression?)? {
		if (type == null || !mayHaveFunction(INVOKE_NAME, type)) return null
		val line = call.line
		val start = flow
		return { operands ->
			val end = flow
			flow = start
			val target = call.receiver?.let { Expression.Member(line, it, call.name, isSafe = false) } ?: Expression.Variable(line, call.name)
			val value = createOperand(target, read())
			flow = end
			callOperator(Modifier.OPERATOR, Expression.Call(line, INVOKE_NAME, call.arguments, target), value, operands, isOptional)
		}
	}

	/** 名前だけで書いた [name] が表す値の型。値が無ければ null。[isOptional] なら、使えない値も無いものとする。分からなければ [Type.UNKNOWN]。 */
	private fun findCallableType(name: String, isOptional: Boolean): Type? {
		constants[name]?.let { return it.type }
		if (isStoredValue(name)) return accessorField?.knownType ?: Type.UNKNOWN
		variables[name]?.let { return flow.types[it] ?: it.type }
		val members = findOwnMembers(name).filter { !isOptional || canAccess(it.owner, it.access) && if (it.isClassMember) isInClass else self != null }
		return when {
			members.isNotEmpty() -> findCallableType(members)
			findUnevaluatedConstant(name) != null -> Type.UNKNOWN
			isOptional -> null
			name in unusableParameters -> Type.UNKNOWN
			else -> topLevelVariables[name]?.type
		}
	}

	/** [type] の値の、フィールドか拡張プロパティ [name] の値の型。値が無ければ null。[isOptional] なら、使えない値も無いものとする。1 つに決まらないか、分からなければ [Type.UNKNOWN]。 */
	private fun findCallableType(type: Type, name: String, isOptional: Boolean): Type? {
		findReadableField(type, name)?.let { return findCallableType(listOf(it)) }
		return when (val selection = selectExtensionProperty(name, type)) {
			is PropertySelection.Selected -> findCallableType(listOf(selection.property))
			is PropertySelection.Ambiguous -> Type.UNKNOWN
			is PropertySelection.None -> {
				val members = (type as? Type.Reference)?.symbol?.findMembers(name).orEmpty()
				when {
					selection.found.isUncertain -> Type.UNKNOWN
					isOptional -> null
					// 使えない拡張プロパティしか無いことは、値を読むときに報告する。
					members.isEmpty() && selection.found.properties.isNotEmpty() -> Type.UNKNOWN
					else -> findCallableType(members)
				}
			}
		}
	}

	/** 同じ名前の [members] が表す値の型。[members] が無ければ null、1 つに決まらないか、まだ分からなければ [Type.UNKNOWN]。 */
	private fun findCallableType(members: List<MemberSymbol>): Type? = when (val member = members.singleOrNull()) {
		is FieldSymbol -> if (member == untypedField) null else member.knownType ?: Type.UNKNOWN
		is ConstantSymbol -> member.takeIf { it.isEvaluated }?.value?.type ?: Type.UNKNOWN
		null -> if (members.isEmpty()) null else Type.UNKNOWN
	}

	/** 引数が [parameters] の標準関数に、[operands] を渡せるか。型の分からない値があれば true。 */
	private fun acceptsStandard(call: Expression.Call, operands: List<Operand>, parameters: List<FunctionParameter>): Boolean {
		if (matchArguments(call.line, call.name, call.arguments, parameters).errors.isNotEmpty()) return false
		val types = operands.map { it.type }
		if (Type.UNKNOWN in types) return true
		val numberFunction = NUMBER_FUNCTIONS[call.name]
		return when {
			numberFunction != null -> types.reduce { type, other -> type commonWith other ?: Type.UNKNOWN }.let { numberFunction.accepts(it) }
			call.name == "print" -> types.none { it.isNullable }
			else -> types.all { it == Type.STRING }
		}
	}

	/** 引数が [parameters] の標準関数の呼び出し。[operands] は、すでに調べた引数。まだなら null。 */
	private fun checkStandardCall(
		call: Expression.Call,
		parameters: List<FunctionParameter>,
		operands: List<Operand>? = null,
	): CheckedExpression {
		val line = call.line
		val numberFunction = NUMBER_FUNCTIONS[call.name]
		if (numberFunction != null) return checkNumberFunction(call, numberFunction, parameters, operands)
		return checkArguments(call, parameters, operands = operands) { (value) ->
			when (call.name) {
				"print" -> when {
					value.type.isNullable -> invalid(value.line, ErrorKind.NULLABLE_VALUE, value.type.sourceName, parts = listOf(value))
					else -> CheckedExpression.Print(line, convertToText(value))
				}
				"run" -> CheckedExpression.Run(line, value, locals.commandText)
				"runOrThrow" -> CheckedExpression.RunOrThrow(line, value)
				"test" -> checkTest(line, value)
				else -> error("${call.name} is not a standard function")
			}
		}
	}

	/** 名前だけで書かれた、このファイルか親クラスの [function] の呼び出しを調べる。使えなければ報告する。[operands] は、すでに調べた引数。まだなら null。 */
	private fun checkOwnCall(call: Expression.Call, function: Function, operands: List<Operand>?): CheckedExpression {
		val line = call.line
		val self = self
		if (isUncertain(scope.file, function.owner, function.access)) return CheckedExpression.Invalid(line, readArguments(call, operands))
		if (function.kind == FunctionKind.STATIC) {
			// トップレベルの `fun` は、どこからでも名前だけで呼び出せる。
			if (function.isTopLevel) return checkFunctionCall(call, function, operands = operands)
			val canCall = canCallStatic(line, scope.file, function)
			if (canCall && isInClass) return checkFunctionCall(call, function, operands = operands)
			if (canCall) reportMissingClassName(line, function.name)
			return CheckedExpression.Invalid(line, readArguments(call, operands))
		}
		if (self == null) {
			reportInstanceUse(line, call.name)
			return CheckedExpression.Invalid(line, readArguments(call, operands))
		}
		checkAccess(line, function.owner, function.name, function.access)
		return checkFunctionCall(call, function, CheckedExpression.Variable(line, self), operands)
	}

	/** コンストラクターの最初の行を除く場所に書かれた、`super` の呼び出しを調べる。 */
	private fun checkSuperCall(superCall: Expression.SuperCall): CheckedExpression {
		val line = superCall.line
		val name = superCall.name
		val call = Expression.Call(line, name ?: "super", superCall.arguments)
		if (name == null) return invalid(line, ErrorKind.MISPLACED_SUPER_CALL, parts = checkUnknownArguments(call))
		val self = self ?: return invalid(line, ErrorKind.INSTANCE_IN_STATIC, "super", parts = checkUnknownArguments(call))
		val found = scope.file.findParentFunctions(name)
		val isMissing = found.functions.isEmpty() && !found.isUncertain
		if (isMissing && !isUnknownInherited) report(line, ErrorKind.UNKNOWN_MEMBER, scope.file.parent?.name ?: "super", name)
		if (found.functions.isEmpty() || found.isUncertain) return CheckedExpression.Invalid(line, checkUnknownArguments(call))
		val usable = found.functions.filter { it.kind != FunctionKind.STATIC && canAccess(it.owner, it.access) }
		if (usable.isEmpty()) return checkSuperCall(call, found.functions.first(), self, operands = null)
		return selectCall(call, usable, isUnknownInherited) { function, operands -> checkSuperCall(call, function, self, operands) }
	}

	/** 親クラスの [function] の、`super` を付けた呼び出しを調べる。使えなければ報告する。[operands] は、すでに調べた引数。まだなら null。 */
	private fun checkSuperCall(call: Expression.Call, function: Function, self: LocalVariable, operands: List<Operand>?): CheckedExpression {
		val line = call.line
		val name = function.name
		if (isUncertain(scope.file, function.owner, function.access)) return CheckedExpression.Invalid(line, checkUnknownArguments(call))
		if (function.kind == FunctionKind.STATIC) {
			reportStaticThroughInstance(line, function.owner, name)
			return CheckedExpression.Invalid(line, checkUnknownArguments(call))
		}
		checkAccess(line, function.owner, name, function.access)
		if (function.isAbstract) {
			// 分からない親クラスに、本体のある同じ名前の関数があるかもしれない。
			if (isUnknownInherited) return CheckedExpression.Invalid(line, checkUnknownArguments(call))
			report(line, ErrorKind.ABSTRACT_SUPER_CALL, name)
		}
		return checkArguments(call, function.parameters, CheckedExpression.Variable(line, self), operands) {
			CheckedExpression.Call(line, function, it, isSuper = true)
		}
	}

	/** [receiver] は、インスタンスの関数か拡張関数を呼び出す値。ほかの関数では null。[operands] は、すでに調べた引数。まだなら null。 */
	private fun checkFunctionCall(
		call: Expression.Call,
		function: Function,
		receiver: CheckedExpression? = null,
		operands: List<Operand>? = null,
	): CheckedExpression {
		fun check(receiver: CheckedExpression?) =
			checkArguments(call, function.parameters, receiver, operands) { CheckedExpression.Call(call.line, function, it) }
		// 省略された引数の値も、[receiver] から読む。
		val readsReceiver = function.parameters.any { it.copiedField != null }
		return if (receiver != null && readsReceiver) calculateOnce(call.line) { fix -> check(fix(receiver)) } else check(receiver)
	}

	/** 値 [receiver] のメソッドか拡張関数か、フィールドか拡張プロパティの値の `invoke` の呼び出しを調べる。 */
	private fun checkMemberCall(call: Expression.Call, receiver: Operand): CheckedExpression {
		val name = call.name
		val type = receiver.type
		val symbol = (type as? Type.Reference)?.symbol
		val found = symbol?.findFunctions(name) ?: FoundFunctions(emptyList(), isUncertain = false)
		val foundExtensions = findExtensions(name, type)
		val usableExtensions = foundExtensions.functions.filter { canAccess(it.owner, it.access) }
		val extensions = FoundFunctions(usableExtensions, foundExtensions.isUncertain, foundExtensions.uncertainClasses)
		val canCall = type != Type.UNKNOWN && !type.isNullable && !found.isUncertain
		val isUncertain = symbol != null && hasUnknownMembers(symbol)
		// 標準の `format` は、同じ名前のメソッドの無い値で使う。
		val canFormat = name == "format" && found.functions.isEmpty() && !found.isUncertain
		val isFormattable = canFormat && (type == Type.FLOAT || type == Type.DOUBLE)
		val hasFunction = found.functions.isNotEmpty() || foundExtensions.functions.isNotEmpty() || isFormattable
		// 間違いのために分からない関数があれば、それを呼び出すつもりだったかもしれない。
		val invoke = if (!canCall || isUncertain || foundExtensions.isUncertain) null else {
			createInvoke(call, findCallableType(type, name, isOptional = hasFunction), isOptional = hasFunction) {
				readFieldOf(call.line, receiver, name)
			}
		}
		val hasOnlyFormat = canFormat && usableExtensions.isEmpty() && !extensions.isUncertain
		if (hasOnlyFormat && invoke == null) return checkFormat(call, readOperand(receiver, required = null))

		val methods = found.functions.filter { it.kind != FunctionKind.STATIC && canAccess(it.owner, it.access) }
		if (!canCall || methods.isEmpty() && usableExtensions.isEmpty() && !isFormattable) {
			val operands = if (invoke == null || !hasFunction) null else call.arguments.map { createOperand(it.value) }
			return invoke?.invoke(operands) ?: checkUnusableCall(call, readOperand(receiver, required = null), found, foundExtensions, operands)
		}
		val createFallback = when {
			isFormattable -> { operands: List<Operand> ->
				val isAccepted = acceptsFormat(call, operands)
				val invoked = if (isAccepted) null else invoke?.invoke(operands)
				// ほかに呼び出せるものが無ければ、渡せない原因を、標準の `format` のエラーとして報告する。
				val usesFormat = isAccepted || invoked == null && hasOnlyFormat
				if (usesFormat) checkFormat(call, readOperand(receiver, required = null), operands) else invoked
			}
			else -> invoke
		}
		return selectCall(call, methods, isUncertain, receiver, extensions, createFallback) { function, operands ->
			callFunctionOf(call, receiver, function, operands)
		}
	}

	/** 値 [receiver] のメソッドか拡張関数から選んだ [function] を呼び出す式。[operands] は、すでに調べた引数。まだなら null。 */
	private fun callFunctionOf(call: Expression.Call, receiver: Operand, function: Function, operands: List<Operand>?): CheckedExpression {
		val target = function.receiver ?: return checkFunctionCall(call, function, readOperand(receiver, required = null), operands)
		scope.useFunctionOf(call.line, function.owner)
		return checkFunctionCall(call, function, convertValue(call.line, readOperand(receiver, target), target), operands)
	}

	/** 値 [receiver] から使えるものが無い [call] を、原因を報告して調べる。[found] は同じ名前のメソッド、[extensions] は拡張関数で、どちらも使えないものを含む。[operands] は、すでに調べた引数。まだなら null。 */
	private fun checkUnusableCall(
		call: Expression.Call,
		receiver: CheckedExpression,
		found: FoundFunctions,
		extensions: FoundFunctions,
		operands: List<Operand>?,
	): CheckedExpression {
		val line = call.line
		val name = call.name
		val type = receiver.type
		val hasUnknownExtension = extensions.isUncertain && type != Type.UNKNOWN && !type.isNullable
		if (hasUnknownExtension) useUncertainClasses(line, extensions.uncertainClasses)
		if (found.isUncertain || hasUnknownExtension) return invalidMember(line, receiver, readArguments(call, operands))
		val function = found.functions.firstOrNull()
		val extension = extensions.functions.firstOrNull()
		if (function == null && extension != null && type != Type.UNKNOWN && !type.isNullable) {
			checkAccess(line, extension.owner, name, extension.access)
			return invalidMember(line, receiver, readArguments(call, operands))
		}
		if (function == null) {
			reportNotCallable(line, type, name) { findMemberOwner(line, receiver)?.let { reportUnknownMember(line, it, name) } }
			return invalidMember(line, receiver, readArguments(call, operands))
		}
		val symbol = findMemberOwner(line, receiver)
		if (symbol == null || isUncertain(symbol, function.owner, function.access)) {
			return invalidMember(line, receiver, readArguments(call, operands))
		}
		if (function.kind == FunctionKind.STATIC) {
			if (canCallStatic(line, symbol, function)) reportStaticThroughInstance(line, function.owner, name)
			return invalidMember(line, receiver, readArguments(call, operands))
		}
		checkAccess(line, function.owner, name, function.access)
		return checkFunctionCall(call, function, receiver, operands)
	}

	/** [type] の値に、[line] の行で呼び出せる [name] が無いことを、[report] で報告する。[name] が拡張プロパティなら、その宣言の間違いを直すと呼び出せるかもしれないので、宣言に間違いがあるときは除く。 */
	private fun reportNotCallable(line: Int, type: Type, name: String, report: () -> Unit) {
		val selection = if (findReadableField(type, name) == null) selectExtensionProperty(name, type) else null
		if (selection !is PropertySelection.Selected) return report()
		// 報告を除くときは、宣言のあるファイルの間違いのために、このファイルも実行できない。
		scope.useFunctionOf(line, selection.property.owner)
		scope.holdErrors(selection.property, report)
	}

	/** [type] の値を拡張する、このファイルから見える拡張関数 [name]。アクセス修飾子のために使えないものも含む。nullable 型では、null を除いた型の値を拡張するもの。 */
	private fun findExtensions(name: String, type: Type): FoundFunctions {
		val topLevel = declarations.topLevelExtensions
		val found = scope.findExtensions(name)
		val functions = (topLevel[name].orEmpty() + found.functions).filter { type.withoutNull isExtendedBy it.receiver }
		return FoundFunctions(functions, found.isUncertain || name in topLevel && topLevel[name] == null, found.uncertainClasses)
	}

	/** この型の値に、[receiver] を拡張する拡張関数と拡張プロパティが当てはまるか。 */
	private infix fun Type.isExtendedBy(receiver: Type?): Boolean = receiver != null && (this == receiver || this widensTo receiver)

	/** クラス [className] を通した、`main` か `static` の関数の呼び出しを調べる。 */
	private fun checkClassCall(call: Expression.Call, className: String): CheckedExpression {
		val line = call.line
		val name = call.name
		val symbol = scope.resolve(call.receiver?.line ?: line, className) ?: return CheckedExpression.Invalid(line, checkUnknownArguments(call))
		if (name == "main" && !symbol.isBuiltIn) {
			return symbol.main?.let { checkFunctionCall(call, it) } ?: CheckedExpression.Invalid(line, checkUnknownArguments(call))
		}
		val found = symbol.findFunctions(name)
		if (found.isUncertain) return CheckedExpression.Invalid(line, checkUnknownArguments(call))
		val functions = found.functions.filter { it.kind == FunctionKind.STATIC }
		val usable = functions.filter { !it.isAbstract && canAccess(it.owner, it.access) }
		val isUncertain = hasUnknownMembers(symbol)
		val hasFunction = found.functions.isNotEmpty()
		val members = symbol.findMembers(name).filter { !hasFunction || it.isClassMember && canAccess(it.owner, it.access) }
		val invoke = if (isUncertain || call.receiver == null) null else createInvoke(call, findCallableType(members), isOptional = hasFunction) {
			readTarget(line, findClassMember(Expression.Member(line, call.receiver, name, isSafe = false), className))
		}
		if (usable.isNotEmpty()) {
			return selectCall(call, usable, isUncertain, createFallback = invoke) { function, operands -> checkFunctionCall(call, function, operands = operands) }
		}
		val operands = if (invoke == null || !hasFunction) null else call.arguments.map { createOperand(it.value) }
		invoke?.invoke(operands)?.let { return it }

		// 使えない原因を報告する。
		val function = functions.firstOrNull() ?: found.functions.firstOrNull()
		if (function == null || !isUncertain(symbol, function.owner, function.access)) {
			if (function?.kind == FunctionKind.STATIC) canCallStatic(line, symbol, function) else reportUnknownMember(line, symbol, name)
		}
		return CheckedExpression.Invalid(line, readArguments(call, operands))
	}

	/**
	 * [expression] が `C` や `a.b.C` のように、クラスを表す名前なら、その名前。値を表すなら null。
	 *
	 * 先頭が変数でもクラスでもない名前は、存在しないクラスの名前とみなす。
	 */
	private fun findClassName(expression: Expression): String? = when (expression) {
		is Expression.Variable -> expression.name.takeUnless { name ->
			name in variables || name in constants || name in unusableParameters || name in topLevelVariables ||
				isStoredValue(name) || hidesClassName(name) || findUnevaluatedConstant(name) != null || isUnknownInherited && !scope.isClassName(name)
		}
		is Expression.Member -> {
			val receiver = if (expression.isSafe) null else findClassName(expression.receiver)
			// クラス名の後は、そのクラスのメンバー。
			receiver?.takeUnless(scope::isClassName)?.let { "$it.${expression.name}" }
		}
		else -> null
	}

	/** 自分のクラスのフィールドか定数の [name] を、同じ名前のクラスやパッケージより優先するか。継承できない `private` のものは優先しない。 */
	private fun hidesClassName(name: String): Boolean =
		findOwnMembers(name).any { isInherited(it) || !scope.isClassName(name) && !scope.isPackageName(name) }

	/** クラス [className] を通して使った [expression] が表す、クラス定数か `static` 変数。無いか使えなければ、報告済みの場合を除いて報告し、[Target.Invalid] を返す。 */
	private fun findClassMember(expression: Expression.Member, className: String): Target {
		val line = expression.line
		val name = expression.name
		val symbol = scope.resolve(expression.receiver.line, className) ?: return Target.Invalid
		val members = symbol.findMembers(name)
		if (reportAmbiguous(line, name, members)) return Target.Invalid
		val member = members.singleOrNull()
		if (member != null && isUncertain(symbol, member.owner, member.access)) return Target.Invalid
		if (member is ConstantSymbol) return if (checkAccess(line, member.owner, name, member.access)) Target.Constant(member) else Target.Invalid
		if (member is FieldSymbol && member.isStatic) return Target.Field(receiver = null, member, isStoredValue = false)
		// 間違いのある宣言は、クラスを通して使えるもののつもりだったかもしれない。
		if ((member as? FieldSymbol)?.knownType != Type.UNKNOWN) reportUnknownMember(line, symbol, name)
		return Target.Invalid
	}

	/** [symbol] の `static` の関数 [function] を、このファイルから呼び出せるか。呼び出せなければ、報告済みの場合を除いて報告する。 */
	private fun canCallStatic(line: Int, symbol: ClassSymbol, function: Function): Boolean {
		if (!checkAccess(line, function.owner, function.name, function.access)) return false
		// 実装の無いクラスは、クラスの定義で報告する。
		if (function.isAbstract && symbol.kind == ClassKind.INTERFACE) report(line, ErrorKind.ABSTRACT_STATIC_CALL, symbol.name, function.name)
		return !function.isAbstract
	}

	/** クラスの中でだけ名前だけで使える [name] を、クラスの外で使ったことを報告する。 */
	private fun reportMissingClassName(line: Int, name: String) =
		report(line, ErrorKind.MISSING_CLASS_NAME, name, "${scope.file.shortName}.$name")

	/** [owner] のクラスを通して使う [name] を、インスタンスを通して使ったことを報告する。 */
	private fun reportStaticThroughInstance(line: Int, owner: ClassSymbol, name: String) =
		report(line, ErrorKind.STATIC_THROUGH_INSTANCE, name, "${owner.shortName}.$name")

	/** 2 つの引数の型を、二項演算と同じ規則で揃える。 */
	private fun checkNumberFunction(
		call: Expression.Call,
		function: NumberFunction,
		parameters: List<FunctionParameter>,
		checkedOperands: List<Operand>?,
	): CheckedExpression {
		val line = call.line
		val canWiden = !function.isIntegerOnly
		return checkArguments(
			call,
			parameters,
			checkValues = { arguments, _ ->
				val (left, right) = checkedOperands ?: arguments.map { createOperand(it) }
				readOperands(left, right, canWiden)
			},
		) { operands ->
			val (left, right) = operands
			val type = left.type commonWith right.type
			when {
				operands.any { it.type == Type.UNKNOWN } -> CheckedExpression.Invalid(line, operands)
				type == null || !function.accepts(type) -> invalid(
					line, ErrorKind.INVALID_OPERANDS,
					call.name, left.type.sourceName, right.type.sourceName,
					parts = operands,
				)
				else -> CheckedExpression.Calculate(line, function, left.convertTo(type), right.convertTo(type))
			}
		}
	}

	/** 標準の `format` に、[operands] を渡せるか。型の分からない値があれば true。 */
	private fun acceptsFormat(call: Expression.Call, operands: List<Operand>): Boolean =
		matchArguments(call.line, call.name, call.arguments, FORMAT_PARAMETERS).errors.isEmpty() && operands.all { it.type == Type.INT || it.type == Type.UNKNOWN }

	/** [value] の後に書かれた、標準の `format` の呼び出しを調べる。[operands] は、すでに調べた引数。まだなら null。 */
	private fun checkFormat(call: Expression.Call, value: CheckedExpression, operands: List<Operand>? = null): CheckedExpression {
		val line = call.line
		val type = value.type
		if (type != Type.UNKNOWN && type != Type.FLOAT && type != Type.DOUBLE) {
			reportNotCallable(line, type, call.name) { report(line, ErrorKind.INVALID_OPERAND, call.name, type.sourceName) }
			return CheckedExpression.Invalid(line, listOf(value) + checkUnknownArguments(call))
		}
		val result = checkArguments(call, FORMAT_PARAMETERS, operands = operands) { (digits) ->
			if (type == Type.UNKNOWN || digits.type == Type.UNKNOWN) {
				CheckedExpression.Invalid(line, listOf(digits))
			} else {
				CheckedExpression.Format(line, value, digits)
			}
		}
		return result as? CheckedExpression.Format ?: CheckedExpression.Invalid(line, listOf(value, result))
	}

	private fun checkTest(line: Int, condition: CheckedExpression): CheckedExpression {
		val prefix = CheckedExpression.Constant(line, Type.STRING, "execute if ")
		val command = CheckedExpression.Template(line, listOf(prefix, condition))
		val result = CheckedExpression.Run(line, command, locals.commandText)
		val zero = CheckedExpression.Constant(line, Type.INT, 0)
		return CheckedExpression.Binary(line, BinaryOperator.NOT_EQUAL, result, zero)
	}

	/**
	 * 引数を [parameters] の型の値にして、[parameters] の順に [create] に渡す。当てはめられなければ、エラーを報告する。
	 *
	 * [receiver] があれば、最初に計算する値として、引数の前に加える。[FunctionParameter.copiedField] のある引数があれば、[receiver] は変数にする。
	 * [operands] は、関数を選ぶために、すでに調べた引数。まだなら null。
	 * [checkValues] は、書かれた順の引数の式と、それぞれに対応する [parameters] の要素を受け取り、式を順に調べる。
	 */
	private fun checkArguments(
		call: Expression.Call,
		parameters: List<FunctionParameter>,
		receiver: CheckedExpression? = null,
		operands: List<Operand>? = null,
		checkValues: (List<Expression>, List<FunctionParameter>) -> List<CheckedExpression> = { expressions, targets ->
			operands?.zip(targets) { operand, target ->
				val type = target.type
				val value = readOperand(operand, type)
				if (type == null) value else convertValue(operand.expression.line, value, type)
			} ?: expressions.zip(targets) { expression, target -> checkValue(expression, target.type) }
		},
		create: (List<CheckedExpression>) -> CheckedExpression,
	): CheckedExpression {
		val line = call.line
		val match = matchArguments(line, call.name, call.arguments, parameters)
		if (match.errors.isNotEmpty()) {
			for (error in match.errors) report(error.line, error.kind, *error.args)
			val values = readArguments(call, operands)
			return CheckedExpression.Invalid(line, listOfNotNull(receiver).filterNot(::isSelf) + values)
		}

		// 計算する順に並べる。デフォルト値は、書かれた引数の後に計算する。
		val values = linkedMapOf<FunctionParameter, CheckedExpression>()
		val receiverParameter = receiver?.let { FunctionParameter("this", it.type) }
		if (receiverParameter != null) values[receiverParameter] = receiver
		val targets = call.arguments.map(match.parameters::getValue)
		values += targets.zip(checkValues(call.arguments.map { it.value }, targets))
		for (parameter in parameters) {
			if (parameter in values) continue
			values[parameter] = if (parameter.copiedField != null) {
				CheckedExpression.Field(line, receiver, parameter.copiedField)
			} else {
				CheckedExpression.Call(line, parameter.default ?: continue, emptyList())
			}
		}

		val ordered = values.filterValues { it.dependsOnOrder }.keys.toList()
		val allParameters = listOfNotNull(receiverParameter) + parameters
		if (ordered == allParameters.filter { it in ordered }) return create(allParameters.map(values::getValue))

		return calculateInOrder(line, ordered.map(values::getValue)) { variables ->
			values += ordered.zip(variables)
			create(allParameters.map(values::getValue))
		}
	}

	/** 計算する順番によって、結果が変わることがあるか。定数と `this` は、いつ計算しても変わらない。 */
	private val CheckedExpression.dependsOnOrder: Boolean
		get() = this !is CheckedExpression.Constant && !isSelf(this)

	/** [values] をこの順に計算して変数に入れてから、[create] がその変数から作った式を計算する式。 */
	private fun calculateInOrder(
		line: Int,
		values: List<CheckedExpression>,
		create: (List<CheckedExpression>) -> CheckedExpression,
	): CheckedExpression {
		val variables = values.map { locals.add(it.type, isReadOnly = true) }
		val temporaries = variables.zip(values) { variable, value -> CheckedExpression.Assign(value.line, variable, value) }
		return CheckedExpression.WithTemporaries(line, temporaries, create(temporaries.map { CheckedExpression.Variable(it.line, it.variable) }))
	}

	/** どの引数に渡す値か分からない式を調べる。 */
	private fun checkUnknownArguments(call: Expression.Call): List<CheckedExpression> =
		call.arguments.map { checkValue(it.value, Type.UNKNOWN) }

	/** 使えない [call] の引数の式。[operands] は、すでに調べた引数。まだなら null。 */
	private fun readArguments(call: Expression.Call, operands: List<Operand>?): List<CheckedExpression> =
		operands?.map { readOperand(it, Type.UNKNOWN) } ?: checkUnknownArguments(call)

	/** エラーを報告する。[parts] は [CheckedExpression.Invalid.parts] になる。 */
	private fun invalid(
		line: Int,
		kind: ErrorKind,
		vararg args: String,
		parts: List<CheckedExpression> = emptyList(),
	): CheckedExpression {
		report(line, kind, *args)
		return CheckedExpression.Invalid(line, parts)
	}

	private fun report(line: Int, kind: ErrorKind, vararg args: String) = scope.report(line, kind, *args)
}

/** 代入か増減の対象。 */
private sealed interface Target {
	class Variable(val variable: LocalVariable, val name: String) : Target

	/** インスタンス [receiver] の [field] か、[receiver] を対象の値とする拡張プロパティ [field]。`static` 変数では、[receiver] は null。[isStoredValue] なら、`get` と `set` の中の `field` や `instance.名前` のように、`get` と `set` を通さず、保存されている値を使う。 */
	data class Field(val receiver: CheckedExpression?, val field: FieldSymbol, val isStoredValue: Boolean) : Target

	/** [receiver] の値の `a[i]`。読み取りでは `get`、代入では `set` を呼び出す。 */
	class Element(val receiver: Operand, val indices: List<Operand>) : Target

	/** クラス定数。代入はできない。 */
	class Constant(val constant: ConstantSymbol) : Target

	/** 間違いを報告済みで、何に代入するつもりだったか分からない。 */
	data object Invalid : Target
}

/** [Checker] が、対象の値の型から拡張プロパティを選んだ結果。 */
private sealed interface PropertySelection {
	class Selected(val property: FieldSymbol) : PropertySelection

	/** 1 つに決まらない。[properties] は、残った候補。 */
	class Ambiguous(val properties: List<FieldSymbol>) : PropertySelection

	/** 使えるものが無い。[found] は、対象の値の型に当てはまるもので、アクセス修飾子のために使えないものも含む。[hasUnknownDeclaration] は、同じ名前の、間違いがあって内容の分からない宣言があるか。 */
	class None(val found: FoundProperties, val hasUnknownDeclaration: Boolean) : PropertySelection
}

/**
 * 関数か演算子に渡す値の [expression] を調べた結果。[start] はこの値を計算する前の状態で、[end] は次の値を調べ始める状態。
 *
 * [checked] は、接尾辞の無い数値リテラルか、それを選ぶことのある式では null。渡す先の型が決まってから読むので、[type] は `int` か `float` とみなす。
 */
private class Operand(val expression: Expression, val type: Type, val checked: CheckedExpression?, val start: Flow, val end: Flow = start)

/** 2 つの数値を計算する標準関数。 */
private val NUMBER_FUNCTIONS: Map<String, NumberFunction> = mapOf(
	"max" to NumberFunction.MAX,
	"min" to NumberFunction.MIN,
	"floorDiv" to NumberFunction.FLOOR_DIV,
	"floorMod" to NumberFunction.FLOOR_MOD,
)

/** 名前だけで呼び出せる標準関数の引数。 */
private val STANDARD_PARAMETERS: Map<String, List<FunctionParameter>> = mapOf(
	"print" to listOf(FunctionParameter("value", type = null)),
	"run" to listOf(FunctionParameter("command", Type.STRING)),
	"runOrThrow" to listOf(FunctionParameter("command", Type.STRING)),
	"test" to listOf(FunctionParameter("condition", Type.STRING)),
) + NUMBER_FUNCTIONS.mapValues { listOf(FunctionParameter("a", type = null), FunctionParameter("b", type = null)) }

/** 標準の `format` の引数。 */
private val FORMAT_PARAMETERS = listOf(FunctionParameter("digits", Type.INT))

/** 両側を [type] に揃えた後、計算できるか。 */
private fun NumberFunction.accepts(type: Type): Boolean = if (isIntegerOnly) type.isInteger else type.isNumber

/** インスタンスではなく、クラスのものか。 */
private val MemberSymbol.isClassMember: Boolean
	get() = this is ConstantSymbol || this is FieldSymbol && isStatic

/** `static` 変数に初期値を入れる関数の名前。`:` は言語の名前に使えないので、スクリプトの関数と重ならない。 */
private const val INITIALIZER_NAME = "init::static"

/** `get` と `set` の中で、フィールドに保存されている値を表す名前。 */
private const val STORED_VALUE_NAME = "field"

/** `a()` で呼び出す関数の名前。 */
private const val INVOKE_NAME = "invoke"

private fun CheckedExpression.convertTo(target: Type): CheckedExpression =
	if (type == target) this else CheckedExpression.Convert(line, target, this)

/** ほかの式に合わせずに読んだときの型。 */
private val Expression.NumberLiteral.defaultType: Type
	get() = when (suffix) {
		"b" -> Type.BYTE
		"s" -> Type.SHORT
		"l" -> Type.LONG
		"f" -> Type.FLOAT
		"d" -> Type.DOUBLE
		else -> if (isDecimal) Type.FLOAT else Type.INT
	}

/** 符号だけが付いた数値リテラルか、それを選ぶことのある式なら、最初のリテラルの型。ほかの式では null。 */
private val Expression.literalType: Type?
	get() = when (this) {
		is Expression.NumberLiteral -> defaultType
		is Expression.Unary -> if (operator.isSign) value.literalType else null
		is Expression.Conditional -> whenTrue.literalType ?: whenFalse.literalType
		is Expression.When -> cases.firstNotNullOfOrNull { it.content?.literalType }
		else -> null
	}

/** 宣言で値が入り、その後は代入できない変数か。 */
private val LocalVariable.isFixed: Boolean
	get() = isReadOnly && hasInitialValue

/** 数値リテラルか、それに符号だけが付いた式か。 */
private val Expression.isNumberLiteral: Boolean
	get() = this is Expression.NumberLiteral || this is Expression.Unary && operator.isSign && value.isNumberLiteral

private val UnaryOperator.isSign: Boolean
	get() = this == UnaryOperator.NEGATE || this == UnaryOperator.PLUS

private fun UnaryOperator.accepts(type: Type): Boolean = when (this) {
	UnaryOperator.LENGTH -> type.isNumber || type == Type.STRING
	UnaryOperator.NOT -> type == Type.BOOL
	UnaryOperator.COMPLEMENT -> type.isInteger
	UnaryOperator.NEGATE, UnaryOperator.PLUS -> type.isNumber
}

private val BinaryOperator.isShift: Boolean
	get() = when (this) {
		BinaryOperator.SHIFT_LEFT, BinaryOperator.SHIFT_RIGHT, BinaryOperator.UNSIGNED_SHIFT_RIGHT -> true
		else -> false
	}

/** 2 つの値が等しいか、同じインスタンスかを調べる比較か。 */
private val BinaryOperator.isEquality: Boolean
	get() = rank == BinaryOperator.EQUAL.rank


/** 左側が [left]、右側が [right] の計算で使う型。用意されている計算ができなければ null。 */
private fun BinaryOperator.findType(left: Type, right: Type): Type? {
	val type = when {
		!isShift -> left commonWith right
		// シフトでは、右側は `int` のままで、結果は左側の型になる。
		right == Type.INT -> left
		else -> null
	}
	return type?.takeIf { accepts(it) }
}

/** 自動変換で両側を [type] に揃えた後、計算できるか。シフトでは、[type] は左側の型。オブジェクトの比較は含まない。 */
private fun BinaryOperator.accepts(type: Type): Boolean = when (this) {
	BinaryOperator.ADD -> type.isNumber || type == Type.STRING
	BinaryOperator.SUBTRACT, BinaryOperator.MULTIPLY, BinaryOperator.DIVIDE, BinaryOperator.REMAINDER,
	BinaryOperator.POWER,
	-> type.isNumber
	BinaryOperator.SHIFT_LEFT, BinaryOperator.SHIFT_RIGHT, BinaryOperator.UNSIGNED_SHIFT_RIGHT,
	BinaryOperator.AND, BinaryOperator.XOR, BinaryOperator.OR,
	-> type.isInteger
	BinaryOperator.EQUAL, BinaryOperator.NOT_EQUAL -> true
	BinaryOperator.SAME, BinaryOperator.NOT_SAME,
	BinaryOperator.RANGE, BinaryOperator.RANGE_UNTIL, BinaryOperator.IN, BinaryOperator.NOT_IN,
	-> false
	BinaryOperator.LESS, BinaryOperator.LESS_OR_EQUAL, BinaryOperator.GREATER, BinaryOperator.GREATER_OR_EQUAL,
	-> type.isNumber || type == Type.CHAR
	BinaryOperator.LOGICAL_AND, BinaryOperator.LOGICAL_OR -> type == Type.BOOL
}

/** 例外クラスの型か。 */
internal val Type.isException: Boolean
	get() = this is Type.Reference && symbol.isException

/** 互いにキャストできる型か。 */
private val Type.isCastable: Boolean
	get() = isNumber || this == Type.CHAR

/**
 * 接尾辞の無い数値の表記 [text] を、[type] の値にする。範囲に収まらなければ null。
 *
 * 0 ではない小数が、小さすぎて 0 に丸められるときも null を返す。
 */
private fun parseNumber(text: String, type: Type): Any? = when (type) {
	Type.BYTE -> parseInteger(text)?.takeIf { it in Byte.MIN_VALUE..Byte.MAX_VALUE }?.toByte()
	Type.SHORT -> parseInteger(text)?.takeIf { it in Short.MIN_VALUE..Short.MAX_VALUE }?.toShort()
	Type.INT -> parseInteger(text)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
	Type.LONG -> parseInteger(text)
	Type.FLOAT -> toDecimalNotation(text).toFloat().takeIf { it.isFinite() && (it != 0f || ZERO.matches(text)) }
	Type.DOUBLE -> toDecimalNotation(text).toDouble().takeIf { it.isFinite() && (it != 0.0 || ZERO.matches(text)) }
	else -> error("$type is not a number")
}

private fun parseInteger(text: String): Long? = when {
	"0x" in text -> text.replaceFirst("0x", "").toLongOrNull(16)
	"0b" in text -> text.replaceFirst("0b", "").toLongOrNull(2)
	else -> text.toLongOrNull()
}

/** 小数の表記 [text] を、Java が小数として読める表記にする。Java は 2 進数を読めず、16 進数では指数を省けない。 */
private fun toDecimalNotation(text: String): String {
	val sign = if (text.startsWith("-")) "-" else ""
	val unsigned = text.removePrefix("-")
	val mantissa = unsigned.substringBefore('p')
	// 16 進数の数字にも `0b` という並びがあるので、先頭だけで見分ける。
	val hexDigits = when {
		unsigned.startsWith("0x") -> mantissa.removePrefix("0x")
		unsigned.startsWith("0b") -> BigInteger(mantissa.removePrefix("0b"), 2).toString(16)
		else -> return text
	}
	return "${sign}0x${hexDigits}p${unsigned.substringAfter('p', "0")}"
}

/** データクラスのハッシュ値を計算するときに、次の定義フィールドのハッシュ値を足す前に掛ける数。 */
private const val HASH_FACTOR = 31

/** 値を返さずに終わったスクリプトの戻り値。 */
private const val DEFAULT_RESULT = 1

/** 行頭の語が、これに一致する文字だけなら、直後に埋め込んだ値と合わせて 1 つのコマンドの名前になりうる。 */
private val COMMAND_NAME = Regex("[A-Za-z0-9_.:-]*")

private val ZERO = Regex("""-?(?:0[xb]0+(?:p.*)?|[0.]+(?:e.*)?)""")

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.math.BigInteger
import java.util.BitSet

/** 構文木の型と名前を調べ、検査済みの木にする。間違いは [errors] に集める。 */
internal class Checker(private val source: SourceFile, private val host: CompilerHost) {
	val errors = mutableListOf<CompileError>()

	/** 使える関数。間違いがあって呼び出し方が分からないものは null。 */
	private val functions = mutableMapOf<String, Function?>()

	/** 調べている関数。トップレベルのコードでは null。 */
	private var function: Function? = null

	/** 調べている関数の引数。 */
	private var parameters = emptyList<LocalVariable>()

	/** 調べているデフォルト値から使えない、同じ関数の引数の名前。デフォルト値の外では空。 */
	private var unusableParameters = emptySet<String>()

	private var locals = Locals()

	private val constantEvaluator = ConstantEvaluator()

	/** コマンド行と修飾に埋め込んだ定数の式を計算する。間違いを報告しないので、[constantEvaluator] とは分ける。 */
	private val commandEvaluator = ConstantEvaluator()

	/** 関数の中から使えない、トップレベルの変数。トップレベルのコードを調べ終わるまでは空。 */
	private var topLevelVariables = emptyMap<String, LocalVariable>()

	/** 今の行で使える変数。 */
	private var variables = mutableMapOf<String, LocalVariable>()

	/** 今の行で使える定数。[variables] と同じ名前は入らない。 */
	private var constants = mutableMapOf<String, CheckedExpression.Constant>()

	/** 今の行を囲む `while` と execute 的構文。内側のものほど後に並ぶ。 */
	private val loops = mutableListOf<Loop>()

	/** 最初の要素は、トップレベルのコードを持つ `main`。 */
	fun check(script: Script): List<CheckedFunction> {
		checkPackage(script.packageDeclaration)
		for (declaration in script.functions) addFunction(declaration)

		val header = FunctionHeader("main", script.parameters, listOf(Type.INT))
		checkDefaultOrder(header)
		val function = createFunction(header)
		parameters = addParameters(header)
		val statements = script.statements.mapNotNull { checkStatement(it) }
		AssignmentChecker(::report).checkBlock(statements)
		// 最後まで進んだときは、値の無い `return` と同じ値を返す。
		val main = CheckedFunction(1, function, parameters, statements + returnDefault(1), locals)

		// トップレベルの定数は、宣言の位置によらず、すべての関数で使える。
		topLevelVariables = variables
		val topLevelConstants = constants
		variables = mutableMapOf()
		return listOf(main) + createShortMains(header, function) + checkDefaults(header, function) + script.functions.flatMap { declaration ->
			variables = mutableMapOf()
			constants = topLevelConstants.toMutableMap()
			checkFunction(declaration)
		}
	}

	/** スクリプト名が名前の規則に合い、[declaration] がフォルダの構成と一致することを確かめる。 */
	private fun checkPackage(declaration: PackageDeclaration?) {
		val names = source.className.split('.')
		for (name in names) {
			if (!isValidName(name)) report(1, ErrorKind.INVALID_SCRIPT_NAME, name)
		}
		val folders = names.dropLast(1)
		val expected = folders.joinToString(".")
		when {
			folders.isEmpty() -> if (declaration != null) report(declaration.line, ErrorKind.UNEXPECTED_PACKAGE)
			// フォルダの名前を直すと、正しい `package` も変わる。
			!folders.all(::isValidName) -> {}
			declaration == null -> report(1, ErrorKind.MISSING_PACKAGE, expected)
			declaration.name != null && declaration.name != expected ->
				report(declaration.line, ErrorKind.PACKAGE_MISMATCH, expected)
		}
	}

	/** [header] の引数を後ろから省略できる数ごとに、残りをデフォルト値にして [main] を呼ぶ、短い引数の `main` を作る。 */
	private fun createShortMains(header: FunctionHeader, main: Function): List<CheckedFunction> {
		val optionalCount = header.parameters.takeLastWhile { it.default != null }.size
		return (1..optionalCount).map { omittedCount ->
			val locals = Locals()
			val variables = header.parameters.dropLast(omittedCount).map { locals.add(it.type, isReadOnly = true) }
			val defaults = main.parameters.takeLast(omittedCount).mapNotNull { it.default }
			val arguments = variables.map { CheckedExpression.Variable(1, it) } +
				defaults.map { CheckedExpression.Call(1, it, emptyList()) }
			val call = CheckedStatement.Return(1, listOf(CheckedExpression.Call(1, main, arguments)))
			val function = Function("main", main.parameters.dropLast(omittedCount), main.returnTypes)
			CheckedFunction(1, function, variables, listOf(call), locals)
		}
	}

	private fun addFunction(declaration: FunctionDeclaration) {
		val header = declaration.header
		// どの名前のつもりか分からないので、どれを呼び出してもエラーを追加しない。
		for (name in header.otherNames) functions.putIfAbsent(name, null)
		val name = header.name ?: return
		val isReserved = name == "main" || name in STANDARD_FUNCTIONS
		val isDuplicate = name in functions
		if (isReserved) {
			report(declaration.line, ErrorKind.RESERVED_FUNCTION_NAME, name)
		} else if (isDuplicate) {
			report(declaration.line, ErrorKind.DUPLICATE_FUNCTION, name)
		}
		val isOrdered = checkDefaultOrder(header)
		val hasDuplicateParameter = header.parameters.distinctBy { it.name }.size < header.parameters.size
		// どの定義や引数のつもりか分からないときは、呼び出しの間違いを報告しない。
		val isUnknown = isReserved || isDuplicate || Type.UNKNOWN in header.returnTypes ||
			!isOrdered || hasDuplicateParameter
		functions[name] = if (isUnknown) null else createFunction(header)
	}

	/** デフォルト値の無い引数が、デフォルト値のある引数より後にあれば、報告して false を返す。 */
	private fun checkDefaultOrder(header: FunctionHeader): Boolean {
		val required = header.parameters.dropWhile { it.default == null }.find { it.default == null } ?: return true
		report(required.line, ErrorKind.MISSING_DEFAULT_VALUE, required.name)
		return false
	}

	private fun createFunction(header: FunctionHeader): Function {
		val name = header.name.orEmpty()
		val parameters = header.parameters.map { parameter ->
			// `:` は言語の名前に使えないので、スクリプトの関数と重ならない。
			val default = parameter.default?.let { Function("$name:${parameter.name}", emptyList(), listOf(parameter.type)) }
			FunctionParameter(parameter.name, parameter.type, default)
		}
		return Function(name, parameters, header.returnTypes)
	}

	/** [declaration] の関数と、そのデフォルト値を計算する関数を調べる。 */
	private fun checkFunction(declaration: FunctionDeclaration): List<CheckedFunction> {
		val header = declaration.header
		val name = header.name.orEmpty()
		val checked = createFunction(header)
		val defaults = checkDefaults(header, checked)
		function = checked
		locals = Locals()
		parameters = addParameters(header)
		val statements = checkBlock(declaration.body)
		val assignmentChecker = AssignmentChecker(::report)
		assignmentChecker.checkBlock(statements)
		val needsReturn = checked.returnTypes.isNotEmpty() && Type.UNKNOWN !in checked.returnTypes
		if (needsReturn && assignmentChecker.isEndReached && !declaration.hasSyntaxError) {
			report(declaration.line, ErrorKind.MISSING_RETURN, name)
		}
		return defaults + CheckedFunction(declaration.line, checked, parameters, statements, locals)
	}

	/** [header] の引数を、読み取り専用の変数として使えるようにする。 */
	private fun addParameters(header: FunctionHeader): List<LocalVariable> = header.parameters.map { parameter ->
		val isDuplicate = parameter.name in variables || parameter.name in constants
		if (isDuplicate) report(parameter.line, ErrorKind.DUPLICATE_VARIABLE, parameter.name)
		constants -= parameter.name
		val variable = locals.add(if (isDuplicate) Type.UNKNOWN else parameter.type, isReadOnly = true)
		variables[parameter.name] = variable
		variable
	}

	/**
	 * [header] のデフォルト値を、1 つずつ別の関数として調べる。
	 *
	 * 呼び出し元に式を展開すると、デフォルト値の中の呼び出しがさらにデフォルト値を使うときに、コードの量が際限なく増える。
	 */
	private fun checkDefaults(header: FunctionHeader, function: Function): List<CheckedFunction> {
		unusableParameters = header.parameters.map { it.name }.toSet()
		val defaults = header.parameters.zip(function.parameters).mapNotNull { (declaration, parameter) ->
			val expression = declaration.default ?: return@mapNotNull null
			val default = parameter.default ?: return@mapNotNull null
			locals = Locals()
			val value = checkValue(expression, declaration.type)
			val statement = CheckedStatement.Return(expression.line, listOf(value))
			CheckedFunction(expression.line, default, emptyList(), listOf(statement), locals)
		}
		unusableParameters = emptySet()
		return defaults
	}

	/** [statements] を調べ、その中で宣言された変数と定数を、使えない状態に戻す。 */
	private fun checkBlock(statements: List<Statement>): List<CheckedStatement> {
		val outerVariables = variables
		val outerConstants = constants
		variables = outerVariables.toMutableMap()
		constants = outerConstants.toMutableMap()
		val checked = statements.mapNotNull { checkStatement(it) }
		variables = outerVariables
		constants = outerConstants
		return checked
	}

	private fun checkStatement(statement: Statement): CheckedStatement? = when (statement) {
		is Statement.Command -> checkCommand(statement)
		is Statement.Evaluate -> CheckedStatement.Evaluate(statement.line, checkExpression(statement.expression))
		is Statement.Declare -> checkDeclare(statement)
		is Statement.Receive -> checkReceive(statement)
		is Statement.If -> {
			val branches = statement.branches.map { branch ->
				CheckedBranch(branch.condition?.let { checkValue(it, Type.BOOL) }, checkBlock(branch.body))
			}
			CheckedStatement.If(statement.line, branches)
		}
		is Statement.When ->
			CheckedStatement.When(statement.line, checkSelection(statement.subject, statement.cases) { checkBlock(it) })
		is Statement.While -> checkWhile(statement)
		is Statement.SourceBlock -> checkSourceBlock(statement)
		is Statement.Jump -> checkJump(statement)
		is Statement.Return -> checkReturn(statement)
		is Statement.Pass -> null
		is Statement.InvalidDeclare -> {
			for (name in statement.names) addUnknownVariable(name)
			null
		}
		is Statement.Invalid -> unreadable(statement.line)
	}

	/** 代入や `break` が書かれていたかもしれない、間違いのある文。 */
	private fun unreadable(line: Int) = CheckedStatement.Evaluate(line, CheckedExpression.Invalid(line, parts = null))

	private fun checkWhile(statement: Statement.While): CheckedStatement {
		val line = statement.line
		for (label in statement.labels) {
			if (loops.any { label in it.labels }) report(line, ErrorKind.DUPLICATE_LABEL, label)
		}
		val condition = statement.condition?.let { checkValue(it, Type.BOOL) } ?: CheckedExpression.Invalid(line)
		val loop = Loop(statement.labels)
		loops += loop
		val body = checkBlock(statement.body)
		loops.removeLast()
		return CheckedStatement.While(line, loop, condition, body)
	}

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
		val body = checkBlock(statement.body)
		loops.removeLast()
		return CheckedStatement.SourceBlock(line, loop, modifiers, locals.commandText, body)
	}

	private fun checkJump(statement: Statement.Jump): CheckedStatement {
		val label = statement.label
		val loop = loops.lastOrNull { label == null || label in it.labels }
		when {
			loop != null -> return CheckedStatement.Jump(statement.line, statement.kind, loop)
			label == null || loops.isEmpty() -> report(statement.line, ErrorKind.JUMP_OUTSIDE_LOOP, statement.kind.keyword)
			else -> report(statement.line, ErrorKind.UNKNOWN_LABEL, label)
		}
		return unreadable(statement.line)
	}

	private fun checkReturn(statement: Statement.Return): CheckedStatement {
		val line = statement.line
		val expressions = statement.values
		val function = function
		if (function == null) {
			val value = expressions.firstOrNull() ?: return returnDefault(line)
			if (expressions.size == 1) return CheckedStatement.Return(line, listOf(checkValue(value, Type.INT)))
			report(line, ErrorKind.TOO_MANY_SCRIPT_RESULTS, "${expressions.size}")
			return CheckedStatement.Return(line, expressions.map { checkValue(it, Type.UNKNOWN) })
		}

		val types = function.returnTypes
		if (Type.UNKNOWN in types) return CheckedStatement.Return(line, expressions.map { checkValue(it, Type.UNKNOWN) })
		if (expressions.size == types.size) {
			return CheckedStatement.Return(line, expressions.zip(types) { value, type -> checkValue(value, type) })
		}

		// どの戻り値のつもりか分からないので、型は調べない。
		val values = expressions.map { checkExpression(it, Type.UNKNOWN) }
		val multiple = values.find { it.type == Type.MULTIPLE }
		if (multiple != null && types.isNotEmpty()) {
			// 数が違う原因は、複数の戻り値をそのまま返そうとしたことにある。
			report(multiple.line, ErrorKind.MULTIPLE_RETURN_VALUES, "${multiple.valueTypes.size}")
		} else if (expressions.none { value -> value is Expression.When && value.cases.any { it.content == null } }) {
			// `when` に読み取れない値があれば、複数の値を選ぼうとしたのかもしれない。
			report(line, ErrorKind.WRONG_RETURN_COUNT, function.name, "${types.size}", "${values.size}")
		}
		return CheckedStatement.Return(line, values)
	}

	/** 値の無い、トップレベルの `return`。 */
	private fun returnDefault(line: Int) =
		CheckedStatement.Return(line, listOf(CheckedExpression.Constant(line, Type.INT, DEFAULT_RESULT)))

	private fun checkCommand(statement: Statement.Command): CheckedStatement {
		val line = statement.line
		val command = foldConstants(checkExpression(statement.command))
		if (command is CheckedExpression.Constant) {
			val text = toText(command.value)
			if (text.substringBefore(' ') !in source.externalCommands) {
				host.findCommandError(text)?.let { report(line, ErrorKind.INVALID_COMMAND, it) }
			}
		} else if (command is CheckedExpression.Template) {
			val leading = command.parts.takeWhile { it is CheckedExpression.Constant }
			val start = leading.filterIsInstance<CheckedExpression.Constant>().joinToString("") { toText(it.value) }
			val head = start.substringBefore(' ')
			// 直後に値が埋め込まれていれば、語の一部しか分からない。コマンドの名前に使わない文字があるときだけ調べる。
			val isChecked = head !in source.externalCommands && (head.length < start.length || !COMMAND_NAME.matches(head))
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
		val value = statement.value?.let { checkValue(it, statement.type) }
		val constant = if (statement.kind == DeclarationKind.CONST) value?.let { checkConstant(it) } else null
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
		if (statement.kind == DeclarationKind.CONST) {
			addUnknownVariable(name)
			return CheckedStatement.InvalidConstant(line, value ?: CheckedExpression.Invalid(line))
		}
		val type = statement.type ?: value?.type ?: Type.UNKNOWN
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
		val errorCount = errors.size
		val value = checkExpression(statement.value)
		val types = value.valueTypes
		if (value.type == Type.NONE) {
			report(value.line, ErrorKind.NO_RETURN_VALUE)
		} else if (value.type != Type.UNKNOWN && types.size != names.size && errors.size == errorCount) {
			// 式に間違いがあれば、直すと値の数も変わるかもしれない。
			report(line, ErrorKind.WRONG_VARIABLE_COUNT, "${types.size}", "${names.size}")
		}

		val hasTypes = value.type == Type.MULTIPLE && types.size == names.size
		var hasDuplicate = false
		val declared = names.mapIndexed { index, name ->
			if (name == null) return@mapIndexed null
			val isDuplicate = name in variables || name in constants
			if (isDuplicate) report(line, ErrorKind.DUPLICATE_VARIABLE, name)
			hasDuplicate = hasDuplicate || isDuplicate
			if (isDuplicate || !hasTypes) {
				addUnknownVariable(name)
				return@mapIndexed null
			}
			locals.add(types[index], isReadOnly = statement.kind == DeclarationKind.VAL).also { variables[name] = it }
		}
		return when {
			// 宣言済みの変数への代入のつもりだったかもしれない。
			hasDuplicate -> unreadable(line)
			!hasTypes -> CheckedStatement.Evaluate(line, CheckedExpression.Invalid(line, listOf(value)))
			else -> CheckedStatement.Receive(line, value, declared)
		}
	}

	/** 定数の値 [value] を計算する。計算できなければ null。 */
	private fun checkConstant(value: CheckedExpression): CheckedExpression.Constant? {
		val result = try {
			constantEvaluator.evaluate(value)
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
		if (topLevelVariable?.type == Type.UNKNOWN) return topLevelVariable
		report(line, if (topLevelVariable == null) ErrorKind.UNKNOWN_VARIABLE else ErrorKind.TOP_LEVEL_VARIABLE, name)
		return null
	}

	/** 代入か増減の対象の変数。代入できない名前なら、エラーを報告して null を返す。`val` はここでは調べない。 */
	private fun findTarget(target: Expression.Variable): LocalVariable? {
		if (target.name in constants) {
			report(target.line, ErrorKind.CONSTANT_ASSIGNMENT, target.name)
			return null
		}
		val variable = findVariable(target.line, target.name)
		if (variable !in parameters) return variable
		report(target.line, ErrorKind.PARAMETER_ASSIGNMENT, target.name)
		return null
	}

	/**
	 * 値の無い式と、複数の値を返す呼び出しも受け付ける。値が必要な場所では [checkValue] か [checkOperand] を使う。
	 *
	 * [required] は、この場所に必要な型。リテラルの型を選ぶためだけに使い、式の型が違ってもエラーにしない。
	 */
	private fun checkExpression(expression: Expression, required: Type? = null): CheckedExpression = when (expression) {
		is Expression.BoolLiteral -> CheckedExpression.Constant(expression.line, Type.BOOL, expression.value)
		is Expression.StringLiteral -> CheckedExpression.Constant(expression.line, Type.STRING, expression.value)
		is Expression.Template -> checkTemplate(expression)
		is Expression.CharLiteral -> CheckedExpression.Constant(expression.line, Type.CHAR, expression.value)
		is Expression.NumberLiteral -> checkNumber(expression, required)
		is Expression.Variable -> constants[expression.name]
			?.let { CheckedExpression.Constant(expression.line, it.type, it.value) }
			?: findVariable(expression.line, expression.name)?.let { CheckedExpression.Variable(expression.line, it) }
			?: CheckedExpression.Invalid(expression.line)
		is Expression.Call -> checkCall(expression)
		is Expression.Unary -> checkUnary(expression, required)
		is Expression.Binary -> checkBinary(expression)
		is Expression.Conditional -> checkConditional(expression, required)
		is Expression.When -> checkWhen(expression, required)
		is Expression.Cast -> checkCast(expression)
		is Expression.Assign -> checkAssign(expression)
		is Expression.Increment -> checkIncrement(expression)
	}

	/** 値のある式を調べる。[required] があれば、その型の値にする。 */
	private fun checkValue(expression: Expression, required: Type? = null): CheckedExpression {
		val value = checkOperand(expression, required)
		return when {
			required == null || value.type == required -> value
			required == Type.UNKNOWN || value.type == Type.UNKNOWN -> value
			value.type widensTo required -> value.convertTo(required)
			else -> invalid(
				expression.line, ErrorKind.TYPE_MISMATCH, required.sourceName, value.type.sourceName,
				parts = listOf(value),
			)
		}
	}

	private fun checkTemplate(template: Expression.Template): CheckedExpression {
		val parts = template.parts.map { checkValue(it) }
		// 定数だけを埋め込んだ結果は、埋め込みの無い文字列と同じように扱う。
		val constants = parts.filterIsInstance<CheckedExpression.Constant>()
		if (constants.size == parts.size) return joinConstants(template.line, constants)
		if (parts.any { it.type == Type.UNKNOWN }) return CheckedExpression.Invalid(template.line, parts)
		val texts = parts.map { part ->
			if (part is CheckedExpression.Constant) {
				CheckedExpression.Constant(part.line, Type.STRING, toText(part.value))
			} else {
				CheckedExpression.ToText(part.line, part)
			}
		}
		return CheckedExpression.Template(template.line, texts)
	}

	private fun joinConstants(line: Int, constants: List<CheckedExpression.Constant>): CheckedExpression {
		val text = try {
			constantEvaluator.join(line, constants.map { toText(it.value) })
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

	private fun checkUnary(unary: Expression.Unary, required: Type?): CheckedExpression {
		val operator = unary.operator
		val value = checkOperand(unary.value, required.takeIf { operator.isSign })
		return when {
			value.type == Type.UNKNOWN -> CheckedExpression.Invalid(unary.line, listOf(value))
			!operator.accepts(value.type) ->
				invalid(unary.line, ErrorKind.INVALID_OPERAND, operator.symbol, value.type.sourceName, parts = listOf(value))
			operator == UnaryOperator.PLUS -> value
			else -> CheckedExpression.Unary(unary.line, operator, value)
		}
	}

	private fun checkBinary(binary: Expression.Binary): CheckedExpression {
		val operator = binary.operator
		// 整数だけの演算では、リテラルを相手の型に合わせない。
		val operands = checkOperands(binary.left, binary.right, canWiden = operator.accepts(Type.FLOAT))
		val (left, right) = operands
		if (operands.any { it.type == Type.UNKNOWN }) return CheckedExpression.Invalid(binary.line, operands)

		// シフトでは、右側は `int` のままで、結果は左側の型になる。
		val type = when {
			!operator.isShift -> left.type commonWith right.type
			right.type == Type.INT -> left.type
			else -> null
		}
		if (type == null || !operator.accepts(type)) {
			return invalid(
				binary.line, ErrorKind.INVALID_OPERANDS,
				operator.symbol, left.type.sourceName, right.type.sourceName,
				parts = operands,
			)
		}
		val convertedRight = if (operator.isShift) right else right.convertTo(type)
		return CheckedExpression.Binary(binary.line, operator, left.convertTo(type), convertedRight)
	}

	/** 1 つの計算で使う 2 つの値を調べ、[left]、[right] の順に返す。[canWiden] なら、リテラルを相手の型に合わせて読む。 */
	private fun checkOperands(left: Expression, right: Expression, canWiden: Boolean): List<CheckedExpression> {
		val rightLiteral = right.literalType
		if (!canWiden || left.literalType == null || rightLiteral != null) {
			val checkedLeft = checkOperand(left, rightLiteral.takeIf { canWiden })
			return listOf(checkedLeft, checkOperand(right, checkedLeft.type.takeIf { canWiden }))
		}
		// 左のリテラルの型は、右の型で決まる。
		val checkedRight = checkOperand(right)
		return listOf(checkOperand(left, checkedRight.type), checkedRight)
	}

	private fun checkConditional(conditional: Expression.Conditional, required: Type?): CheckedExpression {
		val line = conditional.line
		val condition = checkValue(conditional.condition, Type.BOOL)
		val whenTrue = checkChoice(conditional.whenTrue, required)
		val whenFalse = checkChoice(conditional.whenFalse, required)
		val result = CheckedExpression.Conditional(line, condition, whenTrue, whenFalse)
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

	private fun checkWhen(expression: Expression.When, required: Type?): CheckedExpression {
		val errorCount = errors.size
		val selection = checkSelection(expression.subject, expression.cases) { content ->
			content?.let { checkChoice(it, required) } ?: CheckedExpression.Invalid(expression.line)
		}
		val contents = selection.cases.map { it.content }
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
		val isInvalid = errors.size > errorCount || (contents + operands).any { it.type == Type.UNKNOWN }
		val result = CheckedExpression.When(expression.line, type ?: Type.UNKNOWN, selection)
		return if (type == null || isInvalid) CheckedExpression.Invalid(expression.line, listOf(result)) else result
	}

	/** `when` の [subject] と [cases] の値を、`==` と同じ規則で比べられるようにする。中身は [checkContent] で調べる。 */
	private fun <T, R> checkSelection(
		subject: Expression?,
		cases: List<Case<T>>,
		checkContent: (T) -> R,
	): Selection<R> {
		// 調べる値のリテラルの型は `case` の値で決まるので、先に調べる。
		val literalType = subject?.literalType
		val values = cases.flatMap { it.values.orEmpty() }
		val checkedValues = values
			.filter { literalType != null && it.literalType == null }
			.associateWith { checkOperand(it) }
		val subjectTypes = values.mapNotNull { value ->
			val type = value.literalType ?: checkedValues[value]?.type
			if (type == Type.UNKNOWN) type else type?.let { literalType?.commonWith(it) }
		}.distinct()
		// 複数の型と比べるリテラルは、どの型の値も表せる `double` で計算しておき、`float` とは `float` に変換して比べる。
		val hasManyTypes = subjectTypes.size > 1
		val required = if (hasManyTypes) Type.DOUBLE else subjectTypes.singleOrNull()
		val checkedSubject = subject?.let { checkOperand(it, required) } ?: CheckedExpression.Invalid(0)
		val subjectType = checkedSubject.type

		val checkedCases = cases.map { case ->
			val operands = case.values?.map { value ->
				val valueType = value.literalType ?: checkedValues[value]?.type
				val isFloat = hasManyTypes && valueType != null && literalType?.commonWith(valueType) == Type.FLOAT
				val comparedType = if (isFloat) Type.FLOAT else subjectType
				val operand = checkedValues[value] ?: checkOperand(value, comparedType)
				if (subjectType == Type.UNKNOWN || operand.type == Type.UNKNOWN) return@map operand

				val type = comparedType commonWith operand.type
				type?.let { operand.convertTo(it) } ?: invalid(
					value.line, ErrorKind.INVALID_OPERANDS,
					BinaryOperator.EQUAL.symbol, subjectType.sourceName, operand.type.sourceName,
					parts = listOf(operand),
				)
			}
			CheckedCase(operands, checkContent(case.content))
		}
		return Selection(checkedSubject, locals.add(subjectType, isReadOnly = true), checkedCases)
	}

	/** 値のある式を調べる。[checkValue] と違い、[required] の型の値にはしない。 */
	private fun checkOperand(expression: Expression, required: Type? = null): CheckedExpression {
		val value = checkChoice(expression, required)
		if (value.type != Type.NONE) return value
		return invalid(expression.line, ErrorKind.NO_RETURN_VALUE, parts = listOf(value))
	}

	/** 値が 1 つか、値の無い式を調べる。 */
	private fun checkChoice(expression: Expression, required: Type?): CheckedExpression {
		val value = checkExpression(expression, required)
		if (value.type != Type.MULTIPLE) return value
		return invalid(value.line, ErrorKind.MULTIPLE_RETURN_VALUES, "${value.valueTypes.size}", parts = listOf(value))
	}

	private fun checkCast(cast: Expression.Cast): CheckedExpression {
		val value = checkValue(cast.value)
		val from = value.type
		val to = cast.type
		return when {
			from == Type.UNKNOWN -> CheckedExpression.Invalid(cast.line, listOf(value))
			from == to || from.isCastable && to.isCastable -> value.convertTo(to)
			else -> invalid(cast.line, ErrorKind.INVALID_CAST, from.sourceName, to.sourceName, parts = listOf(value))
		}
	}

	private fun checkAssign(assign: Expression.Assign): CheckedExpression {
		val target = assign.target
		val variable = findTarget(target)
		if (variable == null) {
			checkValue(assign.value, Type.UNKNOWN)
			return CheckedExpression.Invalid(assign.line, parts = null)
		}

		if (variable.isReadOnly && variable.hasInitialValue) report(target.line, ErrorKind.READ_ONLY_VARIABLE, target.name)
		val value = assign.operator?.let { Expression.Binary(assign.line, it, target, assign.value) } ?: assign.value
		return CheckedExpression.Assign(target.line, variable, checkValue(value, variable.type))
	}

	private fun checkIncrement(increment: Expression.Increment): CheckedExpression {
		val line = increment.line
		val target = increment.target
		val operator = increment.operator
		val variable = findTarget(target) ?: return CheckedExpression.Invalid(line)
		val type = variable.type
		if (type == Type.UNKNOWN) return CheckedExpression.Invalid(line)
		if (!type.isNumber) return invalid(line, ErrorKind.INVALID_OPERAND, operator.symbol.repeat(2), type.sourceName)

		if (variable.isReadOnly && variable.hasInitialValue) report(target.line, ErrorKind.READ_ONLY_VARIABLE, target.name)
		val one = CheckedExpression.Constant(line, type, parseNumber("1", type) ?: return CheckedExpression.Invalid(line))
		val value = CheckedExpression.Binary(line, operator, CheckedExpression.Variable(target.line, variable), one)
		return CheckedExpression.Assign(target.line, variable, value, increment.isPostfix)
	}

	private fun checkCall(call: Expression.Call): CheckedExpression {
		val line = call.line
		if (call.receiver != null) return checkFormat(call, call.receiver)
		return when (call.name) {
			in functions -> {
				val function = functions[call.name] ?: return CheckedExpression.Invalid(line, checkUnknownArguments(call))
				checkArguments(call, function.parameters) { CheckedExpression.Call(line, function, it) }
			}
			"print" -> checkArguments(call, listOf(FunctionParameter("value", type = null))) { (value) ->
				CheckedExpression.Print(line, CheckedExpression.ToText(value.line, value))
			}
			"run" -> checkArguments(call, listOf(FunctionParameter("command", Type.STRING))) { (command) ->
				CheckedExpression.Run(line, command, locals.commandText)
			}
			"runOrThrow" -> checkArguments(call, listOf(FunctionParameter("command", Type.STRING))) { (command) ->
				CheckedExpression.RunOrThrow(line, command)
			}
			"test" -> checkArguments(call, listOf(FunctionParameter("condition", Type.STRING))) { (condition) ->
				checkTest(line, condition)
			}
			"max" -> checkNumberFunction(call, NumberFunction.MAX)
			"min" -> checkNumberFunction(call, NumberFunction.MIN)
			"floorDiv" -> checkNumberFunction(call, NumberFunction.FLOOR_DIV)
			"floorMod" -> checkNumberFunction(call, NumberFunction.FLOOR_MOD)
			else -> invalid(line, ErrorKind.UNKNOWN_FUNCTION, call.name, parts = checkUnknownArguments(call))
		}
	}

	/** 2 つの引数の型を、二項演算と同じ規則で揃える。 */
	private fun checkNumberFunction(call: Expression.Call, function: NumberFunction): CheckedExpression {
		val line = call.line
		val canWiden = !function.isIntegerOnly
		return checkArguments(
			call,
			listOf(FunctionParameter("a", type = null), FunctionParameter("b", type = null)),
			checkValues = { (first, second), _ -> checkOperands(first, second, canWiden) },
		) { operands ->
			val (left, right) = operands
			val type = left.type commonWith right.type
			when {
				operands.any { it.type == Type.UNKNOWN } -> CheckedExpression.Invalid(line, operands)
				type == null || !type.isNumber || !canWiden && !type.isInteger -> invalid(
					line, ErrorKind.INVALID_OPERANDS,
					call.name, left.type.sourceName, right.type.sourceName,
					parts = operands,
				)
				else -> CheckedExpression.Calculate(line, function, left.convertTo(type), right.convertTo(type))
			}
		}
	}

	/** [receiver] の後に書かれた `format` の呼び出しを調べる。 */
	private fun checkFormat(call: Expression.Call, receiver: Expression): CheckedExpression {
		val line = call.line
		val value = checkOperand(receiver)
		val type = value.type
		if (type != Type.UNKNOWN && type != Type.FLOAT && type != Type.DOUBLE) {
			report(line, ErrorKind.INVALID_OPERAND, call.name, type.sourceName)
			return CheckedExpression.Invalid(line, listOf(value) + checkUnknownArguments(call))
		}
		val result = checkArguments(call, listOf(FunctionParameter("digits", Type.INT))) { (digits) ->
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
	 * [checkValues] は、書かれた順の引数の式と、それぞれに対応する [parameters] の要素を受け取り、式を順に調べる。
	 */
	private fun checkArguments(
		call: Expression.Call,
		parameters: List<FunctionParameter>,
		checkValues: (List<Expression>, List<FunctionParameter>) -> List<CheckedExpression> = { expressions, targets ->
			expressions.zip(targets) { expression, target -> checkValue(expression, target.type) }
		},
		create: (List<CheckedExpression>) -> CheckedExpression,
	): CheckedExpression {
		val line = call.line
		val matched = matchArguments(call, parameters)
			?: return CheckedExpression.Invalid(line, checkUnknownArguments(call))

		// 計算する順に並べる。デフォルト値は、書かれた引数の後に計算する。
		val values = linkedMapOf<FunctionParameter, CheckedExpression>()
		val targets = call.arguments.map(matched::getValue)
		values += targets.zip(checkValues(call.arguments.map { it.value }, targets))
		for (parameter in parameters) {
			if (parameter in values || parameter.default == null) continue
			values[parameter] = CheckedExpression.Call(line, parameter.default, emptyList())
		}

		// 定数は、いつ計算しても結果が変わらない。
		val ordered = values.keys.filter { values[it] !is CheckedExpression.Constant }
		if (ordered == parameters.filter { it in ordered }) return create(parameters.map(values::getValue))

		val temporaries = ordered.map { parameter ->
			val value = values.getValue(parameter)
			val variable = locals.add(value.type, isReadOnly = true)
			values[parameter] = CheckedExpression.Variable(value.line, variable)
			CheckedExpression.Assign(value.line, variable, value)
		}
		return CheckedExpression.WithTemporaries(line, temporaries, create(parameters.map(values::getValue)))
	}

	/** 名前付きの引数を先に、残りを順に、[parameters] に当てはめる。間違いがあれば、報告して null を返す。 */
	private fun matchArguments(
		call: Expression.Call,
		parameters: List<FunctionParameter>,
	): Map<Argument, FunctionParameter>? {
		val errorCount = errors.size
		val matched = mutableMapOf<Argument, FunctionParameter>()
		val (positional, named) = call.arguments.partition { it.name == null }
		for (argument in named) {
			val name = argument.name.orEmpty()
			val parameter = parameters.find { it.name == name }
			if (parameter == null) {
				report(argument.line, ErrorKind.UNKNOWN_ARGUMENT, call.name, name)
			} else if (parameter in matched.values) {
				report(argument.line, ErrorKind.DUPLICATE_ARGUMENT, call.name, name)
			} else {
				matched[argument] = parameter
			}
		}

		val rest = parameters - matched.values.toSet()
		val extra = positional.getOrNull(rest.size)
		if (extra != null) {
			report(
				extra.line, ErrorKind.TOO_MANY_ARGUMENTS,
				call.name, "${parameters.size}", "${call.arguments.size}",
			)
		}
		matched += positional.zip(rest)
		val missing = rest.drop(positional.size).filter { it.default == null }
		// 名前の間違いがあれば、その引数に渡すつもりだったかもしれない。
		if (missing.isNotEmpty() && errors.size == errorCount) {
			report(call.line, ErrorKind.MISSING_ARGUMENT, call.name, missing.joinToString { it.name })
		}
		return matched.takeIf { errors.size == errorCount }
	}

	/** どの引数に渡す値か分からない式を調べる。 */
	private fun checkUnknownArguments(call: Expression.Call): List<CheckedExpression> =
		call.arguments.map { checkValue(it.value, Type.UNKNOWN) }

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

	private fun report(line: Int, kind: ErrorKind, vararg args: String) {
		errors += CompileError(source.path, line, kind, args.toList())
	}
}

/**
 * 初期値の無い変数の、ある場所まで来たときの状態。変数を宣言する前は、どちらの集合にも入らない。
 *
 * 集合の要素は [LocalVariable.index]。変数が多くても複製に時間がかからないように、ビットで表す。作った後は変更しない。
 *
 * @property unassigned 値が入っていない可能性のある変数。ほかの変数には、必ず値が入っている。
 * @property assigned 値が入っている可能性のある変数。
 */
private class Assignments(val unassigned: BitSet, val assigned: BitSet)

private operator fun BitSet.contains(variable: LocalVariable): Boolean = this[variable.index]

private operator fun BitSet.plus(variable: LocalVariable): BitSet = copy().apply { set(variable.index) }

private operator fun BitSet.minus(variable: LocalVariable): BitSet = copy().apply { clear(variable.index) }

private operator fun BitSet.plus(other: BitSet): BitSet = copy().apply { or(other) }

private fun BitSet.copy() = clone() as BitSet

/** 2 つの道筋が合流した後の状態。到達しない道筋は null で表し、結果に影響しない。 */
private infix fun Assignments?.or(other: Assignments?): Assignments? = when {
	this == null || this === other -> other
	other == null -> this
	else -> Assignments(unassigned + other.unassigned, assigned + other.assigned)
}

/**
 * 1 つの関数の中身を実行する順にたどり、値が入っていない可能性のある変数の使用と、`val` への 2 回目の代入を調べる。
 *
 * [Checker] はリテラルの型を決めるために実行と違う順で式を調べることがあるので、検査済みの木を別にたどる。
 */
private class AssignmentChecker(private val report: (line: Int, kind: ErrorKind, name: String) -> Unit) {
	/** 今の場所の状態。到達しない場所では null で、間違いを報告しない。 */
	private var state: Assignments? = NOTHING_DECLARED

	/** 一番内側の `while` か execute 的構文の外で宣言された変数。ブロックの中で代入すると、2 回以上実行される可能性がある。 */
	private var outerVariables = BitSet()

	/** `while` か execute 的構文を `break` で抜けるときの状態。 */
	private val breakStates = mutableMapOf<Loop, Assignments?>()

	private val names = mutableMapOf<LocalVariable, String>()

	/** 間違いを報告済みの定数の式を調べているか。 */
	private var isInInvalidConstant = false

	/** [checkBlock] で調べた文の後に到達する可能性があるか。 */
	val isEndReached: Boolean
		get() = state != null

	fun checkBlock(statements: List<CheckedStatement>) {
		for (statement in statements) checkStatement(statement)
	}

	private fun checkStatement(statement: CheckedStatement) {
		when (statement) {
			is CheckedStatement.Command -> checkExpression(statement.command)
			is CheckedStatement.Evaluate -> checkExpression(statement.expression)
			is CheckedStatement.InvalidConstant -> {
				isInInvalidConstant = true
				checkExpression(statement.value)
				isInInvalidConstant = false
			}
			is CheckedStatement.Receive -> checkExpression(statement.value)
			is CheckedStatement.Declare -> {
				names[statement.variable] = statement.name
				state = state?.let { Assignments(it.unassigned + statement.variable, it.assigned) }
			}
			is CheckedStatement.If -> {
				var end: Assignments? = null
				for (branch in statement.branches) {
					if (branch.condition != null) checkExpression(branch.condition)
					val next = state.takeIf { branch.condition != null }
					checkBlock(branch.body)
					end = end or state
					state = next
				}
				state = end or state
			}
			is CheckedStatement.When -> checkSelection(statement.selection) { checkBlock(it) }
			is CheckedStatement.While -> checkWhile(statement)
			is CheckedStatement.SourceBlock -> {
				checkExpression(statement.modifiers)
				val end = state
				checkRepeated { checkBlock(statement.body) }
				state = end or breakStates[statement.loop]
			}
			is CheckedStatement.Jump -> {
				if (statement.kind == JumpKind.BREAK) breakStates[statement.loop] = breakStates[statement.loop] or state
				state = null
			}
			is CheckedStatement.Return -> {
				for (value in statement.values) checkExpression(value)
				state = null
			}
		}
	}

	private fun checkWhile(statement: CheckedStatement.While) {
		var end: Assignments? = null
		checkRepeated {
			val condition = statement.condition
			checkExpression(condition)
			// 条件が定数の true なら、`break` でしか抜けない。条件に間違いがあれば、true のつもりだったかもしれない。
			val isEndless = condition is CheckedExpression.Constant && condition.value == true
			end = state.takeUnless { isEndless || condition.type == Type.UNKNOWN }
			checkBlock(statement.body)
		}
		state = end or breakStates[statement.loop]
	}

	/** 2 回以上実行される可能性のある部分を、[check] で調べる。 */
	private inline fun checkRepeated(check: () -> Unit) {
		val previousOuterVariables = outerVariables
		outerVariables = state?.let { it.unassigned + it.assigned } ?: BitSet()
		check()
		outerVariables = previousOuterVariables
	}

	private fun <T> checkSelection(selection: Selection<T>, checkContent: (T) -> Unit) {
		checkExpression(selection.subject)
		var end: Assignments? = null
		for (case in selection.cases) {
			// 値が合うと、その後の値は計算しない。
			val matched = case.values.orEmpty().map { value ->
				checkExpression(value)
				state
			}
			val next = state.takeIf { case.values != null }
			if (matched.isNotEmpty()) state = matched.reduce { first, second -> first or second }
			checkContent(case.content)
			end = end or state
			state = next
		}
		state = end or state
	}

	private fun checkExpression(expression: CheckedExpression) {
		when (expression) {
			is CheckedExpression.Constant -> {}
			is CheckedExpression.Variable -> checkUse(expression)
			is CheckedExpression.Unary -> checkExpression(expression.value)
			is CheckedExpression.Binary -> {
				checkExpression(expression.left)
				val skipped = state
				checkExpression(expression.right)
				val operator = expression.operator
				if (operator == BinaryOperator.LOGICAL_AND || operator == BinaryOperator.LOGICAL_OR) state = skipped or state
			}
			is CheckedExpression.Conditional -> {
				checkExpression(expression.condition)
				val start = state
				checkExpression(expression.whenTrue)
				val end = state
				state = start
				checkExpression(expression.whenFalse)
				state = end or state
			}
			is CheckedExpression.When -> checkSelection(expression.selection) { checkExpression(it) }
			is CheckedExpression.Assign -> {
				checkExpression(expression.value)
				assign(expression)
			}
			is CheckedExpression.Convert -> checkExpression(expression.value)
			is CheckedExpression.ToText -> checkExpression(expression.value)
			is CheckedExpression.Template -> for (part in expression.parts) checkExpression(part)
			is CheckedExpression.Call -> for (argument in expression.arguments) checkExpression(argument)
			is CheckedExpression.WithTemporaries -> {
				for (temporary in expression.temporaries) checkExpression(temporary)
				checkExpression(expression.value)
			}
			is CheckedExpression.Run -> checkExpression(expression.command)
			is CheckedExpression.RunOrThrow -> checkExpression(expression.command)
			is CheckedExpression.Print -> checkExpression(expression.text)
			is CheckedExpression.Calculate -> {
				checkExpression(expression.left)
				checkExpression(expression.right)
			}
			is CheckedExpression.Format -> {
				checkExpression(expression.value)
				checkExpression(expression.digits)
			}
			is CheckedExpression.Invalid -> {
				val parts = expression.parts
				if (parts != null) {
					for (part in parts) checkExpression(part)
				} else if (state != null) {
					// どの変数に値が入ったか分からないので、ここまでに宣言した変数については、以後の間違いを報告しない。
					state = NOTHING_DECLARED
				}
			}
		}
	}

	private fun checkUse(use: CheckedExpression.Variable) {
		val current = state ?: return
		val variable = use.variable
		if (variable !in current.unassigned || isInInvalidConstant) return
		report(use.line, ErrorKind.UNASSIGNED_VARIABLE, names.getValue(variable))
		// 同じ原因の間違いを、後の行で繰り返さない。
		state = Assignments(current.unassigned - variable, current.assigned)
	}

	private fun assign(assign: CheckedExpression.Assign) {
		val current = state ?: return
		val variable = assign.variable
		if (variable !in current.unassigned && variable !in current.assigned) return
		if (variable.isReadOnly && (variable in current.assigned || variable in outerVariables)) {
			report(assign.line, ErrorKind.READ_ONLY_VARIABLE, names.getValue(variable))
		}
		state = Assignments(current.unassigned - variable, current.assigned + variable)
	}

	private companion object {
		val NOTHING_DECLARED = Assignments(BitSet(), BitSet())
	}
}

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

private val UnaryOperator.isSign: Boolean
	get() = this == UnaryOperator.NEGATE || this == UnaryOperator.PLUS

private fun UnaryOperator.accepts(type: Type): Boolean = when (this) {
	UnaryOperator.NOT -> type == Type.BOOL
	UnaryOperator.COMPLEMENT -> type.isInteger
	UnaryOperator.NEGATE, UnaryOperator.PLUS -> type.isNumber
}

private val BinaryOperator.isShift: Boolean
	get() = when (this) {
		BinaryOperator.SHIFT_LEFT, BinaryOperator.SHIFT_RIGHT, BinaryOperator.UNSIGNED_SHIFT_RIGHT -> true
		else -> false
	}

/** 自動変換で両側を [type] に揃えた後、計算できるか。シフトでは、[type] は左側の型。 */
private fun BinaryOperator.accepts(type: Type): Boolean = when (this) {
	BinaryOperator.ADD -> type.isNumber || type == Type.STRING
	BinaryOperator.SUBTRACT, BinaryOperator.MULTIPLY, BinaryOperator.DIVIDE, BinaryOperator.REMAINDER,
	BinaryOperator.POWER,
	-> type.isNumber
	BinaryOperator.SHIFT_LEFT, BinaryOperator.SHIFT_RIGHT, BinaryOperator.UNSIGNED_SHIFT_RIGHT,
	BinaryOperator.AND, BinaryOperator.XOR, BinaryOperator.OR,
	-> type.isInteger
	BinaryOperator.EQUAL, BinaryOperator.NOT_EQUAL -> true
	BinaryOperator.LESS, BinaryOperator.LESS_OR_EQUAL, BinaryOperator.GREATER, BinaryOperator.GREATER_OR_EQUAL,
	-> type.isNumber || type == Type.CHAR
	BinaryOperator.LOGICAL_AND, BinaryOperator.LOGICAL_OR -> type == Type.BOOL
}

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

/** 値を返さずに終わったスクリプトの戻り値。 */
private const val DEFAULT_RESULT = 1

/** 行頭の語が、これに一致する文字だけなら、直後に埋め込んだ値と合わせて 1 つのコマンドの名前になりうる。 */
private val COMMAND_NAME = Regex("[A-Za-z0-9_.:-]*")

private val ZERO = Regex("""-?(?:0[xb]0+(?:p.*)?|[0.]+(?:e.*)?)""")

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I
import net.waclap.mcvm.memory.McvmConfig
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.DefinitionError
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmDefinitionException
import net.waclap.mcvm.model.McvmFunction

/** 1 つの関数の、コードの位置と、[path] のファイルの行番号の対応表。 */
internal class LineTable(val path: String) {
	private class Record(val position: Int, val line: Int)

	private val records = mutableListOf<Record>()

	/** 最後に記録した行。まだ記録が無ければ null。 */
	val currentLine: Int?
		get() = records.lastOrNull()?.line

	/** [position] から後のコードを、[line] の行のものとして記録する。[position] は、前に記録した位置以上。 */
	fun mark(position: Int, line: Int) {
		if (line != currentLine) records += Record(position, line)
	}

	/** [position] にある命令の行。同じ位置の記録が複数あれば、最後の記録を使う。 */
	fun lineAt(position: Int): Int? = records.lastOrNull { it.position <= position }?.line
}

/** [source] の [functions] と [bridges] を [scriptClass] に登録し、関数ごとの行番号の対応表を返す。 */
internal fun generate(
	scriptClass: McvmClass,
	source: SourceFile,
	functions: List<CheckedFunction>,
	bridges: List<BridgeFunction>,
): Map<McvmFunction, LineTable> = functions.associate { function ->
	val output = Output(source)
	scriptClass.appendFunction(function, output) to output.lines
} + bridges.associate { scriptClass.appendBridge(it) to LineTable(source.path).apply { mark(position = 0, it.line) } }

/**
 * [functions] のうち、[config] の VM の上限を超えるため、登録できないか、必ず実行に失敗するものを返す。
 *
 * 登録した関数は取り消せないので、使い捨ての VM に出力して確かめる。
 */
internal fun findTooLarge(config: McvmConfig, source: SourceFile, functions: List<CheckedFunction>): List<CheckedFunction> {
	val scriptClass = Mcvm.create(config).createClass(source.className)
	return functions.filter { function ->
		val locals = function.locals
		val output = Output(source)
		try {
			scriptClass.appendFunction(function, output)
			locals.variableCount > config.varListSize || locals.longCount > config.longHolderSize ||
				locals.stringCount > config.stringHolderSize || locals.objectCount > config.objectHolderSize || output.stack.exceeds(config)
		} catch (e: McvmDefinitionException) {
			if (e.error != DefinitionError.POOL_LIMIT_EXCEEDED && e.error != DefinitionError.OPERAND_OUT_OF_RANGE) throw e
			true
		}
	}
}

private fun McvmClass.appendFunction(function: CheckedFunction, output: Output): FrameImage {
	val locals = function.locals
	val image = if (function.function.kind == FunctionKind.INITIALIZER) {
		createClassInitializer(locals.variableCount, locals.longCount, locals.stringCount, locals.objectCount)
	} else {
		createNormalFun(function.function.signature, locals.variableCount, locals.longCount, locals.stringCount, locals.objectCount)
	}
	return image.apply {
		output.lines.mark(codeSize, function.line)
		// 後の引数ほど、スタックの上にある。
		appendStoreAll(function.parameters, function.parameters.map { it.type }, output.stack)
		for (statement in function.statements) appendStatement(statement, output)
		append(I.RET)
		for (handler in output.failureHandlers) appendFailureHandler(handler, output.lines)
	}
}

/** 引数も戻り値もスタックに置いたまま、[bridge] の関数を呼び出す。 */
private fun McvmClass.appendBridge(bridge: BridgeFunction): FrameImage =
	createNormalFun(bridge.signature, varSize = 0, longHolderSize = 0, stringHolderSize = 0, objectHolderSize = 0).apply {
		append(I.METHOD)
		appendIndex(addSignaturePool(bridge.target.signature))
		append(I.RET)
	}

/** 1 つの関数の出力中に集める情報。 */
private class Output(source: SourceFile) {
	val lines = LineTable(source.path)

	/** 関数の末尾に出力する、コマンドと修飾の失敗の処理。 */
	val failureHandlers = mutableListOf<FailureHandler>()

	/** 出力中の文を囲む `while` と execute 的構文。内側のものほど後に並ぶ。 */
	val activeLoops = mutableListOf<ActiveLoop>()

	val stack = StackUsage()
}

/**
 * 1 つの関数が、型ごとのスタックに同時に積む値の数。
 *
 * 引数と戻り値も、スタックに置かれたまま受け渡されるので、数に含む。引数を積めるかは、呼び出す側の関数で調べる。
 */
private class StackUsage {
	/** 計算の途中で、スタックに残している値の数。番号は [StackType] の順。 */
	private val heldCounts = IntArray(StackType.entries.size)
	private val maxCounts = IntArray(StackType.entries.size)

	/** すでに積んだ [type] の値を、[release] まで残すことを記録する。 */
	fun hold(type: Type) {
		heldCounts[type.stackType.ordinal]++
	}

	/** [hold] で残した [type] の値を取り出すことを記録する。 */
	fun release(type: Type) {
		heldCounts[type.stackType.ordinal]--
	}

	/** [append] が出力するコードの実行中、すでに計算した [type] の値がスタックに残ることを記録する。 */
	inline fun holding(type: Type, append: () -> Unit) {
		hold(type)
		append()
		release(type)
	}

	/** 残している値の上に、[types] の値を積むことを記録する。 */
	fun push(types: List<Type>) {
		for (type in types) {
			hold(type)
			val index = type.stackType.ordinal
			maxCounts[index] = maxOf(maxCounts[index], heldCounts[index])
		}
		types.forEach(::release)
	}

	/** [config] の VM のスタックに収まらなければ true。 */
	fun exceeds(config: McvmConfig): Boolean = StackType.entries.any { maxCounts[it.ordinal] > config.stackSize(it) }
}

/** この型の値を積むスタック。 */
private val Type.stackType: StackType
	get() = when (this) {
		Type.LONG, Type.DOUBLE -> StackType.LONG
		Type.STRING -> StackType.STRING
		is Type.Reference, Type.NULL -> StackType.OBJECT
		else -> StackType.INT
	}

/**
 * 中身を出力している [loop]。
 *
 * [start] は、条件の確認を始めるか、次の対象へ進む位置のアンカー、[end] は、[loop] の次の位置のアンカー。
 */
private class ActiveLoop(val loop: Loop, val start: Int, val end: Int, val isSourceBlock: Boolean)

/** [body] を出力した後、[loop] の始まりに戻る。 */
private fun FrameImage.appendLoopBody(loop: ActiveLoop, body: List<CheckedStatement>, output: Output) {
	output.activeLoops += loop
	for (child in body) appendStatement(child, output)
	output.activeLoops.removeLast()
	append(I.JMP)
	appendIndex(loop.start)
	placeAnchor(loop.end)
}

/** [loops] の execute 的構文を途中で抜け、元の文脈に戻す。 */
private fun FrameImage.appendSourcePops(loops: List<ActiveLoop>) {
	repeat(loops.count { it.isSourceBlock }) { append(I.SRC_POP) }
}

/**
 * [line] の行のコマンドか修飾を実行中に起きた例外の処理。[start] のアンカーに置く。
 *
 * [resume] は、処理の後に戻る位置のアンカー。[hasResult] なら、戻る前に結果の 0 を積む。
 * [sourceBlock] は、修飾の適用の失敗を処理する execute 的構文。コマンドの失敗では null。
 */
private class FailureHandler(
	val line: Int,
	val start: Int,
	val resume: Int,
	val hasResult: Boolean,
	val sourceBlock: CheckedStatement.SourceBlock?,
)

private fun FrameImage.appendFailureHandler(handler: FailureHandler, lines: LineTable) {
	placeAnchor(handler.start)
	lines.mark(codeSize, handler.line)
	// 捕まえた例外は、すでに Object スタックに積まれている。
	val sourceBlock = handler.sourceBlock
	if (sourceBlock != null) {
		val modifiers = sourceBlock.modifiers
		if (modifiers is CheckedExpression.Constant) appendConstant(modifiers.value) else appendLoad(sourceBlock.text)
	}
	appendString(lines.path)
	appendInt(handler.line)
	appendCall(RUNTIME_CLASS, if (sourceBlock == null) COMMAND_FAILED else MODIFIERS_FAILED)
	if (handler.hasResult) appendInt(0)
	append(I.JMP)
	appendIndex(handler.resume)
}

/**
 * [appendCommand] が出力するコマンドを実行し、失敗しても次へ進む。
 *
 * [sourceBlock] の修飾を適用するときは、失敗したら [resume] のアンカーへ進む。省略すると、[appendCommand] の直後へ進む。
 * 範囲に入る前からスタックにある値は、例外を捕まえた後も残る。範囲の中で取り出した値は戻らないので、
 * コマンドの文字列は、範囲に入る前に変数に置いておく。
 */
private fun FrameImage.appendProtected(
	line: Int,
	hasResult: Boolean,
	output: Output,
	sourceBlock: CheckedStatement.SourceBlock? = null,
	resume: Int? = null,
	appendCommand: () -> Unit,
) {
	val start = createAnchor()
	val end = createAnchor()
	val handler = FailureHandler(line, createAnchor(), resume ?: end, hasResult, sourceBlock)
	output.failureHandlers += handler
	val entry = addExceptionHandler(start, end, handler.start)
	append(I.TRY)
	appendIndex(entry)
	placeAnchor(start)
	appendCommand()
	placeAnchor(end)
	// 例外を捕まえた後は記録が無く、何もしない。
	append(I.TRYEND)
	appendIndex(entry)
}

private fun FrameImage.appendStatement(statement: CheckedStatement, output: Output) {
	output.lines.mark(codeSize, statement.line)
	when (statement) {
		is CheckedStatement.Command -> {
			val command = statement.command
			if (command is CheckedExpression.Constant) {
				appendProtected(statement.line, hasResult = false, output) {
					append(I.SRUND)
					appendIndex(addStringPool(toText(command.value)))
				}
			} else {
				appendExpression(command, output)
				appendStore(statement.text, output.stack)
				appendProtected(statement.line, hasResult = false, output) {
					appendLoad(statement.text)
					append(I.SRUN)
				}
			}
		}
		is CheckedStatement.InvalidConstant -> error("Line ${statement.line} has a compile error")
		is CheckedStatement.Evaluate -> appendDiscarded(statement.expression, output)
		is CheckedStatement.Receive -> {
			appendExpression(statement.value, output)
			appendStoreAll(statement.variables, statement.value.valueTypes, output.stack)
		}
		// 値は、最初の代入で入る。
		is CheckedStatement.Declare -> {}
		is CheckedStatement.If -> {
			val end = createAnchor()
			for (branch in statement.branches) {
				val next = createAnchor()
				if (branch.condition != null) {
					appendExpression(branch.condition, output)
					append(I.SETF, I.JEL)
					appendIndex(next)
				}
				for (child in branch.body) appendStatement(child, output)
				append(I.JMP)
				appendIndex(end)
				placeAnchor(next)
			}
			placeAnchor(end)
		}
		is CheckedStatement.When -> appendSelection(statement.selection, output) { content ->
			for (child in content) appendStatement(child, output)
		}
		is CheckedStatement.While -> {
			val loop = ActiveLoop(statement.loop, start = createAnchor(), end = createAnchor(), isSourceBlock = false)
			placeAnchor(loop.start)
			appendExpression(statement.condition, output)
			append(I.SETF, I.JEL)
			appendIndex(loop.end)
			appendLoopBody(loop, statement.body, output)
		}
		is CheckedStatement.SourceBlock -> {
			val modifiers = statement.modifiers
			val loop = ActiveLoop(statement.loop, start = createAnchor(), end = createAnchor(), isSourceBlock = true)
			if (modifiers !is CheckedExpression.Constant) {
				appendExpression(modifiers, output)
				appendStore(statement.text, output.stack)
			}
			// 失敗の処理では、修飾とファイルのパスを積む。
			output.stack.push(listOf(Type.STRING, Type.STRING, Type.INT))
			appendProtected(statement.line, hasResult = false, output, statement, resume = loop.end) {
				if (modifiers is CheckedExpression.Constant) {
					append(I.SRC_WITHD)
					appendIndex(addStringPool(toText(modifiers.value)))
				} else {
					appendLoad(statement.text)
					append(I.SRC_WITH)
				}
			}
			placeAnchor(loop.start)
			append(I.SRC_NEXT)
			appendIndex(loop.end)
			appendLoopBody(loop, statement.body, output)
		}
		is CheckedStatement.Jump -> {
			val isBreak = statement.kind == JumpKind.BREAK
			val inner = output.activeLoops.takeLastWhile { it.loop != statement.loop }
			val target = output.activeLoops[output.activeLoops.lastIndex - inner.size]
			// `continue` では、対象の `src_next` が続きの対象へ進むので、対象は抜けない。
			appendSourcePops(if (isBreak) inner + target else inner)
			append(I.JMP)
			appendIndex(if (isBreak) target.end else target.start)
		}
		is CheckedStatement.Return -> {
			appendOperands(statement.values, output)
			appendSourcePops(output.activeLoops)
			append(I.RET)
		}
	}
}

/** [selection] の調べる値を計算し、最初に合った `case` の中身だけを、[appendContent] の出力で実行する。 */
private fun <T> FrameImage.appendSelection(selection: Selection<T>, output: Output, appendContent: (T) -> Unit) {
	val variable = selection.variable
	appendExpression(selection.subject, output)
	appendStore(variable, output.stack)
	val end = createAnchor()
	for (case in selection.cases) {
		val next = createAnchor()
		if (case.values != null) {
			val content = createAnchor()
			for (value in case.values) {
				if (value !is CheckedExpression.CaseCondition) appendLoad(variable)
				when (value) {
					is CheckedExpression.Null -> append(I.ISNULL)
					is CheckedExpression.CaseType -> appendForClass(I.ISINST, value.type)
					is CheckedExpression.CaseCondition -> appendExpression(value.condition, output)
					else -> {
						if (variable.type != value.type) appendConvert(variable.type, value.type)
						output.stack.holding(value.type) { appendExpression(value, output) }
						appendComparison(BinaryOperator.EQUAL, value.type)
					}
				}
				append(I.SETF, I.JIF)
				appendIndex(content)
			}
			append(I.JMP)
			appendIndex(next)
			placeAnchor(content)
		}
		appendContent(case.content)
		append(I.JMP)
		appendIndex(end)
		placeAnchor(next)
	}
	placeAnchor(end)
}

/** [expressions] を順に計算し、すべての値をスタックに積む。 */
private fun FrameImage.appendOperands(expressions: List<CheckedExpression>, output: Output) {
	for (expression in expressions) {
		appendExpression(expression, output)
		expression.valueTypes.forEach(output.stack::hold)
	}
	for (expression in expressions) expression.valueTypes.forEach(output.stack::release)
}

/** [expression] を計算し、値をスタックに残さない。 */
private fun FrameImage.appendDiscarded(expression: CheckedExpression, output: Output) {
	when (expression) {
		is CheckedExpression.Assign -> {
			appendExpression(expression.value, output)
			appendStore(expression.variable, output.stack)
		}
		is CheckedExpression.AssignField -> appendAssignField(expression, output, isValueUsed = false)
		is CheckedExpression.WithTemporaries -> {
			for (step in expression.steps) appendDiscarded(step, output)
			appendDiscarded(expression.value, output)
		}
		is CheckedExpression.Variable -> {}
		is CheckedExpression.SafeAccess -> appendSafeAccess(expression, output, { appendDiscarded(it, output) }) {}
		else -> {
			appendExpression(expression, output)
			for (type in expression.valueTypes.asReversed()) appendDrop(type)
		}
	}
}

/** [assign] の値を保存する。[isValueUsed] なら、式の値として、保存した値をスタックに残す。 */
private fun FrameImage.appendAssignField(assign: CheckedExpression.AssignField, output: Output, isValueUsed: Boolean) {
	val stack = output.stack
	val type = assign.type
	appendExpression(assign.value, output)
	if (isValueUsed) {
		appendDuplicate(type)
		stack.push(listOf(type, type))
		stack.hold(type)
	}
	val receiver = assign.receiver
	if (assign.field.index == null) {
		// 保存しない値は、読み取られることが無い。
		appendDrop(type)
	} else {
		if (receiver != null) stack.holding(type) { appendExpression(receiver, output) }
		appendForField(
			assign.field,
			when (type.stackType) {
				StackType.LONG -> if (receiver == null) I.MSET_L else I.OSET_L
				StackType.STRING -> if (receiver == null) I.MSET_T else I.OSET_T
				StackType.OBJECT -> if (receiver == null) I.MSET_O else I.OSET_O
				else -> if (receiver == null) I.MSET_I else I.OSET_I
			},
		)
	}
	if (isValueUsed) stack.release(type)
}

/** [expression] を計算し、値があればスタックに積む。後に続くコードの行は、呼び出す前の行に戻る。 */
private fun FrameImage.appendExpression(expression: CheckedExpression, output: Output) {
	val lines = output.lines
	val outerLine = lines.currentLine
	lines.mark(codeSize, expression.line)
	output.stack.push(expression.valueTypes)
	when (expression) {
		is CheckedExpression.Constant -> appendConstant(expression.value)
		is CheckedExpression.Null -> append(I.NULL_O)
		is CheckedExpression.Variable -> appendLoad(expression.variable)
		is CheckedExpression.Convert -> {
			appendExpression(expression.value, output)
			appendConvert(expression.value.type, expression.type)
		}
		is CheckedExpression.Unary -> {
			appendExpression(expression.value, output)
			appendUnary(expression.operator, expression.type)
		}
		is CheckedExpression.Binary -> appendBinary(expression, output)
		is CheckedExpression.IsNull -> {
			appendExpression(expression.value, output)
			append(I.ISNULL)
		}
		is CheckedExpression.IsSame -> {
			appendOperands(listOf(expression.left, expression.right), output)
			append(I.OEQ)
		}
		is CheckedExpression.Is -> {
			appendExpression(expression.value, output)
			appendForClass(I.ISINST, expression.checkedType)
		}
		is CheckedExpression.CaseType, is CheckedExpression.CaseCondition -> error("Line ${expression.line} is not a value")
		is CheckedExpression.Cast -> {
			appendExpression(expression.value, output)
			// 確認する命令は、値を取り出す。
			output.stack.push(listOf(expression.type, expression.type))
			append(I.DUP_O)
			appendForClass(I.CHECKCHILD, expression.type)
		}
		is CheckedExpression.SafeAccess -> appendSafeAccess(expression, output, { appendExpression(it, output) }) {
			if (expression.type != Type.NONE) append(I.NULL_O)
		}
		is CheckedExpression.Elvis -> appendElvis(expression, output)
		is CheckedExpression.Conditional -> {
			appendExpression(expression.condition, output)
			appendSelect(
				{ appendExpression(expression.whenTrue, output) },
				{ appendExpression(expression.whenFalse, output) },
			)
		}
		is CheckedExpression.When -> appendSelection(expression.selection, output) { appendExpression(it, output) }
		is CheckedExpression.Assign -> {
			// 式の値として、`++` などを後に書いたときは代入の前の値、ほかは代入した値を残す。
			if (expression.isPostfix) {
				appendLoad(expression.variable)
				output.stack.holding(expression.type) {
					appendExpression(expression.value, output)
					appendStore(expression.variable, output.stack)
				}
			} else {
				appendExpression(expression.value, output)
				appendDuplicate(expression.type)
				output.stack.holding(expression.type) {
					output.stack.push(expression.valueTypes)
					appendStore(expression.variable, output.stack)
				}
			}
		}
		is CheckedExpression.ToText -> {
			appendExpression(expression.value, output)
			appendToText(expression.value.type)
		}
		is CheckedExpression.Template -> expression.parts.forEachIndexed { index, part ->
			if (index == 0) {
				appendExpression(part, output)
			} else {
				output.stack.holding(Type.STRING) { appendExpression(part, output) }
				append(I.TADD)
			}
		}
		is CheckedExpression.Call -> {
			val function = expression.function
			appendOperands(expression.arguments, output)
			if (function.kind == FunctionKind.VIRTUAL && !expression.isSuper) {
				append(I.METHOD)
				appendIndex(addSignaturePool(function.signature))
			} else {
				appendCall(function.owner.vmName, function.signature)
			}
		}
		is CheckedExpression.Field -> {
			val receiver = expression.receiver
			if (receiver != null) appendExpression(receiver, output)
			appendForField(
				expression.field,
				when (expression.type.stackType) {
					StackType.LONG -> if (receiver == null) I.MGET_L else I.OGET_L
					StackType.STRING -> if (receiver == null) I.MGET_T else I.OGET_T
					StackType.OBJECT -> if (receiver == null) I.MGET_O else I.OGET_O
					else -> if (receiver == null) I.MGET_I else I.OGET_I
				},
			)
			if (expression.type is Type.Reference && !expression.type.isNullable) appendCall(RUNTIME_CLASS, REQUIRE_ASSIGNED)
		}
		is CheckedExpression.AssignField -> appendAssignField(expression, output, isValueUsed = true)
		is CheckedExpression.New -> {
			appendOperands(expression.arguments, output)
			// `init` は、引数のほかに、コンストラクターの `this` と、式の値になるインスタンスを積む。
			output.stack.push(expression.arguments.map { it.type } + expression.type + expression.type)
			appendForClass(I.INIT, expression.type)
			appendIndex(addSignaturePool(expression.constructor.signature))
		}
		is CheckedExpression.WithTemporaries -> {
			for (step in expression.steps) appendDiscarded(step, output)
			appendExpression(expression.value, output)
		}
		is CheckedExpression.Run -> {
			appendExpression(expression.command, output)
			appendStore(expression.text, output.stack)
			appendProtected(expression.line, hasResult = true, output) {
				appendLoad(expression.text)
				append(I.SEVAL)
			}
		}
		is CheckedExpression.RunOrThrow -> {
			appendExpression(expression.command, output)
			append(I.EVAL)
		}
		is CheckedExpression.Print -> {
			appendExpression(expression.text, output)
			appendCall(RUNTIME_CLASS, "print(T)")
		}
		is CheckedExpression.Calculate -> {
			appendOperands(listOf(expression.left, expression.right), output)
			appendNumberFunction(expression.function, expression.type)
		}
		is CheckedExpression.Format -> {
			appendOperands(listOf(expression.value, expression.digits), output)
			appendCall(RUNTIME_CLASS, "format(${expression.value.type.signature};I)T")
		}
		is CheckedExpression.Invalid -> error("Line ${expression.line} has a compile error")
	}
	if (outerLine != null) lines.mark(codeSize, outerLine)
}

private fun FrameImage.appendConstant(value: Any) {
	when (value) {
		is Boolean -> appendInt(if (value) 1 else 0)
		is Char -> appendInt(value.code)
		is Byte -> appendInt(value.toInt())
		is Short -> appendInt(value.toInt())
		is Int -> appendInt(value)
		is Long -> appendLong(value)
		is Float -> appendInt(value.toBits())
		is Double -> appendLong(value.toBits())
		is String -> appendString(value)
		else -> error("Unknown constant: $value")
	}
}

private fun FrameImage.appendInt(value: Int) {
	append(I.PUSH_4)
	appendConst4(value)
}

private fun FrameImage.appendLong(value: Long) {
	append(I.LONG_EX)
	appendConst4(addLongPool(value))
}

private fun FrameImage.appendString(value: String) {
	append(I.STR_EX)
	appendConst4(addStringPool(value))
}

private fun FrameImage.appendLoad(variable: LocalVariable) {
	append(
		when (variable.type) {
			Type.LONG, Type.DOUBLE -> I.PUSH_L
			Type.STRING -> I.PUSH_T
			is Type.Reference, Type.NULL -> I.PUSH_O
			else -> I.LOAD
		},
	)
	appendIndex(variable.index)
}

/** スタックに順に積まれた [types] の値を取り出し、[variables] に入れる。null のところの値は捨てる。 */
private fun FrameImage.appendStoreAll(variables: List<LocalVariable?>, types: List<Type>, stack: StackUsage) {
	types.forEach(stack::hold)
	// 後の値ほど、スタックの上にある。
	for ((type, variable) in types.zip(variables).asReversed()) {
		if (variable == null) appendDrop(type) else appendStore(variable, stack)
		stack.release(type)
	}
}

/** スタックの一番上にある値を取り出し、[variable] に入れる。 */
private fun FrameImage.appendStore(variable: LocalVariable, stack: StackUsage) {
	val pop = when (variable.type) {
		Type.LONG, Type.DOUBLE -> I.POP_L
		Type.STRING -> I.POP_T
		is Type.Reference, Type.NULL -> I.POP_O
		else -> null
	}
	if (pop != null) {
		// 値をホルダーに置き、変数リストに入れるホルダーの番号を積む。
		append(pop)
		appendIndex(variable.holder)
		stack.push(listOf(Type.INT))
	}
	append(I.STORE)
	appendIndex(variable.index)
}

private fun FrameImage.appendUnary(operator: UnaryOperator, type: Type) {
	append(
		when (operator) {
			UnaryOperator.NEGATE -> type.select(I.INEG, I.LNEG, I.FNEG, I.DNEG)
			UnaryOperator.COMPLEMENT -> if (type == Type.LONG) I.LINV else I.IINV
			// 0 なら 1、それ以外なら 0 にする。
			UnaryOperator.NOT -> I.FE
			UnaryOperator.PLUS -> error("$operator has no instruction")
		},
	)
	appendNarrow(type)
}

private fun FrameImage.appendBinary(binary: CheckedExpression.Binary, output: Output) {
	val operator = binary.operator
	val type = binary.left.type
	appendExpression(binary.left, output)
	when {
		operator == BinaryOperator.LOGICAL_AND -> appendSelect({ appendExpression(binary.right, output) }, { appendInt(0) })
		operator == BinaryOperator.LOGICAL_OR -> appendSelect({ appendInt(1) }, { appendExpression(binary.right, output) })
		operator.isComparison -> {
			output.stack.holding(type) { appendExpression(binary.right, output) }
			appendComparison(operator, type)
		}
		else -> {
			if (operator == BinaryOperator.UNSIGNED_SHIFT_RIGHT) appendUnsigned(type)
			output.stack.holding(type) { appendExpression(binary.right, output) }
			appendArithmetic(operator, type)
		}
	}
}

/** [access] の値の持ち主が null なら [whenNull]、そうでなければ [appendAccess] だけを実行する。 */
private fun FrameImage.appendSafeAccess(
	access: CheckedExpression.SafeAccess,
	output: Output,
	appendAccess: (CheckedExpression) -> Unit,
	whenNull: () -> Unit,
) {
	val variable = access.variable
	appendExpression(access.receiver, output)
	appendStore(variable, output.stack)
	output.stack.push(listOf(Type.BOOL))
	appendLoad(variable)
	append(I.ISNULL)
	appendSelect(whenNull) { appendAccess(access.access) }
}

private fun FrameImage.appendElvis(elvis: CheckedExpression.Elvis, output: Output) {
	val left = elvis.left
	if (left is CheckedExpression.SafeAccess && !left.type.isObject) {
		appendSafeAccess(left, output, { appendExpression(it, output) }) { appendExpression(elvis.right, output) }
		return
	}
	appendExpression(left, output)
	output.stack.push(listOf(left.type, left.type, Type.BOOL))
	appendDuplicate(left.type)
	append(I.ISNULL)
	appendSelect(
		{
			appendDrop(left.type)
			appendExpression(elvis.right, output)
		},
		{},
	)
}

/** スタックの一番上にある `bool` の値を取り出し、true なら [whenTrue]、false なら [whenFalse] だけを実行する。 */
private fun FrameImage.appendSelect(whenTrue: () -> Unit, whenFalse: () -> Unit) {
	val otherwise = createAnchor()
	val end = createAnchor()
	append(I.SETF, I.JEL)
	appendIndex(otherwise)
	whenTrue()
	append(I.JMP)
	appendIndex(end)
	placeAnchor(otherwise)
	whenFalse()
	placeAnchor(end)
}

/** スタックの上にある、[type] の 2 つの値を比べ、結果の `bool` の値に置き換える。 */
private fun FrameImage.appendComparison(operator: BinaryOperator, type: Type) {
	append(if (type == Type.STRING) I.TCMP else type.select(I.ICMP, I.LCMP, I.FCMP, I.DCMP))
	// どちらかが NaN なら、FNE だけが true になる。
	append(
		when (operator) {
			BinaryOperator.LESS -> I.FL
			BinaryOperator.LESS_OR_EQUAL -> I.FLE
			BinaryOperator.GREATER -> I.FG
			BinaryOperator.GREATER_OR_EQUAL -> I.FGE
			BinaryOperator.EQUAL -> I.FE
			BinaryOperator.NOT_EQUAL -> I.FNE
			else -> error("$operator is not a comparison")
		},
	)
}

/** スタックの上にある 2 つの値を計算し、[type] の値に置き換える。 */
private fun FrameImage.appendArithmetic(operator: BinaryOperator, type: Type) {
	val isLong = type == Type.LONG
	val instruction = when (operator) {
		BinaryOperator.ADD ->
			if (type == Type.STRING) I.TADD else type.select(I.IADD, I.LADD, I.FADD, I.DADD)
		BinaryOperator.SUBTRACT -> type.select(I.ISUB, I.LSUB, I.FSUB, I.DSUB)
		BinaryOperator.MULTIPLY -> type.select(I.IMUL, I.LMUL, I.FMUL, I.DMUL)
		BinaryOperator.DIVIDE -> type.select(I.IDIV, I.LDIV, I.FDIV, I.DDIV)
		BinaryOperator.REMAINDER -> type.select(I.IREM, I.LREM, null, null)
		// VM の整数のべき乗は、負の指数で例外にならない場合がある。
		BinaryOperator.POWER -> type.select(null, null, I.FPOW, I.DPOW)
		BinaryOperator.SHIFT_LEFT -> if (isLong) I.LSHL else I.ISHL
		BinaryOperator.SHIFT_RIGHT -> if (isLong) I.LSHR else I.ISHR
		BinaryOperator.UNSIGNED_SHIFT_RIGHT -> null
		BinaryOperator.AND -> if (isLong) I.LAND else I.IAND
		BinaryOperator.XOR -> if (isLong) I.LXOR else I.IXOR
		BinaryOperator.OR -> if (isLong) I.LOR else I.IOR
		else -> error("$operator is not arithmetic")
	}
	if (instruction != null) {
		append(instruction)
	} else {
		val signature = type.select("I", "L", "F", "D")
		appendCall(
			RUNTIME_CLASS,
			when (operator) {
				BinaryOperator.REMAINDER -> "rem($signature;$signature)$signature"
				BinaryOperator.POWER -> "pow($signature;$signature)$signature"
				else -> "ushr($signature;I)$signature"
			},
		)
	}
	appendNarrow(type)
}

/** スタックの上にある、[type] の 2 つの値を、[function] の結果に置き換える。 */
private fun FrameImage.appendNumberFunction(function: NumberFunction, type: Type) {
	val signature = if (type == Type.LONG) "L" else "I"
	when (function) {
		NumberFunction.MAX -> append(type.select(I.IMAX, I.LMAX, I.FMAX, I.DMAX))
		NumberFunction.MIN -> append(type.select(I.IMIN, I.LMIN, I.FMIN, I.DMIN))
		NumberFunction.FLOOR_DIV -> appendCall(RUNTIME_CLASS, "floorDiv($signature;$signature)$signature")
		NumberFunction.FLOOR_MOD -> appendCall(RUNTIME_CLASS, "floorMod($signature;$signature)$signature")
	}
	appendNarrow(type)
}

/** 数値型の値を計算するときの型に合うものを選ぶ。`byte` と `short` は `int` として計算する。 */
private fun <T> Type.select(int: T, long: T, float: T, double: T): T = when (this) {
	Type.LONG -> long
	Type.FLOAT -> float
	Type.DOUBLE -> double
	else -> int
}

/** スタックの一番上にある [type] の値を、同じビットの符号なしの値にする。`int` と `long` では何もしない。 */
private fun FrameImage.appendUnsigned(type: Type) {
	val mask = when (type) {
		Type.BYTE -> 0xFF
		Type.SHORT -> 0xFFFF
		else -> return
	}
	appendInt(mask)
	append(I.IAND)
}

/** スタックの一番上にある `int` の値を、下位のビットだけを残して [type] の範囲に収める。 */
private fun FrameImage.appendNarrow(type: Type) {
	when (type) {
		Type.CHAR -> append(I.I2C)
		Type.BYTE -> append(I.I2B)
		Type.SHORT -> append(I.I2S)
		else -> {}
	}
}

/** スタックの一番上にある [from] の値を、[to] の値に置き換える。数値型と `char` のほかは、子クラスの値を親クラスか nullable 型にする変換だけなので、何もしない。 */
private fun FrameImage.appendConvert(from: Type, to: Type) {
	if (to is Type.Reference) return
	val instruction = when (from) {
		Type.LONG -> to.select(I.L2I, null, I.L2F, I.L2D)
		Type.FLOAT -> to.select(I.F2I, I.F2L, null, I.F2D)
		Type.DOUBLE -> to.select(I.D2I, I.D2L, I.D2F, null)
		else -> to.select(null, I.I2L, I.I2F, I.I2D)
	}
	if (instruction != null) append(instruction)
	appendNarrow(to)
}

/** スタックの一番上にある [type] の値を、文字列に置き換える。 */
private fun FrameImage.appendToText(type: Type) {
	when (type) {
		Type.BOOL -> appendSelect({ appendString("true") }, { appendString("false") })
		Type.CHAR -> append(I.C2T)
		Type.BYTE, Type.SHORT, Type.INT -> append(I.I2T)
		Type.LONG -> append(I.L2T)
		Type.FLOAT, Type.DOUBLE -> appendCall(RUNTIME_CLASS, "text(${type.signature})T")
		Type.STRING -> {}
		is Type.Reference, Type.NULL, Type.NONE, Type.MULTIPLE, Type.UNKNOWN -> error("$type is not a primitive value")
	}
}

/** スタックの一番上にある [type] の値を、もう 1 つ積む。 */
private fun FrameImage.appendDuplicate(type: Type) {
	append(
		when (type) {
			Type.LONG, Type.DOUBLE -> I.DUP_L
			Type.STRING -> I.DUP_T
			is Type.Reference, Type.NULL -> I.DUP_O
			else -> I.DUP_I
		},
	)
}

private fun FrameImage.appendDrop(type: Type) {
	when (type) {
		Type.BOOL, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT, Type.FLOAT -> append(I.DROP_I)
		Type.LONG, Type.DOUBLE -> append(I.DROP_L)
		Type.STRING -> append(I.DROP_T)
		is Type.Reference, Type.NULL -> append(I.DROP_O)
		Type.NONE, Type.MULTIPLE, Type.UNKNOWN -> error("$type is not a single value")
	}
}

/** [type] のクラスを対象にする [instruction] を出力する。 */
private fun FrameImage.appendForClass(instruction: Int, type: Type.Reference) {
	append(instruction)
	appendIndex(addClassPool("^${type.symbol.vmName}"))
}

/** [field] に保存されている値を対象にする [instruction] を出力する。`static` 変数では、宣言したクラスも指定する。 */
private fun FrameImage.appendForField(field: FieldSymbol, instruction: Int) {
	append(instruction)
	if (field.isStatic) appendIndex(addClassPool("^${field.owner.vmName}"))
	appendIndex(field.index ?: error("${field.name} is not stored"))
}

/** [className] のクラスの関数を呼ぶ。 */
private fun FrameImage.appendCall(className: String, signature: String) {
	append(I.FUN)
	appendIndex(addClassPool("^$className"))
	appendIndex(addSignaturePool(signature))
}

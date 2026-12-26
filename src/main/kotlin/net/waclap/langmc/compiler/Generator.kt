// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I
import net.waclap.mcvm.model.FrameImage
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

/** [script] を `main()` に持つクラスとして [source] を [vm] に登録し、関数ごとの行番号の対応表を返す。 */
internal fun generate(vm: Mcvm, source: SourceFile, script: CheckedBody): Map<McvmFunction, LineTable> {
	val main = vm.createClass(source.className).createNormalFun(
		"main()",
		varSize = script.locals.variableCount,
		longHolderSize = script.locals.longCount,
		stringHolderSize = script.locals.stringCount,
	)
	val lines = LineTable(source.path)
	main.apply {
		for (statement in script.statements) appendStatement(statement, lines)
		append(I.RET)
	}
	return mapOf(main to lines)
}

private fun FrameImage.appendStatement(statement: CheckedStatement, lines: LineTable) {
	lines.mark(codeSize, statement.line)
	when (statement) {
		is CheckedStatement.Command -> {
			val command = statement.command
			if (command is CheckedExpression.Constant) {
				append(I.SRUND)
				appendIndex(addStringPool(toText(command.value)))
			} else {
				appendExpression(command, lines)
				append(I.SRUN)
			}
		}
		is CheckedStatement.Evaluate -> {
			val expression = statement.expression
			if (expression is CheckedExpression.Assign) {
				// 値を使わないので、スタックに残さない。
				appendExpression(expression.value, lines)
				appendStore(expression.variable)
			} else {
				appendExpression(expression, lines)
				appendDrop(expression.type)
			}
		}
	}
}

/** [expression] を計算し、値があればスタックに積む。後に続くコードの行は、呼び出す前の行に戻る。 */
private fun FrameImage.appendExpression(expression: CheckedExpression, lines: LineTable) {
	val outerLine = lines.currentLine
	lines.mark(codeSize, expression.line)
	when (expression) {
		is CheckedExpression.Constant -> appendConstant(expression.value)
		is CheckedExpression.Variable -> appendLoad(expression.variable)
		is CheckedExpression.Convert -> {
			appendExpression(expression.value, lines)
			appendConvert(expression.value.type, expression.type)
		}
		is CheckedExpression.Unary -> {
			appendExpression(expression.value, lines)
			appendUnary(expression.operator, expression.type)
		}
		is CheckedExpression.Binary -> appendBinary(expression, lines)
		is CheckedExpression.Assign -> {
			if (expression.isPostfix) appendLoad(expression.variable)
			appendExpression(expression.value, lines)
			if (!expression.isPostfix) appendDuplicate(expression.type)
			appendStore(expression.variable)
		}
		is CheckedExpression.ToText -> {
			appendExpression(expression.value, lines)
			appendToText(expression.value.type)
		}
		is CheckedExpression.Template -> expression.parts.forEachIndexed { index, part ->
			appendExpression(part, lines)
			if (index > 0) append(I.TADD)
		}
		is CheckedExpression.Print -> {
			appendExpression(expression.text, lines)
			appendRuntimeCall("print(T)")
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
			else -> I.LOAD
		},
	)
	appendIndex(variable.index)
}

/** スタックの一番上にある値を取り出し、[variable] に入れる。 */
private fun FrameImage.appendStore(variable: LocalVariable) {
	val pop = when (variable.type) {
		Type.LONG, Type.DOUBLE -> I.POP_L
		Type.STRING -> I.POP_T
		else -> null
	}
	if (pop != null) {
		// 値をホルダーに置き、変数リストに入れるホルダーの番号を積む。
		append(pop)
		appendIndex(variable.holder)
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

private fun FrameImage.appendBinary(binary: CheckedExpression.Binary, lines: LineTable) {
	val operator = binary.operator
	val type = binary.left.type
	appendExpression(binary.left, lines)
	when {
		operator == BinaryOperator.LOGICAL_AND -> appendSelect({ appendExpression(binary.right, lines) }, { appendInt(0) })
		operator == BinaryOperator.LOGICAL_OR -> appendSelect({ appendInt(1) }, { appendExpression(binary.right, lines) })
		operator.isComparison -> {
			appendExpression(binary.right, lines)
			appendComparison(operator, type)
		}
		else -> {
			if (operator == BinaryOperator.UNSIGNED_SHIFT_RIGHT) appendUnsigned(type)
			appendExpression(binary.right, lines)
			appendArithmetic(operator, type)
		}
	}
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
		appendRuntimeCall(
			when (operator) {
				BinaryOperator.REMAINDER -> "rem($signature;$signature)$signature"
				BinaryOperator.POWER -> "pow($signature;$signature)$signature"
				else -> "ushr($signature;I)$signature"
			},
		)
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

/** スタックの一番上にある [from] の値を、[to] の値に置き換える。数値型と `char` だけを変換できる。 */
private fun FrameImage.appendConvert(from: Type, to: Type) {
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
		Type.FLOAT, Type.DOUBLE -> appendRuntimeCall("text(${type.signature})T")
		Type.STRING -> {}
		Type.NONE, Type.UNKNOWN -> error("$type has no value")
	}
}

/** スタックの一番上にある [type] の値を、もう 1 つ積む。 */
private fun FrameImage.appendDuplicate(type: Type) {
	append(
		when (type) {
			Type.LONG, Type.DOUBLE -> I.DUP_L
			Type.STRING -> I.DUP_T
			else -> I.DUP_I
		},
	)
}

private fun FrameImage.appendDrop(type: Type) {
	when (type) {
		Type.BOOL, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT, Type.FLOAT -> append(I.DROP_I)
		Type.LONG, Type.DOUBLE -> append(I.DROP_L)
		Type.STRING -> append(I.DROP_T)
		Type.NONE -> {}
		Type.UNKNOWN -> error("$type has no value")
	}
}

/** [RUNTIME_CLASS] の関数を呼ぶ。 */
private fun FrameImage.appendRuntimeCall(signature: String) {
	append(I.FUN)
	appendIndex(addClassPool("^$RUNTIME_CLASS"))
	appendIndex(addSignaturePool(signature))
}

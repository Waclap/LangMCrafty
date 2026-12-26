// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I
import net.waclap.mcvm.model.FrameImage

/** [script] を `main()` に持つクラス [className] を [vm] に登録する。 */
internal fun generate(vm: Mcvm, className: String, script: CheckedBody) {
	val main = vm.createClass(className).createNormalFun(
		"main()",
		varSize = script.locals.variableCount,
		longHolderSize = script.locals.longCount,
		stringHolderSize = script.locals.stringCount,
	)
	main.apply {
		for (statement in script.statements) appendStatement(statement)
		append(I.RET)
	}
}

private fun FrameImage.appendStatement(statement: CheckedStatement) {
	when (statement) {
		is CheckedStatement.Command -> {
			append(I.SRUND)
			appendIndex(addStringPool(statement.command))
		}
		is CheckedStatement.Evaluate -> {
			appendExpression(statement.expression)
			appendDrop(statement.expression.type)
		}
		is CheckedStatement.Assign -> {
			appendExpression(statement.value)
			appendStore(statement.variable)
		}
	}
}

/** [expression] を計算し、値があればスタックに積む。 */
private fun FrameImage.appendExpression(expression: CheckedExpression) {
	when (expression) {
		is CheckedExpression.Constant -> appendConstant(expression.value)
		is CheckedExpression.Variable -> appendLoad(expression.variable)
		is CheckedExpression.Convert -> {
			appendExpression(expression.value)
			appendConvert(expression.value.type, expression.type)
		}
		is CheckedExpression.ToText -> {
			appendExpression(expression.value)
			appendToText(expression.value.type)
		}
		is CheckedExpression.Print -> {
			appendExpression(expression.text)
			appendRuntimeCall("print(T)")
		}
		is CheckedExpression.Invalid -> error("Line ${expression.line} has a compile error")
	}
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

/** スタックの一番上にある [from] の値を、[to] の値に置き換える。 */
private fun FrameImage.appendConvert(from: Type, to: Type) {
	append(
		when (from to to) {
			Type.INT to Type.FLOAT -> I.I2F
			Type.INT to Type.DOUBLE -> I.I2D
			Type.FLOAT to Type.DOUBLE -> I.F2D
			else -> error("Cannot convert $from to $to")
		},
	)
}

/** スタックの一番上にある [type] の値を、文字列に置き換える。 */
private fun FrameImage.appendToText(type: Type) {
	when (type) {
		Type.BOOL -> {
			val otherwise = createAnchor()
			val end = createAnchor()
			append(I.SETF, I.JEL)
			appendIndex(otherwise)
			appendString("true")
			append(I.JMP)
			appendIndex(end)
			placeAnchor(otherwise)
			appendString("false")
			placeAnchor(end)
		}
		Type.CHAR -> append(I.C2T)
		Type.BYTE, Type.SHORT, Type.INT -> append(I.I2T)
		Type.LONG -> append(I.L2T)
		Type.FLOAT, Type.DOUBLE -> appendRuntimeCall("text(${type.signature})T")
		Type.STRING -> {}
		Type.NONE, Type.UNKNOWN -> error("$type has no value")
	}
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

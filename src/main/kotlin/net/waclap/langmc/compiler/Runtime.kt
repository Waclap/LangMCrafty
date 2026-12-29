// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import net.waclap.mcvm.interpreter.BuiltinExceptionKind
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.interpreter.throwException
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.popDouble
import net.waclap.mcvm.memory.popFloat
import net.waclap.mcvm.memory.pushDouble
import net.waclap.mcvm.memory.pushFloat
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.McvmInstance
import net.waclap.mcvm.model.McvmModel

/** [registerRuntime] で登録するクラス。`:` は言語の名前に使えないので、スクリプトのクラスと重ならない。 */
internal const val RUNTIME_CLASS = "lmc:runtime"

/**
 * コマンドの実行中に捕まえた例外、ファイルのパス、行番号を受け取る関数。
 *
 * コマンドの失敗なら警告を出し、ほかの例外は投げ直す。
 */
internal const val COMMAND_FAILED = "commandFailed(^mcvm.lang.Exception;T;I)"

/**
 * 修飾の適用中に捕まえた例外、修飾、ファイルのパス、行番号を受け取る関数。
 *
 * 修飾の構文の間違いか権限の不足なら警告を出し、対象が読み込まれていないなどのほかの失敗では何もしない。
 * コマンドの失敗ではない例外は投げ直す。
 */
internal const val MODIFIERS_FAILED = "modifiersFailed(^mcvm.lang.Exception;T;T;I)"

/**
 * フィールドから読み取って Object スタックに積んだ値を、取り出さずに調べる関数。まだ値が入っていなければ、例外を起こす。
 *
 * 親クラスのコンストラクターが、子クラスで上書きしたメソッドを呼び出したときに起きる。
 */
internal const val REQUIRE_ASSIGNED = "requireAssigned()"

/**
 * 最後に投げられた例外が最初に起きた位置を、Object スタックに積む関数。
 *
 * 次の例外が起きると値が変わるので、例外を捕まえた直後に呼び出す。
 */
internal const val ORIGIN = "origin()^$RUNTIME_CLASS"

/** 捕まえた例外と、[ORIGIN] で残した位置を受け取り、その位置で起きた例外として投げ直す関数。 */
internal const val RETHROW = "rethrow(^mcvm.lang.Exception;^$RUNTIME_CLASS)"

/** VM の組み込みの例外のパッケージ。 */
internal const val BUILTIN_PACKAGE = "mcvm.lang."

/** VM の命令に無い処理を [RUNTIME_CLASS] の関数として、標準の例外の処理を VM の例外クラスの関数として、[vm] に登録する。 */
internal fun registerRuntime(vm: Mcvm, host: CompilerHost) {
	vm.builtins.base.apply {
		createNativeFun("get::message()T").setProcess {
			val exception = it.popObject()
			val message = exception?.let(vm.builtins::messageOf).orEmpty()
			val isInitializationFailure =
				exception is McvmInstance && exception.mcvmClass isChildOf vm.builtins[BuiltinExceptionKind.CLASS_INIT]
			it.pushString(if (isInitializationFailure) removeCausePackage(message) else message)
		}
		// `new` でメッセージを省略したときのデフォルト値。
		createNativeFun("constructor:message()T").setProcess { it.pushString("") }
	}
	vm.createClass(RUNTIME_CLASS).apply {
		createNativeFun(COMMAND_FAILED).setProcess {
			val line = it.popInt()
			val path = it.popString()
			val message = it.popCommandFailure(vm)
			if (path != null && message != null) host.warn(path, line, message)
		}
		createNativeFun(MODIFIERS_FAILED).setProcess {
			val line = it.popInt()
			val path = it.popString()
			val modifiers = it.popString()
			val message = it.popCommandFailure(vm)
			if (path == null || modifiers == null || message == null) return@setProcess
			// VM は、構文の間違いも適用の失敗も同じ例外にするので、修飾を調べ直して見分ける。
			if (host.findModifierError(modifiers) != null) host.warn(path, line, message)
		}
		createNativeFun(REQUIRE_ASSIGNED).setProcess {
			if (it.peekObject() == null) it.throwException(BuiltinExceptionKind.NULL_POINTER, "field is read before a value is assigned")
		}
		createNativeFun(ORIGIN).setProcess { it.pushObject(Origin(vm)) }
		createNativeFun(RETHROW).setProcess {
			val origin = it.popObject() as Origin
			throw Rethrow(vm, it.popObject(), origin)
		}
		createNativeFun("print(T)").setProcess { it.popString()?.let(host.print) }
		createNativeFun("text(F)T").setProcess { it.pushString(toText(it.popFloat())) }
		createNativeFun("text(D)T").setProcess { it.pushString(toText(it.popDouble())) }
		createNativeFun("hash(L)I").setProcess { it.pushInt(it.popLong().hashCode()) }
		// 0 を足して、`==` で等しい -0.0 と 0.0 を揃える。
		createNativeFun("hash(F)I").setProcess { it.pushInt((it.popFloat() + 0f).hashCode()) }
		createNativeFun("hash(D)I").setProcess { it.pushInt((it.popDouble() + 0.0).hashCode()) }
		createNativeFun("hash(T)I").setProcess { it.pushInt(it.popString().hashCode()) }
		// 後に積んだ右側の値から取り出す。
		createNativeFun("pow(I;I)I").setProcess {
			val exponent = it.popInt()
			val base = it.popInt()
			if (exponent < 0) it.throwException(BuiltinExceptionKind.ARITHMETIC, NEGATIVE_EXPONENT)
			it.pushInt(pow(base.toLong(), exponent.toLong()).toInt())
		}
		createNativeFun("pow(L;L)L").setProcess {
			val exponent = it.popLong()
			val base = it.popLong()
			if (exponent < 0) it.throwException(BuiltinExceptionKind.ARITHMETIC, NEGATIVE_EXPONENT)
			it.pushLong(pow(base, exponent))
		}
		createNativeFun("ushr(I;I)I").setProcess {
			val distance = it.popInt()
			it.pushInt(it.popInt() ushr distance)
		}
		createNativeFun("ushr(L;I)L").setProcess {
			val distance = it.popInt()
			it.pushLong(it.popLong() ushr distance)
		}
		createNativeFun("rem(F;F)F").setProcess {
			val divisor = it.popFloat()
			it.pushFloat(it.popFloat() % divisor)
		}
		createNativeFun("rem(D;D)D").setProcess {
			val divisor = it.popDouble()
			it.pushDouble(it.popDouble() % divisor)
		}
		createNativeFun("floorDiv(I;I)I").setProcess {
			val divisor = it.popInt()
			val dividend = it.popInt()
			if (divisor == 0) it.throwException(BuiltinExceptionKind.ARITHMETIC, DIVISION_BY_ZERO)
			it.pushInt(dividend.floorDiv(divisor))
		}
		createNativeFun("floorDiv(L;L)L").setProcess {
			val divisor = it.popLong()
			val dividend = it.popLong()
			if (divisor == 0L) it.throwException(BuiltinExceptionKind.ARITHMETIC, DIVISION_BY_ZERO)
			it.pushLong(dividend.floorDiv(divisor))
		}
		createNativeFun("floorMod(I;I)I").setProcess {
			val divisor = it.popInt()
			val dividend = it.popInt()
			if (divisor == 0) it.throwException(BuiltinExceptionKind.ARITHMETIC, DIVISION_BY_ZERO)
			it.pushInt(dividend.mod(divisor))
		}
		createNativeFun("floorMod(L;L)L").setProcess {
			val divisor = it.popLong()
			val dividend = it.popLong()
			if (divisor == 0L) it.throwException(BuiltinExceptionKind.ARITHMETIC, DIVISION_BY_ZERO)
			it.pushLong(dividend.mod(divisor))
		}
		createNativeFun("format(F;I)T").setProcess {
			val digits = it.popFormatDigits()
			it.pushString(format(it.popFloat(), digits))
		}
		createNativeFun("format(D;I)T").setProcess {
			val digits = it.popFormatDigits()
			it.pushString(format(it.popDouble(), digits))
		}
	}
}

/**
 * `ClassInitializationException` の [message] に含まれる、原因の例外のクラス名から、[BUILTIN_PACKAGE] を取り除く。
 *
 * 原因も初期化の失敗なら、さらにその原因が続く。
 */
internal fun removeCausePackage(message: String): String =
	message.replace("$INITIALIZATION_FAILED$BUILTIN_PACKAGE", INITIALIZATION_FAILED)

/** VM の `ClassInitializationException` のメッセージの、クラス名と、原因の例外のクラス名の間の部分。 */
private const val INITIALIZATION_FAILED = " initialization failed: "

/** [vm] で最後に投げられた例外が、最初に起きた位置。不明なら [function] は null。 */
private class Origin(vm: Mcvm) : McvmObject() {
	val function: McvmFunction? = vm.originFunction
	val pc: Int = vm.originPc
}

/** ネイティブ関数から投げると、VM が [exception] と [origin] に戻す例外。VM の外には出ないので、スタックトレースを作らない。 */
private class Rethrow(vm: Mcvm, exception: McvmObject?, origin: Origin) :
	McvmRuntimeException("rethrow", exception, null, null, origin.function, origin.pc, vm = vm) {
	override fun fillInStackTrace(): Throwable = this
}

/**
 * 捕まえた例外を取り出し、コマンドの失敗ならメッセージを返す。ほかの例外は、最初に起きた位置を残して投げ直す。
 *
 * 例外を捕まえてから、別の例外が起きる前に呼び出す。
 */
private fun McvmModel.popCommandFailure(vm: Mcvm): String? {
	val exception = popObject() ?: return null
	val isCommandFailure =
		exception is McvmInstance && exception.mcvmClass isChildOf vm.builtins[BuiltinExceptionKind.COMMAND]
	if (!isCommandFailure) throw Rethrow(vm, exception, Origin(vm))
	return vm.builtins.messageOf(exception).orEmpty()
}

/** `format` の桁数を取り出す。範囲外なら例外を起こす。 */
private fun McvmModel.popFormatDigits(): Int {
	val digits = popInt()
	if (digits !in 0..MAX_FORMAT_DIGITS) {
		throwException(BuiltinExceptionKind.BASE, "format digits must be between 0 and $MAX_FORMAT_DIGITS: $digits")
	}
	return digits
}

private const val NEGATIVE_EXPONENT = "negative exponent"

/** VM の割り算の命令と同じメッセージ。 */
private const val DIVISION_BY_ZERO = "division by zero"

private const val MAX_FORMAT_DIGITS = 100

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import net.waclap.mcvm.interpreter.BuiltinExceptionKind
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.throwException
import net.waclap.mcvm.memory.popDouble
import net.waclap.mcvm.memory.popFloat
import net.waclap.mcvm.memory.pushDouble
import net.waclap.mcvm.memory.pushFloat
import net.waclap.mcvm.model.McvmInstance

/** [registerRuntime] で登録するクラス。`:` は言語の名前に使えないので、スクリプトのクラスと重ならない。 */
internal const val RUNTIME_CLASS = "lmc:runtime"

/**
 * コマンドの実行中に捕まえた例外、ファイルのパス、行番号を受け取る関数。
 *
 * コマンドの失敗なら警告を出し、ほかの例外は投げ直す。
 */
internal const val COMMAND_FAILED = "commandFailed(^mcvm.lang.Exception;T;I)"

/** VM の命令に無い処理を、[RUNTIME_CLASS] の関数として [vm] に登録する。 */
internal fun registerRuntime(vm: Mcvm, host: CompilerHost) {
	vm.createClass(RUNTIME_CLASS).apply {
		createNativeFun(COMMAND_FAILED).setProcess {
			val line = it.popInt()
			val path = it.popString()
			val exception = it.popObject()
			if (path == null || exception == null) return@setProcess
			val isCommandFailure =
				exception is McvmInstance && exception.mcvmClass isChildOf vm.builtins[BuiltinExceptionKind.COMMAND]
			if (!isCommandFailure) it.throwException(exception)
			host.warn(path, line, vm.builtins.messageOf(exception).orEmpty())
		}
		createNativeFun("print(T)").setProcess { it.popString()?.let(host.print) }
		createNativeFun("text(F)T").setProcess { it.pushString(toText(it.popFloat())) }
		createNativeFun("text(D)T").setProcess { it.pushString(toText(it.popDouble())) }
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
	}
}

private const val NEGATIVE_EXPONENT = "negative exponent"

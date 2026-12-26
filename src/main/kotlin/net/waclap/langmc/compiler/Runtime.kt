// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.memory.popDouble
import net.waclap.mcvm.memory.popFloat

/** [registerRuntime] で登録するクラス。`:` は言語の名前に使えないので、スクリプトのクラスと重ならない。 */
internal const val RUNTIME_CLASS = "lmc:runtime"

/** VM の命令に無い処理を、[RUNTIME_CLASS] の関数として [vm] に登録する。 */
internal fun registerRuntime(vm: Mcvm, host: CompilerHost) {
	vm.createClass(RUNTIME_CLASS).apply {
		createNativeFun("print(T)").setProcess { it.popString()?.let(host.print) }
		createNativeFun("text(F)T").setProcess { it.pushString(toText(it.popFloat())) }
		createNativeFun("text(D)T").setProcess { it.pushString(toText(it.popDouble())) }
	}
}

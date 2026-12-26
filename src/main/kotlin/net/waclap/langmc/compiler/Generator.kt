// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/** [script] を `main()` に持つクラス [className] を [vm] に登録する。 */
internal fun generate(vm: Mcvm, className: String, script: List<CommandLine>) {
	vm.createClass(className).createNormalFun("main()").apply {
		for (line in script) {
			append(I.SRUND)
			appendIndex(addStringPool(line.command))
		}
		append(I.RET)
	}
}

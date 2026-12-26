// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import kotlin.test.Test
import kotlin.test.assertEquals
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

class McvmTest {
	@Test
	fun `2 つの整数を足す関数を VM で実行する`() {
		val vm = Mcvm.create()
		vm.createClass("test.Main").createNormalFun("add(I;I)I").apply {
			append(I.IADD, I.RET)
		}
		vm.confirm()

		vm.pushInt(2)
		vm.pushInt(3)
		vm.invokeStatic("test.Main", "add(I;I)I")

		assertEquals(5, vm.popInt())
	}
}

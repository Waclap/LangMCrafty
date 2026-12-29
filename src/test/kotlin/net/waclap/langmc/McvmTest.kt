// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import net.waclap.mcvm.interpreter.BuiltinExceptionKind
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.interpreter.throwException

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

	@Test
	fun `親の初期化関数が子クラスを使っても、子の初期化関数を 1 回だけ実行する`() {
		for (first in listOf("test.Child", "test.Parent")) {
			val vm = Mcvm.create()
			val log = mutableListOf<String>()
			createFamily(vm, initializeParent = {
				log += "parent"
				vm.invokeStatic("test.Child", "use()")
			}, initializeChild = { log += "child" })

			repeat(2) { vm.invokeStatic(first, "use()") }

			assertEquals(listOf("parent", "child"), log, first)
		}
	}

	@Test
	fun `親の初期化関数の中で失敗した子クラスは、初期化関数を実行し直さず、使うたびに例外を起こす`() {
		for (first in listOf("test.Child", "test.Parent")) {
			val vm = Mcvm.create()
			val log = mutableListOf<String>()
			createFamily(vm, initializeParent = {
				log += "parent"
				assertFailsWith<McvmRuntimeException> { vm.invokeStatic("test.Child", "use()") }
			}, initializeChild = {
				log += "child"
				vm.throwException(BuiltinExceptionKind.ARITHMETIC, "failed")
			})

			if (first == "test.Parent") vm.invokeStatic(first, "use()")
			val errors = List(2) { assertFailsWith<McvmRuntimeException> { vm.invokeStatic("test.Child", "use()") } }

			assertEquals(listOf("parent", "child"), log, first)
			for (error in errors) {
				assertEquals("mcvm.lang.ClassInitializationException", error.exceptionClassName)
				assertEquals("test.Child initialization failed: mcvm.lang.ArithmeticException: failed", error.exceptionMessage)
			}
			// 親クラスは、例外を捕まえたので、初期化に成功している。
			vm.invokeStatic("test.Parent", "use()")
		}
	}

	/** 初期化関数と、何もしない関数 `use()` を持つ、`test.Parent` と、その子クラスの `test.Child` を登録して確定する。 */
	private fun createFamily(vm: Mcvm, initializeParent: () -> Unit, initializeChild: () -> Unit) {
		val parent = vm.createClass("test.Parent")
		val child = vm.createClass("test.Child", parent)
		parent.createNativeClassInitializer().setProcess { initializeParent() }
		child.createNativeClassInitializer().setProcess { initializeChild() }
		for (symbol in listOf(parent, child)) symbol.createNativeFun("use()").setProcess {}
		vm.confirm()
	}
}

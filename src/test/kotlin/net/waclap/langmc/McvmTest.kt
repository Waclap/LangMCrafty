// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import net.waclap.mcvm.interpreter.BuiltinExceptionKind
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.interpreter.throwException
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmFunction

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

	@Test
	fun `捕まえた例外を、読み取った発生位置を渡してネイティブ関数から投げ直すと、元の発生位置が残る`() {
		val vm = Mcvm.create()
		val main = vm.createClass("test.Main")
		var origin: Pair<McvmFunction?, Int>? = null
		main.createNativeFun("save()").setProcess { origin = vm.originFunction to vm.originPc }
		main.createNativeFun("rethrow(^mcvm.lang.Exception)").setProcess {
			val (function, pc) = checkNotNull(origin)
			throw McvmRuntimeException("rethrow", it.popObject(), null, null, function, pc, vm = vm)
		}
		val divide = main.createNormalFun("divide()I").apply { append(I.PUSH_1, 1, I.PUSH_1, 0, I.IDIV, I.RET) }
		main.createNormalFun("throwAgain()").appendCatching { append(I.THROW) }
		main.createNormalFun("restore()").appendCatching {
			for (signature in listOf("save()", "rethrow(^mcvm.lang.Exception)")) appendTestCall(signature)
		}
		vm.confirm()

		// `throw` 命令では、投げ直した場所に変わる。
		assertEquals("throwAgain()", assertFailsWith<McvmRuntimeException> { vm.invokeStatic("test.Main", "throwAgain()") }.originFunction?.signature?.text)
		val error = assertFailsWith<McvmRuntimeException> { vm.invokeStatic("test.Main", "restore()") }

		assertSame(divide, error.originFunction)
		assertEquals(4, error.originPc)
		assertEquals("mcvm.lang.ArithmeticException", error.exceptionClassName)
	}

	/** `test.Main` の `divide()I` を呼び出し、例外を捕まえると [appendHandler] が出力するコードを実行する。 */
	private fun FrameImage.appendCatching(appendHandler: FrameImage.() -> Unit) {
		val start = createAnchor()
		val end = createAnchor()
		append(I.TRY)
		appendIndex(addExceptionHandler(start, end, end))
		placeAnchor(start)
		appendTestCall("divide()I")
		append(I.RET)
		placeAnchor(end)
		appendHandler()
		append(I.RET)
	}

	private fun FrameImage.appendTestCall(signature: String) {
		append(I.FUN)
		appendIndex(addClassPool("^test.Main"))
		appendIndex(addSignaturePool(signature))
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

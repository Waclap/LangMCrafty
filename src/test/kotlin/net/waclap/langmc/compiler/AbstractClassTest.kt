// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test

/** 抽象クラスのテスト。 */
class AbstractClassTest : ClassTestKit() {
	private val shape = "Shape" to """
		class abstract:
		    val name: string
		    constructor(name: string):
		        § this.name = name
		    fun abstract area(scale: int = 2) -> int
		    fun protected abstract unit() -> string
		    fun open describe() -> string:
		        return "§name §{area()}§{this.unit()}"
	"""

	@Test
	fun `抽象クラスの型の値から、子クラスの実装を実行する`() = assertRuns(
		"User" to """
			val square: Shape = new Square(3)
			var other: Shape = new Cube()
			say §{square.describe()} §{square.area(1)} §{square.area()}
			say §{other.describe()} §{other.area(scale = 1)}
		""",
		shape,
		"Square" to """
			class:
			    L extends Shape
			    val size: int
			    constructor(size: int):
			        § super("square")
			        § this.size = size
			    fun override area(times: int) -> int:
			        return size * size * times
			    fun protected override unit() -> string:
			        return "m"
		""",
		"Solid" to """
			class abstract:
			    L extends Shape
			    constructor(name: string):
			        § super("solid " + name)
			    fun override unit() -> string:
			        return "m3"
			    fun abstract depth() -> int
		""",
		"Cube" to """
			class:
			    L extends Solid
			    constructor():
			        § super("cube")
			    fun override area(scale: int) -> int:
			        return depth() * scale
			    fun override depth() -> int:
			        return 5
			    fun override describe() -> string:
			        return "<" + super.describe() + ">"
		""",
		expected = listOf("say square 18m 9 18", "say <solid cube 10m3> 5"),
	)

	@Test
	fun `実装のあるメソッドを抽象メソッドで上書きすると、子クラスに実装が必要になる`() {
		val base = "Base" to "class open:\n    fun open f() -> int:\n        return 1"
		val middle = "Middle" to "class abstract:\n    L extends Base\n    fun abstract override f() -> int"
		assertRuns(
			"User" to "val base: Base = new Child()\nsay §{base.f()}",
			base,
			middle,
			"Child" to "class:\n    L extends Middle\n    fun override f() -> int:\n        return 2",
			expected = listOf("say 2"),
		)
		assertFileErrors(
			base,
			middle,
			"Child" to "class:\n    L extends Middle",
			"Other" to "class:\n    L extends Middle\n    fun override f() -> int:\n        return super.f()",
			expected = listOf(
				fileError("Child", 1, ErrorKind.NOT_IMPLEMENTED, "f", "Middle"),
				fileError("Other", 4, ErrorKind.ABSTRACT_SUPER_CALL, "f"),
			),
		)
	}

	@Test
	fun `抽象クラスの作成、実装の不足、抽象メソッドの super での呼び出しを、エラーにする`() = assertFileErrors(
		"A" to """
			class abstract:
			    fun abstract f()
			    fun protected abstract g(x: int) -> int
			    fun open h():
			        § f()
		""",
		"B" to "class abstract:\n    L extends A\n    fun override f():\n        § super.f()\n        § super.h()",
		"C" to "class open:\n    L extends A",
		"D" to "class:\n    L extends B",
		"E" to "class:\n    L extends C",
		"User" to "§ new A()\nval b = new B()\n§ b.f()\n§ new C()\nfun use(a: A):\n    § a.f()",
		expected = listOf(
			fileError("B", 4, ErrorKind.ABSTRACT_SUPER_CALL, "f"),
			fileError("C", 1, ErrorKind.NOT_IMPLEMENTED, "f", "A"),
			fileError("C", 1, ErrorKind.NOT_IMPLEMENTED, "g", "A"),
			fileError("D", 1, ErrorKind.NOT_IMPLEMENTED, "g", "A"),
			fileError("User", 1, ErrorKind.ABSTRACT_INSTANCE, "A"),
			fileError("User", 2, ErrorKind.ABSTRACT_INSTANCE, "B"),
		),
	)

	@Test
	fun `abstract と本体の有無の間違いを、エラーにする`() {
		assertErrors(
			"""
				class abstract:
				    fun abstract a():
				        pass
				    fun abstract b() -> int:
				        val x = 1
				    fun abstract c():
				    fun d()
				    fun open e(x: int) -> int
				    fun f() -> int
				        return 1
				    fun protected abstract g()
				    fun open abstract h()
				    fun private abstract i()
				    fun abstract j(x: int, x: int)
				§ 1 + 1
				fun k()
				fun abstract l():
				    pass
			""",
			error(2, ErrorKind.UNEXPECTED_BODY, "a"),
			error(4, ErrorKind.UNEXPECTED_BODY, "b"),
			error(6, ErrorKind.UNEXPECTED_BODY, "c"),
			error(7, ErrorKind.MISSING_BODY, "d"),
			error(8, ErrorKind.MISSING_BODY, "e"),
			error(9, ErrorKind.MISSING_BLOCK_COLON),
			error(12, ErrorKind.MISPLACED_MODIFIER, "open", "fun"),
			error(13, ErrorKind.MISPLACED_MODIFIER, "abstract", "fun"),
			error(14, ErrorKind.DUPLICATE_VARIABLE, "x"),
			error(16, ErrorKind.MISSING_BLOCK_COLON),
			error(17, ErrorKind.MISPLACED_MODIFIER, "abstract", "fun"),
		)
		assertErrors(
			"class open:\n    fun abstract f()\n    fun abstract g():\n        pass\n    fun h():\n        § f()\n§ new Test().f()",
			error(2, ErrorKind.ABSTRACT_IN_CONCRETE_CLASS, "f"),
			error(3, ErrorKind.ABSTRACT_IN_CONCRETE_CLASS, "g"),
			error(3, ErrorKind.UNEXPECTED_BODY, "g"),
		)
		assertErrors("class abstract open:\n    pass", error(1, ErrorKind.MISPLACED_MODIFIER, "open", "class"))
	}

	@Test
	fun `間違いのある抽象メソッドと子クラスに、実装の不足のエラーを追加しない`() = assertFileErrors(
		"A" to "class abstract:\n    fun abstract f(x: Unknown)\n    fun abstract g()",
		"B" to "class:\n    L extends A\n    fun override g(x):\n        pass",
		"C" to "class:\n    L extends D",
		"D" to "class abstract:\n    L extends Unknown\n    fun abstract g()",
		expected = listOf(
			fileError("A", 2, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			fileError("B", 3, ErrorKind.UNEXPECTED_TOKEN, ")"),
			fileError("D", 2, ErrorKind.UNKNOWN_CLASS, "Unknown"),
		),
	)

	@Test
	fun `抽象クラスの間違いから、子クラスにエラーを追加しない`() {
		assertFileErrors(
			"A" to "class abstract:\n    fun abstract f()\n    fun private abstract g()",
			"B" to "class abstract:\n    L extends A\n    fun private override f():\n        pass",
			"C" to "class:\n    L extends B",
			expected = listOf(
				fileError("A", 3, ErrorKind.MISPLACED_MODIFIER, "abstract", "fun"),
				fileError("B", 3, ErrorKind.NARROWER_ACCESS, "f", "public"),
			),
		)
		assertErrors(
			"class abstract:\n    fun abstract f() -> int\n        return 1",
			error(2, ErrorKind.UNEXPECTED_BODY, "f"),
		)
	}
}

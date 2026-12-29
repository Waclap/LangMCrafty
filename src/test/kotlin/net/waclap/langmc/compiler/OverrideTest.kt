// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

/** メソッドの上書きと、`super` を通した呼び出しのテスト。 */
class OverrideTest : ClassTestKit() {
	private val a = "A" to """
		class open:
		    fun open f(x: int) -> string:
		        return "A§x"
		    fun g() -> string:
		        return f(1) + this.f(2)
		    fun protected open h() -> string:
		        return "h"
	"""
	private val b = "B" to """
		class open:
		    L extends A
		    fun override open f(x: int) -> string:
		        return "B" + super.f(x + 10)
		    fun override h() -> string:
		        return "public " + super.h()
	"""
	private val c = "C" to """
		class:
		    L extends B
		    fun override f(x: int) -> string:
		        return "C" + super.f(x + 100)
	"""

	@Test
	fun `3 段の上書きで、値の実際のクラスのメソッドを実行し、super で親クラスのメソッドを実行する`() = assertRuns(
		"User" to """
			val a: A = new C()
			val b: B = new C()
			var x: A = new A()
			say §{a.f(1)} §{b.f(1)} §{a.g()} §{b.h()}
			say §{x.f(1)} §{x.g()}
			§ x = new B()
			say §{x.f(1)} §{x.g()}
		""",
		a, b, c,
		expected = listOf("say CBA111 CBA111 CBA111CBA112 public h", "say A1 A1A2", "say BA11 BA11BA12"),
	)

	@Test
	fun `上書きしていないクラスを挟んだ super で、近い親クラスのメソッドを実行する`() = assertRuns(
		"User" to "say §{new D().f(1)} §{new D().k()}",
		"D" to "class:\n    L extends M\n    fun override f(x: int) -> string:\n        return \"D\" + super.f(x)\n    fun k() -> string:\n        return super.g()",
		"M" to "class open:\n    L extends A",
		a,
		expected = listOf("say DA1 DA1DA2"),
	)

	@Test
	fun `親と子の同じ名前の private のメソッドを、それぞれのクラスから呼び出す`() = assertRuns(
		"User" to "val child = new Child()\nsay §{child.parent()} §{child.child()} §{child.f(1)}",
		"Base" to """
			class open:
			    fun private f() -> string:
			        return "base"
			    fun private g() -> string:
			        return "g base"
			    fun parent() -> string:
			        return f() + this.f() + g()
		""",
		"Child" to """
			class:
			    L extends Base
			    fun f(x: int) -> string:
			        return "child§x"
			    fun g() -> string:
			        return "g child"
			    fun child() -> string:
			        return f(2) + g()
		""",
		expected = listOf("say basebaseg base child2g child child1"),
	)

	@Test
	fun `省略された引数に、元のメソッドのデフォルト値を使う`() = assertRuns(
		"User" to """
			val c = new C()
			val a: A = c
			say §{a.f()} §{c.f()} §{c.f(second = 5)} §{a.f(y = 5)} §{c.g()}
		""",
		"A" to """
			const D = 3
			fun two() -> int:
			    return 2
			class open:
			    fun open f(x: int = D, y: int = two()) -> string:
			        return "A"
		""",
		"B" to "class open:\n    L extends A\n    fun override open f(a: int, b: int) -> string:\n        return \"B§a§b\"",
		"C" to """
			class:
			    L extends B
			    fun override f(first: int, second: int) -> string:
			        return "C§first§second" + super.f()
			    fun g() -> string:
			        return f(1)
		""",
		expected = listOf("say C32B32 C32B32 C35B32 C35B32 C12B32"),
	)

	@Test
	fun `親のコンストラクターから呼ばれた上書きメソッドは、代入の前の値を読む`() = assertRuns(
		"User" to "§ new Child()",
		"Base" to "class open:\n    constructor():\n        § show()\n    fun open show():\n        pass",
		"Child" to """
			class:
			    L extends Base
			    var a: int = 1
			    var b: bool = true
			    var c: char = 'c'
			    var d: string = "d"
			    var e: double = 1.5
			    var f: string
			    constructor():
			        § f = "f"
			        § show()
			    fun override show():
			        say §a §b §{c == '\u0000'} [§d] §e [§f]
		""",
		expected = listOf("say 0 false true [] 0.0 []", "say 1 true false [d] 1.5 [f]"),
	)

	@Test
	fun `未代入のオブジェクト型のフィールドを読み取ると、例外を起こす`() {
		for (body in listOf("val x = child", "§ child.f()", "§ child", "§ use(child)")) {
			val kit = ScriptTestKit()
			val errors = kit.compile(
				kit.project(
					"lmc/p",
					"Test" to "§ new Child()",
					"Base" to "class open:\n    constructor():\n        § show()\n    fun open show():\n        pass\n    fun f():\n        pass",
					"Child" to "class:\n    L extends Base\n    var child: Base = new Base()\n    fun override show():\n        $body\n        say after\n    fun use(base: Base):\n        pass",
				),
			)
			assertEquals(emptyList(), errors.values.flatten())
			kit.vm.confirm()
			val error = kit.runError()
			assertEquals(ScriptError("NullPointerException", "field is read before a value is assigned", "lmc/p/Child.lmc", 5), error, body)
			assertEquals(emptyList(), kit.commands)
		}
	}

	@Test
	fun `上書きの書き方の間違いを、エラーにする`() = assertFileErrors(
		"A" to """
			class open:
			    fun open a():
			        pass
			    fun b():
			        pass
			    fun open c():
			        pass
			    fun open d():
			        pass
			    fun private e():
			        pass
		""",
		"B" to """
			class open:
			    L extends A
			    fun a():
			        pass
			    fun b():
			        pass
			    fun override c():
			        pass
			    fun override e():
			        pass
			    fun override x():
			        pass
		""",
		"C" to """
			class:
			    L extends B
			    fun override b():
			        pass
			    fun override c():
			        pass
			    fun override d():
			        pass
			    fun private override a():
			        pass
		""",
		"D" to "class:\n    fun override x():\n        pass\nfun override y():\n    pass",
		expected = listOf(
			fileError("B", 3, ErrorKind.MISSING_OVERRIDE, "a", "A"),
			fileError("B", 5, ErrorKind.OVERRIDE_NOT_OPEN, "b", "A"),
			fileError("B", 9, ErrorKind.NOTHING_TO_OVERRIDE, "e"),
			fileError("B", 11, ErrorKind.NOTHING_TO_OVERRIDE, "x"),
			fileError("C", 3, ErrorKind.OVERRIDE_NOT_OPEN, "b", "B"),
			fileError("C", 5, ErrorKind.OVERRIDE_NOT_OPEN, "c", "B"),
			fileError("C", 9, ErrorKind.OVERRIDE_NOT_OPEN, "a", "B"),
			fileError("D", 2, ErrorKind.NOTHING_TO_OVERRIDE, "x"),
			fileError("D", 4, ErrorKind.MISPLACED_MODIFIER, "override", "fun"),
		),
	)

	@Test
	fun `元のメソッドと合わない上書きを、エラーにする`() = assertFileErrors(
		"A" to """
			class open:
			    fun open a(x: int, y: A) -> int:
			        return 1
			    fun open b() -> int, string:
			        return 1, ""
			    fun open c():
			        pass
			    fun open d(x: int = 1):
			        pass
			    fun protected open e():
			        pass
			    fun open f() -> double:
			        return 1.0
		""",
		"B" to """
			class:
			    L extends A
			    fun override a(x: int, y: B) -> int:
			        return 1
			    fun override b() -> int:
			        return 1
			    fun override c(x: int):
			        pass
			    fun override d(x: int = 1):
			        pass
			    fun private override e():
			        pass
			    fun override f() -> float:
			        return 1.0
		""",
		"C" to "class:\n    L extends A\n    fun protected override c():\n        pass\n    fun protected override e():\n        pass",
		expected = listOf(
			fileError("B", 3, ErrorKind.OVERRIDE_MISMATCH, "a", "A", "a(x: int, y: A) -> int"),
			fileError("B", 5, ErrorKind.OVERRIDE_MISMATCH, "b", "A", "b() -> int, string"),
			fileError("B", 7, ErrorKind.OVERRIDE_MISMATCH, "c", "A", "c()"),
			fileError("B", 9, ErrorKind.OVERRIDE_DEFAULT_VALUE, "x"),
			fileError("B", 11, ErrorKind.NARROWER_ACCESS, "e", "protected"),
			fileError("B", 13, ErrorKind.OVERRIDE_MISMATCH, "f", "A", "f() -> double"),
			fileError("C", 3, ErrorKind.NARROWER_ACCESS, "c", "public"),
		),
	)

	@Test
	fun `間違いのある宣言と、分からない親クラスの上書きに、エラーを追加しない`() = assertFileErrors(
		"A" to "class open:\n    fun open f(x: Unknown):\n        pass\n    fun open g(x: int) -> Unknown:\n        return 1",
		"B" to "class:\n    L extends A\n    fun override f(x: int):\n        pass\n    fun override g(x: int) -> int:\n        return 1",
		"C" to "class:\n    L extends Unknown\n    fun override f():\n        § super.f()\n        § super.g(1)",
		expected = listOf(
			fileError("A", 2, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			fileError("A", 4, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			fileError("C", 2, ErrorKind.UNKNOWN_CLASS, "Unknown"),
		),
	)

	@Test
	fun `super で呼び出せない関数と場所を、エラーにする`() = assertFileErrors(
		"A" to "class open:\n    val x: int = 1\n    fun private f():\n        pass\n    fun g(x: int):\n        pass",
		"B" to """
			class:
			    L extends A
			    constructor():
			        § super.g(1)
			    fun h():
			        § super.f()
			        § super.h()
			        § super.g()
			§ super.g(1)
		""",
		"C" to "class:\n    fun f():\n        § super.f()",
		"D" to "class:\n    L extends A\n    fun h(y: int = super.g(1)):\n        say §{super.x}",
		"E" to "class:\n    L extends A\n    val y: int\n    constructor():\n        § super.g(1)\n        § y = 1",
		expected = listOf(
			fileError("B", 6, ErrorKind.INACCESSIBLE_MEMBER, "f", "private"),
			fileError("B", 7, ErrorKind.UNKNOWN_MEMBER, "A", "h"),
			fileError("B", 8, ErrorKind.MISSING_ARGUMENT, "g", "x"),
			fileError("B", 9, ErrorKind.INSTANCE_IN_STATIC, "super"),
			fileError("C", 3, ErrorKind.UNKNOWN_MEMBER, "lmc.lang.Object", "f"),
			fileError("D", 3, ErrorKind.INSTANCE_IN_STATIC, "super"),
			fileError("D", 4, ErrorKind.UNEXPECTED_TOKEN, "}"),
			fileError("E", 5, ErrorKind.USE_BEFORE_ASSIGNED, "g", "y"),
		),
	)

	@Test
	fun `途中のクラスの間違った上書きから、子クラスにエラーを追加しない`() = assertFileErrors(
		"A" to "class open:\n    fun open f():\n        pass\n    fun open g(x: int = 1, y: int = 2):\n        pass",
		"B" to "class open:\n    L extends A\n    fun private override f():\n        pass\n    fun override g(x: int = 1, y: int):\n        pass",
		"C" to "class:\n    L extends B\n    fun override f():\n        § super.f()",
		expected = listOf(
			fileError("B", 3, ErrorKind.NARROWER_ACCESS, "f", "public"),
			fileError("B", 5, ErrorKind.OVERRIDE_DEFAULT_VALUE, "x"),
		),
	)

	@Test
	fun `親クラスが分からないときは、インターフェースの同じ名前の関数を super で呼び出してもエラーを追加しない`() {
		val shape = "Shape" to "interface:\n    fun area(scale: int) -> int"
		val child = "Child" to """
			class:
			    L extends Base Shape
			    fun override area(scale: int) -> int:
			        return super.area(scale)
		"""
		assertFileErrors(shape, child, expected = listOf(fileError("Child", 2, ErrorKind.UNKNOWN_CLASS, "Base")))
		assertFileErrors(
			shape,
			child,
			"Base" to "class open )\n    fun open area(scale: int) -> int:\n        return scale",
			expected = listOf(fileError("Base", 1, ErrorKind.UNEXPECTED_TOKEN, ")")),
		)
		assertFileErrors(
			shape,
			child,
			"Base" to "class abstract:\n    pass",
			expected = listOf(fileError("Child", 4, ErrorKind.ABSTRACT_SUPER_CALL, "area")),
		)
	}

	@Test
	fun `上書きの元の関数が分からないときは、省略された引数にエラーを追加しない`() {
		val child = "Child" to "class open:\n    L extends Base\n    fun override open f(x: int) -> int:\n        return x"
		val grandchild = "Grandchild" to "class:\n    L extends Child\n    fun override f(x: int) -> int:\n        return super.f()"
		val user = "User" to "say §{new Child().f()} §{new Grandchild().f()}"
		assertFileErrors(
			child,
			grandchild,
			user,
			"Base" to "class open )\n    fun open f(x: int = 1) -> int:\n        return x",
			expected = listOf(fileError("Base", 1, ErrorKind.UNEXPECTED_TOKEN, ")")),
		)
		assertFileErrors(
			child,
			grandchild,
			user,
			"Base" to "class open:\n    fun open f(x: int = 1) -> int )\n        return x",
			expected = listOf(fileError("Base", 2, ErrorKind.UNEXPECTED_TOKEN, ")")),
		)
		assertFileErrors(
			"Base" to "interface:\n    fun f(x: int = 1) -> int )",
			"Child" to "class:\n    L Base\n    fun override f(x: int) -> int:\n        return x",
			"User" to "say §{new Child().f()}",
			expected = listOf(fileError("Base", 2, ErrorKind.UNEXPECTED_TOKEN, ")")),
		)
	}
}

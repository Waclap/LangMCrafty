// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 戻り値の型を子クラスに狭くした上書きと実装のテスト。 */
class BridgeTest : ClassTestKit() {
	/** 3 段で継承したクラス。戻り値の型に使う。 */
	private val values = arrayOf(
		"V1" to "class open:\n    val text: string\n    constructor(text: string):\n        § this.text = text",
		"V2" to "class open:\n    L extends V1\n    constructor(text: string):\n        § super(text + \"2\")\n    fun two() -> string:\n        return text",
		"V3" to "class:\n    L extends V2\n    constructor(text: string):\n        § super(text + \"3\")",
	)
	private val maker = "Maker" to "interface:\n    fun make(a: string = \"i\", b: double = 0.5) -> V1"

	@Test
	fun `2 段階で戻り値の型を狭くしたメソッドを、すべての型の値から実行する`() = assertRuns(
		"User" to """
			val c = new C()
			val a: A = c
			val b: B = c
			val i: Maker = c
			say §{a.make("a", 1.5).text} §{b.make("b", 2.5).two()} §{c.make("c", 3.5).two()} §{i.make(b = 4.5).text}
			val onlyB: A = new B()
			val interfaceB: Maker = new B()
			say §{onlyB.make().text} §{interfaceB.make().text} §{new A().make().text}
		""",
		*values,
		maker,
		"A" to "class open:\n    fun open make(a: string = \"x\", b: double = 1.0) -> V1:\n        return new V1(\"A§a§b\")",
		"B" to "class open:\n    L extends A Maker\n    fun override open make(a: string, b: double) -> V2:\n        return new V2(\"B§a§b\")",
		"C" to "class:\n    L extends B\n    fun override make(a: string, b: double) -> V3:\n        val base = super.make(a, b)\n        return new V3(\"C\" + base.two())",
		expected = listOf("say CBa1.5232 CBb2.5232 CBc3.5232 CBi4.5232", "say Bx1.02 Bi0.52 Ax1.0"),
	)

	@Test
	fun `継承した関数で、戻り値の型が違うインターフェースを実装する`() = assertRuns(
		"User" to """
			val child: Maker = new Child()
			val leaf: Maker = new Leaf()
			val override: Maker = new Override()
			val middle: Middle = new Override()
			say §{child.make("a").text} §{leaf.make("b").text} §{override.make("c").text} §{middle.make("d", 1.0).text}
		""",
		*values,
		maker,
		"Base" to "class open:\n    fun open make(a: string, b: double) -> V2:\n        return new V2(\"§a§b\")",
		"Child" to "class:\n    L extends Base Maker",
		"Middle" to "class abstract:\n    L extends Base Maker",
		"Leaf" to "class:\n    L extends Middle",
		"Override" to "class:\n    L extends Middle\n    fun override make(a: string, b: double) -> V3:\n        return new V3(\"o\" + a)",
		expected = listOf("say a0.52 b0.52 oc32 od32"),
	)

	@Test
	fun `抽象メソッドで戻り値の型を狭くし、子クラスで実装する`() = assertRuns(
		"User" to "val c = new C()\nval a: A = c\nval b: B = c\nval i: I = c\nsay §{a.f().text} §{b.f().two()} §{i.f().text} §{c.f().text}",
		*values,
		"I" to "interface:\n    fun f() -> V1",
		"A" to "class open:\n    fun open f() -> V1:\n        return new V1(\"a\")",
		"B" to "class abstract:\n    L extends A I\n    fun abstract override f() -> V2",
		"C" to "class:\n    L extends B\n    fun override f() -> V3:\n        return new V3(\"c\")",
		expected = listOf("say c32 c32 c32 c32"),
	)

	@Test
	fun `複数の戻り値の一部だけを狭くする`() = assertRuns(
		"User" to "val a: A = new B()\nval x, y, z = a.f(1, 2L)\nsay §x §{y.text} §z\nval b = new B()\nval p, q, r = b.f(3, 4L)\nsay §p §{q.two()} §r",
		*values,
		"A" to "class open:\n    fun open f(a: int, b: long) -> int, V1, string:\n        return a, new V1(\"a\"), \"§b\"",
		"B" to "class:\n    L extends A\n    fun override f(a: int, b: long) -> int, V2, string:\n        return a + 1, new V2(\"b\"), \"§b!\"",
		expected = listOf("say 2 b2 2!", "say 4 b2 4!"),
	)

	@Test
	fun `子クラスではない型への変更を、エラーにする`() = assertFileErrors(
		*values,
		"A" to "class open:\n    fun open f() -> V2:\n        return new V2(\"\")\n    fun open g() -> float:\n        return 1.0f\n    fun open h(x: V2):\n        pass",
		"B" to """
			class:
			    L extends A
			    fun override f() -> V1:
			        return new V1("")
			    fun override g() -> int:
			        return 1
			    fun override h(x: V3):
			        pass
		""",
		"I" to "interface:\n    fun f() -> V3",
		"C" to "class:\n    L extends A I",
		"D" to "class:\n    L extends A I\n    fun override f() -> V2:\n        return new V2(\"\")",
		expected = listOf(
			fileError("B", 3, ErrorKind.OVERRIDE_MISMATCH, "f", "A", "f() -> V2"),
			fileError("B", 5, ErrorKind.OVERRIDE_MISMATCH, "g", "A", "g() -> float"),
			fileError("B", 7, ErrorKind.OVERRIDE_MISMATCH, "h", "A", "h(x: V2)"),
			fileError("C", 1, ErrorKind.NOT_IMPLEMENTED, "f", "I"),
			fileError("D", 3, ErrorKind.OVERRIDE_MISMATCH, "f", "I", "f() -> V3"),
		),
	)

	@Test
	fun `ブリッジ関数を通る呼び出しが深すぎるときも、例外の位置が分かる`() {
		val kit = ScriptTestKit()
		val errors = kit.compile(
			kit.project(
				"lmc/p",
				"Test" to "§ new B().f()",
				"A" to "class open:\n    fun open f() -> A:\n        return this",
				"B" to "class:\n    L extends A\n    fun override f() -> B:\n        val a: A = this\n        § a.f()\n        return this",
			),
		)
		assertEquals(emptyList(), errors.values.flatten())
		kit.vm.confirm()
		val error = kit.runError()
		assertEquals("lmc/p/B.lmc", error.path)
		assertTrue(error.line in listOf(3, 5), "$error")
	}

	@Test
	fun `戻り値の型が違う複数のインターフェースを、1 つの関数で実装する`() = assertRuns(
		"User" to "val c = new C()\nval first: First = c\nval second: Second = c\nsay §{first.f().text} §{second.f().two()} §{c.f().text} §{c.show()}",
		*values,
		"First" to "interface:\n    fun f() -> V1",
		"Second" to "interface:\n    fun f() -> V2",
		"Base" to "class open:\n    fun private f() -> V1:\n        return new V1(\"base\")\n    fun show() -> string:\n        return f().text",
		"C" to "class:\n    L extends Base First Second\n    fun override f() -> V3:\n        return new V3(\"c\")",
		expected = listOf("say c32 c32 c32 base"),
	)
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test

/** インターフェースのテスト。 */
class InterfaceTest : ClassTestKit() {
	private val named = "Named" to "interface:\n    val name: string\n    fun rename(name: string = \"none\")"
	private val sized = "Sized" to "interface:\n    fun size(scale: int) -> int"

	@Test
	fun `インターフェース型の値から、実際のクラスの関数とプロパティを使う`() = assertRuns(
		"User" to """
			fun show(value: Named) -> string:
			    return value.name
			fun create(isBox: bool) -> Sized:
			    if isBox:
			        return new Box("b")
			    return new Line()
			val box = new Box("a")
			var named: Named = box
			§ named.rename()
			say §{show(box)} §{named.name} §{box.name}
			§ named.rename(name = "c")
			say §{show(named)}
			§ named = new BigBox()
			say §{named.name} §{create(true).size(2)} §{create(false).size(scale = 2)}
			val sized: Sized = new BigBox()
			say §{sized.size(3)}
		""",
		named,
		sized,
		"Box" to """
			class open:
			    L Named Sized
			    var text: string
			    val override name: string
			        get -> "box " + text
			    constructor(text: string):
			        § this.text = text
			    fun override rename(text: string):
			        § this.text = text
			    fun override open size(scale: int) -> int:
			        return scale
		""",
		"BigBox" to """
			class:
			    L extends Box
			    constructor():
			        § super("big")
			    fun override size(scale: int) -> int:
			        return super.size(scale) * 100
		""",
		"Line" to "class:\n    L Sized\n    fun override size(x: int) -> int:\n        return -x",
		expected = listOf("say box none box none box none", "say box c", "say box big 2 -2", "say 300"),
	)

	@Test
	fun `抽象クラスが実装しなかったものを、子クラスで実装する`() = assertRuns(
		"User" to "val part: Part = new Leaf()\nval named: Named = part\nsay §{part.describe()} §{named.name} §{part.name}",
		named,
		"Part" to """
			class abstract:
			    L Named
			    fun describe() -> string:
			        § rename()
			        § this.rename("x")
			        return "<§name§{this.name}>"
		""",
		"Leaf" to """
			class:
			    L extends Part
			    var count: int = 0
			    val override name: string
			        get:
			            return "leaf§count"
			    fun override rename(name: string):
			        § count += 1
		""",
		expected = listOf("say <leaf2leaf2> leaf2 leaf2"),
	)

	@Test
	fun `親クラスから継承した public の関数とプロパティを、実装として使う`() = assertRuns(
		"User" to "val named: Named = new Child()\n§ named.rename()\nval sized: Sized = new Child()\nsay §{named.name} §{sized.size(4)}",
		named,
		sized,
		"Base" to """
			class open:
			    var text: string = "a"
			    val name: string
			        get -> text
			    fun rename(value: string):
			        § text = value
			    fun size(value: int) -> int:
			        return value
		""",
		"Child" to "class:\n    L extends Base Named Sized",
		expected = listOf("say none 4"),
	)

	@Test
	fun `複数のインターフェースの同じ関数を 1 つの関数で実装し、最初のデフォルト値を使う`() = assertRuns(
		"User" to "val c = new C()\nval a: A = c\nval b: B = c\nsay §{c.f()} §{a.f()} §{b.f()}",
		"A" to "interface:\n    fun f(x: int = 1) -> int",
		"B" to "interface:\n    fun f(y: int = 2) -> int",
		"C" to "class:\n    L A B\n    fun override f(z: int) -> int:\n        return z",
		expected = listOf("say 1 1 2"),
	)

	@Test
	fun `インターフェースのファイルのトップレベルのコードを、main で実行する`() = assertRuns(
		"User" to "§ I.main()",
		"I" to "args: (a: int = 1)\nsay main §{f()}\nfun f() -> int:\n    return a()\nfun a() -> int:\n    return 2\ninterface private:\n    pass",
		expected = listOf("say main 2"),
	)

	@Test
	fun `実装していない関数とプロパティを、エラーにする`() = assertFileErrors(
		named,
		sized,
		"None" to "class:\n    L Named Sized",
		"Part" to "class abstract:\n    L Named Sized\n    fun override rename(name: string):\n        pass",
		"Child" to "class open:\n    L extends Part",
		"GrandChild" to "class:\n    L extends Child Named",
		"Base" to """
			class open:
			    val name: string = "a"
			    fun protected rename(name: string):
			        pass
			    fun size(scale: string) -> int:
			        return 1
		""",
		"Unfit" to "class:\n    L extends Base Named Sized",
		"Hidden" to "class open:\n    fun private size(scale: int) -> int:\n        return 1",
		"HiddenChild" to "class:\n    L extends Hidden Sized",
		"User" to "§ new Named()\nval x: Sized = new Sized(1)",
		expected = listOf(
			fileError("None", 1, ErrorKind.NOT_IMPLEMENTED, "rename", "Named"),
			fileError("None", 1, ErrorKind.NOT_IMPLEMENTED, "size", "Sized"),
			fileError("None", 1, ErrorKind.NOT_IMPLEMENTED, "name", "Named"),
			fileError("Child", 1, ErrorKind.NOT_IMPLEMENTED, "size", "Sized"),
			fileError("Child", 1, ErrorKind.NOT_IMPLEMENTED, "name", "Named"),
			fileError("Unfit", 1, ErrorKind.NOT_IMPLEMENTED, "rename", "Named"),
			fileError("Unfit", 1, ErrorKind.NOT_IMPLEMENTED, "size", "Sized"),
			fileError("Unfit", 1, ErrorKind.NOT_IMPLEMENTED, "name", "Named"),
			fileError("HiddenChild", 1, ErrorKind.NOT_IMPLEMENTED, "size", "Sized"),
			fileError("User", 1, ErrorKind.ABSTRACT_INSTANCE, "Named"),
			fileError("User", 2, ErrorKind.ABSTRACT_INSTANCE, "Sized"),
		),
	)

	@Test
	fun `インターフェースの関数とプロパティに合わない定義を、エラーにする`() = assertFileErrors(
		"I" to """
			interface:
			    val a: int
			    val b: int
			    val c: int
			    val d: int
			    val e: int
			    fun f()
			    fun g(x: int = 1)
			    fun h()
			    fun i()
		""",
		"C" to """
			class:
			    L I
			    val a: int
			        get -> 1
			    val override b: string
			        get -> ""
			    val override c: int
			    val override private d: int
			        get -> 1
			    var override e: int
			        get -> 1
			        set(value):
			            pass
			    val override z: int
			        get -> 1
			    fun f():
			        pass
			    fun override g(x: int = 2):
			        pass
			    fun protected override h():
			        pass
			    fun override i() -> int:
			        return c
		""",
		"D" to "class abstract:\n    L I\nfun f():\n    pass",
		expected = listOf(
			fileError("C", 3, ErrorKind.MISSING_OVERRIDE, "a", "I"),
			fileError("C", 5, ErrorKind.OVERRIDE_MISMATCH, "b", "I", "b: int"),
			fileError("C", 7, ErrorKind.NOT_IMPLEMENTED, "c", "I"),
			fileError("C", 8, ErrorKind.NARROWER_ACCESS, "d", "public"),
			fileError("C", 10, ErrorKind.MISPLACED_MODIFIER, "override", "var"),
			fileError("C", 14, ErrorKind.NOTHING_TO_OVERRIDE, "z"),
			fileError("C", 16, ErrorKind.MISSING_OVERRIDE, "f", "I"),
			fileError("C", 18, ErrorKind.OVERRIDE_DEFAULT_VALUE, "x"),
			fileError("C", 20, ErrorKind.NARROWER_ACCESS, "h", "public"),
			fileError("C", 22, ErrorKind.OVERRIDE_MISMATCH, "i", "I", "i()"),
			fileError("D", 3, ErrorKind.DUPLICATE_FUNCTION, "f"),
		),
	)

	@Test
	fun `インターフェースに書けないものを、エラーにする`() {
		assertErrors(
			"""
				interface:
				    L Other
				    var a: int
				    val b: int = 1
				    val c: int
				        get -> 1
				    constructor():
				        pass
				    fun f():
				        pass
				    fun g() -> int:
				    if x:
				        pass
				val x: Test = 1
			""",
			error(2, ErrorKind.INVALID_CLASS_LINE),
			error(3, ErrorKind.INVALID_CLASS_LINE),
			error(4, ErrorKind.INVALID_CLASS_LINE),
			error(6, ErrorKind.INVALID_CLASS_LINE),
			error(7, ErrorKind.INVALID_CLASS_LINE),
			error(9, ErrorKind.UNEXPECTED_BODY, "f"),
			error(11, ErrorKind.UNEXPECTED_BODY, "g"),
			error(12, ErrorKind.INVALID_CLASS_LINE),
		)
		assertErrors(
			"""
				interface open:
				    fun open a()
				    fun abstract b()
				    fun override c()
				    fun private d()
				    fun public e()
				    val protected f: int
				    val public g: int
				    val override h: int
			""",
			error(1, ErrorKind.MISPLACED_MODIFIER, "open", "interface"),
			error(2, ErrorKind.MISPLACED_MODIFIER, "open", "fun"),
			error(3, ErrorKind.MISPLACED_MODIFIER, "abstract", "fun"),
			error(4, ErrorKind.MISPLACED_MODIFIER, "override", "fun"),
			error(5, ErrorKind.MISPLACED_MODIFIER, "private", "fun"),
			error(7, ErrorKind.MISPLACED_MODIFIER, "protected", "val"),
			error(9, ErrorKind.MISPLACED_MODIFIER, "override", "val"),
		)
		assertErrors("interface:\n    fun static f()\n    const X = 1", error(2, ErrorKind.UNSUPPORTED_SYNTAX, "static"), error(3, ErrorKind.UNSUPPORTED_LINE, "const"))
		assertErrors("interface:\n    pass\nclass:\n    pass", error(3, ErrorKind.MULTIPLE_CLASSES))
		assertErrors("interface:", error(1, ErrorKind.EMPTY_BLOCK))
		assertErrors("interface Name:\n    fun f()", error(1, ErrorKind.UNEXPECTED_TOKEN, "Name"))
	}

	@Test
	fun `L の行に、種類の違うクラスを書くとエラーにする`() = assertFileErrors(
		named,
		"Base" to "class open:\n    pass",
		"A" to "class:\n    L extends Named",
		"B" to "class:\n    L Base Named",
		"C" to "class:\n    L Unknown\n    fun override f():\n        pass\n    val override x: int\n        get -> 1",
		expected = listOf(
			fileError("A", 2, ErrorKind.INVALID_PARENT, "Named", "class"),
			fileError("B", 2, ErrorKind.INVALID_PARENT, "Base", "interface"),
			fileError("C", 2, ErrorKind.UNKNOWN_CLASS, "Unknown"),
		),
	)

	@Test
	fun `インターフェースのプロパティには代入できず、実装していない型には変換できない`() = assertFileErrors(
		named,
		sized,
		"C" to "class:\n    L Sized\n    fun override size(x: int) -> int:\n        return x",
		"User" to "fun f(named: Named, c: C):\n    § named.name = \"\"\n    val other: Named = c\n    val sized: Sized = c\n    val back: C = sized\n    § sized.other()",
		expected = listOf(
			fileError("User", 2, ErrorKind.READ_ONLY_VARIABLE, "name"),
			fileError("User", 3, ErrorKind.TYPE_MISMATCH, "Named", "C"),
			fileError("User", 5, ErrorKind.TYPE_MISMATCH, "C", "Sized"),
			fileError("User", 6, ErrorKind.UNKNOWN_MEMBER, "Sized", "other"),
		),
	)

	@Test
	fun `親クラスで報告した実装の間違いを、子クラスで繰り返さない`() = assertFileErrors(
		named,
		sized,
		"Base" to """
			class open:
			    L Named Sized
			    val override name: string
			        get -> ""
			    fun override open rename(name: int):
			        pass
			    fun protected override open size(scale: int) -> int:
			        return 1
		""",
		"Child" to """
			class:
			    L extends Base
			    val name: string = ""
			    fun override rename(name: int):
			        pass
			    fun protected override size(scale: int) -> int:
			        return 2
		""",
		expected = listOf(
			fileError("Base", 5, ErrorKind.OVERRIDE_MISMATCH, "rename", "Named", "rename(name: string)"),
			fileError("Base", 7, ErrorKind.NARROWER_ACCESS, "size", "public"),
			fileError("Child", 3, ErrorKind.INHERITED_NAME, "name", "Base"),
		),
	)

	@Test
	fun `親クラスに同じ名前の private の関数があっても、インターフェースの関数を実装して呼び出す`() = assertRuns(
		"User" to "val middle: Middle = new Leaf()\nval sized: Sized = middle\nsay §{middle.size(1)} §{sized.size(2)} §{middle.show()}",
		sized,
		"Base" to "class open:\n    fun private size(scale: int) -> int:\n        return -1\n    fun show() -> int:\n        return size(1)",
		"Middle" to "class abstract:\n    L extends Base Sized",
		"Leaf" to "class:\n    L extends Middle\n    fun override size(scale: int) -> int:\n        return scale * 10",
		expected = listOf("say 10 20 -1"),
	)
}

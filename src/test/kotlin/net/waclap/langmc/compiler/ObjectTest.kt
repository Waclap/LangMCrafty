// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import net.waclap.mcvm.interpreter.BuiltinExceptionKind
import net.waclap.mcvm.interpreter.throwException
import net.waclap.mcvm.model.NativeProcess

class ObjectTest : ClassTestKit() {
	/** `equals` が呼ばれるたびにコマンドを実行し、`id` で比べるクラス。 */
	private val item = "Item" to """
		class open:
		    val id: int
		    constructor(id: int):
		        § this.id = id
		    fun override operator equals(other: Object) -> bool:
		        say equals §id
		        return other is Item && ((Item) other).id == id
		    fun override hash() -> int:
		        return id
		    fun override toString() -> string:
		        return "Item(§id)"
	"""

	private val named = "Named" to """
		interface:
		    fun name() -> string
	"""

	private val plain = "a.Plain" to """
		package a
		import Named
		class open:
		    L Named
		    fun override name() -> string:
		        return "plain"
	"""

	// 標準クラスと fun native

	private val nativeSource = SourceFile(
		"lmc.lang.Box",
		"library/Box.lmc",
		"""
			package lmc.lang
			class open:
			    val base: int
			    constructor(base: int):
			        § this.base = base
			    fun native add(a: int, b: int = 2) -> int
			    fun native open name() -> string
			    fun native fail()
			    fun twice() -> int:
			        return add(base, b = base)
		""".trimIndent().withDollars(),
	)

	private val nativeProcesses = mapOf(
		"lmc.lang.Box.add(I;I)I" to NativeProcess {
			val b = it.popInt()
			val a = it.popInt()
			it.popObject()
			it.pushInt(a * 10 + b)
		},
		"lmc.lang.Box.name()T" to NativeProcess {
			it.popObject()
			it.pushString("box")
		},
		"lmc.lang.Box.fail()" to NativeProcess { it.throwException(BuiltinExceptionKind.ARITHMETIC, "failed") },
	)

	@Test
	fun `標準クラスの native 関数を、ほかの関数と同じ書き方で呼び出せる`() {
		val kit = ScriptTestKit(library = libraryWith(nativeSource, natives = nativeProcesses))
		val child = "Child" to """
			class:
			    L extends Box
			    constructor():
			        § super(7)
			    fun override name() -> string:
			        return "child " + super.name()
		""".trimIndent()
		val source = """
			val box = new Box(3)
			say §{box.add(1)} §{box.add(1, 5)} §{box.add(b = 4, a = 6)} §{box.twice()} §{box.name()}
			val child: Box = new Child()
			say §{child.name()} §{child.twice()}
			val none: Box? = null
			say §{none?.add(1) ?: 0} §{(box ?: child).add(2)}
			§ box.fail()
		""".trimIndent()

		assertEquals(emptyList(), kit.compile(kit.project("lmc/p", "Test" to source, child)).values.single())
		kit.vm.confirm()

		assertEquals(ScriptError("ArithmeticException", "failed", "lmc/p/Test.lmc", 7), kit.runError())
		assertEquals(listOf("say 12 15 64 33 box", "say child box 77", "say 0 22"), kit.commands)
	}

	@Test
	fun `利用者のスクリプトの native 関数を、使った場所にエラーを追加せずに報告する`() {
		for (body in listOf("", ":\n        § 1 + x")) {
			assertErrors("class:\n    fun native f() -> int$body\n§ new Test().f()", error(2, ErrorKind.NATIVE_IN_SCRIPT))
			assertErrors("interface:\n    fun native f() -> int$body", error(2, ErrorKind.NATIVE_IN_SCRIPT))
			assertErrors("class abstract:\n    fun abstract native f() -> int$body", error(2, ErrorKind.NATIVE_IN_SCRIPT))
		}
		for (body in listOf("", ":\n    § 1 + x")) {
			assertErrors("fun native f() -> int$body\n§ f()", error(1, ErrorKind.NATIVE_IN_SCRIPT))
		}
	}

	@Test
	fun `対応する処理の無い native 関数を、標準クラスのエラーにする`() {
		val kit = ScriptTestKit(library = libraryWith(nativeSource, natives = nativeProcesses - "lmc.lang.Box.add(I;I)I"))
		val user = kit.project("lmc/a", "A" to "§ new Box(1)")
		val other = kit.project("lmc/b", "B" to "say b", "C" to "§ B.main()")

		val result = kit.compiler.compile(listOf(user, other))

		assertEquals(listOf(CompileError("library/Box.lmc", 6, ErrorKind.MISSING_NATIVE, listOf("lmc.lang.Box.add(I;I)I"))), result.libraryErrors)
		assertEquals(
			listOf(listOf(CompileError("lmc/a/A.lmc", 1, ErrorKind.PROJECT_STOPPED, listOf("lmc.lang.Box", "langmc/library"))), emptyList()),
			listOf(user, other).map { result.errors[it] },
		)
	}

	@Test
	fun `標準クラスの native 関数の、本体と書ける場所を調べる`() {
		val source = """
			package lmc.lang
			fun native top()
			class abstract:
			    fun native f() -> int:
			        return 1
			    fun native abstract g()
			    fun h()
		""".trimIndent()
		val natives = listOf("top()", "f()I", "g()").associate { "lmc.lang.Bad.$it" to NativeProcess {} }
		val kit = ScriptTestKit(library = libraryWith(SourceFile("lmc.lang.Bad", "Bad.lmc", source), natives = natives))

		assertEquals(
			listOf(
				CompileError("Bad.lmc", 2, ErrorKind.MISPLACED_MODIFIER, listOf("native", "fun")),
				CompileError("Bad.lmc", 4, ErrorKind.UNEXPECTED_BODY, listOf("f")),
				CompileError("Bad.lmc", 6, ErrorKind.MISPLACED_MODIFIER, listOf("native", "fun")),
				CompileError("Bad.lmc", 7, ErrorKind.MISSING_BODY, listOf("h")),
			),
			kit.compiler.compile(emptyList()).libraryErrors,
		)
	}

	@Test
	fun `標準クラスと VM のクラスの名前だけを、使えない名前とみなす`() {
		val kit = ScriptTestKit(library = libraryWith(nativeSource, natives = nativeProcesses))

		assertEquals(
			listOf("lmc.lang.Object", "lmc.lang.Box", "mcvm.lang.Exception"),
			listOf("lmc.lang.Object", "lmc.lang.Box", "mcvm.lang.Exception", "Object", "lmc.lang.Other").filter(kit.compiler::isReserved),
		)
	}

	// Object

	@Test
	fun `クラスとインターフェースの値を、Object 型として使える`() = assertCommands(
		"""
			fun describe(value: Object) -> string:
			    return value.toString()
			val named: Named = new a.Plain()
			var value: Object = named
			say §{describe(named)} §{describe(new Item(1))} §{describe(new Object())}
			say §{named.toString()} §{named.equals(value)} §{named.hash() == value.hash()}
			§ value = new Item(2)
			say §{value is Item} §{value is a.Plain} §{((Item) value).id}
			val none: Object? = null
			say §{none?.toString() ?: "none"}
			val chosen: Object = if (value is Item) value else named
			say §{chosen.toString()}
		""",
		"say Plain Item(1) Object", "say Plain true true", "say true false 2", "say none", "say Item(2)",
		others = arrayOf(item, named, plain),
	)

	@Test
	fun `上書きしていない 3 つの関数は、インスタンスごとの結果とクラス名を返す`() {
		assertCommands(
			"""
				val a = new a.Plain()
				val b = new a.Plain()
				say §{a.equals(a)} §{a.equals(b)} §{a.hash() == a.hash()} §{a.toString()}
			""",
			"say true false true Plain", others = arrayOf(named, plain),
		)
		// 識別ハッシュは、まれに重なる。
		val hashes = run("Test" to "§ run(\"§{new Object().hash()}\")\n".repeat(20))
		assertNotEquals(1, hashes.distinct().size)
	}

	@Test
	fun `上書きした関数を、Object 型の値からも呼び出し、super で元の関数を呼び出せる`() = assertCommands(
		"""
			val a: Object = new Test()
			say §{a.toString()} §{a.hash()} §{a.equals(a)} §{a.equals(new Test())}
			class:
			    fun override operator equals(value: Object) -> bool:
			        return !super.equals(value)
			    fun override hash() -> int:
			        return if (super.hash() == super.hash()) 5 else 0
			    fun override toString() -> string:
			        return "<" + super.toString() + ">"
		""",
		"say <Test> 5 false true",
	)

	@Test
	fun `インターフェースに書いた Object の関数を、継承した関数で実装できる`() = assertCommands(
		"""
			val x: Text = new Test()
			say §{x.toString()}
			class:
			    L Text
		""",
		"say Test",
		others = arrayOf("Text" to "interface:\n    fun toString() -> string"),
	)

	@Test
	fun `Object の関数の上書きの間違いを報告する`() {
		val errors = mapOf(
			"fun override equals(other: Object) -> bool:" to listOf(error(2, ErrorKind.MISSING_MODIFIER, "operator", "equals")),
			"fun operator equals(other: Object) -> bool:" to listOf(error(2, ErrorKind.MISSING_OVERRIDE, "equals", "lmc.lang.Object")),
			"fun override operator equals(other: Test) -> bool:" to
				listOf(error(2, ErrorKind.OVERRIDE_MISMATCH, "equals", "lmc.lang.Object", "equals(other: Object) -> bool")),
			"fun override operator hash() -> int:" to listOf(error(2, ErrorKind.UNKNOWN_OPERATOR_FUNCTION, "hash")),
			"fun private override toString() -> string:" to listOf(error(2, ErrorKind.NARROWER_ACCESS, "toString", "public")),
			"fun toString() -> string:" to listOf(error(2, ErrorKind.MISSING_OVERRIDE, "toString", "lmc.lang.Object")),
		)
		for ((header, expected) in errors) {
			val value = header.substringAfter("-> ").removeSuffix(":").let { mapOf("bool" to "true", "int" to "1", "string" to "\"\"").getValue(it) }
			val actual = compileErrors("Test" to "class:\n    $header\n        return $value")
			assertEquals(expected.map { it.kind to it.args.take(2) }, actual.map { it.kind to it.args.take(2) }, header)
			assertEquals(expected.map { it.line }, actual.map { it.line }, header)
		}
		assertErrors("fun hash() -> int:\n    return 1\nclass:\n    pass", error(1, ErrorKind.DUPLICATE_FUNCTION, "hash"))
		// クラスの定義が無ければ、`Object` の関数を継承しない。
		assertCommands("fun hash() -> int:\n    return 1\nsay §{hash()}", "say 1")
	}

	@Test
	fun `プリミティブ型と、無いメンバーを、Object として使えない`() = assertErrors(
		"""
			val a: Object = 1
			val b: Object = "a"
			val c: Object = null
			val d: Object = new Test()
			§ d.missing()
			val e: Test = d
			class:
			    pass
		""",
		error(1, ErrorKind.TYPE_MISMATCH, "lmc.lang.Object", "int"),
		error(2, ErrorKind.TYPE_MISMATCH, "lmc.lang.Object", "string"),
		error(3, ErrorKind.TYPE_MISMATCH, "lmc.lang.Object", "null"),
		error(5, ErrorKind.UNKNOWN_MEMBER, "lmc.lang.Object", "missing"),
		error(6, ErrorKind.TYPE_MISMATCH, "Test", "lmc.lang.Object"),
	)

	// === と !==

	@Test
	fun `参照の比較は、equals を呼ばずに、同じインスタンスかどうかを調べる`() = assertCommands(
		"""
			val a = new Item(1)
			val b = new Item(1)
			val same: Object = a
			val none: Item? = null
			say §{a === b} §{a === same} §{a !== b} §{a !== same}
			say §{none === a} §{none === none} §{a !== none} §{a === null} §{none === null} §{null !== none}
			say §{(a === b) == false}
		""",
		"say false true true false", "say false true true false true false", "say true",
		others = arrayOf(item),
	)

	@Test
	fun `参照の比較を、等しさの比較と同じ優先順位で読む`() {
		assertCommands(
			"""
				val a = new Item(1)
				val none: Item? = null
				say §{a === a && 1 < 2} §{none ?: a === a} §{true || a !== a}
			""",
			"say true true true", others = arrayOf(item),
		)
		for (expression in listOf("a === a === a", "a == a !== a", "a === a??")) {
			val last = Regex("[=!]==?|\\?\\?").findAll(expression).last().value
			assertErrors("val a = new Item(1)\n§ $expression", error(2, ErrorKind.CHAINED_COMPARISON, last), others = arrayOf(item))
		}
	}

	@Test
	fun `プリミティブ型の参照の比較と、オブジェクトとの比較を、エラーにする`() {
		val errors = mapOf(
			"1 === 1" to listOf("===", "int", "int"),
			"\"a\" !== \"a\"" to listOf("!==", "string", "string"),
			"a === 1" to listOf("===", "Item", "int"),
			"1 === null" to listOf("===", "int", "null"),
			"a == 1" to listOf("==", "Item", "int"),
			"true != a" to listOf("!=", "bool", "Item"),
			"none == \"a\"" to listOf("==", "Item?", "string"),
		)
		for ((expression, args) in errors) {
			assertErrors(
				"val a = new Item(1)\nval none: Item? = null\n§ $expression",
				error(3, ErrorKind.INVALID_OPERANDS, *args.toTypedArray()),
				others = arrayOf(item),
			)
		}
	}

	// ==

	@Test
	fun `等しさの比較は、左側の equals を 1 回だけ呼ぶ`() = assertCommands(
		"""
			val a = new Item(1)
			val b: Object = new Item(1)
			val c = new Item(2)
			§ print("")
			say §{a == b}
			say §{a != b}
			say §{c == a}
			say §{a == a}
			val p = new a.Plain()
			val named: Named = p
			say §{p == named} §{p != new a.Plain()} §{named == a}
			say §{c == p}
		""",
		"say equals 1", "say true",
		"say equals 1", "say false",
		"say equals 2", "say false",
		"say equals 1", "say true",
		"say true true false",
		"say equals 2", "say false",
		others = arrayOf(item, named, plain),
	)

	@Test
	fun `どちらかが null なら、equals を呼ばずに比べる`() = assertCommands(
		"""
			var a: Item? = null
			var b: Item? = null
			val c = new Item(1)
			say §{a == b} §{a != b} §{a == c} §{c == a} §{c != a}
			§ a = c
			say §{a == b} §{b == a} §{b != a}
			§ b = new Item(1)
			say §{a == b}
			say §{a == c}
			say §{c == b}
			say §{(true ? null : null) == a}
		""",
		"say true false false false true", "say false false true",
		"say equals 1", "say true", "say equals 1", "say true", "say equals 1", "say true", "say false",
		others = arrayOf(item),
	)

	@Test
	fun `等しさの比較の両側を、左から 1 回ずつ計算する`() = assertCommands(
		"""
			fun find(id: int, isMissing: bool) -> Item?:
			    say find §id
			    return isMissing ? null : new Item(id)
			fun make(id: int) -> Item:
			    say make §id
			    return new Item(id)
			§ find(1, true) == find(2, true)
			§ find(3, false) == find(3, false)
			§ make(4) == make(5)
			§ make(6) == find(7, true)
			§ find(8, true) === make(9)
			var i = 0
			while i < 2:
			    § find(i++, i == 1) == find(i, false)
		""",
		"say find 1", "say find 2",
		"say find 3", "say find 3", "say equals 3",
		"say make 4", "say make 5", "say equals 4",
		"say make 6", "say find 7",
		"say find 8", "say make 9",
		"say find 0", "say find 1",
		"say find 1", "say find 2", "say equals 1",
		others = arrayOf(item),
	)

	@Test
	fun `when の case でも、equals でオブジェクトを比べる`() = assertCommands(
		"""
			fun find(id: int) -> Item?:
			    say find §id
			    return id == 0 ? null : new Item(id)
			fun check(id: int) -> string:
			    return when find(id):
			        case new Item(1), new Item(2) -> "small"
			        case find(0) -> "none"
			        case is Item -> "item"
			        else -> "other"
			say §{check(2)}
			say §{check(0)}
			say §{check(3)}
			val p: Object = new a.Plain()
			when p:
			    case new Item(1):
			        say item
			    case p:
			        say same
		""",
		"say find 2", "say equals 2", "say equals 2", "say small",
		"say find 0", "say find 0", "say none",
		"say find 3", "say equals 3", "say equals 3", "say find 0", "say item",
		"say same",
		others = arrayOf(item, named, plain),
	)

	@Test
	fun `コンストラクターでフィールドに値を入れる前は、this を比べたり文字列にしたりできない`() {
		for (expression in listOf("this == other", "print(this)", "\"§{this}\"")) {
			assertErrors(
				"class:\n    val x: int\n    constructor(other: Object):\n        § $expression\n        § x = 1",
				error(4, ErrorKind.USE_BEFORE_ASSIGNED, "this", "x"),
			)
		}
	}

	// 文字列への変換

	@Test
	fun `文字列とコマンド行への埋め込みと print で、toString の結果を使う`() {
		val kit = ScriptTestKit()
		val source = """
			val a = new Item(1)
			val named: Named = new a.Plain()
			val value: Object = a
			say §a §named §{value} §{new Object()}
			val text = "§a/§{named}"
			§ print(text)
			§ print(a)
			§ print(named)
			val none: Item? = a
			if none??:
			    return
			§ print("§none")
			say §{none ?: a}
		""".trimIndent()
		val files = listOf(item, named, plain).map { (name, text) -> name to text.trimIndent() }
		assertEquals(emptyList(), kit.compile(kit.project("lmc/p", "Test" to source, *files.toTypedArray())).values.single())
		kit.vm.confirm()

		assertEquals(1, kit.run())
		assertEquals(listOf("say Item(1) Plain Item(1) Object", "say Item(1)"), kit.commands)
		assertEquals(listOf("Item(1)/Plain", "Item(1)", "Plain", "Item(1)"), kit.printed)
	}

	@Test
	fun `nullable 型の値の文字列への変換を、エラーにする`() = assertErrors(
		"""
			val a: Item? = new Item(1)
			val b: Object? = a
			say §a
			§ print("§{b}")
			§ print(a)
		""",
		error(3, ErrorKind.NULLABLE_VALUE, "Item?"),
		error(4, ErrorKind.NULLABLE_VALUE, "lmc.lang.Object?"),
		error(5, ErrorKind.NULLABLE_VALUE, "Item?"),
		others = arrayOf(item),
	)

	@Test
	fun `toString の中の例外は、書かれているファイルの行で報告する`() {
		val kit = ScriptTestKit()
		val broken = "Broken" to "class:\n    fun override toString() -> string:\n        val zero = 0\n        return \"§{1 / zero}\""
		assertEquals(emptyList(), kit.compile(kit.project("lmc/p", "Test" to "say §{new Broken()}", broken)).values.single())
		kit.vm.confirm()

		val error = kit.runError()
		assertEquals(listOf("ArithmeticException", "lmc/p/Broken.lmc", 4), listOf(error.kind, error.path, error.line))
	}
}

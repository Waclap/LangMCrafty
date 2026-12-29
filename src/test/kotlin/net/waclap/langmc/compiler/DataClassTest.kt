// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import net.waclap.mcvm.interpreter.McvmRuntimeException

/** データクラスのテスト。 */
class DataClassTest : ClassTestKit() {
	private val point = "Point" to "data(val x: int, var y: int = 2)"

	@Test
	fun `定義フィールドを引数とするコンストラクターで、インスタンスを作る`() = assertRuns(
		"User" to """
			val a = new Point(1)
			val b = new Point(3, 4)
			val c = new Point(y = 5, x = 6)
			say §{a.x} §{a.y} §{b.x} §{b.y} §{c.x} §{c.y}
			val log = new Log("abc")
			say §{log.message} §{log.level} §{log.text()} §{log.point??}
			val other = new Log("d", point = b, level = 7l)
			say §{other.text()} §{other.point?.x ?: 0}
			val empty = new Empty()
			say §{empty.one()}
		""",
		point,
		"Log" to """
			const LEVEL = 10l
			data(val message: string, val level: long = LEVEL * 2l, val point: Point? = null):
			    fun text() -> string:
			        return "§message:§level"
		""",
		"Empty" to "data():\n    fun one() -> int:\n        return 1",
		expected = listOf("say 1 2 3 4 6 5", "say abc 20 abc:20 true", "say d:7 3", "say 1"),
	)

	@Test
	fun `すべての型の定義フィールドに、それぞれの値を入れる`() = assertCommands(
		"""
			data(
			    val a: bool, val b: char, val c: byte, val d: short, val e: int,
			    val f: long, val g: float, val h: double, val i: string, val j: Object, val k: Test?
			) public:
			    pass
			val first = new Test(true, 'x', 1b, 2s, 3, 4l, 1.5, 2.5, "s", new Object(), null)
			say §{first.a} §{first.b} §{first.c} §{first.d} §{first.e} §{first.f} §{first.g} §{first.h} §{first.i} §{first.k??}
			val second = new Test(false, 'y', 5b, 6s, 7, 8l, 3, 4, "t", first, first)
			say §{second.a} §{second.b} §{second.c} §{second.d} §{second.e} §{second.f} §{second.g} §{second.h} §{second.i}
			say §{second.j === first} §{second.k === first}
		""",
		"say true x 1 2 3 4 1.5 2.5 s true",
		"say false y 5 6 7 8 3.0 4.0 t",
		"say true true",
	)

	@Test
	fun `var の定義フィールドにだけ、作った後に代入できる`() {
		assertRuns(
			"User" to "val p = new Point(1)\n§ p.y = 5\n§ p.y += 2\n§ p.y++\nsay §{p.x} §{p.y}",
			point,
			expected = listOf("say 1 8"),
		)
		assertErrors(
			"""
				data(val a: int, var b: int):
				    fun change():
				        § a = 1
				        § this.a += 1
				        § b = 1
				§ new Test(1, 2).a = 3
				§ new Test(1, 2).b = 3
			""",
			error(3, ErrorKind.READ_ONLY_VARIABLE, "a"),
			error(4, ErrorKind.READ_ONLY_VARIABLE, "a"),
			error(6, ErrorKind.READ_ONLY_VARIABLE, "a"),
		)
	}

	@Test
	fun `private のデータクラスは、同じパッケージの中だけで使える`() {
		val hidden = "a.Hidden" to "package a\ndata(val x: int) private"
		val hiddenWithBody = "a.Body" to "package a\ndata(val x: int) private:\n    pass"
		val open = "a.Open" to "package a\ndata(val x: int) public"
		assertRuns(
			"a.User" to "package a\nsay §{new Hidden(1).x} §{new Body(2).x} §{new Open(3).x}",
			hidden, hiddenWithBody, open,
			expected = listOf("say 1 2 3"),
		)
		assertFileErrors(
			"User" to "§ new a.Hidden(1)\n§ new a.Body(1)\n§ new a.Open(1)",
			hidden, hiddenWithBody, open,
			expected = listOf(
				fileError("User", 1, ErrorKind.INACCESSIBLE_CLASS, "a.Hidden"),
				fileError("User", 2, ErrorKind.INACCESSIBLE_CLASS, "a.Body"),
			),
		)
	}

	@Test
	fun `直後が括弧ではない data の行は、コマンドとして実行する`() = assertCommands(
		"data get entity @s Health\ndata(val x: int)\nif true:\n    data merge storage a {}\ndata (x)",
		"data get entity @s Health", "data merge storage a {}", "data (x)",
	)

	@Test
	fun `定義の行の間違いを報告する`() {
		val headers = mapOf(
			"data(val x)" to error(1, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"data(val x = 1)" to error(1, ErrorKind.UNEXPECTED_TOKEN, "="),
			"data(x: int)" to error(1, ErrorKind.UNEXPECTED_TOKEN, "x"),
			"data(const x: int)" to error(1, ErrorKind.UNEXPECTED_TOKEN, "const"),
			"data(val if: int)" to error(1, ErrorKind.INVALID_NAME, "if"),
			"data(val x: int,)" to error(1, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"data(val x: int[])" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			"data(val x: int?)" to error(1, ErrorKind.NULLABLE_PRIMITIVE, "int"),
			"data(val x: Missing)" to error(1, ErrorKind.UNKNOWN_CLASS, "Missing"),
			"data(val x: int get -> 1)" to error(1, ErrorKind.INVALID_ACCESSOR, "get"),
			"data(\n    var x: int = 1\n        set private\n)" to error(3, ErrorKind.INVALID_ACCESSOR, "set"),
			"data(val private x: int)" to error(1, ErrorKind.MISPLACED_MODIFIER, "private", "val"),
			"data(var static x: int)" to error(1, ErrorKind.MISPLACED_MODIFIER, "static", "var"),
			"data(\n    val x: int,\n    val x: string\n)" to error(3, ErrorKind.DUPLICATE_MEMBER, "x"),
			"data(val x: int = 1, val y: int)" to error(1, ErrorKind.MISSING_DEFAULT_VALUE, "y"),
			"data(val x: int, val y: int = x)" to error(1, ErrorKind.PARAMETER_IN_DEFAULT_VALUE, "x"),
			"data(val x: int = \"a\")" to error(1, ErrorKind.TYPE_MISMATCH, "int", "string"),
			"data(val x: Exception)" to error(1, ErrorKind.EXCEPTION_COMPONENT, "x", "lmc.lang.Exception"),
			"data(val x: Failure?)" to error(1, ErrorKind.EXCEPTION_COMPONENT, "x", "Failure?"),
			"data(val x: int) private public" to error(1, ErrorKind.CONFLICTING_MODIFIERS, "private", "public"),
			"data(val x: int) static" to error(1, ErrorKind.MISPLACED_MODIFIER, "static", "data"),
			"data(val x: int):" to error(1, ErrorKind.EMPTY_BLOCK),
			"data(val x: int)\n    pass" to error(1, ErrorKind.MISSING_BLOCK_COLON),
			"data(val x: int): pass" to error(1, ErrorKind.BLOCK_ON_SAME_LINE),
			"data(val x: int) private x" to error(1, ErrorKind.UNEXPECTED_TOKEN, "x"),
			"data<T>(val x: T)" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "<"),
		)
		val failure = "Failure" to "class:\n    L extends Exception"
		for ((source, expected) in headers) assertErrors(source, expected, others = arrayOf(failure))
	}

	@Test
	fun `定義の行に間違いがあっても、ほかの行を続けて調べる`() {
		assertErrors(
			"""
				data(val x: int, val y):
				    fun f() -> int:
				        § z = 1
				        return x + y
				val a = new Test(1, 2, 3)
				say §{a.x} §{a.z} §b
			""",
			error(1, ErrorKind.UNEXPECTED_TOKEN, ")"),
			error(3, ErrorKind.UNKNOWN_VARIABLE, "z"),
			error(6, ErrorKind.UNKNOWN_VARIABLE, "b"),
		)
		// 閉じられていない括弧の後の行は、別の文として読み直す。
		assertErrors(
			"data(val x: int\nval y = 1\nsay §{y} §z",
			error(1, ErrorKind.UNCLOSED_BRACKET, "("),
			error(3, ErrorKind.UNKNOWN_VARIABLE, "z"),
		)
		assertErrors(
			"data(\n    val x: int = max(1,\n    val y: int\n)\nsay §z",
			error(1, ErrorKind.UNCLOSED_BRACKET, "("),
			error(5, ErrorKind.UNKNOWN_VARIABLE, "z"),
		)
		assertErrors(
			"data(val x: int)\ndata(val y: int)\nclass:\n    pass\nif true:\n    data(val z: int)",
			error(2, ErrorKind.MULTIPLE_CLASSES),
			error(3, ErrorKind.MULTIPLE_CLASSES),
			error(6, ErrorKind.UNEXPECTED_TOKEN, "data"),
		)
	}

	@Test
	fun `引数の間違いを、関数の呼び出しと同じように報告する`() = assertFileErrors(
		"User" to "§ new Point()\n§ new Point(1, 2, 3)\n§ new Point(1, z = 2)\n§ new Point(\"a\")\n§ new Point(1).z",
		point,
		expected = listOf(
			fileError("User", 1, ErrorKind.MISSING_ARGUMENT, "Point", "x"),
			fileError("User", 2, ErrorKind.TOO_MANY_ARGUMENTS, "Point", "2", "3"),
			fileError("User", 3, ErrorKind.UNKNOWN_ARGUMENT, "Point", "z"),
			fileError("User", 4, ErrorKind.TYPE_MISMATCH, "int", "string"),
			fileError("User", 5, ErrorKind.UNKNOWN_MEMBER, "Point", "z"),
		),
	)

	@Test
	fun `本体に、メソッド、static、クラス定数、値を保存しない変数、インターフェースの実装を書く`() = assertRuns(
		"User" to """
			val log = new Log("abc", 2)
			say §{log.size(3)} §{log.label} §{log.isLong} §{Log.count} §{Log.PREFIX}
			val sized: Sized = log
			val named: Named = log
			say §{sized.size(1)} §{named.label}
			§ Log.count += 1
			say §{Log.create().message} §{Log.count}
			§ log.rename("z")
			say §{log.message} §{log.label}
		""",
		"Sized" to "interface:\n    fun size(scale: int) -> int",
		"Named" to "interface:\n    val label: string",
		"Log" to """
			data(var message: string, val level: int = 0):
			    L Sized
			    L Named
			    const PREFIX = "log"
			    var static count: int = 5
			    val override label: string
			        get -> PREFIX + "-" + message
			    val isLong: bool
			        get:
			            return size(1) > 10
			    fun override size(scale: int) -> int:
			        return level * scale
			    fun rename(name: string):
			        § message = name
			        § this.message += "!"
			    fun static create() -> Log:
			        § count += 1
			        return new Log("created")
		""",
		expected = listOf("say 6 log-abc false 5 log", "say 2 log-abc", "say created 7", "say z! log-z!"),
	)

	@Test
	fun `値を保存するフィールドとコンストラクターを、本体に書けない`() {
		assertErrors(
			"""
				data(val x: int):
				    val a: int
				    val b = 1
				    var private c: string = "c"
				    val d: int
				        get -> field
				    var e: int
				        get -> 1
				        set (value):
				            pass
				    var f: int
				        get -> 1
				        set private
				    val static g: int = 1
				    val h: int
				        get -> x
				§ new Test(1)
			""",
			error(2, ErrorKind.INVALID_DATA_MEMBER, "a"),
			error(3, ErrorKind.INVALID_DATA_MEMBER, "b"),
			error(4, ErrorKind.INVALID_DATA_MEMBER, "c"),
			error(5, ErrorKind.INVALID_DATA_MEMBER, "d"),
			error(7, ErrorKind.INVALID_DATA_MEMBER, "e"),
			error(11, ErrorKind.INVALID_DATA_MEMBER, "f"),
		)
		assertErrors(
			"data(val x: int):\n    constructor(x: int):\n        § y = 1\n    get -> 1\n    fun f():\n        § z = 1",
			error(2, ErrorKind.INVALID_DATA_MEMBER, "constructor"),
			error(4, ErrorKind.INVALID_CLASS_LINE),
			error(6, ErrorKind.UNKNOWN_VARIABLE, "z"),
		)
		assertErrors(
			"data(val x: int):\n    val x: int\n        get -> 1\n    const x = 1",
			error(2, ErrorKind.DUPLICATE_MEMBER, "x"),
			error(4, ErrorKind.DUPLICATE_MEMBER, "x"),
		)
	}

	@Test
	fun `データクラスは、クラスを継承できず、親にもできない`() {
		assertFileErrors(
			"Child" to "data(val x: int):\n    L Named extends Base\n    L extends Point\n    fun f() -> bool:\n        return equals(this)",
			"Base" to "class open:\n    pass",
			"Named" to "interface:\n    pass",
			point,
			"A" to "class:\n    L extends Point",
			"B" to "class:\n    L Point",
			"C" to "data(val x: int):\n    L Point",
			expected = listOf(
				fileError("Child", 2, ErrorKind.EXTENDS_NOT_ALLOWED, "data"),
				fileError("Child", 3, ErrorKind.EXTENDS_NOT_ALLOWED, "data"),
				fileError("A", 2, ErrorKind.INVALID_PARENT, "Point", "class"),
				fileError("B", 2, ErrorKind.INVALID_PARENT, "Point", "interface"),
				fileError("C", 2, ErrorKind.INVALID_PARENT, "Point", "interface"),
			),
		)
	}

	@Test
	fun `データクラスとその関数には、open と abstract を付けられない`() {
		for (modifier in listOf("open", "abstract")) {
			assertErrors("data(val x: int) $modifier", error(1, ErrorKind.MISPLACED_MODIFIER, modifier, "data"))
		}
		assertErrors(
			"""
				data(val x: int) private open:
				    fun open f():
				        pass
				    fun abstract g()
				    fun open override toString() -> string:
				        return ""
			""",
			error(1, ErrorKind.MISPLACED_MODIFIER, "open", "data"),
			error(2, ErrorKind.MISPLACED_MODIFIER, "open", "fun"),
			error(4, ErrorKind.ABSTRACT_IN_CONCRETE_CLASS, "g"),
			error(5, ErrorKind.MISPLACED_MODIFIER, "open", "fun"),
		)
	}

	@Test
	fun `定義フィールドで、インターフェースのプロパティを実装する`() = assertRuns(
		"User" to """
			fun show(value: Named) -> string:
			    return "§{value.name}§{value.next??}"
			val a = new Item("a", 1)
			val b = new Item("b", 2, a)
			§ b.name = "c"
			say §{show(a)} §{show(b)} §{b.name} §{b.text()}
			val named: Named = b
			say §{named.next?.count ?: 0} §{named.name}
		""",
		"Named" to "interface:\n    val name: string\n    val next: Item?",
		"Item" to """
			data(var name: string, val count: int, val next: Item? = null):
			    L Named
			    fun text() -> string:
			        § name += "x"
			        § instance.name += "y"
			        return name + this.name + instance.name
		""",
		expected = listOf("say atrue cfalse c cxycxycxy", "say 1 cxy"),
	)

	@Test
	fun `プロパティと型の違う定義フィールドを、宣言の行で報告する`() = assertFileErrors(
		"Item" to "data(\n    val name: int,\n    val next: Item,\n    val override size: int\n):\n    L Named",
		"Named" to "interface:\n    val name: string\n    val next: Item?\n    val size: int\n    val missing: int",
		expected = listOf(
			fileError("Item", 1, ErrorKind.NOT_IMPLEMENTED, "missing", "Named"),
			fileError("Item", 2, ErrorKind.OVERRIDE_MISMATCH, "name", "Named", "name: string"),
			fileError("Item", 3, ErrorKind.OVERRIDE_MISMATCH, "next", "Named", "next: Item?"),
			fileError("Item", 4, ErrorKind.MISPLACED_MODIFIER, "override", "val"),
		),
	)

	@Test
	fun `instance で、定義フィールドを読み書きする`() = assertCommands(
		"""
			data(val x: int, var y: int, var next: Test? = null):
			    val sum: int
			        get -> instance.x + instance.y
			    fun update(x: int) -> int:
			        § instance.y = x + instance.x
			        § instance.y += 1
			        § instance.y++
			        § instance.next = this
			        val z = (instance.y = instance.y * 2)
			        say §{instance.x} §{instance.y} §x §{(int) instance.y}
			        return z
			val t = new Test(1, 2)
			say §{t.sum} §{t.update(10)} §{t.y} §{t.next === t}
		""",
		"say 1 26 10 26", "say 3 26 26 true",
	)

	@Test
	fun `instance の間違いを報告する`() {
		assertErrors(
			"""
				data(val x: int, val y: int = instance.x):
				    const A = 1
				    val z: int
				        get -> 1
				    fun f():
				        § instance.x = 1
				        § instance.z
				        § instance.A
				        § instance.missing = 1
				    fun static g() -> int:
				        return instance.x
				    var static s: int = instance.x
				fun h():
				    § instance.x
				say §{instance.x}
			""",
			error(1, ErrorKind.INSTANCE_IN_STATIC, "instance"),
			error(6, ErrorKind.READ_ONLY_VARIABLE, "x"),
			error(7, ErrorKind.UNKNOWN_MEMBER, "Test", "z"),
			error(8, ErrorKind.UNKNOWN_MEMBER, "Test", "A"),
			error(9, ErrorKind.UNKNOWN_MEMBER, "Test", "missing"),
			error(11, ErrorKind.INSTANCE_IN_STATIC, "instance"),
			error(12, ErrorKind.INSTANCE_IN_STATIC, "instance"),
			error(14, ErrorKind.INVALID_INSTANCE),
			error(15, ErrorKind.INVALID_INSTANCE),
		)
		assertErrors(
			"class:\n    val x: int = 1\n    fun f() -> int:\n        return instance.x\n§ instance.x = 1",
			error(4, ErrorKind.INVALID_INSTANCE),
			error(5, ErrorKind.INVALID_INSTANCE),
		)
		val lines = mapOf(
			"§ instance" to error(3, ErrorKind.UNEXPECTED_END),
			"§ instance." to error(3, ErrorKind.UNEXPECTED_END),
			"§ f(instance)" to error(3, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"§ instance?.x" to error(3, ErrorKind.UNEXPECTED_TOKEN, "?."),
			"§ instance.f()" to error(3, ErrorKind.UNEXPECTED_TOKEN, "("),
			"§ instance = 1" to error(3, ErrorKind.INVALID_NAME, "instance"),
		)
		for ((line, expected) in lines) assertErrors("data(val x: int):\n    fun f():\n        $line", expected)
	}

	@Test
	fun `init で、すべての定義フィールドに値を入れた後に、値を補正する`() = assertRuns(
		"User" to """
			val a = new Level(-5, "a")
			say §{a.level} §{a.name} §{a.scale} §{a.log}
			val b = new Level(7, "b", 2.5)
			say §{b.level} §{b.name} §{b.scale} §{b.log}
			say §{Level.count}
		""",
		"Level" to """
			data(val level: int, val name: string, var scale: double = 1, val log: string = ""):
			    var static count: int = 0
			    init:
			        § add("§level§name§scale")
			        § this.level = max(1, level)
			        § level += 1
			        § this.level++
			        § instance.level *= 2
			        var i = 0
			        while i < 2:
			            § name = name + "!"
			            § i++
			        § scale = scale / 2
			        § count += 1
			        if level > 10:
			            return
			        § this.add("end")
			    fun private add(text: string):
			        § count += 10
			        say §text §log
		""",
		expected = listOf(
			"say -5a1.0 ", "say end ", "say 6 a!! 0.5 ",
			"say 7b2.5 ", "say 18 b!! 1.25 ",
			"say 32",
		),
	)

	@Test
	fun `init の中の例外は、呼び出し元で捕まえる`() {
		val level = "Level" to """
			data(val level: int, val name: string):
			    init:
			        if name == "":
			            throw new Exception("no name")
			        say created §name
		"""
		assertRuns(
			"User" to """
				var level: Level? = null
				try:
				    § level = new Level(1, "")
				catch (e: Exception):
				    say §{e.message} §{level??}
				§ level = new Level(1, "a")
				say §{level??}
			""",
			level,
			expected = listOf("say no name true", "say created a", "say false"),
		)
		val kit = load("User" to "§ new Level(1, \"\")", level)
		val exception = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic("User", "main()I") }
		assertEquals(ScriptError("Exception", "no name", "lmc/p/Level.lmc", 4), kit.compiler.describe(exception))
	}

	@Test
	fun `init の外では、val の定義フィールドに代入できない`() = assertErrors(
		"""
			data(val x: int, val other: Test? = null):
			    const A = 1
			    val y: int
			        get -> 1
			    init:
			        § x = 1
			        § A = 2
			        § y = 2
			        § new Test(1).x = 2
			        val z: int = "a"
			        return 1
			    fun f():
			        § x = 1
		""",
		error(7, ErrorKind.CONSTANT_ASSIGNMENT, "A"),
		error(8, ErrorKind.READ_ONLY_VARIABLE, "y"),
		error(9, ErrorKind.READ_ONLY_VARIABLE, "x"),
		error(10, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(11, ErrorKind.WRONG_RETURN_COUNT, "init", "0", "1"),
		error(13, ErrorKind.READ_ONLY_VARIABLE, "x"),
	)

	@Test
	fun `init の数と場所と書き方の間違いを報告する`() {
		assertErrors(
			"""
				data(val x: int):
				    init:
				        § y = 1
				    init:
				        § z = 1
				    init:
				        pass
			""",
			error(3, ErrorKind.UNKNOWN_VARIABLE, "y"),
			error(4, ErrorKind.MULTIPLE_INITS),
			error(6, ErrorKind.MULTIPLE_INITS),
		)
		for (kind in listOf("class", "interface")) {
			assertErrors("$kind:\n    init:\n        § y = 1\n    say a", error(2, ErrorKind.MISPLACED_INIT), error(4, ErrorKind.INVALID_CLASS_LINE))
		}
		val lines = mapOf(
			"init" to error(2, ErrorKind.MISSING_BLOCK_COLON),
			"init:" to error(2, ErrorKind.EMPTY_BLOCK),
			"init: pass" to error(2, ErrorKind.BLOCK_ON_SAME_LINE),
			"init():\n        pass" to error(2, ErrorKind.UNEXPECTED_TOKEN, "("),
			"init private:\n        pass" to error(2, ErrorKind.UNEXPECTED_TOKEN, "private"),
		)
		for ((line, expected) in lines) assertErrors("data(val x: int):\n    $line", expected)
	}

	@Test
	fun `init を、変数と関数の名前に使う`() = assertCommands(
		"""
			data(val init: int):
			    init:
			        § init = init() + this.init
			    fun init() -> int:
			        return 10
			val init = new Test(1)
			say §{init.init} §{init.init()}
		""",
		"say 11 10",
	)

	/** すべてのプリミティブ型、データクラス、nullable 型の定義フィールドを、省略できるようにしたデータクラス。 */
	private val all = "All" to """
		data(
		    val a: bool = true, val b: char = 'x', val c: byte = 1b, val d: short = 2s, val e: int = 3,
		    val f: long = 4l, val g: float = 1.5, val h: double = 2.5, val i: string = "s",
		    val j: Point = new Point(1), val k: Point? = null
		)
	"""

	/** [all] の定義フィールドを 1 つずつ変える引数。 */
	private val changes = listOf(
		"a = false", "b = 'y'", "c = 2b", "d = 3s", "e = 4", "f = 4294967300l", "g = 1.25", "h = 2.25", "i = \"t\"",
		"j = new Point(1, 3)", "k = new Point(1)",
	)

	@Test
	fun `すべての定義フィールドが等しいときだけ、等しい`() {
		assertRuns(
			"User" to changes.joinToString("\n", prefix = "say §{new All() == new All()} §{new All() != new All()}\n") {
				"say §{new All($it) == new All($it)} §{new All() == new All($it)} §{new All($it).equals(new All())}"
			},
			all, point,
			expected = listOf("say true false") + changes.map { "say true false false" },
		)
		assertRuns(
			"User" to """
				val a = new Decimals(0.0, 0.0)
				val b = new Decimals(-0.0, -0.0)
				val zero = 0.0d
				val nan = new Decimals(1, zero / zero)
				say §{a == b} §{nan == nan} §{new Empty() == new Empty()}
				val same: Object = new Point(1)
				say §{new Point(1).equals(same)} §{same == new Point(1)} §{new Point(1) === same}
				say §{new Point(1).equals(new Other(1))} §{new Point(1).equals(new Object())}
				var missing: Point? = null
				say §{missing == new Point(1)} §{new Point(1) == missing}
				val changed = new Point(1)
				§ changed.y = 5
				say §{changed == new Point(1)} §{changed == new Point(1, 5)}
			""",
			point,
			"Decimals" to "data(val a: float, val b: double)",
			"Other" to "data(val x: int, var y: int = 2)",
			"Empty" to "data()",
			expected = listOf("say true false true", "say true true false", "say false false", "say false false", "say false true"),
		)
	}

	@Test
	fun `クラス名と定義フィールドの名前と値を、書かれた順に文字列にする`() = assertRuns(
		"User" to """
			val log = new a.Log("abc", new Object())
			say §{new All()}
			say §{new All(k = new Point(3, 4)).toString()}
			say §{new Empty()} §{new Small(0.0000001)}
			val value: Object = new Point(1)
			say §value §{value.toString()} §{log}
			§ print(new Point(5))
		""",
		all, point,
		"Empty" to "data()",
		"Small" to "data(val x: double)",
		"a.Log" to "package a\ndata(val message: string, val type: Object?)",
		expected = listOf(
			"say All(a=true, b=x, c=1, d=2, e=3, f=4, g=1.5, h=2.5, i=s, j=Point(x=1, y=2), k=null)",
			"say All(a=true, b=x, c=1, d=2, e=3, f=4, g=1.5, h=2.5, i=s, j=Point(x=1, y=2), k=Point(x=3, y=4))",
			"say Empty() Small(x=0.0000001)",
			"say Point(x=1, y=2) Point(x=1, y=2) Log(message=abc, type=Object)",
		),
	)

	@Test
	fun `上書きした equals と toString を、自動で作るものの代わりに使う`() = assertRuns(
		"User" to """
			say §{new Id(1, "a") == new Id(1, "b")} §{new Id(1, "a") == new Id(2, "a")} §{new Id(1, "a")}
			say §{new Pair(new Id(1, "a"), null) == new Pair(new Id(1, "b"), null)} §{new Pair(new Id(1, "a"), new Id(2, "b"))}
			say §{new Id(1, "a").parent()}
		""",
		"Id" to """
			data(val id: int, val name: string):
			    fun override operator equals(other: Object) -> bool:
			        return other is Id && ((Id) other).id == id
			    fun override toString() -> string:
			        return "#§id"
			    fun parent() -> string:
			        return "§{super.toString()} §{super.equals(this)} §{super.equals(new Id(id, name))}"
		""",
		"Pair" to "data(val first: Id, val second: Id?)",
		expected = listOf("say true false #1", "say true Pair(first=#1, second=#2)", "say Id true false"),
	)

	@Test
	fun `自動で作る関数を、名前だけとインターフェースから呼び出す`() = assertRuns(
		"User" to """
			val item = new Item(1)
			val named: Named = item
			say §{item.text()} §{item.isSame(new Item(1))} §{item.isSame(new Item(2))}
			say §{named.toString()} §{named.equals(new Item(1))} §{named == new Item(2)}
		""",
		"Named" to "interface:\n    fun toString() -> string\n    fun equals(other: Object) -> bool",
		"Item" to """
			data(val x: int):
			    L Named
			    fun text() -> string:
			        return toString() + this.toString()
			    fun isSame(other: Object) -> bool:
			        return equals(other)
		""",
		expected = listOf("say Item(x=1)Item(x=1) true false", "say Item(x=1) true false"),
	)

	@Test
	fun `自動で作る関数と合わないインターフェースと、同じ名前の関数を報告する`() {
		assertFileErrors(
			"Item" to "data(val x: int):\n    L Text",
			"Text" to "interface:\n    fun toString(indent: int) -> string",
			"Same" to "data(val x: int):\n    L Equal",
			"Equal" to "interface:\n    fun static equals(other: Object) -> bool",
			expected = listOf(
				fileError("Item", 1, ErrorKind.OVERRIDE_MISMATCH, "toString", "Text", "toString(indent: int) -> string"),
				fileError("Same", 1, ErrorKind.NOT_IMPLEMENTED, "equals", "Equal"),
			),
		)
		assertErrors(
			"""
				data(val x: int):
				    fun toString() -> string:
				        return ""
				    fun override equals(other: Object) -> bool:
				        return true
				fun hash() -> int:
				    return 1
				§ new Test(1).toString()
				§ toString()
			""",
			error(2, ErrorKind.MISSING_OVERRIDE, "toString", "lmc.lang.Object"),
			error(4, ErrorKind.MISSING_MODIFIER, "operator", "equals"),
			error(6, ErrorKind.DUPLICATE_FUNCTION, "hash"),
			error(9, ErrorKind.INSTANCE_IN_STATIC, "toString"),
		)
		assertErrors(
			"data(val x: int):\n    fun static f() -> bool:\n        return equals(new Test(1))\n§ equals(new Test(1))",
			error(3, ErrorKind.INSTANCE_IN_STATIC, "equals"),
			error(4, ErrorKind.INSTANCE_IN_STATIC, "equals"),
		)
	}

	@Test
	fun `等しい 2 つの値から、同じハッシュ値を計算する`() {
		assertRuns(
			"User" to changes.joinToString("\n", prefix = "say §{new All().hash() == new All().hash()}\n") {
				"say §{new All($it).hash() == new All($it).hash()} §{new All().hash() == new All($it).hash()}"
			},
			all,
			"Point" to "data(val x: int, val y: int = 2)",
			expected = listOf("say true") + changes.map { "say true false" },
		)
		assertRuns(
			"User" to """
				val a = new Decimals(0.0, 0.0)
				val b = new Decimals(-0.0, 0.0)
				val c = new Decimals(0.0, -0.0)
				say §{a == b} §{a.hash() == b.hash()} §{a == c} §{a.hash() == c.hash()}
				val value: Object = new Decimals(1.5, 2.5)
				say §{value.hash() == new Decimals(1.5, 2.5).hash()}
			""",
			"Decimals" to "data(val a: float, val b: double)",
			expected = listOf("say true true true true", "say true"),
		)
	}

	@Test
	fun `val の定義フィールドだけから、ハッシュ値を計算する`() = assertRuns(
		"User" to """
			val a = new Mixed(1, 2)
			val before = a.hash()
			§ a.y = 3
			§ a.next = a
			say §{a.hash() == before} §{a == new Mixed(1, 2)} §{a.hash() == new Mixed(2, 2).hash()}
			say §{new Pair(3, null).hash()} §{new Pair(3, new Pair(0, null)).hash()} §{new Empty().hash()} §{new Changing(1).hash()}
		""",
		"Mixed" to "data(val x: int, var y: int, var next: Mixed? = null)",
		"Pair" to "data(val x: int, val next: Pair?)",
		"Empty" to "data()",
		"Changing" to "data(var x: int)",
		expected = listOf("say true false false", "say 93 93 0 0"),
	)

	@Test
	fun `上書きした hash を、自動で作るものの代わりに使う`() {
		assertRuns(
			"User" to """
				val named: Named = new Item(5)
				say §{new Id(7).hash()} §{new Pair(1, new Id(7)).hash()} §{named.hash()} §{new Item(5).twice()}
			""",
			"Id" to "data(val id: int):\n    fun override hash() -> int:\n        return id * 100",
			"Pair" to "data(val x: int, val id: Id)",
			"Named" to "interface:\n    fun hash() -> int",
			"Item" to "data(val x: int):\n    L Named\n    fun twice() -> int:\n        return hash() * 2",
			expected = listOf("say 700 731 5 10"),
		)
		assertFileErrors(
			"Item" to "data(val x: int):\n    L Named",
			"Named" to "interface:\n    fun hash() -> long",
			expected = listOf(fileError("Item", 1, ErrorKind.OVERRIDE_MISMATCH, "hash", "Named", "hash() -> long")),
		)
	}

	@Test
	fun `copy で、渡した定義フィールドだけを変えたインスタンスを作る`() {
		assertRuns(
			"User" to changes.joinToString("\n", prefix = "say §{new All().copy() == new All()}\n") {
				"say §{new All().copy($it) == new All($it)} §{new All($it).copy() == new All($it)}"
			},
			all, point,
			expected = listOf("say true") + changes.map { "say true true" },
		)
		assertRuns(
			"User" to """
				val a = new Item("a", new Point(1), 5)
				val b = a.copy("b")
				say §{b} §{a.copy("c", new Point(2))} §{a.copy(count = 6, "d")} §{a.copy(count = 7, name = "e")}
				§ b.count = 8
				say §a §{b.point === a.point} §{a.copy() === a} §{a.copy() == a}
				§ b.point.y = 9
				say §a
			""",
			point,
			"Item" to "data(val name: string, val point: Point, var count: int)",
			expected = listOf(
				"say Item(name=b, point=Point(x=1, y=2), count=5) Item(name=c, point=Point(x=2, y=2), count=5) " +
					"Item(name=d, point=Point(x=1, y=2), count=6) Item(name=e, point=Point(x=1, y=2), count=7)",
				"say Item(name=a, point=Point(x=1, y=2), count=5) true false true",
				"say Item(name=a, point=Point(x=1, y=9), count=5)",
			),
		)
	}

	@Test
	fun `copy で省略した値は、書かれた引数を計算した後に、元のインスタンスから読む`() = assertRuns(
		"User" to """
			fun create() -> Item:
			    say create
			    return new Item(1, 2, 3)
			fun change(item: Item, value: int) -> int:
			    say change §value
			    § item.a += 10
			    § item.c += 10
			    return value
			say §{create().copy(b = 5)}
			val a = new Item(1, 2, 3)
			say §{a.copy(b = change(a, 6))} §a
			say §{a.copy(c = change(a, 7), b = change(a, 8))}
			var item = new Item(1, 2, 3)
			say §{item.copy(b = (item = new Item(4, 5, 6)).b)} §item
		""",
		"Item" to "data(var a: int, var b: int, var c: int)",
		expected = listOf(
			"say create", "say Item(a=1, b=5, c=3)",
			"say change 6", "say Item(a=11, b=6, c=13) Item(a=11, b=2, c=13)",
			"say change 7", "say change 8", "say Item(a=31, b=8, c=7)",
			"say Item(a=1, b=5, c=3) Item(a=4, b=5, c=6)",
		),
	)

	@Test
	fun `copy でも、init を 1 回だけ実行する`() = assertRuns(
		"User" to """
			val a = new Level(-3)
			val b = a.copy(level = 5)
			say §a §b §{Level.count}
			try:
			    § b.copy(level = 100)
			catch (e: Exception):
			    say §{e.message} §{Level.count}
		""",
		"Level" to """
			data(val level: int, val name: string = "x"):
			    var static count: int = 0
			    init:
			        § count += 1
			        § level = max(level, 0)
			        § name += "!"
			        if level == 100:
			            throw new Exception("too high")
		""",
		expected = listOf("say Level(level=0, name=x!) Level(level=5, name=x!!) 2", "say too high 3"),
	)

	@Test
	fun `copy を、安全呼び出しと、名前だけと、インターフェースから呼び出す`() = assertRuns(
		"User" to """
			fun find(isFound: bool) -> Item?:
			    say find
			    return isFound ? new Item("a", 1) : null
			say §{find(true)?.copy(name = "b")?.name ?: "none"} §{find(false)?.copy(name = "b")?.name ?: "none"}
			val item = new Item("c", 2)
			val named: Named = item
			val copied = named.copy()
			say §copied §{named.copy(count = 4)} §{copied is Item}
			say §{item.renamed("e")} §item
		""",
		"Named" to "interface:\n    fun copy(name: string = \"d\", count: int = 3) -> Named",
		"Item" to """
			data(val name: string, val count: int):
			    L Named
			    fun renamed(name: string) -> Item:
			        return copy(name).copy(count = this.copy(count = 9).count)
		""",
		expected = listOf(
			"say find", "say find", "say b none",
			"say Item(name=d, count=3) Item(name=d, count=4) true",
			"say Item(name=e, count=9) Item(name=c, count=2)",
		),
	)

	@Test
	fun `copy の引数の間違いを報告する`() {
		assertFileErrors(
			"User" to """
				val p = new Point(1)
				§ p.copy(1, 2, 3)
				§ p.copy(z = 1)
				§ p.copy("a")
				§ p.copy(x = 1, x = 2)
				§ p.copy(missing)
				§ Point.copy()
				val n: Point? = null
				§ n.copy()
			""",
			point,
			expected = listOf(
				fileError("User", 2, ErrorKind.TOO_MANY_ARGUMENTS, "copy", "2", "3"),
				fileError("User", 3, ErrorKind.UNKNOWN_ARGUMENT, "copy", "z"),
				fileError("User", 4, ErrorKind.TYPE_MISMATCH, "int", "string"),
				fileError("User", 5, ErrorKind.DUPLICATE_ARGUMENT, "copy", "x"),
				fileError("User", 6, ErrorKind.UNKNOWN_VARIABLE, "missing"),
				fileError("User", 7, ErrorKind.UNKNOWN_MEMBER, "Point", "copy"),
				fileError("User", 9, ErrorKind.NULLABLE_VALUE, "Point?"),
			),
		)
		assertFileErrors(
			"Item" to "data(val x: int):\n    L Named",
			"Named" to "interface:\n    fun copy(x: long) -> Named",
			expected = listOf(fileError("Item", 1, ErrorKind.OVERRIDE_MISMATCH, "copy", "Named", "copy(x: long) -> Named")),
		)
	}

	@Test
	fun `copy という名前の関数を、データクラスのファイルに書けない`() {
		val functions = listOf("fun copy()", "fun private copy(x: int)", "fun static copy()", "fun override copy(x: int)")
		for (function in functions) {
			assertErrors("data(val x: int):\n    $function:\n        pass\n§ new Test(1).copy()", error(2, ErrorKind.DUPLICATE_FUNCTION, "copy"))
		}
		assertErrors("data(val x: int)\nfun copy():\n    pass\n§ new Test(1).copy(1, 2)", error(2, ErrorKind.DUPLICATE_FUNCTION, "copy"))
		assertCommands("class:\n    fun copy() -> int:\n        return 1\nsay §{new Test().copy()}", "say 1")
		assertErrors(
			"data(val x: int, val y):\n    fun f():\n        § copy(1, 2, 3)\n        § z = 1",
			error(1, ErrorKind.UNEXPECTED_TOKEN, ")"),
			error(4, ErrorKind.UNKNOWN_VARIABLE, "z"),
		)
	}

	@Test
	fun `分解した値を、定義フィールドの順に変数へ入れる`() = assertRuns(
		"User" to """
			fun find(x: int) -> Point:
			    say find
			    return new Point(x, x * 2)
			fun sum(point: Point) -> int:
			    val (a, b) = point
			    var (c, _) = find(10)
			    § c += 1
			    return a + b + c
			val (y, x) = find(1)
			say §x §y
			var (a, _) = find(3)
			§ a += 1
			val (_, _) = find(4)
			say §a §{sum(new Point(5, 6))}
			val point = new Point(7, 8)
			var (first, second) = point
			§ first = 0
			§ point.y = 9
			say §first §second §point
			val (
			    _,
			    last
			) = point
			val(p, q) = point.copy(x = 6)
			say §last §p §q
			val (name) = new Name("n")
			say §name
			var i = 0
			while i < 2:
			    val (n, m) = new Point(i, i + 1)
			    say §n §m
			    § i++
			val (r, s) = when i:
			    case 2 -> new Point(3, 4)
			    else -> point
			say §r §s
		""",
		point,
		"Name" to "data(val name: string)",
		expected = listOf(
			"say find", "say 2 1", "say find", "say find", "say find", "say 4 22", "say 0 8 Point(x=7, y=9)", "say 9 6 9", "say n",
			"say 0 1", "say 1 2", "say 3 4",
		),
	)

	@Test
	fun `すべての型の定義フィールドを、それぞれの型の変数に分解する`() = assertRuns(
		"User" to """
			val point = new Point(1)
			val (a, b, c, d, e, f, g, h, i, j, k) = new All(true, 'x', 1b, 2s, 3, 4l, 1.5, 2.5, "s", point, null)
			val a2: bool = a
			val b2: char = b
			val c2: byte = c
			val d2: short = d
			val e2: int = e
			val f2: long = f
			val g2: float = g
			val h2: double = h
			val i2: string = i
			val j2: Point = j
			val k2: Point? = k
			say §a2 §b2 §c2 §d2 §e2 §f2 §g2 §h2 §i2 §{j2 === point} §{k2??}
		""",
		point,
		"All" to """
			data(
			    val a: bool, val b: char, val c: byte, val d: short, val e: int,
			    val f: long, val g: float, val h: double, val i: string, val j: Point, val k: Point?
			)
		""",
		expected = listOf("say true x 1 2 3 4 1.5 2.5 s true true"),
	)

	@Test
	fun `null を確認した値と、自分のインスタンスと、get のあるプロパティの値を分解する`() = assertRuns(
		"User" to """
			fun show(point: Point?):
			    if point != null:
			        val (x, y) = point
			        say §x §y
			    else:
			        say none
			§ show(new Point(1, 2))
			§ show(null)
			val (a, b) = new Pair("a", "b").swap()
			say §a §b
		""",
		point,
		"Named" to "interface:\n    val left: string",
		"Pair" to """
			data(val left: string, val right: string):
			    L Named
			    fun swap() -> Pair:
			        val (a, b) = this
			        return new Pair(b, a)
		""",
		expected = listOf("say 1 2", "say none", "say b a"),
	)

	@Test
	fun `分解する値の計算で起きた例外に、起きた行を付ける`() {
		val kit = load("Test" to "val (x, y) = new Point(\n    1 / 0)", point)
		assertEquals(2, kit.runError().line)
	}

	@Test
	fun `分解の間違いを報告し、後の行にエラーを増やさない`() {
		val declarations = mapOf(
			"val (a) = new Point(1)" to error(1, ErrorKind.WRONG_VARIABLE_COUNT, "2", "1"),
			"val (a, _, b) = new Point(1)" to error(1, ErrorKind.WRONG_VARIABLE_COUNT, "2", "3"),
			"val (a, b) = new Empty()" to error(1, ErrorKind.WRONG_VARIABLE_COUNT, "0", "2"),
			"val (a, b) = 1" to error(1, ErrorKind.NOT_DESTRUCTURABLE, "int"),
			"val (a, b) = \"s\"" to error(1, ErrorKind.NOT_DESTRUCTURABLE, "string"),
			"val (a, b) = new Plain()" to error(1, ErrorKind.NOT_DESTRUCTURABLE, "Plain"),
			"val (a, b) = (Object) new Point(1)" to error(1, ErrorKind.NOT_DESTRUCTURABLE, "lmc.lang.Object"),
			"val (a, b) = null" to error(1, ErrorKind.NOT_DESTRUCTURABLE, "null"),
			"val (a, b) = true ? new Point(1) : null" to error(1, ErrorKind.NULLABLE_VALUE, "Point?"),
			"val (\n    a, b\n) = (\n    1)" to error(4, ErrorKind.NOT_DESTRUCTURABLE, "int"),
			"val a, b = new Point(1)" to error(1, ErrorKind.MISSING_DESTRUCTURE_PARENTHESES, "Point"),
			"val a, b, _ = new Point(1)" to error(1, ErrorKind.MISSING_DESTRUCTURE_PARENTHESES, "Point"),
			"val a, b = true ? new Point(1) : null" to error(1, ErrorKind.MISSING_DESTRUCTURE_PARENTHESES, "Point?"),
			"val (a, b) = print(1)" to error(1, ErrorKind.NO_RETURN_VALUE),
			"val (a, b) = missing()" to error(1, ErrorKind.UNKNOWN_FUNCTION, "missing"),
			"val (a) = new Point(\"a\")" to error(1, ErrorKind.TYPE_MISMATCH, "int", "string"),
			"val (a, b) = new Broken(1, 2, 3)" to null,
			"const (a, b) = new Point(1)" to error(1, ErrorKind.UNEXPECTED_TOKEN, "("),
			"val (a, b)" to error(1, ErrorKind.UNEXPECTED_END),
			"val (a, b) new Point(1)" to error(1, ErrorKind.UNEXPECTED_TOKEN, "new"),
			"val (a, b,) = new Point(1)" to error(1, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"val (a: int, b) = new Point(1)" to error(1, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"val (a, b) = new Point(1) 2" to error(1, ErrorKind.UNEXPECTED_TOKEN, "2"),
			"val (a, if) = new Point(1)" to error(1, ErrorKind.INVALID_NAME, "if"),
		)
		val others = arrayOf(point, "Empty" to "data()", "Plain" to "class:\n    pass", "Broken" to "data(val x: int, val y)")
		for ((declaration, expected) in declarations) {
			val uses = if ("a" in declaration.substringBefore('=') && "b" in declaration.substringBefore('=')) "\n§ a.b = b + 1\n§ b = a" else ""
			val errors = compileErrors("Test" to declaration + uses, *others).filter { it.path == "lmc/p/Test.lmc" }
			assertEquals(listOfNotNull(expected), errors, declaration)
		}
		assertErrors(
			"fun f() -> int, int:\n    return 1, 2\nval (a, b) = f()\n§ a.b = b",
			error(3, ErrorKind.MULTIPLE_RETURN_VALUES, "2"),
		)
		assertErrors("val () = new Point(1)", error(1, ErrorKind.UNEXPECTED_TOKEN, ")"), others = arrayOf(point))
	}

	@Test
	fun `分解した変数の、名前の重なりと、使える場所と、代入を調べる`() {
		assertErrors(
			"""
				val (a, a) = new Point(1)
				val (b, _) = new Point(1)
				§ b = 2
				var (c, d) = new Point(1)
				§ c = "s"
				const E = 1
				val (E, d) = new Point(1)
				val (f, g) = new Point(f)
				fun use():
				    say §b
				if true:
				    val (h, _) = new Point(1)
				say §h
				val p: Point
				val (i, j) = p
			""",
			error(1, ErrorKind.DUPLICATE_VARIABLE, "a"),
			error(3, ErrorKind.READ_ONLY_VARIABLE, "b"),
			error(5, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error(7, ErrorKind.DUPLICATE_VARIABLE, "E"),
			error(7, ErrorKind.DUPLICATE_VARIABLE, "d"),
			error(8, ErrorKind.UNKNOWN_VARIABLE, "f"),
			error(10, ErrorKind.TOP_LEVEL_VARIABLE, "b"),
			error(13, ErrorKind.UNKNOWN_VARIABLE, "h"),
			error(15, ErrorKind.UNASSIGNED_VARIABLE, "p"),
			others = arrayOf(point),
		)
		assertErrors(
			"class:\n    const A = x\nval (x, _) = new Point(1)",
			error(2, ErrorKind.TOP_LEVEL_VARIABLE, "x"),
			others = arrayOf(point),
		)
		// 自分のファイルの定義に間違いがあれば、定義フィールドの数も分からない。
		assertErrors(
			"data(val x: int, val y):\n    fun f():\n        val (a, b, c) = this\n        § a = b + c",
			error(1, ErrorKind.UNEXPECTED_TOKEN, ")"),
		)
	}

	@Test
	fun `代入を含む値を分解すると、型の絞り込みをやめる`() = assertErrors(
		"""
			var p: Point? = new Point(1)
			while p != null:
			    say §{p.x}
			    val (a, b) = (p = null) ?: new Point(2)
			    say §{p.x}
		""",
		error(5, ErrorKind.NULLABLE_VALUE, "Point?"),
		others = arrayOf(point),
	)
}

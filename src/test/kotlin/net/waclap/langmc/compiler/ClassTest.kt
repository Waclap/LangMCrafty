// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import net.waclap.mcvm.interpreter.McvmRuntimeException

class ClassTest : ClassTestKit() {
	@Test
	fun `クラスと同じファイルのトップレベルのコードと fun を使える`() = assertCommands(
		"""
			say start
			class public open:
			    # コメント
			    pass
			fun f():
			    say f
			§ f()
		""",
		"say start", "say f",
	)

	@Test
	fun `クラスの中に書けない行を、エラーにする`() {
		assertErrors(
			"""
				class:
				    say a
				    § f()
				    if true:
				        say b
				    class:
				        pass
				    get -> 1
				    val a: int = 1
				    fun f():
				        pass
				say §{1 2}
			""",
			error(2, ErrorKind.INVALID_CLASS_LINE),
			error(3, ErrorKind.INVALID_CLASS_LINE),
			error(4, ErrorKind.INVALID_CLASS_LINE),
			error(6, ErrorKind.INVALID_CLASS_LINE),
			error(8, ErrorKind.INVALID_CLASS_LINE),
			error(12, ErrorKind.UNEXPECTED_TOKEN, "2"),
		)
	}

	@Test
	fun `クラスの定義の構文の間違いを、エラーにする`() {
		val errors = mapOf(
			"class:" to error(1, ErrorKind.EMPTY_BLOCK),
			"class\n    pass" to error(1, ErrorKind.MISSING_BLOCK_COLON),
			"class: pass" to error(1, ErrorKind.BLOCK_ON_SAME_LINE),
			"class Counter:\n    pass" to error(1, ErrorKind.UNEXPECTED_TOKEN, "Counter"),
			"if true:\n    class:\n        pass" to error(2, ErrorKind.UNEXPECTED_TOKEN, "class"),
			"constructor():\n    pass" to error(1, ErrorKind.UNEXPECTED_TOKEN, "constructor"),
			"class:\n    val a, b = f()" to error(2, ErrorKind.UNEXPECTED_TOKEN, ","),
			"class:\n    val a" to error(2, ErrorKind.MISSING_TYPE_AND_VALUE, "a"),
			"class:\n    val if = 1" to error(2, ErrorKind.INVALID_NAME, "if"),
			"class:\n    constructor(a: int) -> int:\n        pass" to error(2, ErrorKind.UNEXPECTED_TOKEN, "->"),
			"class:\n    constructor():" to error(2, ErrorKind.EMPTY_BLOCK),
			"class:\n    fun f():\n        fun g():\n            pass" to error(3, ErrorKind.NESTED_FUNCTION, "g"),
		)
		for ((source, expected) in errors) assertErrors(source, expected)
	}

	@Test
	fun `2 つ以上のクラスの定義を、エラーにする`() = assertErrors(
		"class:\n    pass\nclass:\n    val a: int = \"\"\nsay a\nclass open:\n    pass",
		error(3, ErrorKind.MULTIPLE_CLASSES), error(6, ErrorKind.MULTIPLE_CLASSES),
	)

	@Test
	fun `名前の重複を、エラーにする`() {
		assertErrors(
			"""
				fun f():
				    pass
				class:
				    val a: int = 1
				    var a: string = ""
				    var b = 1
				    fun f():
				        § a = ""
				    fun a():
				        pass
				    fun a(x: int):
				        pass
				    fun main():
				        pass
				    fun print():
				        pass
				    constructor():
				        pass
				    constructor(x: int):
				        § x + ""
				§ f(1)
				val foo = new Test(1, 2)
				§ foo.a = 1
				§ foo.a(1, 2)
			""",
			error(5, ErrorKind.DUPLICATE_MEMBER, "a"),
			error(7, ErrorKind.DUPLICATE_FUNCTION, "f"),
			error(11, ErrorKind.DUPLICATE_FUNCTION, "a"),
			error(13, ErrorKind.RESERVED_FUNCTION_NAME, "main"),
			error(15, ErrorKind.RESERVED_FUNCTION_NAME, "print"),
			error(19, ErrorKind.MULTIPLE_CONSTRUCTORS),
			error(20, ErrorKind.INVALID_OPERANDS, "+", "int", "string"),
		)
	}

	@Test
	fun `修飾子を、どの順番でも受け付ける`() = assertCommands(
		"""
			class open public:
			    val private a: int = 1
			    var public private2: int = 2
			    fun open public f():
			        say §a
			    fun protected open g() -> int:
			        return private2
			    fun open():
			        say open
			val test = new Test()
			§ test.f()
			say §{test.g()}
			§ test.open()
		""",
		"say 1", "say 2", "say open",
	)

	@Test
	fun `修飾子の重複と、2 つ以上のアクセス修飾子を、エラーにする`() = assertErrors(
		"""
			class public public:
			    fun open private open f():
			        pass
			    val private public a: int = 1
			    constructor():
			        pass
		""",
		error(1, ErrorKind.DUPLICATE_MODIFIER, "public"),
		error(2, ErrorKind.DUPLICATE_MODIFIER, "open"),
		error(2, ErrorKind.MISPLACED_MODIFIER, "open", "fun"),
		error(4, ErrorKind.CONFLICTING_MODIFIERS, "private", "public"),
	)

	@Test
	fun `書けない場所の修飾子を、エラーにする`() {
		assertErrors(
			"""
				class protected static:
				    fun open f():
				        pass
				    val open a: int = 1
				    var abstract b: int = 1
				    constructor open public():
				        pass
				fun open g():
				    pass
				fun private static h():
				    pass
				val x = new Test().a
			""",
			error(1, ErrorKind.MISPLACED_MODIFIER, "protected", "class"),
			error(1, ErrorKind.MISPLACED_MODIFIER, "static", "class"),
			error(2, ErrorKind.MISPLACED_MODIFIER, "open", "fun"),
			error(4, ErrorKind.MISPLACED_MODIFIER, "open", "val"),
			error(5, ErrorKind.MISPLACED_MODIFIER, "abstract", "var"),
			error(6, ErrorKind.MISPLACED_MODIFIER, "open", "constructor"),
			error(6, ErrorKind.MISPLACED_MODIFIER, "public", "constructor"),
			error(8, ErrorKind.MISPLACED_MODIFIER, "open", "fun"),
			error(10, ErrorKind.MISPLACED_MODIFIER, "private", "fun"),
			error(10, ErrorKind.MISPLACED_MODIFIER, "static", "fun"),
		)
		assertErrors(
			"class open:\n    fun open private f():\n        pass",
			error(2, ErrorKind.MISPLACED_MODIFIER, "open", "fun"),
		)
	}

	@Test
	fun `まだ対応していないクラスの構文を、使った場所にエラーを追加せずに報告する`() {
		val lines = mapOf(
			"const x = 1" to error(2, ErrorKind.UNSUPPORTED_LINE, "const"),
			"val static x: int = 1" to error(2, ErrorKind.UNSUPPORTED_SYNTAX, "static"),
			"fun static x() -> int:\n        return 1" to error(2, ErrorKind.UNSUPPORTED_SYNTAX, "static"),
			"fun abstract x()" to error(2, ErrorKind.UNSUPPORTED_SYNTAX, "abstract"),
			"fun override x():\n        § 1 2" to error(2, ErrorKind.UNSUPPORTED_SYNTAX, "override"),
			"fun operator x():\n        § 1 2" to error(2, ErrorKind.UNSUPPORTED_SYNTAX, "operator"),
			"fun native x() -> int" to error(2, ErrorKind.UNSUPPORTED_SYNTAX, "native"),
		)
		for ((line, expected) in lines) {
			val use = if (line.startsWith("fun")) "x()" else "x"
			assertErrors("class:\n    $line\n    fun f():\n        § $use\n§ new Test().$use\n§ Test.$use", expected)
		}
		assertErrors(
			"class abstract:\n    fun abstract f()\nval x = new Test().f()",
			error(1, ErrorKind.UNSUPPORTED_SYNTAX, "abstract"),
		)
		assertErrors("class:\n    L extends Foo", error(2, ErrorKind.UNSUPPORTED_LINE, "L"))
		assertErrors("interface:\n    fun f()", error(1, ErrorKind.UNSUPPORTED_LINE, "interface"))
	}

	@Test
	fun `クラスの中の間違いを、クラスの外の間違いと一緒に報告する`() = assertErrors(
		"""
			val z: int = ""
			class:
			    val a: Unknown
			    val b: int = c
			    fun f(x: int = 1, y: int):
			        § x + ""
			    constructor():
			        § 1 2
			        § d
			say §z
			§ e
		""",
		error(1, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(3, ErrorKind.UNKNOWN_CLASS, "Unknown"),
		error(4, ErrorKind.UNKNOWN_VARIABLE, "c"),
		error(5, ErrorKind.MISSING_DEFAULT_VALUE, "y"),
		error(6, ErrorKind.INVALID_OPERANDS, "+", "int", "string"),
		error(8, ErrorKind.UNEXPECTED_TOKEN, "2"),
		error(9, ErrorKind.UNKNOWN_VARIABLE, "d"),
		error(11, ErrorKind.UNKNOWN_VARIABLE, "e"),
	)

	@Test
	fun `インスタンスを作り、変数、引数、戻り値で受け渡す`() = assertCommands(
		"""
			fun same(first: Test, count: int, second: Test) -> int, Test:
			    val copy: Test = second
			    § first.name = "changed"
			    return count + 1, copy
			fun create(name: string) -> Test:
			    val result: Test
			    if name == "":
			        result = new Test("empty")
			    § result = new Test(name)
			    return result
			class:
			    var name: string
			    constructor(name: string):
			        § this.name = name
			val a = new Test("a")
			val count, b = same(a, 1, true ? new Test("b") : a)
			say §{a.name} §count §{b.name} §{create("c").name}
			§ new Test("dropped")
			§ create("d")
			var d = a
			§ d = b
			§ (d = a).name = "last"
			say §{a.name} §{b.name} §{d.name}
		""".replace("    result = new Test(\"empty\")", "    say none"),
		"say changed 2 b c", "say last b last",
	)

	@Test
	fun `コンストラクターの引数に、関数と同じ規則を使う`() {
		val foo = "a.Foo" to """
			package a
			const BASE = 10
			fun next() -> int:
			    say next
			    return 5
			class:
			    val a: int
			    val b: double
			    constructor(a: int, b: double = BASE + next()):
			        § this.a = a
			        § this.b = b
		"""
		assertEquals(
			listOf("say next", "say 1 15.0", "say 2 3.0", "say 4 0.5"),
			run(
				"User" to """
					import a.Foo
					fun show(foo: Foo):
					    say §{foo.a} §{foo.b}
					§ show(new Foo(1))
					§ show(new a.Foo(2, 3))
					§ show(new Foo(b = 0.5d, a = 4))
				""",
				foo,
			),
		)
		assertEquals(
			listOf(
				fileError("User", 1, ErrorKind.MISSING_ARGUMENT, "a.Foo", "a"),
				fileError("User", 2, ErrorKind.TYPE_MISMATCH, "int", "string"),
				fileError("User", 3, ErrorKind.TOO_MANY_ARGUMENTS, "a.Foo", "2", "3"),
				fileError("User", 4, ErrorKind.TYPE_MISMATCH, "a.Foo", "int"),
				fileError("User", 5, ErrorKind.TYPE_MISMATCH, "User", "a.Foo"),
				fileError("User", 6, ErrorKind.UNKNOWN_CLASS, "None"),
			),
			compileErrors(
				"User" to "§ new a.Foo()\n§ new a.Foo(\"\")\n§ new a.Foo(1, 2, 3)\nval x: a.Foo = 1\n" +
					"val y: User = new a.Foo(1)\n§ new None(1)\nclass:\n    pass",
				foo,
			),
		)
	}

	@Test
	fun `クラスの定義の無いファイルを、型や new に使うとエラーにする`() = assertEquals(
		listOf(
			fileError("User", 1, ErrorKind.MISSING_CLASS_DEFINITION, "Foo"),
			fileError("User", 2, ErrorKind.MISSING_CLASS_DEFINITION, "Foo"),
			fileError("User", 2, ErrorKind.UNKNOWN_VARIABLE, "y"),
		),
		compileErrors("User" to "val x: Foo = 1\n§ new Foo(y).z", "Foo" to "pass"),
	)

	@Test
	fun `new の構文の間違いを、エラーにする`() {
		val errors = mapOf(
			"new" to error(1, ErrorKind.UNEXPECTED_END),
			"new Test" to error(1, ErrorKind.UNEXPECTED_END),
			"new int(1)" to error(1, ErrorKind.INVALID_NAME, "int"),
			"new 1()" to error(1, ErrorKind.UNEXPECTED_TOKEN, "1"),
			"new Test<Int>(1)" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "<"),
			"new Test[3]" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["),
		)
		for ((expression, expected) in errors) assertErrors("§ $expression", expected)
	}

	@Test
	fun `まだ対応していないオブジェクトの演算を、エラーにする`() = assertErrors(
		"""
			val a = new Test()
			§ a == a
			§ a != a
			say §a
			§ print(a)
			when a:
			    case a:
			        pass
			§ a < a
			§ a + a
			§ -a
			§ (int) a
			§ a == 1
			val b: Test? = a
			class:
			    pass
		""",
		error(2, ErrorKind.UNSUPPORTED_SYNTAX, "=="),
		error(3, ErrorKind.UNSUPPORTED_SYNTAX, "!="),
		error(4, ErrorKind.UNSUPPORTED_SYNTAX, "\${}"),
		error(5, ErrorKind.UNSUPPORTED_SYNTAX, "print"),
		error(7, ErrorKind.UNSUPPORTED_SYNTAX, "case"),
		error(9, ErrorKind.INVALID_OPERANDS, "<", "Test", "Test"),
		error(10, ErrorKind.INVALID_OPERANDS, "+", "Test", "Test"),
		error(11, ErrorKind.INVALID_OPERAND, "-", "Test"),
		error(12, ErrorKind.INVALID_CAST, "Test", "int"),
		error(13, ErrorKind.INVALID_OPERANDS, "==", "Test", "int"),
		error(14, ErrorKind.UNSUPPORTED_SYNTAX, "?"),
	)

	@Test
	fun `オブジェクトの変数と引数が VM の上限を超える関数を、エラーにする`() {
		val definition = "class:\n    pass\n"
		fun variables(count: Int) = List(count) { "val v$it = new Test()\n" }.joinToString("")
		fun call(count: Int): String {
			val parameters = List(count) { "p$it: Test" }.joinToString(", ")
			val arguments = List(count) { "a" }.joinToString(", ")
			return "${definition}fun f($parameters):\n    say ok\nval a = new Test()\n§ f($arguments)"
		}
		// `new` は、引数の下に 2 つの値を積む。
		fun create(count: Int): String {
			val parameters = List(count) { "p$it: Test" }.joinToString(", ")
			val arguments = List(count) { "a" }.joinToString(", ")
			return "class:\n    constructor(b: bool, $parameters):\n        say ok\n" +
				"fun f(a: Test):\n    § new Test(true, $arguments)"
		}

		// コンストラクターの `this` の分も必要になる。
		assertCommands(definition + variables(4_095))
		assertErrors(definition + variables(4_097), error(1, ErrorKind.TOP_LEVEL_TOO_LARGE))
		assertCommands(call(1_024), "say ok")
		assertErrors(call(1_025), error(1, ErrorKind.TOP_LEVEL_TOO_LARGE))
		assertCommands(create(1_022))
		assertErrors(create(1_023), error(4, ErrorKind.FUNCTION_TOO_LARGE, "f"))

		val large = "say a\n".repeat(11_000).prependIndent("        ")
		assertErrors("class:\n    constructor():\n$large", error(2, ErrorKind.FUNCTION_TOO_LARGE, "constructor"))
		assertErrors("class:\n    fun f():\n$large", error(2, ErrorKind.FUNCTION_TOO_LARGE, "f"))
	}

	@Test
	fun `フィールドの初期値を書かれた順に計算してから、コンストラクターの残りを実行する`() = assertCommands(
		"""
			fun log(value: int) -> int:
			    say init §value
			    return value
			class:
			    val a: int = log(1)
			    constructor(value: int):
			        say a §a b §b
			        § c = value
			        say c §{this.c}
			    var b = a + log(2)
			    var c: int
			say before
			val test = new Test(log(5))
			say §{test.a} §{test.b} §{test.c}
		""",
		"say before", "say init 5", "say init 1", "say init 2", "say a 1 b 3", "say c 5", "say 1 3 5",
	)

	@Test
	fun `すべての型のフィールドを、インスタンスごとに読み書きする`() {
		val values = listOf(
			listOf("bool", "true", "false"), listOf("char", "'a'", "'b'"), listOf("byte", "1b", "2b"),
			listOf("short", "1s", "2s"), listOf("int", "1", "2"), listOf("long", "1l", "2l"),
			listOf("float", "1.5", "2.5"), listOf("double", "1.5d", "2.5d"), listOf("string", "\"x\"", "\"y\""),
		)
		for ((type, first, second) in values) {
			val texts = listOf(first, second).map { it.trim('"', '\'').removeSuffix("l").let { text -> if (type in setOf("bool", "string", "char")) text else text.trimEnd('b', 's', 'd') } }
			assertCommands(
				"""
					class:
					    var before = 1l
					    var value: $type = $first
					    var after = "z"
					val a = new Test()
					val b = new Test()
					§ a.value = $second
					say §{a.value} §{b.value} §{(a.value = $first)} §{a.value} §{a.before}§{a.after}
				""",
				"say ${texts[1]} ${texts[0]} ${texts[0]} ${texts[0]} 1z",
			)
		}
	}

	@Test
	fun `フィールドへの代入と増減で、レシーバーを 1 回だけ、値より先に計算する`() = assertCommands(
		"""
			class:
			    var n: int = 10
			    var next: Other = new Other()
			fun get(test: Test) -> Test:
			    say get
			    return test
			fun value() -> int:
			    say value
			    return 3
			val t = new Test()
			§ get(t).n = value()
			say §{t.n}
			§ get(t).n += value()
			say §{t.n}
			say result §{get(t).n *= value()}
			say result §{get(t).n++} §{t.n}
			say result §{++get(t).n} §{t.n}
			§ get(t).n--
			§ --get(t).n
			say §{t.n}
			val x: double = get(t).n = value()
			say §x
			§ t.next.text += "b"
			say §{t.next.text}
			var u = t
			§ u.n = (u = new Test()).n + 1
			say §{t.n} §{u.n}
		""",
		"say get", "say value", "say 3", "say get", "say value", "say 6",
		"say get", "say value", "say result 18", "say get", "say result 18 19", "say get", "say result 20 20",
		"say get", "say get", "say 18", "say get", "say value", "say 3.0", "say ab", "say 11 10",
		others = arrayOf("Other" to "class:\n    var text = \"a\""),
	)

	@Test
	fun `引数とローカル変数を、フィールドより優先する`() = assertCommands(
		"""
			const top = "constant"
			val Test = 1
			class:
			    var a: int = 1
			    var top: int = 2
			    fun f(a: int):
			        say §a §{this.a} §top
			        § this.a = a
			    fun g():
			        say §a
			        § a = 7
			        § a += 1
			        val a = "local"
			        say §a §{this.a}
			§ new Test().f(3)
			§ new Test().g()
			say §top
		""",
		"say 3 1 2", "say 1", "say local 8", "say constant",
	)

	@Test
	fun `ほかのファイルのクラスのフィールドとメソッドを使う`() {
		val counter = "a.Counter" to """
			package a
			class:
			    var count = 0
			    fun add(n: int = 1) -> int:
			        § count += n
			        return count
		"""
		val user = "b.User" to """
			package b
			import a.Counter
			class:
			    val counter: Counter = new Counter()
			val user = new User()
			§ user.counter.add()
			§ user.counter.add(n = 5)
			say §{user.counter.count} §{user.counter.add(10)}
		"""
		for (files in listOf(listOf(user, counter), listOf(counter, user))) {
			assertEquals(listOf("say 6 16"), run(*files.toTypedArray()))
		}
	}

	@Test
	fun `存在しないフィールドとメソッドを、エラーにする`() = assertEquals(
		listOf(
			fileError("User", 1, ErrorKind.UNKNOWN_MEMBER, "Foo", "y"),
			fileError("User", 2, ErrorKind.UNKNOWN_MEMBER, "Foo", "y"),
			fileError("User", 3, ErrorKind.UNKNOWN_MEMBER, "Foo", "g"),
			fileError("User", 3, ErrorKind.UNKNOWN_VARIABLE, "z"),
			fileError("User", 4, ErrorKind.UNKNOWN_MEMBER, "Foo", "f"),
			fileError("User", 5, ErrorKind.UNKNOWN_MEMBER, "Foo", "x"),
			fileError("User", 6, ErrorKind.UNKNOWN_MEMBER, "Foo", "top"),
			fileError("User", 7, ErrorKind.UNKNOWN_MEMBER, "Foo", "x"),
			fileError("User", 8, ErrorKind.UNKNOWN_MEMBER, "Foo", "f"),
			fileError("User", 9, ErrorKind.UNKNOWN_MEMBER, "Foo", "y"),
			fileError("User", 10, ErrorKind.UNSUPPORTED_SYNTAX, "."),
		),
		compileErrors(
			"User" to """
				say §{new Foo().y}
				§ new Foo().y = 1
				§ new Foo().g(z)
				§ new Foo().f
				§ new Foo().x()
				§ new Foo().top()
				§ Foo.x = 1
				§ Foo.f()
				§ new Foo().y++
				§ new Foo().x.y = 1
			""",
			"Foo" to "fun top():\n    pass\nclass:\n    var x = 1\n    fun f():\n        pass",
		),
	)

	@Test
	fun `フィールドへの代入の型の間違いを、エラーにする`() = assertErrors(
		"""
			class:
			    var a: int = ""
			    var b: string = "a"
			    var c: double = 1
			    fun f():
			        § a = 1.5
			        § b++
			        § this.b += 1
			        § c = 1
			        § this.c += 1
			        § this = this
			        § f() = 1
		""",
		error(2, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(6, ErrorKind.TYPE_MISMATCH, "int", "float"),
		error(7, ErrorKind.INVALID_OPERAND, "++", "string"),
		error(8, ErrorKind.INVALID_OPERANDS, "+", "string", "int"),
		error(11, ErrorKind.INVALID_NAME, "this"),
		error(12, ErrorKind.INVALID_ASSIGNMENT_TARGET, "="),
	)

	@Test
	fun `型を省略したフィールドの型を、ファイルの順番によらず初期値から決める`() {
		val a = "A" to "const BASE = 1.5\nclass:\n    val x = new B().y\n    val z = BASE + x"
		val b = "B" to "class:\n    val y = f(1)\n    var next = new C()\n    fun f(a: int) -> int:\n        return a + 1"
		val c = "C" to "class:\n    val text = \"c\""
		val user = "User" to "val a = new A()\nsay §{a.x} §{a.z} §{new B().next.text}\nval x: string = \"\""
		for (files in listOf(listOf(user, a, b, c), listOf(c, b, a, user))) {
			assertEquals(listOf("say 2 3.5 c"), run(*files.toTypedArray()))
		}
		val errors = arrayOf("User" to "val x: string = new A().x\nval y: string = new B().next", a, b, c)
		assertEquals(
			listOf(
				fileError("User", 1, ErrorKind.TYPE_MISMATCH, "string", "int"),
				fileError("User", 2, ErrorKind.TYPE_MISMATCH, "string", "C"),
			),
			compileErrors(*errors),
		)
	}

	@Test
	fun `初期値から型を決められないフィールドを、エラーにする`() {
		val a = "A" to "class:\n    val x = new B().y\n    val z = x"
		val b = "B" to "class:\n    val y = new A().x"
		val c = "C" to "class:\n    val w = new A().z\n    val v = none\n    val u = v + 1"
		for (files in listOf(listOf(a, b, c), listOf(c, b, a))) {
			assertEquals(
				setOf(
					fileError("A", 2, ErrorKind.UNKNOWN_FIELD_TYPE, "x"),
					fileError("B", 2, ErrorKind.UNKNOWN_FIELD_TYPE, "y"),
					fileError("C", 3, ErrorKind.UNKNOWN_VARIABLE, "none"),
				),
				compileErrors(*files.toTypedArray()).toSet(),
			)
		}
	}

	@Test
	fun `型を省略したフィールドが長く連なっても、型を決められる`() {
		val count = 2_000
		val fields = (0..<count).joinToString("\n") { "    val f$it = new Test().f${it + 1}" }
		assertErrors("class:\n$fields\n    val f$count = 1\nval x: string = new Test().f0", error(count + 3, ErrorKind.TYPE_MISMATCH, "string", "int"))
	}

	@Test
	fun `メソッドを、インスタンス、名前だけ、this から呼び出す`() = assertCommands(
		"""
			fun top(text: string) -> string:
			    say top §text
			    return text
			class:
			    val name: string
			    constructor(name: string):
			        § this.name = name
			        § hello()
			    fun hello(prefix: string = top("default"), count: int = 1):
			        say §prefix §name §count
			    fun both() -> int, string:
			        § hello(count = 2, prefix = top("a"))
			        § this.hello("b")
			        return name == "x" ? 1 : 2, name
			    fun self() -> Test:
			        return this
			val x = new Test("x")
			§ x.hello("c")
			val n, text = x.self().both()
			say §n §text
		""",
		"say top default", "say default x 1", "say c x 1", "say top a", "say a x 2", "say b x 1", "say 1 x",
	)

	@Test
	fun `レシーバー、書かれた順の引数、デフォルト値の順に計算する`() = assertCommands(
		"""
			fun log(text: string) -> string:
			    say §text
			    return text
			fun create() -> Test:
			    say create
			    return new Test()
			class:
			    fun f(a: string, b: string, c: string = log("default")):
			        say §a §b §c
			§ create().f(b = log("b"), a = log("a"))
			§ create().f(log("a"), log("b"), "c")
		""",
		"say create", "say b", "say a", "say default", "say a b default",
		"say create", "say a", "say b", "say a b c",
	)

	@Test
	fun `メソッドの呼び出しの間違いを、エラーにする`() = assertErrors(
		"""
			class:
			    fun f(a: int, b: int = a) -> int:
			        return ""
			    fun g():
			        § f()
			        § this.f(1, 2, 3)
			        val x = g()
			    fun h() -> int:
			        pass
			val t = new Test()
			§ t.f(c = 1)
			§ t.g().x
			val f = 1
		""",
		error(2, ErrorKind.PARAMETER_IN_DEFAULT_VALUE, "a"),
		error(3, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(5, ErrorKind.MISSING_ARGUMENT, "f", "a"),
		error(6, ErrorKind.TOO_MANY_ARGUMENTS, "f", "2", "3"),
		error(7, ErrorKind.NO_RETURN_VALUE),
		error(8, ErrorKind.MISSING_RETURN, "h"),
		error(11, ErrorKind.UNKNOWN_ARGUMENT, "f", "c"),
		error(12, ErrorKind.NO_RETURN_VALUE),
	)

	@Test
	fun `クラスの外で、this とインスタンスのメンバーを名前だけで使うと、エラーにする`() = assertErrors(
		"""
			class:
			    var a = 1
			    var pos = new Other()
			    fun f(x: int = a, y: int = g(), z: Test = this):
			        pass
			    fun g() -> int:
			        return 1
			§ this.a
			§ a
			§ a = 1
			§ pos.x
			§ g()
			fun top():
			    § this
			    § a++
			    § f(b)
		""",
		error(4, ErrorKind.INSTANCE_IN_STATIC, "a"),
		error(4, ErrorKind.INSTANCE_IN_STATIC, "g"),
		error(4, ErrorKind.INSTANCE_IN_STATIC, "this"),
		error(8, ErrorKind.INSTANCE_IN_STATIC, "this"),
		error(9, ErrorKind.INSTANCE_IN_STATIC, "a"),
		error(10, ErrorKind.INSTANCE_IN_STATIC, "a"),
		error(11, ErrorKind.INSTANCE_IN_STATIC, "pos"),
		error(12, ErrorKind.INSTANCE_IN_STATIC, "g"),
		error(14, ErrorKind.INSTANCE_IN_STATIC, "this"),
		error(15, ErrorKind.INSTANCE_IN_STATIC, "a"),
		error(16, ErrorKind.INSTANCE_IN_STATIC, "f"),
		error(16, ErrorKind.UNKNOWN_VARIABLE, "b"),
		others = arrayOf("Other" to "class:\n    var x = 1"),
	)

	@Test
	fun `クラスの中で、トップレベルの変数を使えない`() = assertErrors(
		"var top = 1\nclass:\n    val a = top\n    fun f():\n        § top = 2",
		error(3, ErrorKind.TOP_LEVEL_VARIABLE, "top"), error(5, ErrorKind.TOP_LEVEL_VARIABLE, "top"),
	)

	@Test
	fun `フィールド、コンストラクター、メソッドの例外を、書かれているファイルの行で報告する`() {
		val foo = """
			class:
			    val a: int =
			        1 / 0
			    fun f(b: int):
			        say f
			        § 1 / b
		""".trimIndent()
		val constructor = "class:\n    constructor(a: int):\n        pass\n        § 1 / a\n    fun f(b: int):\n        pass"
		for ((source, line) in listOf(foo.replace("=\n        1 / 0", "= 1 / 0") to 2, foo.replace("=\n        1 / 0", "= 1") to 5, constructor to 4)) {
			val kit = ScriptTestKit()
			val create = if (source === constructor) "new Foo(0)" else "new Foo()"
			val project = kit.project("lmc/p", "User" to "\n§ $create.f(0)", "Foo" to source)
			assertEquals(emptyList(), kit.compile(project).values.single())
			kit.vm.confirm()

			val exception = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic("User", "main()I") }

			assertEquals(ScriptError("ArithmeticException", "division by zero", "lmc/p/Foo.lmc", line), kit.compiler.describe(exception))
		}
	}

	@Test
	fun `構文エラーのあるクラスを使っても、余計なエラーを追加しない`() {
		val kit = ScriptTestKit()
		val project = kit.project(
			"lmc/p",
			"User" to "val f = new Foo(1)\n§ f.x + f.y\n§ f.g(1, 2)\nval z: string = f.a\nclass:\n    val foo: Foo\n    constructor(foo: Foo):\n        § this.foo = foo",
			"Foo" to "class:\n    val a = 1\n    § 1 2\n    fun g(a b):\n        pass\n    constructor(c d):\n        pass",
		)
		assertEquals(
			listOf(
				fileError("Foo", 3, ErrorKind.INVALID_CLASS_LINE),
				fileError("Foo", 4, ErrorKind.UNEXPECTED_TOKEN, "b"),
				fileError("Foo", 6, ErrorKind.UNEXPECTED_TOKEN, "d"),
			),
			kit.compile(project).values.single(),
		)
		assertNull(kit.vm.findClass("User"))
	}
}

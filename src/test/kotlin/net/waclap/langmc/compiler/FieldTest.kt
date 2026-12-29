// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import net.waclap.mcvm.interpreter.McvmRuntimeException

/** フィールドへの代入の検査と、`get` と `set` を調べる。 */
class FieldTest : ClassTestKit() {
	@Test
	fun `コンストラクターが値を入れずに終わる可能性のあるフィールドを、エラーにする`() {
		assertErrors(
			"class:\n    val a: int\n    var b: Test\n    var c = 1",
			error(2, ErrorKind.MISSING_FIELD_VALUE, "a"), error(3, ErrorKind.MISSING_FIELD_VALUE, "b"),
		)
		// コンストラクターが 3 行目にあり、`a` に値を入れない可能性がある中身。
		val bodies = listOf(
			"pass",
			"if flag:\n    § a = 1",
			"if flag:\n    return\n§ a = 1",
			"if flag:\n    § a = 1\nelif !flag:\n    § a = 2",
			"while flag:\n    § a = 1",
			"while true:\n    if flag:\n        break\n    § a = 1",
			"as(\"@a\"):\n    § a = 1",
			"when 1:\n    case 1:\n        § a = 1",
			"val x = flag && (a = 1) == 1",
			"val x = flag ? (a = 1) : 2",
			"val a = 1",
			"val other = new Test(flag)\n§ other.a = 1",
		)
		for (body in bodies) assertErrors(withConstructor("var a: int", body), error(3, ErrorKind.MISSING_FIELD_VALUE, "a"))
	}

	@Test
	fun `すべての実行の流れで値を入れるコンストラクターを、受け付ける`() {
		val bodies = listOf(
			"§ a = 1",
			"§ this.a = 1",
			"if flag:\n    § a = 1\nelse:\n    § this.a = 2",
			"if flag:\n    § a = 1\n    return\n§ a = 2",
			"when 1:\n    case 1:\n        § a = 1\n    else:\n        § a = 2",
			"val x = (a = 1) == 1 && flag",
			"val x = flag ? (a = 1) : (a = 2)",
			"val x: int\n§ x = a = 1",
			"§ (a = 1) + a",
			"while true:\n    pass",
		)
		for (body in bodies) assertErrors(withConstructor("val a: int", body))
		assertErrors(withConstructor("var a: int", "while true:\n    if flag:\n        § a = 1\n        return"))
	}

	@Test
	fun `値が入っていない可能性のあるフィールドの読み取りを、エラーにする`() {
		val bodies = mapOf(
			"say §a\n§ a = 1" to 4,
			"§ a += 1" to 4,
			"§ this.a++" to 4,
			"if flag:\n    § a = 1\nsay §{this.a}\n§ a = 1" to 6,
			"§ a = a" to 4,
			"while flag:\n    § a = 1\nsay §a §a" to 6,
		)
		for ((body, line) in bodies) {
			assertErrors(withConstructor("var a: int", body), error(line, ErrorKind.UNASSIGNED_FIELD, "a"))
		}
		assertErrors(
			"class:\n    val a = b\n    val b = 1\n    val c: int = c",
			error(2, ErrorKind.UNASSIGNED_FIELD, "b"), error(4, ErrorKind.UNASSIGNED_FIELD, "c"),
		)
	}

	@Test
	fun `フィールドに値が揃う前の、メソッドの呼び出しと this の使用を、エラーにする`() {
		fun source(body: String) = """
			fun top(test: Test):
			    pass
			class:
			    var a: int
			    var b: int
			    constructor(other: Test):
			BODY
			    fun f(x: int = 1):
			        say §a §b
			    fun private g() -> int:
			        return a
		""".trimIndent().replace("BODY", body.prependIndent("        "))
		val assign = "\n§ a = 1\n§ b = 1"
		val uses = mapOf(
			"§ f()" to "f", "§ this.f(2)" to "f", "§ top(this)" to "this", "val x = g()" to "g",
			"val x = this" to "this", "§ new Test(this)" to "this", "§ this" to "this",
			"§ this.f(x = 3)" to "f",
		)
		for ((use, name) in uses) {
			assertErrors(source("§ b = 1\n$use\n§ a = 1"), error(8, ErrorKind.USE_BEFORE_ASSIGNED, name, "a"))
			assertErrors(source("§ a = 1\n$use\n§ b = 1"), error(8, ErrorKind.USE_BEFORE_ASSIGNED, name, "b"))
			assertErrors(source("$assign\n$use".trimStart()))
		}
		assertErrors(source("§ other.f()\n§ top(other)\nsay §{other.a}$assign"))
		assertErrors(source("§ a = 1\n§ f((b = 1))"))
	}

	@Test
	fun `フィールドの初期値の中でも、値が揃う前のメソッドの呼び出しをエラーにする`() {
		assertErrors(
			"class:\n    var a: int\n    var b = f()\n    var c = this\n    constructor():\n        § a = 1\n    fun f() -> int:\n        return a",
			error(3, ErrorKind.USE_BEFORE_ASSIGNED, "f", "a"),
		)
		// 初期値のあるフィールドは、代入の要るフィールドに数えない。
		assertCommands(
			"class:\n    var a = f()\n    var b = 5\n    var c = \"x\"\n    fun f() -> int:\n        say b §b c §c\n        return b\nsay §{new Test().a}",
			"say b 0 c ", "say 0",
		)
	}

	@Test
	fun `val のフィールドへの、コンストラクターでの最初の 1 回以外の代入を、エラーにする`() {
		val bodies = mapOf(
			"§ a = 1\n§ a = 2" to 5,
			"if flag:\n    § a = 1\n§ this.a = 2" to 6,
			"while flag:\n    § a = 1\n§ this.a = 2" to 5,
			"as(\"@a\"):\n    § a = 1\n§ this.a = 2" to 5,
			"§ a = 1\n§ a++" to 5,
			"§ a = 1\n§ new Test(flag).a = 1" to 5,
			"§ a = 1\nval other = this\n§ other.a = 1" to 6,
			"§ b = 1\n§ a = 1" to 4,
		)
		for ((body, line) in bodies) {
			val name = if ("§ b" in body) "b" else "a"
			val source = withConstructor("val a: int", body) + "\n    val b = 1"
			val errors = compileErrors("Test" to source).distinct()
			assertEquals(error(line, ErrorKind.READ_ONLY_VARIABLE, name), errors.first(), body)
		}
		assertErrors(
			"""
				class:
				    val a = 1
				    var b = 1
				    fun f():
				        § a = 2
				        § this.a++
				        § b = 2
				§ new Test().a += 1
				§ new Test().b += 1
			""",
			error(5, ErrorKind.READ_ONLY_VARIABLE, "a"),
			error(6, ErrorKind.READ_ONLY_VARIABLE, "a"),
			error(8, ErrorKind.READ_ONLY_VARIABLE, "a"),
		)
	}

	@Test
	fun `型や構文に間違いのあるフィールドとコンストラクターには、代入漏れのエラーを追加しない`() {
		assertErrors("class:\n    val a: None\n    val b: int = \"\"", error(2, ErrorKind.UNKNOWN_CLASS, "None"), error(3, ErrorKind.TYPE_MISMATCH, "int", "string"))
		assertErrors(withConstructor("val a: int", "§ a = 1 2"), error(4, ErrorKind.UNEXPECTED_TOKEN, "2"))
		assertErrors(withConstructor("val a: int", "§ a = \"\""), error(4, ErrorKind.TYPE_MISMATCH, "int", "string"))
	}

	@Test
	fun `型の決まらないトップレベルの変数をクラスの中で使っても、フィールドの検査に影響しない`() {
		// `this` に続く最初のフィールドと、トップレベルの変数 `b` は、どちらも 2 番目の番号になる。
		val unknown = error(2, ErrorKind.UNKNOWN_VARIABLE, "none")
		assertErrors("val a = 1\nval b = none\nclass:\n    var before = b\n    var after = 1", unknown)
		assertErrors(
			"val a = 1\nval b = none\nclass:\n    var c: int\n    constructor():\n        § b = 1",
			unknown, error(5, ErrorKind.MISSING_FIELD_VALUE, "c"),
		)
	}

	@Test
	fun `get と set を、クラスの中と外の読み書きで呼び出す`() = assertCommands(
		"""
			class:
			    var hp: int = 5
			        get:
			            say get
			            return field * 10
			        set (value):
			            say set §value
			            § field = max(1, value)
			    constructor():
			        say start
			        § hp = 7
			        § this.hp = 8
			    fun f():
			        § hp += 1
			        say f §hp
			val t = new Test()
			§ t.f()
			§ t.hp = 3
			say §{t.hp = -4}
			say §{t.hp++}
			say §{++t.hp}
			§ t.hp--
		""",
		"say start", "say set 7", "say set 8",
		"say get", "say set 81", "say get", "say f 810",
		"say set 3", "say set -4", "say -4",
		"say get", "say set 11", "say 10", "say get", "say set 111", "say 111",
		"say get", "say set 1109",
	)

	@Test
	fun `アクセサーを通す代入で、レシーバーを 1 回だけ、値より先に計算する`() = assertCommands(
		"""
			class:
			    var next: Test2 = new Test2("a")
			        set (value):
			            say set §{value.name}
			            § field = value
			fun get(test: Test) -> Test:
			    say receiver
			    return test
			fun create(name: string) -> Test2:
			    say value
			    return new Test2(name)
			val t = new Test()
			§ get(t).next = create("b")
			say §{(get(t).next = create("c")).name}
			§ get(t).next.name += "d"
			say §{t.next.name}
		""",
		"say receiver", "say value", "say set b",
		"say receiver", "say value", "say set c", "say c",
		"say receiver", "say cd",
		others = arrayOf("Test2" to "class:\n    var name: string\n    constructor(name: string):\n        § this.name = name"),
	)

	@Test
	fun `get だけがあるフィールドは、値を保存せず、代入も要らない`() {
		assertCommands(
			"""
				class:
				    var hp: int = 3
				    val isDead: bool
				        get -> hp <= 0
				    val rank: string
				        get:
				            if hp >= 10:
				                return "gold"
				            return "normal"
				    var ignored: int
				        get -> 5
				    var after = "z"
				val t = new Test()
				say §{t.isDead} §{t.rank}
				§ t.hp = 0
				§ t.ignored = 6
				say §{t.isDead} §{t.ignored} §{t.ignored = 8} §{t.after}
			""",
			"say false normal", "say true 5 8 z",
		)
		val files = arrayOf("Test" to "class:\n    val a: int\n        get -> 1\n    val b: string = \"b\"\n        get -> \"§{field}§a\"\n    val c = 1")
		val kit = ScriptTestKit()
		assertEquals(emptyList(), kit.compile(kit.project("lmc/p", *files)).values.single())
		assertEquals(2, kit.vm.findClass("Test")?.fieldSize)
	}

	@Test
	fun `片方だけに処理があるフィールドの、もう片方は保存された値を直接使う`() = assertCommands(
		"""
			class:
			    var a: int = 1
			        get -> field + 100
			    var b: long = 1
			        set (field2):
			            § field += field2
			    var c: int
			        get -> field
			    constructor():
			        § c = 9
			val t = new Test()
			§ t.a = 5
			§ t.b = 5l
			§ t.b += 1l
			say §{t.a} §{t.b} §{t.c}
		""".replace("long = 1\n", "long = 1l\n"),
		"say 105 13 9",
	)

	@Test
	fun `field は、get と set の中でだけ特別な意味を持つ`() {
		assertCommands(
			"""
				const field = 1
				class:
				    var a: int = 2
				        get:
				            val x = field
				            val field = 3
				            return x * 10 + field
				        set (field):
				            say §field
				    fun f():
				        say §field
				say §{new Test().a}
				§ new Test().f()
				§ new Test().a = 6
				say §field
			""",
			"say 23", "say 1", "say 6", "say 1",
		)
		assertErrors(
			"class:\n    val a: int = 1\n        get:\n            § field = 2\n            return field\n    fun f():\n        § field",
			error(4, ErrorKind.READ_ONLY_VARIABLE, "a"), error(7, ErrorKind.UNKNOWN_VARIABLE, "field"),
		)
	}

	@Test
	fun `get と set の間違いを、エラーにする`() {
		assertErrors(
			"""
				class:
				    val a: int = 1
				        set (value):
				            § field = value
				    var b: int = 1
				        get private -> field
				        get -> 2
				        set open (value):
				            pass
				    var c: int = 1
				        get -> "c"
				        set (value):
				            return value
				    var d: int = 1
				        get:
				            pass
				    var e: int = 1
				        say a
				        set (value):
				            § value = 1
				    val f: int = 1
				        get -> g
				    val h: int
				        set private
			""",
			error(3, ErrorKind.INVALID_ACCESSOR, "set"),
			error(4, ErrorKind.READ_ONLY_VARIABLE, "a"),
			error(6, ErrorKind.MISPLACED_MODIFIER, "private", "get"),
			error(7, ErrorKind.INVALID_ACCESSOR, "get"),
			error(8, ErrorKind.MISPLACED_MODIFIER, "open", "set"),
			error(11, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error(13, ErrorKind.WRONG_RETURN_COUNT, "c", "0", "1"),
			error(15, ErrorKind.MISSING_RETURN, "d"),
			error(18, ErrorKind.INVALID_CLASS_LINE),
			error(20, ErrorKind.PARAMETER_ASSIGNMENT, "value"),
			error(22, ErrorKind.UNKNOWN_VARIABLE, "g"),
			error(23, ErrorKind.MISSING_FIELD_VALUE, "h"),
			error(24, ErrorKind.INVALID_ACCESSOR, "set"),
		)
		val lines = mapOf(
			"get" to error(3, ErrorKind.MISSING_BLOCK_COLON),
			"get:" to error(3, ErrorKind.EMPTY_BLOCK),
			"get ->" to error(3, ErrorKind.UNEXPECTED_END),
			"get(): " to error(3, ErrorKind.UNEXPECTED_TOKEN, "("),
			"get -> 1 2" to error(3, ErrorKind.UNEXPECTED_TOKEN, "2"),
			"set:" to error(3, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"set" to error(3, ErrorKind.UNEXPECTED_END),
			"set (value)" to error(3, ErrorKind.MISSING_BLOCK_COLON),
			"set (value: int):" to error(3, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"set (if):" to error(3, ErrorKind.INVALID_NAME, "if"),
			"set private public" to error(3, ErrorKind.CONFLICTING_MODIFIERS, "private", "public"),
			"get -> when 1:\n            case 1 -> 2" to error(3, ErrorKind.MISSING_ELSE_VALUE, "when", "else"),
		)
		for ((line, expected) in lines) {
			assertErrors("class:\n    var a: int = 1\n        $line\n    val b = 1\n§ new Test().a = new Test().b", expected)
		}
	}

	@Test
	fun `set の行に構文の間違いがあっても、引数を使う場所にエラーを追加しない`() {
		val lines = mapOf(
			"set (value)" to error(3, ErrorKind.MISSING_BLOCK_COLON),
			"set (value: int):" to error(3, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"set (int value):" to error(3, ErrorKind.INVALID_NAME, "int"),
			"set (value int):" to error(3, ErrorKind.UNEXPECTED_TOKEN, "int"),
			"set (value, value):" to error(3, ErrorKind.UNEXPECTED_TOKEN, ","),
			"set (value): )" to error(3, ErrorKind.BLOCK_ON_SAME_LINE),
		)
		for ((line, expected) in lines) {
			assertErrors("class:\n    var a: int = 1\n        $line\n            § field = value\n            say §{value}", expected)
		}
	}

	@Test
	fun `値が揃う前に get か set を通る読み書きを、エラーにする`() {
		fun source(body: String) = """
			class:
			    var a: int
			    var b: int = 1
			        get -> a
			        set (value):
			            § field = a
			    constructor():
			BODY
		""".trimIndent().replace("BODY", body.prependIndent("        "))
		for (use in listOf("say §b", "§ b = 1", "§ this.b = 1", "§ this.b += 1")) {
			assertErrors(source("$use\n§ a = 1"), error(8, ErrorKind.USE_BEFORE_ASSIGNED, "b", "a"))
			assertErrors(source("§ a = 1\n$use"))
		}
		// 初期値の無いフィールドに処理のある `set` を付けると、最初の値を入れられない。
		assertErrors(
			"class:\n    var a: int\n        set (value):\n            § field = value\n    constructor():\n        § a = 1",
			error(6, ErrorKind.USE_BEFORE_ASSIGNED, "a", "a"),
		)
		// 値を保存しない `val` には、代入できない。
		assertErrors(
			"class:\n    val a: int\n        get -> 1\n    constructor():\n        § a = 1",
			error(5, ErrorKind.READ_ONLY_VARIABLE, "a"),
		)
	}

	@Test
	fun `get と set の中の例外を、書かれているファイルの行で報告する`() {
		val foo = """
			class:
			    var a: int = 1
			        get:
			            say a
			            return 1 / 0
			        set (value):
			            § field = 1 / value
			    val b: int
			        get -> 1 / 0
		""".trimIndent()
		for ((use, line) in mapOf("say §{foo.a}" to 5, "§ foo.a = 0" to 7, "val x = foo.b" to 9)) {
			val kit = ScriptTestKit()
			assertEquals(emptyList(), kit.compile(kit.project("lmc/p", "User" to "val foo = new Foo()\n$use", "Foo" to foo)).values.single())
			kit.vm.confirm()

			val exception = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic("User", "main()I") }

			assertEquals(ScriptError("ArithmeticException", "division by zero", "lmc/p/Foo.lmc", line), kit.compiler.describe(exception))
		}
	}

	@Test
	fun `大きすぎる get と set を、その行のエラーにする`() {
		val large = List(11_000) { "            say a\n" }.joinToString("")
		assertErrors(
			"class:\n    var a: int = 1\n        set (value):\n$large        get:\n${large}            return 1\n    fun f():\n        pass",
			error(3, ErrorKind.FUNCTION_TOO_LARGE, "a"), error(11_004, ErrorKind.FUNCTION_TOO_LARGE, "a"),
		)
	}

	/** 2 行目に [field]、3 行目にコンストラクターのあるクラス。コンストラクターの中身は 4 行目から始まる。 */
	private fun withConstructor(field: String, body: String) =
		"class:\n    $field\n    constructor(flag: bool):\n${body.prependIndent("        ")}"
}

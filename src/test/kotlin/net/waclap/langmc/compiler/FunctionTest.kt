// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class FunctionTest {
	@Test
	fun `関数を呼び出し、引数を渡して戻り値を受け取る`() {
		val kit = run(
			"""
			fun greet(name: string, count: int):
			    say hello §name §count

			fun add(a: int, b: int) -> int:
			    return a + b

			fun announce():
			    say announce

			say first
			§ greet("Steve", add(1, 2))
			§ announce()
			val x = add(add(1, 2), 3) * 2
			say §x §{add(x, 1)}
			""",
		)

		assertEquals(listOf("say first", "say hello Steve 3", "say announce", "say 12 13"), kit.commands)
	}

	@Test
	fun `定義より前の行、ほかの関数、自分自身から呼び出す`() {
		assertPrinted(
			"""
			§ print(factorial(5))
			§ print(isEven(7))
			§ print(area(2))

			fun factorial(n: int) -> int:
			    if n <= 1:
			        return 1
			    return n * factorial(n - 1)

			fun isEven(n: int) -> bool:
			    return n == 0 || isOdd(n - 1)

			fun isOdd(n: int) -> bool:
			    return n != 0 && isEven(n - 1)

			fun area(r: int) -> double:
			    val scale = SCALE * 2
			    return r * r * scale * PI

			const PI = 3.0d
			const SCALE = 5
			""",
			"120", "false", "120.0",
		)
	}

	@Test
	fun `型の違う引数を混ぜても、書いた順に受け取る`() {
		assertPrinted(
			"""
			fun join(a: int, b: long, c: string, d: double, e: string, f: bool, g: long, h: char, i: byte, j: short, k: float) -> string:
			    return "§a §b §c §d §e §f §g §h §i §j §k"

			§ print("<" + join(1, 2l, "c", 4, "e", true, 7l, 'h', 9b, 10s, 0.5) + ">")
			""",
			"<1 2 c 4.0 e true 7 h 9 10 0.5>",
		)
	}

	@Test
	fun `すべての型の値を返す`() {
		val values = mapOf(
			"bool" to ("true" to "true"), "char" to ("'a'" to "a"), "byte" to ("-1b" to "-1"), "short" to ("2s" to "2"),
			"int" to ("3" to "3"), "long" to ("4l" to "4"), "float" to ("5" to "5.0"), "double" to ("0.1" to "0.1"),
			"string" to ("\"s\"" to "s"),
		)
		for ((type, value) in values) {
			assertPrinted("fun f(x: $type) -> $type:\n    return x\nval y: $type = f(${value.first})\n§ print(y)", value.second)
			assertPrinted("fun f() -> $type:\n    return ${value.first}\n§ print(f())", value.second)
		}
	}

	@Test
	fun `引数と戻り値を自動変換し、リテラルを必要な型で読む`() {
		assertPrinted(
			"""
			fun f(x: double) -> double:
			    return x
			fun g(x: int) -> double:
			    return x
			fun h(c: bool) -> double:
			    return c ? 0.1 : 1
			fun w(n: int) -> double:
			    return when n:
			        case 1 -> 0.1
			        else -> -1
			val i = 3
			§ print("§{f(0.1)} §{f(i)} §{f(0.5f)} §{g(i)} §{h(true)} §{h(false)} §{w(1)} §{w(2)}")
			""",
			"0.1 3.0 0.5 3.0 0.1 1.0 0.1 -1.0",
		)
	}

	@Test
	fun `引数と戻り値で、int から float と double、float から double だけを自動で変換する`() {
		val values = mapOf(
			"bool" to "true", "char" to "'a'", "byte" to "1b", "short" to "1s", "int" to "16777217",
			"long" to "1l", "float" to "0.1", "double" to "0.1d", "string" to "\"1\"",
		)
		val converted = mapOf(
			("int" to "float") to "16777216.0", ("int" to "double") to "16777217.0", ("float" to "double") to "0.10000000149011612",
		)
		for ((from, value) in values) {
			for (to in values.keys) {
				val source = "fun f(x: $to) -> $to:\n    return x\nfun g(x: $from) -> $to:\n    return x\nval v = $value\n§ print(f(v))\n§ print(g(v))"
				val text = converted[from to to]
				if (text != null) {
					assertPrinted(source, text, text)
				} else if (from != to) {
					val expected = error(4, ErrorKind.TYPE_MISMATCH, to, from)
					assertErrors(source, expected, expected.copy(line = 6))
				}
			}
		}
	}

	@Test
	fun `計算の途中で呼び出しても、先に計算した値を失わない`() {
		assertPrinted(
			"""
			fun i(x: int) -> int:
			    val y = x * 2
			    § run("fail")
			    return y
			fun l(x: long) -> long:
			    val y = x * 2l
			    return y + (long) i(1)
			fun t(x: string) -> string:
			    val y = x + "!"
			    return "§{l(1l)}" + y
			§ print(100 - i(1) * i(i(2)))
			§ print(100l - l(1l) * l(l(2l)))
			§ print("a" + t("b" + t("c")) + "d")
			§ print("§{1} §{2l} §{"x"} §{i(3)} §{l(3l)} §{t("z")} §{4} §{5l}")
			§ print(1.5d + (double) l(1l) * i(2) > 3 && t("") == "4!")
			""",
			"84", "44", "a4b4c!!d", "1 2 x 6 8 4z! 4 5", "true",
		)
	}

	@Test
	fun `再帰呼び出しで、ローカル変数、引数、一時変数を共有しない`() {
		assertPrinted(
			"""
			fun f(n: int, l: long, d: double, t: string) -> string:
			    if n == 0:
			        return ""
			    var i = n * 10
			    var m = l * 10l
			    var e = d * 2
			    var u = t + "§n"
			    val rest = f(n - 1, l + 1l, d + 0.5, u)
			    return "§n §i §l §m §d §e §t §u;" + rest

			fun pick(n: int) -> string:
			    val x = when "§n":
			        case pickNext(n) -> "same"
			        case "1", "2" -> "§n" + pick(n - 1)
			        else -> "end"
			    return x

			fun pickNext(n: int) -> string:
			    return n <= 0 ? "x" : "§{pick(n - 1)}"

			§ print(f(3, 1l, 0.5, "a"))
			§ print(pick(2))
			""",
			"3 30 1 10 0.5 1.0 a a3;2 20 2 20 1.0 2.0 a3 a32;1 10 3 30 1.5 3.0 a32 a321;",
			"21end",
		)
	}

	@Test
	fun `return で関数の残りを実行せずに戻る`() {
		val kit = run(
			"""
			fun find(limit: int) -> int:
			    var i = 0
			    while@a true:
			        while true:
			            § i++
			            when i:
			                case limit:
			                    if true:
			                        return i * 10
			                        say never
			                else:
			                    continue@a
			    say never

			fun check(x: int):
			    if x > 1:
			        say big
			        return
			    say small

			§ print(find(3))
			§ check(1)
			§ check(2)
			say end
			""",
		)

		assertEquals(listOf("30"), kit.printed)
		assertEquals(listOf("say small", "say big", "say end"), kit.commands)
	}

	@Test
	fun `引数を左から順に計算し、必要なときだけ呼び出す`() {
		val kit = run(
			"""
			fun f(name: string) -> bool:
			    say §name
			    return true
			fun g(a: bool, b: bool, c: bool):
			    say g
			§ g(f("a"), f("b") || f("x"), false && f("y"))
			§ f("c") ? f("d") : f("z")
			§ true ? g(true, true, true) : g(f("p"), true, true)
			""",
		)

		assertEquals(listOf("say a", "say b", "say g", "say c", "say d", "say g"), kit.commands)
	}

	@Test
	fun `省略した引数にデフォルト値を使い、名前を指定して渡す`() {
		val kit = run(
			"""
			fun say(message: string, selector: string = "@s"):
			    say §selector §message

			§ say("self")
			§ say("all", "@a")
			§ say(selector = "@a", "hello, everyone")
			§ say("named", selector = "@p")
			§ say(selector = "@r", message = "both")
			§ say(message = "omitted")
			""",
		)

		assertEquals(
			listOf("say @s self", "say @a all", "say @a hello, everyone", "say @p named", "say @r both", "say @s omitted"),
			kit.commands,
		)
	}

	@Test
	fun `名前付きの引数を先に当てはめ、残りを順に当てはめる`() = assertPrinted(
		"""
		fun f(a: int, b: int, c: int = 30, d: int = 40) -> string:
		    return "§a §b §c §d"
		§ print(f(1, 2))
		§ print(f(1, 2, d = 4))
		§ print(f(a = 1, 2, 3))
		§ print(f(2, a = 1, 3))
		§ print(f(1, c = 3, 2, 4))
		§ print(f(d = 4, c = 3, b = 2, a = 1))
		§ print(f(
		    b = 2,
		    // comment
		    a = 1
		))
		""",
		"1 2 30 40", "1 2 30 4", "1 2 3 40", "1 2 3 40", "1 2 3 4", "1 2 3 4", "1 2 30 40",
	)

	@Test
	fun `引数を書かれた順に計算し、デフォルト値はその後に計算する`() {
		val kit = run(
			"""
			fun i(x: int) -> int:
			    say i§x
			    return x
			fun l(x: long) -> long:
			    say l§x
			    return x
			fun d(x: double) -> double:
			    say d§x
			    return x
			fun t(x: string) -> string:
			    say t§x
			    return x
			fun f(a: int, b: long, c: string, d: double = d(0.5), e: string = t("E"), f: bool = i(9) == 9) -> string:
			    return "§a §b §c §d §e §f"

			§ print("<" + f(c = t("C"), i(1), b = l(2l)) + ">")
			say next
			§ print(f(e = t("e"), d = d(4), 1, 2l, t("c")))
			say next
			§ print(f(i(1), l(2l), t("c"), d(1), t("e"), i(0) == 1))
			""",
		)

		assertEquals(listOf("<1 2 C 0.5 E true>", "1 2 c 4.0 e true", "1 2 c 1.0 e false"), kit.printed)
		assertEquals(
			listOf(
				"say tC", "say i1", "say l2", "say d0.5", "say tE", "say i9", "say next",
				"say te", "say d4.0", "say tc", "say i9", "say next",
				"say i1", "say l2", "say tc", "say d1.0", "say te", "say i0",
			),
			kit.commands,
		)
	}

	@Test
	fun `順を入れ替えた引数の中で、変数の変更と呼び出しの入れ子を正しく扱う`() = assertPrinted(
		"""
		fun f(a: int, b: int = 5) -> int:
		    return a * 10 + b
		fun g(n: int, s: string = "s", l: long = 1l) -> string:
		    if n == 0:
		        return ""
		    return g(l = l * 2l, s = s + "§n", n = n - 1) + "§n§s§l;"
		var x = 1
		§ print(f(b = x++, a = x))
		§ print(f(b = x, a = x++))
		§ print(1 + f(b = f(b = 1, a = 2), a = f(b = 3, a = 4)) * 2)
		§ print(100l - (long) f(b = f(1), a = f(b = f(2), 3)))
		§ print("<§{1l}§{"a"}§{g(l = 3l, s = "x", n = 3)}§{2l}>")
		val y: int
		§ print(f(b = (y = 3), a = y))
		§ print(f(b = 1, a = (x = 7)))
		""",
		"21", "22", "903", "-465", "<1a1x3212;2x36;3x3;2>", "33", "71",
	)

	@Test
	fun `何度呼び出しても、入れ替えた引数とデフォルト値をスタックに残さない`() {
		val types = mapOf("int" to "1", "long" to "1l", "double" to "1.5d", "string" to "\"a\"", "bool" to "true")
		for ((type, value) in types) {
			val source = "fun v() -> $type:\n    return $value\nfun f(a: $type, b: $type, c: $type = v()):\n    pass\n" +
				"var i = 0\nwhile i < 1100:\n    § f(b = v(), a = v())\n    § i++\n§ print(i)"
			assertEquals(listOf("1100"), run(source).printed, type)
		}
	}

	@Test
	fun `デフォルト値を、省略した呼び出しのたびに計算する`() {
		val kit = run(
			"""
			§ print(f())
			fun f(a: int = next(), b: double = SCALE, c: float = 1, d: string = "§SCALE §{next(2)}", e: int = SCALE > 1 ? 7 : next()) -> string:
			    val x = a
			    return "§x §b §c §d §e"
			fun next(x: int = 5) -> int:
			    § run("next §x")
			    return x
			const SCALE = 2
			§ print(f(1, d = ""))
			§ print(f(1, 0.1, 2, "d", 3))
			""",
		)

		assertEquals(listOf("5 2.0 1.0 2 2 7", "1 2.0 1.0  7", "1 0.1 2.0 d 3"), kit.printed)
		assertEquals(listOf("next 5", "next 2"), kit.commands)
	}

	@Test
	fun `すべての型のデフォルト値を、引数の型の値として読む`() {
		val values = mapOf(
			"bool" to ("true" to "true"), "char" to ("'a'" to "a"), "byte" to ("-1b" to "-1"), "short" to ("2s" to "2"),
			"int" to ("-3" to "-3"), "long" to ("4l" to "4"), "float" to ("5" to "5.0"), "double" to ("0.1" to "0.1"),
			"string" to ("\"s\"" to "s"),
		)
		for ((type, value) in values) {
			assertPrinted("fun f(a: int, x: $type = ${value.first}):\n    § print(x)\n§ f(1)", value.second)
		}
	}

	@Test
	fun `デフォルト値の中で、同じ関数を呼び出す`() {
		assertPrinted("fun f(n: int = f(1)) -> int:\n    return n + 1\n§ print(f())", "3")
		val endless = mapOf(
			"fun f(a: int = f()) -> int:\n    return a\nsay a\n§ f()" to 1,
			"say a\nfun f(a: int = g() + g()) -> int:\n    return a\nfun g(a: int = f() + f()) -> int:\n    return a\n§ f()" to null,
		)
		for ((source, line) in endless) {
			val kit = ScriptTestKit()
			kit.load(source.withDollars())
			val error = kit.runError()
			assertEquals("StackOverflowException", error.kind)
			if (line != null) assertEquals(line, error.line)
		}
	}

	@Test
	fun `デフォルト値を使うデフォルト値が続いても、短い時間でコンパイルする`() {
		val functions = (1..60).joinToString("\n") { "fun f$it(a: int = f${it - 1}() + f${it - 1}()) -> int:\n    return a" }
		assertCompiles("fun f0() -> int:\n    return 1\n$functions\n§ f60()")
	}

	@Test
	fun `デフォルト値の中で起きた例外と警告に、デフォルト値の行を付ける`() {
		val kit = ScriptTestKit()
		kit.load(
			"say a\nfun f(\n    a: int = run(\"invalid\"),\n    b: int = 1 / a0()\n):\n    say f\nfun a0() -> int:\n    return 0\nsay §{g()}\nfun g() -> int:\n    § f()\n    return 1"
				.withDollars(),
		)

		assertEquals(ScriptError("ArithmeticException", "division by zero", "Test.lmc", 4), kit.runError())
		assertEquals(listOf(Warning("Test.lmc", 3, "unknown command: invalid")), kit.warnings)
		assertEquals(listOf("say a", "invalid"), kit.commands)
	}

	@Test
	fun `引数の計算で起きた例外に、その引数の行を付ける`() {
		val kit = ScriptTestKit()
		kit.load("fun f(a: int, b: int):\n    pass\nvar x = 0\n§ f(\n    b = x,\n    a = 1 / x\n)".withDollars())

		assertEquals(6, kit.runError().line)
	}

	@Test
	fun `デフォルト値の無い引数を、デフォルト値のある引数の後に書くと、エラーにする`() = assertErrors(
		"fun f(\n    a: int = 1,\n    b: int,\n    c: int):\n    return b\n§ f(1)\n§ f(b = 1, x = 2)",
		error(3, ErrorKind.MISSING_DEFAULT_VALUE, "b"),
		error(5, ErrorKind.WRONG_RETURN_COUNT, "f", "0", "1"),
	)

	@Test
	fun `デフォルト値の間違いを、呼び出しの数によらず 1 回だけ、定義の行のエラーにする`() {
		val errors = mapOf(
			"int = \"a\"" to error(2, ErrorKind.TYPE_MISMATCH, "int", "string"),
			"int = 9999999999" to error(2, ErrorKind.NUMBER_OUT_OF_RANGE, "9999999999", "int"),
			"int = p" to error(2, ErrorKind.PARAMETER_IN_DEFAULT_VALUE, "p"),
			"int = a" to error(2, ErrorKind.PARAMETER_IN_DEFAULT_VALUE, "a"),
			"int = q" to error(2, ErrorKind.PARAMETER_IN_DEFAULT_VALUE, "q"),
			"int = (p = 1)" to error(2, ErrorKind.PARAMETER_IN_DEFAULT_VALUE, "p"),
			"int = p++" to error(2, ErrorKind.PARAMETER_IN_DEFAULT_VALUE, "p"),
			"int = top" to error(2, ErrorKind.TOP_LEVEL_VARIABLE, "top"),
			"int = local" to error(2, ErrorKind.UNKNOWN_VARIABLE, "local"),
			"int = (C = 1)" to error(2, ErrorKind.CONSTANT_ASSIGNMENT, "C"),
			"int = missing()" to error(2, ErrorKind.UNKNOWN_FUNCTION, "missing"),
			"int = nothing()" to error(2, ErrorKind.NO_RETURN_VALUE),
			"int = f()" to error(2, ErrorKind.MISSING_ARGUMENT, "f", "p"),
			"int = " to error(2, ErrorKind.UNEXPECTED_TOKEN, ","),
			"int = 1 2" to error(2, ErrorKind.UNEXPECTED_TOKEN, "2"),
			"int = when 1:" to error(2, ErrorKind.WHEN_NOT_AT_LINE_END),
			"int = C[0]" to error(2, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			"int? = null" to error(2, ErrorKind.UNSUPPORTED_SYNTAX, "null"),
			"int? = 1" to error(2, ErrorKind.UNSUPPORTED_SYNTAX, "?"),
			"Player = 1" to error(2, ErrorKind.UNKNOWN_CLASS, "Player"),
		)
		for ((default, expected) in errors) {
			assertErrors(
				"fun f(p: int,\n    a: $default, q: int = 1) -> int:\n    val local = a + q\n    return local\n" +
					"fun nothing():\n    pass\nval top = 1\nconst C = 1\n§ f(1)\n§ f(1)\n§ f(1, q = 2)\nval x: int = f(1, 2)",
				expected,
			)
		}
	}

	@Test
	fun `引数の過不足、存在しない名前、重複した指定を、その引数の行のエラーにする`() = assertErrors(
		"""
		fun f(a: int, b: string, c: int = 1) -> int:
		    return a
		§ f(c = 1)
		§ f(1,
		    "a",
		    2,
		    3)
		§ f(
		    1,
		    x = 2,
		    y = 3)
		§ f(1, "a",
		    c = 2,
		    c = 3)
		§ f(1, "a", a = 2,
		    3)
		§ f(b = "a",
		    c = "c",
		    a = 1l)
		§ f(d = missing(),
		    1, "a")
		const C = f(b = "a", a = 1)
		var z = 1
		§ f(z = 2, 1, "a")
		§ f((z = 2), "a")
		§ missing(a = q)
		val u: int
		§ f(b = "§u", a = (u = 1))
		""".trimIndent(),
		error(3, ErrorKind.MISSING_ARGUMENT, "f", "a, b"),
		error(7, ErrorKind.TOO_MANY_ARGUMENTS, "f", "3", "4"),
		error(10, ErrorKind.UNKNOWN_ARGUMENT, "f", "x"),
		error(11, ErrorKind.UNKNOWN_ARGUMENT, "f", "y"),
		error(14, ErrorKind.DUPLICATE_ARGUMENT, "f", "c"),
		error(16, ErrorKind.TOO_MANY_ARGUMENTS, "f", "3", "4"),
		error(18, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(19, ErrorKind.TYPE_MISMATCH, "int", "long"),
		error(20, ErrorKind.UNKNOWN_ARGUMENT, "f", "d"),
		error(20, ErrorKind.UNKNOWN_FUNCTION, "missing"),
		error(22, ErrorKind.NOT_CONSTANT),
		error(24, ErrorKind.UNKNOWN_ARGUMENT, "f", "z"),
		error(26, ErrorKind.UNKNOWN_VARIABLE, "q"),
		error(26, ErrorKind.UNKNOWN_FUNCTION, "missing"),
		error(28, ErrorKind.UNASSIGNED_VARIABLE, "u"),
	)

	@Test
	fun `名前付き引数の書き方の間違いをエラーにする`() {
		val errors = mapOf(
			"f(a = )" to error(3, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"f(if = 1)" to error(3, ErrorKind.INVALID_NAME, "if"),
			"f(_ = 1)" to error(3, ErrorKind.INVALID_NAME, "_"),
			"f(1 = 1)" to error(3, ErrorKind.INVALID_ASSIGNMENT_TARGET, "="),
			"f(a = 1 b = 2)" to error(3, ErrorKind.UNEXPECTED_TOKEN, "b"),
			"f(a = 1, )" to error(3, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"f(a = " to error(3, ErrorKind.UNCLOSED_BRACKET, "("),
		)
		for ((call, expected) in errors) assertErrors("fun f(a: int, b: int = 1):\n    pass\n§ $call", expected)
	}

	@Test
	fun `デフォルト値の型が引数の型に変換できないと、エラーにする`() = assertErrors(
		"fun f(a: byte = 1,\n  b: float = 0.1d):\n    pass\n§ f()\n§ f(1b)",
		error(1, ErrorKind.TYPE_MISMATCH, "byte", "int"),
		error(2, ErrorKind.TYPE_MISMATCH, "float", "double"),
	)

	@Test
	fun `引数の名前が重複した関数の呼び出しには、エラーを追加しない`() =
		assertErrors("fun f(a: int, a: int = 1):\n    pass\n§ f(a = 1)", error(1, ErrorKind.DUPLICATE_VARIABLE, "a"))

	@Test
	fun `何度呼び出しても、捨てた戻り値や例外を捕まえる範囲を残さない`() {
		val types = mapOf("int" to "1", "long" to "1l", "double" to "1.5d", "string" to "\"a\"", "bool" to "true")
		for ((type, value) in types) {
			val kit = run(
				"fun f(x: $type) -> $type:\n    while true:\n        when 1:\n            case 1:\n                fail\n" +
					"                return x\nvar i = 0\nwhile i < 1100:\n    § f($value)\n    § i++\n§ print(i)",
			)
			assertEquals(listOf("1100"), kit.printed, type)
		}
		assertEquals(listOf("1100"), run("fun f():\n    return\nvar i = 0\nwhile i < 1100:\n    § f()\n    § i++\n§ print(i)").printed)
	}

	@Test
	fun `関数の中で起きた例外の行を返し、呼び出し元のコマンド行の警告にしない`() {
		val function = "fun f(x: int) -> int:\n    say f\n    val y = (1 /\n        x)\n    return y\n"
		val sources = mapOf(
			"${function}say §{f(0)}\nsay last" to 3,
			"$function§ run(\"say §{f(0)}\")\nsay last" to 3,
			"say §{g()}\nsay last\nfun g() -> int:\n    say g\n    return f(0)\n$function" to 8,
			"fun g(x: int) -> int:\n    say g\n    return x\nsay §{g(1 / 0)}\nsay last" to 4,
		)
		for ((source, line) in sources) {
			val kit = ScriptTestKit()
			kit.load(source.withDollars())
			assertEquals(ScriptError("ArithmeticException", "division by zero", "Test.lmc", line), kit.runError(), source)
			assertEquals(emptyList(), kit.warnings, source)
			assertEquals(false, "say last" in kit.commands, source)
		}
	}

	@Test
	fun `関数から戻った後の例外と、関数の中のコマンドの警告に、正しい行を付ける`() {
		val kit = ScriptTestKit()
		kit.load("fun f() -> int:\n    invalid\n    return 0\n§ print(1 +\n1 /\nf())".withDollars())

		assertEquals(5, kit.runError().line)
		assertEquals(listOf(Warning("Test.lmc", 2, "unknown command: invalid")), kit.warnings)
	}

	@Test
	fun `終わらない再帰を、関数の行の例外で止める`() {
		for (parameter in listOf("int" to "1", "string" to "\"a\"", "long" to "1l")) {
			val kit = ScriptTestKit()
			val (type, value) = parameter
			kit.load("say a\nfun f(x: $type):\n    § f(x)\n§ f($value)".withDollars())

			val error = kit.runError()
			assertEquals(listOf("StackOverflowException", "Test.lmc", 3), listOf(error.kind, error.path, error.line))
		}
	}

	@Test
	fun `トップレベルの定数は、関数からは定義の順によらず使える`() {
		assertPrinted(
			"§ print(f())\nfun f() -> string:\n    const C = A + 1\n    return \"§A §B §C\"\nconst A = 1\nconst B = \"b§A\"\n§ print(A)",
			"1 b1 2", "1",
		)
		assertErrors(
			"§ print(A)\nconst B = A\nconst A = 1\nfun f():\n    say §A §B",
			error(1, ErrorKind.UNKNOWN_VARIABLE, "A"), error(2, ErrorKind.UNKNOWN_VARIABLE, "A"),
		)
		assertErrors(
			"if true:\n    const A = 1\n    val x = 1\nfun f():\n    say §A\n    say §x",
			error(5, ErrorKind.UNKNOWN_VARIABLE, "A"), error(6, ErrorKind.UNKNOWN_VARIABLE, "x"),
		)
	}

	@Test
	fun `間違いのある定数を関数で使っても、エラーは 1 件だけにする`() {
		val constants = mapOf(
			"const A = 1 / 0" to error(1, ErrorKind.DIVISION_BY_ZERO),
			"const A = 1 2" to error(1, ErrorKind.UNEXPECTED_TOKEN, "2"),
			"const A: byte = 1" to error(1, ErrorKind.TYPE_MISMATCH, "byte", "int"),
		)
		for ((constant, expected) in constants) {
			assertErrors("$constant\nfun f() -> int:\n    say §A\n    return A\nfun g():\n    § f() + A", expected)
		}
	}

	@Test
	fun `関数の中からトップレベルの変数を使うと、エラーにする`() = assertErrors(
		"val a = 1\nvar b = 2\nfun f() -> int:\n    say §a\n    § b = 3\n    § b++\n    § b += c\n    return a\nval c = 1",
		error(4, ErrorKind.TOP_LEVEL_VARIABLE, "a"),
		error(5, ErrorKind.TOP_LEVEL_VARIABLE, "b"),
		error(6, ErrorKind.TOP_LEVEL_VARIABLE, "b"),
		error(7, ErrorKind.TOP_LEVEL_VARIABLE, "b"),
		error(7, ErrorKind.TOP_LEVEL_VARIABLE, "c"),
		error(8, ErrorKind.TOP_LEVEL_VARIABLE, "a"),
	)

	@Test
	fun `名前の重なりを、使える範囲で判定する`() {
		assertPrinted(
			"""
			val x = 1
			val f = 2
			fun f(x: int) -> int:
			    val y = x + 1
			    val f = y
			    return f
			fun y(a: int) -> int:
			    val x = a
			    return x
			§ print("§{f(x)} §f §{y(5)}")
			""",
			"2 2 5",
		)
		assertErrors(
			"fun f(a: int, a: string, C: int):\n    val a = 1\n    if true:\n        val b = 1\n    val b = 2\n    const D = 1\nconst C = 1\nconst D = 2",
			error(1, ErrorKind.DUPLICATE_VARIABLE, "a"),
			error(1, ErrorKind.DUPLICATE_VARIABLE, "C"),
			error(2, ErrorKind.DUPLICATE_VARIABLE, "a"),
			error(6, ErrorKind.DUPLICATE_VARIABLE, "D"),
		)
	}

	@Test
	fun `引数に代入すると、エラーにする`() = assertErrors(
		"fun f(a: int):\n    § a = 1\n    § a += 1\n    § --a",
		error(2, ErrorKind.PARAMETER_ASSIGNMENT, "a"),
		error(3, ErrorKind.PARAMETER_ASSIGNMENT, "a"),
		error(4, ErrorKind.PARAMETER_ASSIGNMENT, "a"),
	)

	@Test
	fun `関数の中でも、値が入っていない変数の使用をエラーにする`() = assertErrors(
		"fun f(c: bool) -> int:\n    val x: int\n    if c:\n        § x = 1\n    else:\n        return 0\n    val y: int\n    return x + y",
		error(8, ErrorKind.UNASSIGNED_VARIABLE, "y"),
	)

	@Test
	fun `値を返さずに終わる可能性のある関数を、定義の行のエラーにする`() {
		val missing = listOf(
			"pass",
			"if x:\n        return 1",
			"while x:\n        return 1",
			"while true:\n        if x:\n            break\n        return 1",
			"when 1:\n        case 1:\n            return 1",
			"when 1:\n        case 1:\n            pass\n        else:\n            return 1",
		)
		for (body in missing) assertErrors("say a\nfun f(x: bool) -> int:\n    $body", error(2, ErrorKind.MISSING_RETURN, "f"))

		val complete = listOf(
			"return 1\n    say a",
			"if x:\n        return 1\n    else:\n        return 2",
			"while true:\n        if x:\n            return 1",
			"when 1:\n        case 1:\n            return 1\n        else:\n            while true:\n                pass",
		)
		for (body in complete) assertCompiles("fun f(x: bool) -> int:\n    $body")
	}

	@Test
	fun `本文に構文エラーがあれば、値を返さない可能性を報告しない`() {
		assertErrors("fun f() -> int:\n    return 1 2", error(2, ErrorKind.UNEXPECTED_TOKEN, "2"))
		assertErrors("fun f() -> int:", error(1, ErrorKind.EMPTY_BLOCK))
		assertErrors("fun f() -> int:\n    while tru:\n        return 1", error(2, ErrorKind.UNKNOWN_VARIABLE, "tru"))
		assertErrors(
			"fun f() -> int:\n    return 1 2\nfun g() -> int:\n    pass\nval x: int\n§ print(x)",
			error(2, ErrorKind.UNEXPECTED_TOKEN, "2"),
			error(3, ErrorKind.MISSING_RETURN, "g"),
			error(6, ErrorKind.UNASSIGNED_VARIABLE, "x"),
		)
	}

	@Test
	fun `複数の戻り値を順に受け取り、下線の値だけを捨てる`() {
		val kit = run(
			"""
			fun healthInfo(name: string) -> int, double, string:
			    say §name
			    return 1, 0.5, name + "!"

			val a, b, c = healthInfo("a")
			var d, _, e = healthInfo("b")
			§ d += 1
			val _, f, _ = healthInfo("c")
			val _, _, _ = healthInfo("d")
			§ healthInfo("e")
			§ print("§a §b §c §d §e §f")
			""",
		)

		assertEquals(listOf("1 0.5 a! 2 b! 0.5"), kit.printed)
		assertEquals(listOf("say a", "say b", "say c", "say d", "say e"), kit.commands)
	}

	@Test
	fun `すべての型の組み合わせで、戻り値を正しい順に受け取る`() {
		val values = listOf(
			Triple("bool", "true", "true"), Triple("char", "'a'", "a"), Triple("byte", "-1b", "-1"), Triple("short", "2s", "2"),
			Triple("int", "3", "3"), Triple("long", "4l", "4"), Triple("float", "5", "5.0"), Triple("double", "0.1", "0.1"),
			Triple("string", "\"s\"", "s"),
		)
		for (first in values) {
			for (second in values) {
				val (type, value, text) = first
				val (otherType, otherValue, otherText) = second
				assertPrinted(
					"fun f() -> $type, $otherType, $type, $otherType:\n    return $value, $otherValue, $value, $otherValue\n" +
						"val a, b, c, d = f()\nval x, _, _, y = f()\nval _, z, w, _ = f()\n§ print(\"§a §b §c §d §x §y §z §w\")",
					"$text $otherText $text $otherText $text $otherText $otherText $text",
				)
			}
		}
		assertPrinted(
			"""
			fun f(a: int, b: long, c: string) -> int, long, string, int, long, string, double, bool:
			    return a, b, c, a + 1, b + 1l, c + "2", 0.5, a == 1
			val a, b, c, d, e, f, g, h = f(1, 10l, "s")
			val _, i, _, j, _, k, _, l = f(5, 50l, "t")
			§ print("§a §b §c §d §e §f §g §h §i §j §k §l")
			""",
			"1 10 s 2 11 s2 0.5 true 50 6 t2 false",
		)
	}

	@Test
	fun `複数の戻り値を、書かれた順に計算し、それぞれの型の値にする`() {
		val kit = run(
			"""
			fun i(x: int) -> int:
			    say i§x
			    § run("fail")
			    return x
			fun f(x: int) -> double, float, int, double, string:
			    return i(x), 1, i(2), 0.1, when x:
			        case 1 -> "one"
			        else -> "other"
			val a, b, c, d, e = (f(1))
			§ print("§a §b §c §d §e")
			""",
		)

		assertEquals(listOf("1.0 1.0 2 0.1 one"), kit.printed)
		assertEquals(listOf("say i1", "fail", "say i2", "fail"), kit.commands)
	}

	@Test
	fun `複数の戻り値を、分岐、再帰、入れ替えた引数、省略した引数と組み合わせる`() = assertPrinted(
		"""
		fun divide(a: int, b: int = 3) -> int, int:
		    if b == 0:
		        return 0, 0
		    else:
		        return a / b, a % b
		fun fibonacci(n: int) -> long, long, string:
		    if n == 0:
		        return 0l, 1l, ""
		    val a, b, s = fibonacci(n - 1)
		    return b, a + b, s + n
		var i = 7
		val q, r = divide(b = i--, a = i * 5)
		val q2, r2 = divide(10)
		while i < 8:
		    val x, y = divide(b = 2, a = i)
		    § i += 1
		    § print("§x §y")
		val _, f, s = fibonacci(9)
		§ print("§q §r §q2 §r2 §f §s")
		""".replace("s + n", "s + \"§n\""),
		"3 0", "3 1", "4 2 3 1 55 123456789",
	)

	@Test
	fun `何度呼び出しても、受け取らなかった戻り値をスタックに残さない`() {
		val values = mapOf("int" to "1", "long" to "1l", "double" to "1.5d", "string" to "\"a\"", "bool" to "true")
		for ((type, value) in values) {
			for (call in listOf("§ f(1)", "§ f(b = i, a = i)", "val _, _, _ = f(1)", "val x, _, _ = f(1)", "val _, _, x = f(1)")) {
				val source = "fun f(a: int, b: int = 2) -> $type, int, $type:\n    return $value, a, $value\nvar i = 0\n" +
					"while i < 1100:\n    $call\n    § i++\n§ print(i)"
				assertEquals(listOf("1100"), run(source).printed, source)
			}
		}
	}

	@Test
	fun `複数の戻り値の計算で起きた例外に、起きた行を付ける`() {
		val function = "fun f(a: int) -> string, int:\n    return \"a\", 1 / a\n"
		val sources = mapOf(
			"${function}val x, y = f(0)" to 2,
			"${function}val x, y = f(\n1 / 0)" to 4,
			"${function}val x, y = f(1)\nval z = y / 0" to 4,
			"${function}fun g() -> int, int:\n    return (1 +\n        1), (2 /\n        0)\n§ g()" to 5,
		)
		for ((source, line) in sources) {
			val kit = ScriptTestKit()
			kit.load(source.withDollars())
			assertEquals(ScriptError("ArithmeticException", "division by zero", "Test.lmc", line), kit.runError(), source)
		}
	}

	@Test
	fun `複数の戻り値の数と型の間違いをエラーにする`() = assertErrors(
		"""
		fun f(x: bool) -> int, double:
		    if x:
		        return
		    elif x:
		        return 1
		    elif x:
		        return 1, 2, 3
		    elif x:
		        return 9999999999, "a", nothing()
		    elif x:
		        return "a", 1
		    elif x:
		        return 1, "a"
		    elif x:
		        return 1, nothing()
		    elif x:
		        return f(x)
		    elif x:
		        return f(x), 1
		    return 1l, false
		fun nothing():
		    return 1, 2
		fun single() -> int:
		    if true:
		        return f(true)
		    return 1, 2
		fun missing(x: bool) -> int, int:
		    if x:
		        return 1, 2
		""".trimIndent(),
		error(3, ErrorKind.WRONG_RETURN_COUNT, "f", "2", "0"),
		error(5, ErrorKind.WRONG_RETURN_COUNT, "f", "2", "1"),
		error(7, ErrorKind.WRONG_RETURN_COUNT, "f", "2", "3"),
		error(9, ErrorKind.WRONG_RETURN_COUNT, "f", "2", "3"),
		error(11, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(13, ErrorKind.TYPE_MISMATCH, "double", "string"),
		error(15, ErrorKind.NO_RETURN_VALUE),
		error(17, ErrorKind.MULTIPLE_RETURN_VALUES, "2"),
		error(19, ErrorKind.MULTIPLE_RETURN_VALUES, "2"),
		error(20, ErrorKind.TYPE_MISMATCH, "int", "long"),
		error(20, ErrorKind.TYPE_MISMATCH, "double", "bool"),
		error(22, ErrorKind.WRONG_RETURN_COUNT, "nothing", "0", "2"),
		error(25, ErrorKind.MULTIPLE_RETURN_VALUES, "2"),
		error(26, ErrorKind.WRONG_RETURN_COUNT, "single", "1", "2"),
		error(27, ErrorKind.MISSING_RETURN, "missing"),
	)

	@Test
	fun `複数の戻り値を 1 つの値として使うと、エラーにする`() {
		val uses = listOf(
			"val x = f()", "var x: int = f()", "const C = f()", "§ i = f()", "§ i += f()", "§ 1 + f()", "§ -f()", "§ (int) f()",
			"§ print(f())", "§ g(f())", "§ g(a = f())", "§ (i = f())", "§ missing(f())", "say §{f()}", "§ \"§{f()}\"", "§ true ? f() : 1",
			"§ true ? print(1) : f()", "§ f() ? 1 : 2", "if f():\n    pass", "while f():\n    pass", "when f():\n    case 1:\n        pass",
			"when 1:\n    case f():\n        pass", "val x = when 1:\n    else -> f()", "val x, y = true ? f() : 1",
		)
		for (use in uses) {
			val line = if ("->" in use || "case f" in use) 8 else 7
			val expected = listOfNotNull(
				error(line, ErrorKind.UNKNOWN_FUNCTION, "missing").takeIf { "missing" in use },
				error(line, ErrorKind.MULTIPLE_RETURN_VALUES, "3"),
			)
			assertErrors(
				"fun f() -> int, int, string:\n    return 1, 2, \"a\"\nfun g(a: int) -> int:\n    return a\nvar i = 0\nsay a\n$use",
				*expected.sortedBy { it.kind != ErrorKind.MULTIPLE_RETURN_VALUES }.toTypedArray(),
			)
		}
		assertErrors(
			"fun f(a: int = g()) -> int:\n    return a\nfun g() -> int, int:\n    return 1, 2\n§ f()",
			error(1, ErrorKind.MULTIPLE_RETURN_VALUES, "2"),
		)
	}

	@Test
	fun `return の値の数と型の間違いをエラーにする`() = assertErrors(
		"""
		fun a() -> int:
		    if true:
		        return
		    return "a"
		fun b():
		    if true:
		        return 1
		    return print(1)
		fun c() -> float:
		    return 0.1d
		fun d() -> int:
		    return b()
		""".trimIndent(),
		error(3, ErrorKind.WRONG_RETURN_COUNT, "a", "1", "0"),
		error(4, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(7, ErrorKind.WRONG_RETURN_COUNT, "b", "0", "1"),
		error(8, ErrorKind.WRONG_RETURN_COUNT, "b", "0", "1"),
		error(10, ErrorKind.TYPE_MISMATCH, "float", "double"),
		error(12, ErrorKind.NO_RETURN_VALUE),
	)

	@Test
	fun `呼び出しの間違いをエラーにする`() = assertErrors(
		"""
		fun f(a: int, b: string) -> int:
		    return a
		fun g():
		    pass
		§ missing(1)
		§ f(1)
		§ f(1, "a", 2)
		§ g(1)
		§ f("a", 1)
		§ f(1l,
		  2)
		§ f(g(), "a")
		val x = g()
		say §{g()}
		§ 1 + g()
		val y: string = f(1, "a")
		const C = f(1, "a")
		§ a()
		val a = missing(x) + 1
		""".trimIndent(),
		error(5, ErrorKind.UNKNOWN_FUNCTION, "missing"),
		error(6, ErrorKind.MISSING_ARGUMENT, "f", "b"),
		error(7, ErrorKind.TOO_MANY_ARGUMENTS, "f", "2", "3"),
		error(8, ErrorKind.TOO_MANY_ARGUMENTS, "g", "0", "1"),
		error(9, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(9, ErrorKind.TYPE_MISMATCH, "string", "int"),
		error(10, ErrorKind.TYPE_MISMATCH, "int", "long"),
		error(11, ErrorKind.TYPE_MISMATCH, "string", "int"),
		error(12, ErrorKind.NO_RETURN_VALUE),
		error(13, ErrorKind.NO_RETURN_VALUE),
		error(14, ErrorKind.NO_RETURN_VALUE),
		error(15, ErrorKind.NO_RETURN_VALUE),
		error(16, ErrorKind.TYPE_MISMATCH, "string", "int"),
		error(17, ErrorKind.NOT_CONSTANT),
		error(18, ErrorKind.UNKNOWN_FUNCTION, "a"),
		error(19, ErrorKind.UNKNOWN_FUNCTION, "missing"),
	)

	@Test
	fun `使えない関数名と重複した定義をエラーにし、呼び出しにはエラーを追加しない`() {
		for (name in listOf("main", "print", "run", "runOrThrow", "test", "max", "min", "floorDiv", "floorMod", "format")) {
			assertErrors(
				"fun $name(a: int, b: int, c: int):\n    pass\n§ $name(1, 2, 3)",
				error(1, ErrorKind.RESERVED_FUNCTION_NAME, name),
			)
		}
		for (name in listOf("_", "if", "int", "return")) {
			assertErrors("fun $name():\n    § x", error(1, ErrorKind.INVALID_NAME, name), error(2, ErrorKind.UNKNOWN_VARIABLE, "x"))
		}
		assertErrors(
			"fun f(a: int):\n    § x\nfun f(a: string) -> int:\n    return 1l\nfun f():\n    pass\n§ f(\"a\") + f()",
			error(2, ErrorKind.UNKNOWN_VARIABLE, "x"),
			error(3, ErrorKind.DUPLICATE_FUNCTION, "f"),
			error(4, ErrorKind.TYPE_MISMATCH, "int", "long"),
			error(5, ErrorKind.DUPLICATE_FUNCTION, "f"),
		)
		assertPrinted("fun at(data: int) -> int:\n    return data\nfun L() -> int:\n    return 2\nfun static(x: int) -> int:\n    return x\n§ print(at(1) + L() + static(3))", "6")
	}

	@Test
	fun `決まった場所でだけ特別な意味を持つ語を関数名に使い、大文字と小文字を区別する`() {
		val names = listOf("data", "as", "at", "args", "get", "set", "f1", "F1", "_f")
		val functions = names.withIndex().joinToString("") { (index, name) -> "fun $name() -> int:\n    return $index\n" }

		assertPrinted(functions + names.joinToString("\n") { "§ print($it())" }, *names.indices.map { "$it" }.toTypedArray())
		assertErrors("$functions§ _F()", error(names.size * 2 + 1, ErrorKind.UNKNOWN_FUNCTION, "_F"))
	}

	@Test
	fun `トップレベル以外での関数の定義をエラーにする`() = assertErrors(
		"if true:\n    fun f(a: int) -> int:\n        return b\n    say a\nfun g():\n    fun h():\n        pass\n    § h()\n§ f(1)",
		error(2, ErrorKind.NESTED_FUNCTION, "f"),
		error(3, ErrorKind.UNKNOWN_VARIABLE, "b"),
		error(6, ErrorKind.NESTED_FUNCTION, "h"),
	)

	@Test
	fun `関数の外のループに、break と continue を働かせない`() = assertErrors(
		"while@a true:\n    § f()\n    break\nfun f():\n    break\n    continue@a",
		error(5, ErrorKind.JUMP_OUTSIDE_LOOP, "break"),
		error(6, ErrorKind.JUMP_OUTSIDE_LOOP, "continue"),
	)

	@Test
	fun `型の決まらないトップレベルの変数を関数の中で使っても、ローカル変数の検査に影響しない`() {
		val unknown = error(2, ErrorKind.UNKNOWN_VARIABLE, "none")
		// 関数の中の変数 `y` と、トップレベルの変数 `b` は、どちらも 2 番目に宣言されている。
		fun source(body: String) = "val a = 1\nval b = none\nfun f():\n    val x: int\n    val y: int\n$body"
		assertErrors(source("    § print(b)\n    § y = 1"), unknown)
		assertErrors(source("    § b = 1\n    § print(y)"), unknown, error(7, ErrorKind.UNASSIGNED_VARIABLE, "y"))
	}

	@Test
	fun `まだ対応していない関数の書き方を、呼び出しや中身にエラーを追加せずに報告する`() {
		val headers = mapOf(
			"fun f() -> int, List<int>:" to "<",
			"fun f() -> int, int?:" to "?:",
			"fun f() -> int[], int:" to "[",
			"fun f(a: a.Box<int>):" to "<",
			"fun f(a: int[]):" to "[",
			"fun f(a: (int) -> bool):" to "(",
			"fun f([at] a: int):" to "[",
			"fun f() -> int?:" to "?:",
			"fun <T> f(a: T) -> T:" to "<",
			"fun string.f() -> string:" to ".",
			"fun int[].f():" to "[",
			"fun Box<int>.f():" to "<",
			"fun infix f(a: int) -> int:" to "infix",
			"fun native f():" to "native",
			"fun operator f(a: int):" to "operator",
		)
		for ((header, text) in headers) {
			assertErrors("$header\n    return this.x, y\n§ f(1, 2)\n§ 1 2", error(1, ErrorKind.UNSUPPORTED_SYNTAX, text), error(4, ErrorKind.UNEXPECTED_TOKEN, "2"))
		}
		for ((type, expected) in mapOf("Player" to error(1, ErrorKind.UNKNOWN_CLASS, "Player"), "int?" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "?"))) {
			val end = "\n    return 1\nval x, y = f(1)\nval z = f(1)\n§ print(x + y + z)"
			assertErrors("fun f(a: int) -> int, ${type.replace("?", " ?")} :$end", expected)
			assertErrors("fun f(a: $type) -> int:\n    § a + 1\n    return a\nval x: int = f(\"a\")", expected)
		}
	}

	@Test
	fun `条件の付いた型引数の宣言を、同じ行の中身とは読まずに、対応していないエラーだけにする`() {
		for (header in listOf("fun <T : Vector> f(array: T[], index: int, value: T):", "fun <T : Vector> f(value: T) -> T:", "fun Box<T : Vector>.f():")) {
			assertErrors(
				"$header\n    § array[index] = value\n    return this.x\n§ f(1, 2, 3)\n§ 1 2",
				error(1, ErrorKind.UNSUPPORTED_SYNTAX, "<"), error(5, ErrorKind.UNEXPECTED_TOKEN, "2"),
			)
		}
	}

	@Test
	fun `型引数の付いた呼び出しを、比較とは区別してエラーにする`() {
		val calls = listOf(
			"f<Int>()", "f<Int, String>(1)", "f<List<Int>>(1)", "f<Map<String, List<Int>>>(1)", "print(f<List<Int>>(1))",
			"print(f<List<Int>, Int>(1))", "print((f<Int, String>(1)))", "print(\"§{f<Int, String>(1)}\")",
		)
		for (call in calls) assertErrors("§ $call", error(1, ErrorKind.UNSUPPORTED_SYNTAX, "<"))
	}

	@Test
	fun `比較と「,」の並びを、型引数として読まない`() = assertPrinted(
		"""
		fun f(x: bool, y: bool) -> bool:
		    return x && y
		fun g(x: int) -> bool, bool:
		    return x < A, B > (x)
		fun k(x: bool, y: bool, z: bool) -> bool:
		    return x && y && z
		fun h(x: bool) -> int:
		    return x ? 1 : 0
		const A = 5
		const B = 3
		val a = 1
		val b = 2
		val c = 4
		val d = 1
		§ print(f(a < b, c > (d)))
		§ print(f(a < b, c < d >> (a)))
		§ print(f((a < b), c > (d)) && a < b >> (d) == false)
		§ print(a < h(b > (d)) == false)
		§ print(k((true), a < b, c > (d)))
		val x, y = g(2)
		§ print("§x §y")
		when true:
		    case a > b, c > (d):
		        § print("case")
		when false:
		    case a < b, c > (d + c):
		        § print("case")
		""",
		"true", "false", "true", "true", "true", "true true", "case", "case",
	)

	@Test
	fun `定義の行の間違いをエラーにし、中身を続けて調べる`() {
		val headers = mapOf(
			"fun" to error(1, ErrorKind.UNEXPECTED_END),
			"fun f(a: int)" to error(1, ErrorKind.MISSING_BLOCK_COLON),
			"fun f(a: int) -> int" to error(1, ErrorKind.MISSING_BLOCK_COLON),
			"fun f(a):" to error(1, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"fun f(a: int,):" to error(1, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"fun f(a: int b: int):" to error(1, ErrorKind.UNEXPECTED_TOKEN, "b"),
			"fun f(a: int:" to error(1, ErrorKind.UNCLOSED_BRACKET, "("),
			"fun f(a: 1x):" to error(1, ErrorKind.INVALID_NUMBER, "1x"),
			"fun f:" to error(1, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"fun f g(a: int):" to error(1, ErrorKind.UNEXPECTED_TOKEN, "g"),
			"fun f(a: int) ->:" to error(1, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"fun f(a: int) -> int,:" to error(1, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"fun f(a: int) -> int int:" to error(1, ErrorKind.UNEXPECTED_TOKEN, "int"),
			"fun f(a: int) -> int, bool" to error(1, ErrorKind.MISSING_BLOCK_COLON),
			"fun f(a: int) int:" to error(1, ErrorKind.UNEXPECTED_TOKEN, "int"),
			"fun f(a: int, if: int):" to error(1, ErrorKind.INVALID_NAME, "if"),
			"fun f(_: int, a: int):" to error(1, ErrorKind.INVALID_NAME, "_"),
			"fun f(a: int): return a" to error(1, ErrorKind.BLOCK_ON_SAME_LINE),
			"fun f(a: int) -> int: say don't" to error(1, ErrorKind.BLOCK_ON_SAME_LINE),
		)
		for ((header, expected) in headers) {
			val hasParameter = "(a" in header || " a: int)" in header
			val use = if (hasParameter) "a" else "1"
			val call = when (header) {
				"fun" -> "say a"
				"fun f g(a: int):" -> "§ g(1, 2) + 1"
				else -> "§ f(1, 2) + 1"
			}
			assertErrors("$header\n    § print($use)\n    return $use\n    § 1 2\n$call", expected, error(4, ErrorKind.UNEXPECTED_TOKEN, "2"))
		}
	}

	@Test
	fun `複数行に分けた定義と呼び出しを読む`() = assertPrinted(
		"fun f(\n    a: int, // a\n# b\n    b: int\n) -> int: // c\n    return a - b\n§ print(f(\n5,\n3))",
		"2",
	)

	@Test
	fun `間違いがあれば、関数も登録しない`() {
		val kit = ScriptTestKit()
		assertEquals(1, kit.compileErrors("fun f():\n    pass\n\$ g()").size)
		assertEquals(null, kit.vm.findClass(ScriptTestKit.CLASS_NAME))
	}

	private fun run(source: String): ScriptTestKit = ScriptTestKit().apply {
		load(source.trimIndent().withDollars())
		run()
	}

	private fun assertPrinted(source: String, vararg expected: String) =
		assertEquals(expected.toList(), run(source).printed, source)

	private fun assertCompiles(source: String) = ScriptTestKit().load(source.withDollars())

	private fun assertErrors(source: String, vararg expected: CompileError) =
		assertEquals(expected.toList(), ScriptTestKit().compileErrors(source.withDollars()), source)

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class StandardFunctionTest {
	@Test
	fun `print とコマンドを、書いた順に実行する`() {
		val kit = ScriptTestKit()
		kit.load("\$ print(1)\nsay a\n\$ print( 2.0d )\n\$\tprint(true)")

		kit.run()

		assertEquals(listOf("1", "2.0", "true"), kit.printed)
		assertEquals(listOf("say a"), kit.commands)
	}

	@Test
	fun `print の引数の数が違うと、エラーにする`() {
		assertEquals(
			listOf(
				error(1, ErrorKind.MISSING_ARGUMENT, "print", "value"),
				error(2, ErrorKind.TOO_MANY_ARGUMENTS, "print", "1", "2"),
			),
			compileErrors("\$ print()\n\$ print(1, 2)"),
		)
	}

	@Test
	fun `値を返さない関数の呼び出しを、値として使えない`() {
		assertEquals(listOf(error(1, ErrorKind.NO_RETURN_VALUE)), compileErrors("\$ print(print(1))"))
	}

	@Test
	fun `run は、コマンドを実行して結果を返す`() {
		val kit = run(
			"""
			val x = 3
			§ print(run("return 5"))
			§ print(run("return §x") + 1)
			§ run("return -1")
			val wide: double = run("return " + "7")
			§ print(wide)
			§ print(run("return §{run("return 2") * 10}"))
			""",
		)

		assertEquals(listOf("5", "4", "7.0", "20"), kit.printed)
		assertEquals(
			listOf("return 5", "return 3", "return -1", "return 7", "return 2", "return 20"),
			kit.commands,
		)
	}

	@Test
	fun `run は、コマンドが失敗すると 0 を返し、実行できないときだけ警告を出す`() {
		val kit = run(
			"""
			§ print(run("fail"))
			§ print(1 +
			  run(
			    "invalid"
			  ))
			§ print(run("invalid §{run("invalid a")}"))
			""",
		)

		assertEquals(listOf("0", "1", "0"), kit.printed)
		assertEquals(
			listOf(
				Warning("Test.lmc", 3, "unknown command: invalid"),
				Warning("Test.lmc", 6, "unknown command: invalid a"),
				Warning("Test.lmc", 6, "unknown command: invalid 0"),
			),
			kit.warnings,
		)
	}

	@Test
	fun `test は、execute if の条件を調べ、結果が 0 か失敗なら false を返す`() {
		val kit = run(
			"""
			val x = 1
			§ print(test("block ~ ~-§x ~ stone"))
			§ print(test("return 5"))
			§ print(test("return -1"))
			§ print(test("return 0"))
			§ print(test("fail"))
			§ print(!test("invalid"))
			§ print(test("return 0") || test("entity @a") && true)
			""",
		)

		assertEquals(listOf("true", "true", "true", "false", "false", "true", "true"), kit.printed)
		assertEquals("execute if block ~ ~-1 ~ stone", kit.commands.first())
		assertEquals("execute if entity @a", kit.commands.last())
		assertEquals(listOf(Warning("Test.lmc", 7, "unknown command: execute if invalid")), kit.warnings)
	}

	@Test
	fun `runOrThrow は、結果を返し、コマンドが失敗すると CommandException で止まる`() {
		assertEquals(listOf("6"), run("§ print(1 + runOrThrow(\"return 5\"))").printed)

		for ((command, message) in COMMAND_FAILURES) {
			val kit = ScriptTestKit()
			kit.load("say first\n§ print(1 +\n  runOrThrow(\n\"$command\"))\nsay last".withDollars())

			assertEquals(ScriptError("CommandException", message, "Test.lmc", 3), kit.runError())
			assertEquals(listOf("say first", command), kit.commands)
			assertEquals(emptyList(), kit.warnings)
			assertEquals(emptyList(), kit.printed)
		}
	}

	@Test
	fun `式の途中でコマンドが失敗しても、先に計算した値を失わない`() {
		for (command in COMMAND_FAILURES.keys) {
			val kit = run(
				"""
				var i = 1
				var l = 5l
				var t = "t"
				§ print(7 - run("$command"))
				§ print(7l - (long) run("$command"))
				§ print(2.5 - run("$command"))
				§ print(2.5d - run("$command"))
				§ print("a" + "§{run("$command")}" + "§{test("$command")}")
				§ print("§i §l §t §{run("$command")} §i §l §t")
				§ print((100 + i++) * 10 - (int) (l * 2l - (long) run("$command")) + run("$command"))
				§ i += run("$command") + 3
				§ t += "b§{run("$command")}"
				§ print("§i §t")
				§ print(1 < 2 && 3l > (long) run("$command") && "0" == "§{run("$command")}")
				""",
			)

			assertEquals(
				listOf("7", "7", "2.5", "2.5", "a0false", "1 5 t 0 1 5 t", "1000", "5 tb0", "true"),
				kit.printed,
				command,
			)
		}
	}

	@Test
	fun `引数の式で起きた例外は、警告にせず、その行で止まる`() {
		for (function in listOf("run", "runOrThrow", "test")) {
			val kit = ScriptTestKit()
			kit.load("§ print($function(\n\"say §{1 / 0}\"))".withDollars())

			assertEquals(ScriptError("ArithmeticException", "division by zero", "Test.lmc", 2), kit.runError())
			assertEquals(emptyList(), kit.commands)
			assertEquals(emptyList(), kit.warnings)
		}
	}

	@Test
	fun `run と test が何度失敗しても、スタックに値を残さない`() {
		val kit = run("§ run(\"invalid\")\n§ test(\"fail\")\n§ 1l + (long) run(\"invalid\")\n".repeat(1100) + "say last")

		assertEquals("say last", kit.commands.last())
		assertEquals(2200, kit.warnings.size)
	}

	@Test
	fun `標準関数にも、引数の名前を指定して渡せる`() {
		val kit = run(
			"""
			§ print(value = 1)
			§ print(value = "a")
			§ print(run(command = "return 5"))
			§ print(runOrThrow(command = "return 6"))
			§ print(test(condition = "return 0"))
			""",
		)

		assertEquals(listOf("1", "a", "5", "6", "false"), kit.printed)
		assertEquals(listOf("return 5", "return 6", "execute if return 0"), kit.commands)
		assertEquals(
			listOf(
				error(1, ErrorKind.UNKNOWN_ARGUMENT, "print", "text"),
				error(2, ErrorKind.DUPLICATE_ARGUMENT, "run", "command"),
				error(3, ErrorKind.TYPE_MISMATCH, "string", "int"),
				error(4, ErrorKind.TOO_MANY_ARGUMENTS, "print", "1", "2"),
			),
			compileErrors(
				"\$ print(text = 1)\n\$ run(command = \"a\", command = \"b\")\n\$ test(condition = 1)\n\$ print(1, value = 2)",
			),
		)
	}

	@Test
	fun `コマンドの関数の引数の間違いをエラーにする`() {
		assertEquals(
			listOf(
				error(1, ErrorKind.TYPE_MISMATCH, "string", "int"),
				error(2, ErrorKind.TYPE_MISMATCH, "string", "char"),
				error(3, ErrorKind.TYPE_MISMATCH, "string", "bool"),
				error(4, ErrorKind.MISSING_ARGUMENT, "run", "command"),
				error(5, ErrorKind.TOO_MANY_ARGUMENTS, "runOrThrow", "1", "2"),
				error(6, ErrorKind.TOO_MANY_ARGUMENTS, "test", "1", "2"),
				error(7, ErrorKind.UNKNOWN_VARIABLE, "x"),
				error(8, ErrorKind.TYPE_MISMATCH, "string", "int"),
				error(9, ErrorKind.TYPE_MISMATCH, "int", "bool"),
				error(10, ErrorKind.NOT_CONSTANT),
				error(11, ErrorKind.NOT_CONSTANT),
				error(12, ErrorKind.NOT_CONSTANT),
			),
			compileErrors(
				"""
				§ run(1)
				§ runOrThrow('a')
				§ test(true)
				§ run()
				§ runOrThrow("a", "b")
				§ test(1, 2)
				§ run(x)
				val a: string = run("a")
				val b: int = test("a")
				const C = run("a")
				const D = 1 + runOrThrow("a")
				const E = test("a")
				""".trimIndent().withDollars(),
			),
		)
	}

	@Test
	fun `max と min は、大きいほうと小さいほうを、自動変換の後の型で返す`() = assertPrinted(
		"""
		val i = 3
		val f = 2.5
		val d = 0.1d
		§ print(max(i, 5))
		§ print(min(i, 5))
		§ print(max(i, f))
		§ print(min(f, i))
		§ print(max(i, d))
		§ print(min(f, d))
		§ print(max(-1b, 2b))
		§ print(min(-1s, 2s))
		§ print(max(1l, 9223372036854775807l))
		val narrow: byte = max(1b, 2b)
		val wide: double = max(1, 2)
		§ print("§narrow §wide")
		§ print(max(min(i, 1), 2) + 1)
		§ max(1l, 2l)
		""",
		"5", "3", "3.0", "2.5", "3.0", "0.1", "2", "-1", "9223372036854775807", "2 2.0", "3",
	)

	@Test
	fun `max と min のリテラルの型を、演算子と同じ規則で決める`() = assertPrinted(
		"""
		val f = 0.0
		val d = 0.0d
		§ print(max(0.1, d))
		§ print(max(d, 0.1))
		§ print(max(b = 0.1, a = d))
		§ print(max(16777217, d))
		§ print(max(16777217, f))
		§ print(max(true ? 0.1 : 0.2, d))
		§ print(min(1, 2.5))
		§ print(min(1, 2.5d))
		val fromFloat: double = max(0.1, f)
		§ print(fromFloat == 0.1 + f)
		§ print(fromFloat == 0.1d)
		""",
		"0.1", "0.1", "0.1", "16777217.0", "16777216.0", "0.1", "1.0", "1.0", "true", "false",
	)

	@Test
	fun `max と min で、NaN、無限大、負の 0 を Java と同じように扱う`() = assertPrinted(
		"""
		val nan = 0.0 / 0.0
		val infinity = 1.0 / 0.0
		val zero = 0.0
		val negative = -0.0
		§ print("§{max(nan, 1.0)} §{max(1.0, nan)} §{min(nan, 1.0)} §{min(1, (double) nan)}")
		§ print("§{max(infinity, 1)} §{min(infinity, 1)} §{min(-infinity, 1.0d)} §{max(-infinity, infinity)}")
		§ print("§{max(zero, negative)} §{max(negative, zero)} §{min(zero, negative)} §{min(negative, zero)}")
		§ print("§{max((double) negative, 0.0)} §{min(0, (double) negative)}")
		""",
		"NaN NaN NaN NaN", "Infinity 1.0 -Infinity Infinity", "0.0 0.0 -0.0 -0.0", "0.0 -0.0",
	)

	@Test
	fun `floorDiv と floorMod は、切り下げの商と余りを、元の型で返す`() = assertPrinted(
		"""
		§ print("§{floorDiv(-1, 16)} §{floorMod(-1, 16)}")
		§ print("§{floorDiv(7, 2)} §{floorDiv(-7, 2)} §{floorDiv(7, -2)} §{floorDiv(-7, -2)} §{floorDiv(-6, 2)}")
		§ print("§{floorMod(7, 2)} §{floorMod(-7, 2)} §{floorMod(7, -2)} §{floorMod(-7, -2)} §{floorMod(-6, 2)}")
		§ print("§{floorDiv(-2147483648, -1)} §{floorMod(-2147483648, -1)}")
		§ print("§{floorDiv(-9223372036854775808l, -1l)} §{floorMod(-9223372036854775808l, -1l)}")
		§ print("§{floorDiv(-128b, -1b)} §{floorDiv(-32768s, -1s)} §{floorMod(-128b, 127b)}")
		val b: byte = floorDiv(-7b, 2b)
		val s: short = floorMod(-7s, 2s)
		val l: long = floorDiv(-7l, 2l)
		val d: double = floorDiv(-7, 2)
		§ print("§b §s §l §d")
		§ floorDiv(1l, 2l)
		§ floorMod(1b, 2b)
		""",
		"-1 15", "3 -4 -4 3 -3", "1 1 -1 -1 0", "-2147483648 0", "-9223372036854775808 0",
		"-128 -32768 126", "-4 1 -4 -4.0",
	)

	@Test
	fun `数値の関数の結果が、どの型の組み合わせでも Java の計算と一致する`() {
		val random = Random(54)
		val values = mapOf<String, () -> Number>(
			"byte" to { random.nextInt().toByte() },
			"short" to { random.nextInt().toShort() },
			"int" to { if (random.nextBoolean()) random.nextInt() else random.nextInt(-20, 20) },
			"long" to { if (random.nextBoolean()) random.nextLong() else random.nextLong(-20, 20) },
			"float" to { Float.fromBits(random.nextInt()).takeIf { it.isFinite() } ?: random.nextFloat() },
			"double" to { Double.fromBits(random.nextLong()).takeIf { it.isFinite() } ?: random.nextDouble() },
		)
		val suffixes = mapOf("byte" to "b", "short" to "s", "int" to "", "long" to "l", "float" to "f", "double" to "d")
		val widening = listOf("int" to "float", "int" to "double", "float" to "double")
		val pairs = values.keys.map { it to it } + widening + widening.map { (from, to) -> to to from }

		for ((left, right) in pairs) {
			val expected = mutableListOf<String>()
			val source = (0 until 40).joinToString("\n") { index ->
				val a = values.getValue(left)()
				val b = values.getValue(right)().let { if (it == 0 || it == 0L || it == 0.toByte() || it == 0.toShort()) 1 else it }
				val isInteger = left == right && left !in setOf("float", "double")
				expected += when {
					"double" in listOf(left, right) ->
						listOf(maxOf(a.toDouble(), b.toDouble()), minOf(a.toDouble(), b.toDouble()))
					"float" in listOf(left, right) -> listOf(maxOf(a.toFloat(), b.toFloat()), minOf(a.toFloat(), b.toFloat()))
					else -> listOf(maxOf(a.toLong(), b.toLong()), minOf(a.toLong(), b.toLong()))
				}.map { toText(it) }
				if (isInteger) {
					val results = listOf(Math.floorDiv(a.toLong(), b.toLong()), Math.floorMod(a.toLong(), b.toLong()))
					expected += results.map {
						when (left) {
							"byte" -> it.toByte()
							"short" -> it.toShort()
							"int" -> it.toInt()
							else -> it
						}.toString()
					}
				}
				val functions = listOf("max", "min") + if (isInteger) listOf("floorDiv", "floorMod") else emptyList()
				val declarations = "val a$index = ${toText(a)}${suffixes[left]}\nval b$index = ${toText(b)}${suffixes[right]}\n"
				declarations + functions.joinToString("\n") { "§ print($it(a$index, b$index))" }
			}
			assertEquals(expected, run(source).printed, "$left と $right")
		}
	}

	@Test
	fun `floorDiv と floorMod で 0 で割ると、その行で ArithmeticException になる`() {
		for (function in listOf("floorDiv", "floorMod")) {
			for (suffix in listOf("", "b", "s", "l")) {
				val kit = ScriptTestKit()
				kit.load("say first\nval zero = 0$suffix\n§ print(\n  $function(\n1$suffix,\nzero))\nsay last".withDollars())

				assertEquals(ScriptError("ArithmeticException", "division by zero", "Test.lmc", 4), kit.runError())
				assertEquals(listOf("say first"), kit.commands)
				assertEquals(emptyList(), kit.printed)
			}
		}
	}

	@Test
	fun `数値の関数に使えない型の組み合わせをエラーにする`() {
		val values = mapOf(
			"bool" to "true", "char" to "'a'", "byte" to "1b", "short" to "1s", "int" to "i",
			"long" to "1l", "float" to "1.0f", "double" to "1.0d", "string" to "\"1\"",
		)
		val integers = setOf("byte", "short", "int", "long")
		val widening = setOf("int" to "float", "int" to "double", "float" to "double")
		for (function in listOf("max", "min", "floorDiv", "floorMod")) {
			val allowed = if (function.startsWith("floor")) integers else integers + setOf("float", "double")
			for ((left, a) in values) {
				for ((right, b) in values) {
					val isAllowed = left in allowed && right in allowed &&
						(left == right || left to right in widening || right to left in widening)
					val source = "val i = 1\n§ $function($a, $b)"
					if (isAllowed) {
						run(source)
					} else {
						assertErrors(source, error(2, ErrorKind.INVALID_OPERANDS, function, left, right))
					}
				}
			}
		}
	}

	@Test
	fun `数値の関数の引数の間違いをエラーにする`() = assertErrors(
		"""
		§ max(1)
		§ min(1, 2, 3)
		§ floorDiv()
		§ max(1, c = 2)
		§ max(1, a = 2, a = 3)
		§ max(x, 1)
		§ max(print(1), 1)
		val i: int = max(1, 2.0)
		§ floorDiv(1, 2.5)
		const A = max(1, 2)
		const B = floorDiv(1, 2)
		const C = 1.5.format(1)
		val y: int
		§ floorMod(y, 2)
		§ max(b = 'a', a = 1)
		""",
		error(1, ErrorKind.MISSING_ARGUMENT, "max", "b"),
		error(2, ErrorKind.TOO_MANY_ARGUMENTS, "min", "2", "3"),
		error(3, ErrorKind.MISSING_ARGUMENT, "floorDiv", "a, b"),
		error(4, ErrorKind.UNKNOWN_ARGUMENT, "max", "c"),
		error(5, ErrorKind.DUPLICATE_ARGUMENT, "max", "a"),
		error(6, ErrorKind.UNKNOWN_VARIABLE, "x"),
		error(7, ErrorKind.NO_RETURN_VALUE),
		error(8, ErrorKind.TYPE_MISMATCH, "int", "float"),
		error(9, ErrorKind.INVALID_OPERANDS, "floorDiv", "int", "float"),
		error(10, ErrorKind.NOT_CONSTANT),
		error(11, ErrorKind.NOT_CONSTANT),
		error(12, ErrorKind.NOT_CONSTANT),
		error(14, ErrorKind.UNASSIGNED_VARIABLE, "y"),
		error(15, ErrorKind.INVALID_OPERANDS, "max", "int", "char"),
	)

	@Test
	fun `数値の関数の引数を、書かれた順に計算し、名前で当てはめる`() {
		val kit = run(
			"""
			§ print(floorDiv(b = run("return 2"), a = run("return -7")))
			§ print(floorMod(run("return -7"), a = 9))
			§ print(max(b = 1.5d, a = run("return 3")))
			""",
		)

		assertEquals(listOf("-4", "-5", "3.0"), kit.printed)
		assertEquals(listOf("return 2", "return -7", "return -7", "return 3"), kit.commands)

		val format = run("§ print(((float) run(\"return 5\")).format(digits = run(\"return 1\")))")
		assertEquals(listOf("5.0"), format.printed)
		assertEquals(listOf("return 5", "return 1"), format.commands)
	}

	@Test
	fun `format は、小数を指定の桁数に四捨五入した文字列を返す`() = assertPrinted(
		"""
		§ print(0.125.format(2))
		§ print(2.5.format(0))
		§ print((-2.5).format(0))
		§ print((-0.125d).format(2))
		§ print(1.005d.format(2))
		§ print(9.99.format(1))
		§ print(0.1.format(3))
		§ print(1e10.format(1))
		§ print(1e-7d.format(3))
		§ print(1.5e-7d.format(8))
		§ print(1e20d.format(0))
		§ print((-0.001).format(2))
		§ print((-0.0).format(1))
		§ print((0.0 / 0.0).format(2))
		§ print((1.0d / 0.0).format(0))
		§ print((-1.0 / 0.0).format(2))
		""",
		"0.13", "3", "-3", "-0.13", "1.01", "10.0", "0.100", "10000000000.0", "0.000", "0.00000015",
		"100000000000000000000", "0.00", "0.0", "NaN", "Infinity", "-Infinity",
	)

	@Test
	fun `format を、変数、呼び出し、埋め込みなどの後に書ける`() {
		val kit = run(
			"""
			fun half(x: double) -> double:
			    return x / 2
			var f = 1.25
			val i = 3
			say §{f.format(1)} §{half(5).format(2)}
			val text = f
			    .format(1) + "!"
			§ print(text)
			§ print(((double) i).format(1) + max(f, i).format(2))
			§ print(f++.format(1) + f.format(1))
			§ print((true ? f : 0.5).format(0))
			§ f.format(1)
			const DIGITS = 2
			§ print(f.format(DIGITS))
			val data = 0.5
			§ print((data).format(1))
			val format = 0.25
			§ print(format.format(1))
			""",
		)

		assertEquals(listOf("say 1.3 2.50"), kit.commands)
		assertEquals(listOf("1.3!", "3.03.00", "1.32.3", "2", "2.25", "0.5", "0.3"), kit.printed)
	}

	@Test
	fun `format の結果が、Java の計算と一致し、既定のロケールで変わらない`() {
		val random = Random(54)
		val expected = mutableListOf<String>()
		val source = (0 until 300).joinToString("\n") {
			val isFloat = random.nextBoolean()
			val value: Number = if (isFloat) {
				Float.fromBits(random.nextInt()).takeIf { it.isFinite() } ?: 0.5f
			} else {
				random.nextDouble(-1000.0, 1000.0)
			}
			val digits = random.nextInt(0, 101)
			expected += BigDecimal(value.toString()).setScale(digits, RoundingMode.HALF_UP).toPlainString()
			"§ print((${toText(value)}${if (isFloat) "f" else "d"}).format($digits))"
		}
		val locale = Locale.getDefault()
		try {
			for (tag in listOf("de-DE", "ar-EG-u-nu-arab")) {
				Locale.setDefault(Locale.forLanguageTag(tag))
				assertEquals(expected, run(source).printed, tag)
			}
		} finally {
			Locale.setDefault(locale)
		}
	}

	@Test
	fun `format の桁数が範囲外なら、その行で Exception になる`() {
		assertPrinted("§ print(1.0.format(100))", "1." + "0".repeat(100))
		for (value in listOf("1.5", "1.5d", "(0.0 / 0.0)")) {
			for (digits in listOf(-1, 101, Int.MIN_VALUE)) {
				val kit = ScriptTestKit()
				kit.load("say first\n§ print(\n$value\n.format(\n$digits))\nsay last".withDollars())

				val message = "format digits must be between 0 and 100: $digits"
				assertEquals(ScriptError("Exception", message, "Test.lmc", 4), kit.runError())
				assertEquals(listOf("say first"), kit.commands)
				assertEquals(emptyList(), kit.warnings)
			}
		}
	}

	@Test
	fun `format の使い方の間違いをエラーにする`() = assertErrors(
		"""
		§ 2.format(1)
		§ "a".format(1)
		§ 1l.format(1)
		§ true.format(1)
		§ 1.5.format()
		§ 1.5.format(1, 2)
		§ 1.5.format(1.0)
		§ 1.5.format(places = 1)
		§ x.format(y)
		§ print(1).format(1)
		§ -1.5.format(1)
		§ 1.5.format(1) = 2
		§ 1.5.format(1).format(1)
		§ format(1.5, 1)
		§ 1.5.format
		§ 1.5.max(1)
		§ 1.5?.format(1)
		§ 1.5.format(1
		val a: float
		§ (a = 1.5).format()
		§ print(a)
		val b: int
		§ 1.5.format(b)
		""",
		error(1, ErrorKind.INVALID_OPERAND, "format", "int"),
		error(2, ErrorKind.INVALID_OPERAND, "format", "string"),
		error(3, ErrorKind.INVALID_OPERAND, "format", "long"),
		error(4, ErrorKind.INVALID_OPERAND, "format", "bool"),
		error(5, ErrorKind.MISSING_ARGUMENT, "format", "digits"),
		error(6, ErrorKind.TOO_MANY_ARGUMENTS, "format", "1", "2"),
		error(7, ErrorKind.TYPE_MISMATCH, "int", "float"),
		error(8, ErrorKind.UNKNOWN_ARGUMENT, "format", "places"),
		error(9, ErrorKind.UNKNOWN_VARIABLE, "x"),
		error(9, ErrorKind.UNKNOWN_VARIABLE, "y"),
		error(10, ErrorKind.NO_RETURN_VALUE),
		error(11, ErrorKind.INVALID_OPERAND, "-", "string"),
		error(12, ErrorKind.INVALID_ASSIGNMENT_TARGET, "="),
		error(13, ErrorKind.INVALID_OPERAND, "format", "string"),
		error(14, ErrorKind.UNKNOWN_FUNCTION, "format"),
		error(15, ErrorKind.UNSUPPORTED_SYNTAX, "."),
		error(16, ErrorKind.UNSUPPORTED_SYNTAX, "."),
		error(17, ErrorKind.INVALID_OPERAND, "?.", "float"),
		error(18, ErrorKind.UNCLOSED_BRACKET, "("),
		error(20, ErrorKind.MISSING_ARGUMENT, "format", "digits"),
		error(23, ErrorKind.UNASSIGNED_VARIABLE, "b"),
	)

	@Test
	fun `数値の関数を何度実行しても、スタックに値を残さない`() {
		val lines = "§ max(1, 2)\n§ min(1l, 2l)\n§ floorDiv(1l, 2l)\n§ floorMod(1, 2)\n§ 1.5d.format(1)\n§ 1.5.format(1)\n"
		assertEquals(listOf("say last"), run(lines.repeat(1100) + "say last").commands)
	}

	private fun run(source: String): ScriptTestKit = ScriptTestKit().apply {
		load(source.trimIndent().withDollars())
		run()
	}

	private fun assertPrinted(source: String, vararg expected: String) =
		assertEquals(expected.toList(), run(source).printed, source)

	private fun assertErrors(source: String, vararg expected: CompileError) =
		assertEquals(expected.toList(), compileErrors(source.trimIndent().withDollars()), source)

	private fun compileErrors(source: String): List<CompileError> = ScriptTestKit().compileErrors(source)

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())
}

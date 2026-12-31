// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import net.waclap.mcvm.interpreter.McvmRuntimeException

class OperatorTest {
	@Test
	fun `int から float と double、float から double へ、自動で変換する`() {
		val source = """
			val i = 16777217
			val f = 0.1
			var toFloat: float = i
			var toDouble: double = i
			${'$'} print(toFloat)
			${'$'} print(toDouble)
			${'$'} toFloat = -3
			${'$'} toDouble = f
			${'$'} print(toFloat)
			${'$'} print(toDouble)
			val n = -7
			${'$'} toFloat = n
			${'$'} toDouble = n
			${'$'} print(toFloat)
			${'$'} print(toDouble)
		""".trimIndent()
		val kit = ScriptTestKit()
		kit.load(source)

		kit.run()

		assertEquals(
			listOf("16777216.0", "16777217.0", "-3.0", "0.10000000149011612", "-7.0", "-7.0"),
			kit.printed,
		)
	}

	@Test
	fun `ほかの型の変換が必要な代入を、エラーにする`() {
		val values = mapOf(
			"bool" to "true", "char" to "'a'", "byte" to "1b", "short" to "1s", "int" to "1",
			"long" to "1l", "float" to "1.0f", "double" to "1.0d", "string" to "\"1\"",
		)
		val allowed = setOf("int" to "float", "int" to "double", "float" to "double")

		for ((from, value) in values) {
			for (to in values.keys) {
				val source = "val from = $value\nval a: $to = from\nvar b = ${values[to]}\n\$ b = from\nval c: $to = $value"
				if (from == to || from to to in allowed) {
					ScriptTestKit().load(source)
				} else {
					assertEquals(
						listOf(2, 4, 5).map { CompileError("Test.lmc", it, ErrorKind.TYPE_MISMATCH, listOf(to, from)) },
						ScriptTestKit().compileErrors(source),
						"$from から $to",
					)
				}
			}
		}
	}

	@Test
	fun `四則演算と余りを、すべての数値型で計算する`() = assertPrinted(
		"7 + 2" to "9",
		"7 - 9" to "-2",
		"7 * -2" to "-14",
		"7 / 2" to "3",
		"-7 / 2" to "-3",
		"-7 % 2" to "-1",
		"7 % -2" to "1",
		"7b + 2b" to "9",
		"7s - 9s" to "-2",
		"7b * 2b" to "14",
		"-7b / 2b" to "-3",
		"-7s % 2s" to "-1",
		"3000000000l + 1l" to "3000000001",
		"1l - 3000000000l" to "-2999999999",
		"3000000000l * 2l" to "6000000000",
		"-7l / 2l" to "-3",
		"-7l % 2l" to "-1",
		"0.5 + 0.25" to "0.75",
		"0.5 - 0.75" to "-0.25",
		"0.5 * 3.0" to "1.5",
		"1.0 / 4.0" to "0.25",
		"-5.5 % 2.0" to "-1.5",
		"0.5d + 0.25d" to "0.75",
		"0.5d - 0.75d" to "-0.25",
		"0.5d * 3.0d" to "1.5",
		"1.0d / 3.0d" to "0.3333333333333333",
		"5.5d % -2.0d" to "1.5",
		"1e300d % 7.0d" to "${1e300 % 7.0}",
	)

	@Test
	fun `桁あふれを循環させ、byte と short を元の型の範囲に収める`() = assertPrinted(
		"2147483647 + 1" to "-2147483648",
		"-2147483648 / -1" to "-2147483648",
		"-2147483648 % -1" to "0",
		"-(-2147483648)" to "-2147483648",
		"9223372036854775807l + 1l" to "-9223372036854775808",
		"-9223372036854775808l / -1l" to "-9223372036854775808",
		"127b + 1b" to "-128",
		"-128b / -1b" to "-128",
		"-(-128b)" to "-128",
		"100b * 3b" to "44",
		"32767s + 1s" to "-32768",
		"-(-32768s)" to "-32768",
		"127b + 1b - 1b" to "127",
		"3b ** 5b" to "-13",
		"200s ** 2s" to "-25536",
		"3 ** 21" to "1870418611",
		"64b << 1" to "-128",
		"1s << 15" to "-32768",
	)

	@Test
	fun `べき乗を計算する`() = assertPrinted(
		"2 ** 10" to "1024",
		"(-3) ** 3" to "-27",
		"0 ** 0" to "1",
		"2 ** 31" to "-2147483648",
		"2l ** 40l" to "1099511627776",
		"3l ** 9223372036854775807l" to "-6148914691236517205",
		"2.0 ** 0.5" to "1.4142135",
		"2.0 ** -1" to "0.5",
		"2 ** -1.0" to "0.5",
		"2.0d ** 0.5d" to "1.4142135623730951",
	)

	@Test
	fun `無限大と NaN を計算し、表示する`() = assertPrinted(
		"1.0 / 0.0" to "Infinity",
		"-1.0 / 0" to "-Infinity",
		"0.0 / 0.0" to "NaN",
		"1.0 % 0.0" to "NaN",
		"1.0d / 0.0d" to "Infinity",
		"-1.0d / 0.0d" to "-Infinity",
		"0.0d / 0.0d" to "NaN",
		"0.0 * -1" to "-0.0",
		"3e38 * 10" to "Infinity",
		"-(0.0)" to "-0.0",
	)

	@Test
	fun `ビット演算とシフトを、すべての整数型で計算する`() = assertPrinted(
		"12 & 10" to "8",
		"12 | 10" to "14",
		"12 ^ 10" to "6",
		"~12" to "-13",
		"12b & 10b" to "8",
		"-128b | 1b" to "-127",
		"-1b ^ 1b" to "-2",
		"~127b" to "-128",
		"~0s" to "-1",
		"0xF00000000l & 0x100000000l" to "4294967296",
		"0x100000000l | 1l" to "4294967297",
		"0x100000000l ^ 0x100000001l" to "1",
		"~0l" to "-1",
		"1 << 4" to "16",
		"-16 >> 2" to "-4",
		"-1 >>> 28" to "15",
		"1l << 40" to "1099511627776",
		"-16l >> 2" to "-4",
		"-1l >>> 60" to "15",
		"-16b >> 2" to "-4",
		"-1b >>> 4" to "15",
		"-1s >>> 12" to "15",
		"-1b >>> 0" to "-1",
		"-128b >>> 1" to "64",
		"1 << 33" to "2",
		"1 << -1" to "-2147483648",
		"1b << 33" to "2",
		"-1b >>> 33" to "127",
		"1l << 65" to "2",
		"-1 >>> 32" to "-1",
		"-1l >>> 64" to "-1",
	)

	@Test
	fun `# で、数値の絶対値を計算する`() {
		val values = mapOf(
			"-5" to "5", "5" to "5", "0" to "0", "-5b" to "5", "-5s" to "5", "-3000000000l" to "3000000000",
			"-1.5" to "1.5", "-0.0" to "0.0", "-2.5d" to "2.5", "-0.0d" to "0.0",
			"-1.0 / 0" to "Infinity", "0.0d / 0" to "NaN",
			// 最小値の絶対値は表せないので、符号の反転と同じく、最小値のままになる。
			"-128b" to "-128", "-32768s" to "-32768", "-2147483648" to "-2147483648",
			"-9223372036854775808l" to "-9223372036854775808",
		)
		for ((value, expected) in values) {
			assertPrinted("val x = $value\nconst C = #($value)\n", "#x" to expected, "#($value)" to expected, "C" to expected)
		}
		assertPrinted(
			"val x = -3\n",
			"#x ** 2" to "9",
			"-#x" to "-3",
			"#-5" to "5",
			"##x" to "3",
			"1 + #x * 2" to "7",
			"#(x - 1) + 0.5" to "4.5",
		)
	}

	@Test
	fun `# で、文字列の長さを計算する`() {
		// 長さは、UTF-16 の単位で数える。
		for ((text, expected) in mapOf("" to "0", "abc" to "3", "あい" to "2", "😀" to "2")) {
			assertPrinted(
				"val s = \"$text\"\nconst C = #\"$text\"\n",
				"#s" to expected, "#\"$text\"" to expected, "C" to expected, "#(s + \"!\") * 2" to "${(expected.toInt() + 1) * 2}",
			)
		}
	}

	@Test
	fun `文字列をつなげる`() = assertPrinted(
		"\"a\" + \"b\" + \"c\"" to "abc",
		"\"\" + \"\"" to "",
	)

	@Test
	fun `計算で必要な型に、自動で変換する`() {
		val prelude = "val i = 3\nval f = 0.5\nval d = 2.5d\nval big = 16777217\n"

		assertPrinted(
			prelude,
			"i * d" to "7.5",
			"d * i" to "7.5",
			"i + f" to "3.5",
			"f - i" to "-2.5",
			"f + d" to "3.0",
			"big + 0.0" to "16777216.0",
			"big + 0.0d" to "16777217.0",
			"d * 2" to "5.0",
			"2 ** f" to "1.4142135",
			// 相手が double なら、リテラルを最初から double として読む。
			"d + 0.1" to "2.6",
			"0.1 + d" to "2.6",
			"d + (-0.1)" to "2.4",
			"-(0.1) * d" to "-0.25",
			"+0.1 * d" to "0.25",
			"d * 0 + 0.1" to "0.1",
			"0.1 + 0d" to "0.1",
			"3000000000 * f" to "1500000000.0",
			"1.0 * 3000000000" to "3000000000.0",
			// 計算の結果は、リテラルとして読み直さない。
			"(0.1 + 0.2) * 1d" to "${(0.1f + 0.2f).toDouble()}",
			"(double) 0.1" to "0.10000000149011612",
			"(double) 0.1 + d" to "${0.1f.toDouble() + 2.5}",
		)
		assertPrinted("val x: double = 1 / 2\nval y: double = 0.1 + 0.2\n", "x" to "0.0", "y" to "${(0.1f + 0.2f).toDouble()}")
	}

	@Test
	fun `順位の高い演算子から計算する`() = assertPrinted(
		"val one = 1\nval two = 2\nval x = 2.5\n",
		"~one ** 2" to "4",
		"-2 ** 2" to "-4",
		"-two ** 2" to "-4",
		"- 2 ** 2" to "-4",
		"(int) x ** 2" to "6",
		"(int) -x ** 2" to "-6",
		"-one >>> 31" to "1",
		"(int) 1.5 * 2" to "2",
		"(byte) 300 + 1b" to "45",
		"1 + 2 * 3" to "7",
		"1 << two + 1" to "5",
		"8 - 6 / 2" to "5",
		"1 + 7 % 4" to "4",
		"6 & 3 + 1" to "4",
		"1 ^ 3 & 2" to "3",
		"1 | 1 ^ 1" to "1",
		"(1 + 2) * 3" to "9",
	)

	@Test
	fun `同じ順位の演算子を、結合性に従って計算する`() = assertPrinted(
		"2 ** 3 ** 2" to "512",
		"(2 ** 3) ** 2" to "64",
		"2 * 7 / 4" to "3",
		"100 / 10 * 2" to "20",
		"5 % 3 << 1" to "4",
		"-1 >>> 1 >> 1" to "1073741823",
		"10 - 3 - 2" to "5",
		"10 - 3 + 2" to "9",
	)

	@Test
	fun `前置の演算子を、式のどこにでも書ける`() = assertPrinted(
		"- -5" to "5",
		"-(5)" to "-5",
		"+5" to "5",
		"-+5" to "-5",
		"2 * -3" to "-6",
		"2 - -3" to "5",
		"2-1" to "1",
		"2 ** -2.0 * 4" to "1.0",
		"2.0 ** -2 ** 2" to "0.0625",
		"~~5" to "5",
		"~-5" to "4",
		"-~5" to "6",
		"~(int) 5.5" to "-6",
		"-2147483648 + 0" to "-2147483648",
	)

	@Test
	fun `数値型どうしをキャストする`() {
		val values = listOf("-3b", "-3s", "-3", "-3l", "-3.9", "-3.9d")
		for (value in values) {
			for (type in listOf("byte", "short", "int", "long")) assertPrinted("($type) $value" to "-3")
		}
		assertPrinted(
			"(float) -3b" to "-3.0",
			"(double) -3s" to "-3.0",
			"(float) 16777217" to "16777216.0",
			"(double) 16777217" to "16777217.0",
			"(float) 9007199254740993l" to "9007199000000000.0",
			"(double) 9007199254740993l" to "9007199254740992.0",
			"(float) 0.1d" to "0.1",
			"(int) 3.9" to "3",
			"(byte) 200" to "-56",
			"(short) 70000" to "4464",
			"(int) 4294967297l" to "1",
			"(byte) 511l" to "-1",
			"(long) -1" to "-1",
			"(int) (byte) 300" to "44",
			"(int) (long) 5.5d" to "5",
		)
	}

	@Test
	fun `小数を整数へキャストするとき、範囲を超えた値と NaN を変換する`() {
		assertPrinted(
			"val inf = 1.0 / 0.0\nval nan = 0.0d / 0.0d\n",
			"(int) 1e10" to "2147483647",
			"(int) -1e10d" to "-2147483648",
			"(long) inf" to "9223372036854775807",
			"(long) -1e30d" to "-9223372036854775808",
			"(byte) 300.7" to "44",
			"(short) 1e10" to "-1",
			"(byte) -1e10d" to "0",
			"(int) nan" to "0",
			"(long) nan" to "0",
			"(byte) nan" to "0",
			"(float) nan" to "NaN",
			"(double) inf" to "Infinity",
			"(float) 1e300d" to "Infinity",
		)
	}

	@Test
	fun `char と整数型を、文字コードでキャストする`() = assertPrinted(
		"(int) 'a'" to "97",
		"(char) 97" to "a",
		"(char) 98b" to "b",
		"(char) 12354s" to "あ",
		"(char) 65633l" to "a",
		"(long) 'あ'" to "12354",
		"(byte) 'あ'" to "66",
		"(short) '\\uffff'" to "-1",
		"(int) '\\uffff'" to "65535",
		"(int) (char) -1" to "65535",
		"(char) ((int) 'a' + 1)" to "b",
		"(char) 97.9d" to "a",
	)

	@Test
	fun `同じ型へのキャストは、値を変えない`() = assertPrinted(
		"(bool) true" to "true",
		"(string) \"a\"" to "a",
		"(char) 'a'" to "a",
		"(double) 0.1d" to "0.1",
	)

	@Test
	fun `変換できない型へのキャストをエラーにする`() {
		val values = mapOf(
			"bool" to "true", "char" to "'a'", "byte" to "1b", "short" to "1s", "int" to "1",
			"long" to "1l", "float" to "1.0f", "double" to "1.0d", "string" to "\"1\"",
		)

		for ((from, value) in values) {
			for (to in values.keys) {
				val source = "\$ print(($to) $value)"
				if (from == to || setOf(from, to).none { it == "bool" || it == "string" }) {
					ScriptTestKit().load(source)
				} else {
					assertErrors(source, error(1, ErrorKind.INVALID_CAST, from, to))
				}
			}
		}
	}

	@Test
	fun `括弧で囲んだ名前の後の符号を、計算として読む`() = assertPrinted(
		"val data = 5\nval x = 7\n",
		"(x) - 1" to "6",
		"(data) + 1" to "6",
		"(x) * -(data)" to "-35",
		"((x))" to "7",
	)

	@Test
	fun `クラスへのキャストを、値の始まりによらずキャストとして読む`() {
		for (value in listOf("(1)", "1", "\"a\"", "~1", "!true", "true")) {
			assertErrors("\$ (Player) $value", error(1, ErrorKind.UNKNOWN_CLASS, "Player"))
			assertErrors("\$ (Player?) $value", error(1, ErrorKind.UNKNOWN_CLASS, "Player"))
		}
		assertErrors("\$ (int?) 1", error(1, ErrorKind.NULLABLE_PRIMITIVE, "int"))
		assertErrors("\$ (Player) :{1}", error(1, ErrorKind.UNKNOWN_FUNCTION, "literal"), error(1, ErrorKind.UNKNOWN_CLASS, "Player"))
		assertErrors("val x = 1\n\$ (x) !is Player", error(2, ErrorKind.UNKNOWN_CLASS, "Player"))
	}

	@Test
	fun `まだ対応していない型へのキャストを、そのことを示すエラーにする`() {
		val errors = mapOf(
			"(Player[]) a" to "[",
			"(Player?[]) a" to "[",
			"(List<Int>) a" to "<",
			"(List<List<Int>>?) a" to "<",
			"(Map<String, Int>) a" to "<",
			"((int) -> bool) a" to "->",
			"((Entity, int) -> Void) a" to "->",
			"(int[]) 1" to "[",
			"(a[]?[]) 1" to "[",
		)

		assertErrors(
			errors.keys.joinToString("\n") { "\$ $it" },
			*errors.values.mapIndexed { index, text -> error(index + 1, ErrorKind.UNSUPPORTED_SYNTAX, text) }
				.toTypedArray(),
		)
	}

	@Test
	fun `プリミティブ型に使えない演算子を、エラーにする`() {
		for (operator in listOf("in", "!in", "..", "..<")) {
			assertErrors("\$ 1 $operator 1", error(1, ErrorKind.INVALID_OPERANDS, operator, "int", "int"))
			assertErrors("val x = 1\n\$ (x) $operator 1", error(2, ErrorKind.INVALID_OPERANDS, operator, "int", "int"))
		}
	}

	@Test
	fun `表に無い型の組み合わせをエラーにする`() {
		val values = mapOf(
			"bool" to "true", "char" to "'a'", "byte" to "1b", "short" to "1s", "int" to "1",
			"long" to "1l", "float" to "1.0f", "double" to "1.0d", "string" to "\"1\"",
		)
		val integers = setOf("byte", "short", "int", "long")
		val numbers = integers + setOf("float", "double")
		val widening = setOf("int" to "float", "int" to "double", "float" to "double")

		fun isAllowed(operator: String, left: String, right: String): Boolean {
			val converts = left == right || left to right in widening || right to left in widening
			return when (operator) {
				"<<", ">>", ">>>" -> left in integers && right == "int"
				"&", "|", "^" -> left in integers && left == right
				"&&", "||" -> left == "bool" && right == "bool"
				"==", "!=" -> converts
				"<", "<=", ">", ">=" -> converts && left != "bool" && left != "string"
				else -> left in numbers && right in numbers && converts || operator == "+" && left == "string" && right == "string"
			}
		}

		val operators = listOf(
			"+", "-", "*", "/", "%", "**", "&", "|", "^", "<<", ">>", ">>>",
			"==", "!=", "<", "<=", ">", ">=", "&&", "||",
		)
		for (operator in operators) {
			for ((left, leftValue) in values) {
				for ((right, rightValue) in values) {
					val source = "\$ $leftValue $operator $rightValue"
					if (isAllowed(operator, left, right)) {
						ScriptTestKit().load(source)
					} else {
						assertErrors(source, error(1, ErrorKind.INVALID_OPERANDS, operator, left, right))
					}
				}
			}
		}
		for ((type, value) in values) {
			for ((operator, allowed) in mapOf("-" to numbers, "+" to numbers, "~" to integers, "#" to numbers + "string", "!" to setOf("bool"))) {
				val source = "\$ $operator($value)"
				if (type in allowed) {
					ScriptTestKit().load(source)
				} else {
					assertErrors(source, error(1, ErrorKind.INVALID_OPERAND, operator, type))
				}
			}
		}
	}

	@Test
	fun `計算の結果の型は、自動変換の後の型になる`() {
		val types = mapOf(
			"1b + 1b" to "byte", "1s * 1s" to "short", "1 / 1" to "int", "1l ** 1l" to "long", "1 + 1.0" to "float",
			"1.0 - 1d" to "double", "1b << 1" to "byte", "1l >>> 1" to "long", "~1s" to "short", "-1b" to "byte",
			"#1b" to "byte", "#1s" to "short", "#1" to "int", "#1l" to "long", "#1.0" to "float", "#1d" to "double", "#\"a\"" to "int",
			"\"a\" + \"b\"" to "string", "(short) 1" to "short",
		)

		for ((expression, type) in types) {
			assertErrors("val x: bool = $expression", error(1, ErrorKind.TYPE_MISMATCH, "bool", type))
		}
	}

	@Test
	fun `間違いのある値の計算とキャストに、エラーを追加しない`() {
		assertErrors(
			"val s: string = -(1 + (int) x * 2b) + 1",
			error(1, ErrorKind.UNKNOWN_VARIABLE, "x"),
		)
		assertErrors("\$ x * 3000000000", error(1, ErrorKind.UNKNOWN_VARIABLE, "x"))
		assertErrors("\$ -true + 1b", error(1, ErrorKind.INVALID_OPERAND, "-", "bool"))
		assertErrors("\$ 1 + print(1)", error(1, ErrorKind.NO_RETURN_VALUE))
	}

	@Test
	fun `符号の付かない最小値を、範囲のエラーにする`() {
		for (expression in listOf("-(2147483648)", "-2147483648 ** 1", "-+2147483648", "0 - 2147483648")) {
			assertErrors("\$ $expression", error(1, ErrorKind.NUMBER_OUT_OF_RANGE, "2147483648", "int"))
		}
	}

	@Test
	fun `整数の 0 での割り算と、負の指数で、例外を起こす`() {
		val messages = mapOf(
			"1 / 0" to "division by zero",
			"1 % 0" to "division by zero",
			"1b / 0b" to "division by zero",
			"1s % 0s" to "division by zero",
			"1l / 0l" to "division by zero",
			"1l % 0l" to "division by zero",
			"2 ** -1" to "negative exponent",
			"1 ** -1" to "negative exponent",
			"0 ** -1" to "negative exponent",
			"2b ** -1b" to "negative exponent",
			"2l ** -1l" to "negative exponent",
		)

		for ((expression, message) in messages) {
			val kit = ScriptTestKit()
			kit.load("say before\n\$ print($expression)\nsay after")

			val exception = assertFailsWith<McvmRuntimeException>(expression) { kit.run() }

			assertEquals("mcvm.lang.ArithmeticException", exception.exceptionClassName, expression)
			assertEquals(message, exception.exceptionMessage, expression)
			assertEquals(listOf("say before"), kit.commands, expression)
		}
	}

	@Test
	fun `計算した値を捨てても、スタックに残らない`() {
		val expressions = listOf(
			"1b >>> 1", "2 ** 3", "1l << 2", "1.5d % 1", "(int) 1l", "(double) 1", "\"a\" + \"b\"", "1 < 2", "1l == 2l",
			"\"a\" != \"b\"", "!true", "true && false", "true || false",
		)
		for (expression in expressions) {
			val kit = ScriptTestKit()
			// 値がスタックに残っていれば、1,024 個の上限を超えて例外になる。
			kit.load("\$ $expression\n".repeat(2000) + "\$ print(1)")

			kit.run()

			assertEquals(listOf("1"), kit.printed, expression)
		}
	}

	@Test
	fun `数値、char、bool、文字列を比べる`() {
		// 左が小さい、等しい、大きい場合の値。
		val values = listOf(
			listOf("-1b", "2b"), listOf("-1s", "2s"), listOf("-2147483648", "2147483647"),
			listOf("-9223372036854775808l", "9223372036854775807l"), listOf("-0.5", "0.25"),
			listOf("-0.5d", "0.25d"), listOf("'a'", "'あ'"), listOf("1", "1.5"), listOf("1.5", "2.5d"),
			listOf("-1", "0.5d"),
		)
		for ((small, large) in values) {
			assertPrinted(
				"$small < $large" to "true", "$small < $small" to "false", "$large < $small" to "false",
				"$small <= $large" to "true", "$small <= $small" to "true", "$large <= $small" to "false",
				"$small > $large" to "false", "$small > $small" to "false", "$large > $small" to "true",
				"$small >= $large" to "false", "$small >= $small" to "true", "$large >= $small" to "true",
				"$small == $large" to "false", "$small == $small" to "true",
				"$small != $large" to "true", "$small != $small" to "false",
			)
		}
		for ((first, second) in listOf("true" to "false", "\"a\"" to "\"A\"", "\"\"" to "\"b\"")) {
			assertPrinted(
				"$first == $first" to "true", "$first == $second" to "false", "$second == $first" to "false",
				"$first != $first" to "false", "$first != $second" to "true",
			)
		}
		assertPrinted(
			"val ab = \"ab\"\nval d = 0.1d\nval f = 0.1\nval big = 16777217\n",
			// 別々に作った文字列も、内容で比べる。
			"\"a\" + \"b\" == ab" to "true",
			"d == 0.1" to "true",
			"0.1 == d" to "true",
			"d == f" to "false",
			"big == 16777216.0" to "true",
			"big == 16777216.0d" to "false",
			"0.0 == -0.0" to "true",
			"-0.0d < 0.0d" to "false",
			"(1b == 1b) == true" to "true",
		)
	}

	@Test
	fun `NaN との比較は、!= だけが true になる`() {
		val prelude = "val f = 0.0 / 0.0\nval d = 0.0d / 0.0d\nval inf = 1.0 / 0.0\n"
		for ((left, right) in listOf("f" to "f", "f" to "1", "1.0" to "f", "d" to "d", "d" to "1.0", "2" to "d", "f" to "d", "f" to "inf")) {
			assertPrinted(
				prelude,
				"$left == $right" to "false", "$left != $right" to "true",
				"$left < $right" to "false", "$left <= $right" to "false",
				"$left > $right" to "false", "$left >= $right" to "false",
				"!($left < $right)" to "true",
			)
		}
	}

	@Test
	fun `bool の否定、かつ、またはを計算する`() = assertPrinted(
		"!true" to "false", "!false" to "true", "!!true" to "true",
		"true && true" to "true", "true && false" to "false", "false && true" to "false", "false && false" to "false",
		"true || true" to "true", "true || false" to "true", "false || true" to "true", "false || false" to "false",
	)

	@Test
	fun `&& と 二重の縦線は、必要なときだけ右側を計算する`() {
		assertPrinted(
			"var n = 0\n",
			"false && 1 / 0 == 0" to "false",
			"true || 1 / 0 == 0" to "true",
			"false && 1 / 0 == 0 || true" to "true",
			"(true || 1 / 0 == 0) && (false || true)" to "true",
			"false && ++n == 1" to "false",
			"n" to "0",
			"true && ++n == 1" to "true",
			"false || ++n == 2" to "true",
			"true || ++n == 3" to "true",
			"n" to "2",
		)
		for (expression in listOf("true && 1 / 0 == 0", "false || 1 / 0 == 0")) {
			val kit = ScriptTestKit()
			kit.load("\$ $expression")
			assertFailsWith<McvmRuntimeException>(expression) { kit.run() }
		}
	}

	@Test
	fun `比較、論理演算、代入の優先順位と結合性に従って計算する`() {
		assertPrinted(
			"var x = 1\nvar y = 2\nvar b = false\n",
			"1 | 2 < 4" to "true",
			"6 & 3 == 2" to "true",
			"1 + 1 == 2" to "true",
			"x < y == y > x" to "true",
			"!b == true" to "true",
			"!b && b" to "false",
			"true || true && false" to "true",
			"false && false || true" to "true",
			"false == false && true" to "true",
			"(b = x == 1 || false)" to "true",
			"b" to "true",
			"x+++y" to "3",
			"x---y" to "0",
			"-x++" to "-1",
			"x" to "2",
			"- -x" to "2",
			"-++x" to "-3",
			"~x++" to "-4",
			"~x**2" to "25",
			"--x ** 2" to "9",
			"x++ ** 2" to "9",
			"2 ** --x" to "8",
			"(int) x++ * 2" to "6",
			"x - --x" to "1",
			"(x=-1)" to "-1",
			"(x) - 1" to "-2",
		)
	}

	@Test
	fun `続けて書いた比較をエラーにする`() {
		val errors = mapOf(
			"1 < 2 < 3" to "<", "1 < 2 >= 3" to ">=", "1 == 1 == true" to "==", "1 != 2 == true" to "==",
			"1 == 2 < 3 != true" to "!=", "true && 1 > 2 <= 3" to "<=",
		)
		for ((expression, operator) in errors) {
			assertErrors("\$ $expression", error(1, ErrorKind.CHAINED_COMPARISON, operator))
		}
		assertPrinted("(1 < 2) == true" to "true", "true == (1 == 1)" to "true", "1 < 2 && 2 < 3" to "true")
	}

	@Test
	fun `代入した値を、式の値として使う`() = assertPrinted(
		"var x = 0\nvar y = 0\nvar l = 0l\nvar f = 0.0\nvar d = 0d\nvar s = \"\"\nvar b = false\nvar c = 'a'\n",
		"(x = 5)" to "5",
		"(x = y = 3) + x + y" to "9",
		"(l = 4l)" to "4",
		"(d = f = 0.1)" to "0.10000000149011612",
		"(d = 0.1)" to "0.1",
		"(f = 2)" to "2.0",
		"(s = \"a\") + s" to "aa",
		"(b = true)" to "true",
		"(c = 'b')" to "b",
		"(x) = 8" to "8",
		"x" to "8",
		"x += y += 2" to "13",
		"y" to "5",
	)

	@Test
	fun `複合代入を、すべての演算子で計算する`() {
		assertPrinted(
			"var x = 7\n",
			"x += 5" to "12", "x -= 2" to "10", "x *= 3" to "30", "x /= 4" to "7", "x %= 4" to "3", "x **= 3" to "27",
			"x &= 26" to "26", "x |= 5" to "31", "x ^= 16" to "15", "x <<= 2" to "60", "x >>= 1" to "30",
			"(x = -1)" to "-1", "x >>>= 28" to "15", "x -= 1 + 2" to "12", "x" to "12",
		)
		assertPrinted(
			"var b = 127b\nvar t = 1s\nvar l = 1l\nvar f = 0.5\nvar d = 0.5d\nvar s = \"a\"\nval i = 2\n",
			"b += 1b" to "-128", "b >>>= 7" to "1", "b <<= i" to "4", "t -= 2s" to "-1", "l <<= 40" to "1099511627776",
			"l += 1l" to "1099511627777",
			"f += 1" to "1.5", "f *= i" to "3.0", "d += i" to "2.5", "d += f" to "5.5", "(d = 0)" to "0.0",
			"d += 0.1" to "0.1", "d -= -0.1" to "0.2", "s += \"b\"" to "ab", "s += s" to "abab",
		)
	}

	@Test
	fun `自動で変換できない複合代入をエラーにする`() {
		val mismatches = mapOf(
			"i += 1.0" to listOf("int", "float"), "i *= 1d" to listOf("int", "double"), "f += 0.1d" to listOf("float", "double"),
		)
		val operands = mapOf(
			"b += 1" to listOf("+", "byte", "int"), "l -= 1" to listOf("-", "long", "int"), "i <<= 1l" to listOf("<<", "int", "long"),
			"f &= 1" to listOf("&", "float", "int"), "s += 1" to listOf("+", "string", "int"), "s -= \"a\"" to listOf("-", "string", "string"),
			"o &= true" to listOf("&", "bool", "bool"), "c += 'a'" to listOf("+", "char", "char"),
		)
		val prelude = "var i = 1;var b = 1b;var l = 1l;var f = 1.0;var s = \"\";var o = true;var c = 'a';".replace(';', '\n')

		for ((assignment, types) in mismatches) {
			assertErrors("$prelude\$ $assignment", error(8, ErrorKind.TYPE_MISMATCH, *types.toTypedArray()))
		}
		for ((assignment, args) in operands) {
			assertErrors("$prelude\$ $assignment", error(8, ErrorKind.INVALID_OPERANDS, *args.toTypedArray()))
		}
		assertErrors("${prelude}val x: bool = i = 1", error(8, ErrorKind.TYPE_MISMATCH, "bool", "int"))
		assertErrors("$prelude\$ i = 3000000000", error(8, ErrorKind.NUMBER_OUT_OF_RANGE, "3000000000", "int"))
		assertErrors("$prelude\$ i += print(1)", error(8, ErrorKind.NO_RETURN_VALUE))
	}

	@Test
	fun `すべての数値型の変数を増減し、前置と後置の値を返す`() {
		val ranges = listOf(
			listOf("127b", "127", "-128"), listOf("32767s", "32767", "-32768"),
			listOf("2147483647", "2147483647", "-2147483648"),
			listOf("9223372036854775807l", "9223372036854775807", "-9223372036854775808"),
			listOf("0.5", "0.5", "1.5"), listOf("-0.25d", "-0.25", "0.75"),
		)
		for ((value, before, after) in ranges) {
			assertPrinted("var x = $value\n", "x++" to before, "x" to after)
			assertPrinted("var x = $value\n", "++x" to after, "x" to after)
			assertPrinted("var x = $value\n\$ x++\n", "x--" to after, "x" to before)
			assertPrinted("var x = $value\n\$ ++x\n", "--x" to before, "x" to before, "(x)++" to before)
		}
	}

	@Test
	fun `増減できない値をエラーにする`() {
		for ((type, value) in mapOf("bool" to "true", "char" to "'a'", "string" to "\"\"")) {
			assertErrors("var x = $value\n\$ x++\n\$ --x", error(2, ErrorKind.INVALID_OPERAND, "++", type), error(3, ErrorKind.INVALID_OPERAND, "--", type))
		}
		assertErrors(
			"val x = 1\n\$ x++\n\$ --x\n\$ x += 1\n\$ print(1 + (x = 2))\n\$ y++\n\$ y += z",
			error(2, ErrorKind.READ_ONLY_VARIABLE, "x"),
			error(3, ErrorKind.READ_ONLY_VARIABLE, "x"),
			error(4, ErrorKind.READ_ONLY_VARIABLE, "x"),
			error(5, ErrorKind.READ_ONLY_VARIABLE, "x"),
			error(6, ErrorKind.UNKNOWN_VARIABLE, "y"),
			error(7, ErrorKind.UNKNOWN_VARIABLE, "y"),
			error(7, ErrorKind.UNKNOWN_VARIABLE, "z"),
		)
		assertErrors("var x = 1 2\n\$ x++\n\$ x += \"a\"\n\$ x && !x < 1", error(1, ErrorKind.UNEXPECTED_TOKEN, "2"))
	}

	@Test
	fun `変数以外への代入と増減を、専用のエラーにする`() {
		val errors = mapOf(
			"1 = 2" to "=", "1 += 2" to "+=", "f() = 1" to "=", "x + 1 = 2" to "=", "-x = 1" to "=", "(int) x = 1" to "=",
			"\"a\" = 1" to "=", "x == 1 = true" to "=", "true || b = true" to "=", "!b = true" to "=", "(x = 1) = 2" to "=", "true >>>= 1" to ">>>=",
			"1++" to "++", "--1" to "--", "f()--" to "--", "x++++" to "++", "++x++" to "++", "++-x" to "++", "++x = 1" to "=",
			"-5++" to "++", "(x + 1)++" to "++", "++(int) x" to "++",
		)
		for ((expression, operator) in errors) {
			assertErrors("var x = 1\nvar b = true\n\$ $expression", error(3, ErrorKind.INVALID_ASSIGNMENT_TARGET, operator))
		}
	}

	@Test
	fun `代入と増減を含む式も、左から順に計算する`() = assertPrinted(
		"var x = 1\nvar l = 1l\nvar s = \"a\"\n",
		"x + (x = 5)" to "6",
		"(x = 2) * x + x++" to "6",
		"(x = x++ + ++x)" to "8",
		"x" to "8",
		"x += (x = 5)" to "13",
		"(x = x++)" to "13",
		"x" to "13",
		"x++ == x" to "false",
		"l + (l = 5l) + l" to "11",
		"l += l++ + l" to "16",
		"s + (s = \"b\") + s" to "abb",
		"s += (s = \"c\")" to "bc",
	)

	@Test
	fun `閉じた括弧の中で改行した代入の間違いを、その行のエラーにする`() = assertErrors(
		"val x = 1\n\$ (\n\tx\n\t+= 1)\n\$ (1\n\t= 2)\n\$ (1 < 2\n\t< 3)\n\$ (1 +\n\ty++)",
		error(3, ErrorKind.READ_ONLY_VARIABLE, "x"),
		error(6, ErrorKind.INVALID_ASSIGNMENT_TARGET, "="),
		error(8, ErrorKind.CHAINED_COMPARISON, "<"),
		error(10, ErrorKind.UNKNOWN_VARIABLE, "y"),
	)

	@Test
	fun `代入と増減の値を捨てても、スタックに残らない`() {
		val statements = listOf(
			"i = 1", "l = 2l", "s = \"b\"", "i += 1", "i++", "--l", "d++", "d -= 1", "s += \"\"", "i = i = 1",
			"1 + (i = 1)", "(l = 1l) + l++", "(s = \"c\") + s", "i == 0 && i++ == 0",
		)
		for (statement in statements) {
			val kit = ScriptTestKit()
			kit.load("var i = 0\nvar l = 0l\nvar d = 0d\nvar s = \"a\"\n" + "\$ $statement\n".repeat(1100) + "\$ print(1)")

			kit.run()

			assertEquals(listOf("1"), kit.printed, statement)
		}
	}

	private fun assertPrinted(vararg expected: Pair<String, String>) = assertPrinted("", *expected)

	/** [prelude] の後で、それぞれの式を表示する。 */
	private fun assertPrinted(prelude: String, vararg expected: Pair<String, String>) {
		val kit = ScriptTestKit()
		kit.load(prelude + expected.joinToString("\n") { (expression) -> "\$ print($expression)" })

		kit.run()

		assertEquals(expected.toList(), expected.map { it.first }.zip(kit.printed))
	}

	private fun assertErrors(source: String, vararg expected: CompileError) =
		assertEquals(expected.toList(), ScriptTestKit().compileErrors(source), source)

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())
}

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
	fun `まだ対応していない型へのキャストを、そのことを示すエラーにする`() {
		val errors = mapOf(
			"(Player) entity" to "(Player)",
			"(Player) (1)" to "(Player)",
			"(Player) 1" to "(Player)",
			"(Player) \"a\"" to "(Player)",
			"(Player) ~1" to "(Player)",
			"(Player) this" to "(Player)",
			"(int[]) 1" to "[",
			"(int?) 1" to "?",
			"(data)[0]" to "[",
			"(data) in 1" to "in",
		)

		assertErrors(
			errors.keys.joinToString("\n") { "\$ $it" },
			*errors.values.mapIndexed { index, text -> error(index + 1, ErrorKind.UNSUPPORTED_SYNTAX, text) }
				.toTypedArray(),
		)
	}

	@Test
	fun `まだ対応していない演算子を、そのことを示すエラーにする`() {
		val binary = listOf(
			"==", "!=", "===", "!==", "<", "<=", ">", ">=", "&&", "||", "=", "+=", "-=", "*=", "/=", "%=", "**=",
			"&=", "|=", "^=", "<<=", ">>=", ">>>=", "in", "is",
		)
		val prefix = listOf("!", "++", "--", "#")

		for (operator in binary) {
			assertErrors("\$ 1 $operator 1", error(1, ErrorKind.UNSUPPORTED_SYNTAX, operator))
		}
		for (operator in prefix) {
			assertErrors("\$ 1 + $operator 1", error(1, ErrorKind.UNSUPPORTED_SYNTAX, operator))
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
				else -> left in numbers && right in numbers && converts || operator == "+" && left == "string" && right == "string"
			}
		}

		for (operator in listOf("+", "-", "*", "/", "%", "**", "&", "|", "^", "<<", ">>", ">>>")) {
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
			for (operator in listOf("-", "+", "~")) {
				val source = "\$ $operator($value)"
				if (type in if (operator == "~") integers else numbers) {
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
		for (expression in listOf("1b >>> 1", "2 ** 3", "1l << 2", "1.5d % 1", "(int) 1l", "(double) 1", "\"a\" + \"b\"")) {
			val kit = ScriptTestKit()
			// 値がスタックに残っていれば、1,024 個の上限を超えて例外になる。
			kit.load("\$ $expression\n".repeat(2000) + "\$ print(1)")

			kit.run()

			assertEquals(listOf("1"), kit.printed, expression)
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

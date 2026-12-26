// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class LiteralTest {
	@Test
	fun `接尾辞で、数値の型を選ぶ`() = assertPrinted(
		"0" to "0",
		"10" to "10",
		"007" to "7",
		"2l" to "2",
		"2L" to "2",
		"2b" to "2",
		"2B" to "2",
		"0b" to "0",
		"3s" to "3",
		"3S" to "3",
		"2.0" to "2.0",
		"2f" to "2.0",
		"2.5F" to "2.5",
		"3d" to "3.0",
		"3.25D" to "3.25",
	)

	@Test
	fun `接尾辞なしの小数は、float の精度になる`() = assertPrinted(
		"0.123456789" to "0.12345679",
		"0.123456789f" to "0.12345679",
		"0.123456789d" to "0.123456789",
	)

	@Test
	fun `各型の最小値と最大値を読む`() = assertPrinted(
		"-128b" to "-128",
		"127b" to "127",
		"-32768s" to "-32768",
		"32767s" to "32767",
		"-2147483648" to "-2147483648",
		"2147483647" to "2147483647",
		"-9223372036854775808l" to "-9223372036854775808",
		"9223372036854775807l" to "9223372036854775807",
		"3.4028235e38" to "340282350000000000000000000000000000000.0",
		"1.4e-45" to "0.${"0".repeat(44)}14",
		"1.7976931348623157e308d" to "17976931348623157${"0".repeat(292)}.0",
		"4.9e-324d" to "0.${"0".repeat(323)}49",
	)

	@Test
	fun `16 進数と 2 進数を読む`() = assertPrinted(
		"0x2" to "2",
		"0xFf" to "255",
		"0x1bdf" to "7135",
		"0x7FFFFFFF" to "2147483647",
		"-0x80000000" to "-2147483648",
		"0x7FFFs" to "32767",
		"0x7FFFFFFFFFFFFFFFL" to "9223372036854775807",
		"0b110" to "6",
		"0b110b" to "6",
		"-0b10000000b" to "-128",
		"0b11s" to "3",
		"0b11l" to "3",
		"0b11d" to "3.0",
	)

	@Test
	fun `16 進数の数字に含まれる 0b を、2 進数の接頭辞と区別する`() = assertPrinted(
		"0x0b" to "11",
		"0x10b" to "267",
		"-0x10b" to "-267",
		"0x10bL" to "267",
		"0x10bp3" to "2136.0",
		"-0x10bp3" to "-2136.0",
		"0x0bp1d" to "22.0",
		"0x10b1p0" to "4273.0",
	)

	@Test
	fun `指数表記の数値を、小数として読む`() = assertPrinted(
		"2.0e5" to "200000.0",
		"1e3" to "1000.0",
		"1e+3d" to "1000.0",
		"25e-1" to "2.5",
		"0x1Ap-12" to "0.0063476562",
		"0x1Ap-12d" to "0.00634765625",
		"0x1p3f" to "8.0",
		"0b10p+5" to "64.0",
		"0b11p-1d" to "1.5",
		"0e999" to "0.0",
		"0x0p-9999" to "0.0",
	)

	@Test
	fun `小数を、指数表記を使わず、小数部を省かずに表示する`() = assertPrinted(
		"0.1" to "0.1",
		"-0.0" to "-0.0",
		"-0" to "0",
		"0.00001" to "0.00001",
		"-0.00001d" to "-0.00001",
		"12345678.0" to "12345678.0",
		"1e10" to "10000000000.0",
		"-1.5e10d" to "-15000000000.0",
		"1.25e-7d" to "0.000000125",
	)

	@Test
	fun `bool の値と、括弧で囲んだ値を読む`() = assertPrinted(
		"true" to "true",
		"false" to "false",
		"(1)" to "1",
		"((-2.5d))" to "-2.5",
		"- 3" to "-3",
	)

	@Test
	fun `型の範囲に収まらない数値を、型の名前つきでエラーにする`() {
		val types = mapOf(
			"128b" to "byte",
			"-129b" to "byte",
			"0b11111111b" to "byte",
			"32768s" to "short",
			"-32769S" to "short",
			"0xFFFFs" to "short",
			"2147483648" to "int",
			"-2147483649" to "int",
			"0xFFFFFFFF" to "int",
			"9223372036854775808l" to "long",
			"-9223372036854775809L" to "long",
			"0xFFFFFFFFFFFFFFFFl" to "long",
			"9".repeat(1000) to "int",
			"3.5e38" to "float",
			"-3.5e38f" to "float",
			"0x1p128" to "float",
			"1e-50" to "float",
			"0x1p-200" to "float",
			"1.8e308d" to "double",
			"1e-400d" to "double",
			"0xbp-2000d" to "double",
			"0x0e1p-2000d" to "double",
			"1e99999999999d" to "double",
		)

		assertEquals(
			types.entries.mapIndexed { index, (literal, type) ->
				error(index + 1, ErrorKind.NUMBER_OUT_OF_RANGE, literal, type)
			},
			compileErrors(types.keys.joinToString("\n") { "\$ print($it)" }),
		)
	}

	@Test
	fun `数値として正しくない表記をエラーにする`() {
		val literals = listOf(
			"12abc", "1_000", "0x", "0xG", "0b12", "0x1Fp", "0b1p", "1e", "1.5s", "1.5b", "1e3l", "0x1p3s", "2ll",
		)

		assertEquals(
			literals.mapIndexed { index, literal -> error(index + 1, ErrorKind.INVALID_NUMBER, literal) },
			compileErrors(literals.joinToString("\n") { "\$ print($it)" }),
		)
	}

	private fun assertPrinted(vararg expected: Pair<String, String>) {
		val kit = ScriptTestKit()
		kit.load(expected.joinToString("\n") { (literal) -> "\$ print($literal)" })

		kit.run()

		assertEquals(expected.toList(), expected.map { it.first }.zip(kit.printed))
	}

	private fun compileErrors(source: String): List<CompileError> = ScriptTestKit().compileErrors(source)

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())
}

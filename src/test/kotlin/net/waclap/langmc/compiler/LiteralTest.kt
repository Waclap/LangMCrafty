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
	fun `接尾辞の無いリテラルを、最初から必要な型の値として読む`() {
		val literals = listOf(
			Triple("double", "0.1", "0.1"),
			Triple("double", "-0.1", "-0.1"),
			Triple("double", "((0.1))", "0.1"),
			Triple("double", "(- 0.1)", "-0.1"),
			Triple("double", "1e39", "1${"0".repeat(39)}.0"),
			Triple("double", "16777217", "16777217.0"),
			Triple("double", "9007199254740991", "9007199254740991.0"),
			Triple("double", "0xFFFFFFFF", "4294967295.0"),
			Triple("float", "2147483648", "2147483600.0"),
			Triple("float", "(-3)", "-3.0"),
			Triple("float", "0b101", "5.0"),
			Triple("float", "0x10b", "267.0"),
			// 接尾辞があれば、その型で読んでから変換する。
			Triple("double", "0.1f", "0.10000000149011612"),
		)
		val kit = ScriptTestKit()
		kit.load(
			literals.withIndex().joinToString("\n") { (index, literal) ->
				val (type, text) = literal
				"val a$index: $type = $text\nvar b$index: $type = 0\n\$ b$index = $text\n\$ print(a$index)\n\$ print(b$index)"
			},
		)

		kit.run()

		assertEquals(literals.flatMap { (_, _, text) -> listOf(text, text) }, kit.printed)
	}

	@Test
	fun `必要な型に収まらないリテラルを、その型の範囲のエラーにする`() {
		assertEquals(
			listOf(
				error(1, ErrorKind.NUMBER_OUT_OF_RANGE, "1e39", "float"),
				error(2, ErrorKind.NUMBER_OUT_OF_RANGE, "9".repeat(39), "float"),
				error(3, ErrorKind.NUMBER_OUT_OF_RANGE, "1e400", "double"),
				error(4, ErrorKind.NUMBER_OUT_OF_RANGE, "2147483648", "int"),
			),
			compileErrors(
				"val a: float = 1e39\nval b: float = ${"9".repeat(39)}\nval c: double = 1e400\nval d: long = 2147483648",
			),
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

	@Test
	fun `1 行の文字列を読む`() = assertPrinted(
		"\"\"" to "",
		"\"hello, world\"" to "hello, world",
		"\"  a\tb  \"" to "  a\tb  ",
		"\"// # /* ' ) 😀\"" to "// # /* ' ) 😀",
		"(\"a\")" to "a",
	)

	@Test
	fun `文字列と char のエスケープを、対応する文字に変換する`() {
		val escapes = mapOf(
			"\\n" to "\n",
			"\\t" to "\t",
			"\\r" to "\r",
			"\\\"" to "\"",
			"\\'" to "'",
			"\\\\" to "\\",
			"\\$" to "$",
			"\\u3042" to "あ",
			"\\u00e9" to "é",
			"\\u00E9" to "é",
			"\\u000a" to "\n",
			"\\u0022" to "\"",
		)
		for ((escape, text) in escapes) {
			assertPrinted(
				"'$escape'" to text,
				"\"$escape\"" to text,
				"\"a${escape}b\"" to "a${text}b",
				"$QUOTES$escape$QUOTES" to text,
			)
		}
		assertPrinted(
			"\"\\\\n\"" to "\\n",
			"\"\\\\\\\"\"" to "\\\"",
			"\"\\ud83d\\ude00\"" to "😀",
			"\"\\u00411\"" to "A1",
		)
	}

	@Test
	fun `埋め込みにならないドル記号を、文字として扱う`() = assertPrinted(
		"\"$5\"" to "$5",
		"\"100$\"" to "100$",
		"\"$ $$ \$あ $-\"" to "$ $$ \$あ $-",
		"\"\\\$name\"" to "\$name",
		"\"\\\${name}\"" to "\${name}",
		"$QUOTES$5 \\\$name$QUOTES" to "$5 \$name",
		"'$'" to "$",
	)

	@Test
	fun `char を読む`() = assertPrinted(
		"'a'" to "a",
		"'あ'" to "あ",
		"' '" to " ",
		"'\"'" to "\"",
		"'{'" to "{",
		"'\\uffff'" to "\uffff",
	)

	@Test
	fun `複数行の文字列の記号で囲んだ 1 行の文字列を読む`() = assertPrinted(
		QUOTES + QUOTES to "",
		"$QUOTES a $QUOTES" to " a ",
		"$QUOTES  $QUOTES" to "  ",
		"$QUOTES{\"text\":\"hello\",\"color\":\"red\"}$QUOTES" to "{\"text\":\"hello\",\"color\":\"red\"}",
		"$QUOTES\"\"a\\$QUOTES$QUOTES" to "\"\"a\"\"\"",
		"$QUOTES\"a\"$QUOTES" to "\"a\"",
	)

	@Test
	fun `複数行の文字列から、前後の改行と、閉じる記号と同じ字下げを取り除く`() {
		assertPrintedText("使い方:\n  /lmc sample.Main", "$QUOTES\n    使い方:\n      /lmc sample.Main\n    $QUOTES")
		assertPrintedText("a\n\tb", "$QUOTES\n\t\ta\n\t\t\tb\n\t\t$QUOTES")
		assertPrintedText("  a\nb", "$QUOTES\n  a\nb\n$QUOTES")
		assertPrintedText("a\nb", "$QUOTES\r\n  a\r\n  b\r\n  $QUOTES")
		assertPrintedText("", "$QUOTES\n$QUOTES")
		assertPrintedText("", "$QUOTES\n\n$QUOTES")
		assertPrintedText("\n", "$QUOTES\n\n\n$QUOTES")
	}

	@Test
	fun `閉じる記号の前に文字があれば、字下げを取り除かない`() {
		assertPrintedText("    a\n  b", "$QUOTES\n    a\n  b$QUOTES")
		assertPrintedText("a\n   \n  b", "${QUOTES}a\n   \n  b$QUOTES")
	}

	@Test
	fun `複数行の文字列の空白だけの行は空行にし、行末の空白は残す`() {
		assertPrintedText("a  \n\n\n\nb\t", "$QUOTES\n    a  \n\n  \n      \n    b\t\n    $QUOTES")
	}

	@Test
	fun `開始の記号と同じ行の文字は、字下げを調べない`() {
		assertPrintedText("a\nb", "${QUOTES}a\n    b\n    $QUOTES")
		assertPrintedText(" a \nb", "$QUOTES a \n    b\n    $QUOTES")
	}

	@Test
	fun `字下げは、エスケープを変換する前に取り除く`() {
		assertPrintedText("a\n  b\n\tc\n ", "$QUOTES\n    a\\n  b\n    \\tc\n    \\u0020\n    $QUOTES")
	}

	@Test
	fun `複数行の文字列の中では、コメント、コマンド、インデントの規則を適用しない`() {
		val kit = ScriptTestKit()
		kit.load("say a\n\$ print($QUOTES\n# x\n\t// y\n\n  for z \\\\\n\"$QUOTES)\nsay b")

		kit.run()

		assertEquals(listOf("# x\n\t// y\n\n  for z \\\n\""), kit.printed)
		assertEquals(listOf("say a", "say b"), kit.commands)
	}

	@Test
	fun `知らないエスケープをエラーにする`() = assertErrors(
		"\"\\q\"" to error(ErrorKind.INVALID_ESCAPE, "\\q"),
		"'\\0'" to error(ErrorKind.INVALID_ESCAPE, "\\0"),
		"\"\\N\"" to error(ErrorKind.INVALID_ESCAPE, "\\N"),
		"\"\\😀\"" to error(ErrorKind.INVALID_ESCAPE, "\\😀"),
		"\"\\u12\"" to error(ErrorKind.INVALID_ESCAPE, "\\u12"),
		"\"\\u12G4\"" to error(ErrorKind.INVALID_ESCAPE, "\\u12"),
		"\"\\u+123\"" to error(ErrorKind.INVALID_ESCAPE, "\\u"),
		"'\\u'" to error(ErrorKind.INVALID_ESCAPE, "\\u"),
		"\"\\u０１２３\"" to error(ErrorKind.INVALID_ESCAPE, "\\u"),
	)

	@Test
	fun `正しくない char をエラーにする`() = assertErrors(
		"''" to error(ErrorKind.INVALID_CHAR, "''"),
		"'ab'" to error(ErrorKind.INVALID_CHAR, "'ab'"),
		"'\\n\\n'" to error(ErrorKind.INVALID_CHAR, "'\\n\\n'"),
		"'😀'" to error(ErrorKind.INVALID_CHAR, "'😀'"),
		"'\$name'" to error(ErrorKind.INVALID_CHAR, "'\$name'"),
	)

	@Test
	fun `同じ行で閉じられていない文字列と char をエラーにする`() = assertErrors(
		"\"abc" to error(ErrorKind.UNCLOSED_QUOTE, "\""),
		"\"abc\\\"" to error(ErrorKind.UNCLOSED_QUOTE, "\""),
		"\"abc\\" to error(ErrorKind.UNCLOSED_QUOTE, "\""),
		"\"" to error(ErrorKind.UNCLOSED_QUOTE, "\""),
		"'a" to error(ErrorKind.UNCLOSED_QUOTE, "'"),
		"'\\'" to error(ErrorKind.UNCLOSED_QUOTE, "'"),
	)

	@Test
	fun `閉じられていない複数行の文字列を、開始の行のエラーだけにする`() {
		for (end in listOf("", "\n", "\n  \$ 1 2\n\$ \"b\"\nfor x", "\\$QUOTES")) {
			assertEquals(
				listOf(error(2, ErrorKind.UNCLOSED_QUOTE, QUOTES)),
				compileErrors("say a\n\$ print(${QUOTES}a$end"),
			)
		}
	}

	@Test
	fun `複数行の文字列の中の間違いを、その行のエラーにし、続きの行を読み飛ばす`() {
		fun assertError(expected: CompileError, vararg lines: String) = assertEquals(
			listOf(expected, error(6, ErrorKind.UNEXPECTED_TOKEN, "2")),
			compileErrors("\$ print($QUOTES\n${lines.joinToString("\n")}$QUOTES)\n\$ 1 2"),
		)

		assertError(error(3, ErrorKind.STRING_INDENT_MISMATCH), "    a", "  b", "for", "    ")
		assertError(error(4, ErrorKind.STRING_INDENT_MISMATCH), "    a", "", "\t\t\t\tb", "    ")
		assertError(error(3, ErrorKind.INVALID_ESCAPE, "\\q"), "for", "\\q", "for", "for")
		assertError(error(4, ErrorKind.INVALID_ESCAPE, "\\"), "for", "", "for \\", "for")
		assertError(error(4, ErrorKind.UNSUPPORTED_SYNTAX, "\$name"), "for", "", "for \$name", "for")
	}

	@Test
	fun `文字列の後の間違いを、その行のエラーにする`() {
		assertEquals(
			listOf(
				error(3, ErrorKind.UNEXPECTED_TOKEN, "2"),
				error(4, ErrorKind.UNCLOSED_BRACKET, "("),
				error(7, ErrorKind.UNEXPECTED_TOKEN, QUOTES),
			),
			compileErrors("\$ print($QUOTES\na\n$QUOTES 2)\n\$ print($QUOTES\na\n$QUOTES\n\$ 1 $QUOTES\na$QUOTES"),
		)
	}

	@Test
	fun `1 つの文に間違いが続いても、最初の 1 件だけを報告し、文の終わりまで読む`() {
		assertEquals(
			listOf(error(1, ErrorKind.INVALID_ESCAPE, "\\q"), error(4, ErrorKind.INVALID_NUMBER, "1x")),
			compileErrors("\$ print(\"\\q\", '', $QUOTES\nfor\n$QUOTES)\n\$ print(1x, $QUOTES\nfor\n$QUOTES)"),
		)
	}

	@Test
	fun `対応していない行にある複数行の文字列も、終わりまで読み飛ばす`() {
		assertEquals(
			listOf(
				error(1, ErrorKind.UNSUPPORTED_LINE, "throw"),
				error(4, ErrorKind.UNSUPPORTED_LINE, "class"),
				error(8, ErrorKind.UNSUPPORTED_LINE, "for"),
			),
			compileErrors(
				"throw f($QUOTES\nfor\n$QUOTES)\nclass A:\n    throw f($QUOTES\nfor\n$QUOTES)\nfor 0..<10: (i)",
			),
		)
	}

	@Test
	fun `文字列への値の埋め込みは、まだ対応していないことを示すエラーにする`() = assertErrors(
		"\"a \$name b\"" to error(ErrorKind.UNSUPPORTED_SYNTAX, "\$name"),
		"\"\$_a1あ\"" to error(ErrorKind.UNSUPPORTED_SYNTAX, "\$_a1"),
		"\"$\$name\"" to error(ErrorKind.UNSUPPORTED_SYNTAX, "\$name"),
		"\"\${text.replace(\"a\", \"b\")}\"" to error(ErrorKind.UNSUPPORTED_SYNTAX, "\${"),
		"$QUOTES{\"text\":\${name}}$QUOTES" to error(ErrorKind.UNSUPPORTED_SYNTAX, "\${"),
	)

	@Test
	fun `文字列と char の値を捨てる`() {
		val kit = ScriptTestKit()
		kit.load("\$ \"a\"\n\$ 'a'\n".repeat(2000) + "\$ print(1)")

		kit.run()

		assertEquals(listOf("1"), kit.printed)
	}

	/** 1 つのリテラルを書いた行 1 つにつき、エラーが 1 件だけになることを確かめる。 */
	private fun assertErrors(vararg expected: Pair<String, CompileError>) = assertEquals(
		expected.mapIndexed { index, (_, error) -> error.copy(line = index + 1) },
		compileErrors(expected.joinToString("\n") { (literal) -> "\$ print($literal)" }),
	)

	private fun assertPrintedText(expected: String, literal: String) {
		val kit = ScriptTestKit()
		kit.load("    \$ print($literal)")

		kit.run()

		assertEquals(listOf(expected), kit.printed)
	}

	private fun assertPrinted(vararg expected: Pair<String, String>) {
		val kit = ScriptTestKit()
		kit.load(expected.joinToString("\n") { (literal) -> "\$ print($literal)" })

		kit.run()

		assertEquals(expected.toList(), expected.map { it.first }.zip(kit.printed))
	}

	private fun compileErrors(source: String): List<CompileError> = ScriptTestKit().compileErrors(source)

	private fun error(kind: ErrorKind, vararg args: String) = error(1, kind, *args)

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())

	private companion object {
		/** 複数行の文字列を囲む記号。 */
		const val QUOTES = "\"\"\""
	}
}

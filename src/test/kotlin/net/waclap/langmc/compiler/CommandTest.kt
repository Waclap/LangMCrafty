// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class CommandTest {
	@Test
	fun `名前と式の値を、コマンドに埋め込む`() = assertCommands(
		"""
		val block = "stone"
		val x = 3
		setblock ~ ~ ~ §block[facing=north]
		say §{x + 1} §x.y §x§x §{x}_§block
		§block §x
		§{block}s §x
		*§block a
		*return §x
		say "§x" '§x' §x人
		""",
		"setblock ~ ~ ~ stone[facing=north]",
		"say 4 3.y 33 3_stone",
		"stone 3",
		"stones 3",
		"stone a",
		"return 3",
		"say \"3\" '3' 3人",
	)

	@Test
	fun `埋め込みにならないドル記号を、そのままコマンドに含める`() = assertCommands(
		"""
		val x = 1
		say §5 § §あ §-x §. 100§
		say §§x §§ §§{x}
		""",
		"say §5 § §あ §-x §. 100§",
		"say §1 §§ §1",
	)

	@Test
	fun `ドル記号の前のバックスラッシュだけを変換する`() = assertCommands(
		"""
		val x = 1
		say \§x \§{x} \§5 \§ a\nb \" \\ \u0041 \q
		tellraw @a "1行目\n2行目 \§x は §x"
		say \\§x \\\§x \x§x
		""",
		"""say §x §{x} §5 § a\nb \" \\ \u0041 \q""",
		"""tellraw @a "1行目\n2行目 §x は 1"""",
		// `\§` の前の `\` は、そのまま残る。
		"""say \§x \\§x \x1""",
	)

	@Test
	fun `つなげたコマンド行にも、値を埋め込む`() = assertCommands(
		"""
		val x = 1
		execute as @a \
		    run say §x \
		  §{x + 1}
		say §\
		    x §\
		  {x} §{x}\
		y \\
		  §x
		say a §x \

		say b
		""",
		"execute as @a run say 1 2",
		"say 1 1 1y §x",
		"say a 1",
		"say b",
	)

	@Test
	fun `すべての型の値を、エスケープや接尾辞を付けずに文字にする`() {
		val values = listOf(
			"bool" to "true", "char" to "'\"'", "byte" to "-1b", "short" to "2s", "int" to "3", "long" to "4l",
			"float" to "1.0e10", "double" to "2.0d", "string" to "\"a\\\"\\\\\\n§x\"",
		)
		val texts = listOf("true", "\"", "-1", "2", "3", "4", "10000000000.0", "2.0", "a\"\\\n1")
		val names = values.joinToString("|") { (type) -> "§v_$type" }
		val literals = values.joinToString("|") { (_, value) -> "§{$value}" }
		val source = "val x = 1\n" + values.joinToString("") { (type, value) -> "val v_$type = $value\n" } +
			"say $names\nsay $literals\n§ print(\"$names\")\n§ print(\"$literals\")"
		val kit = ScriptTestKit()
		kit.load(source.withDollars())

		kit.run()

		val expected = texts.joinToString("|")
		assertEquals(listOf("say $expected", "say $expected"), kit.commands)
		assertEquals(listOf(expected, expected), kit.printed)
	}

	@Test
	fun `文字列に値を埋め込む`() = assertPrinted(
		"\"§killed人\"" to "3人",
		"\"Killed §killed player(s)\"" to "Killed 3 player(s)",
		"\"§name.length §name[0] §name(1)\"" to "Steve.length Steve[0] Steve(1)",
		"\"§{killed}_§name\"" to "3_Steve",
		"\"§killed§name\"" to "3Steve",
		"\"§§killed §5 \\§name \\\\§name §\"" to "§3 §5 §name \\Steve §",
		"\"§name\"" to "Steve",
		"\"§name\" + \"§{killed}\"" to "Steve3",
		"\"§{ killed + 1 }\"" to "4",
		"\"§{(killed + 1) * 2}\"" to "8",
		"(\"§killed\" == \"3\")" to "true",
		"'§'" to "§",
	)

	@Test
	fun `式の中の括弧、引用符、コメントを、埋め込みや文字列の終わりとして扱わない`() {
		val expressions = arrayOf(
			"§{\"}\"}" to "}",
			"§{\"\\\"}\"}" to "\"}",
			"§{'}'}§{'\"'}§{'{'}" to "}\"{",
			"§{\"a\" + \"{\"}" to "a{",
			"§{killed /* } \" */}" to "3",
			"§{\"\"\"\"}\"\"\"}" to "\"}",
			"§{\"<§{\"[§{name + \"}\"}]\"}>\"}" to "<[Steve}]>",
			"§{\"§name}\"}" to "Steve}",
		)
		assertPrinted(*expressions.map { (text, value) -> "\"$text!\"" to "$value!" }.toTypedArray())
		assertPrinted(*expressions.map { (text, value) -> "\"\"\"$text!\"\"\"" to "$value!" }.toTypedArray())
		assertCommands(
			PREPARE + expressions.joinToString("") { (text) -> "say $text!\n" },
			*expressions.map { (_, value) -> "say $value!" }.toTypedArray(),
		)
	}

	@Test
	fun `複数行の文字列の字下げを、埋め込む前に取り除く`() {
		val quotes = "\"\"\""
		assertPrinted(
			"$quotes\n    {\"text\":\"§name\"}\n    §lines\n      §lines§\n    $quotes" to
				"{\"text\":\"Steve\"}\na\n    b\n  a\n    b§",
			"$quotes§name\n  §killed\n\n  $quotes" to "Steve\n3\n",
			"$quotes\n    §killed\n  a§killed$quotes" to "    3\n  a3",
			"$quotes\n  §{\"\"}\n  a\n  $quotes" to "\na",
		)
	}

	@Test
	fun `埋め込みの式を、書いた順に、コマンドを実行する前に計算する`() {
		assertCommands("var i = 1\nsay §{i++} §{i++} §i §{i = 9} §i\nsay §i", "say 1 2 3 9 9", "say 9")
		// 値がスタックに残っていれば、上限を超えて例外になる。
		val source = "val x = 1l\n" + "say §x §{x}\n§ \"§x a §{x}\"\n".repeat(1500)
		assertEquals(1500, run(source).commands.size)
	}

	@Test
	fun `埋め込みを 1 つの行にいくつでも書ける`() {
		assertCommands("val x = 1\nsay " + "§x".repeat(5000), "say " + "1".repeat(5000))
	}

	@Test
	fun `実行時に失敗したコマンドは、警告を出さずに次の行へ進む`() {
		val kit = run("val x = 1\nfail\nsay a\nfail §x\nsay b")

		assertEquals(listOf("fail", "say a", "fail 1", "say b"), kit.commands)
		assertEquals(emptyList(), kit.warnings)
	}

	@Test
	fun `構文の間違いか権限の不足で実行できないコマンドは、警告を 1 件出して次の行へ進む`() {
		val kit = run("val x = 1\ninvalid\nsay a\ninvalid §x \\\n  §{x + 1} \\\n  b\nsay b")

		assertEquals(listOf("invalid", "say a", "invalid 1 2 b", "say b"), kit.commands)
		assertEquals(
			listOf(
				Warning("Test.lmc", 2, "unknown command: invalid"),
				Warning("Test.lmc", 4, "unknown command: invalid 1 2 b"),
			),
			kit.warnings,
		)
	}

	@Test
	fun `コマンドが何度失敗しても、スタックに値を残さない`() {
		// 値か記録が残っていれば、上限を超えて例外になる。
		val kit = run("val x = 1\n" + "invalid\nfail\ninvalid §x\nfail §x\n".repeat(1100) + "say §x")

		assertEquals("say 1", kit.commands.last())
		assertEquals(2200, kit.warnings.size)
	}

	@Test
	fun `埋め込みの式で起きた例外は、警告にせずに実行を止める`() {
		for ((command, message) in COMMAND_FAILURES) {
			val kit = ScriptTestKit()
			kit.load("val x = 1\nsay §x \\\n  §{runOrThrow(\"$command\")}\nsay last".withDollars())

			assertEquals(ScriptError("CommandException", message, "Test.lmc", 3), kit.runError())
			assertEquals(listOf(command), kit.commands)
			assertEquals(emptyList(), kit.warnings)
		}
	}

	@Test
	fun `埋め込みの中で失敗したコマンドの後も、外側のコマンドを実行する`() {
		val kit = run("say §{run(\"invalid\")} §{run(\"fail\")} §{\"<§{run(\"return 5\")}>\"}\ninvalid §{run(\"invalid a\")}")

		assertEquals(
			listOf("invalid", "fail", "return 5", "say 0 0 <5>", "invalid a", "invalid 0"),
			kit.commands,
		)
		assertEquals(listOf(1, 2, 2), kit.warnings.map { it.line })
	}

	@Test
	fun `名前の間違いをエラーにする`() = assertEmbeddingErrors(
		"§count" to error(ErrorKind.UNKNOWN_VARIABLE, "count"),
		"§killed_" to error(ErrorKind.UNKNOWN_VARIABLE, "killed_"),
		"§{count}" to error(ErrorKind.UNKNOWN_VARIABLE, "count"),
		"§_" to error(ErrorKind.INVALID_NAME, "_"),
		"§true" to error(ErrorKind.INVALID_NAME, "true"),
		"§if" to error(ErrorKind.INVALID_NAME, "if"),
	)

	@Test
	fun `式の間違いをエラーにする`() = assertEmbeddingErrors(
		"§{}" to error(ErrorKind.EMPTY_EMBEDDING),
		"§{ \t}" to error(ErrorKind.EMPTY_EMBEDDING),
		"§{/* a */}" to error(ErrorKind.EMPTY_EMBEDDING),
		"§{killed name}" to error(ErrorKind.UNEXPECTED_TOKEN, "name"),
		"§{killed +}" to error(ErrorKind.UNEXPECTED_TOKEN, "}"),
		"§{killed)}" to error(ErrorKind.UNEXPECTED_TOKEN, ")"),
		"§{(killed}" to error(ErrorKind.UNCLOSED_BRACKET, "("),
		"§{()}" to error(ErrorKind.UNEXPECTED_TOKEN, ")"),
		"§{12abc}" to error(ErrorKind.INVALID_NUMBER, "12abc"),
		"§{300b}" to error(ErrorKind.NUMBER_OUT_OF_RANGE, "300b", "byte"),
		"§{\"\\q\"}" to error(ErrorKind.INVALID_ESCAPE, "\\q"),
		"§{'ab'}" to error(ErrorKind.INVALID_CHAR, "'ab'"),
		"§{\"§{}\"}" to error(ErrorKind.EMPTY_EMBEDDING),
		"§{print(1)}" to error(ErrorKind.NO_RETURN_VALUE),
		"§{killed + true}" to error(ErrorKind.INVALID_OPERANDS, "+", "int", "bool"),
		"§{name.length}" to error(ErrorKind.UNSUPPORTED_SYNTAX, "."),
		"§{:{killed, 1}}" to error(ErrorKind.UNSUPPORTED_SYNTAX, ":"),
		"§{if (true) 1 else 2}" to error(ErrorKind.UNSUPPORTED_SYNTAX, "if"),
		"§{val a = 1}" to error(ErrorKind.INVALID_NAME, "val"),
	)

	@Test
	fun `同じ行で閉じられていない埋め込みをエラーにする`() = assertEmbeddingErrors(
		"§{" to error(ErrorKind.UNCLOSED_EMBEDDING),
		"§{killed" to error(ErrorKind.UNCLOSED_EMBEDDING),
		"§{(killed" to error(ErrorKind.UNCLOSED_EMBEDDING),
		"§{killed // }" to error(ErrorKind.UNCLOSED_EMBEDDING),
		"§{killed /* }" to error(ErrorKind.UNCLOSED_EMBEDDING),
		"§{12abc §{killed" to error(ErrorKind.UNCLOSED_EMBEDDING),
		"§killed §{killed §{killed}" to error(ErrorKind.UNCLOSED_EMBEDDING),
	)

	@Test
	fun `埋め込みの中の改行を、その行のエラーにし、後の行を続けて調べる`() {
		val unclosed = error(ErrorKind.UNCLOSED_EMBEDDING)
		val next = error(ErrorKind.UNKNOWN_VARIABLE, "z")
		val quotes = "\"\"\""
		fun assertErrors(source: String, line: Int, nextLine: Int) =
			assertEquals(listOf(unclosed.copy(line = line), next.copy(line = nextLine)), compileErrors("$source\nsay §z"))

		assertErrors("val a = $quotes\n§{\n1}\n$quotes", 2, 5)
		assertErrors("val a = ${quotes}a §{$quotes", 1, 2)
		assertErrors("val a = ${quotes}a §{1 /*\n*/}$quotes", 1, 3)
		assertErrors("val a = \"§{1\"\n§ print(a)", 1, 3)
		assertErrors("val a = \"§{${quotes}a}\"", 1, 2)
		assertErrors("val a = (\"§{(1\",\n2)", 1, 3)
		assertErrors("say §{${quotes}a}", 1, 2)
		assertErrors("say §{1 /*", 1, 2)
		assertErrors("say a \\\n  §{1 + \\\n 1} \\\n b", 2, 5)
		assertErrors("say §{\\\n1}", 1, 3)
		assertErrors("say §{\"a\\\n§{\\q}b\"}", 1, 3)
		assertErrors("say §{1 +\\\n+ 1}", 1, 3)
	}

	@Test
	fun `閉じられていない文字列を、中の埋め込みの間違いより優先して報告する`() {
		assertEquals(listOf(error(ErrorKind.UNCLOSED_QUOTE, "\"")), compileErrors("§ \"a §{\"\\q\"} §{}"))
		assertEquals(
			listOf(error(ErrorKind.UNCLOSED_QUOTE, "\"\"\"")),
			compileErrors("§ \"\"\"a\nsay a\\nb §{ §{1x}\n§{}"),
		)
	}

	@Test
	fun `つなげた行と複数行の文字列の埋め込みの間違いを、元の行番号で報告する`() {
		fun unknown(line: Int, name: String) = error(ErrorKind.UNKNOWN_VARIABLE, name).copy(line = line)

		assertEquals(
			listOf(unknown(1, "a"), unknown(2, "b"), unknown(3, "c"), unknown(3, "d"), unknown(5, "e")),
			compileErrors("say §a \\\n  §{1 + b} \\\n    §{\"§c\"} §{d}\n\nsay §e"),
		)
		assertEquals(
			listOf(error(ErrorKind.UNEXPECTED_TOKEN, "2").copy(line = 3)),
			compileErrors("say a \\\n  b \\\n  §{1 2} \\\n c"),
		)
		assertEquals(
			listOf(unknown(2, "a"), unknown(4, "b"), unknown(5, "c")),
			compileErrors("§ print(\"\"\"\n  §a\n\n  §{b}\n  \"\"\" + c)"),
		)
	}

	@Test
	fun `続きの行が無いことを、埋め込みの間違いより優先して報告する`() = assertEquals(
		listOf(error(ErrorKind.MISSING_CONTINUATION).copy(line = 2)),
		compileErrors("say §{ \\\n §x \\"),
	)

	/** 同じ埋め込みを、コマンド行、1 行の文字列、複数行の文字列に書き、同じエラーが 1 件ずつになることを確かめる。 */
	private fun assertEmbeddingErrors(vararg expected: Pair<String, CompileError>) {
		val formats = listOf("say %s", "§ print(\"%s\")", "§ print(\"\"\"%s\"\"\")")
		for (format in formats) {
			assertEquals(
				expected.mapIndexed { index, (_, error) -> error.copy(line = index + 3) },
				compileErrors(PREPARE_ERRORS + expected.joinToString("\n") { (text) -> format.replace("%s", text) }),
				format,
			)
		}
	}

	/** 値を書いた行 1 つずつを `print` に渡し、表示を確かめる。 */
	private fun assertPrinted(vararg expected: Pair<String, String>) {
		val printed = run(PREPARE + expected.joinToString("\n") { (value) -> "§ print($value)" }).printed
		assertEquals(expected.map { (value, text) -> value to text.withDollars() }, expected.map { it.first }.zip(printed))
	}

	private fun assertCommands(source: String, vararg expected: String) =
		assertEquals(expected.map { it.withDollars() }, run(source.trimIndent()).commands)

	private fun run(source: String): ScriptTestKit = ScriptTestKit().apply {
		load(source.withDollars())
		run()
	}

	private fun compileErrors(source: String): List<CompileError> = ScriptTestKit().compileErrors(source.withDollars())

	private fun error(kind: ErrorKind, vararg args: String) = CompileError("Test.lmc", 1, kind, args.toList())

	private companion object {
		const val PREPARE_ERRORS = "val killed = 3\nval name = \"Steve\"\n"
		const val PREPARE = PREPARE_ERRORS + "val lines = \"a\\n    b\"\n"
	}
}

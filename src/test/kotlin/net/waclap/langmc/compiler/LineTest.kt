// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class LineTest {
	@Test
	fun `キーワードと重なる名前でも、コマンドの書き方ならコマンドとして実行する`() {
		val commands = listOf(
			"as @a",
			"at @s",
			"positioned ~ ~ ~",
			"rotated 0 0",
			"facing ~ ~ ~",
			"anchored eyes",
			"in minecraft:the_nether",
			"align xyz",
			"on",
			"summon minecraft:zombie ~ ~ ~",
			"data get entity @s Health",
			"data",
			"format x",
			"return_value 1",
			"setblock ~ ~ ~ stone[a=b]",
			"say \$5",
			"\$5 say hello",
		)

		assertEquals(commands, run(commands.joinToString("\n")))
	}

	@Test
	fun `まだ対応していないキーワードの行を、キーワードと行番号つきでエラーにする`() {
		val heads = mapOf(
			"package a.b" to "package",
			"import a.B" to "import",
			"args(name: string)" to "args",
			"for 0..<10: (i)" to "for",
			"try:" to "try",
			"catch e: Exception:" to "catch",
			"finally:" to "finally",
			"throw new Exception()" to "throw",
			"command public log:" to "command",
			"class Counter" to "class",
			"struct Message" to "struct",
			"enum Type" to "enum",
			"interface Vector3" to "interface",
			"constructor():" to "constructor",
			"L" to "L",
			"^ x" to "^",
			"as(\"@a\"):" to "as",
			"at(e):" to "at",
			"positioned(p):" to "positioned",
			"rotated(r):" to "rotated",
			"facing(p):" to "facing",
			"anchored(a):" to "anchored",
			"in(level):" to "in",
			"align(\"xyz\"):" to "align",
			"on(\"owner\"):" to "on",
			"summon(\"zombie\"):" to "summon",
			"data(message: string)" to "data",
			"data<T>(value: T)" to "data",
		)

		assertEquals(
			heads.values.mapIndexed { index, head -> unsupported(index + 1, head) },
			compileErrors(heads.keys.joinToString("\n")),
		)
	}

	@Test
	fun `行頭に「＊」を付けると、キーワードと重なる語もコマンドとして実行する`() {
		assertEquals(
			listOf("return 1", "say hello", "summon(x)", "say spaced"),
			run("*return 1\n*say hello\n*summon(x)\n* say spaced"),
		)
	}

	@Test
	fun `シャープで始まる行と空行は、字下げによらず無視する`() {
		val source = listOf("# 説明 \\", "say a", "", "    # スペース", "\t# タブ", "   \t ", "#say b", "say c # d")

		assertEquals(listOf("say a", "say c # d"), run(source.joinToString("\n")))
	}

	@Test
	fun `コマンド行のスラッシュは、コメントにしない`() {
		val commands = listOf("say https://example.com", "say /* a */ b", "// say c", "/* say d */")

		assertEquals(commands, run(commands.joinToString("\n")))
	}

	@Test
	fun `行末のバックスラッシュで、次の行の字下げを除いてつなげる`() {
		assertEquals(
			listOf("execute as @a at @s run say hello", "say next"),
			run("execute as @a \\\n    at @s \\  \r\n\t  run say hello\nsay next"),
		)
		assertEquals(listOf("return 1"), run("*return \\\n1"))
	}

	@Test
	fun `続きの行は、キーワード、コメント、空行、インデントとして扱わない`() {
		assertEquals(
			listOf("say a for b", "say # c", "say d", "say e"),
			run("say a \\\nfor b\nsay \\\n\t# c\nsay d \\\n\nsay \\\n    e"),
		)
	}

	@Test
	fun `行末以外と、行末の 1 つ手前のバックスラッシュは、そのまま残す`() {
		assertEquals(
			listOf("say \\n \\\" \\\\ x", "say \\", "say y"),
			run("say \\n \\\" \\\\ x\nsay \\\\\n\nsay y"),
		)
	}

	@Test
	fun `続きの行が無いバックスラッシュを、その行のエラーにする`() {
		for (end in listOf("", "\n")) {
			assertEquals(
				listOf(CompileError("Test.lmc", 3, ErrorKind.MISSING_CONTINUATION)),
				compileErrors("say a\nsay b \\\n  c \\$end"),
			)
		}
	}

	@Test
	fun `つなげた行の中の間違いを、元の行番号で報告する`() {
		assertEquals(
			listOf(
				CompileError("Test.lmc", 3, ErrorKind.UNSUPPORTED_EMBEDDING),
				unsupported(4, "for"),
			),
			compileErrors("say a \\\n  b \\\n  \$name\nfor 0..<10: (i)"),
		)
	}

	@Test
	fun `インデントの幅が揃っていない行を、幅つきでエラーにする`() {
		assertEquals(
			listOf(inconsistentIndent(3, 0, 2), inconsistentIndent(6, 0, 4)),
			compileErrors("say a\n\n  say b\n  say c\nsay d\n    say e"),
		)
		assertEquals(listOf(inconsistentIndent(2, 4, 2)), compileErrors("    say a\n  say b"))
	}

	@Test
	fun `スペースとタブの混在を、最初の 1 か所だけエラーにする`() {
		val mixed = CompileError("Test.lmc", 2, ErrorKind.MIXED_INDENT)

		assertEquals(listOf(mixed), compileErrors("    say a\n\tsay b\n\tsay c\n  \tsay d"))
		assertEquals(listOf(mixed), compileErrors("\tsay a\n\t    say b"))
		assertEquals(listOf(mixed, inconsistentIndent(3, 4, 2)), compileErrors("    say a\n\tsay b\n  say c"))
	}

	@Test
	fun `対応していない構文のブロックを飛ばし、その後の行を続けて調べる`() {
		val source = """
			class Counter:
			    val count = 0

			# コメント
			        for 0..<10: (i)
			  say ${'$'}name \
			try:
			    say a
			try:
			    say b
			say c
			throw e
		""".trimIndent()

		assertEquals(
			listOf(unsupported(1, "class"), unsupported(9, "try"), unsupported(12, "throw")),
			compileErrors(source),
		)
	}

	@Test
	fun `ドル記号と空白で始まる行を式として実行し、値を捨てる`() {
		val kit = ScriptTestKit()
		// 値がスタックに残っていれば、1,024 個の上限を超えて例外になる。
		kit.load("\$ 5\n\$\t1l\n\$ 2.5d\n\$ true\n".repeat(2000) + "\$ print(1)")

		kit.run()

		assertEquals(listOf("1"), kit.printed)
	}

	@Test
	fun `式として読めない行を、行番号つきでエラーにする`() {
		val errors = mapOf(
			"\$" to (ErrorKind.UNEXPECTED_END to null),
			"\$ (1" to (ErrorKind.UNEXPECTED_END to null),
			"\$ print(1," to (ErrorKind.UNEXPECTED_END to null),
			"\$ print(1))" to (ErrorKind.UNEXPECTED_TOKEN to ")"),
			"\$ print(,)" to (ErrorKind.UNEXPECTED_TOKEN to ","),
			"\$ 1 2" to (ErrorKind.UNEXPECTED_TOKEN to "2"),
			"\$ あ" to (ErrorKind.UNEXPECTED_TOKEN to "あ"),
			"\$ 😀" to (ErrorKind.UNEXPECTED_TOKEN to "😀"),
			"\$ 1 + 2" to (ErrorKind.UNSUPPORTED_SYNTAX to "+"),
			"\$ -(1)" to (ErrorKind.UNSUPPORTED_SYNTAX to "-"),
			"\$ count" to (ErrorKind.UNSUPPORTED_SYNTAX to "count"),
			"\$ print(\"1abc\" 'a')" to (ErrorKind.UNEXPECTED_TOKEN to "'a'"),
			"\$ 1 \"a b\"" to (ErrorKind.UNEXPECTED_TOKEN to "\"a b\""),
			"\$ \"a\" + \"b\"" to (ErrorKind.UNSUPPORTED_SYNTAX to "+"),
			"\$ if (true) 1 else 2" to (ErrorKind.UNSUPPORTED_SYNTAX to "if"),
			"\$ print(if (true) 1 else 2)" to (ErrorKind.UNSUPPORTED_SYNTAX to "if"),
			"\$ when (1):" to (ErrorKind.UNSUPPORTED_SYNTAX to "when"),
			"\$ print(when(1))" to (ErrorKind.UNSUPPORTED_SYNTAX to "when"),
			"\$ print(\u30001)" to (ErrorKind.UNEXPECTED_TOKEN to "\u3000"),
			"\$ print(1\u00a0)" to (ErrorKind.UNEXPECTED_TOKEN to "\u00a0"),
			"\$ 1 in 2" to (ErrorKind.UNSUPPORTED_SYNTAX to "in"),
			"\$ print(explode(1b))" to (ErrorKind.UNSUPPORTED_SYNTAX to "explode"),
		)

		assertEquals(
			errors.values.mapIndexed { index, (kind, text) ->
				CompileError("Test.lmc", index + 1, kind, listOfNotNull(text))
			},
			compileErrors(errors.keys.joinToString("\n")),
		)
	}

	@Test
	fun `構文エラーと、その前後の行の型のエラーを、行番号の順に報告する`() {
		assertEquals(
			listOf(
				CompileError("Test.lmc", 1, ErrorKind.NUMBER_OUT_OF_RANGE, listOf("300b", "byte")),
				unsupported(2, "for"),
				CompileError("Test.lmc", 3, ErrorKind.NO_RETURN_VALUE),
			),
			compileErrors("\$ print(300b)\nfor 0..<10: (i)\n\$ print(print(1))"),
		)
	}

	private fun run(source: String): List<String> = ScriptTestKit().run {
		load(source)
		run()
		commands
	}

	private fun compileErrors(source: String): List<CompileError> = ScriptTestKit().compileErrors(source)

	private fun unsupported(line: Int, head: String) =
		CompileError("Test.lmc", line, ErrorKind.UNSUPPORTED_LINE, listOf(head))

	private fun inconsistentIndent(line: Int, expected: Int, actual: Int) =
		CompileError("Test.lmc", line, ErrorKind.INCONSISTENT_INDENT, listOf("$expected", "$actual"))
}

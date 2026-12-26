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
			"as (x)",
			"data (x)",
			"data <x>",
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
	fun `まだ対応していない式と呼び出しを、そのことを示すエラーにする`() {
		val errors = mapOf(
			"1..2" to ".",
			"{1, 2}" to "{",
			"{ a, b -> a + b }" to "{",
			"new Int(1)" to "new",
			"\"1\".toInt()" to ".",
			// 前置詞付き引数。
			"f(at \"0 70 0\")" to "at",
			"f(1, at x, b = 2)" to "at",
			"f(at :{0, 64, 0})" to "at",
			"f(\nat ~1)" to "at",
			"f(at !b)" to "at",
			"f(at {1, 2})" to "at",
			"f(x !in y)" to "!",
			"f(x !is Player)" to "!",
			// infix 関数の呼び出し。
			"a dot b" to "dot",
			"1 + a dot -b * 2" to "dot",
			"(a dot (b)) / 2" to "dot",
			"a dot {1, 2}" to "dot",
			// 関数の結果の呼び出し。
			"f(1)(2)" to "(",
			// ブロックで渡すラムダ式。
			"schedule(20): ()\n    \$ 3 4" to ":",
			"f(1): (x, y)\n    say a" to ":",
		)

		for ((expression, text) in errors) {
			val nextLine = expression.lines().size + 1
			val line = if (expression.startsWith("f(\n")) 2 else 1
			for (head in listOf("\$ ", "val z = ")) {
				assertErrors(
					"$head$expression\n\$ 1 2",
					CompileError("Test.lmc", line, ErrorKind.UNSUPPORTED_SYNTAX, listOf(text)),
					unexpected(nextLine, "2"),
				)
			}
		}
		// 前置詞や infix 関数としては読めない間違い。標準関数には、前置詞付き引数が無い。
		assertErrors("\$ print(x y)", unexpected(1, "y"))
		assertErrors("\$ max(x 1)\n\$ 1.5.format(x \"a\")", unexpected(1, "1"), unexpected(2, "\"a\""))
		assertErrors("\$ (a b)", unexpected(1, "b"))
		assertErrors("\$ 1 : (2)", unexpected(1, ":"))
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
				CompileError("Test.lmc", 3, ErrorKind.UNKNOWN_VARIABLE, listOf("name")),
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
	fun `より深くインデントされた行を、ブロックの中身として読む`() {
		assertEquals(
			listOf("say a", "say b", "say c", "say d"),
			run("if true:\n say a\n\n# コメント\n say b\nif true:\n      say c\nsay d"),
		)
		assertEquals(listOf("say a", "say b"), run("if true:\n\tif true:\n\t\tsay a\nsay b"))
	}

	@Test
	fun `ブロックを始めるコロンと同じ行の中身を、エラーにする`() {
		val sameLine = CompileError("Test.lmc", 1, ErrorKind.BLOCK_ON_SAME_LINE)

		assertErrors("if true: say a\nsay b", sameLine)
		assertErrors("if true: pass\n    \$ x", sameLine, CompileError("Test.lmc", 2, ErrorKind.UNKNOWN_VARIABLE, listOf("x")))
		assertErrors(
			"if true:\n    say a\nelif false: say b\nelse: say c",
			sameLine.copy(line = 3), sameLine.copy(line = 4),
		)
	}

	@Test
	fun `同じ行の中身が式として読めなくても、コロンと同じ行にあることをエラーにする`() {
		val contents = listOf("say don't", "# don't", "say \"a", "tellraw @a {\"a\": \"it's\"}", "f(", "say (a]", "{", "1x")
		for (content in contents) {
			val sameLine = CompileError("Test.lmc", 1, ErrorKind.BLOCK_ON_SAME_LINE)
			assertErrors("if true: $content\nsay b", sameLine)
			assertErrors("if (true ? true : false) && true: $content\nsay b", sameLine)
			assertErrors("if true ? true : false: $content\nsay b", sameLine)
		}
		assertErrors("if false:\n    pass\nelse: say don't", CompileError("Test.lmc", 3, ErrorKind.BLOCK_ON_SAME_LINE))

		// ブロックの始まりではない `:{`。
		for (condition in listOf(":{1, 2} == 1", "1 == :{1, 2}", "true ? :{1} : 2")) {
			assertErrors("if $condition:\n    say a", CompileError("Test.lmc", 1, ErrorKind.UNSUPPORTED_SYNTAX, listOf(":")))
		}
	}

	@Test
	fun `ブロックを始めるコロンが無い行を、エラーにする`() {
		fun missing(line: Int) = CompileError("Test.lmc", line, ErrorKind.MISSING_BLOCK_COLON)

		val headers = listOf(
			"if (t) say a", "if (t) i = 1", "if (t) tellraw @a {\"a\": 1}", "if (t)", "if t ? t : t", "if (t ? t : t)", "if t == t",
		)
		for (header in headers) assertErrors("val t = true\n$header\n    \$ 1 2", missing(2), unexpected(3, "2"))
		assertErrors("if true:\n    pass\nelif (t) say a\nelse", missing(3), missing(4))
	}

	@Test
	fun `中身の無いブロックを、始まりの行のエラーにする`() {
		val empty = CompileError("Test.lmc", 1, ErrorKind.EMPTY_BLOCK)

		for (rest in listOf("", "\n", "\n    # コメント\n\n", "\n# コメント\nsay a")) assertErrors("if true:$rest", empty)
		assertErrors(
			"if true:\nelif true:\n    if true:\n    say a\nelse:",
			empty, empty.copy(line = 3), empty.copy(line = 5),
		)
	}

	@Test
	fun `pass は、何もせずに次へ進む`() {
		assertEquals(listOf("say a"), run("if true:\n    pass\nelse:\n    say b\npass // コメント\nsay a"))
		assertErrors("if true:\n    pass 1\npass\n.f", unexpected(2, "1"), CompileError("Test.lmc", 4, ErrorKind.UNSUPPORTED_SYNTAX, listOf(".")))
	}

	@Test
	fun `ブロックの中のインデントの幅が揃っていない行を、エラーにする`() {
		assertErrors("if true:\n    say a\n  say b\n  say c\nsay d", inconsistentIndent(3, 4, 2))
		assertErrors("if true:\n  say a\n    say b\nsay c", inconsistentIndent(3, 2, 4))
		assertErrors(
			"if true:\n    if true:\n        say a\n      say b\n   say c\nsay d",
			inconsistentIndent(4, 8, 6), inconsistentIndent(5, 4, 3),
		)
		assertErrors("say a\n  if true:\n    say b\n  say c\nsay d", inconsistentIndent(2, 0, 2))
		// `if` に揃っていない `else`。
		assertErrors("if true:\n    say a\n  else:\n    say b", inconsistentIndent(3, 4, 2))
		assertErrors("  if true:\n    say a\n else:\n    say b", inconsistentIndent(3, 2, 1))
	}

	@Test
	fun `ブロックの中のスペースとタブの混在を、最初の 1 か所だけエラーにする`() {
		fun mixed(line: Int) = CompileError("Test.lmc", line, ErrorKind.MIXED_INDENT)

		assertErrors("if true:\n    say a\n\tsay b\n    say c", mixed(3))
		assertErrors("if true:\n    if true:\n\t\tsay a\n    else:\n\t\tsay b\nsay c", mixed(3))
		assertErrors("if true:\n    say a\nif true:\n\tif true:\n\t\tval b = 1\n\telse:\n\t\tval b = 1\n\tval b = 1\nelse:\n\tpass", mixed(4))
		assertErrors("if true:\n    if true:\n        say a\n\telse:\n        say b\nelse:\n    say c", mixed(4))
		// 基準の幅は、混在していない最初の行で決まる。
		assertErrors("if true:\n  if true:\n\tsay a\n    say b\n      say c", mixed(3), inconsistentIndent(5, 4, 6))
	}

	@Test
	fun `ブロックの始まりの行に間違いがあっても、中身を続けて調べる`() {
		val errors = mapOf(
			"if :" to unexpected(1, ":"),
			"if true" to CompileError("Test.lmc", 1, ErrorKind.MISSING_BLOCK_COLON),
			"if (true:" to CompileError("Test.lmc", 1, ErrorKind.UNCLOSED_BRACKET, listOf("(")),
			"if 1 2:" to unexpected(1, "2"),
			"if \"a:" to CompileError("Test.lmc", 1, ErrorKind.UNCLOSED_QUOTE, listOf("\"")),
		)
		for ((header, expected) in errors) {
			assertErrors("$header\n    \$ 3 4\nelse:\n    \$ 5 6\nsay a", expected, unexpected(2, "4"), unexpected(4, "6"))
			assertErrors(header, expected)
		}
	}

	@Test
	fun `ブロックの中の、対応していない構文を飛ばす`() {
		assertErrors(
			"if true:\n    for x: (i)\n        \$ 1 2\n    \$ 3 4\nelse:\n    for a:\n        say b\n\$ 5 6",
			unsupported(2, "for"), unexpected(4, "4"), unsupported(6, "for"), unexpected(8, "6"),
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
			"\$ 1 +" to (ErrorKind.UNEXPECTED_END to null),
			"\$ -" to (ErrorKind.UNEXPECTED_END to null),
			"\$ (int)" to (ErrorKind.UNEXPECTED_END to null),
			"\$ ()" to (ErrorKind.UNEXPECTED_TOKEN to ")"),
			"\$ (1 +)" to (ErrorKind.UNEXPECTED_TOKEN to ")"),
			"\$ * 2" to (ErrorKind.UNEXPECTED_TOKEN to "*"),
			"\$ 1 + / 2" to (ErrorKind.UNEXPECTED_TOKEN to "/"),
			"\$ 1 ~ 2" to (ErrorKind.UNEXPECTED_TOKEN to "~"),
			"\$ 1 */ 2" to (ErrorKind.UNEXPECTED_TOKEN to "/"),
			"\$ 1]" to (ErrorKind.UNEXPECTED_TOKEN to "]"),
			"\$ (1) 2" to (ErrorKind.UNEXPECTED_TOKEN to "2"),
			"\$ (int) in" to (ErrorKind.INVALID_NAME to "in"),
			"\$ print(1))" to (ErrorKind.UNEXPECTED_TOKEN to ")"),
			"\$ print(,)" to (ErrorKind.UNEXPECTED_TOKEN to ","),
			"\$ 1 2" to (ErrorKind.UNEXPECTED_TOKEN to "2"),
			"\$ あ" to (ErrorKind.UNEXPECTED_TOKEN to "あ"),
			"\$ 😀" to (ErrorKind.UNEXPECTED_TOKEN to "😀"),
			"\$ count" to (ErrorKind.UNKNOWN_VARIABLE to "count"),
			"\$ print(\"1abc\" 'a')" to (ErrorKind.UNEXPECTED_TOKEN to "'a'"),
			"\$ 1 \"a b\"" to (ErrorKind.UNEXPECTED_TOKEN to "\"a b\""),
			"\$ when (1):" to (ErrorKind.MISSING_CASE to null),
			"\$ print(when(1))" to (ErrorKind.WHEN_NOT_AT_LINE_END to null),
			"\$ print(\u30001)" to (ErrorKind.UNEXPECTED_TOKEN to "\u3000"),
			"\$ print(1\u00a0)" to (ErrorKind.UNEXPECTED_TOKEN to "\u00a0"),
			"\$ 1 in 2" to (ErrorKind.UNSUPPORTED_SYNTAX to "in"),
			"\$ print(explode(1b))" to (ErrorKind.UNKNOWN_FUNCTION to "explode"),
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

	@Test
	fun `コードの行のコメントを無視する`() {
		assertPrinted(
			"""
			${'$'} print(1) // print(2)
			${'$'} print(/* a */ 2 /**/ + /* " ' ( */ 1)//b
			val x /* 名前 */ : /* 型 */ int = 4 // = 5
			${'$'} print(x)// \
			${'$'} print("// a /* b */") // "
			${'$'} print('/') /* ' */
			${'$'} print(8 */* a */ 2)
			${'$'} print(8/*/ a */+ 2)
			""".trimIndent(),
			"1", "3", "4", "// a /* b */", "/", "16", "10",
		)
		assertPrinted("\$ print(1) // \"\"\"\n\$ print(2) // (\n\$ print(3)", "1", "2", "3")
	}

	@Test
	fun `複数行にわたるコメントの後を、同じ文の続きとして読む`() {
		assertPrinted("\$ print(1) /* a\nfor (\n  # \"\"\"\n*/\n\$ print(2)", "1", "2")
		assertPrinted("val x = 1 /*\n b */ + 2\n\$ print(x)", "3")
		assertErrors("\$ 1 /*\n*/ 2\n\$ 3 4", unexpected(2, "2"), unexpected(3, "4"))
	}

	@Test
	fun `閉じられていないコメントを、開始の行のエラーだけにする`() {
		for (comment in listOf("/* a", "/*/", "/*")) {
			val error = CompileError("Test.lmc", 2, ErrorKind.UNCLOSED_COMMENT)
			assertErrors("say a\n\$ print(1) $comment\nfor\n\$ 1 2", error)
			assertErrors("say a\n\$ print(1 $comment\nfor\n\$ 1 2", error)
		}
	}

	@Test
	fun `括弧の中の改行を、式の区切りとして扱わない`() {
		assertPrinted(
			"""
			val total = (1
			    + 2

			# コメント )
			        # コメント )
			  - 4 // )
			  /* ) */
			  // )
			* 5
			)
			${'$'} print(
			total
			)
			${'$'} print((
			        "a" + (
			"b")
			)
			    + "c")
			""".trimIndent(),
			"-17", "abc",
		)
	}

	@Test
	fun `角括弧と波括弧の中の改行も、式の区切りとして扱わない`() {
		for ((open, close) in listOf("[" to "]", "{" to "}")) {
			assertErrors(
				"\$ ${open}1,\nfor\n$close\n\$ 1 2",
				CompileError("Test.lmc", 1, ErrorKind.UNSUPPORTED_SYNTAX, listOf(open)),
				unexpected(4, "2"),
			)
		}
	}

	@Test
	fun `続きの行では、行頭のキーワードを調べない`() {
		assertErrors("\$ print(1 +\nfor)", CompileError("Test.lmc", 2, ErrorKind.INVALID_NAME, listOf("for")))
		assertPrinted("val L = 1\nval data = 2\n\$ print(\nL +\ndata\n)", "3")
	}

	@Test
	fun `ドットで始まる行を、前のコードの行の続きとして読む`() {
		fun error(line: Int, text: String) =
			CompileError("Test.lmc", line, ErrorKind.UNSUPPORTED_SYNTAX, listOf(text))

		assertErrors("val x = 1\n  .f()\n.g()\n\$ 1 2", error(2, "."), unexpected(4, "2"))
		assertErrors("val x = 1 // a\n\n  # b\n    ?.f(\n1)\n\$ 1 2", error(4, "?."), unexpected(6, "2"))
		assertErrors("throw a\n.f(\n)\n\$ 1 2", unsupported(1, "throw"), unexpected(4, "2"))
		assertEquals(listOf("say a", ".b"), run("say a\n.b"))
	}

	@Test
	fun `閉じられていない括弧を、その行のエラーにし、後の文を続けて調べる`() {
		fun unclosed(line: Int, bracket: String) =
			CompileError("Test.lmc", line, ErrorKind.UNCLOSED_BRACKET, listOf(bracket))

		assertErrors("\$ (1", unclosed(1, "("))
		assertErrors("\$ print(1,", unclosed(1, "("))
		assertErrors("\$ print((1 + 2)\nsay a\n\$ 1 2", unclosed(1, "("), unexpected(3, "2"))
		assertErrors("\$ print(1\nsay don't\nsay /* \$ (\n\$ 1 2", unclosed(1, "("), unexpected(4, "2"))
		assertErrors("\$ print(\n    1,\n    (2,\n    for\n\$ 1 2", unclosed(1, "("), unexpected(5, "2"))
		assertErrors("\$ (1\n\$ (2\n\$ (3", unclosed(1, "("), unclosed(2, "("), unclosed(3, "("))
		assertErrors("\$ print(1]\n\$ 1 2", unclosed(1, "("), unexpected(2, "2"))
		assertErrors("\$ print([1)\n\$ 1 2", unclosed(1, "["), unexpected(2, "2"))
		assertErrors("\$ print({\n1)\n\$ 1 2", unclosed(1, "{"), unexpected(3, "2"))
		assertErrors("class A(\n    val b = (\nval c = 1 2", unsupported(1, "class"), unexpected(3, "2"))

		val quotes = "\"\"\""
		assertErrors("\$ f($quotes\nfor\n$quotes, 1\n\$ 1 2", unclosed(1, "("), unexpected(4, "2"))
	}

	@Test
	fun `続きの行の間違いを、元の行番号で報告する`() {
		assertErrors(
			"val x = (1\n\n    + 300b\n    + 1)\nval y = (1 +\n    2 3)",
			CompileError("Test.lmc", 3, ErrorKind.NUMBER_OUT_OF_RANGE, listOf("300b", "byte")),
			unexpected(6, "3"),
		)
	}

	private fun assertPrinted(source: String, vararg expected: String) {
		val kit = ScriptTestKit()
		kit.load(source)

		kit.run()

		assertEquals(expected.toList(), kit.printed)
	}

	private fun assertErrors(source: String, vararg expected: CompileError) =
		assertEquals(expected.toList(), compileErrors(source), source)

	private fun unexpected(line: Int, token: String) =
		CompileError("Test.lmc", line, ErrorKind.UNEXPECTED_TOKEN, listOf(token))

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

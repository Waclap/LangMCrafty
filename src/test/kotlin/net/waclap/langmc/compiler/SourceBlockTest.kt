// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import net.waclap.langmc.compiler.ScriptTestKit.Expansion
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I
import net.waclap.mcvm.model.FrameImage

class SourceBlockTest {
	private val kit = ScriptTestKit().apply {
		expansions["as @a"] = Expansion.Targets("alice", "bob")
		expansions["at @s"] = Expansion.Targets("here")
		expansions["as @e[limit=0]"] = Expansion.Targets()
		expansions["as"] = Expansion.Invalid("incomplete")
		expansions["in none"] = Expansion.Failed("no such world")
	}

	@Test
	fun `展開した対象ごとの文脈で、コマンドと表示を記録する`() {
		kit.loadCode {
			appendCommand("before")
			appendSourceBlock("as @a") {
				appendCommand("outer")
				appendSourceBlock("at @s") { appendPrint("inner") }
				appendCommand("restored")
			}
			appendSourceBlock("as @e[limit=0]") { appendCommand("never") }
			appendCommand("after")
		}
		kit.run()

		assertEquals(
			listOf(
				"server" to "before",
				"server/alice" to "outer",
				"server/alice/here" to "print: inner",
				"server/alice" to "restored",
				"server/bob" to "outer",
				"server/bob/here" to "print: inner",
				"server/bob" to "restored",
				"server" to "after",
			),
			kit.sourcedEvents,
		)
		assertEquals(listOf("as @a", "at @s", "at @s", "as @e[limit=0]"), kit.expandedModifiers)
		assertEquals(0, kit.sourceDepth)
	}

	@Test
	fun `src_pop で抜けると、残りの対象を飛ばして元の文脈に戻る`() {
		kit.loadCode {
			val after = createAnchor()
			appendSourceBlock("as @a") {
				appendCommand("first")
				append(I.SRC_POP, I.JMP)
				appendIndex(after)
			}
			placeAnchor(after)
			appendCommand("after")
		}
		kit.run()

		assertEquals(listOf("server/alice" to "first", "server" to "after"), kit.sourcedEvents)
		assertEquals(0, kit.sourceDepth)
	}

	@Test
	fun `展開の失敗は CommandException になり、元の文脈に戻る`() {
		for ((modifiers, message) in listOf("as" to "incomplete", "in none" to "no such world")) {
			val kit = ScriptTestKit().apply { expansions += this@SourceBlockTest.kit.expansions }
			kit.loadCode { appendSourceBlock(modifiers) { appendCommand("never") } }

			val error = kit.runError()

			assertEquals("CommandException" to "command failed: $modifiers: $message", error.kind to error.message)
			assertEquals(listOf(modifiers), kit.expandedModifiers)
			assertEquals(emptyList(), kit.commands)
			assertEquals(0, kit.sourceDepth)
		}
	}

	@Test
	fun `ブロックの中の例外で止まった後は、元の文脈に戻る`() {
		kit.loadCode {
			appendCommand("start")
			appendSourceBlock("as @a") {
				appendSourceBlock("at @s") { appendCommand("crash") }
			}
		}

		repeat(2) {
			kit.sourcedEvents.clear()

			assertEquals("ArithmeticException", kit.runError().kind)
			assertEquals(listOf("server" to "start", "server/alice/here" to "crash"), kit.sourcedEvents)
			assertEquals(0, kit.sourceDepth)
		}
	}

	@Test
	fun `10 個の構文を読み、適用した文脈でブロックを実行する`() {
		for (keyword in listOf("as", "at", "positioned", "rotated", "facing", "anchored", "in", "align", "on", "summon")) {
			kit.expansions["$keyword x y"] = Expansion.Targets(keyword)
			assertEvents(
				"$keyword(\"x y\"):\n    say a\n    § print(1)\nsay b",
				"server/$keyword" to "say a", "server/$keyword" to "print: 1", "server" to "say b",
			)
		}
	}

	@Test
	fun `対象の数だけ順にブロックを実行し、対象が無ければ何もせずに次へ進む`() {
		assertEvents("at(\"@s\"):\n    say a\nsay b", "server/here" to "say a", "server" to "say b")
		assertEvents(
			"as(\"@a\"):\n    say a\n    say b\nsay c",
			"server/alice" to "say a", "server/alice" to "say b",
			"server/bob" to "say a", "server/bob" to "say b",
			"server" to "say c",
		)
		assertEvents("as(\"@e[limit=0]\"):\n    say a\nsay b", "server" to "say b")
	}

	@Test
	fun `1 行に並べた構文は 1 回で展開し、入れ子の構文は対象ごとに展開する`() {
		kit.expansions["as @a at @s"] = Expansion.Targets("alice-here", "bob-here")
		assertEvents(
			"""
			as("@a") at("@s"):
			    say a
			as("@a"):
			    at("@s"):
			        say b
			    say c
			""",
			"server/alice-here" to "say a",
			"server/bob-here" to "say a",
			"server/alice/here" to "say b",
			"server/alice" to "say c",
			"server/bob/here" to "say b",
			"server/bob" to "say c",
			modifiers = listOf("as @a at @s", "as @a", "at @s", "at @s"),
		)
	}

	@Test
	fun `同じ構文のくり返しと、文字列の中の別の修飾を、書かれた順につなぐ`() {
		val lines = mapOf(
			"""positioned("~ ~1 ~") as("@a") positioned("~ ~1 ~"):""" to "positioned ~ ~1 ~ as @a positioned ~ ~1 ~",
			"""as("@a at @s if block ~ ~-1 ~ stone") anchored("eyes"):""" to "as @a at @s if block ~ ~-1 ~ stone anchored eyes",
			"""as("@a")at("@s") : // コメント""" to "as @a at @s",
			"as(\n  \"@a\"\n) at(\n  \"@s\"\n):" to "as @a at @s",
		)
		for ((line, modifiers) in lines) {
			kit.expansions[modifiers] = Expansion.Targets("x")
			assertEvents("$line\n    say a", "server/x" to "say a", modifiers = listOf(modifiers))
		}
	}

	@Test
	fun `ブロックの中で変えた変数を、次の対象とブロックの後に引き継ぐ`() = assertEvents(
		"""
		var count = 0
		as("@a"):
		    val next = count + 1
		    § count = next
		    say §count
		say §count
		""",
		"server/alice" to "say 1", "server/bob" to "say 2", "server" to "say 2",
	)

	@Test
	fun `関数の中のコマンドを、呼び出したときの文脈で実行する`() = assertEvents(
		"""
		as("@a"):
		    § f()
		§ f()
		fun f():
		    say a
		    at("@s"):
		        say b
		""",
		"server/alice" to "say a", "server/alice/here" to "say b",
		"server/bob" to "say a", "server/bob/here" to "say b",
		"server" to "say a", "server/here" to "say b",
	)

	@Test
	fun `引数には、string のすべての式を書ける`() {
		val expressions = listOf(
			"\"@a\"", "\"@§c\"", "\"@§{NAME}\"", "NAME2", "text", "\"@\" + c", "f()", "c == \"a\" ? \"@a\" : \"@s\"",
			"if (true) \"@a\" else c", "(text = \"@a\")",
		)
		for (expression in expressions) {
			assertEvents(
				"""
				const NAME = "a"
				const NAME2 = "@a"
				var c = "a"
				var text = "@a"
				as($expression):
				    say a
				fun f() -> string:
				    return "@a"
				""",
				"server/alice" to "say a", "server/bob" to "say a",
			)
		}
	}

	@Test
	fun `引数を、ブロックに入る前に外側の文脈で、左から順に 1 回だけ計算する`() {
		kit.expansions["as @a at @s positioned 1 2 3"] = Expansion.Targets("x", "y")
		assertEvents(
			"""
			at("@s"):
			    as(f("@a")) at("@s") positioned("§{run("return 1")} §{run("return 2")} 3"):
			        say a
			fun f(value: string) -> string:
			    say §value
			    return value
			""",
			"server/here" to "say @a", "server/here" to "return 1", "server/here" to "return 2",
			"server/here/x" to "say a", "server/here/y" to "say a",
		)
	}

	@Test
	fun `引数とブロックの中で起きた例外の行を返す`() {
		val sources = mapOf(
			"var zero = 0\nas(\"@a\") positioned(\n    \"§{1 / zero}\"\n):\n    say a" to 3,
			"var zero = 0\nas(\"@a\"):\n    say a\n    § 1 / zero" to 4,
			"var zero = 0\nas(\"@a\"):\n    say a\n§ 1 / zero" to 4,
		)
		for ((source, line) in sources) {
			val kit = createKit()
			kit.load(source.withDollars())
			assertEquals("ArithmeticException" to line, kit.runError().run { kind to this.line }, source)
			assertEquals(0, kit.sourceDepth)
		}
	}

	@Test
	fun `引数の型と数の間違いをエラーにする`() {
		val headers = mapOf(
			"as(1):" to error(1, ErrorKind.TYPE_MISMATCH, "string", "int"),
			"as(\"@a\") at(true):" to error(1, ErrorKind.TYPE_MISMATCH, "string", "bool"),
			"as('a'):" to error(1, ErrorKind.TYPE_MISMATCH, "string", "char"),
			"as(\n\"@a\") at(\n1):" to error(3, ErrorKind.TYPE_MISMATCH, "string", "int"),
			"as(print(1)):" to error(1, ErrorKind.NO_RETURN_VALUE),
			"as():" to error(1, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"as(\"@a\") at():" to error(1, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"as(\"@a\", \"@s\"):" to error(1, ErrorKind.UNEXPECTED_TOKEN, ","),
			"as(\"@a\",):" to error(1, ErrorKind.UNEXPECTED_TOKEN, ","),
		)
		assertHeaderErrors(headers)
		assertErrors(
			"as(1) at(2):\n    § x",
			error(1, ErrorKind.TYPE_MISMATCH, "string", "int"), error(2, ErrorKind.UNKNOWN_VARIABLE, "x"),
		)
	}

	@Test
	fun `行末の「：」の不足と、構文の間の余分な語をエラーにする`() {
		assertHeaderErrors(
			mapOf(
				"as(\"@a\")" to error(1, ErrorKind.MISSING_BLOCK_COLON),
				"as(\"@a\") at(\"@s\")" to error(1, ErrorKind.MISSING_BLOCK_COLON),
				"as(\"@a\") say hi" to error(1, ErrorKind.UNEXPECTED_TOKEN, "say"),
				"as(\"@a\") run(\"say a\"):" to error(1, ErrorKind.UNEXPECTED_TOKEN, "run"),
				"as(\"@a\") if(\"block\"):" to error(1, ErrorKind.UNEXPECTED_TOKEN, "if"),
				"as(\"@a\") at \"@s\":" to error(1, ErrorKind.UNEXPECTED_TOKEN, "at"),
				"as(\"@a\") in \"x\":" to error(1, ErrorKind.UNEXPECTED_TOKEN, "in"),
				"as(\"@a\"), at(\"@s\"):" to error(1, ErrorKind.UNEXPECTED_TOKEN, ","),
				"as(\"@a\") + \"x\":" to error(1, ErrorKind.UNEXPECTED_TOKEN, "+"),
				"as(\"@a\").at(\"@s\"):" to error(1, ErrorKind.UNEXPECTED_TOKEN, "."),
				"as(\"@a\")@name:" to error(1, ErrorKind.UNEXPECTED_TOKEN, "@"),
				"as(\"@a\"): say a" to error(1, ErrorKind.BLOCK_ON_SAME_LINE),
			),
		)
		assertErrors("as(\"@a\"):\nsay a", error(1, ErrorKind.EMPTY_BLOCK))
	}

	@Test
	fun `continue で次の対象へ進み、break で残りの対象を飛ばす`() {
		val source = """
			var i = 0
			as("@a"):
			    § i++
			    say a§i
			    if i == 1:
			        JUMP
			    when i:
			        case 2:
			            JUMP
			    say never
			say end
			"""
		assertEvents(
			source.replace("JUMP", "continue"),
			"server/alice" to "say a1", "server/bob" to "say a2", "server" to "say end",
		)
		assertEvents(source.replace("JUMP", "break"), "server/alice" to "say a1", "server" to "say end")
		for (jump in listOf("continue", "break")) {
			assertEvents("at(\"@s\"):\n    say a\n    $jump\nsay end", "server/here" to "say a", "server" to "say end")
		}
	}

	@Test
	fun `入れ子の構文では、一番内側のものだけを抜ける`() {
		val source = """
			as("@a"):
			    at("@s"):
			        as("@a"):
			            say a
			            JUMP
			        say b
			    say c
			"""
		fun events(target: String, count: Int) =
			List(count) { "server/$target/here/${listOf("alice", "bob")[it]}" to "say a" } +
				listOf("server/$target/here" to "say b", "server/$target" to "say c")
		assertEvents(source.replace("JUMP", "break"), *(events("alice", 1) + events("bob", 1)).toTypedArray())
		assertEvents(source.replace("JUMP", "continue"), *(events("alice", 2) + events("bob", 2)).toTypedArray())
	}

	@Test
	fun `構文の中の while では、while に対して働く`() = assertEvents(
		"""
		as("@a"):
		    var i = 0
		    while true:
		        § i++
		        if i == 1:
		            continue
		        say §i
		        break
		    say after
		say end
		""",
		"server/alice" to "say 2", "server/alice" to "say after",
		"server/bob" to "say 2", "server/bob" to "say after",
		"server" to "say end",
	)

	@Test
	fun `while の中の構文では、ラベルが無ければ構文だけを抜ける`() = assertEvents(
		"""
		var i = 0
		while i < 2:
		    § i++
		    as("@a"):
		        say §i
		        break
		    say after
		""",
		"server/alice" to "say 1", "server" to "say after", "server/alice" to "say 2", "server" to "say after",
	)

	@Test
	fun `ラベルを指定すると、途中のすべての構文を抜けて外側の while に働く`() = assertEvents(
		"""
		at("@s"):
		    var i = 0
		    while@outer true:
		        § i++
		        say start §i
		        as("@a"):
		            while true:
		                at("@s") :
		                    say §i
		                    if i == 1:
		                        continue@outer
		                    break@outer
		        say never
		    say after
		say end
		""",
		"server/here" to "say start 1", "server/here/alice/here" to "say 1",
		"server/here" to "say start 2", "server/here/alice/here" to "say 2",
		"server/here" to "say after", "server" to "say end",
	)

	@Test
	fun `return は、ブロックの中で値を計算してから、関数の中のすべての構文を抜ける`() = assertEvents(
		"""
		at("@s"):
		    say §{f(true)}
		    say §{f(false)}
		    val a, b = g()
		    say §a §b
		say end
		fun f(returns: bool) -> int:
		    as("@a"):
		        while true:
		            at("@s"):
		                if returns:
		                    return run("return 5")
		            break
		    say last
		    return 1
		fun g() -> int, string:
		    as("@a"):
		        return run("return 6"), "x"
		    return 0, ""
		""",
		"server/here/alice/here" to "return 5",
		"server/here" to "say 5",
		"server/here" to "say last",
		"server/here" to "say 1",
		"server/here/alice" to "return 6",
		"server/here" to "say 6 x",
		"server" to "say end",
	)

	@Test
	fun `トップレベルの return は、残りの対象を飛ばしてスクリプトを終える`() {
		for ((statement, result) in listOf("return" to 1, "return run(\"return 7\")" to 7)) {
			val kit = createKit()
			kit.load("as(\"@a\"):\n    at(\"@s\"):\n        say a\n        $statement\nsay never")

			assertEquals(result, kit.run())
			assertEquals(setOf("server/alice/here"), kit.sourcedEvents.map { it.first }.toSet())
			assertEquals(if (result == 1) 1 else 2, kit.commands.size)
			assertEquals(0, kit.sourceDepth)
		}
	}

	@Test
	fun `ブロックを、0 回以上実行されるものとして変数と戻り値を調べる`() {
		assertErrors(
			"""
			var a: int
			val b: int
			as("@a"):
			    § a = 1
			    § b = 1
			    val c: int
			    § c = 1
			say §a
			fun f() -> int:
			    as("@a"):
			        return 1
			""",
			error(5, ErrorKind.READ_ONLY_VARIABLE, "b"),
			error(8, ErrorKind.UNASSIGNED_VARIABLE, "a"),
			error(9, ErrorKind.MISSING_RETURN, "f"),
		)
		assertErrors(
			"""
			var a: int
			as("@a"):
			    if test("x"):
			        § a = 1
			        break
			    say §a
			    § a = 2
			say §a
			""",
			error(6, ErrorKind.UNASSIGNED_VARIABLE, "a"), error(8, ErrorKind.UNASSIGNED_VARIABLE, "a"),
		)
	}

	@Test
	fun `ラベルを指定した break で必ず代入した変数は、while の後で使える`() = assertEvents(
		"""
		val a: string
		var b: int
		while@outer true:
		    as("@a"):
		        § b = 1
		        break@outer
		say §b
		§ a = "x"
		say §a
		""",
		"server" to "say 1", "server" to "say x",
	)

	@Test
	fun `引数は、1 回だけ実行されるものとして変数を調べる`() {
		assertEvents(
			"val a: string\nas(a = \"@a\"):\n    say §a\nsay §a",
			"server/alice" to "say @a", "server/bob" to "say @a", "server" to "say @a",
		)
		assertErrors(
			"var a: string\nas(\"@a\") at(a):\n    pass",
			error(2, ErrorKind.UNASSIGNED_VARIABLE, "a"),
		)
	}

	@Test
	fun `範囲外の break と continue、無いラベルをエラーにする`() = assertErrors(
		"""
		as("@a"):
		    break@a
		    § f()
		continue
		fun f():
		    break
		""",
		error(2, ErrorKind.UNKNOWN_LABEL, "a"),
		error(4, ErrorKind.JUMP_OUTSIDE_LOOP, "continue"),
		error(6, ErrorKind.JUMP_OUTSIDE_LOOP, "break"),
	)

	@Test
	fun `構文に付けたラベルをエラーにする`() {
		val kit = ScriptTestKit(findCommandError = { command -> "unknown".takeIf { command.startsWith("as@") } })
		assertEquals(
			error(1, ErrorKind.INVALID_COMMAND, "unknown"),
			kit.compileErrors("as@a(\"@a\"):\n    say a").first(),
		)
	}

	@Test
	fun `定数として計算できる引数を 1 つずつ調べ、間違いを引数の行に報告する`() {
		kit.expansions["at bad"] = Expansion.Invalid("bad at")
		kit.expansions["on bad"] = Expansion.Invalid("bad on")
		val invalidAt = error(2, ErrorKind.INVALID_MODIFIER, "bad at")
		val headers = mapOf(
			"""at("bad"):""" to listOf(invalidAt),
			"""at("ba§D"):""" to listOf(invalidAt),
			"""at("ba" + D):""" to listOf(invalidAt),
			"""at(1 == 1 ? BAD : "@s"):""" to listOf(invalidAt),
			// ほかの引数は、固定でも可変でも、間違いとして報告しない。
			"""as("@a") at(BAD) positioned("~ ~ ~"):""" to listOf(invalidAt),
			"""as(text) at("bad") positioned("§text"):""" to listOf(invalidAt),
			"""at("bad") on("bad") at("bad"):""" to listOf(invalidAt, error(2, ErrorKind.INVALID_MODIFIER, "bad on")),
			"at(\n    \"bad\"\n) as(text) on(\n    \"bad\"\n):" to
				listOf(error(3, ErrorKind.INVALID_MODIFIER, "bad at"), error(5, ErrorKind.INVALID_MODIFIER, "bad on")),
			"""as(1) at("bad"):""" to listOf(error(2, ErrorKind.TYPE_MISMATCH, "string", "int"), invalidAt),
			"""as():""" to listOf(error(2, ErrorKind.UNEXPECTED_TOKEN, ")")),
		)
		for ((header, expected) in headers) {
			val line = header.lines().size + 2
			assertErrors(
				"const D = \"d\"\nconst BAD = \"bad\"\nvar text = \"x\"\n$header\n    § x",
				*(expected + error(line, ErrorKind.UNKNOWN_VARIABLE, "x")).map { it.copy(line = it.line + 2) }.toTypedArray(),
			)
		}
	}

	@Test
	fun `空の引数も調べる`() {
		kit.expansions["as "] = Expansion.Invalid("empty")
		assertErrors("as(\"\"):\n    pass", error(1, ErrorKind.INVALID_MODIFIER, "empty"))
	}

	@Test
	fun `定数ではない引数と、つないだ修飾の全体は、コンパイル時に調べない`() {
		for (modifiers in listOf("as bad", "as @a at @s", "as @a at bad")) kit.expansions[modifiers] = Expansion.Invalid("bad")
		val headers = listOf(
			"as(text):", "as(\"§text\"):", "as(f()):", "as(\"b\" + f()):", "as(\"§{1 / 0}\"):",
			"as(\"@a\") at(\"@s\"):", "as(\"@a\") at(text):",
		)
		for (header in headers) {
			val source = "var text = \"bad\"\n$header\n    pass\nfun f() -> string:\n    return \"bad\""
			createKit().load(source.withDollars())
		}
	}

	@Test
	fun `修飾の適用に失敗したら、ブロックを実行せずに元の文脈で次へ進み、使えない修飾だけを警告する`() {
		// 固定の修飾は、1 つずつでは正しく、つなぐと失敗するものにする。
		val headers = mapOf(
			"as(\"@a\") on(\"x\"):" to "as @a on x",
			"as(text):" to "as bad",
			"as(\"@a\") on(text):" to "as @a on bad",
		)
		for ((header, modifiers) in headers) {
			for (expansion in listOf(Expansion.Invalid("bad modifier"), Expansion.Failed("not loaded"))) {
				val kit = createKit().apply { expansions[modifiers] = expansion }
				kit.load(
					"""
					var text = "bad"
					at("@s"):
					    var i = 0
					    while i < 2:
					        § i++
					        $header
					            say never
					            break
					        say §i
					say end
					""".trimIndent().withDollars(),
				)
				kit.run()

				val warning = Warning("Test.lmc", 6, "command failed: $modifiers: bad modifier")
				assertEquals(if (expansion is Expansion.Invalid) listOf(warning, warning) else emptyList(), kit.warnings, header)
				assertEquals(
					listOf("server/here" to "say 1", "server/here" to "say 2", "server" to "say end"),
					kit.sourcedEvents,
					header,
				)
				assertEquals(listOf("at @s", modifiers, modifiers), kit.expandedModifiers)
				assertEquals(0, kit.sourceDepth)
			}
		}
	}

	@Test
	fun `引数の計算中とブロックの中の例外は、修飾の失敗として扱わずにそのまま伝える`() {
		val sources = mapOf(
			"as(\"§{runOrThrow(\"fail\")}\"):\n    say never" to ("CommandException" to 1),
			"as(\"@a\"):\n    § runOrThrow(\"fail\")" to ("CommandException" to 2),
			"as(\"@a\"):\n    at(\"@s\"):\n        § runOrThrow(\"invalid\")" to ("CommandException" to 3),
			"as(\"@a\"):\n    crash" to ("ArithmeticException" to 2),
		)
		for ((source, expected) in sources) {
			val kit = createKit()
			kit.load("$source\nsay never".withDollars())

			assertEquals(expected, kit.runError().run { kind to line }, source)
			assertEquals(1, kit.commands.size, source)
			assertEquals(emptyList(), kit.warnings, source)
			assertEquals(0, kit.sourceDepth, source)
		}
	}

	@Test
	fun `ブロックの中でコマンドが失敗しても、残りの処理と対象を続ける`() {
		val kit = createKit()
		kit.load("as(\"@a\"):\n    fail\n    invalid\n    say a\nsay b")
		kit.run()

		assertEquals(
			listOf("alice", "bob").flatMap { name -> listOf("fail", "invalid", "say a").map { "server/$name" to it } } +
				("server" to "say b"),
			kit.sourcedEvents,
		)
		assertEquals(listOf(3, 3), kit.warnings.map { it.line })
	}

	/** それぞれの行を間違いとし、続くブロックの中の間違いも報告することを確かめる。 */
	private fun assertHeaderErrors(headers: Map<String, CompileError>) {
		for ((header, expected) in headers) {
			val line = header.lines().size + 1
			assertErrors("$header\n    § 3 4\n    § x", expected, error(line, ErrorKind.UNEXPECTED_TOKEN, "4"), error(line + 1, ErrorKind.UNKNOWN_VARIABLE, "x"))
		}
	}

	@Test
	fun `ブロックの中の例外を外側で捕まえると、残りの対象を飛ばし、try 文に入ったときの文脈で続ける`() = assertEvents(
		"""
		fun fail():
		    as("@a"):
		        at("@s"):
		            say deep
		            throw new Exception()
		at("@s"):
		    try:
		        as("@a"):
		            at("@s"):
		                say a
		                crash
		            say never
		    catch (e: ArithmeticException):
		        say caught
		    say b
		    try:
		        § fail()
		    catch (e: Exception):
		        say caught
		say c
		""",
		"server/here/alice/here" to "say a",
		"server/here/alice/here" to "crash",
		"server/here" to "say caught",
		"server/here" to "say b",
		"server/here/alice/here" to "say deep",
		"server/here" to "say caught",
		"server" to "say c",
	)

	@Test
	fun `ブロックの中で例外を捕まえると、今の対象の文脈で続け、残りの対象も実行する`() = assertEvents(
		"""
		as("@a"):
		    try:
		        at("@s"):
		            say a
		            throw new Exception()
		    catch (e: Exception):
		        say caught
		    say b
		say c
		""",
		"server/alice/here" to "say a", "server/alice" to "say caught", "server/alice" to "say b",
		"server/bob/here" to "say a", "server/bob" to "say caught", "server/bob" to "say b",
		"server" to "say c",
	)

	@Test
	fun `ブロックと try を break、continue、return で抜けると、抜けた先の文脈に戻る`() {
		assertEvents(
			"""
			as("@a"):
			    try:
			        say a
			        continue
			    catch (e: Exception):
			        say never
			as("@a"):
			    try:
			        throw new Exception()
			    catch (e: Exception):
			        say b
			        break
			say c
			""",
			"server/alice" to "say a", "server/bob" to "say a", "server/alice" to "say b", "server" to "say c",
		)
		assertEvents(
			"""
			var i = 0
			while@outer i < 2:
			    § i++
			    try:
			        as("@a"):
			            try:
			                at("@s"):
			                    say §i
			                    if i == 1:
			                        continue@outer
			                    break@outer
			            catch (e: Exception):
			                say never
			    catch (e: Exception):
			        say never
			say a
			""",
			"server/alice/here" to "say 1", "server/alice/here" to "say 2", "server" to "say a",
		)
		assertEvents(
			"""
			fun find() -> string, int:
			    as("@a"):
			        try:
			            at("@s"):
			                try:
			                    say a
			                    return "x", 1
			                catch (e: Exception):
			                    say never
			        catch (e: Exception):
			            say never
			    return "y", 2
			try:
			    val text, number = find()
			    say §text §number
			    crash
			catch (e: Exception):
			    say caught
			""",
			"server/alice/here" to "say a", "server" to "say x 1", "server" to "crash", "server" to "say caught",
		)
	}

	@Test
	fun `ブロックを抜けて finally を実行するときは、try 文に入ったときの文脈になる`() {
		for (jump in listOf("return 1", "break@outer", "throw new Exception()", "crash")) {
			val commands = if (jump == "crash") arrayOf("server/here/alice/here" to "crash") else emptyArray()
			assertEvents(
				"""
				fun f() -> int:
				    while@outer true:
				        at("@s"):
				            try:
				                as("@a"):
				                    try:
				                        at("@s"):
				                            say a
				                            $jump
				                    finally:
				                        say inner
				                    say never
				            catch (e: Exception):
				                say caught
				                return 1
				            finally:
				                as("@a"):
				                    say outer
				                    break
				                say end
				    return 1
				say §{f()}
				""",
				"server/here/alice/here" to "say a",
				*commands,
				"server/here/alice" to "say inner",
				*(if ("@outer" in jump || "return" in jump) emptyArray() else arrayOf("server/here" to "say caught")),
				"server/here/alice" to "say outer",
				"server/here" to "say end",
				"server" to "say 1",
			)
		}
		// `continue` では、`finally` の後で次の対象へ進む。
		assertEvents(
			"""
			as("@a"):
			    try:
			        at("@s"):
			            say a
			            throw new Exception()
			    catch (e: Exception):
			        continue
			    finally:
			        say b
			    say never
			say c
			""",
			"server/alice/here" to "say a", "server/alice" to "say b",
			"server/bob/here" to "say a", "server/bob" to "say b",
			"server" to "say c",
		)
	}

	@Test
	fun `try の中で修飾の適用に失敗しても、例外にならずに次へ進む`() = assertEvents(
		"""
		try:
		    in("none"):
		        say never
		    say a
		catch (e: Exception):
		    say never
		say b
		""",
		"server" to "say a", "server" to "say b",
	)

	/** [source] を実行し、文脈とコマンドか表示の組が [expected] の順に並び、警告が無く、元の文脈に戻ることを確かめる。[modifiers] があれば、展開した修飾とその順序も調べる。 */
	private fun assertEvents(source: String, vararg expected: Pair<String, String>, modifiers: List<String>? = null) {
		val kit = createKit()
		kit.load(source.trimIndent().withDollars())
		kit.run()

		assertEquals(expected.toList(), kit.sourcedEvents, source)
		assertEquals(emptyList(), kit.warnings, source)
		assertEquals(0, kit.sourceDepth, source)
		if (modifiers != null) assertEquals(modifiers, kit.expandedModifiers, source)
	}

	/** 1 つのキットは 1 回しかコンパイルできないので、[kit] と同じ展開の結果を持つキットを作る。 */
	private fun createKit() = ScriptTestKit().apply { expansions += kit.expansions }

	private fun assertErrors(source: String, vararg expected: CompileError) =
		assertEquals(expected.toList(), createKit().compileErrors(source.trimIndent().withDollars()), source)

	private fun error(line: Int, kind: ErrorKind, vararg args: String) = CompileError("Test.lmc", line, kind, args.toList())
}

/** コンパイラを通さず、[appendCode] が出力するコードをトップレベルに持つスクリプトを実行できる状態にする。 */
private fun ScriptTestKit.loadCode(appendCode: FrameImage.() -> Unit) {
	vm.createClass(ScriptTestKit.CLASS_NAME).createNormalFun("main()I").apply {
		appendCode()
		append(I.PUSH_1, 0, I.RET)
	}
	vm.confirm()
}

private fun FrameImage.appendCommand(command: String) {
	append(I.RUND)
	appendIndex(addStringPool(command))
}

private fun FrameImage.appendPrint(text: String) {
	append(I.STR_EX)
	appendConst4(addStringPool(text))
	append(I.FUN)
	appendIndex(addClassPool("^$RUNTIME_CLASS"))
	appendIndex(addSignaturePool("print(T)"))
}

/** [modifiers] の対象ごとに、[appendBody] が出力するコードを実行する。 */
private fun FrameImage.appendSourceBlock(modifiers: String, appendBody: FrameImage.() -> Unit) {
	val start = createAnchor()
	val end = createAnchor()
	append(I.SRC_WITHD)
	appendIndex(addStringPool(modifiers))
	placeAnchor(start)
	append(I.SRC_NEXT)
	appendIndex(end)
	appendBody()
	append(I.JMP)
	appendIndex(start)
	placeAnchor(end)
}

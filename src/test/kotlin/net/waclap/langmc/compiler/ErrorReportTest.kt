// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.time.Duration
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmRuntimeException
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively

class ErrorReportTest {
	private val kit = ScriptTestKit()

	@Test
	fun `コマンドを書いた順に 1 回ずつ実行する`() {
		kit.load(THREE_COMMANDS)
		assertEquals(emptyList(), kit.commands, "コンパイルしただけでは実行しない")

		kit.run()

		assertEquals(EXPECTED_COMMANDS, kit.commands)
	}

	@Test
	fun `続けて実行すると、同じコマンドをもう一度実行する`() {
		kit.load(THREE_COMMANDS)

		kit.run()
		kit.run()

		assertEquals(EXPECTED_COMMANDS + EXPECTED_COMMANDS, kit.commands)
	}

	@Test
	fun `いろいろな機能を組み合わせたスクリプトを、書かれた順に実行する`() {
		kit.load(
			"""
			# 見回り
			const LIMIT = 3 // 上限
			const TARGET = "@a[limit=§LIMIT]"
			var total = 0
			var health = 20.0d
			say start §TARGET

			fun reward(name: string, count: int = 1) -> int, string:
			    # 配る
			    give §name diamond §count
			    if count > 2:
			        return count * 10, "many"
			    return count, "few"

			fun color(n: int) -> string:
			    return when floorMod(n, 3):
			        case 0 -> "red"
			        case 1, 2 -> n > 1 ? "blue" : "green"
			        else -> "none"

			var wave = 0
			while@waves true:
			    § wave++
			    say wave §wave §{color(wave)} /* そのまま */
			    when wave:
			        case 1:
			            fail §wave
			            val points, _ = reward("Steve")
			            § total += points
			        case 2:
			            § print("失敗: §{run("invalid §wave")}")
			            continue@waves
			        case LIMIT:
			            val points, size = reward(count = wave, name = "Alex")
			            § total += points // 30
			            § print("§size: §total")
			        else:
			            while true:
			                if test("fail") || !test("entity §TARGET"):
			                    say never
			                break@waves
			    § health -= max(wave, 1.5) / 4
			    § print(health.format(1))
			invalid §{min(total, 100)} \
			  §{"<§{health}>"}
			tellraw @a {"text":"§{wave}回 \§total"}
			""".trimIndent().withDollars(),
		)

		kit.run()
		kit.run()

		val expected = """
			say start @a[limit=3]
			say wave 1 green /* そのまま */
			fail 1
			give Steve diamond 1
			print: 19.6
			say wave 2 blue /* そのまま */
			invalid 2
			warn Test.lmc:31: unknown command: invalid 2
			print: 失敗: 0
			say wave 3 red /* そのまま */
			give Alex diamond 3
			print: many: 31
			print: 18.9
			say wave 4 blue /* そのまま */
			execute if fail
			execute if entity @a[limit=3]
			invalid 31 <18.875>
			warn Test.lmc:44: unknown command: invalid 31 <18.875>
			tellraw @a {"text":"4回 §total"}
		""".trimIndent().withDollars().lines()
		assertEquals(expected + expected, kit.events)
	}

	@Test
	fun `ループから呼び出した関数の例外で止まるまでの実行を、すべて残す`() {
		kit.load(
			"""
			const BASE = 10

			fun share(players: int, total: int = BASE) -> int:
			    say share §total §players
			    fail share
			    val each = (total
			        / players)
			    say each §each
			    return each

			var players = 2
			while players >= 0:
			    § print(share(players))
			    invalid §players
			    § players--
			say never
			""".trimIndent().withDollars(),
		)

		assertEquals(ScriptError("ArithmeticException", "division by zero", "Test.lmc", 7), kit.runError())
		assertEquals(
			listOf(
				"say share 10 2", "fail share", "say each 5", "print: 5", "invalid 2", "warn Test.lmc:14: unknown command: invalid 2",
				"say share 10 1", "fail share", "say each 10", "print: 10", "invalid 1", "warn Test.lmc:14: unknown command: invalid 1",
				"say share 10 0", "fail share",
			),
			kit.events,
		)
	}

	@Test
	fun `空のファイルは、何も実行せずに終わる`() {
		kit.load("")

		kit.run()

		assertEquals(emptyList(), kit.commands)
	}

	@Test
	fun `エラーがあるときは、行番号つきで報告し、VM に登録しない`() {
		val errors = kit.compileErrors(
			"""
			say first

			for 0..<10: (i)
			say last
			""".trimIndent(),
		)

		assertEquals(listOf(CompileError("Test.lmc", 3, ErrorKind.UNSUPPORTED_LINE, listOf("for"))), errors)
		assertNull(kit.vm.findClass(ScriptTestKit.CLASS_NAME))
	}

	@Test
	fun `例外で止まったとき、内容と行を返し、それより前のコマンドは残る`() {
		kit.load("say first\nval zero = 0\nsay second\n\$ print(1 / zero)\nsay last")

		val error = kit.runError()

		assertEquals(ScriptError("ArithmeticException", "division by zero", "Test.lmc", 4), error)
		assertEquals(listOf("say first", "say second"), kit.commands)
		assertEquals(emptyList(), kit.printed)
	}

	@Test
	fun `捕まえなかった独自の例外では、パッケージを除いたクラス名を返す`() {
		val error = "a.b.GameError" to "package a.b\nclass open:\n    L extends Exception\n    constructor(text: string):\n        § super(text)"
		val child = "a.ClassInitializationException" to
			"package a\nclass:\n    L extends a.b.GameError\n    constructor(text: string):\n        § super(text)"
		val cause = "x initialization failed: mcvm.lang.y"
		val expected = mapOf(
			"throw new a.b.GameError(\"no game\")" to ScriptError("GameError", "no game", "p/Test.lmc", 1),
			"throw new a.b.GameError(\"\")" to ScriptError("GameError", null, "p/Test.lmc", 1),
			// 標準の例外と同じ名前でも、メッセージは変えない。
			"throw new a.ClassInitializationException(\"$cause\")" to ScriptError("ClassInitializationException", cause, "p/Test.lmc", 1),
			"say a\nthrow new CommandException(\"b\")" to ScriptError("CommandException", "b", "p/Test.lmc", 2),
			"throw new Exception()" to ScriptError("Exception", null, "p/Test.lmc", 1),
		)
		for ((source, scriptError) in expected) {
			val kit = ScriptTestKit()
			assertEquals(emptyList(), kit.compile(kit.project("p", "Test" to source, error, child)).values.single(), source)
			kit.vm.confirm()
			assertEquals(scriptError, kit.runError(), source)
		}
	}

	@Test
	fun `複数行の式では、例外が起きた演算子の行を返す`() = assertErrorLines(
		"\$ print(\n1\n/\n0\n)" to 3,
		"\$ print(1 +\n2 +\n3 / 0)" to 3,
		"\$ print(1 / 0 +\n2 +\n3)" to 1,
		// 別の行にある値を計算した後で、演算子の行に戻る。
		"\$ print(1 / (\n2 -\n2\n))" to 1,
		"\$ print((\n1\n) / (0 *\n2))" to 3,
		"\$ print(2 **\n(0 -\n1))" to 1,
		"\$ print(1 +\n2 ** (\n-1\n))" to 2,
		"\$ print((long) (\n1 /\n0\n))" to 2,
		"\$ print(-(\n1\n) %\n0)" to 3,
		"\$ print(true &&\n(1\n/ 0 == 0))" to 3,
		"\$ print((false ||\ntrue) &&\n1 / 0 == 0)" to 3,
	)

	@Test
	fun `宣言と代入で起きた例外の行を返す`() = assertErrorLines(
		"val x = 1 / 0" to 1,
		"val x = (\n1l / 0l\n)" to 2,
		"var x = 1\n\$ x /= (\n0\n)" to 2,
		"var x = 1\n\$ print(\nx %=\n0)" to 3,
		"var x = 0\n\$ print(1 +\nx++ +\n1 / --x)" to 4,
	)

	@Test
	fun `続きの行、コメント、複数行の文字列の後でも、元の行を返す`() = assertErrorLines(
		"\$ print(1 +\n2)\n\$ 1 / 0" to 3,
		"\n# comment\n\n\$ 1 /* a\nb */ / 0" to 5,
		"\$ 1 // comment\n\n    # comment\n\$ 1 / 0" to 4,
		"say first\r\n\r\n\$ print(1 +\r\n1 / 0)\r\n" to 4,
		"say a \\\n  b \\\n  c\n\$ 1 / 0" to 4,
		"\$ print(\"\"\"\n  a\n\n  b\n  \"\"\")\n\$ 1 / 0" to 6,
		"\$ print(\"\"\"\n  a\n  \"\"\" + \"\${1 / 0}\")" to 3,
	)

	@Test
	fun `埋め込みの式で起きた例外は、式が書かれた行を返す`() = assertErrorLines(
		"say \${1 / 0}" to 1,
		"say a \\\n  b \${1} \\\n  \${1 / 0} \\\n  \${2}" to 3,
		"say \$\\\n{1 / 0}" to 2,
		"\$ print(\"\${1 / 0}\")" to 1,
		"\$ print(\"\"\"\n  a\n  \${1}\n  \${1 / 0}\n  \"\"\")" to 4,
	)

	@Test
	fun `1 つの VM に登録した複数のファイルを区別する`() {
		val sources = listOf(
			SourceFile("First", "a/first.lmc", "\$ 1 / 0"),
			SourceFile("Second", "second.lmc", "\n\n\$ 2 ** -1"),
		)
		assertEquals(emptyList(), kit.compile(*sources.toTypedArray()))
		kit.vm.confirm()

		val errors = sources.map { source ->
			kit.compiler.describe(assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic(source.className, "main()I") })
		}

		val expected = listOf(
			ScriptError("ArithmeticException", "division by zero", "a/first.lmc", 1),
			ScriptError("ArithmeticException", "negative exponent", "second.lmc", 3),
		)
		assertEquals(expected, errors)
	}

	@Test
	fun `スクリプトの外で起きた例外では、ファイル名と行が無い`() {
		kit.load("say first")

		val exception = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic("Missing", "main()") }
		val error = kit.compiler.describe(exception)

		assertEquals(ScriptError("MethodNotFoundException", exception.exceptionMessage, null, null), error)
	}

	@Test
	fun `例外のオブジェクトが無いときも、VM のメッセージを返す`() {
		kit.load("say first")

		val exception = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic(ScriptTestKit.CLASS_NAME, "main(") }
		val error = kit.compiler.describe(exception)

		assertNull(exception.exception)
		assertEquals(ScriptError("McvmRuntimeException", exception.message, null, null), error)
	}

	@Test
	fun `コマンドの中で起きた、コマンドの失敗ではない例外は、警告にせず、元の行で止まる`() {
		val sources = mapOf(
			"say a\ncrash\nsay b" to 2,
			"val x = 1\nsay a\ncrash \$x \\\n  \$x\nsay b" to 3,
			"say a\n\$ print(1 +\nrun(\n\"crash\"))\nsay b" to 3,
			"say a\n\$ print(1 +\nrunOrThrow(\n\"crash\"))\nsay b" to 3,
			"say a\n\$ print(\ntest(\n\"crash\"))\nsay b" to 3,
		)
		for ((source, line) in sources) {
			val kit = ScriptTestKit()
			kit.load(source)

			assertEquals(ScriptError("ArithmeticException", "crashed", "Test.lmc", line), kit.runError(), source)
			assertEquals(2, kit.commands.size, source)
			assertEquals(emptyList(), kit.warnings, source)
		}
	}

	/** それぞれのソースの実行が、対応する行の例外で止まることを確かめる。 */
	private fun assertErrorLines(vararg expected: Pair<String, Int>) {
		for ((source, line) in expected) {
			val kit = ScriptTestKit()
			kit.load(source)
			val error = kit.runError()
			assertEquals(listOf("ArithmeticException", "Test.lmc", line), listOf(error.kind, error.path, error.line), source)
		}
	}

	@Test
	fun `まだ対応していない構文は、コマンドとして実行せずにエラーにする`() {
		val expectedKinds = mapOf(
			"\$ count in 1" to ErrorKind.UNSUPPORTED_SYNTAX,
			"data<T>(val value: T)" to ErrorKind.UNSUPPORTED_SYNTAX,
		)

		for ((source, kind) in expectedKinds) {
			val error = ScriptTestKit().compileErrors(source).first()
			assertEquals(1 to kind, error.line to error.kind, source)
		}
	}

	@Test
	fun `言語ファイルに、すべてのエラーの文言がある`() {
		assertTrue(languages.keys.containsAll(listOf("en_us.json", "ja_jp.json")))

		for ((file, texts) in languages) {
			val errorKeys = texts.keys.filter { it.startsWith("langmc.error.") }.toSet()
			assertEquals(ErrorKind.entries.map { it.translationKey }.toSet(), errorKeys, file)
		}
	}

	@Test
	fun `文言が使う値の番号を数える`() {
		assertEquals(emptySet(), placeholderNumbers("100%%s"))
		assertEquals(setOf(1, 2), placeholderNumbers("%s と %s"))
		assertEquals(setOf(1, 2), placeholderNumbers("%2\$s, %1\$s"))
		assertEquals(setOf(2), placeholderNumbers("%2\$s"))
	}

	@Test
	fun `離れた場所の 3 つの間違いを、行番号の順に 3 件で報告する`() {
		assertErrors(
			"fun f() -> int:\n    return \"a\"\nsay a\nval x: int = 1.5d\nif true:\n    § 1 2\nsay b",
			error(2, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error(4, ErrorKind.TYPE_MISMATCH, "int", "double"),
			error(6, ErrorKind.UNEXPECTED_TOKEN, "2"),
		)
		assertErrors(
			"§ f(\nval x: int = \"a\"\nsay §{1 +}\n§ print(x)\n§ y",
			error(1, ErrorKind.UNCLOSED_BRACKET, "("),
			error(2, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error(3, ErrorKind.UNEXPECTED_TOKEN, "}"),
			error(5, ErrorKind.UNKNOWN_VARIABLE, "y"),
		)
	}

	@Test
	fun `同じ行の同じ間違いを 1 件にまとめ、違う間違いは別に報告する`() {
		val pair = "fun f() -> int, int:\n    return 1, 2\n"
		val multiple = error(3, ErrorKind.MULTIPLE_RETURN_VALUES, "2")
		assertErrors("§ max(max(max(1)))", error(1, ErrorKind.MISSING_ARGUMENT, "max", "b"))
		assertErrors("${pair}§ f() == f()", multiple)
		assertErrors("${pair}val x = true ? f() : f()", multiple)
		assertErrors("${pair}fun g() -> int, int: // a\n    return f(), f()", multiple.copy(line = 4))
		assertErrors("fun f(a: int, b: string = \"§a§a\"):\n    pass", error(1, ErrorKind.PARAMETER_IN_DEFAULT_VALUE, "a"))
		assertErrors("§ x + x + y", error(1, ErrorKind.UNKNOWN_VARIABLE, "x"), error(1, ErrorKind.UNKNOWN_VARIABLE, "y"))
		assertErrors("§ x\n§ x", error(1, ErrorKind.UNKNOWN_VARIABLE, "x"), error(2, ErrorKind.UNKNOWN_VARIABLE, "x"))
		assertErrors(
			"§ print(\"\\q\" +\n\"\\z\" + 1a)",
			error(1, ErrorKind.INVALID_ESCAPE, "\\q"),
			error(2, ErrorKind.INVALID_ESCAPE, "\\z"),
			error(2, ErrorKind.INVALID_NUMBER, "1a"),
		)
	}

	@Test
	fun `閉じられていない括弧と埋め込みの続きの行に、関係のないエラーを追加しない`() {
		val bracket = error(1, ErrorKind.UNCLOSED_BRACKET, "(")
		val sources = mapOf(
			"§ (\n1\n]" to bracket,
			"say §{print(\n1\n)}" to error(1, ErrorKind.UNCLOSED_EMBEDDING),
			"if (true\n:\n    say a" to bracket,
			"if (true\n&& false\n]:\n    say a" to bracket,
			"fun f(a: int\n:\n    say a" to bracket,
			"while true:\n    § (\n    1\n    ]\n    say a" to bracket.copy(line = 2),
		)
		for ((source, expected) in sources) {
			val nextLine = source.lines().size + 1
			val errors = compileErrors(ScriptTestKit({ it == "say" }, { "bad".takeIf { _ -> !it.startsWith("say ") } }), "$source\nsay b\n§ y")
			assertEquals(listOf(expected, error(nextLine + 1, ErrorKind.UNKNOWN_VARIABLE, "y")), errors, source)
		}
	}

	@Test
	fun `閉じられていない括弧が、後の文の間違いを隠さない`() {
		assertErrors(
			"§ print((1)\n§ y\n§ print(2))\n§ z",
			error(1, ErrorKind.UNCLOSED_BRACKET, "("),
			error(2, ErrorKind.UNKNOWN_VARIABLE, "y"),
			error(3, ErrorKind.UNEXPECTED_TOKEN, ")"),
			error(4, ErrorKind.UNKNOWN_VARIABLE, "z"),
		)
		assertErrors(
			"for x: (i)\n    § f(\n    say a\nsay b\n§ y",
			error(1, ErrorKind.UNSUPPORTED_LINE, "for"), error(5, ErrorKind.UNKNOWN_VARIABLE, "y"),
		)
		assertErrors(
			"say §{a\nval x = (\n1\n)\n§ y",
			error(1, ErrorKind.UNCLOSED_EMBEDDING), error(5, ErrorKind.UNKNOWN_VARIABLE, "y"),
		)
	}

	@Test
	fun `1 つの構文の間違いから、関係のないエラーを続けて出さない`() {
		val orphan = error(1, ErrorKind.ELSE_WITHOUT_IF, "else")
		assertErrors("else", orphan)
		assertErrors("else:", orphan)
		assertErrors("else 1 2:\n    § y", orphan, error(2, ErrorKind.UNKNOWN_VARIABLE, "y"))
		assertErrors(
			"val x = if (true) 1\nelse 2\n§ x\n§ y",
			error(1, ErrorKind.MISSING_ELSE_VALUE, "if", "else"), error(4, ErrorKind.UNKNOWN_VARIABLE, "y"),
		)
		assertErrors(
			"if true:\n    val x = if (true) 1\nelse:\n    § y",
			error(2, ErrorKind.MISSING_ELSE_VALUE, "if", "else"), error(4, ErrorKind.UNKNOWN_VARIABLE, "y"),
		)
		assertErrors("while@a\\\n true:\n    § y", error(1, ErrorKind.UNEXPECTED_TOKEN, "\\"), error(3, ErrorKind.UNKNOWN_VARIABLE, "y"))
		assertErrors("§ print(1) \\\n\n§ y", error(1, ErrorKind.UNEXPECTED_TOKEN, "\\"), error(3, ErrorKind.UNKNOWN_VARIABLE, "y"))
		assertErrors(
			"while@a@b true:\n    break@a\n    break@b\n    break@c",
			error(1, ErrorKind.UNEXPECTED_TOKEN, "@"), error(4, ErrorKind.UNKNOWN_LABEL, "c"),
		)
		assertErrors("fun f<T>(a: T):\n    pass\n§ f<Int>(1)", error(1, ErrorKind.UNSUPPORTED_SYNTAX, "<"), error(3, ErrorKind.UNSUPPORTED_SYNTAX, "<"))
	}

	@Test
	fun `文字の途中の「'」から、2 つ目のエラーを出さない`() {
		val split = error(1, ErrorKind.INVALID_CHAR, "'don'")
		assertErrors("§ print('don't')", split)
		assertErrors("§ print('don't')\n§ y", split, error(2, ErrorKind.UNKNOWN_VARIABLE, "y"))
		assertErrors("§ print('dogs' bone')", error(1, ErrorKind.INVALID_CHAR, "'dogs'"))
		assertErrors("§ print(1a, 'don't')", error(1, ErrorKind.INVALID_NUMBER, "1a"), split)
		assertErrors("§ max('ab', 'c)", error(1, ErrorKind.INVALID_CHAR, "'ab'"), error(1, ErrorKind.UNCLOSED_QUOTE, "'"))
	}

	@Test
	fun `if の中身を字下げしていないとき、続きの elif と else は報告しない`() {
		fun empty(line: Int) = error(line, ErrorKind.EMPTY_BLOCK)

		fun unknown(line: Int, name: String) = error(line, ErrorKind.UNKNOWN_VARIABLE, name)

		assertErrors("if true:\nsay a\nelse:\n    say b", empty(1))
		assertErrors("if true:\nsay a\nsay b\nelse:\nsay c", empty(1), empty(4))
		assertErrors("if true:\n§ x\nelif y:\n§ z\nelse:\n    § w", empty(1), unknown(2, "x"), empty(3), unknown(3, "y"), unknown(4, "z"), unknown(6, "w"))
		assertErrors("if true:\n    say a\nelif true:\nsay b\nelse:\n    say c", empty(3))
		assertErrors("if true:\nif true:\n    say a\nelse:\n    say b\nelse:\n    say c", empty(1))
		assertErrors("fun f(a: bool) -> int:\n    if a:\n    return 1\n    else:\n        return 2\n§ f(true)", empty(2))
		assertErrors("var x: int\nif true:\n§ x = 1\nelse:\n    § x = 2\n§ x", empty(2))

		val orphan = error(5, ErrorKind.ELSE_WITHOUT_IF, "else")
		assertErrors("if true:\nsay a\nelse:\n    say b\nelse:\n    say c", empty(1), orphan)
		assertErrors("if true:\nsay a\nelse:\nsay b\nelse:\n    say c", empty(1), empty(3), orphan)
		assertErrors("if true:\n    if true:\n    pass\nsay a\nelse:\n    say b", empty(2), orphan)
	}

	@Test
	fun `when の間違いから、関係のないエラーを続けて出さない`() {
		assertErrors(
			"val x = when 1:\n    case when 2 -> 1\n    else -> y",
			error(2, ErrorKind.WHEN_NOT_AT_LINE_END), error(3, ErrorKind.UNKNOWN_VARIABLE, "y"),
		)
		assertErrors("val x = when 1:\ncase 1 -> 2\nelse -> y\n§ x", error(1, ErrorKind.MISSING_CASE), error(3, ErrorKind.UNKNOWN_VARIABLE, "y"))
		assertErrors(
			"if true:\n    when 1:\n    case 1:\n        § y\n    else:\n        say a\nelse:\n    say b",
			error(2, ErrorKind.MISSING_CASE), error(4, ErrorKind.UNKNOWN_VARIABLE, "y"),
		)
		assertErrors(
			"fun f() -> int, int:\n    return when 1:\n        case 1 -> 2\n        else -> 5, 6",
			error(4, ErrorKind.UNEXPECTED_TOKEN, ","),
		)
		assertErrors(
			"when 1:\n    fun f(a: int):\n        § y\n    case 1:\n        say a\n§ f(1)",
			error(2, ErrorKind.INVALID_WHEN_LINE), error(3, ErrorKind.UNKNOWN_VARIABLE, "y"),
		)
	}

	@Test
	fun `関数の定義の間違いから、関係のないエラーを続けて出さない`() {
		val headers = mapOf(
			"fun f(int a):" to "a",
			"fun f(val a: int):" to "val",
			"fun f(vararg a: int):" to "a",
			"fun f(final a: int = 1, int b):" to "a",
			"fun f g(a: int):" to "g",
		)
		for ((header, token) in headers) {
			val kind = if (token == "val" || "int a" in header) ErrorKind.INVALID_NAME else ErrorKind.UNEXPECTED_TOKEN
			val text = if ("int a" in header) "int" else token
			assertErrors("$header\n    § print(a)\n§ f(1)", error(1, kind, text))
		}
		assertErrors("fun f g(a: int):\n    pass\n§ g(1)\n§ h(1)", error(1, ErrorKind.UNEXPECTED_TOKEN, "g"), error(4, ErrorKind.UNKNOWN_FUNCTION, "h"))
	}

	@Test
	fun `値と定数の間違いから、関係のないエラーを続けて出さない`() {
		val pair = "fun f() -> int, int:\n    return 1, 2\n"
		assertErrors("${pair}var i = 0\nval x, y = i = f()\n§ x + y", error(4, ErrorKind.MULTIPLE_RETURN_VALUES, "2"))
		assertErrors("val x: int\nconst C = x\n§ C", error(2, ErrorKind.NOT_CONSTANT))
		assertErrors(
			"val x: int\nval y: int\nconst C = (x = 1)\n§ x\n§ y",
			error(3, ErrorKind.NOT_CONSTANT), error(5, ErrorKind.UNASSIGNED_VARIABLE, "y"),
		)
		assertErrors("var x: int\nwhile tru:\n    § x = 1\n    break\n§ x", error(2, ErrorKind.UNKNOWN_VARIABLE, "tru"))
	}

	/** [depth] 段の入れ子を持つ式。 */
	private val nestedExpressions = mapOf<String, (depth: Int) -> String>(
		"括弧" to { "(".repeat(it) + "1" + ")".repeat(it) },
		"符号" to { "- ".repeat(it) + "i" },
		"否定" to { "!".repeat(it) + "b" },
		"キャスト" to { "(int) ".repeat(it) + "i" },
		"べき乗" to { "i" + " ** i".repeat(it) },
		"三項演算子" to { "b ? 1 : ".repeat(it) + "2" },
		"三項演算子の左" to { "b ? ".repeat(it) + "1" + " : 2".repeat(it) },
		"if" to { "if (b) 1 else ".repeat(it) + "2" },
		"if の条件" to { "if (".repeat(it) + "b" + ") b else b".repeat(it) },
		"関数" to { "f(".repeat(it) + "1" + ")".repeat(it) },
		"名前付き引数" to { "g(b = 1, a = ".repeat(it) + "i" + ")".repeat(it) },
		"標準関数" to { "max(1, ".repeat(it) + "i" + ")".repeat(it) },
		"埋め込み" to { "\"a§{".repeat(it) + "i" + "}\"".repeat(it) },
		"複数行の文字列" to { "\"\"\"a§{".repeat(it) + "i" + "}\"\"\"".repeat(it) },
		"足し算" to { "i" + " + 1".repeat(it) },
		"リテラルの足し算" to { "1" + " + 1".repeat(it) },
		"論理演算" to { "b" + " && b".repeat(it) },
		"代入" to { "i = ".repeat(it) + "1" },
		"format" to { "d" + ".format(1)".repeat(it) },
		"右の括弧" to { "i + (".repeat(it / 2) + (if (it % 2 == 0) "1" else "(1)") + ")".repeat(it / 2) },
	)

	@Test
	fun `式の入れ子を、256 段まで読み、257 段からエラーにする`() {
		val head = "fun f(a: int) -> int:\n    return a\nfun g(a: int, b: int) -> int:\n    return a\nvar i = 1\nval b = true\nval d = 0.5d\n"
		for ((name, nest) in nestedExpressions) {
			val limit = error(8, ErrorKind.NESTING_TOO_DEEP, "256")
			// `format` の結果は文字列なので、続けて呼び出すと型の間違いになる。
			if (name != "format") onSmallStack(name) { ScriptTestKit().load("$head§ ${nest(256)}".withDollars()) }
			for (depth in listOf(257, 1000, 20_000)) {
				onSmallStack("$name $depth") { assertErrors("$head§ ${nest(depth)}\n§ y", limit, error(9, ErrorKind.UNKNOWN_VARIABLE, "y")) }
			}
		}
	}

	@Test
	fun `定数の式の入れ子も、256 段まで計算する`() {
		for (name in listOf("括弧", "リテラルの足し算")) {
			val nest = nestedExpressions.getValue(name)
			onSmallStack(name) { ScriptTestKit().load("const C = ${nest(256)}") }
			assertErrors("const C = ${nest(257)}", error(1, ErrorKind.NESTING_TOO_DEEP, "256"))
		}
	}

	@Test
	fun `ブロックの入れ子を、式と合わせて 256 段まで読む`() {
		fun nest(header: String, depth: Int, last: String) =
			(0..<depth).joinToString("") { " ".repeat(it) + header + "\n" } + " ".repeat(depth) + last

		for (header in listOf("if true:", "while false:", "as(\"@a\"):")) {
			onSmallStack(header) { ScriptTestKit().load(nest(header, 256, "say a")) }
			for (depth in listOf(257, 1000)) {
				onSmallStack(header) {
					assertErrors(nest(header, depth, "§ 1 2") + "\n§ y", error(257, ErrorKind.NESTING_TOO_DEEP, "256"), error(depth + 2, ErrorKind.UNKNOWN_VARIABLE, "y"))
				}
			}
			onSmallStack(header) { ScriptTestKit().load(nest(header, 156, "§ " + "(".repeat(100) + "1" + ")".repeat(100)).withDollars()) }
			assertErrors(nest(header, 156, "§ " + "(".repeat(101) + "1" + ")".repeat(101)), error(157, ErrorKind.NESTING_TOO_DEEP, "256"))
		}
	}

	@Test
	fun `try の入れ子を 256 段まで読み、捕まえた例外を外側へ順に投げ直す`() {
		fun nest(depth: Int, last: String) = (0..<depth).joinToString("") { " ".repeat(it) + "try:\n" } + " ".repeat(depth) + last + "\n" +
			(0..<depth).reversed().joinToString("") { " ".repeat(it) + "catch (e: Exception):\n" + " ".repeat(it + 1) + "throw e\n" }

		onSmallStack("try") {
			val kit = ScriptTestKit()
			kit.load("val error = new Exception(\"a\")\n" + nest(256, "throw error"))
			assertEquals(ScriptError("Exception", "a", "Test.lmc", 1 + 257 + 256 * 2), kit.runError())
		}
		onSmallStack("try") { assertErrors(nest(257, "§ y"), error(257, ErrorKind.NESTING_TOO_DEEP, "256"), error(259, ErrorKind.NESTING_TOO_DEEP, "256")) }
	}

	@Test
	fun `finally のある try の入れ子を 256 段まで読む`() {
		fun nest(depth: Int, header: String, trailer: String) =
			(0..<depth).joinToString("") { (header + "\n").prependIndent(" ".repeat(it)).trimEnd(' ') } + " ".repeat(depth) + "return 5\n" +
				(0..<depth).reversed().joinToString("") { trailer.prependIndent(" ".repeat(it)) + "\n" }

		onSmallStack("try") {
			val kit = ScriptTestKit()
			kit.load("var count = 0\n" + nest(256, "try:", "finally:\n § count++").withDollars())
			assertEquals(5, kit.run())
		}
		onSmallStack("finally") {
			val kit = ScriptTestKit()
			kit.load((0..<256).joinToString("") { val indent = " ".repeat(it); "${indent}try:\n$indent pass\n${indent}finally:\n" } + " ".repeat(256) + "say a")
			kit.run()
			assertEquals(listOf("say a"), kit.commands)
		}
	}

	@Test
	fun `when の入れ子では、case の行も 1 段と数える`() {
		fun statements(depth: Int) = (0..<depth).joinToString("") {
			" ".repeat(it * 2) + "when 1:\n" + " ".repeat(it * 2 + 1) + "case 1:\n"
		} + " ".repeat(depth * 2) + "say a"

		fun values(depth: Int) =
			"val x = when 1:\n" + (1..<depth).joinToString("") { " ".repeat(it) + "else -> when 1:\n" } + " ".repeat(depth) + "else -> 1"

		for (nest in listOf(::statements, ::values)) {
			onSmallStack(nest.name) { ScriptTestKit().load(nest(128)) }
			for (depth in listOf(129, 1000)) {
				onSmallStack(nest.name) {
					val errors = compileErrors("${nest(depth)}\n§ y")
					assertEquals(listOf(ErrorKind.NESTING_TOO_DEEP, ErrorKind.UNKNOWN_VARIABLE), errors.map { it.kind })
				}
			}
		}
	}

	@Test
	fun `VM の上限を超える関数を、その行のエラーにし、何も登録しない`() {
		val bodies = listOf(
			"say a\n".repeat(11_000),
			"var s§ = \"a\"\n".numbered(4_097),
			"var l§ = 1l\n".numbered(8_193),
			"var i§ = 1\n".numbered(32_769),
			"\$ print(1)\n".repeat(32_769),
			"\$ ${List(1_100) { "1" }.joinToString(", ", "many(", ")")}\n",
		)
		val many = List(1_100) { "p$it: int" }.joinToString(", ", "fun many(", "):\n    pass\n")
		for (body in bodies) {
			val topLevel = ScriptTestKit()
			val function = ScriptTestKit()
			assertEquals(listOf(error(1, ErrorKind.TOP_LEVEL_TOO_LARGE)), compileErrors(topLevel, many + body))
			assertEquals(
				listOf(error(4, ErrorKind.FUNCTION_TOO_LARGE, "f")),
				compileErrors(function, "$many\nfun f():\n${body.trimEnd().prependIndent("    ")}"),
			)
			for (kit in listOf(topLevel, function)) assertNull(kit.vm.findClass(ScriptTestKit.CLASS_NAME))
		}
		assertErrors(
			"fun f():\n${bodies.first().prependIndent("    ")}\nfun g():\n    pass\nfun h():\n${bodies.first().prependIndent("    ")}",
			error(1, ErrorKind.FUNCTION_TOO_LARGE, "f"), error(11_005, ErrorKind.FUNCTION_TOO_LARGE, "h"),
		)
		ScriptTestKit().load("say a\n".repeat(10_000))
	}

	@Test
	fun `大きすぎる関数を、fun の行の順に 1 件ずつ報告する`() {
		val parameters = List(1_025) { "p$it: int" }.joinToString(", ")
		val call = List(1_025) { "1" }.joinToString(", ", "m(", ")")
		val many = "fun m($parameters) -> int:\n    return 1\n"
		assertErrors(
			"${many}fun f(\n  a: int = 1,\n  b: int =\n   $call,\n  c: int = $call\n):\n    § $call\nfun g():\n    § $call\n§ f()",
			error(3, ErrorKind.FUNCTION_TOO_LARGE, "f"), error(10, ErrorKind.FUNCTION_TOO_LARGE, "g"),
		)
		assertErrors(
			"${many}fun f(\n  a: int =\n   $call\n):\n    pass\n§ f()",
			error(3, ErrorKind.FUNCTION_TOO_LARGE, "f"),
		)
	}

	@Test
	fun `VM のスタックの上限を、型ごとに調べる`() {
		val types = listOf("int" to "1", "long" to "2l", "string" to "\"a\"")
		fun call(count: Int, values: List<Pair<String, String>>): String {
			val all = List(count) { values }.flatten()
			val parameters = all.withIndex().joinToString(", ") { (index, value) -> "p$index: ${value.first}" }
			return "fun f($parameters):\n    say §p0 §p${all.lastIndex}\n§ f(${all.joinToString(", ") { it.second }})"
		}

		fun result(count: Int, values: List<Pair<String, String>>): String {
			val all = List(count) { values }.flatten()
			val names = List(all.size - 1) { "_" }.joinToString(", ")
			return "fun f() -> ${all.joinToString(", ") { it.first }}:\n    return ${all.joinToString(", ") { it.second }}\n" +
				"val $names, x = f()\nsay §x"
		}

		val sources = mapOf(
			call(342, types) to "say 1 a",
			call(1_023, types.take(2)) to "say 1 2",
			call(1_024, types.take(1)) to "say 1 1",
			result(600, listOf(types.first(), types.last())) to "say a",
			result(1_024, types.take(1)) to "say 1",
		)
		for ((source, command) in sources) {
			val kit = ScriptTestKit()
			kit.load(source.withDollars())
			kit.run()
			assertEquals(listOf(command), kit.commands)
		}
		for (type in types) {
			assertErrors(call(1_025, listOf(type)), error(1, ErrorKind.TOP_LEVEL_TOO_LARGE))
			assertErrors(
				result(1_025, listOf(type)),
				error(1, ErrorKind.TOP_LEVEL_TOO_LARGE), error(1, ErrorKind.FUNCTION_TOO_LARGE, "f"),
			)
		}
	}

	@Test
	fun `スタックが小さい VM でも、足りる大きさなら実行し、足りなければエラーにする`() {
		// ソースと、必要な int、long、string のスタックの大きさ。
		val sources = mapOf(
			"var a = 1\n§ print(a + (a + (a + (a + (a + (a + (a + (a + a))))))))" to listOf(9, 0, 1),
			"var a = 1l\n§ print(a + (a + (a + a)))" to listOf(1, 4, 1),
			"var a = 1\nvar b = 1l\n§ print(a + (a + (b == (b = b + 1l) ? a : 2)))" to listOf(3, 3, 1),
			"var a = \"a\"\n§ print(a + (a + a) + \"§{a}b\")" to listOf(1, 0, 3),
			"var a = 1\nvar b = 1l\n§ print(a + (a = 2) + (int) b++)" to listOf(3, 3, 1),
			"var a = 1l\n§ print(a++ + a++)" to listOf(1, 4, 1),
			"fun f(a: int, b: int, c: long, d: string):\n    pass\n§ f(1, 2, 3l, \"a\")" to listOf(3, 1, 1),
			"fun f() -> int, long:\n    return 1, 2l\nval x, y = f()" to listOf(2, 1, 0),
			"var a = 1l\n§ print(1 + (if (a == 2l) 3 else 4) + (int) max(a, 5l))" to listOf(2, 2, 1),
			"var a = \"a\"\nval x = when a:\n    case \"b\" -> 1\n    else -> 2" to listOf(1, 0, 2),
			"var a = (byte) 1\nvar b = 1.5d\n§ print(a >>> 1)\n§ print(b.format(2))" to listOf(2, 1, 1),
		)
		for ((source, sizes) in sources) {
			for (short in -1..2) {
				val (int, long, string) = sizes.mapIndexed { index, size -> if (short == index) size - 1 else size }
				if (minOf(int, long, string) < 0) continue
				val name = "$int, $long, $string: $source"
				// 標準クラスは、この大きさの VM では使えない。
				val vm = Mcvm.create(intStackSize = int, longStackSize = long, stringStackSize = string)
				val kit = ScriptTestKit(vm = vm, library = StandardLibrary(emptyList(), emptyMap()))
				if (short < 0) {
					kit.load(source.withDollars())
					kit.run()
				} else {
					assertEquals(setOf(true), compileErrors(kit, source).map { it.kind.name.endsWith("_TOO_LARGE") }.toSet(), name)
				}
			}
		}
	}

	/** `§` に 0 からの番号を入れて、[count] 回繰り返す。 */
	private fun String.numbered(count: Int): String = (0..<count).joinToString("") { replace("§", "$it") }

	@Test
	fun `大きなソースと壊れたソースを、短い時間で調べる`() {
		val sources = mapOf(
			"閉じていない括弧" to "§ (\n".repeat(20_000),
			"閉じていない if の括弧" to "if (\n".repeat(20_000),
			"括弧とコメント" to "if (\n/*\n".repeat(10_000),
			"閉じていない埋め込み" to "say §{a\n".repeat(20_000),
			"値の無い変数" to "var x§: int\n".numbered(20_000) + "§ y",
			"変数とブロック" to "var x§ = 1\nif true:\n    pass\n".numbered(5_000) + "§ y",
			"長い行" to "§ \"" + "a".repeat(2_000_000),
			"長くつないだコマンド" to "say " + "§{1 2} \\\n".repeat(20_000) + "a",
			"長い足し算" to "§ 1" + " + 1".repeat(200_000),
		)
		for ((name, source) in sources) {
			assertTimeoutPreemptively(Duration.ofSeconds(10), { assertTrue(compileErrors(source).isNotEmpty()) }, name)
		}
	}

	@Test
	fun `定数から作る文字列の合計が上限を超えると、最初の 1 件だけをエラーにする`() {
		for (value in listOf("\"§A§A\"", "A + A")) {
			val chain = (1..60).joinToString("") { "const C$it = ${value.replace("A", "C${it - 1}")}\n" }
			val errors = compileErrors("const C0 = \"0123456789\"\n$chain§ y")
			assertEquals(listOf(ErrorKind.CONSTANT_TEXT_TOO_LONG, ErrorKind.UNKNOWN_VARIABLE), errors.map { it.kind }, value)
		}
		val uses = "say §{C}§{C}\n".repeat(20_000)
		val errors = compileErrors("const C = \"${"a".repeat(1000)}\"\n$uses")
		assertEquals(listOf(ErrorKind.CONSTANT_TEXT_TOO_LONG), errors.map { it.kind })
	}

	@Test
	fun `空のファイル、コメントだけのファイル、BOM、いろいろな改行を読む`() {
		for (source in listOf("", "\n", "\r", "\r\n\r\n", "# a", "  # a\n\t#", "\uFEFF", "\uFEFF# a\n", " \t \n")) {
			val kit = ScriptTestKit()
			kit.load(source)
			kit.run()
			assertEquals(emptyList(), kit.commands, source)
		}
		val kit = ScriptTestKit()
		kit.load("\uFEFFval x = 1\rsay a\r\nsay b\nsay \$x")
		kit.run()
		assertEquals(listOf("say a", "say b", "say 1"), kit.commands)
	}

	@Test
	fun `どの位置で切れていても、1 文字が変わっていても、例外を外に出さない`() {
		ScriptTestKit().load(EVERY_SYNTAX)
		for (end in 0..EVERY_SYNTAX.length) assertNoException(EVERY_SYNTAX.take(end))
		val characters = "\u0000\u0007\u001B\u0085\u2028\u3000\uD800\uDC00\uFEFF()[]{}\"'\\$:,.#@?=-+*/<> \t\n\r1aif"
		val random = Random(1)
		repeat(5_000) {
			val source = StringBuilder(EVERY_SYNTAX)
			repeat(random.nextInt(1, 4)) {
				val index = random.nextInt(source.length)
				val character = characters[random.nextInt(characters.length)]
				if (random.nextBoolean()) source.setCharAt(index, character) else source.insert(index, character)
			}
			assertNoException("$source")
		}
	}

	/** [source] のコンパイルが例外を投げず、エラーがあれば、行の順に重複なく並ぶことを確かめる。 */
	private fun assertNoException(source: String) {
		val kit = ScriptTestKit()
		val errors = try {
			kit.compile(source)
		} catch (e: Throwable) {
			throw AssertionError("コンパイルが例外を投げた:\n$source", e)
		}
		if (errors.isNotEmpty()) {
			assertEquals(errors.distinct().sortedBy { it.line }, errors, source)
			assertTrue(errors.all { it.line in 1..source.lines().size }, "$errors\n$source")
			assertNull(kit.vm.findClass(ScriptTestKit.CLASS_NAME), source)
		} else {
			kit.vm.confirm()
		}
	}

	/** 1 MB の既定のスタックより小さい、768 KB のスタックで [action] を実行する。 */
	private fun onSmallStack(name: String, action: () -> Unit) {
		var failure: Throwable? = null
		val thread = Thread(null, { failure = runCatching(action).exceptionOrNull() }, name, 768 * 1024)
		thread.start()
		thread.join()
		failure?.let { throw AssertionError(name, it) }
	}

	private fun assertErrors(source: String, vararg expected: CompileError) =
		assertEquals(expected.toList(), compileErrors(source), source.take(1000))

	private fun compileErrors(source: String): List<CompileError> = compileErrors(ScriptTestKit(), source.withDollars())

	private fun compileErrors(kit: ScriptTestKit, source: String): List<CompileError> = kit.compileErrors(source.withDollars())

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())

	private companion object {
		const val QUOTES = "\"\"\""

		val EXPECTED_COMMANDS = listOf("say first", "kill @e[type=zombie]", "say first")

		// 空行と Windows の改行を含む。
		const val THREE_COMMANDS = "say first\r\n\r\nkill @e[type=zombie]\r\nsay first\r\n"

		/** 対応している構文を一通り含み、間違いの無いソース。 */
		val EVERY_SYNTAX = """
			# コメント
			args: (id: string, size: int = 1 + 2) // 引数
			const NAME = "a§{1 + 2}" /* b
			*/ + "\u0041\n"
			val text = ${QUOTES}
			    1 §NAME
			      §{NAME + "§{0x1Fl}"}
			    ${QUOTES}
			var count: int = (
			    1 + 2
			) * -3 ** 2
			var later: double
			fun add(a: int, b: int = 1) -> int:
			    return a + b
			fun pair(c: char = 'x') -> int, string:
			    if c == 'x':
			        return 1, "§c"
			    elif true:
			        pass
			    else:
			        say §c
			    return add(b = 2, a = 1), "b"
			val x, _ = pair()
			while@outer count < 3:
			    § count++
			    when count:
			        case 1, 2:
			            continue@outer
			        else:
			            break
			val chosen = when text:
			    case "a" -> count > 1 ? 1.5 : 2.5e3f
			    else -> if (x == 1) 0.5 else (float) x
			§ later = max(chosen, 1.0d)
			say §{later.format(2)} \
			  §text \§x §{run("say 1")}
			*if a
			§ print(!(true && x != 2) || test("a"))
			as("@a") positioned("~ §x ~"):
			    at("@s"):
			        say a
			try:
			    throw new ArithmeticException("a")
			catch (e: ArithmeticException):
			    say §{e.message}
			catch (e: lmc.lang.Exception):
			    throw e
		""".trimIndent().withDollars()
	}
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import net.waclap.mcvm.interpreter.McvmInstructionLimitException

class ControlFlowTest {
	@Test
	fun `最初に true になった条件のブロックだけを実行する`() {
		fun size(i: Int) = run(
			"""
			val i = $i
			if i > 10:
			    say big
			    say §i
			elif i > 5: // コメント

			# コメント
			    say medium
			elif i > 0 /* : */ :
			    say small

			# コメント
			else:
			    say none
			say end
			""".trimIndent(),
		).commands

		assertEquals(listOf("say big", "say 11", "say end"), size(11))
		assertEquals(listOf("say medium", "say end"), size(6))
		assertEquals(listOf("say small", "say end"), size(5))
		assertEquals(listOf("say none", "say end"), size(0))
	}

	@Test
	fun `else が無く、どの条件も true でなければ、何もせずに次へ進む`() {
		assertEquals(listOf("say b"), run("if false:\n    say a\nelif false:\n    say a\nsay b").commands)
		assertEquals(emptyList(), run("if false:\n    say a").commands)
	}

	@Test
	fun `条件は、true になるまでの分だけを上から順に調べる`() {
		val kit = run(
			"""
			if run("return 0") == 1:
			    say a
			elif run("return 1") == 1:
			    say b
			elif run("return 2") == 2:
			    say c
			else:
			    say d
			""".trimIndent(),
		)

		assertEquals(listOf("return 0", "return 1", "say b"), kit.commands)
	}

	@Test
	fun `ブロックを入れ子にする`() {
		val source = """
			if §a:
			    if §b:
			        say ab
			    else:
			        say a
			    say in
			else:
			    if §b:
			        say b
			say end
		""".trimIndent()
		fun commands(a: Boolean, b: Boolean) = run(source.replace("§a", "$a").replace("§b", "$b")).commands

		assertEquals(listOf("say ab", "say in", "say end"), commands(a = true, b = true))
		assertEquals(listOf("say a", "say in", "say end"), commands(a = true, b = false))
		assertEquals(listOf("say b", "say end"), commands(a = false, b = true))
		assertEquals(listOf("say end"), commands(a = false, b = false))
	}

	@Test
	fun `括弧、三項演算子、複数行の式を、if の条件に書く`() {
		val kit = run(
			"""
			val a = true
			if (a):
			    say 1
			if (a ? false : true):
			    say 2
			if a ? a : false:
			    say 3
			if (a &&
			!a) || (
			a):
			    say 4
			if (if (a) false else true):
			    say 5
			if a:// コメント
			    say 6
			""".trimIndent(),
		)

		assertEquals(listOf("say 1", "say 3", "say 4", "say 6"), kit.commands)
	}

	@Test
	fun `選んだ値だけを計算して返す`() {
		for (n in listOf(3, 7)) {
			val (chosen, other) = if (n > 5) "big" to "small" else "small" to "big"
			val expressions = listOf(
				"if (n > 5) f(\"big\") else f(\"small\")",
				"n > 5 ? f(\"big\") : f(\"small\")",
				"(n <= 5\n? f(\"small\")\n: f(\"big\"))",
				"(if (n > 5) f(\"big\")\nelse f(\"small\"))",
			)
			for (expression in expressions) {
				val source = expression.replace(Regex("""f\("(\w+)"\)""")) { "\"§{run(\"${it.groupValues[1]}\")}${it.groupValues[1]}\"" }
				val kit = run("val n = $n\n§ print($source)")

				assertEquals(listOf("1$chosen"), kit.printed, expression)
				assertEquals(listOf(chosen), kit.commands, "$other を計算しない: $expression")
			}
		}
	}

	@Test
	fun `すべての型の値を選ぶ`() {
		val values = listOf(
			"true" to "false", "'a'" to "'b'", "1b" to "2b", "1s" to "2s", "1" to "2", "1l" to "2l",
			"1.5" to "2.5", "1.5d" to "2.5d", "\"x\"" to "\"y\"",
		)
		for ((left, right) in values) {
			val source = "var a = $left\nvar b = $right\nvar c = true\n" +
				"§ print(c ? a : b)\n§ print(if (!c) a else b)\n§ c ? a : b\n§ print(\"<§{c ? a : b}§{!c ? a : b}>\")"
			val texts = run("§ print($left)\n§ print($right)").printed

			assertEquals(texts + "<${texts.joinToString("")}>", run(source).printed, left)
		}
	}

	@Test
	fun `計算の途中の値を残したまま、値を選ぶ`() {
		assertPrinted(
			"""
			val t = true
			val f = false
			§ print(1 + (t ? 2 : 3) * 10)
			§ print("a" + (f ? "b" : "c") + (t ? "d" : "e"))
			§ print(1l + (f ? 2l : (t ? 3l : 4l)) + (long) 1.5 * 0l)
			§ print(1.5d + (t ? run("return 5") : run("return 6")))
			say §{t ? "x" : "y"} §{f ? 1 : 2}
			§ print((t ? 1 : 2) < (f ? 1 : 2))
			""".trimIndent(),
			"21", "acd", "4", "6.5", "true",
		)
	}

	@Test
	fun `三項演算子と値の if を、代入より強く、論理演算より弱い右結合で読む`() {
		assertPrinted(
			"""
			var x = 0
			var y = 0
			val t = true
			val f = false
			§ x = f ? 1 : 2
			§ print(x)
			§ print(f ? 1 : f ? 2 : 3)
			§ print(t ? f ? 1 : 2 : 3)
			§ print((f ? t : t) ? 1 : 2)
			§ print(t || t ? 1 : 2)
			§ print(t ? 1 : 2 + 10)
			§ print(if (t) 1 else 2 + 10)
			§ print(if (f) 1 else if (f) 2 else 3)
			§ print(if (t) if (f) 1 else 2 else 3)
			§ print(if (f) 1 else f ? 2 : 3)
			§ print(10 + if (f) 1 else 2 + 3)
			§ print(-if (t) 1 else 2)
			§ t ? x = 5 : 6
			§ f ? x = 7 : (y = 8)
			§ print("§x §y")
			§ x += t ? 1 : 2
			§ print(x)
			""".trimIndent(),
			"2", "3", "2", "1", "1", "1", "1", "3", "2", "3", "15", "-1", "5 8", "6",
		)
		assertErrors(
			"var x = 1\n§ true ? 1 : x = 2\n§ if (true) 1 else x = 2",
			error(2, ErrorKind.INVALID_ASSIGNMENT_TARGET, "="),
			error(3, ErrorKind.INVALID_ASSIGNMENT_TARGET, "="),
		)
	}

	@Test
	fun `値を返さない関数の呼び出しを、行の式としてだけ選ぶ`() {
		assertPrinted("§ true ? print(1) : print(2)\n§ if (false) print(3) else print(4)", "1", "4")
		assertErrors(
			"val x = true ? print(1) : print(2)\n§ true ? 1 : print(2)\n§ true ? print(2) : \"a\"\n§ print(true ? print(1) : print(2))",
			error(1, ErrorKind.NO_RETURN_VALUE),
			error(2, ErrorKind.NO_RETURN_VALUE),
			error(3, ErrorKind.NO_RETURN_VALUE),
			error(4, ErrorKind.NO_RETURN_VALUE),
		)
	}

	@Test
	fun `bool ではない条件をエラーにする`() {
		assertErrors(
			"if 1:\n    say a\nelif \"a\":\n    say b\n§ 1l ? 1 : 2\n§ if ('a') 1 else 2\nif print(1):\n    say c",
			error(1, ErrorKind.TYPE_MISMATCH, "bool", "int"),
			error(3, ErrorKind.TYPE_MISMATCH, "bool", "string"),
			error(5, ErrorKind.TYPE_MISMATCH, "bool", "long"),
			error(6, ErrorKind.TYPE_MISMATCH, "bool", "char"),
			error(7, ErrorKind.NO_RETURN_VALUE),
		)
	}

	@Test
	fun `選ばれる値の型が違うときは、自動で変換できる型でもエラーにする`() {
		assertErrors(
			"""
			val i = 1
			val f = 1.5
			§ true ? 1 : "a"
			§ if (true) 1b else 1
			§ true ? i : f
			val d: double = true ? i : f
			§ true ? 1 : 2.5
			§ (true
			? 1l
			: 'a')
			""".trimIndent(),
			error(3, ErrorKind.BRANCH_TYPE_MISMATCH, "int", "string"),
			error(4, ErrorKind.BRANCH_TYPE_MISMATCH, "byte", "int"),
			error(5, ErrorKind.BRANCH_TYPE_MISMATCH, "int", "float"),
			error(6, ErrorKind.BRANCH_TYPE_MISMATCH, "int", "float"),
			error(7, ErrorKind.BRANCH_TYPE_MISMATCH, "int", "float"),
			error(9, ErrorKind.BRANCH_TYPE_MISMATCH, "long", "char"),
		)
	}

	@Test
	fun `選ばれるリテラルを、最初から必要な型の値として読む`() {
		assertPrinted(
			"""
			val t = true
			val a: double = t ? 0.1 : 1
			val b: float = if (!t) 1 else (t ? 2 : -3)
			val d = 0.0d
			val i = 5
			§ print("§a §b")
			§ print(d + (t ? 0.1 : 2))
			§ print((t ? 0.1 : 2) + d)
			§ print((t ? 0.1 : d) + d)
			§ print((t ? 0.1 : 2) == 0.1d)
			val e: double = t ? i : i
			§ print(e)
			val g: double = t ? (t ? 0.1 : d) : 2
			const D = 0.0d
			const H: double = false ? D : 0.1
			§ print("§g §H")
			""".trimIndent(),
			"0.1 2.0", "0.1", "0.1", "0.1", "true", "5.0", "0.1 0.1",
		)
		assertErrors(
			"val a: byte = true ? 1 : 2\nval b: float = true ? 1d : 2d",
			error(1, ErrorKind.TYPE_MISMATCH, "byte", "int"),
			error(2, ErrorKind.TYPE_MISMATCH, "float", "double"),
		)
	}

	@Test
	fun `必要な型として読んだリテラルと、ほかの型の値からは選べない`() {
		val header = "val t = true\nconst F = 0.1\nconst I = 1\nval f = 0.1\nval i = 1\nval d = 0.0d\nvar x = 0.0d\n"
		val sources = listOf(
			"val y: double = %s", "§ x = %s", "§ x += %s", "§ print(d + (%s))", "§ print((%s) + d)", "§ print((%s) < d)",
			"val y: double = t ? (%s) : d", "val y: double = t ? 0.5 : (%s)",
		)
		for (source in sources) {
			for ((values, left, right) in listOf(
				Triple("t ? 0.1 : f", "double", "float"),
				Triple("t ? f : 0.1", "float", "double"),
				Triple("if (t) i else 0", "int", "double"),
				Triple("if (t) 0 else i", "double", "int"),
			)) {
				assertErrors(header + source.format(values), error(8, ErrorKind.BRANCH_TYPE_MISMATCH, left, right))
			}
		}
		assertErrors(
			"${header}const A: double = true ? 0.1 : F\nconst B: double = true ? I : 0",
			error(8, ErrorKind.BRANCH_TYPE_MISMATCH, "double", "float"),
			error(9, ErrorKind.BRANCH_TYPE_MISMATCH, "int", "double"),
		)
	}

	@Test
	fun `else の値が無い、値を選ぶ式をエラーにする`() {
		val sources = mapOf(
			"§ if (true) 1" to "if",
			"§ if (true) 1 else" to "if",
			"§ print(if (true) 1)" to "if",
			"§ if (true) if (true) 1 else 2" to "if",
			"val x = if (true) 1" to "if",
			"§ true ? 1" to "?",
			"§ true ? 1 :" to "?",
			"§ print(true ? 1)" to "?",
			"§ print(true ? 1 :)" to "?",
			"§ true ? true ? 1 : 2" to "?",
			"say §{true ? 1 : }" to "?",
			"if true ? true:\n    say a" to "?",
			"if true ? true :\n    say a" to "?",
		)
		for ((source, opener) in sources) {
			assertErrors(source, error(1, ErrorKind.MISSING_ELSE_VALUE, opener, if (opener == "if") "else" else ":"))
		}
		assertErrors("§ print(1 + (true\n? 2\n))", error(2, ErrorKind.MISSING_ELSE_VALUE, "?", ":"))
	}

	@Test
	fun `三項演算子の記号の前後に空白が無ければ、エラーにする`() {
		for (source in listOf("t? 1 : 2", "t ?1 : 2", "t?1 : 2", "(t)?-1 : 2")) {
			assertErrors("val t = true\n§ $source", error(2, ErrorKind.MISSING_TERNARY_SPACE, "?"))
		}
		for (source in listOf("t ? 1: 2", "t ? 1 :2", "t ? 1:2", "print(t ? 1\n:2)")) {
			val line = if ("\n" in source) 3 else 2
			assertErrors("val t = true\n§ $source", error(line, ErrorKind.MISSING_TERNARY_SPACE, ":"))
		}
		assertPrinted("§ print(true\t?\t1\t:\t2)\n§ print(true ?\n1 :\n2)\n§ print(false\n? 1\n: 2)", "1", "1", "2")
	}

	@Test
	fun `値を選ぶ式として読めない行をエラーにする`() {
		val errors = mapOf(
			"§ if" to (ErrorKind.UNEXPECTED_END to null),
			"§ if true 1 else 2" to (ErrorKind.UNEXPECTED_TOKEN to "true"),
			"§ if () 1 else 2" to (ErrorKind.UNEXPECTED_TOKEN to ")"),
			"§ if (true) else 2" to (ErrorKind.INVALID_NAME to "else"),
			"§ if (true) 1 2 else 3" to (ErrorKind.UNEXPECTED_TOKEN to "2"),
			"§ if (true) 1 elif (false) 2 else 3" to (ErrorKind.UNEXPECTED_TOKEN to "elif"),
			"§ if (true) 1 : 2" to (ErrorKind.UNEXPECTED_TOKEN to ":"),
			"§ if (true): 1" to (ErrorKind.UNEXPECTED_TOKEN to ":"),
			"§ true ? 1 else 2" to (ErrorKind.UNEXPECTED_TOKEN to "else"),
			"§ true ?" to (ErrorKind.UNEXPECTED_END to null),
			"§ true ? : 2" to (ErrorKind.UNEXPECTED_TOKEN to ":"),
			"§ true ? 1 : 2 : 3" to (ErrorKind.UNEXPECTED_TOKEN to ":"),
			"§ ? 1 : 2" to (ErrorKind.UNEXPECTED_TOKEN to "?"),
			"§ true ? 1 : if" to (ErrorKind.UNEXPECTED_END to null),
			"§ if (true) 1 else 2 3" to (ErrorKind.UNEXPECTED_TOKEN to "3"),
			// 値を選ぶ式だけの行は、`$` で始める。
			"if (true) 1 else 2" to (ErrorKind.MISSING_BLOCK_COLON to null),
		)
		assertErrors(
			errors.keys.joinToString("\n"),
			*errors.values.mapIndexed { index, (kind, text) -> error(index + 1, kind, *listOfNotNull(text).toTypedArray()) }
				.toTypedArray(),
		)
	}

	@Test
	fun `定数でも値を選び、選ばれなかった側を計算しない`() {
		assertPrinted(
			"""
			const T = true
			const A = T ? 1 : 1 / 0
			const B = if (!T) 2 ** -1 else A + 1
			const C: double = T ? 0.1 : 1
			const D = "§{T ? "x" : "y"}§B"
			§ print("§A §B §C §D")
			if T:
			    const E = 5
			    § print(E)
			""".trimIndent(),
			"1 2 0.1 x2", "5",
		)
		assertErrors(
			"""
			var x = 1
			const A = true ? 1 : x
			const B = if (false) x else 1
			const C = x == 1 ? 1 : 2
			const D = false ? 1 : 1 / 0
			const E = true ? 1 : y
			const F = true ? 1 : "a"
			§ print(E + F)
			""".trimIndent(),
			error(2, ErrorKind.NOT_CONSTANT),
			error(3, ErrorKind.NOT_CONSTANT),
			error(4, ErrorKind.NOT_CONSTANT),
			error(5, ErrorKind.DIVISION_BY_ZERO),
			error(6, ErrorKind.UNKNOWN_VARIABLE, "y"),
			error(7, ErrorKind.BRANCH_TYPE_MISMATCH, "int", "string"),
		)
	}

	@Test
	fun `選んだ値の間違いを、それぞれの行で報告し、関係のないエラーを追加しない`() = assertErrors(
		"val a = (x\n? y\n: z)\nval b: string = a\nif x:\n    § 1 2\nelse:\n    § y",
		error(1, ErrorKind.UNKNOWN_VARIABLE, "x"),
		error(2, ErrorKind.UNKNOWN_VARIABLE, "y"),
		error(3, ErrorKind.UNKNOWN_VARIABLE, "z"),
		error(5, ErrorKind.UNKNOWN_VARIABLE, "x"),
		error(6, ErrorKind.UNEXPECTED_TOKEN, "2"),
		error(8, ErrorKind.UNKNOWN_VARIABLE, "y"),
	)

	@Test
	fun `対応する if の無い elif と else を、エラーにする`() {
		fun orphan(line: Int, head: String) = error(line, ErrorKind.ELSE_WITHOUT_IF, head)

		assertErrors("else:\n    say a", orphan(1, "else"))
		assertErrors("elif true:\n    § x\nelse:\n    say a", orphan(1, "elif"), error(2, ErrorKind.UNKNOWN_VARIABLE, "x"))
		assertErrors("if true:\n    say a\nsay b\nelse:\n    say c", orphan(4, "else"))
		assertErrors("if true:\n    say a\nelse:\n    say b\nelse:\n    say c", orphan(5, "else"))
		assertErrors("if true:\n    say a\nelse:\n    say b\nelif x:\n    say c", orphan(5, "elif"), error(5, ErrorKind.UNKNOWN_VARIABLE, "x"))
		assertErrors("if true:\n    say a\n    else:\n        say b", orphan(3, "else"))
		assertErrors("if true:\n    say a\nelse if true:\n    say b", error(3, ErrorKind.UNEXPECTED_TOKEN, "if"))
	}

	@Test
	fun `ブロックの中と後で起きた例外の行を返す`() {
		val sources = mapOf(
			"if true:\n    say a\n    § 1 / 0\nsay b" to 3,
			"if false:\n    say a\nelif 1 / 0 == 0:\n    say b" to 3,
			"if false:\n    say a\nelse:\n    say b\n    § 1 / 0" to 5,
			"if true:\n    say a\nelse:\n    say b\n§ 1 / 0" to 5,
			"if false:\n    say a\n§ 1 / 0" to 3,
			"§ print(1 + (false\n? 2 / 0\n: 3\n/ 0))" to 4,
			"§ print(1 / (true\n? 0\n: 1))" to 1,
			"val x = 1 + (if (false) 1\nelse 2) / (\n0)" to 2,
		)
		for ((source, line) in sources) {
			val kit = ScriptTestKit()
			kit.load(source.withDollars())
			assertEquals(line, kit.runError().line, source)
		}
	}

	@Test
	fun `ブロックの中で失敗したコマンドの後も続け、値を残さない`() {
		val kit = run("if true:\n    invalid\n    say a\n§ print(1 + (run(\"invalid\") == 0 ? run(\"fail\") : 5))")

		assertEquals(listOf("invalid", "say a", "invalid", "fail"), kit.commands)
		assertEquals(listOf(2, 4), kit.warnings.map { it.line })
		assertEquals(listOf("1"), kit.printed)

		// 値がスタックに残っていれば、1,024 個の上限を超えて例外になる。
		run("var x = 1\n" + "§ x > 0 ? 1 : 2\nif x > 0:\n    § x = 1\n§ false ? 1l : 2l\n".repeat(1100))
	}

	@Test
	fun `長く続く elif を読む`() {
		val branches = (1..3000).joinToString("") { "elif x == $it:\n    say $it\n" }

		assertEquals(listOf("say 3000"), run("val x = 3000\nif x == 0:\n    say 0\n$branches").commands)
	}

	@Test
	fun `when で、最初に合った case のブロックだけを実行する`() {
		fun commands(type: Int) = run(
			"""
			val type = $type
			when type: // コメント

			# コメント
			    case 0:
			        say error
			        val a = "a"
			        say §a

			# コメント
			    case 1, 2, 1 + 2:
			        val a = 5
			        say ok §a
			    case 2:
			        say never
			    else:
			        say unknown
			say end
			""".trimIndent(),
		).commands

		assertEquals(listOf("say error", "say a", "say end"), commands(0))
		for (type in 1..3) assertEquals(listOf("say ok 5", "say end"), commands(type))
		assertEquals(listOf("say unknown", "say end"), commands(4))
	}

	@Test
	fun `when のどの case にも合わず、else も無ければ、何もせずに次へ進む`() {
		assertEquals(listOf("say b"), run("when 1:\n    case 2, 3:\n        say a\n    case 4:\n        pass\nsay b").commands)
		assertEquals(emptyList(), run("when 1:\n    case 2:\n        say a").commands)
		assertEquals(listOf("say a"), run("when 1:\n    else:\n        say a").commands)
	}

	@Test
	fun `when の値を 1 回だけ計算し、case の値を、合うまでの分だけ上から順に計算する`() {
		val statement = "when run(\"return 3\"):\n" +
			"    case run(\"return 1\"), run(\"return 2\"):\n        say a\n" +
			"    case run(\"return 3\"), run(\"return 4\"):\n        say b\n" +
			"    case run(\"return 5\"):\n        say c"
		assertEquals(listOf("return 3", "return 1", "return 2", "return 3", "say b"), run(statement).commands)

		val value = "val x = 10 + when run(\"return 3\"):\n" +
			"    case run(\"return 1\"), run(\"return 2\") -> run(\"return 7\")\n" +
			"    case run(\"return 3\"), run(\"return 4\") -> run(\"return 8\")\n" +
			"    else -> run(\"return 9\")\nsay §x"
		assertEquals(listOf("return 3", "return 1", "return 2", "return 3", "return 8", "say 18"), run(value).commands)

		// 調べる変数を case の途中で変えても、最初の値と比べる。
		assertPrinted("var x = 1\nwhen x:\n    case x += 1:\n        § print(\"a\")\n    case 1:\n        § print(x)", "2")
	}

	@Test
	fun `when を値として使う`() {
		for ((type, color) in listOf(0 to "red", 1 to "yellow", 2 to "yellow", 3 to "gray")) {
			assertPrinted(
				"""
				val type = $type
				val color = when type:
				    case 0 -> "red" // コメント

				# コメント
				    case 1, 2 -> "yellow"
				    else -> "gray"
				§ print(color)
				""".trimIndent(),
				color,
			)
		}
	}

	@Test
	fun `すべての型の値を、when で調べて選ぶ`() {
		val values = listOf(
			"true" to "false", "'a'" to "'b'", "1b" to "2b", "1s" to "2s", "1" to "2", "1l" to "4294967297l",
			"1.5" to "2.5", "1.5d" to "2.5d", "\"x\" + \"y\"" to "\"xz\"",
		)
		for ((left, right) in values) {
			val source = "val a = $left\nval b = $right\nwhen b:\n    case a:\n        § print(1)\n    case b:\n        § print(2)\n" +
				"val c = when a:\n    case $right -> b\n    case $left -> a\n    else -> b\n§ print(c)\n" +
				"§ when a:\n    case a -> b\n    else -> a"

			assertEquals(listOf("2") + run("§ print($left)").printed, run(source).printed, left)
		}
	}

	@Test
	fun `when の比較を、== と同じ規則で行う`() {
		fun matches(subject: String, value: String): Boolean {
			val header = "val i = 1\nval f = 0.1\nval d = 0.1d\nval e = 1.0d\nval t = true\nval nan = 0.0 / 0\nval s = \"a\"\n"
			val kit = run(
				"${header}when $subject:\n    case $value:\n        § print(true)\n    else:\n        § print(false)\n" +
					"§ print(($subject) == ($value))",
			)
			assertEquals(kit.printed[1], kit.printed[0], "$subject, $value")
			return kit.printed[0].toBoolean()
		}

		val equal = listOf(
			"i" to "1.0", "1.0" to "i", "i" to "e", "e" to "i", "e" to "1", "1" to "e", "d" to "0.1", "0.1" to "d",
			"-0.1" to "-d", "-d" to "-0.1", "0.0" to "-0.0", "(t ? 0.1 : 2)" to "d", "d" to "t ? 0.1 : 2",
			"f" to "0.1", "0.1" to "f", "s + s" to "\"aa\"", "99999999999" to "99999999999.0d", "1" to "1.0",
		)
		for ((subject, value) in equal) assertEquals(true, matches(subject, value), "$subject, $value")
		for ((subject, value) in listOf("nan" to "nan", "f" to "d", "s" to "\"b\"", "1" to "2.5", "0.1" to "0")) {
			assertEquals(false, matches(subject, value), "$subject, $value")
		}
		// 型の違う case があっても、それぞれと比べられる。
		assertPrinted(
			"val i = 16777216\nval d = 0.1d\nval f = 1.0\nwhen 16777217:\n    case i, f:\n        § print(1)\n    case d, 16777217:\n        § print(2)",
			"2",
		)
	}

	@Test
	fun `型の違う case があっても、それぞれの値を単独の == と同じ規則で比べる`() {
		val header = "val i = 16777217\nval f = 0.1\nval g = 16777216.0\nval d = 0.1d\nval e = 16777217.0d\nval t = true\n"
		val subjects = listOf("0.1", "-0.1", "16777217", "16777217.0", "(t ? 0.1 : 1.0)", "(t ? 16777217 : 1)")
		val values = listOf("i", "f", "-f", "g", "d", "-d", "e", "0.1", "0.1d", "16777217", "16777216.0", "1")
		for (subject in subjects) {
			// どの順に並べても、最初に単独で合う値が選ばれる。
			for (order in listOf(values, values.reversed(), values.sorted())) {
				val equal = run(header + order.joinToString("\n") { "§ print($subject == $it)" }).printed
				val expected = order.indices.filter { equal[it] == "true" }
				for (start in order.indices) {
					val cases = order.drop(start).mapIndexed { index, value -> "    case $value -> ${start + index}\n" }
					val source = "${header}val r = when $subject:\n${cases.joinToString("")}    else -> -1\n§ print(r)"
					assertEquals(listOf("${expected.find { it >= start } ?: -1}"), run(source).printed, source)
				}
			}
		}
		assertPrinted(
			"""
			const F = 0.1
			const A = when 0.1:
			    case F -> "float"
			    case 0.1d -> "double"
			    else -> "else"
			val f = 0.1
			§ print(A)
			when 0.1:
			    case f:
			        § print("float")
			    case 0.1d:
			        § print("double")
			""".trimIndent(),
			"float", "float",
		)
	}

	@Test
	fun `when の比較できない値を、それぞれの行でエラーにする`() {
		assertErrors(
			"""
			val b = 1b
			when b:
			    case 1b, 1:
			        § x
			    case "a":
			        pass
			    case print(1):
			        pass
			    else:
			        § y
			§ when print(1):
			    case 1 -> 2
			    case z -> 3
			    else -> 4
			when u:
			    case 99999999999, 1:
			        pass
			when 99999999999:
			    case v:
			        pass
			when 99999999999:
			    case 1:
			        pass
			""".trimIndent(),
			error(3, ErrorKind.INVALID_OPERANDS, "==", "byte", "int"),
			error(4, ErrorKind.UNKNOWN_VARIABLE, "x"),
			error(5, ErrorKind.INVALID_OPERANDS, "==", "byte", "string"),
			error(7, ErrorKind.NO_RETURN_VALUE),
			error(10, ErrorKind.UNKNOWN_VARIABLE, "y"),
			error(11, ErrorKind.NO_RETURN_VALUE),
			error(13, ErrorKind.UNKNOWN_VARIABLE, "z"),
			error(15, ErrorKind.UNKNOWN_VARIABLE, "u"),
			error(19, ErrorKind.UNKNOWN_VARIABLE, "v"),
			error(21, ErrorKind.NUMBER_OUT_OF_RANGE, "99999999999", "int"),
		)
	}

	@Test
	fun `case のブロックで宣言した変数を、外では使えない`() = assertErrors(
		"val x = 1\nwhen x:\n    case 1:\n        val a = 1\n    case a:\n        val x = 2\n    else:\n        § a\n§ a",
		error(5, ErrorKind.UNKNOWN_VARIABLE, "a"),
		error(6, ErrorKind.DUPLICATE_VARIABLE, "x"),
		error(8, ErrorKind.UNKNOWN_VARIABLE, "a"),
		error(9, ErrorKind.UNKNOWN_VARIABLE, "a"),
	)

	@Test
	fun `when を、ほかのブロックや when の中に書く`() {
		val source = """
			val a = §a
			if true:
			    when a:
			        case 1:
			            when a + 1:
			                case 2:
			                    say inner
			                else:
			                    say never
			            if a == 2:
			                say never
			            else:
			                say if
			        case 2:
			            val b = when a:
			                case 1 -> "x"
			                case 2 -> when a * 2:
			                    case 4 -> "y"
			                    else -> "z"
			                else -> "w"
			            say §b
			    say out
		""".trimIndent()

		assertEquals(listOf("say inner", "say if", "say out"), run(source.replace("§a\n", "1\n")).commands)
		assertEquals(listOf("say y", "say out"), run(source.replace("§a\n", "2\n")).commands)
	}

	@Test
	fun `値の when を、行の最後の式として、計算の途中の値を残したまま使う`() {
		val cases = ":\n    case 1 -> 10\n    case 2, 3 -> 20\n    else -> 30\n"
		assertPrinted(
			"var x = 0\nval n = 2\nval t = true\n§ x = when n$cases§ print(x)\n§ x += 1 + 2 * when n + 5$cases§ print(x)\n" +
				"val y: double = -when (n)$cases§ print(y)\nval z = t ? 1 : when n$cases§ print(z)\n" +
				"val a = if (!t) 1 else (int) when (\nn\n)$cases§ print(a)\n" +
				"val b = \"<\" + when t ? n : 1:\n    case 2 -> \"b\"\n    else -> \"c\"\n§ print(b)\n" +
				"val c = 1l + when n:\n    case 2 -> (long) run(\"return 4\")\n    else -> 0l\n§ print(c)\n" +
				"const N = 3\nconst C = N * when N + 0$cases§ print(C)",
			"20", "81", "-20.0", "1", "20", "<b", "5", "60",
		)
	}

	@Test
	fun `値の when のリテラルを、最初から必要な型の値として読む`() {
		val cases = "\n    case 1 -> 0.1\n    case 2 -> 2\n    else -> -3\n"
		assertPrinted(
			"val d = 0.0d\nval a: double = when 1:$cases§ print(a)\nval b = d + when 1:$cases§ print(b)\nval c: float = when 3:$cases§ print(c)",
			"0.1", "0.1", "-3.0",
		)
		assertErrors(
			"val a: byte = when 1:\n    case 1 -> 1\n    else -> 2",
			error(1, ErrorKind.TYPE_MISMATCH, "byte", "int"),
		)
	}

	@Test
	fun `値の when で選ばれる値の型の違いを、それぞれの行でエラーにする`() {
		assertErrors(
			"""
			val i = 1
			val x = when i:
			    case 1 -> 1
			    case 2 -> "a"
			    case 3 -> y
			    case 4 -> 2
			    else -> 1.5
			val z: string = x
			val d: double = when i:
			    case 1 -> i
			    else -> 1
			""".trimIndent(),
			error(4, ErrorKind.BRANCH_TYPE_MISMATCH, "int", "string"),
			error(5, ErrorKind.UNKNOWN_VARIABLE, "y"),
			error(7, ErrorKind.BRANCH_TYPE_MISMATCH, "int", "float"),
			error(11, ErrorKind.BRANCH_TYPE_MISMATCH, "int", "double"),
		)
	}

	@Test
	fun `値を返さない関数の呼び出しを、値を使わない when でだけ選ぶ`() {
		assertPrinted("§ when 2:\n    case 1 -> print(1)\n    case 2 -> print(2)\n    else -> print(3)", "2")
		assertErrors(
			"val x = when 1:\n    case 1 -> print(1)\n    else -> print(2)\n§ when 1:\n    case 1 -> print(1)\n    case 2 -> 2\n    else -> print(2)",
			error(1, ErrorKind.NO_RETURN_VALUE),
			error(5, ErrorKind.NO_RETURN_VALUE),
			error(7, ErrorKind.NO_RETURN_VALUE),
		)
	}

	@Test
	fun `else の無い、値の when をエラーにする`() {
		assertErrors(
			"val x = when 1:\n    case 1 -> 2\nval y: string = x\n§ 1 + when 1:\n    case 1 -> when 2:\n        case 1 -> 1\n    else -> 1",
			error(1, ErrorKind.MISSING_ELSE_VALUE, "when", "else"),
			error(3, ErrorKind.TYPE_MISMATCH, "string", "int"),
			error(5, ErrorKind.MISSING_ELSE_VALUE, "when", "else"),
		)
	}

	@Test
	fun `ブロックの形と矢印の形が混ざった when をエラーにする`() {
		assertErrors(
			"when 1:\n    case 1 -> 2\n    case 2:\n        § 1 2\n    else -> say it's",
			error(2, ErrorKind.WRONG_CASE_SEPARATOR, "->", ":"),
			error(4, ErrorKind.UNEXPECTED_TOKEN, "2"),
			error(5, ErrorKind.WRONG_CASE_SEPARATOR, "->", ":"),
		)
		assertErrors(
			"val x = when 1:\n    case 1:\n        say a\n    case 2: \"a\n    case 3 -> 1 2\n    else:\n        say b\n§ x",
			error(2, ErrorKind.WRONG_CASE_SEPARATOR, ":", "->"),
			error(4, ErrorKind.WRONG_CASE_SEPARATOR, ":", "->"),
			error(5, ErrorKind.UNEXPECTED_TOKEN, "2"),
			error(6, ErrorKind.WRONG_CASE_SEPARATOR, ":", "->"),
		)
	}

	@Test
	fun `case と else の並びの間違いをエラーにする`() {
		val invalidLine = ErrorKind.INVALID_WHEN_LINE
		assertErrors("when 1:\nsay a", error(1, ErrorKind.MISSING_CASE))
		assertErrors("val x = when 1:", error(1, ErrorKind.MISSING_CASE))
		assertErrors(
			"when 1:\n    else:\n        § x\n    case 1:\n        § y\n    else:\n        say a",
			error(3, ErrorKind.UNKNOWN_VARIABLE, "x"),
			error(4, ErrorKind.CASE_AFTER_ELSE, "case"),
			error(5, ErrorKind.UNKNOWN_VARIABLE, "y"),
			error(6, ErrorKind.CASE_AFTER_ELSE, "else"),
		)
		assertErrors(
			"val x = when 1:\n    else -> 1\n    case 1 -> 2\n    else -> 3",
			error(3, ErrorKind.CASE_AFTER_ELSE, "case"),
			error(4, ErrorKind.CASE_AFTER_ELSE, "else"),
		)
		assertErrors(
			"when 1:\n    say a \\\n  b\n    case 1:\n        § x\n    § (\n1\n)\n    pass\n    if true:\n        say b\n    else:\n        say c\n" +
				"    elif true:\n        say d\n    else:\n        § y",
			error(2, invalidLine),
			error(5, ErrorKind.UNKNOWN_VARIABLE, "x"),
			error(6, invalidLine),
			error(9, invalidLine),
			error(10, invalidLine),
			error(14, invalidLine),
			error(17, ErrorKind.UNKNOWN_VARIABLE, "y"),
		)
		assertErrors("val x = when 1:\n    case 1 -> 1\n    esle -> 2", error(3, invalidLine))
	}

	@Test
	fun `case in と case !is を、対応していないエラーだけにする`() {
		assertErrors(
			"""
			val x = 1
			when x:
			    case in 0..10:
			        § 1 2
			        when y:
			            case 1:
			                say a
			    case !is Player:
			        x.kill()
			    case 1, in 0..<3:
			        § 3 4
			    case 2:
			        § 5 6
			val a = when x:
			    case in 0..10 -> 1
			    case !is Player -> x.name
			    case 1 -> 1 2
			    case !in y -> 3
			    case !is Player -> 4
			    else -> "a"
			val b: bool = a
			""".trimIndent(),
			error(3, ErrorKind.UNSUPPORTED_SYNTAX, "case in"),
			error(8, ErrorKind.UNSUPPORTED_SYNTAX, "case !is"),
			error(10, ErrorKind.UNSUPPORTED_SYNTAX, "case in"),
			error(13, ErrorKind.UNEXPECTED_TOKEN, "6"),
			error(15, ErrorKind.UNSUPPORTED_SYNTAX, "case in"),
			error(16, ErrorKind.UNSUPPORTED_SYNTAX, "case !is"),
			error(17, ErrorKind.UNEXPECTED_TOKEN, "2"),
			error(18, ErrorKind.UNSUPPORTED_SYNTAX, "case !in"),
			error(19, ErrorKind.UNSUPPORTED_SYNTAX, "case !is"),
		)
	}

	@Test
	fun `値の when を、行の最後の式のほかに書けない`() {
		val sources = listOf(
			"§ print(when 1:\n    case 1 -> 1\n    else -> 2)", "val x = (when 1:\n    case 1 -> 1)", "say §{when 1:}",
			"§ print(\"§{when 1:}\")", "if when 1:\n    say a", "when when 1:\n    case 1:\n        say a",
			"val x = when 1 + when 2:\n    case 1 -> 1\n    else -> 2", "§ when when 1:\n    case 1 -> 1\n    else -> 2",
		)
		for (source in sources) assertErrors(source, error(1, ErrorKind.WHEN_NOT_AT_LINE_END))
		assertErrors(
			"when 1:\n    case when 2:\n        say a\n    case 1:\n        § x",
			error(2, ErrorKind.WHEN_NOT_AT_LINE_END),
			error(5, ErrorKind.UNKNOWN_VARIABLE, "x"),
		)
	}

	@Test
	fun `when の始まりの行に間違いがあっても、case を続けて調べる`() {
		val errors = mapOf(
			"" to error(1, ErrorKind.UNEXPECTED_END),
			" :" to error(1, ErrorKind.UNEXPECTED_TOKEN, ":"),
			" 1" to error(1, ErrorKind.MISSING_BLOCK_COLON),
			" (x)" to error(1, ErrorKind.MISSING_BLOCK_COLON),
			" 1 2:" to error(1, ErrorKind.UNEXPECTED_TOKEN, "2"),
			" 1: say a" to error(1, ErrorKind.BLOCK_ON_SAME_LINE),
		)
		for ((header, expected) in errors) {
			val statementError = if (header.isEmpty()) error(1, ErrorKind.MISSING_BLOCK_COLON) else expected
			assertErrors(
				"when$header\n    case 1:\n        § 3 4\n    case y:\n        say a",
				statementError, error(3, ErrorKind.UNEXPECTED_TOKEN, "4"), error(4, ErrorKind.UNKNOWN_VARIABLE, "y"),
			)
			assertErrors("when$header", statementError)
			assertErrors(
				"val a = when$header\n    case 1 -> 3 4\n    case y -> 5\n    else -> 6\n§ a",
				expected, error(2, ErrorKind.UNEXPECTED_TOKEN, "4"), error(3, ErrorKind.UNKNOWN_VARIABLE, "y"),
			)
			assertErrors("val a = when$header\n§ a", expected)
		}
	}

	@Test
	fun `case として読めない行をエラーにし、ほかの case を続けて調べる`() {
		val headers = mapOf(
			"case:" to error(2, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"case" to error(2, ErrorKind.UNEXPECTED_END),
			"case 1" to error(2, ErrorKind.MISSING_BLOCK_COLON),
			"case 1,:" to error(2, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"case 1 2:" to error(2, ErrorKind.UNEXPECTED_TOKEN, "2"),
			"case 1: say it's" to error(2, ErrorKind.BLOCK_ON_SAME_LINE),
			"case \"a:" to error(2, ErrorKind.UNCLOSED_QUOTE, "\""),
			"case true ? 1:" to error(2, ErrorKind.MISSING_ELSE_VALUE, "?", ":"),
		)
		for ((header, expected) in headers) {
			assertErrors("when 1:\n    $header\n    else:\n        § x", expected, error(4, ErrorKind.UNKNOWN_VARIABLE, "x"))
		}
		assertErrors(
			"when 1:\n    case 1.a:\n        § y\n    else:\n        § x",
			error(2, ErrorKind.UNSUPPORTED_SYNTAX, "."), error(3, ErrorKind.UNKNOWN_VARIABLE, "y"), error(5, ErrorKind.UNKNOWN_VARIABLE, "x"),
		)
		assertErrors("when 1:\n    case 1:\n    else:\nsay a", error(2, ErrorKind.EMPTY_BLOCK), error(3, ErrorKind.EMPTY_BLOCK))
		assertErrors("when 1:\n    else if 1:\n        § x", error(2, ErrorKind.UNEXPECTED_TOKEN, "if"), error(3, ErrorKind.UNKNOWN_VARIABLE, "x"))

		val values = mapOf(
			"case -> 1" to error(2, ErrorKind.UNEXPECTED_TOKEN, "->"),
			"case 1 ->" to error(2, ErrorKind.UNEXPECTED_END),
			"case 1" to error(2, ErrorKind.UNEXPECTED_END),
			"case 1 -> 2:" to error(2, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"case 1 -> 2, 3" to error(2, ErrorKind.UNEXPECTED_TOKEN, ","),
			"case 1 -> 2 -> 3" to error(2, ErrorKind.UNEXPECTED_TOKEN, "->"),
			"case true ? 1 -> 2" to error(2, ErrorKind.MISSING_ELSE_VALUE, "?", ":"),
			"case 1 ->\n        2" to error(2, ErrorKind.UNEXPECTED_END),
		)
		for ((line, expected) in values) {
			val lineCount = line.count { it == '\n' } + 1
			assertErrors(
				"val a = when 1:\n    $line\n    case x -> \"a\"\n    else -> \"b\"\n§ a",
				expected, error(2 + lineCount, ErrorKind.UNKNOWN_VARIABLE, "x"),
			)
		}
	}

	@Test
	fun `case を、when のブロックの直下でだけキーワードとして読む`() {
		assertEquals(
			listOf("case 1:", "case 2", "case"),
			run("case 1:\nwhen 1:\n    case 1:\n        case 2\n        *case").commands,
		)
	}

	@Test
	fun `when の中のインデントの間違いを、1 件だけ報告する`() {
		assertErrors(
			"when 1:\n    case 1:\n        say a\n      case 2:\n        say b\n    else:\n        say c",
			error(4, ErrorKind.INCONSISTENT_INDENT, "8", "6"),
		)
		assertErrors(
			"val x = when 1:\n    case 1 -> 1\n  case 2 -> 2\n  else -> 3",
			error(3, ErrorKind.INCONSISTENT_INDENT, "4", "2"),
		)
		assertErrors(
			"when 1:\n    case 1:\n        say a\n\tcase 2:\n\t\tsay b\n\telse:\n\t\tsay c",
			error(4, ErrorKind.MIXED_INDENT),
		)
	}

	@Test
	fun `対応する when の無い else を、エラーにする`() = assertErrors(
		"when 1:\n    case 1:\n        say a\nelse:\n    say b",
		error(4, ErrorKind.ELSE_WITHOUT_IF, "else"),
	)

	@Test
	fun `定数でも when を使う`() {
		assertPrinted(
			"""
			const N = 2
			const A = when N:
			    case 1 -> 1 / 0
			    case 1.5, 2 -> 10
			    case 1 / 0 -> 20
			    else -> 30
			const B: double = when "a§N":
			    case "a2" -> 0.1
			    else -> 1
			const C = when 0.0 / 0:
			    case 0.0 / 0 -> "nan"
			    case 0.1d -> "x"
			    else -> "else"
			§ print("§A §B §C")
			""".trimIndent(),
			"10 0.1 else",
		)
		assertErrors(
			"""
			val x = 1
			const A = when x:
			    case 1 -> 1
			    else -> 2
			const B = when 1:
			    case 1 -> 1
			    case x -> 2
			    else -> 3
			const C = when 1:
			    case 1 -> 1
			    else -> x
			const D = when 1:
			    case 2 -> 1
			    else -> 1 / 0
			const E = when 1:
			    case 1 / 0 -> 1
			    else -> 1
			const F = when 1:
			    case y -> 1
			    else -> 1
			""".trimIndent(),
			error(2, ErrorKind.NOT_CONSTANT),
			error(7, ErrorKind.NOT_CONSTANT),
			error(11, ErrorKind.NOT_CONSTANT),
			error(14, ErrorKind.DIVISION_BY_ZERO),
			error(16, ErrorKind.DIVISION_BY_ZERO),
			error(19, ErrorKind.UNKNOWN_VARIABLE, "y"),
		)
		// 宣言に間違いのある変数を使っても、エラーを追加しない。
		assertErrors(
			"val x\nconst A = when 1:\n    case x = 1 -> 1\n    else -> 2\nconst B = when x:\n    case 1 -> 1\n    else -> 2",
			error(1, ErrorKind.MISSING_TYPE_AND_VALUE, "x"),
		)
	}

	@Test
	fun `when の中と後で起きた例外の行を返す`() {
		val sources = mapOf(
			"when 1 / 0:\n    case 1:\n        say a" to 1,
			"when 1:\n    case 2:\n        say a\n    case 3, 1 / 0:\n        say a" to 4,
			"when 1:\n    case 2:\n        say a\n    else:\n        say a\n        § 1 / 0" to 6,
			"when 1:\n    case 1:\n        say a\n§ 1 / 0" to 4,
			"val x = when 1 / 0:\n    case 1 -> 1\n    else -> 2" to 1,
			"val x = when 1:\n    case 1 / 0 -> 1\n    else -> 2" to 2,
			"val x = when 1:\n    case 2 -> 1\n    case 1 -> 1 / 0\n    else -> 2" to 3,
			"val x = when 1:\n    case 2 -> 1\n    else -> 1 / 0" to 3,
			"val x = 1 / when 1:\n    case 1 -> 0\n    else -> 1" to 1,
			"val x = when 1:\n    case 1 -> 1\n    else -> 2\n§ 1 / 0" to 4,
		)
		for ((source, line) in sources) {
			val kit = ScriptTestKit()
			kit.load(source.withDollars())
			assertEquals(line, kit.runError().line, source)
		}
	}

	@Test
	fun `when の中で失敗したコマンドの後も続け、値を残さない`() {
		val kit = run("val x = 1 + when run(\"fail\"):\n    case run(\"invalid\") -> run(\"invalid\") + 5\n    else -> 9\n§ print(x)")
		assertEquals(listOf("fail", "invalid", "invalid"), kit.commands)
		assertEquals(listOf(2, 2), kit.warnings.map { it.line })
		assertEquals(listOf("6"), kit.printed)

		// 値がスタックに残っていれば、1,024 個の上限を超えて例外になる。
		for (type in listOf("", "l")) {
			val statement = "when 1$type:\n    case 2$type, 1$type:\n        pass\n§ when 3$type:\n    case 2$type -> 1$type\n    else -> 2$type\n"
			run(statement.repeat(1100))
		}
	}

	@Test
	fun `case と、1 つの case の値が多い when を読む`() {
		val cases = (1..3000).joinToString("") { "    case $it:\n        say $it\n" }
		assertEquals(listOf("say 3000"), run("when 3000:\n$cases").commands)
		val values = (1..3000).joinToString("") { "    case $it -> $it\n" }
		assertPrinted("val x = when 3000:\n$values    else -> 0\n§ print(x)", "3000")
		assertPrinted("when 3000:\n    case ${(1..3000).joinToString()}:\n        § print(1)", "1")
	}

	@Test
	fun `while の条件が true の間、ブロックを繰り返す`() {
		val kit = run(
			"""
			var i = 0
			while i < 3: // コメント

			# コメント
			    say §i
			    § i++
			say end
			while (i > 0 &&
			i != 1):
			    § i--
			    say §i
			while false:
			    say never
			while run("return §i") == 1:
			    § i = 0
			""".trimIndent(),
		)

		assertEquals(
			listOf("say 0", "say 1", "say 2", "say end", "say 2", "say 1", "return 1", "return 0"),
			kit.commands,
		)
	}

	@Test
	fun `break と continue を、if と when の中からも、一番内側の while に対して働かせる`() {
		val kit = run(
			"""
			var i = 0
			while (i += 1) < 10:
			    if i == 2:
			        continue
			        say never
			    elif i > 5:
			        say break
			        break
			    when i:
			        case 3:
			            if true:
			                continue // コメント
			        case 4:
			            pass
			        else:
			            var j = 0
			            while true:
			                § j++
			                when j:
			                    case 1:
			                        continue
			                    case 3:
			                        break
			                say §i-§j
			    say §i
			say end §i
			""".trimIndent(),
		)

		assertEquals(listOf("say 1-2", "say 1", "say 4", "say 5-2", "say 5", "say break", "say end 6"), kit.commands)
	}

	@Test
	fun `ラベルを付けた外側の while に対して、break と continue を働かせる`() {
		val kit = run(
			"""
			var i = 0
			while@outer (i += 1) < 10:
			    var j = 0
			    while@inner true:
			        § j++
			        say §i §j
			        if j == 1:
			            continue@inner
			        when i:
			            case 1:
			                continue@outer
			            case 2:
			                break@inner
			            case 3:
			                while true:
			                    break@outer
			        say never
			    say after §i
			say end
			""".trimIndent(),
		)

		assertEquals(
			listOf("say 1 1", "say 1 2", "say 2 1", "say 2 2", "say after 2", "say 3 1", "say 3 2", "say end"),
			kit.commands,
		)
	}

	@Test
	fun `並んだ while には、同じラベルを付けられる`() {
		val loop = "while@a true:\n    val a = 1\n    while true:\n        break@a\n"
		assertEquals(listOf("say end"), run("$loop${loop}say end").commands)
		assertErrors(
			"while@a true:\n    if true:\n        while@a true:\n            break@a\n    break@a",
			error(3, ErrorKind.DUPLICATE_LABEL, "a"),
		)
	}

	@Test
	fun `ブロックの中で宣言した変数を、繰り返すたびに初期化し、外では使えない`() {
		assertPrinted(
			"var i = 0\nwhile i < 3:\n    var a = 0\n    var s = \"\"\n    var l = 0l\n    const C = 1\n" +
				"    § a += ++i\n    § s += \"§i\"\n    § l += 1l\n    § print(\"§a§s§l§C\")\nval a = 5\n§ print(a)",
			"1111", "2211", "3311", "5",
		)
		assertErrors(
			"while a == 1:\n    val a = 1\n    const C = 1\n§ a\n§ C\nval i = 1\nwhile true:\n    val i = 2",
			error(1, ErrorKind.UNKNOWN_VARIABLE, "a"),
			error(4, ErrorKind.UNKNOWN_VARIABLE, "a"),
			error(5, ErrorKind.UNKNOWN_VARIABLE, "C"),
			error(8, ErrorKind.DUPLICATE_VARIABLE, "i"),
		)
	}

	@Test
	fun `bool ではない while の条件をエラーにする`() = assertErrors(
		"while 1:\n    § x\nwhile@a \"a\":\n    break@a\nwhile print(1):\n    pass",
		error(1, ErrorKind.TYPE_MISMATCH, "bool", "int"),
		error(2, ErrorKind.UNKNOWN_VARIABLE, "x"),
		error(3, ErrorKind.TYPE_MISMATCH, "bool", "string"),
		error(5, ErrorKind.NO_RETURN_VALUE),
	)

	@Test
	fun `while の外の break と continue、囲んでいる while に無いラベルをエラーにする`() {
		assertErrors(
			"""
			break
			if true:
			    continue
			when 1:
			    case 1:
			        break@a
			while@a true:
			    while@b true:
			        continue@c
			    break@b
			    § x
			continue@a
			""".trimIndent(),
			error(1, ErrorKind.JUMP_OUTSIDE_LOOP, "break"),
			error(3, ErrorKind.JUMP_OUTSIDE_LOOP, "continue"),
			error(6, ErrorKind.JUMP_OUTSIDE_LOOP, "break"),
			error(9, ErrorKind.UNKNOWN_LABEL, "c"),
			error(10, ErrorKind.UNKNOWN_LABEL, "b"),
			error(11, ErrorKind.UNKNOWN_VARIABLE, "x"),
			error(12, ErrorKind.JUMP_OUTSIDE_LOOP, "continue"),
		)
	}

	@Test
	fun `ラベルとして読めない行をエラーにし、ブロックを続けて調べる`() {
		val spaced = ErrorKind.SPACED_LABEL to emptyList<String>()
		val labels = mapOf(
			" @a" to spaced,
			"@ a" to spaced,
			"\t@\ta" to spaced,
			"/* */@a" to spaced,
			"@/* */a" to spaced,
			"@" to (ErrorKind.UNEXPECTED_END to emptyList()),
			" @ // a" to (ErrorKind.UNEXPECTED_END to emptyList()),
			"@if" to (ErrorKind.INVALID_NAME to listOf("if")),
			"@_" to (ErrorKind.INVALID_NAME to listOf("_")),
			"@1" to (ErrorKind.UNEXPECTED_TOKEN to listOf("1")),
			"@1a" to (ErrorKind.INVALID_NUMBER to listOf("1a")),
			"@\"a\"" to (ErrorKind.UNEXPECTED_TOKEN to listOf("\"a\"")),
			"@@a" to (ErrorKind.UNEXPECTED_TOKEN to listOf("@")),
			"@a@b" to (ErrorKind.UNEXPECTED_TOKEN to listOf("@")),
			"@あ" to (ErrorKind.UNEXPECTED_TOKEN to listOf("あ")),
		)
		for ((label, expected) in labels) {
			val (kind, args) = expected
			val jumpError = error(2, kind, *args.toTypedArray())
			for (head in listOf("break", "continue")) {
				assertErrors("while true:\n    $head$label\n    § x", jumpError, error(3, ErrorKind.UNKNOWN_VARIABLE, "x"))
			}
			if (kind == ErrorKind.UNEXPECTED_END) continue
			assertErrors(
				"while$label true:\n    § x\n    break", jumpError.copy(line = 1), error(2, ErrorKind.UNKNOWN_VARIABLE, "x"),
			)
		}
		assertErrors("while@:\n    break", error(1, ErrorKind.UNEXPECTED_TOKEN, ":"))
		assertErrors("while@ true:\n    break", error(1, ErrorKind.SPACED_LABEL))
	}

	@Test
	fun `while の始まりの行に間違いがあっても、ブロックとラベルを続けて調べる`() {
		val errors = mapOf(
			"while@a:" to error(1, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"while@a" to error(1, ErrorKind.MISSING_BLOCK_COLON),
			"while@a true" to error(1, ErrorKind.MISSING_BLOCK_COLON),
			"while@a 1 2:" to error(1, ErrorKind.UNEXPECTED_TOKEN, "2"),
			"while@a true: say a" to error(1, ErrorKind.BLOCK_ON_SAME_LINE),
			"while@a \"b:" to error(1, ErrorKind.UNCLOSED_QUOTE, "\""),
			"while @a true:" to error(1, ErrorKind.SPACED_LABEL),
			"while@a :{1} == 1:" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, ":"),
			"while@a when 1:" to error(1, ErrorKind.WHEN_NOT_AT_LINE_END),
		)
		for ((header, expected) in errors) {
			assertErrors(
				"$header\n    § 3 4\n    break@a\n    continue@b",
				expected, error(2, ErrorKind.UNEXPECTED_TOKEN, "4"), error(4, ErrorKind.UNKNOWN_LABEL, "b"),
			)
			assertErrors(header, expected)
		}
		assertErrors("while true:\nsay a", error(1, ErrorKind.EMPTY_BLOCK))
		assertErrors("while true:\n    break\nelse:\n    say a", error(3, ErrorKind.ELSE_WITHOUT_IF, "else"))
	}

	@Test
	fun `break と continue の後に続く文字をエラーにする`() {
		for (head in listOf("break", "continue", "break@a", "continue@a")) {
			for ((rest, token) in listOf(" say a" to "say", " 1" to "1", ":" to ":", ":\n        § 1 2" to ":", " // a\n    § )" to ")")) {
				val line = if (token == ")") 3 else 2
				assertErrors("while@a true:\n    $head$rest", error(line, ErrorKind.UNEXPECTED_TOKEN, token))
			}
		}
	}

	@Test
	fun `対応していない for の中の break と continue を報告しない`() = assertErrors(
		"for@a list: (x)\n    break@a\n    continue\nwhile true:\n    for list: (x)\n        break@b\n    break",
		error(1, ErrorKind.UNSUPPORTED_LINE, "for"),
		error(5, ErrorKind.UNSUPPORTED_LINE, "for"),
	)

	@Test
	fun `繰り返しの条件、ブロック、後の行で起きた例外の行を返す`() {
		val sources = mapOf(
			"var i = 2\nwhile 1 / i >= 0:\n    § i--\n    say a" to 2,
			"var i = 2\nwhile (true &&\n1 / i >= 0):\n    § i--\n    if i == 1:\n        continue\n    say a" to 3,
			"var i = 2\nwhile true:\n    § i--\n    § 1 / i\n    say a" to 4,
			"while true:\n    if true:\n        break\n    say a\n§ 1 / 0" to 5,
		)
		for ((source, line) in sources) {
			val kit = ScriptTestKit()
			kit.load(source.withDollars())
			assertEquals(line, kit.runError().line, source)
		}
	}

	@Test
	fun `何度繰り返しても、値と例外を捕まえる範囲を残さない`() {
		// 残っていれば、1,024 個の上限を超えて例外になる。
		val bodies = listOf(
			"    fail\n    if i % 2 == 0:\n        continue\n    invalid",
			"    say §i\n    if run(\"fail\") == 0:\n        continue",
			"    while true:\n        fail §i\n        break",
			"    while true:\n        § 1.5d + run(\"fail\")\n        continue@a",
			"    when \"§i\":\n        case \"0\":\n            break\n        else:\n            continue",
			"    val x = 1l + when i:\n        case 0 -> 1l\n        else -> (long) run(\"invalid\")\n    § x\n    continue",
		)
		for (body in bodies) {
			val kit = run("var i = 0\nwhile@a (i += 1) <= 1500:\n$body\n§ print(i)")
			assertEquals(listOf("1501"), kit.printed, body)
		}
	}

	@Test
	fun `終わらない while を、命令数の上限で止める`() {
		for (body in listOf("pass", "continue", "fail")) {
			val kit = ScriptTestKit()
			kit.load("while true:\n    $body\nsay never")

			assertFailsWith<McvmInstructionLimitException> { kit.run() }
			assertEquals(false, "say never" in kit.commands)
		}
	}

	private fun run(source: String): ScriptTestKit = ScriptTestKit().apply {
		load(source.withDollars())
		run()
	}

	private fun assertPrinted(source: String, vararg expected: String) =
		assertEquals(expected.toList(), run(source).printed, source)

	private fun assertErrors(source: String, vararg expected: CompileError) =
		assertEquals(expected.toList(), ScriptTestKit().compileErrors(source.withDollars()), source)

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())
}

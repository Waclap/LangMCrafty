// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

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

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class VariableTest {
	@Test
	fun `型を省略した変数は、初期値の型になる`() {
		val values = mapOf(
			"true" to "bool", "'a'" to "char", "1b" to "byte", "2s" to "short", "3" to "int",
			"4l" to "long", "0.5" to "float", "0.25d" to "double", "\"text\"" to "string",
		)

		for ((value, type) in values) {
			// 変数の型は、変換できない型の変数に代入したときのエラーで確かめる。
			val other = if (type == "bool") "string" else "bool"
			assertErrors("val x = $value\nval y: $other = x", error(2, ErrorKind.TYPE_MISMATCH, other, type))
		}
	}

	@Test
	fun `すべての型の変数を宣言し、読み書きする`() {
		val values = listOf(
			listOf("bool", "true", "false"),
			listOf("char", "'a'", "'あ'"),
			listOf("byte", "-128b", "127b"),
			listOf("short", "-32768s", "32767s"),
			listOf("int", "-2147483648", "2147483647"),
			listOf("long", "-9223372036854775808l", "9223372036854775807l"),
			listOf("float", "0.5", "-1.25"),
			listOf("double", "0.1d", "1.0e300d"),
			listOf("string", "\"\"", "\"b\""),
		)
		// すべての変数を同時に使い、互いの値を書き換えないことも確かめる。
		val source = buildString {
			for ((type, first) in values) appendLine("var inferred_$type = $first\nvar typed_$type: $type = $first")
			for ((type) in values) appendLine("\$ print(inferred_$type)\n\$ print(typed_$type)")
			for ((type, _, second) in values) appendLine("\$ inferred_$type = $second")
			for ((type) in values) appendLine("\$ print(inferred_$type)\n\$ print(typed_$type)")
			for ((type) in values) appendLine("\$ typed_$type = inferred_$type\nval copy_$type = typed_$type")
			for ((type) in values) appendLine("\$ print(copy_$type)")
		}
		val firsts = listOf(
			"true", "a", "-128", "-32768", "-2147483648", "-9223372036854775808", "0.5", "0.1", "",
		)
		val seconds = listOf(
			"false", "あ", "127", "32767", "2147483647", "9223372036854775807", "-1.25", "1${"0".repeat(300)}.0", "b",
		)

		assertEquals(
			firsts.flatMap { listOf(it, it) } + seconds.zip(firsts).flatMap { it.toList() } + seconds,
			print(source),
		)
	}

	@Test
	fun `続けて実行すると、変数を毎回初期化する`() {
		val kit = ScriptTestKit()
		kit.load(
			"""
			var i = 1
			var l = 2l
			var d = 0.5d
			var t = "a"
			${'$'} print(i)
			${'$'} print(l)
			${'$'} print(d)
			${'$'} print(t)
			${'$'} i = 10
			${'$'} l = 20l
			${'$'} d = 5.5d
			${'$'} t = "b"
			""".trimIndent(),
		)

		kit.run()
		kit.run()

		assertEquals(listOf("1", "2", "0.5", "a", "1", "2", "0.5", "a"), kit.printed)
	}

	@Test
	fun `多くの変数を代入しても、値がスタックに残らない`() {
		val assignments = "\$ i = 1\n\$ l = 2l\n\$ t = \"b\"\n".repeat(2000)

		assertEquals(listOf("1"), print("var i = 0\nvar l = 0l\nvar t = \"a\"\n$assignments\$ print(i)"))
	}

	@Test
	fun `128 個を超える変数を使う`() {
		val declarations = (0..<300).joinToString("\n") { "val i$it = $it\nval l$it = ${it}l\nval t$it = \"$it\"" }

		assertEquals(
			listOf("0", "299", "299", "299"),
			print("$declarations\n\$ print(l0)\n\$ print(i299)\n\$ print(l299)\n\$ print(t299)"),
		)
	}

	@Test
	fun `代入の右側は、代入する前の値で計算する`() {
		assertEquals(listOf("2", "2"), print("var a = 1\nvar b = 2\n\$ a = b\n\$ a = (a)\n\$ print(a)\n\$ print(b)"))
	}

	@Test
	fun `空白によらず、宣言と代入を読む`() {
		assertEquals(
			listOf("-2", "3.0"),
			print("var\tx:int=1\nval  y : float  =  3  \n\$ x=-2\n\$ print(x)\n\$ print(y)"),
		)
	}

	@Test
	fun `複数行の文字列を変数に入れる`() {
		val quotes = "\"\"\""

		assertEquals(listOf("val a\nb"), print("val x = $quotes\n    val a\n    b\n    $quotes\n\$ print(x)"))
	}

	@Test
	fun `型も初期値も無い宣言をエラーにする`() {
		assertErrors(
			"val x\nvar y",
			error(1, ErrorKind.MISSING_TYPE_AND_VALUE, "x"),
			error(2, ErrorKind.MISSING_TYPE_AND_VALUE, "y"),
		)
	}

	@Test
	fun `val への代入をエラーにする`() {
		assertErrors("val x = 1\n\$ x = 2", error(2, ErrorKind.READ_ONLY_VARIABLE, "x"))
	}

	@Test
	fun `宣言していない変数と、宣言より前での変数の使用をエラーにする`() {
		assertErrors(
			"\$ print(x)\n\$ x = 1\nval x = x\nval y = 1\n\$ print(Y)",
			error(1, ErrorKind.UNKNOWN_VARIABLE, "x"),
			error(2, ErrorKind.UNKNOWN_VARIABLE, "x"),
			error(3, ErrorKind.UNKNOWN_VARIABLE, "x"),
			error(5, ErrorKind.UNKNOWN_VARIABLE, "Y"),
		)
	}

	@Test
	fun `同じ名前の変数の宣言をエラーにし、その後の使用はエラーにしない`() {
		assertErrors(
			"val x = 1\nvar x = \"a\"\n\$ x = \"b\"\nval y: bool = x\nval x = 2",
			error(2, ErrorKind.DUPLICATE_VARIABLE, "x"),
			error(5, ErrorKind.DUPLICATE_VARIABLE, "x"),
		)
	}

	@Test
	fun `大文字と小文字を区別し、数字と下線を含む名前を使う`() {
		val names = listOf("a", "A", "_a", "a1", "__", "_1", "snake_case", "If", "Val", "MAX_SIZE")

		assertNames(names)
	}

	@Test
	fun `決まった場所でだけ特別な意味を持つ語を、変数名に使う`() {
		assertNames(
			listOf(
				"data", "as", "at", "positioned", "rotated", "facing", "anchored", "align", "on", "summon", "args",
				"command", "get", "set", "field", "L", "public", "static", "source", "main", "print",
			),
		)
	}

	@Test
	fun `予約語と下線 1 文字は、宣言、代入、値のどこでも名前に使えない`() {
		val reserved = (
			"if else elif when case while for continue break return try catch finally throw pass " +
				"package import const val var fun class struct enum interface constructor " +
				"new this super instance is in true false null " +
				"bool char byte short int long float double string _"
			).split(" ")

		for (name in reserved) {
			assertErrors(
				"val $name = 1\nvar $name: int = 1\n\$ $name = 1",
				error(1, ErrorKind.INVALID_NAME, name),
				error(2, ErrorKind.INVALID_NAME, name),
				error(3, ErrorKind.INVALID_NAME, name),
			)
		}
		for (name in listOf("_", "int", "string", "val", "in")) {
			assertErrors("\$ print($name)", error(1, ErrorKind.INVALID_NAME, name))
		}
	}

	@Test
	fun `宣言として読めない行をエラーにする`() {
		val errors = mapOf(
			"val" to (ErrorKind.UNEXPECTED_END to null),
			"val x =" to (ErrorKind.UNEXPECTED_END to null),
			"val x1:" to (ErrorKind.UNEXPECTED_END to null),
			"val 1 = 1" to (ErrorKind.UNEXPECTED_TOKEN to "1"),
			"val 1y = 1" to (ErrorKind.INVALID_NUMBER to "1y"),
			"val あ = 1" to (ErrorKind.UNEXPECTED_TOKEN to "あ"),
			"val x2あ = 1" to (ErrorKind.UNEXPECTED_TOKEN to "あ"),
			"val \"x\" = 1" to (ErrorKind.UNEXPECTED_TOKEN to "\"x\""),
			"val x3 1" to (ErrorKind.UNEXPECTED_TOKEN to "1"),
			"val x4 == 1" to (ErrorKind.UNEXPECTED_TOKEN to "=="),
			"val x5 += 1" to (ErrorKind.UNEXPECTED_TOKEN to "+"),
			"val x6: = 1" to (ErrorKind.UNEXPECTED_TOKEN to "="),
			"val x7: if = 1" to (ErrorKind.UNEXPECTED_TOKEN to "if"),
			"val x8: \"int\" = 1" to (ErrorKind.UNEXPECTED_TOKEN to "\"int\""),
			"val x9: int 1" to (ErrorKind.UNEXPECTED_TOKEN to "1"),
			"val x10 = 1 2" to (ErrorKind.UNEXPECTED_TOKEN to "2"),
			"var y =\t" to (ErrorKind.UNEXPECTED_END to null),
		)

		assertErrors(
			errors.keys.joinToString("\n"),
			*errors.values.mapIndexed { index, (kind, text) ->
				error(index + 1, kind, *listOfNotNull(text).toTypedArray())
			}.toTypedArray(),
		)
	}

	@Test
	fun `まだ対応していない宣言と代入を、そのことを示すエラーにする`() {
		val errors = mapOf(
			"val a: int" to "val a: int",
			"var b:string" to "var b: string",
			"val c, _, d = f()" to ",",
			"val (e, _) = f()" to "(",
			"val g: Player = 1" to "Player",
			"val h: none = 1" to "none",
			"val i: int? = null" to "?",
			"val j: int[] = [1]" to "[",
			"val k: (int): int = 1" to "(",
			"val l /* a */ = 1" to "/",
			"val l1: /* a */ int = 1" to "/",
			"val l2 = null" to "null",
			"val m = this" to "this",
			"val n = (int) 1l" to "(int)",
			"val o = p = 1" to "=",
			"val q = if (true) 1 else 2" to "if",
			"\$ r += 1" to "+",
			"\$ r = r = 1" to "=",
			"\$ print(r = 1)" to "=",
			"\$ (r = 1)" to "=",
			"\$ r == 1" to "==",
			"\$ r === 1" to "===",
			"\$ r++" to "+",
			"\$ r.x = 1" to ".",
		)

		assertErrors(
			errors.keys.joinToString("\n"),
			*errors.values.mapIndexed { index, text -> error(index + 1, ErrorKind.UNSUPPORTED_SYNTAX, text) }
				.toTypedArray(),
		)
	}

	@Test
	fun `間違いのある宣言の変数を使っても、エラーを追加しない`() {
		val declarations = mapOf(
			"val x = 1 2" to error(1, ErrorKind.UNEXPECTED_TOKEN, "2"),
			"val x = \"\\q\"" to error(1, ErrorKind.INVALID_ESCAPE, "\\q"),
			"val x = 1x" to error(1, ErrorKind.INVALID_NUMBER, "1x"),
			"val x = y" to error(1, ErrorKind.UNKNOWN_VARIABLE, "y"),
			"val x = 300b" to error(1, ErrorKind.NUMBER_OUT_OF_RANGE, "300b", "byte"),
			"val x = print(1)" to error(1, ErrorKind.NO_RETURN_VALUE),
			"val x" to error(1, ErrorKind.MISSING_TYPE_AND_VALUE, "x"),
			"val x: int" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "val x: int"),
			"val x: Player = 1" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "Player"),
			"val _, x = f()" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, ","),
			"val (_, x) = f()" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "("),
			"const x = 1" to error(1, ErrorKind.UNSUPPORTED_LINE, "const"),
		)

		for ((declaration, expected) in declarations) {
			assertErrors("$declaration\nval s: string = x\nval b: bool = x\n\$ print(x)", expected)
		}
	}

	@Test
	fun `読み取れなかった宣言の変数には、代入してもエラーを追加しない`() {
		for (declaration in listOf("var x = 1 2", "val x: int", "val x")) {
			assertEquals(1, compileErrors("$declaration\n\$ x = \"a\"\n\$ x = 1").size, declaration)
		}
	}

	private fun assertNames(names: List<String>) {
		val declarations = names.withIndex().joinToString("\n") { (index, name) -> "var $name = $index\n\$ $name = $name" }
		val copies = names.joinToString("\n") { "val copy_of_$it: int = $it\n\$ print($it)" }

		assertEquals(List(names.size) { "$it" }, print("$declarations\n$copies"))
	}

	private fun print(source: String): List<String> = ScriptTestKit().run {
		load(source)
		run()
		printed
	}

	private fun assertErrors(source: String, vararg expected: CompileError) =
		assertEquals(expected.toList(), compileErrors(source), source)

	private fun compileErrors(source: String): List<CompileError> = ScriptTestKit().compileErrors(source)

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())
}

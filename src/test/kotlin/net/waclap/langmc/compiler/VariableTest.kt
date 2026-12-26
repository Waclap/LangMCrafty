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
	fun `ブロックで宣言した変数と定数は、ブロックの外では使えない`() {
		assertErrors(
			"if true:\n    val x = 1\n    const C = 2\n    \$ print(x + C)\nelif x == 1:\n    pass\nelse:\n    \$ print(C)\n" +
				"\$ print(x)\n\$ C = 1",
			error(5, ErrorKind.UNKNOWN_VARIABLE, "x"),
			error(8, ErrorKind.UNKNOWN_VARIABLE, "C"),
			error(9, ErrorKind.UNKNOWN_VARIABLE, "x"),
			error(10, ErrorKind.UNKNOWN_VARIABLE, "C"),
		)
	}

	@Test
	fun `外側のブロックの変数を、内側のブロックで読み書きする`() {
		assertEquals(
			listOf("1", "3", "3"),
			print("var x = 1\nif x == 1:\n    if true:\n        \$ print(x)\n        \$ x = 3\n    \$ print(x)\n\$ print(x)"),
		)
	}

	@Test
	fun `外側のブロックと同じ名前の宣言をエラーにし、外側の型は変えない`() {
		assertErrors(
			"val x = 1\nconst C = 1\nif true:\n    val x = \"a\"\n    val s: string = x\n    var C = 2\n    \$ C = \"a\"\n" +
				"val y: string = x\nval z: string = C",
			error(4, ErrorKind.DUPLICATE_VARIABLE, "x"),
			error(6, ErrorKind.DUPLICATE_VARIABLE, "C"),
			error(8, ErrorKind.TYPE_MISMATCH, "string", "int"),
			error(9, ErrorKind.TYPE_MISMATCH, "string", "int"),
		)
	}

	@Test
	fun `別のブロックと、ブロックの後では、同じ名前を宣言できる`() {
		assertEquals(
			listOf("a", "2.5", "7"),
			print(
				"if true:\n    val x = \"a\"\n    \$ print(x)\nelse:\n    const x = 1l\n    \$ print(x)\n" +
					"if true:\n    const x = 2.5\n    \$ print(x)\nvar x = 7\n\$ print(x)",
			),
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
			"val x5 += 1" to (ErrorKind.UNEXPECTED_TOKEN to "+="),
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
			"val l2 = null" to "null",
			"val m = this" to "this",
			"val n = (Player) 1" to "(Player)",
			// 名前付き引数。
			"\$ print(r = 1)" to "=",
			"\$ r === 1" to "===",
			"\$ r.x = 1" to ".",
			"\$ ++r.x" to ".",
			"\$ r[0]++" to "[",
			"\$ this.x += 1" to "this",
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
			"const x" to error(1, ErrorKind.MISSING_CONSTANT_VALUE, "x"),
			"const _, x = 1" to error(1, ErrorKind.UNEXPECTED_TOKEN, ","),
			"const x = 1 / 0" to error(1, ErrorKind.DIVISION_BY_ZERO),
			"const x: byte = 1" to error(1, ErrorKind.TYPE_MISMATCH, "byte", "int"),
			"const x = \"${'$'}y\"" to error(1, ErrorKind.UNKNOWN_VARIABLE, "y"),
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

	@Test
	fun `定数を宣言して、値、文字列、コマンドで使う`() {
		val kit = ScriptTestKit()
		kit.load(
			"""
			const EXPLOSION_RADIUS = 10.0d
			const EXPLOSION_RADIUS_SQR: double = EXPLOSION_RADIUS ** 2
			const NAME = "zombie"
			const TARGET = "@e[type=${'$'}NAME,distance=..${'$'}{(int) EXPLOSION_RADIUS + 2}]"
			const HALF: float = 1
			var x = EXPLOSION_RADIUS_SQR
			${'$'} x += EXPLOSION_RADIUS
			${'$'} print(x)
			${'$'} print(HALF / 2)
			kill ${'$'}TARGET
			say ${'$'}NAME ${'$'}{HALF} ${'$'}{EXPLOSION_RADIUS + 1}
			""".trimIndent(),
		)

		kit.run()
		kit.run()

		assertEquals(listOf("110.0", "0.5", "110.0", "0.5"), kit.printed)
		val commands = listOf("kill @e[type=zombie,distance=..12]", "say zombie 1.0 11.0")
		assertEquals(commands + commands, kit.commands)
	}

	@Test
	fun `すべての型の定数を使う`() {
		val values = listOf(
			"true" to "true", "'あ'" to "あ", "-128b" to "-128", "32767s" to "32767", "-2147483648" to "-2147483648",
			"9223372036854775807l" to "9223372036854775807", "-0.0" to "-0.0", "0.1d" to "0.1", "\"a\\n\"" to "a\n",
		)

		assertEquals(
			values.flatMap { (_, text) -> listOf(text, "<$text>") },
			print(
				values.withIndex().joinToString("\n") { (index, value) ->
					"const c$index = ${value.first}\n\$ print(c$index)\n\$ print(\"<\$c$index>\")"
				},
			),
		)
	}

	@Test
	fun `定数の型は、変数と同じ規則で決まる`() {
		assertEquals(
			listOf("0.1", "0.10000000149011612", "16777216.0"),
			print("const A: double = 0.1\nconst B = 0.1\nconst C: double = B\nconst D: float = 16777217\n\$ print(A)\n\$ print(C)\n\$ print(D)"),
		)
		assertErrors(
			"const A = 1\nconst B: long = A\nval c: string = A\nconst D = A + 1b\nconst E = (bool) A\nconst F = -\"a\"",
			error(2, ErrorKind.TYPE_MISMATCH, "long", "int"),
			error(3, ErrorKind.TYPE_MISMATCH, "string", "int"),
			error(4, ErrorKind.INVALID_OPERANDS, "+", "int", "byte"),
			error(5, ErrorKind.INVALID_CAST, "int", "bool"),
			error(6, ErrorKind.INVALID_OPERAND, "-", "string"),
		)
	}

	@Test
	fun `同じ式を定数と変数で計算した結果が一致する`() {
		val integers = listOf("+", "-", "*", "/", "%", "**", "&", "|", "^")
		val decimals = listOf("+", "-", "*", "/", "%", "**")
		val comparisons = listOf("==", "!=", "<", "<=", ">", ">=")
		assertSameResults(listOf("0b", "1b", "-1b", "2b", "7b", "-7b", "127b", "-128b"), integers + comparisons)
		assertSameResults(listOf("0s", "1s", "-1s", "2s", "7s", "-7s", "32767s", "-32768s"), integers + comparisons)
		assertSameResults(listOf("0", "1", "-1", "2", "7", "-7", "2147483647", "-2147483648"), integers + comparisons)
		assertSameResults(
			listOf("0l", "1l", "-1l", "2l", "7l", "-7l", "9223372036854775807l", "-9223372036854775808l"),
			integers + comparisons,
		)
		assertSameResults(
			listOf("0.0", "-0.0", "0.1", "-2.5", "3.0", "3e38", "1e-45", "0.0 / 0.0", "1.0 / 0.0", "-1.0 / 0.0"),
			decimals + comparisons,
		)
		assertSameResults(
			listOf("0.0d", "-0.0d", "0.1d", "-2.5d", "3.0d", "1e308d", "4.9e-324d", "0.0d / 0.0d", "1.0d / 0.0d", "-1.0d / 0.0d"),
			decimals + comparisons,
		)
		// 自動変換を含む計算と比較。
		assertSameResults(listOf("3", "16777217", "0.1", "-2.5", "0.1d", "0.0 / 0.0", "1.0d / 0.0d"), decimals + comparisons)
		assertSameResults(listOf("'a'", "'あ'", "'\\uffff'"), comparisons)
		assertSameResults(listOf("true", "false"), listOf("&&", "||", "==", "!="))
		assertSameResults(listOf("\"\"", "\"a\"", "\"A\"", "\"あ\""), listOf("+", "==", "!="))
	}

	@Test
	fun `シフトの結果が、定数と変数で一致する`() {
		val values = listOf(
			"1b", "-1b", "-128b", "1s", "-1s", "-32768s", "1", "-1", "-2147483648", "1l", "-1l", "-9223372036854775808l",
		)
		val distances = listOf("0", "1", "4", "7", "8", "15", "31", "32", "33", "63", "64", "65", "-1", "-2147483648")
		for (operator in listOf("<<", ">>", ">>>")) assertSameResults(values, listOf(operator), distances)
	}

	@Test
	fun `前置の演算子、キャスト、埋め込みの結果が、定数と変数で一致する`() {
		val integers = listOf("7b", "-128b", "-7s", "-32768s", "70000", "-2147483648", "4294967393l", "-9223372036854775808l")
		val decimals = listOf(
			"-0.0", "3.9", "-300.7", "1e10", "-1e30", "0.0 / 0.0", "1.0 / 0.0",
			"0.1d", "-3.9d", "1e10d", "-1e300d", "1e-50d", "0.0d / 0.0d", "-1.0d / 0.0d",
		)
		val casts = listOf("char", "byte", "short", "int", "long", "float", "double").map { "($it) %s" }
		assertSameResults(integers.flatMap { value -> (casts + listOf("-%s", "+%s", "~%s", "-(-%s)")).map { listOf(value) to it } })
		assertSameResults(decimals.flatMap { value -> (casts + listOf("-%s", "+%s")).map { listOf(value) to it } })
		assertSameResults(listOf("'a'", "'\\uffff'").flatMap { value -> casts.map { listOf(value) to it } })
		assertSameResults(listOf("true", "false").map { listOf(it) to "!%s" })
		assertSameResults((integers + decimals + "true" + "'a'" + "\"\\n\"").map { listOf(it) to "\"<\${%s}>\"" })
		assertSameResults(
			listOf(
				listOf("0.1", "0.2", "0.3") to "%s + %s + %s",
				listOf("127b", "1b", "2b") to "(%s + %s) / %s",
				listOf("-128b", "-1b", "3b") to "%s / %s * %s",
				listOf("-1b", "2", "1b") to "(%s >>> %s) + %s",
				listOf("3000000000l", "2.5", "7") to "(int) ((float) %s * %s) %% %s",
			),
		)
	}

	@Test
	fun `必要なときだけ計算する式は、定数でも右側を計算しない`() = assertEquals(
		listOf("false", "true", "true"),
		print(
			"const A = false && 1 / 0 == 0\nconst B = true || 2 ** -1 == 0\nconst C = A && 1 % 0 == 0 || B\n" +
				"\$ print(A)\n\$ print(B)\n\$ print(C)",
		),
	)

	@Test
	fun `コンパイル時に決められない定数をエラーにする`() {
		val expressions = listOf(
			"x", "x + 1", "1 + x", "-x", "(long) x", "\"\$x\"", "\"a\${1 + x}\"", "x == 1", "x = 1", "x += 1", "x++", "--x", "v",
			// 計算しない側にも、変数は使えない。
			"false && x == 1", "true || x == 1",
		)
		assertErrors(
			"var x = 1\nval v = 2\n" + expressions.withIndex().joinToString("\n") { (index, value) -> "const c$index = $value" },
			*expressions.indices.map { error(it + 3, ErrorKind.NOT_CONSTANT) }.toTypedArray(),
		)
		assertErrors("const c = print(1)", error(1, ErrorKind.NO_RETURN_VALUE))
		assertErrors("var x = 1\nconst c = (1 +\n\t2 +\n\tx)", error(4, ErrorKind.NOT_CONSTANT))
	}

	@Test
	fun `定数の計算での 0 での割り算と負の指数を、演算子の行のエラーにする`() {
		val errors = listOf("1", "1b", "1s", "1l").flatMap { one ->
			val zero = one.replace('1', '0')
			listOf(
				"$one / $zero" to ErrorKind.DIVISION_BY_ZERO,
				"$one % $zero" to ErrorKind.DIVISION_BY_ZERO,
				"$one ** -$one" to ErrorKind.NEGATIVE_EXPONENT,
			)
		} + listOf("true && 1 / 0 == 0" to ErrorKind.DIVISION_BY_ZERO, "\"\${1 / 0}\"" to ErrorKind.DIVISION_BY_ZERO)
		assertErrors(
			errors.withIndex().joinToString("\n") { (index, value) -> "const c$index = ${value.first}" },
			*errors.mapIndexed { index, (_, kind) -> error(index + 1, kind) }.toTypedArray(),
		)
		assertErrors("const ZERO = 0\nconst c = (1 +\n\t2\n\t/ ZERO)", error(4, ErrorKind.DIVISION_BY_ZERO))
		assertErrors("const s = \"\"\"\na\n\${1 % 0}\"\"\"", error(3, ErrorKind.DIVISION_BY_ZERO))
		// 定数でなければ、実行時の例外になる。
		ScriptTestKit().load("const ZERO = 0\nval x = 1 / ZERO\nsay \${2 ** (ZERO - 1)}")
	}

	@Test
	fun `定数への代入と増減をエラーにする`() = assertErrors(
		"const C = 1.0d\n\$ C = 3000000000\n\$ C += 1\n\$ C++\n\$ --C\n\$ C = y",
		error(2, ErrorKind.CONSTANT_ASSIGNMENT, "C"),
		error(3, ErrorKind.CONSTANT_ASSIGNMENT, "C"),
		error(4, ErrorKind.CONSTANT_ASSIGNMENT, "C"),
		error(5, ErrorKind.CONSTANT_ASSIGNMENT, "C"),
		error(6, ErrorKind.CONSTANT_ASSIGNMENT, "C"),
		error(6, ErrorKind.UNKNOWN_VARIABLE, "y"),
	)

	@Test
	fun `定数も、宣言より後の行からだけ使え、変数と同じ名前にはできない`() {
		assertErrors(
			"\$ print(C)\nconst C = C\nconst D = 1\nval D = 2\nval e = 1\nconst e = 2\nconst D = 3\n\$ print(D + e)",
			error(1, ErrorKind.UNKNOWN_VARIABLE, "C"),
			error(2, ErrorKind.UNKNOWN_VARIABLE, "C"),
			error(4, ErrorKind.DUPLICATE_VARIABLE, "D"),
			error(6, ErrorKind.DUPLICATE_VARIABLE, "e"),
			error(7, ErrorKind.DUPLICATE_VARIABLE, "D"),
		)
	}

	@Test
	fun `定数の宣言として読めない行をエラーにする`() = assertErrors(
		"const a\nconst b: int\nconst c, d = 1\nconst (e, f) = 1\nconst if = 1\nconst g =\nconst _ = 1\nconst h: Player = 1",
		error(1, ErrorKind.MISSING_CONSTANT_VALUE, "a"),
		error(2, ErrorKind.MISSING_CONSTANT_VALUE, "b"),
		error(3, ErrorKind.UNEXPECTED_TOKEN, ","),
		error(4, ErrorKind.UNEXPECTED_TOKEN, "("),
		error(5, ErrorKind.INVALID_NAME, "if"),
		error(6, ErrorKind.UNEXPECTED_END),
		error(7, ErrorKind.INVALID_NAME, "_"),
		error(8, ErrorKind.UNSUPPORTED_SYNTAX, "Player"),
	)

	@Test
	fun `間違いのある定数を使う定数に、エラーを追加しない`() = assertErrors(
		"const A = 1 / 0\nconst B = A\nconst C = A + 1\nconst D = \"\$A \$B\"\nconst E: string = -A\nconst F = D + \"a\"\nval g: bool = F",
		error(1, ErrorKind.DIVISION_BY_ZERO),
	)

	private fun assertNames(names: List<String>) {
		val declarations = names.withIndex().joinToString("\n") { (index, name) -> "var $name = $index\n\$ $name = $name" }
		val copies = names.joinToString("\n") { "val copy_of_$it: int = $it\n\$ print($it)" }

		assertEquals(List(names.size) { "$it" }, print("$declarations\n$copies"))
	}

	/** [lefts] と [rights] のすべての組み合わせを [operators] で計算し、定数と変数の結果を比べる。例外になる計算は除く。 */
	private fun assertSameResults(lefts: List<String>, operators: List<String>, rights: List<String> = lefts) {
		for (operator in operators) {
			val pairs = lefts.flatMap { left -> rights.map { listOf(left, it) } }
			assertSameResults(
				pairs.filterNot { (_, right) ->
					val isInteger = right.none { it in ".\"'" } && right !in listOf("true", "false")
					isInteger && (operator in listOf("/", "%") && right.startsWith("0") || operator == "**" && right.startsWith("-"))
				}.map { it to "%s ${operator.replace("%", "%%")} %s" },
			)
		}
	}

	/** それぞれの値を `%s` に入れた式を、値を定数と変数に入れて計算し、表示が同じことを確かめる。 */
	private fun assertSameResults(expressions: List<Pair<List<String>, String>>) {
		fun results(source: (index: Int, values: List<String>, expression: String) -> String): List<String> =
			print(expressions.withIndex().joinToString("\n") { (index, value) -> source(index, value.first, value.second) })

		fun names(index: Int, values: List<String>) = values.indices.map { "v${index}_$it" }

		val constants = results { index, values, expression ->
			val names = names(index, values)
			names.zip(values).joinToString("") { (name, value) -> "const $name = $value\n" } +
				"const r$index = ${expression.format(*names.toTypedArray())}\n\$ print(r$index)"
		}
		val variables = results { index, values, expression ->
			val names = names(index, values)
			names.zip(values).joinToString("") { (name, value) -> "var $name = $value\n" } +
				"\$ print(${expression.format(*names.toTypedArray())})"
		}

		assertEquals(expressions.size, constants.size)
		assertEquals(expressions.zip(variables), expressions.zip(constants))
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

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
			"val (e, _) = f()" to "(",
			"val g: List<int> = 1" to "<",
			"val h: a.Box<int>? = 1" to "<",
			"val i: int? = 1" to "?",
			"val i2: int? = null" to "null",
			"val j: int[] = [1]" to "[",
			"val k: (int): int = 1" to "(",
			"val l2 = null" to "null",
			"val n = (Player) 1" to "(Player)",
			"\$ r === 1" to "===",
			"\$ r[0]++" to "[",
			"\$ 1 is y" to "is",
		)

		assertErrors(
			errors.keys.joinToString("\n"),
			*errors.values.mapIndexed { index, text -> error(index + 1, ErrorKind.UNSUPPORTED_SYNTAX, text) }
				.toTypedArray(),
		)
	}

	@Test
	fun `クラスの外の変数と定数に付けた修飾子を、エラーにする`() = assertErrors(
		"val static o: int = 1\nvar private public q = 1\nconst private S = 1\nfun f():\n    val open p: string = q + o + S\nval public = 1",
		error(1, ErrorKind.MISPLACED_MODIFIER, "static", "val"),
		error(2, ErrorKind.CONFLICTING_MODIFIERS, "private", "public"),
		error(2, ErrorKind.MISPLACED_MODIFIER, "private", "var"),
		error(3, ErrorKind.MISPLACED_MODIFIER, "private", "const"),
		error(5, ErrorKind.MISPLACED_MODIFIER, "open", "val"),
		error(5, ErrorKind.TOP_LEVEL_VARIABLE, "q"),
		error(5, ErrorKind.TOP_LEVEL_VARIABLE, "o"),
	)

	@Test
	fun `プリミティブ型の値のメンバーへの代入には、まだ対応していない`() = assertErrors(
		"val r = 1\n\$ r.x = 1\n\$ ++r.x",
		error(2, ErrorKind.UNSUPPORTED_SYNTAX, "."), error(3, ErrorKind.UNSUPPORTED_SYNTAX, "."),
	)

	@Test
	fun `存在しない型名を、書かれた行のエラーにする`() {
		assertErrors(
			"val a: Player = 1\nval b: none = 1\nvar c: a.b.Player\nconst D: unknown = 1\nfun f(\n    x: First,\n    y: Second? = 1\n) -> int, Third:\n    val z: Fourth\n    return 1, 2",
			error(1, ErrorKind.UNKNOWN_CLASS, "Player"),
			error(2, ErrorKind.UNKNOWN_CLASS, "none"),
			error(3, ErrorKind.UNKNOWN_CLASS, "a.b.Player"),
			error(4, ErrorKind.UNKNOWN_CLASS, "unknown"),
			error(6, ErrorKind.UNKNOWN_CLASS, "First"),
			error(7, ErrorKind.UNKNOWN_CLASS, "Second"),
			error(8, ErrorKind.UNKNOWN_CLASS, "Third"),
			error(9, ErrorKind.UNKNOWN_CLASS, "Fourth"),
		)
		assertErrors("val a: if = 1", error(1, ErrorKind.UNEXPECTED_TOKEN, "if"))
		assertErrors("val a: b. = 1", error(1, ErrorKind.UNEXPECTED_TOKEN, "."))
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
			"val x: Player = 1" to error(1, ErrorKind.UNKNOWN_CLASS, "Player"),
			"const x: Player = 1" to error(1, ErrorKind.UNKNOWN_CLASS, "Player"),
			"val x: int? = 1" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "?"),
			"val _, x = f()" to error(1, ErrorKind.UNKNOWN_FUNCTION, "f"),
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
		for (declaration in listOf("var x = 1 2", "val x: int 1", "val x")) {
			assertEquals(1, compileErrors("$declaration\n\$ x = \"a\"\n\$ x = 1").size, declaration)
		}
	}

	@Test
	fun `複数の値を受け取る変数も、名前の重なりと宣言の位置を調べる`() {
		val function = "fun f(a: int) -> int, string:\n    return a, \"a\"\n"
		assertErrors(
			function + """
			val x, x = f(1)
			val y = 1
			val y, z = f(1)
			${'$'} print(z + x)
			val a, b = f(a)
			if true:
			    val c, y = f(1)
			    val d, _ = f(1)
			${'$'} print(d)
			${'$'} print(_)
			const E = 1
			val E, g = f(1)
			val h, _ = f(1)
			${'$'} h = 2
			val s: int
			val i, j = f(s)
			""".trimIndent(),
			error(3, ErrorKind.DUPLICATE_VARIABLE, "x"),
			error(5, ErrorKind.DUPLICATE_VARIABLE, "y"),
			error(7, ErrorKind.UNKNOWN_VARIABLE, "a"),
			error(9, ErrorKind.DUPLICATE_VARIABLE, "y"),
			error(11, ErrorKind.UNKNOWN_VARIABLE, "d"),
			error(12, ErrorKind.INVALID_NAME, "_"),
			error(14, ErrorKind.DUPLICATE_VARIABLE, "E"),
			error(16, ErrorKind.READ_ONLY_VARIABLE, "h"),
			error(18, ErrorKind.UNASSIGNED_VARIABLE, "s"),
		)
	}

	@Test
	fun `変数の数と値の数が違うと、宣言の行のエラーにする`() {
		val functions = "fun f() -> int, int, int:\n    return 1, 2, 3\nfun g() -> int:\n    return 1\nfun h():\n    pass\n"
		val declarations = mapOf(
			"val x, y = f()" to error(7, ErrorKind.WRONG_VARIABLE_COUNT, "3", "2"),
			"var x, _, y, _ = f()" to error(7, ErrorKind.WRONG_VARIABLE_COUNT, "3", "4"),
			"val x, y = g()" to error(7, ErrorKind.WRONG_VARIABLE_COUNT, "1", "2"),
			"val x, y = 1" to error(7, ErrorKind.WRONG_VARIABLE_COUNT, "1", "2"),
			"val x, y = h()" to error(7, ErrorKind.NO_RETURN_VALUE),
			"val x, y = print(1)" to error(7, ErrorKind.NO_RETURN_VALUE),
			"val x, y = missing()" to error(7, ErrorKind.UNKNOWN_FUNCTION, "missing"),
			"val x, y = f(1)" to error(7, ErrorKind.TOO_MANY_ARGUMENTS, "f", "0", "1"),
		)
		for ((declaration, expected) in declarations) {
			assertErrors("$functions$declaration\nval s: string = x\nval b: bool = y\n\$ x = \"a\"", expected)
		}
	}

	@Test
	fun `複数の値の受け取りとして読めない行をエラーにする`() {
		val errors = mapOf(
			"val x, = f()" to error(1, ErrorKind.UNEXPECTED_TOKEN, "="),
			"val x, y" to error(1, ErrorKind.UNEXPECTED_END),
			"val x, y =" to error(1, ErrorKind.UNEXPECTED_END),
			"val x, y: int = f()" to error(1, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"val x: int, y = f()" to error(1, ErrorKind.UNEXPECTED_TOKEN, ","),
			"val x: int, y: int = f()" to error(1, ErrorKind.UNEXPECTED_TOKEN, ","),
			"val x, 1, y = f()" to error(1, ErrorKind.UNEXPECTED_TOKEN, "1"),
			"val x, if = f()" to error(1, ErrorKind.INVALID_NAME, "if"),
			"val x, y += f()" to error(1, ErrorKind.UNEXPECTED_TOKEN, "+="),
			"val x, y = 1, 2" to error(1, ErrorKind.UNEXPECTED_TOKEN, ","),
			"const x, y = f()" to error(1, ErrorKind.UNEXPECTED_TOKEN, ","),
			"val _ = 1" to error(1, ErrorKind.INVALID_NAME, "_"),
		)
		for ((source, expected) in errors) {
			val use = if ("x" in source && "y" in source && "1, y" !in source) "\n\$ print(x + y)" else ""
			assertErrors(source + use, expected)
		}
		assertErrors("var x = 1\nvar y = 1\n\$ x, y = f()", error(3, ErrorKind.UNSUPPORTED_SYNTAX, ","))
		assertErrors("var x = 1\n\$ x, 1", error(2, ErrorKind.UNEXPECTED_TOKEN, ","))
	}

	@Test
	fun `初期値の無い変数を宣言し、後から値を入れる`() {
		val values = mapOf(
			"bool" to "true", "char" to "'a'", "byte" to "1b", "short" to "2s", "int" to "3", "long" to "4l",
			"float" to "0.5", "double" to "0.25d", "string" to "\"text\"",
		)
		val declarations = values.keys.joinToString("\n") { "val val_$it: $it\nvar var_$it: $it // コメント" }
		val assignments = values.entries.joinToString("\n") { (type, value) -> "\$ val_$type = $value\n\$ var_$type = val_$type" }

		assertEquals(
			listOf("true", "a", "1", "2", "3", "4", "0.5", "0.25", "text"),
			print("$declarations\n$assignments\n" + values.keys.joinToString("\n") { "\$ print(var_$it)" }),
		)
		// 宣言に書いた型の値として読む。
		assertEquals(listOf("0.1"), print("val x: double\n\$ x = 0.1\n\$ print(x)"))
		assertErrors("val x: int\n\$ x = \"a\"\n\$ print(x)", error(2, ErrorKind.TYPE_MISMATCH, "int", "string"))
	}

	@Test
	fun `値が入っていない変数の使用を、同じ道筋では最初の 1 か所だけエラーにする`() {
		val uses = listOf(
			"\$ print(x)", "say \$x", "say \${x + 1}", "val s = \"\$x\"", "val y = -x", "\$ x = x + 1", "\$ x += 1", "\$ x++", "\$ --x",
			"\$ x += (x = 1)", "\$ print(x + (x = 1))", "\$ run(\"say \$x\")", "if x == 1:\n    pass", "while x == 1:\n    pass",
			"when x:\n    case 1:\n        pass",
			"\$ print((double) x)", "\$ runOrThrow(\"\$x\")",
		)
		for (kind in listOf("var", "val")) {
			for (use in uses) {
				assertErrors("$kind x: int\n$use\n\$ print(x)", error(2, ErrorKind.UNASSIGNED_VARIABLE, "x"))
			}
		}
		for (use in listOf("when 1:\n    case x, 2:\n        pass", "val y = when 1:\n    case x -> 1\n    else -> 2")) {
			assertErrors("var x: int\n$use\n\$ print(x)", error(3, ErrorKind.UNASSIGNED_VARIABLE, "x"))
		}
		assertErrors("var x: int\n\$ print(true ? x : 1)", error(2, ErrorKind.UNASSIGNED_VARIABLE, "x"))
		assertErrors(
			"var x: int\nvar y: int\n\$ print(1 +\nx)\n\$ x = y",
			error(4, ErrorKind.UNASSIGNED_VARIABLE, "x"),
			error(5, ErrorKind.UNASSIGNED_VARIABLE, "y"),
		)
	}

	@Test
	fun `すべての分岐で値を入れた変数だけを、分岐の後で使える`() {
		val assigned = listOf(
			"if c:\n    \$ x = 1\nelse:\n    \$ x = 2",
			"if c:\n    \$ x = 1\nelif !c:\n    \$ x = 2\nelse:\n    \$ x = 3",
			"when i:\n    case 1:\n        \$ x = 1\n    else:\n        \$ x = 2",
			"\$ c ? (x = 1) : (x = 2)",
			"val y = when i:\n    case 1 -> x = 1\n    else -> x = 2",
			"val y = (x = 1) == 1 && c",
			"if (x = 1) == 2:\n    pass",
			"while (x = 1) == 2:\n    pass",
			"when (x = 1):\n    case 5:\n        pass",
			// 最初の `case` の最初の値は、必ず計算する。
			"when 1:\n    case (x = 1), 2:\n        pass",
		)
		val unassigned = listOf(
			"if c:\n    \$ x = 1",
			"if c:\n    pass\nelse:\n    \$ x = 1",
			"if c:\n    \$ x = 1\nelif !c:\n    pass\nelse:\n    \$ x = 3",
			"if c:\n    \$ x = 1\nelif !c:\n    \$ x = 2",
			"when i:\n    case 1:\n        \$ x = 1",
			"when i:\n    case 1:\n        \$ x = 1\n    else:\n        pass",
			"when i:\n    case 2, (x = 1):\n        pass",
			"\$ c ? (x = 1) : 2",
			"\$ c && (x = 1) == 1",
			"\$ c || (x = 1) == 1",
			"while c:\n    \$ x = 1\n    break",
		)
		for (source in assigned) {
			assertEquals(1, print("val c = true\nval i = 1\nvar x: int\n$source\n\$ print(x)").size, source)
		}
		for (source in unassigned) {
			val start = "val c = true\nval i = 1\nvar x: int\n$source"
			assertErrors("$start\n\$ print(x)", error(start.lines().size + 1, ErrorKind.UNASSIGNED_VARIABLE, "x"))
		}
		// 分岐の中では、その分岐までに入れた値を使える。
		assertEquals(
			listOf("1", "2", "3"),
			print(
				"val c = true\nvar x: int\nvar y: int\nif (x = 1) == 1 && c:\n    \$ print(x)\n" +
					"when 2:\n    case (y = 2):\n        \$ print(y)\n\$ print((y = 3) == 3 ? y : 0)",
			),
		)
	}

	@Test
	fun `書かれた順に値を入れて使う`() {
		assertEquals(
			listOf("3", "2", "5.0", "4"),
			print(
				"var x: int\n\$ print(1 + (x = 2))\n\$ print(x)\nvar f: float\n\$ print(((f = 2.0) == 2.0 ? 3 : 1) + f)\n" +
					"var y: int\nwhen (y = 4) == 4 ? 1 : 2:\n    case y - 3:\n        \$ print(y)",
			),
		)
		assertErrors(
			"var f: float\n\$ print((f == 2.0 ? 3 : 1) + (f = 2.0))\nvar x: int\nwhen x == 1 ? 1 : 2:\n    case (x = 1):\n        pass",
			error(2, ErrorKind.UNASSIGNED_VARIABLE, "f"),
			error(4, ErrorKind.UNASSIGNED_VARIABLE, "x"),
		)
	}

	@Test
	fun `ループの後では、抜けるどの道筋でも値が入る変数だけを使える`() {
		val start = "val c = true\nvar x: int\n"
		val assigned = listOf(
			"while true:\n    \$ x = 1\n    break",
			"while (true):\n    if c:\n        \$ x = 1\n        break\n    pass",
			"const LOOP = 1 == 1\nwhile LOOP:\n    if c:\n        \$ x = 1\n        break\n    else:\n        continue",
			"while@a true:\n    while true:\n        \$ x = 1\n        break@a",
			"while@a true:\n    while c:\n        \$ x = 1\n        break@a\n    \$ x = 2\n    break",
			"while true:\n    when 1:\n        case 1:\n            \$ x = 1\n        else:\n            continue\n    break",
			"if c:\n    \$ x = 1\nelse:\n    while true:\n        pass",
		)
		val unassigned = listOf(
			"while true:\n    if c:\n        break\n    \$ x = 1\n    break",
			"while c:\n    \$ x = 1",
			"while@a true:\n    while true:\n        if c:\n            break@a\n        \$ x = 1\n        break\n    break",
			"while@a (c ? c : c):\n    while true:\n        \$ x = 1\n        continue@a",
		)
		for (source in assigned) assertEquals(1, print("$start$source\n\$ print(x)").size, source)
		for (source in unassigned) {
			val line = "$start$source".lines().size + 1
			assertErrors("$start$source\n\$ print(x)", error(line, ErrorKind.UNASSIGNED_VARIABLE, "x"))
		}
		// 前の繰り返しで入れた値は、次の繰り返しの始めでは、入っているとは限らない。
		assertErrors(
			"${start}var i = 0\nwhile i++ < 2:\n    if i == 2:\n        \$ print(x)\n    \$ x = i",
			error(6, ErrorKind.UNASSIGNED_VARIABLE, "x"),
		)
	}

	@Test
	fun `到達しない場所での使用と代入は、エラーにしない`() {
		assertEquals(
			listOf("1"),
			print(
				"val c = true\nval x: int\nwhile c:\n    break\n    \$ print(x)\n    \$ x = 2\n    var y: int\n    while c:\n" +
					"        if c:\n            break\n        \$ y = 1\n    \$ print(y)\n\$ x = 1\n\$ print(x)",
			),
		)
		ScriptTestKit().load("var x: int\nwhile true:\n    pass\n\$ print(x)")
	}

	@Test
	fun `初期値の無い val には、値が入っていない場所で 1 回だけ代入できる`() {
		assertEquals(
			listOf("1", "2", "3"),
			print("val c = false\nval x: int\nif !c:\n    \$ x = 1\nelse:\n    \$ x = 2\n\$ print(x)\nval y: int\n\$ print((y = 2))\n" +
				"val z: int\n\$ c ? (z = 1) : (z = 3)\n\$ print(z)"),
		)

		val second = mapOf(
			"\$ x = 1\n\$ x = 2" to 4,
			"\$ x = 1\n\$ x += 2" to 4,
			"\$ x = 1\n\$ x++" to 4,
			"\$ print((x = 1) + (x = 2))" to 3,
			"if c:\n    \$ x = 1\n\$ x = 2" to 5,
			"\$ c && (x = 1) == 1\n\$ x = 2" to 4,
			"when 1:\n    case (x = 1):\n        pass\n    case 2:\n        \$ x = 2" to 7,
			"while true:\n    if c:\n        \$ x = 1\n        break\n    break\n\$ x = 2" to 5,
			// ループの中の代入は、2 回実行される可能性がある。
			"while c:\n    \$ x = 1" to 4,
			"while true:\n    \$ x = 1\n    break" to 4,
			"while (x = 1) == 2:\n    pass" to 3,
			"while c:\n    while c:\n        say \${x = 1}" to 5,
			"while c:\n    val y: int\n    while c:\n        \$ x = 1\n    \$ y = 1" to 6,
		)
		for ((source, line) in second) {
			val errors = compileErrors("val c = true\nval x: int\n$source")
			assertEquals(error(line, ErrorKind.READ_ONLY_VARIABLE, "x"), errors.first(), source)
			assertEquals(if ("break\n\$" in source) 2 else 1, errors.size, source)
		}
	}

	@Test
	fun `ループの中で宣言した変数には、繰り返すたびに値を入れ直す`() {
		assertEquals(
			listOf("a1", "a2"),
			print("var i = 0\nwhile i++ < 2:\n    val x: string\n    \$ x = \"a\$i\"\n    \$ print(x)"),
		)
		assertErrors(
			"var i = 0\nwhile i++ < 2:\n    var x: string\n    if i == 1:\n        \$ x = \"a\"\n    \$ print(x)",
			error(6, ErrorKind.UNASSIGNED_VARIABLE, "x"),
		)
	}

	@Test
	fun `ほかの間違いで読み取れなかった代入や break から、値が入っていないエラーを追加しない`() {
		val sources = mapOf(
			"\$ x = 1 2" to 1,
			"say \${x = }" to 1,
			"if c:\n    \$ x = 1 2\nelse:\n    \$ x = 1" to 1,
			"if (x = 1) == :\n    pass" to 1,
			"if c:\n    \$ x = 1\nelif (x = 1:\n    pass\nelse:\n    \$ x = 1" to 1,
			"when 1:\n    case 1 2:\n        \$ x = 1\n    else:\n        \$ x = 1" to 1,
			"when 1:\n    \$ x = 1" to 1,
			"for a: (b)\n    \$ x = 1" to 1,
			"while true:\n    if c:\n        break 1\n    \$ x = 1\n    break" to 1,
			"if c:\n    \$ x = 1\npass 1\nelse:\n    \$ x = 2" to 2,
			"if c:\n        \$ x = 1\n    \$ x = 2\n\$ x = 3" to 1,
			"\$ print(1 + (x = 1 + true))" to 1,
			"\$ print(true + (x = 1))" to 1,
			"\$ print((x = 1), 1)" to 1,
			"\$ unknown((x = 1))" to 1,
			"\$ -((x = 1) == 1)" to 1,
			"\$ y = (x = 1)" to 1,
			"\$ c ? (x = 1) : ((x = 1) == 1)" to 1,
			"val y: bool = x = 1" to 1,
			"val y = (string) (x = 1)" to 1,
			"val y = z\n\$ print(y + (x = 1))" to 1,
			"const y = (x = 1)" to 1,
			"val x = 1" to 1,
			"if c:\n    val x = 1\nelse:\n    val x = 2" to 2,
		)
		for (kind in listOf("var", "val")) {
			for ((source, count) in sources) {
				val errors = compileErrors("val c = true\n$kind x: int\n$source\n\$ print(x)")
				assertEquals(count, errors.size, "$source\n$errors")
				assertEquals(emptyList(), errors.filter { it.kind == ErrorKind.UNASSIGNED_VARIABLE }, source)
			}
		}
		assertErrors(
			"var x: int\nwhile@a true:\n    if true:\n        break@b\n    else:\n        \$ x = 1\n    break\n\$ print(x)",
			error(4, ErrorKind.UNKNOWN_LABEL, "b"),
		)
	}

	@Test
	fun `ほかの間違いがあっても、値が入っていない変数の使用を報告する`() = assertErrors(
		"var x: int\n\$ print(1 + true)\nif 1:\n    \$ x = 1\n\$ print(x)\n\$ 1 +\nvar y: int\n\$ print(y)",
		error(2, ErrorKind.INVALID_OPERANDS, "+", "int", "bool"),
		error(3, ErrorKind.TYPE_MISMATCH, "bool", "int"),
		error(5, ErrorKind.UNASSIGNED_VARIABLE, "x"),
		error(6, ErrorKind.UNEXPECTED_END),
		error(8, ErrorKind.UNASSIGNED_VARIABLE, "y"),
	)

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
		error(8, ErrorKind.UNKNOWN_CLASS, "Player"),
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

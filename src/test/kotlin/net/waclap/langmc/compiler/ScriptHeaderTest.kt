// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.Mcvm

class ScriptHeaderTest {
	@Test
	fun `構文解析だけでは、コマンドを調べず、VM に登録しない`() {
		val checks = mutableListOf<String>()
		val kit = ScriptTestKit(
			commandExists = { checks += it; true },
			findCommandError = { checks += it; null },
		)

		val script = kit.compiler.parse(SourceFile(ScriptTestKit.CLASS_NAME, "Test.lmc", "val x = 1\nsay a\nsay §x".withDollars()))

		assertFalse(script.hasErrors)
		assertEquals(emptyList(), checks)
		assertNull(kit.vm.findClass(ScriptTestKit.CLASS_NAME))
		val project = SourceProject("lmc/test", isShared = true, listOf(script))
		assertEquals(mapOf("lmc/test" to emptyList()), kit.compile(project))
		assertEquals(listOf("say a", "say"), checks)
	}

	@Test
	fun `構文エラーと検査のエラーを合わせて、行番号の順に返す`() {
		val kit = ScriptTestKit()
		val source = "§ x\n§ 1 2\n§ y\n§ 3 4".withDollars()

		assertTrue(kit.compiler.parse(SourceFile(ScriptTestKit.CLASS_NAME, "Test.lmc", source)).hasErrors)
		assertEquals(
			listOf(
				error(1, ErrorKind.UNKNOWN_VARIABLE, "x"), error(2, ErrorKind.UNEXPECTED_TOKEN, "2"),
				error(3, ErrorKind.UNKNOWN_VARIABLE, "y"), error(4, ErrorKind.UNEXPECTED_TOKEN, "4"),
			),
			kit.compileErrors(source),
		)
	}

	@Test
	fun `外部のコマンドの行では、コマンドを調べない`() {
		val checks = mutableListOf<String>()
		val kit = ScriptTestKit(
			commandExists = { checks += "head: $it"; true },
			findCommandError = { checks += "command: $it"; null },
		)

		kit.load(
			"""
			const NAME = "othermod"
			val x = 1
			othermod
			othermod a b
			othermod §x
			*othermod a
			§NAME a §x
			othermod2 a
			othermod:a §x
			say othermod
			""".trimIndent().withDollars(),
			externalCommands = setOf("othermod", "unused"),
		)
		kit.run()

		assertEquals(listOf("command: othermod2 a", "head: othermod:a", "command: say othermod"), checks)
		assertEquals(
			listOf(
				"othermod", "othermod a b", "othermod 1", "othermod a", "othermod a 1",
				"othermod2 a", "othermod:a 1", "say othermod",
			),
			kit.commands,
		)
	}

	@Test
	fun `外部のコマンドの行でも、埋め込んだ式は調べる`() {
		val source = "othermod §{1 + true} §x".withDollars()

		val errors = ScriptTestKit().compile(source, externalCommands = setOf("othermod"))

		assertEquals(
			listOf(error(1, ErrorKind.INVALID_OPERANDS, "+", "int", "bool"), error(1, ErrorKind.UNKNOWN_VARIABLE, "x")),
			errors,
		)
	}

	@Test
	fun `トップレベルの return の値を返し、値が無いときと最後まで進んだときは 1 を返す`() {
		val results = mapOf(
			"return 5" to 5,
			"return -2147483648" to Int.MIN_VALUE,
			"return 0" to 0,
			"return" to 1,
			"" to 1,
			"say a" to 1,
			"val x = 4\nreturn x * 2" to 8,
			"return run(\"return 7\")" to 7,
			"fun f() -> int:\n    return 3\nreturn f()" to 3,
			"if false:\n    return 2\nreturn 3" to 3,
			"if false:\n    return 2" to 1,
			"while true:\n    while true:\n        return 9" to 9,
			"when 2:\n    case 1:\n        return 5\n    case 2:\n        return" to 1,
		)

		for ((source, result) in results) {
			val kit = ScriptTestKit()
			kit.load(source)
			assertEquals(listOf(result, result), List(2) { kit.run() }, source)
		}
	}

	@Test
	fun `return の後の処理を実行しない`() {
		val kit = ScriptTestKit()
		kit.load("say a\nval x: int\nif test(\"return 1\"):\n    return\nelse:\n    § x = 1\nsay §x\nreturn 2".withDollars())

		assertEquals(1, kit.run())

		assertEquals(listOf("say a", "execute if return 1"), kit.commands)
	}

	@Test
	fun `トップレベルの return に、int として扱えない値と 2 つ以上の値を書くと、エラーにする`() {
		val pair = "fun pair() -> int, int:\n    return 1, 2\nfun none():\n    pass\n"
		val errors = mapOf(
			"return 5l" to listOf(error(1, ErrorKind.TYPE_MISMATCH, "int", "long")),
			"return 1.5" to listOf(error(1, ErrorKind.TYPE_MISMATCH, "int", "float")),
			"return \"a\"" to listOf(error(1, ErrorKind.TYPE_MISMATCH, "int", "string")),
			"return true" to listOf(error(1, ErrorKind.TYPE_MISMATCH, "int", "bool")),
			"return 3000000000" to listOf(error(1, ErrorKind.NUMBER_OUT_OF_RANGE, "3000000000", "int")),
			"say a\nreturn 1, 2" to listOf(error(2, ErrorKind.TOO_MANY_SCRIPT_RESULTS, "2")),
			"return 1l, x, \"a\"" to listOf(
				error(1, ErrorKind.TOO_MANY_SCRIPT_RESULTS, "3"), error(1, ErrorKind.UNKNOWN_VARIABLE, "x"),
			),
			"${pair}return pair()" to listOf(error(5, ErrorKind.MULTIPLE_RETURN_VALUES, "2")),
			"${pair}return none()" to listOf(error(5, ErrorKind.NO_RETURN_VALUE)),
		)

		for ((source, expected) in errors) assertEquals(expected, ScriptTestKit().compileErrors(source), source)
	}

	@Test
	fun `フォルダの構成と同じ package を、最初の処理より前に書ける`() {
		val sources = mapOf(
			"package net.waclap.sample\nsay a" to "net.waclap.sample.Hello",
			"\n# comment\n  # comment\n\npackage a // comment\n\nsay a" to "a.Hello",
			"package a /* b\n*/\nsay a" to "a.Hello",
			"package at.data._x1\nsay a" to "at.data._x1.args",
		)

		for ((source, className) in sources) {
			val kit = ScriptTestKit()
			assertEquals(emptyList(), kit.compile(SourceFile(className, "Test.lmc", source)), source)
			kit.vm.confirm()
			kit.vm.invokeStatic(className, "main()I")
			assertEquals(listOf("say a"), kit.commands, source)
		}
	}

	@Test
	fun `package がフォルダの構成と違うか、足りないか、余分なら、エラーにする`() {
		assertErrors("a.b.Hello", "\npackage a\nsay a", error(2, ErrorKind.PACKAGE_MISMATCH, "a.b"))
		assertErrors("a.b.Hello", "package a.b.Hello", error(1, ErrorKind.PACKAGE_MISMATCH, "a.b"))
		assertErrors("a.b.Hello", "package a.B", error(1, ErrorKind.PACKAGE_MISMATCH, "a.b"))
		assertErrors("Hello", "# a\npackage a\nsay a", error(2, ErrorKind.UNEXPECTED_PACKAGE))
		for (source in listOf("", "\n\nsay a")) assertErrors("a.b.Hello", source, error(1, ErrorKind.MISSING_PACKAGE, "a.b"))
		assertErrors("a.Hello", "§ x\n§ 1 2", error(1, ErrorKind.MISSING_PACKAGE, "a"), error(1, ErrorKind.UNKNOWN_VARIABLE, "x"), error(2, ErrorKind.UNEXPECTED_TOKEN, "2"))
	}

	@Test
	fun `package の位置の間違いと重複をエラーにする`() {
		for (first in listOf("say a", "val x = 1", "import a.B", "pass")) {
			val expected = listOf(error(1, ErrorKind.UNKNOWN_CLASS, "a.B")).filter { first.startsWith("import") }
			assertErrors("a.Hello", "$first\npackage a", *expected.toTypedArray(), error(2, ErrorKind.MISPLACED_HEADER, "package"))
		}
		assertErrors("a.Hello", "fun f():\n    pass\npackage a", error(3, ErrorKind.MISPLACED_HEADER, "package"))
		assertErrors("a.Hello", "if true:\n    package a", error(2, ErrorKind.MISPLACED_HEADER, "package"))
		assertErrors("a.Hello", "package a\npackage a", error(2, ErrorKind.DUPLICATE_HEADER, "package"))
		assertErrors("a.Hello", "package a\nsay a\npackage b\npackage a", error(3, ErrorKind.DUPLICATE_HEADER, "package"), error(4, ErrorKind.DUPLICATE_HEADER, "package"))
		assertErrors("a.Hello", "say a\npackage b", error(2, ErrorKind.MISPLACED_HEADER, "package"), error(2, ErrorKind.PACKAGE_MISMATCH, "a"))
	}

	@Test
	fun `package の構文の間違いを、内容のエラーを追加せずに報告する`() {
		assertErrors("a.Hello", "package\nsay a", error(1, ErrorKind.UNEXPECTED_END))
		assertErrors("a.Hello", "package a.", error(1, ErrorKind.UNEXPECTED_END))
		assertErrors("a.Hello", "package a-b", error(1, ErrorKind.UNEXPECTED_TOKEN, "-"))
		assertErrors("a.Hello", "package a b", error(1, ErrorKind.UNEXPECTED_TOKEN, "b"))
		assertErrors("a.Hello", "package \"a\"\n§ x", error(1, ErrorKind.UNEXPECTED_TOKEN, "\"a\""), error(2, ErrorKind.UNKNOWN_VARIABLE, "x"))
	}

	@Test
	fun `名前の規則に合わないクラス名とフォルダ名をエラーにする`() {
		for (name in listOf("my-script", "1st", "if", "_", "こんにちは", "a b", "")) {
			assertErrors(name, "say a", error(1, ErrorKind.INVALID_SCRIPT_NAME, name))
			assertErrors("a.$name", "package b", error(1, ErrorKind.INVALID_SCRIPT_NAME, name), error(1, ErrorKind.PACKAGE_MISMATCH, "a"))
			assertErrors("a.$name.Hello", "say a", error(1, ErrorKind.INVALID_SCRIPT_NAME, name))
		}
		assertErrors("my-pack.1st", "", error(1, ErrorKind.INVALID_SCRIPT_NAME, "my-pack"), error(1, ErrorKind.INVALID_SCRIPT_NAME, "1st"))
	}

	@Test
	fun `6 つの型の引数を受け取り、トップレベルのコードで使う`() {
		val kit = ScriptTestKit()
		kit.load(
			"""
			# 引数
			args: (
			    a: string, b: int, // 2 つ
			    c: long, d: float, e: double, f: bool
			)
			say §a §b §c §d §e §f
			if f:
			    § print("§a§{b + 1}")
			return b
			""".trimIndent().withDollars(),
		)

		assertEquals(-3, kit.run("x y", -3, 1L shl 40, 1.5f, 0.1, true))
		assertEquals(0, kit.run("", 0, 0L, 0f, 0.0, false))

		assertEquals(listOf("say x y -3 1099511627776 1.5 0.1 true", "say  0 0 0.0 0.0 false"), kit.commands)
		assertEquals(listOf("x y-2"), kit.printed)
	}

	@Test
	fun `package と import の後に args を書ける`() {
		val kit = ScriptTestKit()
		val source = "# a\npackage a\n\n# b\nargs: (x: int)\nsay §x".withDollars()
		assertEquals(emptyList(), kit.compile(SourceFile("a.Hello", "Test.lmc", source)))

		assertErrors("a.Hello", "package a\nimport b.*\nimport b.C\nargs: (x: int)\n§ x", error(2, ErrorKind.UNKNOWN_PACKAGE, "b"), error(3, ErrorKind.UNKNOWN_PACKAGE, "b"))
		ScriptTestKit().load("args: ()\nsay a")
	}

	@Test
	fun `構文解析の結果から、引数の名前、型、デフォルト値の有無を取り出す`() {
		fun parameters(source: String) = ScriptTestKit().compiler
			.parse(SourceFile("Hello", "Test.lmc", source))
			.parameters.map { Triple(it.name, it.type, it.hasDefault) }

		assertEquals(
			listOf(Triple("name", Type.STRING, false), Triple("size", Type.INT, true), Triple("on", Type.BOOL, true)),
			parameters("args: (name: string, size: int = 1, on: bool = true)\n§ x\n§ 1 2"),
		)
		for (source in listOf("", "args: ()", "args: (a: int", "args: (a: int, b: char)", "say a\nargs: (a: int)")) {
			assertEquals(emptyList(), parameters(source), source)
		}
	}

	@Test
	fun `args に使えない型をエラーにし、残りの引数も調べる`() {
		for (type in listOf("char", "byte", "short", "Entity", "Vec3", "Entity[]", "int[]", "int?", "string[][]", "List<int>", "lmc.mc.Entity", "lmc.mc.Entity[]")) {
			assertErrors("Hello", "args: (a: $type, b: int)\n§ a + b\nfun f():\n    § a", error(1, ErrorKind.UNSUPPORTED_ARGS_TYPE, type))
		}
		assertErrors(
			"Hello", "args: (\n    a: char = 'x',\n    b: int,\n    c: Entity\n)",
			error(2, ErrorKind.UNSUPPORTED_ARGS_TYPE, "char"), error(4, ErrorKind.UNSUPPORTED_ARGS_TYPE, "Entity"),
		)
	}

	@Test
	fun `args の位置の間違いと重複をエラーにし、引数を使う行にはエラーを追加しない`() {
		assertErrors("Hello", "say a\nargs: (x: int)\n§ x + 1", error(2, ErrorKind.MISPLACED_HEADER, "args"))
		assertErrors("Hello", "fun f():\n    § x\nargs: (x: int)", error(3, ErrorKind.MISPLACED_HEADER, "args"))
		assertErrors("Hello", "if true:\n    args: (x: int)\n    § x", error(2, ErrorKind.MISPLACED_HEADER, "args"))
		assertErrors("Hello", "say a\nimport a.B\nargs: (x: int)", error(2, ErrorKind.MISPLACED_HEADER, "import"), error(2, ErrorKind.UNKNOWN_PACKAGE, "a"), error(3, ErrorKind.MISPLACED_HEADER, "args"))
		assertErrors("Hello", "args: (x: int)\nargs: (y: int, x: string)\n§ x + y", error(2, ErrorKind.DUPLICATE_HEADER, "args"))
		assertErrors("Hello", "say a\nargs: (x: int)\nargs: (x: int)", error(2, ErrorKind.MISPLACED_HEADER, "args"), error(3, ErrorKind.DUPLICATE_HEADER, "args"))
		assertErrors("a.Hello", "args: (x: int)\npackage a", error(2, ErrorKind.MISPLACED_HEADER, "package"))
	}

	@Test
	fun `args の構文の間違いを、引数を使う行にエラーを追加せずに報告する`() {
		val errors = mapOf(
			"args(x: int)" to error(1, ErrorKind.UNEXPECTED_TOKEN, "("),
			"args: x: int" to error(1, ErrorKind.UNEXPECTED_TOKEN, "x"),
			"args: (x)" to error(1, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"args: (x: int,)" to error(1, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"args: (x: int) a" to error(1, ErrorKind.UNEXPECTED_TOKEN, "a"),
			"args: (x: 1)" to error(1, ErrorKind.UNEXPECTED_TOKEN, "1"),
			"args: (x: int" to error(1, ErrorKind.UNCLOSED_BRACKET, "("),
			"args:" to error(1, ErrorKind.UNEXPECTED_END),
			"args: (x: int, if: int)" to error(1, ErrorKind.INVALID_NAME, "if"),
		)
		for ((header, expected) in errors) {
			// 名前を読み取れない書き方では、引数を使わない。
			val use = if ("(" in header) "§ x + 1\n" else ""
			assertErrors("Hello", "$header\n$use§ 1 2", expected, error(if (use.isEmpty()) 2 else 3, ErrorKind.UNEXPECTED_TOKEN, "2"))
		}
	}

	@Test
	fun `args の引数の名前とデフォルト値に、fun の引数と同じ規則を適用する`() {
		assertErrors("Hello", "args: (x: int, x: string)\n§ x", error(1, ErrorKind.DUPLICATE_VARIABLE, "x"))
		assertErrors("Hello", "args: (x: int)\nval x = 1", error(2, ErrorKind.DUPLICATE_VARIABLE, "x"))
		assertErrors("Hello", "args: (x: int)\nconst x = 1", error(2, ErrorKind.DUPLICATE_VARIABLE, "x"))
		assertErrors("Hello", "args: (\nx: int = 1,\ny: int)", error(3, ErrorKind.MISSING_DEFAULT_VALUE, "y"))
		assertErrors("Hello", "args: (x: int = 1l,\ny: string = 2)", error(1, ErrorKind.TYPE_MISMATCH, "int", "long"), error(2, ErrorKind.TYPE_MISMATCH, "string", "int"))
		assertErrors("Hello", "args: (x: int, y: int = x)", error(1, ErrorKind.PARAMETER_IN_DEFAULT_VALUE, "x"))
		assertErrors("Hello", "args: (x: int = later)\nvar later = 1", error(1, ErrorKind.TOP_LEVEL_VARIABLE, "later"))
		ScriptTestKit().load("args: (x: int = LATER + f(), y: double = 1)\nconst LATER = 1\nfun f() -> int:\n    return LATER")
	}

	@Test
	fun `args の引数への代入と、fun の中での使用をエラーにする`() = assertErrors(
		"Hello",
		"args: (x: int)\n§ x = 1\n§ x++\nfun f():\n    § x\nfun g(x: int):\n    § x",
		error(2, ErrorKind.PARAMETER_ASSIGNMENT, "x"),
		error(3, ErrorKind.PARAMETER_ASSIGNMENT, "x"),
		error(5, ErrorKind.TOP_LEVEL_VARIABLE, "x"),
	)

	@Test
	fun `省略した引数にデフォルト値を使って実行する`() {
		val kit = ScriptTestKit()
		kit.load(
			"""
			args: (name: string, size: int = BASE * 2, wide: long = next(), rate: double = 1, on: bool = true)
			const BASE = 10
			fun next() -> long:
			    say next
			    return 5l
			say §name §size §wide §rate §on
			return size
			""".trimIndent().withDollars(),
		)

		assertEquals(20, kit.run("a"))
		assertEquals(3, kit.run("b", 3))
		assertEquals(3, kit.run("c", 3, 4L))
		assertEquals(3, kit.run("d", 3, 4L, 0.5))
		assertEquals(3, kit.run("e", 3, 4L, 0.5, false))

		assertEquals(
			listOf(
				"say next", "say a 20 5 1.0 true", "say next", "say b 3 5 1.0 true",
				"say c 3 4 1.0 true", "say d 3 4 0.5 true", "say e 3 4 0.5 false",
			),
			kit.commands,
		)
	}

	@Test
	fun `すべての引数を省略して実行し、デフォルト値の無い引数は省略できない`() {
		val kit = ScriptTestKit()
		kit.load("args: (a: string = \"x\", b: string = a())\nfun a() -> string:\n    return \"y\"\nsay §a§b".withDollars())
		assertEquals(List(3) { 1 }, listOf(kit.run(), kit.run("p"), kit.run("p", "q")))
		assertEquals(listOf("say xy", "say py", "say pq"), kit.commands)

		val required = ScriptTestKit()
		required.load("args: (a: int, b: int = 1)")
		assertEquals("MethodNotFoundException", required.runError().kind)
	}

	@Test
	fun `デフォルト値の計算中の例外を、その式の行番号で報告し、スタックに値を残さない`() {
		val kit = ScriptTestKit(vm = Mcvm.create(intStackSize = 4, longStackSize = 2, stringStackSize = 2))
		kit.load("args: (\n    a: string,\n    b: int = 1,\n    c: int =\n        1 / zero()\n)\nfun zero() -> int:\n    return 0\nsay §a§b§c".withDollars())
		val error = ScriptError("ArithmeticException", "division by zero", "Test.lmc", 5)

		repeat(10) {
			assertEquals(error, kit.runError("x"))
			assertEquals(error, kit.runError("x", 2))
		}

		assertEquals(1, kit.run("x", 2, 3))
		assertEquals(listOf("say x23"), kit.commands)
	}

	@Test
	fun `どれかの main が大きすぎるとき、エラーを 1 件だけ返す`() {
		val parameters = List(1_023) { "p$it: int" }.joinToString(", ")
		val tooLarge = error(1, ErrorKind.TOP_LEVEL_TOO_LARGE)
		assertErrors("Hello", "args: (a: int = 1, b: int = 2)\n" + "say a\n".repeat(11_000), tooLarge)
		assertErrors("Hello", "args: ($parameters, a: int = 1, b: int = 2)", tooLarge)
		assertErrors("Hello", "fun many($parameters, a: int, b: int) -> int:\n    return 1\n".let {
			"args: (a: int = many(${List(1_025) { "1" }.joinToString(", ")}), b: int = 2)\n$it"
		}, tooLarge)
	}

	private fun assertErrors(className: String, source: String, vararg expected: CompileError) =
		assertEquals(expected.toList(), ScriptTestKit().compileErrors(source.withDollars(), className), "$className: $source")

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
		assertEquals(CompileResult.Success, kit.compiler.compile(script))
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
			CompileResult.Failure(
				listOf(error(1, ErrorKind.INVALID_OPERANDS, "+", "int", "bool"), error(1, ErrorKind.UNKNOWN_VARIABLE, "x")),
			),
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
			assertEquals(CompileResult.Success, kit.compile(SourceFile(className, "Test.lmc", source)), source)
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
			val expected = listOf(error(1, ErrorKind.UNSUPPORTED_LINE, "import")).filter { first.startsWith("import") }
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

	private fun assertErrors(className: String, source: String, vararg expected: CompileError) =
		assertEquals(expected.toList(), ScriptTestKit().compileErrors(source.withDollars(), className), "$className: $source")

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())
}

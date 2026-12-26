// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class StandardFunctionTest {
	@Test
	fun `print とコマンドを、書いた順に実行する`() {
		val kit = ScriptTestKit()
		kit.load("\$ print(1)\nsay a\n\$ print( 2.0d )\n\$\tprint(true)")

		kit.run()

		assertEquals(listOf("1", "2.0", "true"), kit.printed)
		assertEquals(listOf("say a"), kit.commands)
	}

	@Test
	fun `print の引数の数が違うと、エラーにする`() {
		assertEquals(
			listOf(
				error(1, ErrorKind.MISSING_ARGUMENT, "print", "value"),
				error(2, ErrorKind.TOO_MANY_ARGUMENTS, "print", "1", "2"),
			),
			compileErrors("\$ print()\n\$ print(1, 2)"),
		)
	}

	@Test
	fun `値を返さない関数の呼び出しを、値として使えない`() {
		assertEquals(listOf(error(1, ErrorKind.NO_RETURN_VALUE)), compileErrors("\$ print(print(1))"))
	}

	@Test
	fun `run は、コマンドを実行して結果を返す`() {
		val kit = run(
			"""
			val x = 3
			§ print(run("return 5"))
			§ print(run("return §x") + 1)
			§ run("return -1")
			val wide: double = run("return " + "7")
			§ print(wide)
			§ print(run("return §{run("return 2") * 10}"))
			""",
		)

		assertEquals(listOf("5", "4", "7.0", "20"), kit.printed)
		assertEquals(
			listOf("return 5", "return 3", "return -1", "return 7", "return 2", "return 20"),
			kit.commands,
		)
	}

	@Test
	fun `run は、コマンドが失敗すると 0 を返し、実行できないときだけ警告を出す`() {
		val kit = run(
			"""
			§ print(run("fail"))
			§ print(1 +
			  run(
			    "invalid"
			  ))
			§ print(run("invalid §{run("invalid a")}"))
			""",
		)

		assertEquals(listOf("0", "1", "0"), kit.printed)
		assertEquals(
			listOf(
				Warning("Test.lmc", 3, "unknown command: invalid"),
				Warning("Test.lmc", 6, "unknown command: invalid a"),
				Warning("Test.lmc", 6, "unknown command: invalid 0"),
			),
			kit.warnings,
		)
	}

	@Test
	fun `test は、execute if の条件を調べ、結果が 0 か失敗なら false を返す`() {
		val kit = run(
			"""
			val x = 1
			§ print(test("block ~ ~-§x ~ stone"))
			§ print(test("return 5"))
			§ print(test("return -1"))
			§ print(test("return 0"))
			§ print(test("fail"))
			§ print(!test("invalid"))
			§ print(test("return 0") || test("entity @a") && true)
			""",
		)

		assertEquals(listOf("true", "true", "true", "false", "false", "true", "true"), kit.printed)
		assertEquals("execute if block ~ ~-1 ~ stone", kit.commands.first())
		assertEquals("execute if entity @a", kit.commands.last())
		assertEquals(listOf(Warning("Test.lmc", 7, "unknown command: execute if invalid")), kit.warnings)
	}

	@Test
	fun `runOrThrow は、結果を返し、コマンドが失敗すると CommandException で止まる`() {
		assertEquals(listOf("6"), run("§ print(1 + runOrThrow(\"return 5\"))").printed)

		for ((command, message) in COMMAND_FAILURES) {
			val kit = ScriptTestKit()
			kit.load("say first\n§ print(1 +\n  runOrThrow(\n\"$command\"))\nsay last".withDollars())

			assertEquals(ScriptError("CommandException", message, "Test.lmc", 3), kit.runError())
			assertEquals(listOf("say first", command), kit.commands)
			assertEquals(emptyList(), kit.warnings)
			assertEquals(emptyList(), kit.printed)
		}
	}

	@Test
	fun `式の途中でコマンドが失敗しても、先に計算した値を失わない`() {
		for (command in COMMAND_FAILURES.keys) {
			val kit = run(
				"""
				var i = 1
				var l = 5l
				var t = "t"
				§ print(7 - run("$command"))
				§ print(7l - (long) run("$command"))
				§ print(2.5 - run("$command"))
				§ print(2.5d - run("$command"))
				§ print("a" + "§{run("$command")}" + "§{test("$command")}")
				§ print("§i §l §t §{run("$command")} §i §l §t")
				§ print((100 + i++) * 10 - (int) (l * 2l - (long) run("$command")) + run("$command"))
				§ i += run("$command") + 3
				§ t += "b§{run("$command")}"
				§ print("§i §t")
				§ print(1 < 2 && 3l > (long) run("$command") && "0" == "§{run("$command")}")
				""",
			)

			assertEquals(
				listOf("7", "7", "2.5", "2.5", "a0false", "1 5 t 0 1 5 t", "1000", "5 tb0", "true"),
				kit.printed,
				command,
			)
		}
	}

	@Test
	fun `引数の式で起きた例外は、警告にせず、その行で止まる`() {
		for (function in listOf("run", "runOrThrow", "test")) {
			val kit = ScriptTestKit()
			kit.load("§ print($function(\n\"say §{1 / 0}\"))".withDollars())

			assertEquals(ScriptError("ArithmeticException", "division by zero", "Test.lmc", 2), kit.runError())
			assertEquals(emptyList(), kit.commands)
			assertEquals(emptyList(), kit.warnings)
		}
	}

	@Test
	fun `run と test が何度失敗しても、スタックに値を残さない`() {
		val kit = run("§ run(\"invalid\")\n§ test(\"fail\")\n§ 1l + (long) run(\"invalid\")\n".repeat(1100) + "say last")

		assertEquals("say last", kit.commands.last())
		assertEquals(2200, kit.warnings.size)
	}

	@Test
	fun `標準関数にも、引数の名前を指定して渡せる`() {
		val kit = run(
			"""
			§ print(value = 1)
			§ print(value = "a")
			§ print(run(command = "return 5"))
			§ print(runOrThrow(command = "return 6"))
			§ print(test(condition = "return 0"))
			""",
		)

		assertEquals(listOf("1", "a", "5", "6", "false"), kit.printed)
		assertEquals(listOf("return 5", "return 6", "execute if return 0"), kit.commands)
		assertEquals(
			listOf(
				error(1, ErrorKind.UNKNOWN_ARGUMENT, "print", "text"),
				error(2, ErrorKind.DUPLICATE_ARGUMENT, "run", "command"),
				error(3, ErrorKind.TYPE_MISMATCH, "string", "int"),
				error(4, ErrorKind.TOO_MANY_ARGUMENTS, "print", "1", "2"),
			),
			compileErrors(
				"\$ print(text = 1)\n\$ run(command = \"a\", command = \"b\")\n\$ test(condition = 1)\n\$ print(1, value = 2)",
			),
		)
	}

	@Test
	fun `コマンドの関数の引数の間違いをエラーにする`() {
		assertEquals(
			listOf(
				error(1, ErrorKind.TYPE_MISMATCH, "string", "int"),
				error(2, ErrorKind.TYPE_MISMATCH, "string", "char"),
				error(3, ErrorKind.TYPE_MISMATCH, "string", "bool"),
				error(4, ErrorKind.MISSING_ARGUMENT, "run", "command"),
				error(5, ErrorKind.TOO_MANY_ARGUMENTS, "runOrThrow", "1", "2"),
				error(6, ErrorKind.TOO_MANY_ARGUMENTS, "test", "1", "2"),
				error(7, ErrorKind.UNKNOWN_VARIABLE, "x"),
				error(8, ErrorKind.TYPE_MISMATCH, "string", "int"),
				error(9, ErrorKind.TYPE_MISMATCH, "int", "bool"),
				error(10, ErrorKind.NOT_CONSTANT),
				error(11, ErrorKind.NOT_CONSTANT),
				error(12, ErrorKind.NOT_CONSTANT),
			),
			compileErrors(
				"""
				§ run(1)
				§ runOrThrow('a')
				§ test(true)
				§ run()
				§ runOrThrow("a", "b")
				§ test(1, 2)
				§ run(x)
				val a: string = run("a")
				val b: int = test("a")
				const C = run("a")
				const D = 1 + runOrThrow("a")
				const E = test("a")
				""".trimIndent().withDollars(),
			),
		)
	}

	private fun run(source: String): ScriptTestKit = ScriptTestKit().apply {
		load(source.trimIndent().withDollars())
		run()
	}

	private fun compileErrors(source: String): List<CompileError> = ScriptTestKit().compileErrors(source)

	private fun error(line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("Test.lmc", line, kind, args.toList())
}

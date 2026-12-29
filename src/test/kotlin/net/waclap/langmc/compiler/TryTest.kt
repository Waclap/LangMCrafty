// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmInstructionLimitException
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.model.FrameImage

/** `throw` と `try` 文。 */
class TryTest : ClassTestKit() {
	private val gameError = "a.GameError" to """
		package a
		class open:
		    L extends Exception
		    val code: int
		    constructor(message: string, code: int = 0):
		        § super(message)
		        § this.code = code
	"""

	private val childError = "a.ChildError" to """
		package a
		class:
		    L extends GameError
		    constructor():
		        § super("child", 7)
	"""

	// throw

	@Test
	fun `throw で実行を止め、throw の行を発生位置にする`() {
		assertStops("say a\nthrow new Exception(\"b\")\nsay c", ScriptError("Exception", "b", "lmc/p/Test.lmc", 2), "say a")
		// 例外を作った行ではなく、投げた行になる。
		assertStops(
			"val e = new CommandException(\"a\")\nsay a\nthrow e",
			ScriptError("CommandException", "a", "lmc/p/Test.lmc", 3),
			"say a",
		)
		assertStops(
			"val a = 1\nthrow when a:\n    case 1 -> new Exception(\"one\")\n    else -> new ArithmeticException(\"other\")",
			ScriptError("Exception", "one", "lmc/p/Test.lmc", 2),
		)
		assertStops(
			"""
				fun check(count: int):
				    if count > 1:
				        throw new Exception("too many: §{count}")
				    say §count
				§ check(1)
				§ check(2)
				§ check(3)
			""",
			ScriptError("Exception", "too many: 2", "lmc/p/Test.lmc", 3),
			"say 1",
		)
	}

	@Test
	fun `throw で終わる関数は、戻り値の漏れにならない`() {
		assertStops(
			"""
				fun fail(message: string) -> int:
				    throw new Exception(message)
				fun sign(value: int) -> string, int:
				    if value > 0:
				        return "plus", 1
				    elif value < 0:
				        return "minus", -1
				    else:
				        throw new Exception("zero")
				val name, number = sign(-5)
				say §name §number
				§ fail("end")
			""",
			ScriptError("Exception", "end", "lmc/p/Test.lmc", 2),
			"say minus -1",
		)
		assertErrors(
			"fun f(a: bool) -> int:\n    if a:\n        throw new Exception()\n§ f(true)",
			error(1, ErrorKind.MISSING_RETURN, "f"),
		)
	}

	@Test
	fun `throw の後は、変数への代入と null の確認を、return と同じように扱う`() {
		assertCommands(
			"""
				fun describe(error: Exception?, count: int) -> string:
				    if error == null:
				        throw new Exception()
				    val text: string
				    if count > 0:
				        § text = "many"
				    else:
				        throw error
				    return "§{error.message} §text"
				say §{describe(new Exception("a"), 1)}
			""",
			"say a many",
		)
		assertErrors(
			"""
				val error: Exception? = null
				val text: string
				if error == null:
				    say a
				    § text = "a"
				else:
				    throw error
				say §text
				say §{error.message}
			""",
			error(9, ErrorKind.NULLABLE_VALUE, "lmc.lang.Exception?"),
		)
	}

	@Test
	fun `コンストラクターを throw で抜けるときは、フィールドの代入漏れを報告しない`() = assertStops(
		"§ new a.Positive(1)\nsay a\n§ new a.Positive(-1)",
		ScriptError("Exception", "negative", "lmc/p/a/Positive.lmc", 6),
		"say a",
		others = arrayOf(
			"a.Positive" to """
				package a
				class:
				    val value: int
				    constructor(value: int):
				        if value < 0:
				            throw new Exception("negative")
				        § this.value = value
			""",
		),
	)

	@Test
	fun `例外ではない値と nullable 型の値を throw すると、エラーになる`() {
		assertErrors(
			"""
				val error: Exception? = new Exception()
				throw "a"
				throw 1
				throw new Object()
				throw error
				throw null
			""",
			error(2, ErrorKind.TYPE_MISMATCH, "lmc.lang.Exception", "string"),
			error(3, ErrorKind.TYPE_MISMATCH, "lmc.lang.Exception", "int"),
			error(4, ErrorKind.TYPE_MISMATCH, "lmc.lang.Exception", "lmc.lang.Object"),
			error(5, ErrorKind.TYPE_MISMATCH, "lmc.lang.Exception", "lmc.lang.Exception?"),
			error(6, ErrorKind.TYPE_MISMATCH, "lmc.lang.Exception", "null"),
		)
		assertErrors("throw x\nthrow", error(1, ErrorKind.UNKNOWN_VARIABLE, "x"), error(2, ErrorKind.UNEXPECTED_END))
		assertErrors("throw new Exception() 1", error(1, ErrorKind.UNEXPECTED_TOKEN, "1"))
	}

	@Test
	fun `throw の値の中の間違いも報告する`() = assertErrors(
		"val text: string\nthrow new Exception(text)",
		error(2, ErrorKind.UNASSIGNED_VARIABLE, "text"),
	)

	// 構文

	@Test
	fun `catch も finally も無い try を報告する`() {
		assertErrors("try:\n    say a\nsay b", error(1, ErrorKind.TRY_WITHOUT_CATCH))
		assertErrors("try:\n    § y", error(1, ErrorKind.TRY_WITHOUT_CATCH), error(2, ErrorKind.UNKNOWN_VARIABLE, "y"))
		assertErrors(
			"try:\n    try:\n        say a\ncatch (e: Exception):\n    say b",
			error(2, ErrorKind.TRY_WITHOUT_CATCH),
		)
	}

	@Test
	fun `対応する try の無い catch と finally を、続きも含めて 1 回だけ報告する`() {
		assertErrors("say a\ncatch (e: Exception):\n    say §{e.message}", error(2, ErrorKind.CATCH_WITHOUT_TRY, "catch"))
		assertErrors("catch (e: int):\n    say a", error(1, ErrorKind.CATCH_WITHOUT_TRY, "catch"))
		assertErrors("finally:\n    § y", error(1, ErrorKind.CATCH_WITHOUT_TRY, "finally"), error(2, ErrorKind.UNKNOWN_VARIABLE, "y"))
		assertErrors(
			"catch (e):\n    say §{e.message}\ncatch (f: Exception):\n    say a\nfinally:\n    say b",
			error(1, ErrorKind.CATCH_WITHOUT_TRY, "catch"),
		)
		assertErrors(
			"try:\n    say a\ncatch (e: Exception):\n    say b\nsay c\ncatch (e: Exception):\n    say d",
			error(6, ErrorKind.CATCH_WITHOUT_TRY, "catch"),
		)
	}

	@Test
	fun `finally の後の catch と、2 つ目の finally を報告する`() {
		assertErrors(
			"try:\n    say a\nfinally:\n    say b\ncatch (e: Exception):\n    say §{e.message}\n    § y",
			error(5, ErrorKind.CATCH_AFTER_FINALLY, "catch"), error(7, ErrorKind.UNKNOWN_VARIABLE, "y"),
		)
		assertErrors(
			"try:\n    say a\ncatch (e: Exception):\n    say b\nfinally:\n    say c\ncatch (e: Exception):\n    say d",
			error(7, ErrorKind.CATCH_AFTER_FINALLY, "catch"),
		)
		assertErrors(
			"try:\n    say a\nfinally:\n    val a = 1\nfinally:\n    val a = 1\n    § y",
			error(5, ErrorKind.CATCH_AFTER_FINALLY, "finally"), error(7, ErrorKind.UNKNOWN_VARIABLE, "y"),
		)
	}

	@Test
	fun `try と catch と finally の中の間違いを、それぞれ報告する`() = assertErrors(
		"try:\n    § x\ncatch (e: Exception):\n    § y\nfinally:\n    § z",
		error(2, ErrorKind.UNKNOWN_VARIABLE, "x"),
		error(4, ErrorKind.UNKNOWN_VARIABLE, "y"),
		error(6, ErrorKind.UNKNOWN_VARIABLE, "z"),
	)

	@Test
	fun `try と catch の行の間違いを 1 件だけ報告し、ブロックの中も調べる`() {
		val tries = mapOf(
			"try" to error(1, ErrorKind.MISSING_BLOCK_COLON),
			"try a:" to error(1, ErrorKind.UNEXPECTED_TOKEN, "a"),
			"try: say a" to error(1, ErrorKind.BLOCK_ON_SAME_LINE),
		)
		for ((line, expected) in tries) {
			assertErrors("$line\n    § y\ncatch (e: Exception):\n    say b", expected, error(2, ErrorKind.UNKNOWN_VARIABLE, "y"))
		}

		val catches = mapOf(
			"catch" to error(3, ErrorKind.UNEXPECTED_END),
			"catch:" to error(3, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"catch ():" to error(3, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"catch (if: Exception):" to error(3, ErrorKind.INVALID_NAME, "if"),
		)
		for ((line, expected) in catches) {
			assertErrors("try:\n    say a\n$line\n    § y", expected, error(4, ErrorKind.UNKNOWN_VARIABLE, "y"))
		}

		// 行に間違いがあっても、名前はブロックの中で使える。
		val namedCatches = mapOf(
			"catch (e):" to error(3, ErrorKind.UNEXPECTED_TOKEN, ")"),
			"catch e: Exception:" to error(3, ErrorKind.UNEXPECTED_TOKEN, "e"),
			"catch (Exception e):" to error(3, ErrorKind.UNEXPECTED_TOKEN, "e"),
			"catch (e: Exception)" to error(3, ErrorKind.MISSING_BLOCK_COLON),
			"catch (e: Exception): say a" to error(3, ErrorKind.BLOCK_ON_SAME_LINE),
			"catch (e: Exception, f: Exception):" to error(3, ErrorKind.UNEXPECTED_TOKEN, ","),
			"catch (e: Exception[]):" to error(3, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			"catch (e: Missing):" to error(3, ErrorKind.UNKNOWN_CLASS, "Missing"),
		)
		for ((line, expected) in namedCatches) {
			assertErrors("try:\n    say a\n$line\n    say §{e.message}\n    § y", expected, error(5, ErrorKind.UNKNOWN_VARIABLE, "y"))
		}
	}

	@Test
	fun `try 文のインデントと中身の間違いから、関係のないエラーを出さない`() {
		fun empty(line: Int) = error(line, ErrorKind.EMPTY_BLOCK)
		assertErrors("try:\nsay a\ncatch (e: Exception):\n    say b", empty(1))
		assertErrors("try:\n    say a\ncatch (e: Exception):\nsay b\ncatch (e: Exception):\n    say c", empty(3))
		assertErrors("try:\ncatch (e: Exception):\n    say b", empty(1))
		assertErrors("try:\n    say a\n  catch (e: Exception):\n    say b", error(3, ErrorKind.INCONSISTENT_INDENT, "4", "2"))
		assertErrors(
			"when 1:\n    try:\n        say a\n    catch (e: Exception):\n        say b\n    case 1:\n        say c",
			error(2, ErrorKind.INVALID_WHEN_LINE),
		)
		assertErrors(
			"class:\n    try:\n        say a\n    catch (e: Exception):\n        say b\n    finally:\n        say c",
			error(2, ErrorKind.INVALID_CLASS_LINE),
		)
	}

	// catch

	@Test
	fun `最初に型の合う catch だけを実行し、try 文の次へ進む`() {
		val source = """
			fun check(kind: int):
			    try:
			        say try §kind
			        if kind == 1:
			            throw new ArithmeticException("a")
			        elif kind == 2:
			            throw new a.GameError("b", 5)
			        elif kind == 3:
			            throw new a.ChildError()
			        elif kind == 4:
			            throw new CommandException("c")
			        say completed
			    # コメント

			    catch (e: ArithmeticException):
			        say arithmetic §{e.message}
			    catch (e: a.GameError):
			        say game §{e.message} §{e.code}
			    catch (other: Exception):
			        say other §{other.message}
			    say next
			§ check(0)
			§ check(1)
			§ check(2)
			§ check(3)
			§ check(4)
		"""
		assertCommands(
			source,
			"say try 0", "say completed", "say next",
			"say try 1", "say arithmetic a", "say next",
			"say try 2", "say game b 5", "say next",
			"say try 3", "say game child 7", "say next",
			"say try 4", "say other c", "say next",
			others = arrayOf(gameError, childError),
		)
	}

	@Test
	fun `呼び出した関数の例外を捕まえ、それまでの変更を残す`() = assertCommands(
		"""
			var count = 0
			fun fail(depth: int) -> int:
			    say depth §depth
			    if depth == 0:
			        throw new Exception("deep")
			    return fail(depth - 1) + 1
			try:
			    § count = 5
			    § count += fail(2)
			    § count = 10
			catch (e: Exception):
			    say §{e.message} §count
			say §count
		""",
		"say depth 2", "say depth 1", "say depth 0", "say deep 5", "say 5",
	)

	@Test
	fun `合う catch が無ければ、外側の try か呼び出し元へ伝える`() {
		assertCommands(
			"""
				fun inner():
				    try:
				        try:
				            throw new a.GameError("x")
				        catch (e: a.ChildError):
				            say child
				        say skipped
				    catch (e: ArithmeticException):
				        say arithmetic
				    say skipped
				try:
				    § inner()
				    say skipped
				catch (e: a.GameError):
				    say outer §{e.message}
			""",
			"say outer x",
			others = arrayOf(gameError, childError),
		)
		assertStops(
			"say a\ntry:\n    throw new Exception(\"b\")\ncatch (e: ArithmeticException):\n    say c\nsay d",
			ScriptError("Exception", "b", "lmc/p/Test.lmc", 3),
			"say a",
		)
	}

	@Test
	fun `catch の中の例外を、同じ try 文では捕まえず、外側へ伝える`() {
		assertCommands(
			"""
				try:
				    try:
				        throw new ArithmeticException("first")
				    catch (e: ArithmeticException):
				        say §{e.message}
				        throw new CommandException("second")
				    catch (e: Exception):
				        say skipped
				catch (e: Exception):
				    say outer §{e.message}
			""",
			"say first", "say outer second",
		)
		assertCommands(
			"""
				try:
				    throw new Exception("first")
				catch (e: Exception):
				    try:
				        throw new Exception("second")
				    catch (f: Exception):
				        say §{e.message} §{f.message}
				    say §{e.message}
			""",
			"say first second", "say first",
		)
	}

	@Test
	fun `catch で受け取った例外を投げ直すと、同じインスタンスを、投げ直した行で伝える`() {
		assertCommands(
			"""
				val error = new Exception("a")
				try:
				    try:
				        throw error
				    catch (e: Exception):
				        say §{e === error}
				        throw e
				catch (e: Exception):
				    say §{e === error}
			""",
			"say true", "say true",
		)
		assertStops(
			"try:\n    throw new Exception(\"a\")\ncatch (e: Exception):\n    say b\n    throw e",
			ScriptError("Exception", "a", "lmc/p/Test.lmc", 5),
			"say b",
		)
	}

	@Test
	fun `外側へ伝わった例外では、try 文を何回通っても、最初に起きた行を発生位置にする`() {
		// 合わない catch、finally、その両方がある try 文と、ほかのファイルの関数を通る。
		val work = "a.Work" to """
			package a
			class:
			    fun static divide(n: int) -> int:
			        try:
			            say divide
			            return 1 / n
			        catch (e: CommandException):
			            say skipped
			        return 0
			    fun static start(n: int) -> int:
			        try:
			            return divide(n)
			        catch (e: ClassCastException):
			            say skipped
			        finally:
			            say run
			        return 0
		"""
		assertStops(
			"""
				import a.Work
				try:
				    try:
				        say §{Work.start(0)}
				    finally:
				        say inner
				catch (e: NullPointerException):
				    say skipped
			""",
			ScriptError("ArithmeticException", "division by zero", "lmc/p/a/Work.lmc", 6),
			"say divide", "say run", "say inner",
			others = arrayOf(work),
		)
	}

	@Test
	fun `投げ直す前に別の例外を捕まえても、最初に起きた行を発生位置にする`() {
		assertStops(
			"""
				fun fail():
				    try:
				        throw new Exception("other")
				    finally:
				        say fail
				try:
				    § 1 / 0
				finally:
				    try:
				        § fail()
				    catch (e: Exception):
				        say §{e.message}
				    try:
				        crash
				    catch (e: Exception):
				        say §{e.message}
			""",
			ScriptError("ArithmeticException", "division by zero", "lmc/p/Test.lmc", 7),
			"say fail", "say other", "crash", "say crashed",
		)
		// ループの中で繰り返しても、前の回の位置は残らない。
		assertStops(
			"""
				var i = 0
				while true:
				    § i++
				    try:
				        try:
				            if i < 3:
				                throw new CommandException("a")
				            § 1 / 0
				        finally:
				            say §i
				    catch (e: CommandException):
				        say §{e.message}
			""",
			ScriptError("ArithmeticException", "division by zero", "lmc/p/Test.lmc", 8),
			"say 1", "say a", "say 2", "say a", "say 3",
		)
	}

	@Test
	fun `catch と finally の中で起きた例外は、その行を発生位置にする`() {
		assertStops(
			"""
				try:
				    § 1 / 0
				catch (e: ArithmeticException):
				    say a
				    throw new Exception("b")
				finally:
				    say c
			""",
			ScriptError("Exception", "b", "lmc/p/Test.lmc", 5),
			"say a", "say c",
		)
		// スクリプトの `throw` で投げ直した行は、外側の try 文を通っても残る。
		assertStops(
			"""
				try:
				    try:
				        § 1 / 0
				    catch (e: Exception):
				        throw e
				finally:
				    say a
			""",
			ScriptError("ArithmeticException", "division by zero", "lmc/p/Test.lmc", 5),
			"say a",
		)
		assertStops(
			"""
				try:
				    § 1 / 0
				finally:
				    say a
				    throw new Exception("b")
			""",
			ScriptError("Exception", "b", "lmc/p/Test.lmc", 5),
			"say a",
		)
	}

	@Test
	fun `コマンドで起きた例外と深すぎる呼び出しも、try 文を通った後に、最初に起きた行を発生位置にする`() {
		assertStops(
			"try:\n    say a\n    crash\nfinally:\n    say b",
			ScriptError("ArithmeticException", "crashed", "lmc/p/Test.lmc", 3),
			"say a", "crash", "say b",
		)
		assertStops(
			"try:\n    § runOrThrow(\"fail\")\ncatch (e: ArithmeticException):\n    say a",
			ScriptError("CommandException", COMMAND_FAILURES.getValue("fail"), "lmc/p/Test.lmc", 2),
			"fail",
		)
		val kit = load("Test" to "fun f(n: int) -> int:\n    return f(n + 1) + 1\ntry:\n    § f(0)\nfinally:\n    say a")
		val error = kit.runError()
		assertEquals(listOf("StackOverflowException", "lmc/p/Test.lmc", 2), listOf(error.kind, error.path, error.line))
		assertEquals(listOf("say a"), kit.commands)
	}

	@Test
	fun `try と catch から return で戻る`() = assertManyRuns(
		"""
			fun find(n: int) -> int, string:
			    try:
			        if n % 2 == 0:
			            return n, "even"
			        throw new Exception("odd")
			    catch (e: Exception):
			        return -n, e.message
			var i = 0
			var sum = 0
			while i < 3000:
			    val value, _ = find(i)
			    § sum += value
			    § i++
			val a, b = find(3)
			val c, d = find(4)
			say §sum §a §b §c §d
		""",
		"say -1500 -3 odd 4 even",
	)

	@Test
	fun `ループの中で繰り返し捕まえ、中のループの break と continue も使える`() = assertManyRuns(
		"""
			var i = 0
			var caught = 0
			while i < 3000:
			    § i++
			    try:
			        var j = 0
			        while true:
			            § j++
			            if j == 1:
			                continue
			            break
			        if i % 3 == 0:
			            throw new Exception()
			    catch (e: Exception):
			        while true:
			            § caught++
			            break
			say §i §caught
		""",
		"say 3000 1000",
	)

	@Test
	fun `try の中でコマンドが失敗しても、例外にならずに次へ進む`() {
		val kit = load("Test" to "try:\n    fail\n    invalid\n    say a\n    § runOrThrow(\"fail\")\ncatch (e: CommandException):\n    say §{e.message}")

		kit.run()

		assertEquals(listOf("fail", "invalid", "say a", "fail", "say command failed: fail: nothing changed"), kit.commands)
		assertEquals(listOf(Warning("lmc/p/Test.lmc", 3, "unknown command: invalid")), kit.warnings)
	}

	@Test
	fun `try の中のコマンドで、コマンドの失敗ではない例外が起きると、捕まえる`() {
		for (line in listOf("crash", "crash §{1 + x}", "§ run(\"crash\")", "§ runOrThrow(\"crash\")", "say §{run(\"crash\")}")) {
			val command = if ("1 + x" in line) "crash 2" else "crash"
			assertCommands(
				"var x = 1\ntry:\n    say a\n    $line\n    say b\ncatch (e: ArithmeticException):\n    say §{e.message}\nsay c",
				"say a", command, "say crashed", "say c",
			)
		}
	}

	@Test
	fun `入れ子の try と catch の中のコマンドの例外を、囲んでいる try で捕まえる`() = assertCommands(
		"""
			try:
			    try:
			        crash 1
			    catch (e: CommandException):
			        say skipped
			    say skipped
			catch (e: Exception):
			    say outer §{e.message}
			try:
			    try:
			        throw new CommandException("inner")
			    catch (e: CommandException):
			        fail
			        say §{e.message}
			        crash 2
			        say skipped
			    catch (e: ArithmeticException):
			        say skipped
			catch (e: ArithmeticException):
			    say outer §{e.message}
			fail
			say end
		""",
		"crash 1", "say outer crashed", "fail", "say inner", "crash 2", "say outer crashed", "fail", "say end",
	)

	@Test
	fun `try の外のコマンドの例外は、その try では捕まえない`() {
		val attempt = "try:\n    say a\ncatch (e: Exception):\n    say caught"
		assertStops("$attempt\ncrash", ScriptError("ArithmeticException", "crashed", "lmc/p/Test.lmc", 5), "say a", "crash")
		assertStops(
			"try:\n    § runOrThrow(\"fail\")\ncatch (e: Exception):\n    say caught\n    crash",
			ScriptError("ArithmeticException", "crashed", "lmc/p/Test.lmc", 5),
			"fail", "say caught", "crash",
		)
	}

	@Test
	fun `命令数の上限による打ち切りは、捕まえられない`() {
		val kit = ScriptTestKit(vm = Mcvm.create(maxInstruction = 10_000))
		load("Test" to "try:\n    say a\n    while true:\n        pass\ncatch (e: Exception):\n    say b\nsay c", kit = kit)

		assertFailsWith<McvmInstructionLimitException> { kit.run() }

		assertEquals(listOf("say a"), kit.commands)
	}

	@Test
	fun `catch の変数は、そのブロックの中だけで使え、代入できない`() {
		assertErrors(
			"""
				val a = 1
				try:
				    § e
				catch (e: Exception):
				    § e = new Exception()
				    val e = 1
				catch (a: Exception):
				    pass
				§ e
			""",
			error(3, ErrorKind.UNKNOWN_VARIABLE, "e"),
			error(5, ErrorKind.PARAMETER_ASSIGNMENT, "e"),
			error(6, ErrorKind.DUPLICATE_VARIABLE, "e"),
			error(7, ErrorKind.UNREACHABLE_CATCH, "lmc.lang.Exception", "lmc.lang.Exception"),
			error(7, ErrorKind.DUPLICATE_VARIABLE, "a"),
			error(9, ErrorKind.UNKNOWN_VARIABLE, "e"),
		)
	}

	@Test
	fun `catch に書けない型を報告する`() = assertErrors(
		"""
			try:
			    say a
			catch (e: Object):
			    say b
			catch (e: int):
			    say b
			catch (e: string):
			    say b
			catch (e: ArithmeticException?):
			    say b
			catch (e: Exception):
			    say b
		""",
		error(3, ErrorKind.INVALID_CATCH_TYPE, "lmc.lang.Object"),
		error(5, ErrorKind.INVALID_CATCH_TYPE, "int"),
		error(7, ErrorKind.INVALID_CATCH_TYPE, "string"),
		error(9, ErrorKind.INVALID_CATCH_TYPE, "lmc.lang.ArithmeticException?"),
	)

	@Test
	fun `実行されることのない catch を報告する`() = assertErrors(
		"""
			try:
			    say a
			catch (e: a.GameError):
			    say b
			catch (e: a.ChildError):
			    say c
			catch (e: ArithmeticException):
			    say d
			catch (e: ArithmeticException):
			    say e
			catch (e: Exception):
			    say f
			catch (e: CommandException):
			    say g
		""",
		error(5, ErrorKind.UNREACHABLE_CATCH, "a.ChildError", "a.GameError"),
		error(9, ErrorKind.UNREACHABLE_CATCH, "lmc.lang.ArithmeticException", "lmc.lang.ArithmeticException"),
		error(13, ErrorKind.UNREACHABLE_CATCH, "lmc.lang.CommandException", "lmc.lang.Exception"),
		others = arrayOf(gameError, childError),
	)

	@Test
	fun `try と catch から break と continue で繰り返し抜けても、実行が続く`() = assertManyRuns(
		"""
			var i = 0
			var caught = 0
			var after = 0
			while@outer i < 3000:
			    § i++
			    while true:
			        try:
			            if i % 3 == 0:
			                continue@outer
			            elif i % 3 == 1:
			                break
			            throw new Exception()
			        catch (e: Exception):
			            § caught++
			            if i % 2 == 0:
			                continue@outer
			            break
			    § after++
			say §i §caught §after
		""",
		"say 3000 1000 1500",
	)

	@Test
	fun `入れ子の try を break と continue で抜けた後の例外を、囲んでいる try だけで捕まえる`() {
		for (jump in listOf("break", "continue", "break@outer", "continue@outer")) {
			assertCommands(
				"""
					var i = 0
					try:
					    while@outer i < 2:
					        § i++
					        try:
					            while i < 2:
					                § i++
					                try:
					                    try:
					                        say jump
					                        $jump
					                    catch (e: Exception):
					                        say wrong
					                catch (e: Exception):
					                    say wrong
					        catch (e: Exception):
					            say wrong
					    crash
					catch (e: Exception):
					    say outer §{e.message}
				""",
				"say jump", "crash", "say outer crashed",
			)
		}
		assertStops(
			"while true:\n    try:\n        break\n    catch (e: Exception):\n        say wrong\nthrow new Exception(\"a\")",
			ScriptError("Exception", "a", "lmc/p/Test.lmc", 6),
		)
	}

	// finally

	@Test
	fun `正常に終わったときも例外のときも、finally を 1 回だけ実行する`() = assertCommands(
		"""
			fun check(kind: int):
			    try:
			        say try §kind
			        if kind == 1:
			            throw new ArithmeticException("a")
			        elif kind == 2:
			            throw new CommandException("b")
			        elif kind == 3:
			            throw new Exception("c")
			        say completed
			    catch (e: ArithmeticException):
			        say caught §{e.message}
			    catch (e: CommandException):
			        throw new Exception("from catch")
			    finally:
			        say finally
			    say next
			var i = 0
			while i < 4:
			    try:
			        § check(i)
			    catch (e: Exception):
			        say outer §{e.message}
			    § i++
		""",
		"say try 0", "say completed", "say finally", "say next",
		"say try 1", "say caught a", "say finally", "say next",
		"say try 2", "say finally", "say outer from catch",
		"say try 3", "say finally", "say outer c",
	)

	@Test
	fun `catch の無い finally を実行してから、同じ例外を外側へ伝える`() {
		assertCommands(
			"""
				val error = new Exception("a")
				try:
				    try:
				        try:
				            throw error
				        finally:
				            say inner
				        say skipped
				    finally:
				        say outer
				    say skipped
				catch (e: Exception):
				    say §{e === error}
				try:
				    say b
				finally:
				    say c
			""",
			"say inner", "say outer", "say true", "say b", "say c",
		)
		assertStops(
			"say a\ntry:\n    throw new Exception(\"b\")\nfinally:\n    say c\nsay d",
			ScriptError("Exception", "b", "lmc/p/Test.lmc", 3),
			"say a", "say c",
		)
	}

	@Test
	fun `finally の中の例外を、それまでの例外の代わりに外側へ伝える`() = assertCommands(
		"""
			fun check(kind: int):
			    try:
			        if kind > 0:
			            throw new Exception("first")
			    catch (e: Exception):
			        if kind > 1:
			            throw new Exception("second")
			    finally:
			        say finally §kind
			        throw new Exception("last")
			var i = 0
			while i < 3:
			    try:
			        § check(i)
			    catch (e: Exception):
			        say §{e.message}
			    § i++
		""",
		"say finally 0", "say last", "say finally 1", "say last", "say finally 2", "say last",
	)

	@Test
	fun `finally の中で別の例外を捕まえても、元の例外を伝える`() = assertCommands(
		"""
			try:
			    try:
			        throw new Exception("first")
			    finally:
			        try:
			            throw new Exception("second")
			        catch (e: Exception):
			            say §{e.message}
			        finally:
			            say inner
			        say end
			catch (e: Exception):
			    say outer §{e.message}
		""",
		"say second", "say inner", "say end", "say outer first",
	)

	@Test
	fun `try、catch、finally の中のコマンドで例外が起きても、finally を 1 回だけ実行する`() {
		assertCommands(
			"""
				fun check(kind: int):
				    try:
				        fail
				        if kind == 0:
				            crash 0
				        throw new CommandException()
				    catch (e: CommandException):
				        fail
				        if kind == 1:
				            crash 1
				    finally:
				        fail
				        say finally §kind
				        if kind == 2:
				            crash 2
				var i = 0
				while i < 3:
				    try:
				        § check(i)
				    catch (e: ArithmeticException):
				        say §{e.message}
				    § i++
			""",
			"fail", "crash 0", "fail", "say finally 0", "say crashed",
			"fail", "fail", "crash 1", "fail", "say finally 1", "say crashed",
			"fail", "fail", "fail", "say finally 2", "crash 2", "say crashed",
		)
	}

	@Test
	fun `命令数の上限による打ち切りでは、finally を実行しない`() {
		for (body in listOf("while true:\n        pass", "throw new Exception()")) {
			val kit = ScriptTestKit(vm = Mcvm.create(maxInstruction = 10_000))
			val source = "try:\n    $body\ncatch (e: Exception):\n    say a\n    while true:\n        pass\nfinally:\n    say b"
			load("Test" to source, kit = kit)

			assertFailsWith<McvmInstructionLimitException> { kit.run() }

			assertEquals(if ("throw" in body) listOf("say a") else emptyList(), kit.commands)
		}
	}

	@Test
	fun `finally の外へ抜ける return、break、continue を報告する`() {
		assertErrors(
			"""
				fun f(a: bool) -> int:
				    try:
				        say a
				    finally:
				        if a:
				            return 1
				        return x
				while@outer true:
				    try:
				        say a
				    finally:
				        while true:
				            try:
				                break@outer
				            catch (e: Exception):
				                continue@outer
				            finally:
				                break
				        as("@a"):
				            return
				        continue
				say §{f(true)}
			""",
			error(6, ErrorKind.JUMP_OUT_OF_FINALLY, "return"),
			error(7, ErrorKind.UNKNOWN_VARIABLE, "x"),
			error(7, ErrorKind.JUMP_OUT_OF_FINALLY, "return"),
			error(14, ErrorKind.JUMP_OUT_OF_FINALLY, "break"),
			error(16, ErrorKind.JUMP_OUT_OF_FINALLY, "continue"),
			error(18, ErrorKind.JUMP_OUT_OF_FINALLY, "break"),
			error(20, ErrorKind.JUMP_OUT_OF_FINALLY, "return"),
			error(21, ErrorKind.JUMP_OUT_OF_FINALLY, "continue"),
		)
		// ループの外では、これまでと同じエラーにする。
		assertErrors("try:\n    say a\nfinally:\n    break", error(4, ErrorKind.JUMP_OUTSIDE_LOOP, "break"))
	}

	@Test
	fun `finally の中だけで完結する break と continue を使える`() = assertCommands(
		"""
			while@outer true:
			    try:
			        say try
			        break
			    finally:
			        var i = 0
			        while@inner true:
			            § i++
			            while true:
			                try:
			                    if i < 3:
			                        continue@inner
			                    break@inner
			                finally:
			                    say §i
			        say end
			    say skipped
			say next
		""",
		"say try", "say 1", "say 2", "say 3", "say end", "say next",
	)

	@Test
	fun `return の値を先に計算し、finally を実行してから戻る`() {
		assertCommands(
			"""
				fun find(kind: int) -> int, string, Exception?, double:
				    var count = 1
				    var text = "a"
				    var error: Exception? = new Exception("b")
				    try:
				        if kind == 1:
				            throw new Exception()
				        return count, text, error, 1.5
				    catch (e: Exception):
				        return count + 10, "§{text}c", null, 2.5
				    finally:
				        § count = 100
				        § text = "x"
				        § error = null
				        say finally §{helper()}
				fun helper() -> int:
				    try:
				        return 5
				    finally:
				        say helper
				val a, b, c, d = find(0)
				say §a §b §{c === null} §d
				val e, f, g, h = find(1)
				say §e §f §{g === null} §h
			""",
			"say helper", "say finally 5", "say 1 a false 1.5",
			"say helper", "say finally 5", "say 11 ac true 2.5",
		)
		// トップレベルの `return` でも同じ。
		val kit = load("Test" to "var a = 7\ntry:\n    return a\nfinally:\n    § a = 8\n    say §a")
		assertEquals(7, kit.run())
		assertEquals(listOf("say 8"), kit.commands)
	}

	@Test
	fun `finally の中の例外は、return と break の代わりに伝わる`() = assertCommands(
		"""
			fun f(isReturn: bool) -> int:
			    while true:
			        try:
			            if isReturn:
			                return 1
			            break
			        finally:
			            throw new Exception("a")
			    return 2
			try:
			    say §{f(true)}
			catch (e: Exception):
			    say §{e.message} 1
			try:
			    say §{f(false)}
			catch (e: Exception):
			    say §{e.message} 2
		""",
		"say a 1", "say a 2",
	)

	@Test
	fun `入れ子の try を return、break、continue で抜けると、finally を内側から順に実行する`() {
		fun source(jump: String) = """
			fun f() -> int:
			    var i = 0
			    while@outer i < 2:
			        § i++
			        try:
			            while true:
			                try:
			                    try:
			                        try:
			                            say §i
			                            throw new CommandException()
			                        catch (e: CommandException):
			                            $jump
			                        finally:
			                            say a
			                    catch (e: Exception):
			                        say wrong
			                finally:
			                    say b
			            say left
			        catch (e: Exception):
			            say wrong
			        finally:
			            say c
			        say next
			    return 0
			say §{f()}
		"""
		val inner = arrayOf("say a", "say b")
		assertCommands(source("return 5"), "say 1", *inner, "say c", "say 5")
		assertCommands(source("break@outer"), "say 1", *inner, "say c", "say 0")
		assertCommands(source("continue@outer"), "say 1", *inner, "say c", "say 2", *inner, "say c", "say 0")
		assertCommands(source("break"), "say 1", *inner, "say left", "say c", "say next", "say 2", *inner, "say left", "say c", "say next", "say 0")
	}

	@Test
	fun `1 つの try 文から、違う行き先へ抜ける`() = assertCommands(
		"""
			fun f(kind: int) -> string:
			    var i = 0
			    while@outer i < 2:
			        § i++
			        while i < 5:
			            try:
			                if kind == 0:
			                    return "return"
			                elif kind == 1:
			                    break
			                elif kind == 2:
			                    break@outer
			                elif kind == 3:
			                    continue@outer
			                elif kind == 4:
			                    § i += 3
			                    continue
			            finally:
			                say §kind
			            return "completed"
			        say broken
			    return "end"
			var kind = 0
			while kind < 6:
			    say §{f(kind)}
			    § kind++
		""",
		"say 0", "say return",
		"say 1", "say broken", "say 1", "say broken", "say end",
		"say 2", "say end",
		"say 3", "say 3", "say end",
		"say 4", "say 4", "say broken", "say end",
		"say 5", "say completed",
	)

	@Test
	fun `return の途中の finally の例外を、すでに抜けた try では捕まえない`() = assertCommands(
		"""
			fun f() -> int:
			    try:
			        try:
			            try:
			                return 1
			            catch (e: Exception):
			                say wrong
			        finally:
			            say finally
			            crash
			    catch (e: ArithmeticException):
			        say caught
			    return 2
			say §{f()}
		""",
		"say finally", "crash", "say caught", "say 2",
	)

	@Test
	fun `finally を通って繰り返し抜けても、実行が続く`() = assertManyRuns(
		"""
			fun f(n: int) -> int:
			    try:
			        try:
			            if n % 2 == 0:
			                throw new Exception()
			            return n
			        catch (e: Exception):
			            return 0
			    finally:
			        pass
			var i = 0
			var count = 0
			var sum = 0
			while@outer i < 3000:
			    § i++
			    while true:
			        try:
			            try:
			                § sum += f(i)
			                if i % 3 == 0:
			                    continue@outer
			                elif i % 3 == 1:
			                    break
			            catch (e: Exception):
			                say wrong
			            throw new Exception()
			        catch (e: Exception):
			            continue@outer
			        finally:
			            § count++
			say §i §count §sum
		""",
		"say 3000 3000 2250000",
	)

	@Test
	fun `finally の中に try を深く入れ子にしても、コードの量は深さに比例する`() {
		fun codeSize(depth: Int): Int {
			val nest = (0..<depth).joinToString("") {
				val indent = "    ".repeat(it + 1)
				"${indent}try:\n$indent    if a == $it:\n$indent        throw new Exception()\n" +
					"${indent}catch (e: Exception):\n$indent    say caught\n${indent}finally:\n$indent    say $it\n"
			}
			val kit = load("Test" to "fun f(a: int):\n$nest§ f(0)\n§ f(-1)")
			kit.run()
			val finallyCommands = (0..<depth).map { "say $it" }
			assertEquals(listOf("say caught") + finallyCommands + finallyCommands, kit.commands)
			return kit.vm.findClass("Test")?.functions.orEmpty().filterIsInstance<FrameImage>().sumOf { it.codeSize }
		}

		val growth = codeSize(20) - codeSize(10)
		assertTrue(codeSize(40) - codeSize(30) < growth * 3 / 2)
	}

	// 変数と型の状態

	@Test
	fun `try の途中で代入した変数の、catch と try 文の後での使用と再代入を報告する`() {
		assertErrors(
			"""
				val a: int
				val b: int
				var c: int
				try:
				    § a = 1
				    § c = 1
				    say §a §c
				catch (e: Exception):
				    say §c
				    § a = 2
				    § b = 2
				    § c = 2
				say §a §b §c
				§ b = 3
			""",
			error(9, ErrorKind.UNASSIGNED_VARIABLE, "c"),
			error(10, ErrorKind.READ_ONLY_VARIABLE, "a"),
			error(13, ErrorKind.UNASSIGNED_VARIABLE, "b"),
			error(14, ErrorKind.READ_ONLY_VARIABLE, "b"),
		)
		// 1 つの `catch` での代入は、ほかの `catch` に影響しない。
		assertErrors(
			"""
				val a: int
				try:
				    say a
				catch (e: ArithmeticException):
				    § a = 1
				catch (e: CommandException):
				    § a = 2
				catch (e: Exception):
				    say b
				say §a
			""",
			error(10, ErrorKind.UNASSIGNED_VARIABLE, "a"),
		)
	}

	@Test
	fun `代入の後で try を抜けていても、catch での再代入を報告する`() {
		val exits = listOf("throw new Exception()", "return", "break", "continue")
		for (exit in exits) {
			assertErrors(
				"while true:\n    val a: int\n    try:\n        § a = 1\n        $exit\n    catch (e: Exception):\n        § a = 2",
				error(7, ErrorKind.READ_ONLY_VARIABLE, "a"),
			)
		}
		// 内側の `try` と `catch` での代入も、外側の `catch` に影響する。
		assertErrors(
			"""
				val a: int
				val b: int
				try:
				    try:
				        § a = 1
				        throw new Exception()
				    catch (e: ArithmeticException):
				        § b = 1
				        return
				catch (e: Exception):
				    § a = 2
				    § b = 2
			""",
			error(11, ErrorKind.READ_ONLY_VARIABLE, "a"),
			error(12, ErrorKind.READ_ONLY_VARIABLE, "b"),
		)
	}

	@Test
	fun `すべての道筋で値が入る変数を、try 文の後で使う`() = assertCommands(
		"""
			fun check(kind: int) -> string:
			    val text: string
			    var count: int
			    try:
			        § count = 1
			        if kind == 1:
			            throw new Exception("one")
			        elif kind == 2:
			            throw new ArithmeticException("two")
			        § text = "none"
			    catch (e: ArithmeticException):
			        § count = 2
			        return "§{e.message} §count"
			    catch (e: Exception):
			        throw e
			    return "§text §count"
			say §{check(0)}
			say §{check(2)}
			try:
			    § check(1)
			catch (e: Exception):
			    say §{e.message}
		""",
		"say none 1", "say two 2", "say one",
	)

	@Test
	fun `すべてのブロックが値を返すか例外を投げる try 文の後へは、進まないものとして扱う`() {
		assertCommands(
			"""
				fun check(value: int) -> int:
				    try:
				        if value == 0:
				            throw new Exception()
				        return 10 / (value - 1)
				    catch (e: ArithmeticException):
				        throw new CommandException("one")
				    catch (e: Exception):
				        try:
				            throw e
				        catch (f: Exception):
				            return -1
				say §{check(0)} §{check(3)}
				try:
				    § check(1)
				catch (e: CommandException):
				    say §{e.message}
			""",
			"say -1 5", "say one",
		)
		for ((body, caught) in listOf("return 1" to "say a", "say a" to "return 1")) {
			assertErrors(
				"fun f() -> int:\n    try:\n        $body\n    catch (e: Exception):\n        $caught\n§ f()",
				error(1, ErrorKind.MISSING_RETURN, "f"),
			)
		}
	}

	@Test
	fun `コンストラクターの try での、フィールドへの代入を調べる`() {
		val user = "say §{new a.Holder(2).value} §{new a.Holder(0).value}"
		fun holder(body: String) =
			"a.Holder" to "package a\nclass:\n    val value: int\n    constructor(divisor: int):\n" + body.trimIndent().prependIndent("        ")

		assertCommands(
			user, "say 5 -1",
			others = arrayOf(
				holder(
					"""
						var result: int
						try:
						    § result = 10 / divisor
						catch (e: ArithmeticException):
						    § result = -1
						§ this.value = result
					""",
				),
			),
		)
		assertErrors(
			user,
			fileError("a.Holder", 8, ErrorKind.READ_ONLY_VARIABLE, "value"),
			others = arrayOf(holder("try:\n    § this.value = 10 / divisor\ncatch (e: Exception):\n    § this.value = -1")),
		)
		assertErrors(
			user,
			fileError("a.Holder", 8, ErrorKind.UNASSIGNED_FIELD, "value"),
			others = arrayOf(holder("try:\n    § this.value = 10 / divisor\ncatch (e: Exception):\n    say §{this.value}")),
		)
		for (end in listOf("pass", "return")) {
			assertErrors(
				user,
				fileError("a.Holder", 4, ErrorKind.MISSING_FIELD_VALUE, "value"),
				others = arrayOf(holder("try:\n    § this.value = 10 / divisor\ncatch (e: Exception):\n    $end")),
			)
		}
	}

	@Test
	fun `try の中で代入される変数の null の確認は、catch と try 文の後では成り立たない`() {
		assertErrors(
			"""
				var a: Exception? = new Exception("a")
				var b: Exception? = new Exception("b")
				if a == null:
				    return
				if b == null:
				    return
				try:
				    say §{a.message} §{b.message}
				    try:
				        § a = null
				    catch (e: ArithmeticException):
				        pass
				    § a = new Exception("c")
				catch (e: Exception):
				    say §{b.message}
				    say §{a.message}
				say §{b.message}
				say §{a.message}
			""",
			error(16, ErrorKind.NULLABLE_VALUE, "lmc.lang.Exception?"),
			error(18, ErrorKind.NULLABLE_VALUE, "lmc.lang.Exception?"),
		)
	}

	@Test
	fun `try の中の確認は、catch では成り立たず、catch から続かなければ try 文の後で成り立つ`() {
		assertCommands(
			"""
				fun read(error: Exception?) -> string:
				    try:
				        if error == null:
				            throw new Exception()
				    catch (e: Exception):
				        return "none"
				    return error.message
				say §{read(null)} §{read(new Exception("a"))}
			""",
			"say none a",
		)
		assertErrors(
			"""
				val error: Exception? = null
				try:
				    if error == null:
				        throw new Exception()
				    say §{error.message}
				catch (e: Exception):
				    say §{error.message}
				say §{error.message}
			""",
			error(7, ErrorKind.NULLABLE_VALUE, "lmc.lang.Exception?"),
			error(8, ErrorKind.NULLABLE_VALUE, "lmc.lang.Exception?"),
		)
		assertErrors(
			"""
				val error: Exception = new a.GameError("a")
				try:
				    if error !is a.GameError:
				        return
				    say §{error.code}
				catch (e: Exception):
				    say b
				say §{error.code}
			""",
			error(8, ErrorKind.UNKNOWN_MEMBER, "lmc.lang.Exception", "code"),
			others = arrayOf(gameError),
		)
	}

	@Test
	fun `finally での代入と使用を、try と catch の途中から進んだものとして調べる`() {
		assertErrors(
			"""
				val a: int
				val b: int
				val c: int
				var d: int
				try:
				    § a = 1
				    § d = 1
				catch (e: Exception):
				    § b = 1
				    return
				finally:
				    § a = 2
				    § b = 2
				    § c = 2
				    say §c
				    say §d
				say §a §b §c §d
				§ c = 3
			""",
			error(12, ErrorKind.READ_ONLY_VARIABLE, "a"),
			error(13, ErrorKind.READ_ONLY_VARIABLE, "b"),
			error(16, ErrorKind.UNASSIGNED_VARIABLE, "d"),
			error(18, ErrorKind.READ_ONLY_VARIABLE, "c"),
		)
		assertCommands(
			"""
				val a: int
				val b: int
				try:
				    § a = 1
				finally:
				    § b = 2
				say §a §b
			""",
			"say 1 2",
		)
		// 正常に終わる道筋のどれかで代入していなければ、後では使えない。
		assertErrors(
			"val a: int\ntry:\n    § a = 1\ncatch (e: Exception):\n    pass\nfinally:\n    pass\nsay §a",
			error(8, ErrorKind.UNASSIGNED_VARIABLE, "a"),
		)
		// 内側の `finally` での代入も、外側の `catch` と `finally` に影響する。
		assertErrors(
			"""
				val a: int
				try:
				    try:
				        say a
				    finally:
				        § a = 1
				        throw new Exception()
				catch (e: CommandException):
				    § a = 2
				finally:
				    § a = 3
			""",
			error(9, ErrorKind.READ_ONLY_VARIABLE, "a"),
			error(11, ErrorKind.READ_ONLY_VARIABLE, "a"),
		)
	}

	@Test
	fun `finally での代入を、break で抜けた先の状態に反映する`() {
		fun source(first: String) = """
			var a: int
			var b: int
			var c: int
			while@outer true:
			    try:
			        while true:
			            try:
			                $first
			                § c = 1
			                break@outer
			            finally:
			                § a = 2
			    finally:
			        § b = 3
			say §a §b §c
		"""
		assertCommands(source("say x"), "say x", "say 2 3 1")
		assertErrors(source("if 1 > 0: break@outer".replace(": ", ":\n\t\t\t                    ")), error(16, ErrorKind.UNASSIGNED_VARIABLE, "c"))
	}

	@Test
	fun `コンストラクターの return では、finally を通った後のフィールドを調べる`() {
		fun holder(body: String) =
			"a.Holder" to "package a\nclass:\n    val value: int\n    constructor(kind: int):\n" + body.trimIndent().prependIndent("        ")

		fun source(first: String, second: String) = """
			try:
			    try:
			        if kind == 0:
			            return
			        say a
			    finally:
			        $first
			finally:
			    $second
		"""

		val user = "say §{new a.Holder(0).value} §{new a.Holder(1).value}"
		assertCommands(user, "say b", "say a", "say b", "say 5 5", others = arrayOf(holder(source("§ this.value = 5", "say b"))))
		assertCommands(user, "say b", "say a", "say b", "say 5 5", others = arrayOf(holder(source("say b", "§ this.value = 5"))))
		assertErrors(
			user,
			fileError("a.Holder", 4, ErrorKind.MISSING_FIELD_VALUE, "value"),
			others = arrayOf(holder(source("pass", "pass"))),
		)
		assertErrors(
			user,
			fileError("a.Holder", 4, ErrorKind.MISSING_FIELD_VALUE, "value"),
			others = arrayOf(holder(source("pass", "pass").trimIndent() + "\n§ this.value = 5")),
		)
		assertErrors(
			user,
			fileError("a.Holder", 11, ErrorKind.READ_ONLY_VARIABLE, "value"),
			fileError("a.Holder", 13, ErrorKind.READ_ONLY_VARIABLE, "value"),
			others = arrayOf(
				holder("try:\n    § this.value = 1\n    if kind == 0:\n        return\nfinally:\n    pass\n    § this.value = 2\n    say a\n    § this.value = 3"),
			),
		)
		// `finally` が必ず例外を投げれば、戻ることは無い。
		assertStops(
			"§ new a.Holder(0)",
			ScriptError("Exception", "x", "lmc/p/a/Holder.lmc", 11),
			others = arrayOf(holder(source("throw new Exception(\"x\")", "pass"))),
		)
	}

	@Test
	fun `必ず例外を投げる finally の後へは、進まないものとして扱う`() {
		assertStops(
			"""
				fun f(a: Exception?) -> string:
				    if a == null:
				        while true:
				            try:
				                break
				            finally:
				                throw new Exception("none")
				    return a.message
				say §{f(new Exception("a"))}
				say §{f(null)}
			""",
			ScriptError("Exception", "none", "lmc/p/Test.lmc", 7),
			"say a",
		)
		assertStops(
			"fun f() -> int:\n    try:\n        say a\n    finally:\n        throw new Exception(\"b\")\n§ f()",
			ScriptError("Exception", "b", "lmc/p/Test.lmc", 5),
			"say a",
		)
		assertErrors(
			"fun f() -> int:\n    try:\n        say a\n    finally:\n        say b\n§ f()",
			error(1, ErrorKind.MISSING_RETURN, "f"),
		)
	}

	@Test
	fun `null の確認は、finally では try の前のものだけが成り立ち、finally で代入した後は成り立たない`() {
		assertCommands(
			"""
				fun read(error: Exception?) -> string:
				    try:
				        if error == null:
				            return "none"
				    finally:
				        say finally
				    return error.message
				fun find(error: Exception?) -> string:
				    if error == null:
				        return "none"
				    while true:
				        try:
				            break
				        finally:
				            say §{error.message}
				    return error.message
				say §{read(null)} §{read(new Exception("a"))} §{find(new Exception("b"))}
			""",
			"say finally", "say finally", "say b", "say none a b",
		)
		assertErrors(
			"""
				var a: Exception? = new Exception("a")
				var b: Exception? = new Exception("b")
				val c: Exception? = new Exception("c")
				if a == null:
				    return
				if b == null:
				    return
				try:
				    say a
				catch (e: Exception):
				    § a = null
				finally:
				    say §{b.message}
				    say §{a.message}
				    § b = null
				    say §{c.message}
				say §{b.message}
			""",
			error(14, ErrorKind.NULLABLE_VALUE, "lmc.lang.Exception?"),
			error(16, ErrorKind.NULLABLE_VALUE, "lmc.lang.Exception?"),
			error(17, ErrorKind.NULLABLE_VALUE, "lmc.lang.Exception?"),
		)
		assertErrors(
			"""
				var a: Exception? = new Exception("a")
				while true:
				    if a == null:
				        return
				    try:
				        break
				    finally:
				        § a = null
				say §{a.message}
			""",
			error(9, ErrorKind.NULLABLE_VALUE, "lmc.lang.Exception?"),
		)
	}

	@Test
	fun `finally の中の読み取れない行から、関係のないエラーを出さない`() = assertErrors(
		"val a: int\ntry:\n    say a\nfinally:\n    § a = = 1\nsay §a",
		error(5, ErrorKind.UNEXPECTED_TOKEN, "="),
	)

	/** 既定より多い命令数の上限で [source] を実行し、最後に [command] だけを実行することを確かめる。 */
	private fun assertManyRuns(source: String, command: String) {
		val kit = load("Test" to source, kit = ScriptTestKit(vm = Mcvm.create(maxInstruction = 1_000_000)))
		kit.run()
		assertEquals(listOf(command), kit.commands, source)
	}

	/** [source] を `Test` というファイルとして、[others] と一緒に実行し、[commands] を実行した後に [error] で止まることを確かめる。 */
	private fun assertStops(source: String, error: ScriptError, vararg commands: String, others: Array<Pair<String, String>> = emptyArray()) {
		val kit = load("Test" to source, *others)
		val exception = assertFailsWith<McvmRuntimeException>(source) { kit.run() }
		assertEquals(error, kit.compiler.describe(exception), source)
		assertEquals(commands.toList(), kit.commands, source)
	}
}

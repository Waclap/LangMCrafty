// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import net.waclap.mcvm.model.NativeProcess

/** 標準の例外と、独自の例外クラス。 */
class ExceptionClassTest : ClassTestKit() {
	private val standardNames = listOf(
		"Exception",
		"ArithmeticException",
		"IndexOutOfBoundsException",
		"ClassCastException",
		"NegativeArraySizeException",
		"StackOverflowException",
		"CommandException",
		"NullPointerException",
		"ClassInitializationException",
	)

	// 標準の例外

	@Test
	fun `実行環境が起こした例外を、標準の例外の型で捕まえる`() {
		val failures = listOf(
			Triple("§ 1 / zero", "ArithmeticException", "division by zero"),
			Triple("§ 1L % 0L", "ArithmeticException", "division by zero"),
			Triple("§ floorDiv(1, zero)", "ArithmeticException", "division by zero"),
			Triple("§ 2 ** (zero - 1)", "ArithmeticException", "negative exponent"),
			Triple("§ runOrThrow(\"fail\")", "CommandException", "command failed: fail: nothing changed"),
			Triple("§ runOrThrow(\"invalid\")", "CommandException", "unknown command: invalid"),
			Triple("§ new Child()", "NullPointerException", "field is read before a value is assigned"),
		)
		val classes = arrayOf(
			"Base" to "class open:\n    constructor():\n        § show()\n    fun open show():\n        pass",
			"Child" to "class:\n    L extends Base\n    var child: Base = new Base()\n    fun override show():\n        val x = child",
		)
		for ((line, name, message) in failures) {
			for (caught in listOf(name, "Exception")) {
				val kit = load(
					"Test" to """
						val zero = 0
						try:
						    $line
						    say skipped
						catch (e: IndexOutOfBoundsException):
						    say wrong
						catch (e: $caught):
						    say §{e is $name} §{e.message}
						say next
					""",
					*classes,
				)
				kit.run()
				assertEquals(listOf("say true $message", "say next"), kit.commands.filter { it.startsWith("say") }, line)
			}
		}
	}

	@Test
	fun `キャストの失敗を捕まえる`() = assertCommands(
		"""
			val e: Exception = new Foo()
			try:
			    § (Bar) e
			    say skipped
			catch (error: ClassCastException):
			    say caught §{error.message != ""}
		""",
		"say caught true",
		others = arrayOf(foo, bar),
	)

	@Test
	fun `深すぎる呼び出しを StackOverflowException として捕まえ、その後も呼び出せる`() = assertCommands(
		"""
			fun endless(depth: int) -> int:
			    return endless(depth + 1) + 1
			fun nested(depth: int) -> int:
			    try:
			        return nested(depth + 1) + 1
			    catch (e: ArithmeticException):
			        return 0
			fun sum(count: int) -> int:
			    return count == 0 ? 0 : sum(count - 1) + count
			try:
			    § endless(0)
			catch (e: StackOverflowException):
			    say endless
			try:
			    § nested(0)
			catch (e: StackOverflowException):
			    say nested
			say §{sum(10)}
		""",
		"say endless", "say nested", "say 55",
	)

	@Test
	fun `標準の例外の一覧に無い VM の例外は、Exception として捕まえる`() {
		val source = SourceFile("lmc.lang.Raw", "Raw.lmc", "package lmc.lang\nclass:\n    fun native static fail()")
		val fail = NativeProcess { error("broken") }
		val kit = ScriptTestKit(library = libraryWith(source, natives = mapOf("lmc.lang.Raw.fail()" to fail)))
		val others = listOf("ArithmeticException", "CommandException", "ClassInitializationException")
		val clauses = others.joinToString("") { "catch (e: $it):\n    say wrong\n" }

		load("Test" to "try:\n    § Raw.fail()\n    say skipped\n${clauses}catch (e: Exception):\n    say §{e.message}", kit = kit).run()

		assertEquals(1, kit.commands.size)
		assertTrue("broken" in kit.commands.single(), kit.commands.single())
	}

	@Test
	fun `標準の例外を import 無しで作り、Exception としてメッセージを読み取る`() {
		for (name in standardNames) {
			assertCommands(
				"""
					val a: Exception = new $name("one")
					val b = new $name()
					val c = new lmc.lang.$name(message = "")
					say [§{a.message}] [§{b.message}] [§{c.message}] §{a is $name} §{b.message == ""}
				""",
				"say [one] [] [] true true",
			)
		}
	}

	@Test
	fun `標準の例外を、引数、戻り値、フィールドの型に使う`() = assertRuns(
		"User" to """
			import lmc.lang.ArithmeticException
			val holder = new a.Holder(new ArithmeticException("first"))
			say §{holder.error.message} §{holder.replace(new CommandException("second")).message} §{holder.error.message}
			say §{a.Holder.last?.message ?: "none"}
		""",
		"a.Holder" to """
			package a
			class:
			    val static last: Exception? = null
			    var error: Exception
			    constructor(error: ArithmeticException):
			        § this.error = error
			    fun replace(next: Exception) -> Exception:
			        val previous = error
			        § error = next
			        return previous
		""",
		expected = listOf("say first first second", "say none"),
	)

	@Test
	fun `メッセージの設定されていない例外の message は、空の文字列になる`() {
		val source = SourceFile("lmc.lang.Raw", "Raw.lmc", "package lmc.lang\nclass:\n    fun native static create() -> Exception")
		val create = NativeProcess { it.pushObject(it.findClass("mcvm.lang.Exception")?.newInstance()) }
		val kit = ScriptTestKit(library = libraryWith(source, natives = mapOf("lmc.lang.Raw.create()^mcvm.lang.Exception" to create)))

		load("Test" to "say [§{Raw.create().message}]", kit = kit).run()

		assertEquals(listOf("say []"), kit.commands)
	}

	@Test
	fun `初期化の失敗のメッセージから、VM のパッケージ名を取り除く`() {
		val cause = "initialization failed: mcvm.lang.ArithmeticException: mcvm.lang.x"
		assertCommands(
			"""
				say §{new ClassInitializationException("A $cause").message}
				say §{new ClassInitializationException("B initialization failed: mcvm.lang.ClassInitializationException: A $cause").message}
				say §{new Exception("A $cause").message}
			""",
			"say A initialization failed: ArithmeticException: mcvm.lang.x",
			"say B initialization failed: ClassInitializationException: A initialization failed: ArithmeticException: mcvm.lang.x",
			"say A $cause",
		)
	}

	@Test
	fun `標準の例外の、使い方の間違いを報告する`() {
		assertErrors(
			"""
				val e = new Exception("a")
				§ e.message = "b"
				§ new CommandException().message += "b"
				§ new Exception(1)
				§ new Exception("a", "b")
				§ e.cause
				§ Exception.message
			""",
			error(2, ErrorKind.READ_ONLY_VARIABLE, "message"),
			error(3, ErrorKind.READ_ONLY_VARIABLE, "message"),
			error(4, ErrorKind.TYPE_MISMATCH, "string", "int"),
			error(5, ErrorKind.TOO_MANY_ARGUMENTS, "lmc.lang.Exception", "1", "2"),
			error(6, ErrorKind.UNKNOWN_MEMBER, "lmc.lang.Exception", "cause"),
			error(7, ErrorKind.UNKNOWN_MEMBER, "lmc.lang.Exception", "message"),
		)
		assertErrors(
			"val a: Exception = new ArithmeticException()\nval b: ArithmeticException = a",
			error(2, ErrorKind.TYPE_MISMATCH, "lmc.lang.ArithmeticException", "lmc.lang.Exception"),
		)
	}

	@Test
	fun `VM だけにある例外の名前は、存在しないクラスとして報告する`() {
		for (name in listOf("MethodNotFoundException", "InvalidCodeException", "NativeException", "mcvm.lang.Exception", "lmc.lang.NativeException")) {
			assertErrors("§ new $name()", error(1, ErrorKind.UNKNOWN_CLASS, name))
		}
		assertErrors("import mcvm.lang.Exception", error(1, ErrorKind.UNKNOWN_PACKAGE, "mcvm.lang"))
	}

	@Test
	fun `ファイルの無い標準の例外の main は呼び出せない`() {
		for (name in standardNames) {
			assertErrors("say a\n§ $name.main()", error(2, ErrorKind.UNKNOWN_MEMBER, "lmc.lang.$name", "main"))
		}
	}

	@Test
	fun `標準の例外の名前は、スクリプト名に使えない`() {
		val names = standardNames.map { "lmc.lang.$it" }
		val others = listOf("lmc.lang.NativeException", "Exception", "a.Exception")
		assertEquals(names, (names + others).filter(ScriptTestKit().compiler::isReserved))
		// 同じパッケージのクラスを、標準の例外より優先する。
		assertRuns("User" to "say §{new Exception().id}", "Exception" to "class:\n    val id: int = 1", expected = listOf("say 1"))
	}

	@Test
	fun `例外を使うファイルでも、大きすぎる関数を報告する`() {
		val large = "say a\n".repeat(11_000)
		assertErrors("val e = new Exception()\n$large", error(1, ErrorKind.TOP_LEVEL_TOO_LARGE))
		assertErrors("fun f(e: ArithmeticException):\n${large.prependIndent("    ")}", error(1, ErrorKind.FUNCTION_TOO_LARGE, "f"))
	}

	// 独自の例外クラス

	@Test
	fun `2 段の独自の例外クラスで、メッセージと、すべての種類のメンバーを使う`() = assertRuns(
		"User" to """
			val e = new a.QuestException("lost", 7)
			say §{e.message} §{e.code} §{e.label} §{e.player} §{e.total} §{e.describe()} §{e.summary}
			§ e.code = 8
			§ e.label = "changed"
			val base: a.GameException = e
			val root: Exception = base
			say §{base.message} §{base.describe()} §{root.message}
			say §{a.GameException.count} §{a.GameException.LIMIT} §{a.QuestException.create().message}
			say §{a.GameException.count}
		""",
		"a.GameException" to """
			package a
			class open:
			    L extends Exception
			    const LIMIT = 3
			    var static count: int = 0
			    var code: int
			    var label: string = "label"
			    val summary: string
			        get -> "<§message>"
			    constructor(message: string, code: int):
			        § super(message + "!")
			        § this.code = code
			        § count++
			    fun open describe() -> string:
			        return "§message/§{this.message}/§code/§label"
		""",
		"a.QuestException" to """
			package a
			class:
			    L extends GameException
			    val player: string
			    val total: long = 9L
			    constructor(message: string, code: int):
			        § super("quest " + message, code)
			        § player = "alice"
			    fun override describe() -> string:
			        return super.describe() + "/§player"
			    fun static create() -> QuestException:
			        return new QuestException("made", LIMIT)
		""",
		expected = listOf(
			"say quest lost! 7 label alice 9 quest lost!/quest lost!/7/label/alice <quest lost!>",
			"say quest lost! quest lost!/quest lost!/8/changed/alice quest lost!",
			"say 1 3 quest made!",
			"say 2",
		),
	)

	@Test
	fun `子クラスのどの型のフィールドも、メッセージと別の場所に保存する`() {
		for ((type, value) in mapOf("string" to "\"x\"", "int" to "5", "long" to "5L", "double" to "5.0d", "Exception" to "new Exception(\"x\")")) {
			assertCommands(
				"""
					class:
					    L extends Exception
					    var value: $type = $value
					    constructor():
					        § super("kept")
					val e = new Test()
					say §{e.message}
					§ e.value = $value
					say §{e.message}
				""",
				"say kept", "say kept",
			)
		}
	}

	@Test
	fun `親のコンストラクターの呼び出しを省略すると、メッセージは空の文字列になる`() {
		val user = "User" to "val e = new Foo()\nsay [§{e.message}]"
		val expected = listOf("say []")
		assertRuns(user, "Foo" to "class:\n    L extends Exception", expected = expected)
		assertRuns(user, "Foo" to "class:\n    L extends Exception\n    val id: int\n    constructor():\n        § id = 1", expected = expected)
		assertRuns(user, "Foo" to "class:\n    L extends Exception\n    constructor():\n        § super()", expected = expected)
		assertRuns(user, "Foo" to "class:\n    L extends Base", "Base" to "class open:\n    L extends Exception", expected = expected)
	}

	@Test
	fun `抽象クラスの独自の例外を継承する`() {
		val base = "Base" to """
			class abstract:
			    L extends Exception
			    constructor(message: string):
			        § super("base " + message)
			    fun abstract hint() -> string
		"""
		assertRuns(
			"User" to "val e: Base = new Foo()\nsay §{e.message} §{e.hint()}",
			"Foo" to "class:\n    L extends Base\n    constructor():\n        § super(\"foo\")\n    fun override hint() -> string:\n        return \"hint \" + message",
			base,
			expected = listOf("say base foo hint base foo"),
		)
		assertErrors("§ new Base(\"a\")", error(1, ErrorKind.ABSTRACT_INSTANCE, "Base"), others = arrayOf(base))
	}

	@Test
	fun `継承できない例外クラスの継承を報告する`() {
		for (name in standardNames - "Exception") {
			assertErrors("class:\n    L extends $name", error(2, ErrorKind.CLASS_NOT_OPEN, "lmc.lang.$name"))
		}
		assertErrors(
			"class:\n    L extends Foo", error(2, ErrorKind.CLASS_NOT_OPEN, "Foo"),
			others = arrayOf("Foo" to "class:\n    L extends Exception"),
		)
	}

	@Test
	fun `独自の例外クラスでの、message の使い方の間違いを報告する`() = assertErrors(
		"""
			class:
			    L extends Exception
			    val message: string = "a"
			    constructor():
			        § super(1)
			    fun f():
			        § super.message()
			§ new Other().message = "b"
		""",
		error(3, ErrorKind.INHERITED_NAME, "message", "lmc.lang.Exception"),
		error(5, ErrorKind.TYPE_MISMATCH, "string", "int"),
		error(7, ErrorKind.UNKNOWN_MEMBER, "lmc.lang.Exception", "message"),
		error(8, ErrorKind.READ_ONLY_VARIABLE, "message"),
		others = arrayOf("Other" to "class:\n    L extends Exception"),
	)

	@Test
	fun `独自の例外クラスのコンストラクターでも、message には代入できない`() = assertErrors(
		"class:\n    L extends Exception\n    constructor():\n        § message = \"a\"\n        § this.message = \"b\"",
		error(4, ErrorKind.READ_ONLY_VARIABLE, "message"),
		error(5, ErrorKind.READ_ONLY_VARIABLE, "message"),
	)

	// 例外クラスの制限

	private val exception = "lmc.lang.Exception"
	private val foo = "Foo" to "class open:\n    L extends Exception"
	private val bar = "Bar" to "class:\n    L extends Foo"

	@Test
	fun `例外を Object 型の場所に使うと報告する`() = assertErrors(
		"""
			fun f(value: Object) -> Object:
			    return new Exception()
			val a: Object = new Foo()
			val b: Object? = new CommandException()
			§ f(new Exception())
			§ (Object) new Foo()
			val c: Exception? = null
			§ (Object?) c
			val d: Exception = new Object()
		""",
		error(2, ErrorKind.TYPE_MISMATCH, OBJECT_CLASS, exception),
		error(3, ErrorKind.TYPE_MISMATCH, OBJECT_CLASS, "Foo"),
		error(4, ErrorKind.TYPE_MISMATCH, "$OBJECT_CLASS?", "lmc.lang.CommandException"),
		error(5, ErrorKind.TYPE_MISMATCH, OBJECT_CLASS, exception),
		error(6, ErrorKind.INVALID_CAST, "Foo", OBJECT_CLASS),
		error(8, ErrorKind.INVALID_CAST, "$exception?", "$OBJECT_CLASS?"),
		error(9, ErrorKind.TYPE_MISMATCH, exception, OBJECT_CLASS),
		others = arrayOf(foo),
	)

	@Test
	fun `定義していない Object の関数を例外に対して呼び出すと報告する`() {
		assertErrors(
			"""
				val e = new Foo()
				§ e.equals(e)
				§ e.hash()
				§ e.toString()
				§ new Exception().toString()
			""",
			error(2, ErrorKind.UNKNOWN_MEMBER, "Foo", "equals"),
			error(3, ErrorKind.UNKNOWN_MEMBER, "Foo", "hash"),
			error(4, ErrorKind.UNKNOWN_MEMBER, "Foo", "toString"),
			error(5, ErrorKind.UNKNOWN_MEMBER, exception, "toString"),
			others = arrayOf(foo),
		)
		assertErrors(
			"class:\n    L extends Exception\n    fun f() -> string:\n        return super.toString()\n    fun override hash() -> int:\n        return 1",
			error(4, ErrorKind.UNKNOWN_MEMBER, exception, "toString"),
			error(5, ErrorKind.NOTHING_TO_OVERRIDE, "hash"),
		)
		assertCommands(
			"class:\n    L extends Exception\n    fun toString() -> string:\n        return \"own \" + message\n    constructor():\n        § super(\"a\")\nsay §{new Test().toString()}",
			"say own a",
		)
	}

	@Test
	fun `例外クラスがインターフェースを実装すると、使う場所にエラーを追加せずに報告する`() {
		val named = "Named" to "interface:\n    val name: string\n    fun f() -> int"
		assertFileErrors(
			"User" to "val a: Named = new A()\nval b: A = new B()\nsay §{a.name} §{b.f()}",
			"A" to "class open:\n    L extends Exception\n    L Named",
			"B" to "class:\n    L extends A\n    L Named\n    fun override f() -> int:\n        return 1",
			"C" to "class:\n    L extends A",
			named,
			expected = listOf(
				fileError("A", 3, ErrorKind.EXCEPTION_INTERFACE, "A"),
				fileError("B", 3, ErrorKind.EXCEPTION_INTERFACE, "B"),
			),
		)
		// 使えない名前は、その間違いだけを報告する。
		assertErrors("class:\n    L extends Exception\n    L None", error(3, ErrorKind.UNKNOWN_CLASS, "None"))
		assertErrors("class:\n    L extends Exception\n    L Foo", error(3, ErrorKind.INVALID_PARENT, "Foo", "interface"), others = arrayOf(foo))
	}

	@Test
	fun `例外を null 以外の値と == で比べると報告する`() = assertErrors(
		"""
			val a = new Foo()
			val b: Exception? = a
			§ a == a
			§ a != b
			§ b == new Object()
			§ new Object() != b
			when b:
			    case null:
			        pass
			    case a:
			        pass
			val c = when a:
			    case a -> 1
			    else -> 2
		""",
		error(3, ErrorKind.INVALID_OPERANDS, "==", "Foo", "Foo"),
		error(4, ErrorKind.INVALID_OPERANDS, "!=", "Foo", "$exception?"),
		error(5, ErrorKind.INVALID_OPERANDS, "==", "$exception?", OBJECT_CLASS),
		error(6, ErrorKind.INVALID_OPERANDS, "!=", OBJECT_CLASS, "$exception?"),
		error(10, ErrorKind.INVALID_OPERANDS, "==", "$exception?", "Foo"),
		error(13, ErrorKind.INVALID_OPERANDS, "==", "Foo", "Foo"),
		others = arrayOf(foo),
	)

	@Test
	fun `例外を文字に変換すると報告する`() = assertErrors(
		"""
			val e = new Foo()
			val s = "a §e"
			say §e
			say §{new Exception()} b
			§ print(e)
			as("§e"):
			    pass
			val n: Exception? = e
			say §n
			if n is Exception:
			    say §n
			say §{s}
		""",
		error(2, ErrorKind.EXCEPTION_AS_TEXT, "Foo"),
		error(3, ErrorKind.EXCEPTION_AS_TEXT, "Foo"),
		error(4, ErrorKind.EXCEPTION_AS_TEXT, exception),
		error(5, ErrorKind.EXCEPTION_AS_TEXT, "Foo"),
		error(6, ErrorKind.EXCEPTION_AS_TEXT, "Foo"),
		error(9, ErrorKind.NULLABLE_VALUE, "$exception?"),
		error(11, ErrorKind.EXCEPTION_AS_TEXT, exception),
		others = arrayOf(foo),
	)

	@Test
	fun `型の確認、キャスト、参照の比較、nullable 型は、例外でも使える`() = assertCommands(
		"""
			fun name(e: Exception?) -> string:
			    when e:
			        case null:
			            return "null"
			        case is Bar:
			            return "Bar"
			        case is Foo:
			            return "Foo"
			        else:
			            return "other"
			val e: Exception = new Bar()
			val other: Exception = new Foo()
			val none: Exception? = null
			val some: Exception? = new Exception("some")
			say §{name(e)} §{name(other)} §{name(new CommandException())} §{name(none)}
			say §{e is Foo} §{e !is Foo} §{other is Bar} §{e is CommandException}
			val cast = (Foo) e
			say §{cast === e} §{cast !== e} §{e === other} §{none === null}
			say §{none == null} §{some != null} §{none??} §{some??} §{none?.message ?: "none"} §{(some ?: e).message}
			if some != null:
			    say §{some.message}
		""",
		"say Bar Foo other null", "say true false false false", "say true false false true",
		"say true true true false none some", "say some",
		others = arrayOf(foo, bar),
	)

	@Test
	fun `例外のキャストの失敗は、ClassCastException になる`() {
		val kit = load("Test" to "val e: Exception = new Foo()\nsay before\n§ (Bar) e\nsay after", foo, bar)
		val error = kit.runError()
		assertEquals("ClassCastException" to 3, error.kind to error.line)
		assertEquals(listOf("say before"), kit.commands)
	}
}

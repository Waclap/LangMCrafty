// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmInstructionLimitException
import net.waclap.mcvm.interpreter.McvmRuntimeException

/** `static` 変数と、その初期化。 */
class StaticFieldTest : ClassTestKit() {
	@Test
	fun `static 変数の値が、次の実行まで残り、VM を作り直すと初期値に戻る`() {
		val file = "Test" to "class:\n    var static count: int = 10\n§ Test.count += 1\nsay §{Test.count}"
		repeat(2) {
			val kit = load(file)
			repeat(3) { kit.execute("Test") }
			assertEquals(listOf("say 11", "say 12", "say 13"), kit.commands)
		}
	}

	@Test
	fun `static 変数を、クラスの内と外、子クラス、ほかのファイルから読み書きする`() = assertRuns(
		"User" to """
			import a.Counter
			§ Counter.count = 5
			§ a.Counter.count += 2
			say §{Counter.count} §{Counter.count++} §{++Counter.count} §{Counter.count -= 4} §{Special.count}
			val counter = new Counter()
			§ counter.add()
			§ new Special().addTwice()
			say §{Special.count} §{Counter.read()} §{Counter.main()}
			§ Special.count = 0
			say §{Counter.count}
		""",
		"a.Counter" to """
			package a
			class open:
			    var static count = start()
			    val static private step: int = 1
			    fun add():
			        § count += step
			    fun static read() -> int:
			        return count
			    fun static start() -> int:
			        return 1
			return Counter.count * 10 + Counter.step
		""",
		"Special" to """
			import a.Counter
			class:
			    L extends Counter
			    fun addTwice():
			        § add()
			        § count++
		""",
		expected = listOf("say 7 7 9 5 5", "say 8 8 81", "say 0"),
	)

	@Test
	fun `どの型の値も static 変数に入れられる`() = assertCommands(
		"""
			class:
			    var static a: bool = true
			    var static b: char = 'x'
			    var static c: byte = 1b
			    var static d: short = 2s
			    var static e: int = 3
			    var static f: long = 4l
			    var static g: float = 1.5
			    var static h: double = 2.5
			    var static i: string = "text"
			    var static j: Test = new Test(1)
			    var static k: Test? = null
			    val id: int
			    constructor(id: int):
			        § this.id = id
			say §{Test.a} §{Test.b} §{Test.c} §{Test.d} §{Test.e} §{Test.f} §{Test.g} §{Test.h} §{Test.i} §{Test.j.id} §{Test.k??}
			§ Test.a = false
			§ Test.b = 'y'
			§ Test.c++
			§ Test.d *= 2s
			§ Test.e = Test.a ? 1 : 9
			§ Test.f += 5000000000l
			§ Test.g /= 2
			§ Test.h--
			§ Test.i += "!"
			§ Test.k = Test.j = new Test(2)
			say §{Test.a} §{Test.b} §{Test.c} §{Test.d} §{Test.e} §{Test.f} §{Test.g} §{Test.h} §{Test.i} §{Test.j.id} §{Test.k?.id ?: 0}
		""",
		"say true x 1 2 3 4 1.5 2.5 text 1 true",
		"say false y 2 4 9 5000000004 0.75 1.5 text! 2 2",
	)

	@Test
	fun `初期値を、宣言が書かれた順に 1 回だけ計算し、前の変数を使える`() = assertCommands(
		"""
			class:
			    val static a: int = log(1)
			    val own: int = log(9)
			    val static b = log(a + 1)
			    var static c: int = b * 10
			    fun static log(value: int) -> int:
			        say init §value
			        return value
			say main §{Test.a} §{Test.b} §{Test.c}
		""",
		"say init 1", "say init 2", "say main 1 2 20",
	)

	@Test
	fun `static 変数の型を、ほかのファイルの初期値からも決める`() = assertRuns(
		"User" to "say §{A.x + 1} §{A.y.name} §{new B().z}",
		"A" to "class:\n    val static x = B.y * 2\n    val static y = new B()",
		"B" to "class:\n    val static y = 1.5d\n    val name = \"b\"\n    val z = A.x",
		expected = listOf("say 4.0 b 3.0"),
	)

	@Test
	fun `static 変数の読み書きで、get と set を通す`() = assertRuns(
		"User" to """
			§ Game.score = 5
			say §{Game.score} §{Game.score = 200} §{Game.score}
			§ Game.score += 1
			say §{Game.score++} §{Game.score} §{Game.twice} §{Game.phase}
			§ Game.next()
			say §{Game.phase} §{Game.last}
		""",
		"Game" to """
			class:
			    var static score: int = 1000
			        get:
			            return field + 1
			        set(value):
			            § last = value
			            § field = min(value, 100)
			    val static twice: int
			        get -> score * 2
			    var static phase: int = 0
			        set private
			    var static last = 0
			    fun static next():
			        § phase += 1
		""",
		expected = listOf("say 6 200 101", "say 101 101 202 0", "say 1 102"),
	)

	@Test
	fun `static ではないコードから、名前だけで static 変数を使う`() = assertCommands(
		"""
			class:
			    var static made = 0
			    val id: int = ++made
			    val next: int
			        get -> made + 1
			    constructor(size: int = made):
			        § made += 10
			        say §size
			say §{new Test().id} §{new Test().next}
		""",
		"say 0", "say 11", "say 1 23",
	)

	@Test
	fun `初期値の無い static 変数を、値を保存するときだけエラーにする`() = assertErrors(
		"""
			class:
			    var static a: int
			    val static b: string
			    val static c: int
			        get -> 1
			    var static d: int
			        get:
			            return field
			    var static e: int
			        set(value):
			            pass
			    val f: int = 1
			    constructor():
			        § a = 1
		""",
		error(2, ErrorKind.MISSING_FIELD_VALUE, "a"),
		error(3, ErrorKind.MISSING_FIELD_VALUE, "b"),
		error(6, ErrorKind.MISSING_FIELD_VALUE, "d"),
		error(9, ErrorKind.MISSING_FIELD_VALUE, "e"),
	)

	@Test
	fun `static 変数の初期値、get、set の中で、インスタンスのメンバーを使うとエラーにする`() = assertErrors(
		"""
			class open:
			    val count = 1
			    val static a: int = count
			    val static b = count + 1
			    val static c = this
			    val static d: int = f()
			    val static e: string = super.toString()
			    var static g: int = 1
			        get:
			            return count
			        set(value):
			            § this.count
			    fun f() -> int:
			        return a + b
		""",
		error(3, ErrorKind.INSTANCE_IN_STATIC, "count"),
		error(4, ErrorKind.INSTANCE_IN_STATIC, "count"),
		error(5, ErrorKind.INSTANCE_IN_STATIC, "this"),
		error(6, ErrorKind.INSTANCE_IN_STATIC, "f"),
		error(7, ErrorKind.INSTANCE_IN_STATIC, "super"),
		error(10, ErrorKind.INSTANCE_IN_STATIC, "count"),
		error(12, ErrorKind.INSTANCE_IN_STATIC, "this"),
	)

	@Test
	fun `static 変数の正しくない使用を、エラーにする`() = assertFileErrors(
		"Base" to """
			class open:
			    var static a: int = 1
			    val static b: int = 2
			    var static private hidden: int = 3
			    var static protected guarded: int = 4
			    var static limited: int = 5
			        set private
			    constructor():
			        § this.a = 1
			        § b = 1
			    fun f(other: Base):
			        say §{other.a}
			say §a
			§ a = 2
			fun top():
			    § a++
			§ Base.hidden = Base.guarded
		""",
		"Child" to """
			class:
			    L extends Base
			    fun g():
			        say §{hidden} §{guarded}
			        § limited = 1
			        § Child.limited += 1
		""",
		"User" to """
			val base = new Base()
			say §{base.a} §{base?.a ?: 0}
			§ base.a += 1
			§ Base.b++
			say §{Base.hidden}
			say §{Base.guarded}
			§ Base.limited = Base.limited
			say §{Base.unknown}
			§ base.hidden
			§ Base.a.b
			§ Base.a = ""
		""",
		expected = listOf(
			fileError("Base", 9, ErrorKind.STATIC_THROUGH_INSTANCE, "a", "Base.a"),
			fileError("Base", 10, ErrorKind.READ_ONLY_VARIABLE, "b"),
			fileError("Base", 12, ErrorKind.STATIC_THROUGH_INSTANCE, "a", "Base.a"),
			fileError("Base", 13, ErrorKind.MISSING_CLASS_NAME, "a", "Base.a"),
			fileError("Base", 14, ErrorKind.MISSING_CLASS_NAME, "a", "Base.a"),
			fileError("Base", 16, ErrorKind.MISSING_CLASS_NAME, "a", "Base.a"),
			fileError("Child", 4, ErrorKind.INACCESSIBLE_MEMBER, "hidden", "private"),
			fileError("Child", 5, ErrorKind.INACCESSIBLE_MEMBER, "limited", "private"),
			fileError("Child", 6, ErrorKind.INACCESSIBLE_MEMBER, "limited", "private"),
			fileError("User", 2, ErrorKind.STATIC_THROUGH_INSTANCE, "a", "Base.a"),
			fileError("User", 3, ErrorKind.STATIC_THROUGH_INSTANCE, "a", "Base.a"),
			fileError("User", 4, ErrorKind.READ_ONLY_VARIABLE, "b"),
			fileError("User", 5, ErrorKind.INACCESSIBLE_MEMBER, "hidden", "private"),
			fileError("User", 6, ErrorKind.INACCESSIBLE_MEMBER, "guarded", "protected"),
			fileError("User", 7, ErrorKind.INACCESSIBLE_MEMBER, "limited", "private"),
			fileError("User", 8, ErrorKind.UNKNOWN_MEMBER, "Base", "unknown"),
			fileError("User", 9, ErrorKind.INACCESSIBLE_MEMBER, "hidden", "private"),
			fileError("User", 10, ErrorKind.UNSUPPORTED_SYNTAX, "."),
			fileError("User", 11, ErrorKind.TYPE_MISMATCH, "int", "string"),
		),
	)

	@Test
	fun `static 変数の宣言の間違いを、エラーにする`() = assertFileErrors(
		"Named" to "interface:\n    val name: string\n    val static size: int",
		"Base" to "class open:\n    val static a: int = 1\n    val static name: string = \"\"\n        get -> field",
		"Child" to "class:\n    L extends Base\n    val a: int = 1",
		"Own" to "class:\n    L Named\n    val static name: string = \"\"",
		"Mark" to "class:\n    L Named\n    val static override name: string\n        get -> \"\"",
		"Inherited" to "class:\n    L extends Base Named",
		"Other" to """
			class:
			    val static override a: int = 1
			    val static static b: int = 1
			    val static c: int = 1
			    val c: int = 1
			    val static d = Other.e
			    val static e = d
			    val static f: Unknown = 1
			    val static g = null
			    const H = Other.c + 1
			    const I = e
		""",
		expected = listOf(
			fileError("Named", 3, ErrorKind.MISPLACED_MODIFIER, "static", "val"),
			fileError("Child", 3, ErrorKind.INHERITED_NAME, "a", "Base"),
			fileError("Own", 3, ErrorKind.MISPLACED_MODIFIER, "static", "val"),
			fileError("Own", 1, ErrorKind.NOT_IMPLEMENTED, "size", "Named"),
			fileError("Mark", 3, ErrorKind.MISPLACED_MODIFIER, "static", "val"),
			fileError("Mark", 1, ErrorKind.NOT_IMPLEMENTED, "size", "Named"),
			fileError("Inherited", 1, ErrorKind.NOT_IMPLEMENTED, "name", "Named"),
			fileError("Inherited", 1, ErrorKind.NOT_IMPLEMENTED, "size", "Named"),
			fileError("Other", 2, ErrorKind.NOTHING_TO_OVERRIDE, "a"),
			fileError("Other", 3, ErrorKind.DUPLICATE_MODIFIER, "static"),
			fileError("Other", 5, ErrorKind.DUPLICATE_MEMBER, "c"),
			fileError("Other", 6, ErrorKind.UNKNOWN_FIELD_TYPE, "d"),
			fileError("Other", 7, ErrorKind.UNKNOWN_FIELD_TYPE, "e"),
			fileError("Other", 8, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			fileError("Other", 9, ErrorKind.UNKNOWN_NULL_TYPE, "g"),
			fileError("Other", 11, ErrorKind.NOT_CONSTANT),
		),
	)

	@Test
	fun `static 変数のあるファイルが、どの位置で切れていても、例外を外に出さない`() {
		val source = """
			class open:
			    var static a: int = 1
			        get:
			            return field
			        set private (value):
			            § field = value
			    val private static b = Test.a + Other.x
			    fun f():
			        § a += Test.b
			§ Test.a++
			say §{Test.b} §{Other.x}
		""".trimIndent()
		val other = "Other" to "class:\n    L extends Test\n    val static x = Test.a + 1\n    val static y = Test.b"
		for (length in 0..source.length) compileErrors("Test" to source.take(length), other)
	}

	private val tracer = "Trace" to "fun f():\n    pass\nclass:\n    fun static log(text: string) -> int:\n        say §text\n        return 1"

	@Test
	fun `最初の使用の直前に、親クラスから順に 1 回だけ初期化する`() {
		val uses = mapOf(
			"val made = new Child()" to "say Child()",
			"say §{Child.x}" to "say 1",
			"§ Child.x = 2" to null,
			"§ Child.f()" to "say f",
			"§ Child.main()" to "say main",
		)
		for ((use, result) in uses) {
			val source = "say start\nval child: Child? = null\nsay §{child is Child} §{Child.C}\n$use\n$use\nval base = new Base()\nsay end"
			val expected = listOf("say start", "say false 5", "say init Base 1", "say init Base 2", "say init Child") +
				listOfNotNull(result, result) + "say end"
			assertRuns(
				"User" to if (use.startsWith("val made")) source.replaceFirst("$use\n$use", "$use\nval again = new Child()") else source,
				tracer,
				"Base" to "class open:\n    val static a: int = Trace.log(\"init Base 1\")\n    val static b: int = Trace.log(\"init Base 2\")",
				"Child" to """
					class:
					    L extends Base
					    const C = 5
					    var static x: int = Trace.log("init Child")
					    constructor():
					        say Child()
					    fun static f():
					        say f
					say main
				""",
				expected = expected,
			)
		}
	}

	@Test
	fun `直接実行したスクリプトのクラスも、トップレベルのコードより前に初期化する`() = assertCommands(
		"say main\nclass:\n    val static a: int = f()\n    fun static f() -> int:\n        say init\n        return 1",
		"say init", "say main",
	)

	@Test
	fun `初期値を、使った場所の文脈で計算する`() {
		val kit = ScriptTestKit()
		kit.expansions["as @a"] = ScriptTestKit.Expansion.Targets("alice", "bob")
		load("User" to "as(\"@a\"):\n    say §{A.x}", "A" to "class:\n    val static x: int = run(\"init\")", kit = kit).execute("User")
		assertEquals(listOf("server/alice" to "init", "server/alice" to "say 1", "server/bob" to "say 1"), kit.sourcedEvents)
	}

	@Test
	fun `親クラスの初期値が子クラスを使っても、1 回だけ初期化する`() {
		for (first in listOf("Boss", "Monster")) {
			assertRuns(
				"User" to "§ $first.touch()\n§ Boss.count += 1\nsay §{Boss.count} §{Monster.BOSS.name()}",
				tracer,
				"Monster" to """
					class open:
					    val static BOSS: Monster = new Boss()
					    val static last: int = Trace.log("Monster")
					    fun open name() -> string:
					        return "monster"
					    fun static touch():
					        pass
				""",
				"Boss" to """
					class:
					    L extends Monster
					    var static count = Trace.log("Boss")
					    constructor():
					        § count += 10
					    fun override name() -> string:
					        return "boss"
				""",
				expected = listOf("say Boss", "say Monster", "say 12 boss"),
			)
		}
	}

	@Test
	fun `互いに使い合う static 変数で、まだ値の入っていない変数は、型ごとの初めの値になる`() {
		val types = mapOf(
			"bool" to ("true" to "false"), "byte" to ("1b" to "0"), "short" to ("1s" to "0"), "int" to ("1" to "0"),
			"long" to ("1l" to "0"), "float" to ("1" to "0.0"), "double" to ("1" to "0.0"), "string" to ("\"a\"" to "[]"),
		)
		for ((type, values) in types) {
			val (initial, empty) = values
			val shown = if (type == "string") "[§{B.copy}]" else "§{B.copy}"
			assertRuns(
				"User" to "val a = A.value\nsay $shown",
				"A" to "class:\n    val static other: $type = B.copy\n    val static value: $type = $initial",
				"B" to "class:\n    val static copy: $type = A.value",
				expected = listOf("say $empty"),
			)
		}
		assertRuns(
			"User" to "val a = A.value\nsay §{B.copy == '\\u0000'} §{B.isNull}",
			"A" to "class:\n    val static other: char = B.copy\n    val static value: char = 'a'\n    val static object: A? = new A()",
			"B" to "class:\n    val static copy: char = A.value\n    val static isNull: bool = A.object??",
			expected = listOf("say true true"),
		)
	}

	@Test
	fun `互いに使い合う static 変数で、まだ値の入っていないオブジェクトを読み取ると、例外を起こす`() {
		val kit = load(
			"User" to "say start\nsay §{A.value}",
			"A" to "class:\n    val static other: A = B.copy\n    val static value: A = new A()",
			"B" to "class:\n    val static copy: A = A.value",
		)
		val message = "A initialization failed: ClassInitializationException: B initialization failed: " +
			"NullPointerException: field is read before a value is assigned"
		assertEquals(ScriptError("ClassInitializationException", message, "lmc/p/User.lmc", 2), kit.executeError("User"))
	}

	@Test
	fun `初期化に失敗したクラスは、初期値を計算し直さず、使うたびに、使った場所で例外を起こす`() {
		val kit = load(
			"User" to "say user\n§ A.f()",
			"Other" to "say other\nval a = new Child()",
			"A" to """
				class open:
				    val static x: int = fail(0)
				    fun static fail(divisor: int) -> int:
				        say init
				        return 1 / divisor
				    fun static f():
				        pass
			""",
			"Child" to "class:\n    L extends A",
		)
		val cause = "A initialization failed: ArithmeticException: division by zero"
		repeat(2) {
			assertEquals(ScriptError("ClassInitializationException", cause, "lmc/p/User.lmc", 2), kit.executeError("User"))
		}
		assertEquals(
			ScriptError("ClassInitializationException", "Child initialization failed: ClassInitializationException: $cause", "lmc/p/Other.lmc", 2),
			kit.executeError("Other"),
		)
		// スクリプトの中に、使った場所が無い。
		assertEquals(ScriptError("ClassInitializationException", cause, null, null), kit.executeError("A"))
		assertEquals(listOf("say user", "say init", "say user", "say other"), kit.commands)
	}

	@Test
	fun `初期化の失敗を、元の例外の型ではなく ClassInitializationException として捕まえる`() = assertRuns(
		"User" to """
			fun read(count: int):
			    try:
			        try:
			            say §{A.x}
			        catch (e: ArithmeticException):
			            say wrong
			    catch (e: ClassInitializationException):
			        say §count §{e.message}
			§ read(1)
			§ read(2)
			say §{B.x}
		""",
		"A" to "class:\n    val static x: int = fail(0)\n    fun static fail(divisor: int) -> int:\n        return 1 / divisor",
		// 初期値の計算の中で捕まえれば、初期化は失敗しない。
		"B" to "class:\n    val static x: int = get()\n    fun static get() -> int:\n        try:\n            return A.x\n        catch (e: Exception):\n            return 5",
		expected = listOf(
			"say 1 A initialization failed: ArithmeticException: division by zero",
			"say 2 A initialization failed: ArithmeticException: division by zero",
			"say 5",
		),
	)

	@Test
	fun `初期化の失敗のメッセージのうち、元の例外のメッセージは変えない`() {
		val message = "command failed: fail: nothing changed"
		val kit = load("User" to "§ A.x", "A" to "class:\n    val static x: int = runOrThrow(\"fail\")")
		assertEquals("A initialization failed: CommandException: $message", kit.executeError("User").message)
	}

	@Test
	fun `初期値の中の失敗を、初期値が書かれている行で報告する`() {
		val file = "A" to "class:\n    val static text: string = \"\"\n    val static x: int = run(\"invalid\")\n    val static y: int = 1 / x"
		val kit = load("User" to "§ A.x", file)

		val error = kit.executeError("User")

		assertEquals(listOf("lmc/p/A.lmc" to 3), kit.warnings.map { it.path to it.line })
		assertEquals(1, error.line)
		// 例外の位置は、初期化関数の行番号の対応表で調べる。
		val initializer = checkNotNull(checkNotNull(kit.vm.findClass("A")).initializer)
		val exception = McvmRuntimeException("", null, null, null, initializer, 0)
		assertEquals("lmc/p/A.lmc" to 2, kit.compiler.describe(exception).let { it.path to it.line })
	}

	@Test
	fun `初期値の計算が命令数の上限に達すると、実行を打ち切り、その後は例外を起こす`() {
		val kit = load(
			"User" to "§ A.f()\nsay never",
			"A" to "class:\n    val static x: int = loop()\n    fun static loop() -> int:\n        while true:\n            pass\n    fun static f():\n        pass",
			kit = ScriptTestKit(vm = Mcvm.create(maxInstruction = 1000)),
		)
		assertFailsWith<McvmInstructionLimitException> { kit.execute("User") }

		val error = kit.executeError("User")

		assertEquals("ClassInitializationException" to 1, error.kind to error.line)
		assertEquals(emptyList(), kit.commands)
	}

	@Test
	fun `初期化関数が VM の上限を超えると、最初の static 変数の行のエラーにする`() {
		val fields = List(11_000) { "    val static v$it: int = run(\"a\")\n" }.joinToString("")
		assertErrors(
			"class:\n    val own: int = 1\n${fields}fun static():\n    pass",
			error(3, ErrorKind.FUNCTION_TOO_LARGE, "static"),
		)
	}

	private fun ScriptTestKit.execute(className: String) {
		vm.invokeStatic(className, "main()I")
		assertEquals(1, vm.popInt())
	}

	private fun ScriptTestKit.executeError(className: String): ScriptError =
		compiler.describe(assertFailsWith<McvmRuntimeException> { execute(className) })
}

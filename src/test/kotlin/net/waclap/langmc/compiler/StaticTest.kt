// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

/** クラスの `static` のメンバー。 */
class StaticTest : ClassTestKit() {
	@Test
	fun `static の関数を、クラスの内と外、子クラス、ほかのファイルから、インスタンスを作らずに呼び出す`() = assertRuns(
		"User" to """
			import a.Counter
			val made = Counter.create(3)
			say §{made.count} §{a.Counter.twice(value = 4)} §{Counter.twice()} §{Special.twice(5)} §{new Special().read()}
			say §{Counter.create(8).next().count}
			say §{Counter.main()}
		""",
		"a.Counter" to """
			package a
			class open:
			    var count: int = 0
			    fun static create(start: int) -> Counter:
			        val made = new Counter()
			        § made.count = twice(start)
			        return made
			    fun next() -> Counter:
			        return create(count + helper())
			    fun static public twice(value: int = helper() + twice(1)) -> int:
			        return value * 2
			    fun private static helper() -> int:
			        return 1
			fun top() -> int:
			    return Counter.helper() + 10
			return top()
		""",
		"Special" to """
			import a.Counter
			class:
			    L extends Counter
			    fun read() -> int:
			        return twice(6) + own()
			    fun static own() -> int:
			        return twice(100)
		""",
		expected = listOf("say 6 8 6 10 212", "say 34", "say 11"),
	)

	@Test
	fun `static の関数から、トップレベルの関数と定数を使う`() = assertRuns(
		"User" to "§ Test.f()",
		"Test" to "const A = 1\nfun g() -> int:\n    return 2\nclass:\n    fun static f():\n        say §A §{g()} §{h()}\n    fun static h() -> int:\n        return 3",
		expected = listOf("say 1 2 3"),
	)

	@Test
	fun `親と子の、同じ名前の private static の関数を、それぞれのクラスで呼び出す`() = assertRuns(
		"User" to "val c = new Child()\nsay §{c.parent()} §{c.child()} §{Base.open()}",
		"Base" to """
			class open:
			    fun private static f() -> int:
			        return 1
			    fun parent() -> int:
			        return f()
			    fun static open() -> int:
			        return f() + 10
		""",
		"Child" to "class:\n    L extends Base\n    fun private static f() -> int:\n        return 2\n    fun child() -> int:\n        return f()",
		expected = listOf("say 1 2 11"),
	)

	@Test
	fun `static の関数の中の例外を、書かれている行で報告する`() {
		val kit = ScriptTestKit()
		kit.load("class:\n    fun static f(x: int) -> int:\n        return 1 / x\n§ Test.f(0)".withDollars())
		assertEquals(3, kit.runError().line)
	}

	@Test
	fun `static の関数の中で、インスタンスのメンバーを使うとエラーにする`() = assertErrors(
		"""
			class open:
			    val count: int = 1
			    fun f():
			        pass
			    fun static g(x: int = count):
			        § f()
			        § this.f()
			        say §count
			        § count = 2
			        § super.hash()
			        § count.x()
		""",
		error(5, ErrorKind.INSTANCE_IN_STATIC, "count"),
		error(6, ErrorKind.INSTANCE_IN_STATIC, "f"),
		error(7, ErrorKind.INSTANCE_IN_STATIC, "this"),
		error(8, ErrorKind.INSTANCE_IN_STATIC, "count"),
		error(9, ErrorKind.INSTANCE_IN_STATIC, "count"),
		error(10, ErrorKind.INSTANCE_IN_STATIC, "super"),
		error(11, ErrorKind.INSTANCE_IN_STATIC, "count"),
	)

	@Test
	fun `クラスの外の名前だけの呼び出しと、インスタンスを通した呼び出しを、エラーにする`() = assertFileErrors(
		"Base" to """
			class open:
			    val count: int = 1
			    fun static f():
			        pass
			    fun private static hidden():
			        pass
			    fun static protected guarded():
			        pass
			    fun g():
			        § this.f()
			        § f()
			§ f()
			§ Base.hidden()
			fun top():
			    § f()
		""",
		"Child" to """
			class:
			    L extends Base
			    fun g2(x: int = hidden()):
			        § super.f()
			        § guarded()
			§ f()
			§ Child.guarded()
		""",
		"User" to """
			val base = new Base()
			§ base.f()
			§ base?.f()
			§ Base.g()
			§ Base.count = 2
			say §{Base.count}
			§ Base.hidden()
			§ Child.guarded()
			§ Base.unknown()
			§ Base.f
			§ Base.f(1)
		""",
		expected = listOf(
			fileError("Base", 10, ErrorKind.STATIC_THROUGH_INSTANCE, "f", "Base.f"),
			fileError("Base", 12, ErrorKind.MISSING_CLASS_NAME, "f", "Base.f"),
			fileError("Base", 15, ErrorKind.MISSING_CLASS_NAME, "f", "Base.f"),
			fileError("Child", 3, ErrorKind.INACCESSIBLE_MEMBER, "hidden", "private"),
			fileError("Child", 4, ErrorKind.STATIC_THROUGH_INSTANCE, "f", "Base.f"),
			fileError("Child", 6, ErrorKind.MISSING_CLASS_NAME, "f", "Child.f"),
			fileError("User", 2, ErrorKind.STATIC_THROUGH_INSTANCE, "f", "Base.f"),
			fileError("User", 3, ErrorKind.STATIC_THROUGH_INSTANCE, "f", "Base.f"),
			fileError("User", 4, ErrorKind.UNKNOWN_MEMBER, "Base", "g"),
			fileError("User", 5, ErrorKind.UNKNOWN_MEMBER, "Base", "count"),
			fileError("User", 6, ErrorKind.UNKNOWN_MEMBER, "Base", "count"),
			fileError("User", 7, ErrorKind.INACCESSIBLE_MEMBER, "hidden", "private"),
			fileError("User", 8, ErrorKind.INACCESSIBLE_MEMBER, "guarded", "protected"),
			fileError("User", 9, ErrorKind.UNKNOWN_MEMBER, "Base", "unknown"),
			fileError("User", 10, ErrorKind.UNKNOWN_MEMBER, "Base", "f"),
			fileError("User", 11, ErrorKind.TOO_MANY_ARGUMENTS, "f", "0", "1"),
		),
	)

	@Test
	fun `static の関数に書けない修飾子と、本体の無い static の関数を、エラーにする`() = assertErrors(
		"""
			class abstract:
			    fun static open a():
			        pass
			    fun static abstract b()
			    fun static c()
			    fun static override d():
			        pass
		""",
		error(2, ErrorKind.MISPLACED_MODIFIER, "open", "fun"),
		error(4, ErrorKind.MISPLACED_MODIFIER, "abstract", "fun"),
		error(5, ErrorKind.MISSING_BODY, "c"),
		error(6, ErrorKind.NOTHING_TO_OVERRIDE, "d"),
	)

	@Test
	fun `static の関数と親クラスの関数の名前が重なると、エラーにする`() = assertFileErrors(
		"Base" to """
			class open:
			    fun static a():
			        pass
			    fun static b():
			        pass
			    fun open c():
			        pass
		""",
		"Child" to """
			class:
			    L extends Base
			    fun static override a():
			        pass
			    fun b():
			        pass
			    fun static override c():
			        pass
		""",
		"Top" to "class:\n    L extends Base\nfun a():\n    pass",
		expected = listOf(
			fileError("Child", 3, ErrorKind.OVERRIDE_NOT_OPEN, "a", "Base"),
			fileError("Child", 5, ErrorKind.OVERRIDE_NOT_OPEN, "b", "Base"),
			fileError("Child", 7, ErrorKind.MISPLACED_MODIFIER, "static", "fun"),
			fileError("Top", 3, ErrorKind.DUPLICATE_FUNCTION, "a"),
		),
	)

	private val factory = "Factory" to "interface:\n    fun static make(size: int = 5) -> int\n    fun static self() -> Factory"

	@Test
	fun `インターフェースの fun static を、実装するクラスの関数として呼び出す`() = assertRuns(
		"User" to "say §{A.make()} §{B.make(2)} §{AChild.make(3)} §{AChild.self() is A}",
		factory,
		"A" to """
			class open:
			    L Factory
			    fun static override make(size: int) -> int:
			        return size
			    fun static override self() -> Factory:
			        return new A()
		""",
		"B" to """
			class abstract:
			    L Factory
			    fun public override static make(count: int) -> int:
			        return count * 10
			    fun static override self() -> Factory:
			        return new A()
		""",
		"AChild" to "class:\n    L extends A Factory",
		expected = listOf("say 5 20 3 true"),
	)

	@Test
	fun `インターフェースの fun static を正しく実装していないクラスを、エラーにする`() = assertFileErrors(
		factory,
		"None" to "class:\n    L Factory\n    fun f():\n        § make()\n§ None.make()",
		"Part" to "class abstract:\n    L Factory",
		"PartChild" to "class:\n    L extends Part",
		"Unfit" to """
			class:
			    L Factory
			    fun static make(size: int) -> int:
			        return size
			    fun static override self() -> Unfit:
			        return new Unfit()
		""",
		"Instance" to """
			class:
			    L Factory
			    fun override make(size: int) -> int:
			        return size
			    fun protected static override self() -> Factory:
			        return new Instance()
		""",
		"User" to "§ Factory.make()\nfun f(factory: Factory):\n    § factory.make()",
		expected = listOf(
			fileError("None", 1, ErrorKind.NOT_IMPLEMENTED, "make", "Factory"),
			fileError("None", 1, ErrorKind.NOT_IMPLEMENTED, "self", "Factory"),
			fileError("Part", 1, ErrorKind.NOT_IMPLEMENTED, "make", "Factory"),
			fileError("Part", 1, ErrorKind.NOT_IMPLEMENTED, "self", "Factory"),
			fileError("Unfit", 3, ErrorKind.MISSING_OVERRIDE, "make", "Factory"),
			fileError("Unfit", 5, ErrorKind.OVERRIDE_MISMATCH, "self", "Factory", "self() -> Factory"),
			fileError("Instance", 3, ErrorKind.MISSING_MODIFIER, "static", "make"),
			fileError("Instance", 5, ErrorKind.NARROWER_ACCESS, "self", "public"),
			fileError("User", 1, ErrorKind.ABSTRACT_STATIC_CALL, "Factory", "make"),
			fileError("User", 3, ErrorKind.ABSTRACT_STATIC_CALL, "Factory", "make"),
		),
	)

	@Test
	fun `インターフェースの fun static に本体か、書けない修飾子があると、エラーにする`() = assertErrors(
		"interface:\n    fun static f():\n        pass\n    fun static private g()",
		error(2, ErrorKind.UNEXPECTED_BODY, "f"),
		error(4, ErrorKind.MISPLACED_MODIFIER, "private", "fun"),
	)

	@Test
	fun `static の関数を、コンストラクター、フィールドの初期値、get と set の中で、名前だけで呼び出す`() = assertRuns(
		"User" to """
			class:
			    L extends Base
			    val first = one() + two()
			    var value: int = 0
			        get:
			            return field + two()
			        set(size):
			            § field = size * two()
			    constructor(size: int = two()):
			        § super(size + one())
			    fun static two() -> int:
			        return 2
			    fun static hidden() -> int:
			        return 3
			val user = new User()
			§ user.value = 5
			say §{user.base} §{user.first} §{user.value} §{User.hidden()}
		""",
		"Base" to "class open:\n    val base: int\n    constructor(base: int):\n        § this.base = base\n    fun static one() -> int:\n        return 1\n    fun private hidden() -> int:\n        return 100",
		expected = listOf("say 3 3 12 3"),
	)

	@Test
	fun `メソッドを static の関数で上書きすると、override の有無によらず static を報告する`() = assertFileErrors(
		"A" to "class:\n    fun static toString() -> string:\n        return \"\"",
		"B" to "class:\n    fun static override toString() -> string:\n        return \"\"",
		expected = listOf(
			fileError("A", 2, ErrorKind.MISPLACED_MODIFIER, "static", "fun"),
			fileError("B", 2, ErrorKind.MISPLACED_MODIFIER, "static", "fun"),
		),
	)

	@Test
	fun `継承した static の関数も、インターフェースの fun static の実装になる`() = assertRuns(
		"User" to "class:\n    L extends Base I\nsay §{User.make()}",
		"I" to "interface:\n    fun static make() -> int",
		"Base" to "class open:\n    fun static make() -> int:\n        return 1",
		expected = listOf("say 1"),
	)
}

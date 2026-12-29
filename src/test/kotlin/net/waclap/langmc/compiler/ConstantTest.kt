// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively

/** クラスの中に書いた `const`。 */
class ConstantTest : ClassTestKit() {
	@Test
	fun `クラス定数を、クラスの中では名前だけで、外からはクラス名を付けて使う`() = assertRuns(
		"User" to """
			import a.Game
			§ new Game().show()
			say 定員は§{Game.MAX_PLAYERS}人、§{a.Game.HALF}
			val big: double = Game.MAX_PLAYERS
			val x: int = Game.MAX_PLAYERS * 2
			say §big §x §{Game.RATE.format(1)} §{Game.isFull(16)}
		""",
		"a.Game" to """
			package a
			class public:
			    val limit = MAX_PLAYERS
			    const HALF = MAX_PLAYERS / 2
			    const MAX_PLAYERS: int = 16
			    const private PREFIX = "[Game]"
			    const RATE: double = 1
			    fun show(size: int = HALF):
			        say §PREFIX §size §limit §{Game.PREFIX}
			    fun static isFull(count: int) -> bool:
			        return count >= MAX_PLAYERS
			say §{Game.PREFIX}
		""",
		expected = listOf("say [Game] 8 16 [Game]", "say 定員は16人、8", "say 16.0 32 1.0 true"),
	)

	@Test
	fun `クラス定数の値に、ほかのファイルの定数と、演算子や埋め込みを組み合わせた式を使う`() = assertRuns(
		"User" to "say §{C.TEXT} §{A.X} §{I.Y}\nconst TOP = A.X + 1\nsay §TOP",
		"A" to "const BASE = 3\nconst NEXT = BASE + C.ONE\nclass:\n    const X = NEXT * 10 + I.Y",
		"C" to "class:\n    const TEXT = \"<§{A.X}-§{ONE > 0 ? 'y' : 'n'}>\"\n    const ONE = 1",
		"I" to "interface:\n    const Y: int = when C.ONE:\n        case 1 -> 5\n        else -> 6",
		expected = listOf("say <45-y> 45 5", "say 46"),
	)

	@Test
	fun `定数だけを埋め込んだコマンドを、読み込み時に調べる`() {
		val checked = mutableListOf<String>()
		val kit = ScriptTestKit(findCommandError = { command -> null.also { checked += command } })
		kit.load("class:\n    const NAME = \"a\"\nsay §{Test.NAME}".withDollars())
		assertEquals(listOf("say a"), checked)
	}

	@Test
	fun `引数とローカル変数を、同じ名前のクラス定数より優先する`() = assertRuns(
		"User" to "§ new Test().f(1)",
		"Test" to "class:\n    const A = 10\n    const B = 20\n    fun f(A: int):\n        val B = 2\n        say §A §B §{Test.A} §{Test.B}",
		expected = listOf("say 1 2 10 20"),
	)

	@Test
	fun `クラスの外の名前だけの使用と、インスタンスを通した使用を、エラーにする`() = assertFileErrors(
		"Test" to """
			class:
			    const A = 1
			    const private B = 1
			    fun f():
			        say §{this.A}
			say §A
			fun top():
			    say §A
			    § A = 2
		""",
		"User" to "say §{new Test().A}\nsay §{Test.B}\nsay §{Test.C}\n§ Test.A()\nsay §{Test.A.x}",
		expected = listOf(
			fileError("Test", 5, ErrorKind.STATIC_THROUGH_INSTANCE, "A", "Test.A"),
			fileError("Test", 6, ErrorKind.MISSING_CLASS_NAME, "A", "Test.A"),
			fileError("Test", 8, ErrorKind.MISSING_CLASS_NAME, "A", "Test.A"),
			fileError("Test", 9, ErrorKind.MISSING_CLASS_NAME, "A", "Test.A"),
			fileError("User", 1, ErrorKind.STATIC_THROUGH_INSTANCE, "A", "Test.A"),
			fileError("User", 2, ErrorKind.INACCESSIBLE_MEMBER, "B", "private"),
			fileError("User", 3, ErrorKind.UNKNOWN_MEMBER, "Test", "C"),
			fileError("User", 4, ErrorKind.UNKNOWN_MEMBER, "Test", "A"),
			fileError("User", 5, ErrorKind.UNSUPPORTED_SYNTAX, "."),
		),
	)

	@Test
	fun `クラス定数への代入を、エラーにする`() = assertFileErrors(
		"Test" to "class:\n    const A = 1\n    const B = (A = 2)\n    fun f():\n        § A = 2\n        § A++\n        § Test.A += 1",
		"User" to "§ Test.A = 2\n§ Test.A--",
		expected = listOf(
			fileError("Test", 3, ErrorKind.CONSTANT_ASSIGNMENT, "A"),
			fileError("Test", 5, ErrorKind.CONSTANT_ASSIGNMENT, "A"),
			fileError("Test", 6, ErrorKind.CONSTANT_ASSIGNMENT, "A"),
			fileError("Test", 7, ErrorKind.CONSTANT_ASSIGNMENT, "A"),
			fileError("User", 1, ErrorKind.CONSTANT_ASSIGNMENT, "A"),
			fileError("User", 2, ErrorKind.CONSTANT_ASSIGNMENT, "A"),
		),
	)

	@Test
	fun `クラス定数に使えない式と型を、宣言した行で 1 回だけ報告する`() = assertFileErrors(
		"Test" to """
			val variable = 1
			class:
			    const A = 1 / 0
			    const B = f()
			    const C = new Test()
			    const D: Test = new Test()
			    const E = null
			    const F: byte = 1
			    const G = field
			    const H = this.field
			    const I = unknown
			    const J = variable
			    const K = "a" + 1
			    const L2: Unknown = 1
			    const M = new Test().field
			    const N = A + B
			    val field = N
			    fun static f() -> int:
			        return A + G
		""",
		"User" to "say §{Test.A} §{Test.B} §{Test.N}\nconst X = Test.A + 1\nsay §X\nval y: string = Test.D",
		expected = listOf(
			fileError("Test", 3, ErrorKind.DIVISION_BY_ZERO),
			fileError("Test", 4, ErrorKind.NOT_CONSTANT),
			fileError("Test", 5, ErrorKind.INVALID_CONSTANT_TYPE, "Test"),
			fileError("Test", 6, ErrorKind.INVALID_CONSTANT_TYPE, "Test"),
			fileError("Test", 7, ErrorKind.INVALID_CONSTANT_TYPE, "null"),
			fileError("Test", 8, ErrorKind.TYPE_MISMATCH, "byte", "int"),
			fileError("Test", 9, ErrorKind.INSTANCE_IN_STATIC, "field"),
			fileError("Test", 10, ErrorKind.INSTANCE_IN_STATIC, "this"),
			fileError("Test", 11, ErrorKind.UNKNOWN_VARIABLE, "unknown"),
			fileError("Test", 12, ErrorKind.TOP_LEVEL_VARIABLE, "variable"),
			fileError("Test", 13, ErrorKind.INVALID_OPERANDS, "+", "string", "int"),
			fileError("Test", 14, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			fileError("Test", 15, ErrorKind.NOT_CONSTANT),
		),
	)

	@Test
	fun `クラス定数の宣言の間違いを、使った場所にエラーを追加せずに報告する`() {
		val inClass = "\n    fun f():\n        say §{X}\n§ Test.X\nsay §{Test.X}"
		val use = "$inClass §{X}"
		assertErrors("class:\n    const static X = 1", error(2, ErrorKind.MISPLACED_MODIFIER, "static", "const"))
		assertErrors("class:\n    const open X = 1", error(2, ErrorKind.MISPLACED_MODIFIER, "open", "const"))
		assertErrors("class:\n    const X: int$use", error(2, ErrorKind.MISSING_CONSTANT_VALUE, "X"))
		assertErrors("class:\n    const X = 1 2$use", error(2, ErrorKind.UNEXPECTED_TOKEN, "2"))
		assertErrors("class:\n    const X = 1\n        get -> 2", error(3, ErrorKind.INVALID_CLASS_LINE))
		assertErrors("interface:\n    const X: int", error(2, ErrorKind.MISSING_CONSTANT_VALUE, "X"))
		assertErrors("class:\n    const X = 1\n    val X = 2$inClass", error(3, ErrorKind.DUPLICATE_MEMBER, "X"))
		assertErrors("class:\n    val X = 1\n    const X = 1 / 0$inClass", error(3, ErrorKind.DUPLICATE_MEMBER, "X"), error(3, ErrorKind.DIVISION_BY_ZERO))
	}

	@Test
	fun `同じ名前のクラス定数を宣言すると、エラーにする`() = assertFileErrors(
		"I" to "interface:\n    const X = 1\n    const X = 2",
		"C" to "class:\n    L I\n    const Y = I.X",
		expected = listOf(fileError("I", 3, ErrorKind.DUPLICATE_MEMBER, "X")),
	)

	@Test
	fun `循環して参照する定数を、宣言した行で報告する`() = assertFileErrors(
		"A" to "const TOP = B.X\nclass:\n    const X = B.X + 1\n    const SELF = SELF\n    const USER = X + 1\n    const Y = TOP",
		"B" to "class:\n    const X = C.X\n    const Z = LATER\nconst LATER = B.Z",
		"C" to "class:\n    const X = A.X",
		"User" to "say §{A.X} §{A.USER}",
		expected = listOf(
			fileError("A", 3, ErrorKind.CIRCULAR_CONSTANT, "X"),
			fileError("A", 4, ErrorKind.CIRCULAR_CONSTANT, "SELF"),
			fileError("B", 2, ErrorKind.CIRCULAR_CONSTANT, "X"),
			fileError("B", 3, ErrorKind.CIRCULAR_CONSTANT, "Z"),
			fileError("C", 2, ErrorKind.CIRCULAR_CONSTANT, "X"),
		),
	)

	@Test
	fun `クラス定数からトップレベルの定数を使うとき、使わない定数の参照を循環とみなさない`() = assertRuns(
		"User" to "say §{A.X}",
		"A" to "const FIRST = A.X\nconst SECOND = 2\nclass:\n    const X = SECOND + 1\nsay §FIRST",
		expected = listOf("say 3"),
	)

	@Test
	fun `トップレベルの定数の間違いを、クラス定数の行で繰り返さない`() = assertErrors(
		"const A = 1 / 0\nconst B = LATER\nconst LATER = 1\nval D = 1\nconst D = 2\nclass:\n    const X = A\n    const Y = B\n    const Z = D\n    const W = LATER",
		error(1, ErrorKind.DIVISION_BY_ZERO),
		error(2, ErrorKind.UNKNOWN_VARIABLE, "LATER"),
		error(5, ErrorKind.DUPLICATE_VARIABLE, "D"),
	)

	@Test
	fun `親クラスとインターフェースの定数を、子クラスの中で名前だけで使う`() = assertRuns(
		"User" to "§ new Child().show()\nsay §{Child.TOTAL} §{Child.A} §{Child.C}\n§ Middle.main()",
		"Base" to "class open:\n    L I\n    const A = 1\n    const protected B = A + C",
		"I" to "interface:\n    const C = 10",
		"Middle" to "class open:\n    L extends Base\n    const D = B * 2\nsay §{Middle.B}",
		"Child" to """
			class:
			    L extends Middle I
			    const TOTAL = A + B + C + D
			    val field = TOTAL + A
			    fun show(size: int = D):
			        say §A §B §C §D §field §size §{total()}
			    fun static total() -> int:
			        return TOTAL + C
		""",
		expected = listOf("say 1 11 10 22 45 22 54", "say 44 1 10", "say 11"),
	)

	@Test
	fun `見えない定数より、トップレベルと、ほかの継承元の定数を優先する`() = assertRuns(
		"User" to "§ new Child().f()",
		"Base" to "class open:\n    const private A = 1\n    const private B = 2\n    const C = 3",
		"I" to "interface:\n    const A = 10",
		"Child" to "const B = 20\nconst C = 30\nclass:\n    L extends Base I\n    const D = A + B + C\n    fun f():\n        say §A §B §C §D\nsay §C",
		expected = listOf("say 10 20 3 33"),
	)

	@Test
	fun `使えない継承した定数を、エラーにする`() = assertFileErrors(
		"Base" to "class open:\n    const private A = 1\n    const protected B = 1",
		"Child" to """
			class:
			    L extends Base
			    const C = A
			    fun f():
			        say §A
			        § B = 2
			        say §{this.B}
			say §B
			say §A
		""",
		"User" to "say §{Child.B} §{Child.A}",
		expected = listOf(
			fileError("Child", 3, ErrorKind.INACCESSIBLE_MEMBER, "A", "private"),
			fileError("Child", 5, ErrorKind.INACCESSIBLE_MEMBER, "A", "private"),
			fileError("Child", 6, ErrorKind.CONSTANT_ASSIGNMENT, "B"),
			fileError("Child", 7, ErrorKind.STATIC_THROUGH_INSTANCE, "B", "Base.B"),
			fileError("Child", 8, ErrorKind.MISSING_CLASS_NAME, "B", "Child.B"),
			fileError("Child", 9, ErrorKind.INACCESSIBLE_MEMBER, "A", "private"),
			fileError("User", 1, ErrorKind.INACCESSIBLE_MEMBER, "B", "protected"),
			fileError("User", 1, ErrorKind.INACCESSIBLE_MEMBER, "A", "private"),
		),
	)

	@Test
	fun `名前の重なった定数を、使わないかクラス名を付ければ使える`() = assertRuns(
		"User" to "§ new C().f(3)",
		"I" to "interface:\n    const MAX = 1",
		"J" to "interface:\n    const MAX = 2",
		"C" to "class:\n    L I J\n    fun f(MAX: int):\n        say §{I.MAX} §{J.MAX} §MAX",
		expected = listOf("say 1 2 3"),
	)

	@Test
	fun `名前の重なった定数を、クラス名を付けずに使うとエラーにする`() = assertFileErrors(
		"I" to "interface:\n    const MAX = 1\n    const X = 1",
		"J" to "interface:\n    const MAX = 2",
		"Base" to "class open:\n    const MAX = 3\n    val X: int = 3",
		"C" to "class open:\n    L I J\n    const A = MAX\n    fun f():\n        say §MAX\n        § MAX = 1\n        say §{MAX.format(1)}\nsay §MAX",
		"D" to "class:\n    L extends Base J\n    fun static f():\n        say §MAX",
		"E" to "class:\n    L extends C\n    val a = MAX",
		"F" to "class:\n    L extends Base I\n    fun f():\n        say §X §{this.X}",
		"User" to "say §{C.MAX} §{D.MAX} §{Base.MAX}",
		expected = listOf(
			fileError("C", 3, ErrorKind.AMBIGUOUS_CONSTANT, "MAX", "I.MAX, J.MAX"),
			fileError("C", 5, ErrorKind.AMBIGUOUS_CONSTANT, "MAX", "I.MAX, J.MAX"),
			fileError("C", 6, ErrorKind.AMBIGUOUS_CONSTANT, "MAX", "I.MAX, J.MAX"),
			fileError("C", 7, ErrorKind.AMBIGUOUS_CONSTANT, "MAX", "I.MAX, J.MAX"),
			fileError("C", 8, ErrorKind.AMBIGUOUS_CONSTANT, "MAX", "I.MAX, J.MAX"),
			fileError("D", 4, ErrorKind.AMBIGUOUS_CONSTANT, "MAX", "Base.MAX, J.MAX"),
			fileError("E", 3, ErrorKind.AMBIGUOUS_CONSTANT, "MAX", "I.MAX, J.MAX"),
			fileError("F", 4, ErrorKind.AMBIGUOUS_CONSTANT, "X", "Base.X, I.X"),
			fileError("User", 1, ErrorKind.AMBIGUOUS_CONSTANT, "MAX", "I.MAX, J.MAX"),
			fileError("User", 1, ErrorKind.AMBIGUOUS_CONSTANT, "MAX", "Base.MAX, J.MAX"),
		),
	)

	@Test
	fun `親と同じ名前の定数と、トップレベルと重複する定数を、宣言した行で報告する`() = assertFileErrors(
		"Base" to "class open:\n    L I\n    const A = 1\n    const private B = 1",
		"I" to "interface:\n    const C = 1",
		"Child" to "class:\n    L extends Base\n    const A = 2\n    const B = 2\n    const C = 2\n    const D = A + C\n    fun f():\n        say §A §B §C",
		"Direct" to "class:\n    L I\n    const C = 2",
		"Top" to "const X = 1\nclass:\n    const X = 2\n    const Y = 1\n    fun f():\n        say §X §Y\nif true:\n    const Z = 1\nconst Y = 2\nsay §X §Y",
		expected = listOf(
			fileError("Child", 3, ErrorKind.INHERITED_NAME, "A", "Base"),
			fileError("Child", 4, ErrorKind.INHERITED_NAME, "B", "Base"),
			fileError("Child", 5, ErrorKind.INHERITED_NAME, "C", "I"),
			fileError("Direct", 3, ErrorKind.INHERITED_NAME, "C", "I"),
			fileError("Top", 3, ErrorKind.DUPLICATE_MEMBER, "X"),
			fileError("Top", 9, ErrorKind.DUPLICATE_MEMBER, "Y"),
		),
	)

	@Test
	fun `間違いのある親クラスの定数かもしれない名前に、エラーを追加しない`() = assertFileErrors(
		"Child" to "class:\n    L extends Unknown\n    const A = B + 1\n    fun static f() -> int:\n        return C\nsay §{Child.D}",
		expected = listOf(fileError("Child", 2, ErrorKind.UNKNOWN_CLASS, "Unknown")),
	)

	@Test
	fun `継承できない private の定数とフィールドは、同じ名前のクラスやパッケージを隠さない`() {
		val base = "Base" to "class open:\n    const private Config = 1\n    const private a = 1\n    var private Other = 1\n    const private Hidden = 1"
		val config = "Config" to "class:\n    const X = 5\n    fun static g() -> int:\n        return 6"
		val nested = "a.b.C" to "package a.b\nclass public:\n    const X = 7"
		val other = "Other" to "class:\n    const X = 8"
		assertRuns(
			"User" to """
				class:
				    L extends Base
				    const Y = Config.X + a.b.C.X
				    fun f():
				        say §Y §{Config.g()} §{Other.X}
				§ new User().f()
				say §{Config.X} §{a.b.C.X}
			""",
			base, config, nested, other,
			expected = listOf("say 12 6 8", "say 5 7"),
		)
		assertFileErrors(
			"Child" to "class:\n    L extends Base\n    const Y = Hidden.X",
			base,
			expected = listOf(fileError("Child", 3, ErrorKind.INACCESSIBLE_MEMBER, "Hidden", "private")),
		)
	}

	@Test
	fun `インターフェースの private の定数を、そのインターフェースの中だけで使う`() = assertFileErrors(
		"I" to "interface:\n    const private A = 1\n    const B = A + 1",
		"C" to "class:\n    L I\n    const X = B\n    const Y = I.A",
		expected = listOf(fileError("C", 4, ErrorKind.INACCESSIBLE_MEMBER, "A", "private")),
	)

	@Test
	fun `長い文字列の定数の計算を、ほかの定数の値を決めるためにやり直しても、長さの上限を超えない`() {
		fun repeated(name: String) = "§{$name}".repeat(10)
		val long = listOf("L0 = \"${"x".repeat(1000)}\"") + (1..3).map { "L$it = \"${repeated("L${it - 1}")}\"" }
		val sum = (0..11).joinToString(" + ") { "Zm.M$it" }
		val source = "class:\n" + (long + "Z = \"§{L3}y\" == \"\" ? 0 : $sum").joinToString("\n") { "    const $it" } + "\nsay §{User.Z}"
		val others = "Zm" to "class:\n" + (0..11).joinToString("\n") { "    const M$it = $it" }
		assertRuns("User" to source, others, expected = listOf("say 66"))
	}

	@Test
	fun `読み取れない宣言の名前が定数と同じでも、重複としては報告しない`() = assertErrors(
		"class:\n    const X = 2\n    val foo X = 1",
		error(3, ErrorKind.UNEXPECTED_TOKEN, "X"),
	)

	@Test
	fun `static の関数と定数のあるファイルが、どの位置で切れていても、例外を外に出さない`() {
		val test = """
			const TOP = Test.X + 1
			class public:
			    L I
			    const private X: int = Y * 2
			    const Y = (I.Z == 3) ? 1 : 2
			    val field = "§X"
			    fun public static override make(size: int) -> int:
			        return size + X + Test.Y
			    fun f(x: int = Y) -> string:
			        return "§field §{make(x)} §{this.f(Test.make())}"
			say §TOP §{Test.make(2)}
		""".trimIndent()
		val other = "I" to "interface:\n    const Z = Test.W + 1\n    fun static make(size: int = Z) -> int"
		for (end in 0..test.length) compileErrors("Test" to test.take(end), other)
	}

	@Test
	fun `大量の定数が連なっていても、止まらずに計算する`() {
		val count = 5000
		val backward = (0..<count).joinToString("") { "    const C$it = C${it + 1} + 1\n" }
		val top = (1..count).joinToString("") { "const T$it = T${it - 1} + 1\n" }
		val source = "say §{Test.C0} §{Test.T}\nconst T0 = 0\n${top}class:\n$backward    const C$count = 0\n    const T = T$count"
		assertTimeoutPreemptively(Duration.ofSeconds(20)) {
			assertEquals(listOf("say $count $count"), run("Test" to source))
			val circular = compileErrors("Test" to "class:\n$backward    const C$count = C0")
			assertEquals(List(count + 1) { error(it + 2, ErrorKind.CIRCULAR_CONSTANT, "C$it") }, circular)
		}
	}
}

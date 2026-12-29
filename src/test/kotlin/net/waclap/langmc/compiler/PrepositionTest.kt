// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import java.time.Duration
import kotlin.test.Test
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively

class PrepositionTest : ClassTestKit() {
	@Test
	fun `前置詞の付いた引数に、引数名と順番で値を渡す`() = assertCommands(
		"""
			fun summon(type: string, nbt: string = "", [at] position: string = "~ ~ ~", [with] count: int = 1) -> string:
			    return "§type|§nbt|§position|§count"
			fun string.join([with] other: string = "-", [at] at: int = 0) -> string:
			    return "§{this}§other§at"
			class:
			    val x: int
			    constructor([from] x: int = 5):
			        § this.x = x
			    fun add([to] to: int = 10) -> int:
			        return x + to
			    fun static twice([of] x: int = 1) -> int:
			        return x * 2
			say §{summon("a")} §{summon("a", position = "1 2 3")} §{summon("a", "b", "c", 4)}
			say §{"a".join()} §{"a".join("b")} §{"a".join(at = 2)}
			say §{new Test().add()} §{new Test(1).add(2)} §{new Test(x = 2).add(to = 3)} §{Test.twice()} §{Test.twice(x = 4)}
		""",
		"say a||~ ~ ~|1 a||1 2 3|1 a|b|c|4", "say a-0 ab0 a-2", "say 15 3 5 2 8",
	)

	@Test
	fun `前置詞に使った名前を、変数、引数、関数の名前にも使う`() = assertCommands(
		"""
			fun at([at] at: int = 1, [to] a: int = 2, [a] b: int = 3) -> int:
			    return at * 100 + a * 10 + b
			const to = 4
			val a = 5
			val at = 6
			say §{at(at, a = to, b = a)} §{at()}
		""",
		"say 645 123",
	)

	@Test
	fun `デフォルト値の無い前置詞の引数と、前置詞の重複をエラーにする`() = assertErrors(
		"""
			fun f([at] a: int, b: int):
			    pass
			fun g(a: int = 1,
			      [at] b: int):
			    pass
			fun h([at] a: int = 1, [to] b: int = 1,
			      [at] c: int = 1, [at] d: int = 1):
			    pass
			fun int.i([at] a: int):
			    pass
			class:
			    constructor([at] a: int = 1, [at] b: int = 1):
			        pass
			    fun j([at] a: int, [at] b: int = 1):
			        pass
			§ f()
			§ g()
			§ h(1, 2, 3, 4, 5)
			§ 1.i()
			§ new Test("a").j()
		""",
		error(1, ErrorKind.MISSING_PREPOSITION_DEFAULT, "a"),
		error(1, ErrorKind.MISSING_DEFAULT_VALUE, "b"),
		error(4, ErrorKind.MISSING_PREPOSITION_DEFAULT, "b"),
		error(7, ErrorKind.DUPLICATE_PREPOSITION, "at"),
		error(9, ErrorKind.MISSING_PREPOSITION_DEFAULT, "a"),
		error(12, ErrorKind.DUPLICATE_PREPOSITION, "at"),
		error(14, ErrorKind.MISSING_PREPOSITION_DEFAULT, "a"),
		error(14, ErrorKind.DUPLICATE_PREPOSITION, "at"),
	)

	@Test
	fun `前置詞に使えない名前と、書き方の間違いをエラーにする`() {
		val headers = mapOf(
			"[in] a: int = 1" to error(1, ErrorKind.INVALID_NAME, "in"),
			"[_] a: int = 1" to error(1, ErrorKind.INVALID_NAME, "_"),
			"[int] a: int = 1" to error(1, ErrorKind.INVALID_NAME, "int"),
			"[] a: int = 1" to error(1, ErrorKind.UNEXPECTED_TOKEN, "]"),
			"[1] a: int = 1" to error(1, ErrorKind.UNEXPECTED_TOKEN, "1"),
			"[at to] a: int = 1" to error(1, ErrorKind.UNEXPECTED_TOKEN, "to"),
			"[at] [to] a: int = 1" to error(1, ErrorKind.UNEXPECTED_TOKEN, "["),
			"[at]: int = 1" to error(1, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"a [at]: int = 1" to error(1, ErrorKind.UNEXPECTED_TOKEN, "["),
		)
		for ((parameter, expected) in headers) {
			assertErrors("fun f($parameter):\n    pass\n§ f(1)", expected)
			assertErrors("class:\n    constructor($parameter):\n        pass\n§ new Test(1)", expected.copy(line = 2))
		}
		// 読み取れない行の前置詞を、引数の名前として数えない。
		assertErrors(
			"fun f([a] a: int[] = 1, [at] b: int = 1):\n    § print(a)\n    § print(b)",
			error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["),
		)
	}

	@Test
	fun `データクラスの定義フィールドと args では、前置詞をエラーにする`() {
		assertErrors("args: ([at] a: int = 1)\nsay a", error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["))
		assertErrors("data([at] val x: int = 1)", error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["))
		assertErrors("data(val [at] x: int = 1)", error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["))
	}

	@Test
	fun `上書きした関数で、書かれていないデフォルト値を引き継ぐ`() = assertCommands(
		"""
			val a = new A()
			val b: A = new B()
			say §{a.f()} §{b.f()} §{new B().f(to = 3)} §{new C().g()} §{new C().h(2)}
		""",
		"say A 1 2 B 1 2 B 1 3 C 5 C 2",
		others = arrayOf(
			"A" to """
				class open:
				    fun open f([at] a: int = 1, [to] b: int = 2) -> string:
				        return "A §a §b"
			""",
			"B" to """
				class:
				    L extends A
				    fun override f(a: int, [to] to: int) -> string:
				        return "B §a §to"
			""",
			"I" to "interface:\n    fun g([at] a: int = 5) -> string\n    fun h([at] a: int = 6) -> string",
			"C" to """
				class:
				    L I
				    fun override g([with] a: int) -> string:
				        return "C §a"
				    fun override h(a: int) -> string:
				        return "C §a"
			""",
		),
	)

	@Test
	fun `上書きした関数の前置詞の間違いをエラーにする`() = assertFileErrors(
		"A" to """
			class open:
			    fun open f(a: int) -> int:
			        return a
			    fun open g([at] a: int = 1, [to] b: int = 2) -> int:
			        return a
			    fun open h([at] a: int):
			        pass
		""",
		"B" to """
			class:
			    L extends A
			    fun override f([at] a: int) -> int:
			        return a
			    fun override g([to] a: int, b: int) -> int:
			        return a
			    fun override h([at] a: int):
			        pass
			    fun override i([at] a: int):
			        pass
		""",
		// 2 つのインターフェースから引き継いだ前置詞が重なる。
		"I" to "interface:\n    fun f([at] a: int = 1, b: int = 1)",
		"J" to "interface:\n    fun f(a: int = 1, [at] b: int = 1)",
		"C" to "class:\n    L I J\n    fun override f(a: int, b: int):\n        pass",
		"D" to "class:\n    L I J\n    fun override f(a: int, [to] b: int):\n        pass",
		expected = listOf(
			fileError("A", 6, ErrorKind.MISSING_PREPOSITION_DEFAULT, "a"),
			fileError("B", 3, ErrorKind.MISSING_PREPOSITION_DEFAULT, "a"),
			fileError("B", 5, ErrorKind.DUPLICATE_PREPOSITION, "to"),
			fileError("B", 9, ErrorKind.NOTHING_TO_OVERRIDE, "i"),
			fileError("C", 3, ErrorKind.DUPLICATE_PREPOSITION, "at"),
		),
	)

	@Test
	fun `前置詞だけが違う関数を、重複したエラーにする`() = assertErrors(
		"fun f([at] a: int = 1):\n    pass\nfun f([to] a: int = 1):\n    pass",
		error(3, ErrorKind.DUPLICATE_FUNCTION, "f"),
	)

	@Test
	fun `前置詞を付けて引数を渡し、残りの引数を順に当てはめる`() = assertCommands(
		"""
			fun summon(type: string, nbt: string = "", [at] position: string = "~ ~ ~", [with] count: int = 1) -> string:
			    return "§type|§nbt|§position|§count"
			fun log(value: int) -> int:
			    say log §value
			    return value
			fun sub([from] a: int = 0, [by] b: int = 0) -> int:
			    return a - b
			say §{summon("a", at "0 70 0")} §{summon(at "1 2 3", "b", with 2)} §{summon("c", nbt = "n", with 3, at "p")}
			say §{summon(with 4, position = "q", type = "d", "m")} §{summon("e", at "r", "n", 5)}
			say §{sub(by log(1), from log(5))}
			val result = summon(
			    "f",
			    at
			    "s",
			    with 1)
			say §result
		""",
		"say a||0 70 0|1 b||1 2 3|2 c|n|p|3", "say d|m|q|4 e|n|r|5", "say log 1", "say log 5", "say 4", "say f||s|1",
	)

	@Test
	fun `前置詞を、メソッド、拡張関数、コンストラクターで使う`() = assertCommands(
		"""
			fun string.join([with] other: string = "-") -> string:
			    return "§{this}§other"
			val b = new B(from 3)
			say §{"a".join(with "+")} §{b.x} §{b.add(to 4)} §{b?.add(to 5) ?: 0} §{B.twice(of 6)} §{b.sum()} §{new B().x} §{E.ONE.x}
		""",
		"say a+ 6 10 11 12 107 2 7",
		others = arrayOf(
			"A" to """
				class open:
				    val x: int
				    constructor([from] x: int = 5):
				        § this.x = x
				    fun open add([to] to: int = 10) -> int:
				        return x + to
			""",
			"B" to """
				class:
				    L extends A
				    constructor([from] x: int = 1):
				        § super(from x * 2)
				    fun override add(value: int) -> int:
				        return super.add(to value)
				    fun static twice([of] x: int = 1) -> int:
				        return x * 2
				    fun sum() -> int:
				        return add(to 101)
			""",
			"E" to """
				enum:
				    ONE(from 7);
				    val x: int
				    constructor([from] x: int = 5):
				        § this.x = x
			""",
		),
	)

	@Test
	fun `上書きした関数で、引き継いだ前置詞と書き直した前置詞を使う`() = assertCommands(
		"""
			val a: A = new B()
			say §{a.f(at 3, to 4)} §{new B().f(on 3, to 4)}
		""",
		"say B 3 4 B 3 4",
		others = arrayOf(
			"A" to "class open:\n    fun open f([at] a: int = 1, [to] b: int = 2) -> string:\n        return \"A\"",
			"B" to "class:\n    L extends A\n    fun override f([on] a: int, b: int) -> string:\n        return \"B §a §b\"",
		),
	)

	@Test
	fun `前置詞で、同じ名前の関数を選ぶ`() = assertCommands(
		"""
			fun f(x: int, [at] a: int = 0) -> string:
			    return "at §a"
			fun f(x: int, [to] a: string = "") -> string:
			    return "to §a"
			fun f(x: int, [at] a: double = 0) -> string:
			    return "double §a"
			fun print([with] value: int = 0) -> int:
			    return value + 1
			say §{f(1, at 2)} §{f(1, to "b")} §{f(1, at 0.1)} §{print(with 1)}
		""",
		"say at 2 to b double 0.1 2",
	)

	@Test
	fun `引数の先頭に続けて並ぶ値の数で、前置詞と式を見分ける`() = assertCommands(
		"""
			fun f(x: int = 0, [at] a: int = 0) -> string:
			    return "§x:§a"
			fun g(x: bool = false, [at] a: bool = false) -> string:
			    return "§x:§a"
			fun h(x: string = "", [at] a: string = "") -> string:
			    return "§x:§a"
			fun at(x: int) -> int:
			    return x * 10
			fun pos(x: int) -> int:
			    return x + 100
			val at = 5
			val x = 7
			val y = 2
			val b = true
			val p = new Test(3)
			class:
			    val z: int
			    constructor(z: int):
			        § this.z = z
			say §{f(at x)} §{f(at pos(1))} §{f(at x - y)} §{f(at x + y)} §{f(at x * y)} §{f(at p.z)} §{f(at x > y ? 1 : 2)}
			say §{f(at -1)} §{f(at +1)} §{f(at (x))} §{f(at (x) - 1)} §{f(at)} §{f(at * 2)} §{f(p.z)} §{f(b ? x : y)}
			say §{f(at 3)} §{f(at ~x)} §{f(at if (b) 1 else 2)} §{f(at new Test(8).z)} §{f(at at)} §{f(at at (1))}
			say §{g(at !(y == 7))} §{g(at true)} §{g(at p is Test)} §{g(at x == 7)} §{g(b)} §{g(p !is Test)} §{h(at "a")} §{h(at "a" + "b")}
		""",
		"say 0:7 0:101 0:5 0:9 0:14 0:3 0:1", "say 4:0 6:0 70:0 69:0 5:0 10:0 3:0 7:0",
		"say 0:3 0:-8 0:1 0:8 0:5 0:10", "say false:true false:true false:true false:true true:false false:false :a :ab",
	)

	@Test
	fun `前置詞の後の、まだ対応していない式を、そのことを示すエラーにする`() {
		val calls = mapOf(
			"f(at :{1})" to ":", "f(at {1})" to "{", "f(at[0])" to "[",
		)
		for ((call, text) in calls) assertErrors("§ $call", error(1, ErrorKind.UNSUPPORTED_SYNTAX, text))
		assertErrors("§ f(b = at x)", error(1, ErrorKind.UNEXPECTED_TOKEN, "x"))
	}

	@Test
	fun `無い前置詞と、2 回以上指定した引数をエラーにする`() = assertErrors(
		"""
			fun f(x: int, [at] a: int = 0, [to] b: int = 0):
			    pass
			§ f(1, on 2)
			§ f(1, at 2,
			    at 3)
			§ f(1, at 2, a = 3)
			§ f(1, a = 2, at 3)
			§ f(at 2)
			§ f(1, at 2, to 3, 4)
			§ f(1, at "a")
			§ print(value 1)
			§ f(1, at none)
			§ none(at 1)
			fun g([at] a: int = 0):
			    pass
			fun g([to] a: string = ""):
			    pass
			§ g(on 1)
			§ g(at "a")
		""",
		error(3, ErrorKind.UNKNOWN_PREPOSITION, "f", "on"),
		error(5, ErrorKind.DUPLICATE_ARGUMENT, "f", "a"),
		error(6, ErrorKind.DUPLICATE_ARGUMENT, "f", "a"),
		error(7, ErrorKind.DUPLICATE_ARGUMENT, "f", "a"),
		error(8, ErrorKind.MISSING_ARGUMENT, "f", "x"),
		error(9, ErrorKind.TOO_MANY_ARGUMENTS, "f", "3", "4"),
		error(10, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(11, ErrorKind.UNKNOWN_PREPOSITION, "print", "value"),
		error(12, ErrorKind.UNKNOWN_VARIABLE, "none"),
		error(13, ErrorKind.UNKNOWN_FUNCTION, "none"),
		error(18, ErrorKind.NO_MATCHING_FUNCTION, "g", "int", "g([at] a: int), g([to] a: string)"),
		error(19, ErrorKind.NO_MATCHING_FUNCTION, "g", "string", "g([at] a: int), g([to] a: string)"),
	)

	@Test
	fun `前置詞の付いた呼び出しを深く入れ子にしても、読む時間が指数的に増えない`() {
		val depth = 100
		assertTimeoutPreemptively(Duration.ofSeconds(10)) {
			assertCommands(
				"fun f([at] a: int = 0) -> int:\n    return a + 1\nsay §{${"f(at ".repeat(depth)}0${")".repeat(depth)}}", "say $depth",
			)
			// 続けて並ぶ値が多くても、引数ごとに 1 回だけ数える。
			assertErrors("§ f(${"a ".repeat(20001)})", error(1, ErrorKind.NESTING_TOO_DEEP, "256"))
		}
	}
}

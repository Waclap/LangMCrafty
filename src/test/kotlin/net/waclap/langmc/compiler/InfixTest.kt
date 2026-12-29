// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test

class InfixTest : ClassTestKit() {
	@Test
	fun `infix 関数を、演算子の形と、名前の形で呼び出す`() = assertCommands(
		"""
			fun infix int.sub(b: int) -> int:
			    return this - b
			fun infix double.scale(k: double) -> double:
			    return this * k
			val a = new Test(2)
			val b = new Test(5)
			val i: I = b
			say §{a dot b} §{a.dot(b)} §{b.minus2(a)} §{b minus2 a} §{i join "x"} §{i.join("y")}
			say §{7 sub 3} §{7.sub(3)} §{0.1 scale 3}
			class:
			    L I
			    val x: int
			    constructor(x: int):
			        § this.x = x
			    fun infix dot(other: Test) -> int:
			        return x * other.x
			    fun infix Test.minus2(other: Test) -> int:
			        return this.x - other.x
			    fun override infix join(text: string) -> string:
			        return "§x§text"
		""",
		"say 10 10 3 3 5x 5y", "say 4 4 0.30000000000000004",
		others = arrayOf("I" to "interface:\n    fun infix join(text: string) -> string"),
	)

	@Test
	fun `infix 関数を、「＊」と同じ優先順位の左結合で読む`() = assertCommands(
		"""
			fun infix int.sub(b: int) -> int:
			    return this - b
			val n = 10
			val m = 3
			say §{n sub m sub 2} §{1 + 2 sub 3 * 4} §{2 * 5 sub 1} §{n sub 2 ** 3} §{n sub m + n sub m} §{n - n sub m}
			say §{-n sub m} §{n sub -m} §{n sub (m)} §{n sub ~m} §{n sub m == 7} §{n sub m > 7 ? 1 : 2} §{n sub (m sub 2)}
			val result = (n
			    sub m)
			say §result
		""",
		"say 5 -3 9 2 14 3", "say -13 13 7 14 true 2 9", "say 7",
	)

	@Test
	fun `infix 関数の式を、引数にそのまま書く`() = assertCommands(
		"""
			fun f(x: int = 0, [at] a: int = 0) -> string:
			    return "§x:§a"
			fun infix int.sub(b: int) -> int:
			    return this - b
			fun infix int.pick(b: bool) -> int:
			    return b ? this : 0
			val at = 9
			val n = 5
			val m = 3
			val b = true
			say §{f(n sub m)} §{f(at n sub m)} §{f(n sub m sub 1)} §{f(n sub 1)} §{f(n sub m, at n sub 1)} §{f(at sub m)} §{f(at at sub m)}
			say §{f((n sub -m))} §{f(at n pick !b)} §{f(n pick b)} §{f(x = n sub m)} §{f(at 8 sub 1)}
		""",
		"say 2:0 0:2 1:0 4:0 2:4 6:0 0:6", "say 8:0 0:0 5:0 2:0 0:7",
	)

	@Test
	fun `infix 関数を、名前での呼び出しと同じ規則で選び、左右を順に 1 回ずつ計算する`() = assertCommands(
		"""
			fun infix string.add(b: int) -> string:
			    return "int"
			fun infix string.add(b: double) -> string:
			    return "double §b"
			fun infix string.add(b: Object) -> string:
			    return "Object"
			fun log(text: string) -> string:
			    say log §text
			    return text
			fun number() -> int:
			    say number
			    return 1
			say §{"a" add 1} §{"a" add 0.1} §{"a" add new Test()} §{new Test() add 1}
			say §{log("a") add number()}
			class:
			    fun infix add(b: int) -> string:
			        return "method"
			fun infix Test.add(b: int) -> string:
			    return "extension"
		""",
		"say int double 0.1 Object method", "say log a", "say number", "say int",
	)

	@Test
	fun `infix を付けられない関数を、エラーにする`() {
		val headers = listOf(
			"f() -> int", "f(a: int)", "f(a: int, b: int) -> int", "f(a: int, b: int = 1) -> int", "f(a: int) -> int, int",
		)
		for (header in headers) {
			assertErrors("interface:\n    fun infix $header", error(2, ErrorKind.INVALID_INFIX, "f"))
			assertErrors("fun infix string.$header:\n    throw new Exception(\"\")", error(1, ErrorKind.INVALID_INFIX, "f"))
		}
		assertErrors("fun infix f(a: int) -> int:\n    return a\n§ f(1)", error(1, ErrorKind.INVALID_INFIX, "f"))
		assertErrors("class:\n    fun static infix f(a: int) -> int:\n        return a", error(2, ErrorKind.INVALID_INFIX, "f"))
		assertErrors("interface:\n    fun static infix f(a: int) -> int", error(2, ErrorKind.INVALID_INFIX, "f"))
		assertErrors(
			"class:\n    fun infix f() -> int:\n        return 1\nval t = new Test()\n§ t.f(1)\n§ t f 1", error(2, ErrorKind.INVALID_INFIX, "f"),
		)
	}

	@Test
	fun `上書きの元に infix があれば、上書きする側にも必要とする`() = assertFileErrors(
		"I" to "interface:\n    fun infix f(a: int) -> int\n    fun infix operator plus(a: int) -> int",
		"B" to """
			class:
			    L I
			    fun override f(a: int) -> int:
			        return a
			    fun override operator plus(a: int) -> int:
			        return a
		""",
		expected = listOf(
			fileError("B", 3, ErrorKind.MISSING_MODIFIER, "infix", "f"),
			fileError("B", 5, ErrorKind.MISSING_MODIFIER, "infix", "plus"),
		),
	)

	@Test
	fun `infix 関数の使い方の間違いをエラーにする`() = assertErrors(
		"""
			fun string.plain(a: int) -> int:
			    return a
			fun infix string.twice(a: int) -> int:
			    return a
			val t = new Test()
			val n: Test? = t.find()
			§ t dot 1
			§ "a" plain 1
			§ n mul 1
			§ n dot 1
			§ n none 1
			§ t none 1
			§ 1 none "a"
			§ t mul "a"
			§ null twice 1
			§ "a" twice missing
			class:
			    fun dot(a: int) -> int:
			        return a
			    fun infix mul(a: int) -> int:
			        return a
			    fun find() -> Test?:
			        return null
			    fun static dot2(a: int) -> int:
			        return a
			§ t dot2 1
		""",
		error(7, ErrorKind.MISSING_FUNCTION_MODIFIER, "infix", "dot"),
		error(8, ErrorKind.MISSING_FUNCTION_MODIFIER, "infix", "plain"),
		error(9, ErrorKind.NULLABLE_VALUE, "Test?"),
		error(10, ErrorKind.MISSING_FUNCTION_MODIFIER, "infix", "dot"),
		error(11, ErrorKind.INVALID_OPERANDS, "none", "Test?", "int"),
		error(12, ErrorKind.INVALID_OPERANDS, "none", "Test", "int"),
		error(13, ErrorKind.INVALID_OPERANDS, "none", "int", "string"),
		error(14, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(15, ErrorKind.INVALID_OPERANDS, "twice", "null", "int"),
		error(16, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		error(26, ErrorKind.INVALID_OPERANDS, "dot2", "Test", "int"),
	)

	@Test
	fun `infix 関数の式として読めない書き方を、エラーにする`() {
		val sources = mapOf(
			"§ 1 mul" to error(1, ErrorKind.UNEXPECTED_TOKEN, "mul"),
			"§ 1 mul 1 = 2" to error(1, ErrorKind.INVALID_ASSIGNMENT_TARGET, "="),
			"§ 1 mul * 2" to error(1, ErrorKind.UNEXPECTED_TOKEN, "mul"),
			"§ 1 mul 2 3" to error(1, ErrorKind.UNEXPECTED_TOKEN, "3"),
			"§ 1 mul -" to error(1, ErrorKind.UNEXPECTED_END),
			"§ 1 is 2" to error(1, ErrorKind.UNEXPECTED_TOKEN, "2"),
		)
		for ((source, expected) in sources) assertErrors(source, expected)
	}

	@Test
	fun `アクセス修飾子で使えない infix 関数を、エラーにする`() = assertErrors(
		"val a = new A()\n§ a dot 1\n§ a mul 1",
		error(2, ErrorKind.INACCESSIBLE_MEMBER, "dot", "private"),
		others = arrayOf(
			"A" to """
				class:
				    fun private infix dot(a: int) -> int:
				        return a
				    fun private infix mul(a: string) -> int:
				        return 1
				    fun infix mul(a: int) -> int:
				        return a
			""",
		),
	)

	@Test
	fun `ほかのファイルの間違いのために infix 関数が分からなければ、エラーを追加しない`() = assertFileErrors(
		"User" to "§ 1 dot 2\nval b = new B()\n§ b dot 2\n§ b dot 3 + 1",
		"A" to "class:\n    fun infix int.dot(a: Missing) -> int:\n        return 1",
		"B" to "class:\n    fun infix dot(a: Missing) -> int:\n        return 1",
		expected = listOf(fileError("A", 2, ErrorKind.UNKNOWN_CLASS, "Missing"), fileError("B", 2, ErrorKind.UNKNOWN_CLASS, "Missing")),
	)

	@Test
	fun `infix 関数の式の中の代入で、null の確認の結果を取り消す`() = assertErrors(
		"""
			fun infix int.sub(b: int) -> int:
			    return this - b
			var p: Test? = new Test()
			if p != null:
			    while true:
			        say §{p.x}
			        § 1 sub ((p = null)?? ? 1 : 2)
			class:
			    val x = 1
		""",
		error(6, ErrorKind.NULLABLE_VALUE, "Test?"),
	)
}

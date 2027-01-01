// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test

class ExtensionPropertyTest : ClassTestKit() {
	@Test
	fun `トップレベルとクラスの中に、拡張プロパティを書く`() {
		val members = """
			val string.quoted: string
			    get -> "'" + this + "'"
			var private a.b.Monster.percent: int
			    get:
			        return 1
			    set private (value):
			        pass
		""".trimIndent()
		val indented = members.prependIndent("    ")
		for (definition in listOf("class:\n", "data(val x: int):\n", "enum:\n    A, B;\n")) {
			assertCommands("$members\n$definition$indented\nsay ok", "say ok", others = arrayOf("a.b.Monster" to "package a.b\nclass:\n    pass"))
		}
	}

	@Test
	fun `拡張プロパティの get と set の中の構文の間違いを、エラーにする`() {
		val property = """
			var string.x: int
			    get -> 1 +
			    set (value):
			        say §{
			    say a
		""".trimIndent()
		val expected = listOf(ErrorKind.UNEXPECTED_END to 2, ErrorKind.UNCLOSED_EMBEDDING to 4, ErrorKind.INVALID_CLASS_LINE to 5)
		fun errors(offset: Int) = expected.map { (kind, line) -> error(line + offset, kind) }.toTypedArray()
		assertErrors(property, *errors(0))
		for (definition in listOf("class:", "data(val a: int):", "enum:\n    A;")) {
			assertErrors("$definition\n${property.prependIndent("    ")}", *errors(definition.lines().size))
		}
	}

	@Test
	fun `書けない場所の拡張プロパティを、宣言の行のエラーだけにする`() {
		val property = "var private string.x: int = 1\n    get -> this.unknown\n    set (value):\n        § unknown = value"
		val blocks = listOf(
			"fun f():", "if true:", "if false:\n    pass\nelse:", "while true:", "try:\n    pass\ncatch (e: Exception):", "as(\"@a\"):",
			"when 1:\n    case 1:", "class:\n    constructor():", "class:\n    fun f():", "class:\n    val a: int\n        get:",
			"data(val a: int):\n    init:", "interface:",
		)
		for (block in blocks) {
			val last = block.lines().last()
			val indent = last.takeWhile { it == ' ' } + "    "
			// 値を返す `get` の中でも、ほかのエラーが出ないようにする。
			val end = if ("get:" in last) "\n${indent}return 1" else ""
			assertErrors(
				"$block\n${property.prependIndent(indent)}$end",
				error(block.lines().size + 1, ErrorKind.MISPLACED_EXTENSION_PROPERTY, "x"),
			)
		}
		assertErrors("when 1:\n${property.prependIndent("    ")}\n    case 1:\n        pass", error(2, ErrorKind.INVALID_WHEN_LINE))
		assertErrors("interface:\n    val string?.x: int\n    val a: int", error(2, ErrorKind.MISPLACED_EXTENSION_PROPERTY, "x"))
	}

	@Test
	fun `拡張プロパティの間違いを、外側の代入の検査に影響させない`() {
		assertErrors(
			"""
				var a: int
				val string.x y: int
				    get -> 1
				say §a
			""",
			error(2, ErrorKind.UNEXPECTED_TOKEN, "y"), error(4, ErrorKind.UNASSIGNED_VARIABLE, "a"),
		)
		assertErrors(
			"""
				fun f() -> int:
				    var a: int
				    val string.x: int
				        get -> 1
				    return a
			""",
			error(3, ErrorKind.MISPLACED_EXTENSION_PROPERTY, "x"), error(5, ErrorKind.UNASSIGNED_VARIABLE, "a"),
		)
	}

	@Test
	fun `拡張プロパティの行の構文の間違いを、エラーにする`() {
		val headers = mapOf(
			"val string.: int" to error(1, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"val string.if: int" to error(1, ErrorKind.INVALID_NAME, "if"),
			"val if.x: int" to error(1, ErrorKind.UNEXPECTED_TOKEN, "if"),
			"val string.x int" to error(1, ErrorKind.UNEXPECTED_TOKEN, "int"),
			"val string.x, y: int" to error(1, ErrorKind.UNEXPECTED_TOKEN, ","),
			"val string.x:" to error(1, ErrorKind.UNEXPECTED_END),
			"val string.x: int =" to error(1, ErrorKind.UNEXPECTED_END),
			"val string.x: int get -> 1" to error(1, ErrorKind.UNEXPECTED_TOKEN, "get"),
			"val private public string.x: int" to error(1, ErrorKind.CONFLICTING_MODIFIERS, "private", "public"),
		)
		for ((header, expected) in headers) assertSyntaxError(header, expected)
	}

	@Test
	fun `まだ対応していない型の拡張プロパティを、エラーにする`() {
		val headers = mapOf(
			"val string[].x: int" to "[", "val Box?[].x: int" to "[", "val a.Box<int>.x: int" to "<", "val Map<int, a.Box>.x: int" to "<",
			"val <T> Box.x: int" to "<", "val string.x<T>: int" to "<", "val ((int) -> int).x: int" to "(",
			"val string.x: int[]" to "[", "val string.x: Box<int>" to "<",
		)
		for ((header, text) in headers) assertSyntaxError(header, error(1, ErrorKind.UNSUPPORTED_SYNTAX, text))
	}

	/** [header] の拡張プロパティのエラーが、トップレベルでもクラスの中でも [expected] だけであることを確かめる。[expected] の行番号は 1 とする。 */
	private fun assertSyntaxError(header: String, expected: CompileError) {
		assertErrors("$header\n    get -> 1", expected)
		assertErrors("class:\n    $header\n        get -> 1", expected.copy(line = 2))
	}

	@Test
	fun `拡張プロパティではない宣言のエラーを変えない`() {
		assertErrors(
			"""
				interface:
				    var a: int
				        get -> 1
				    var b: int = "a".c
				    val d: int = "a".c
				    const E.f: int = 1
			""",
			error(2, ErrorKind.INVALID_CLASS_LINE),
			error(4, ErrorKind.INVALID_CLASS_LINE),
			error(5, ErrorKind.INVALID_CLASS_LINE),
			error(6, ErrorKind.UNEXPECTED_TOKEN, "."),
		)
		val lines = mapOf(
			"val a" to error(1, ErrorKind.MISSING_TYPE_AND_VALUE, "a"),
			"val a b" to error(1, ErrorKind.UNEXPECTED_TOKEN, "b"),
			"val a b.c: int" to error(1, ErrorKind.UNEXPECTED_TOKEN, "b"),
			"val a: b.C = 1" to error(1, ErrorKind.UNKNOWN_CLASS, "b.C"),
			"const a.b: int = 1" to error(1, ErrorKind.UNEXPECTED_TOKEN, "."),
		)
		for ((line, expected) in lines) {
			assertErrors(line, expected)
			assertErrors("class:\n    $line", expected.copy(line = 2))
		}
	}
}

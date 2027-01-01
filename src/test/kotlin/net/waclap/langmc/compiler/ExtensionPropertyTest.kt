// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test

class ExtensionPropertyTest : ClassTestKit() {
	@Test
	fun `トップレベルとクラスの中に、拡張プロパティを書く`() {
		val topLevel = """
			val string.quoted: string
			    get -> "'" + this + "'"
			var a.b.Monster.percent: int
			    get:
			        return 1
			    set (value):
			        pass
		""".trimIndent()
		val members = """
			val int.quoted: string
			    get -> "'" + this + "'"
			var private a.b.Monster.level: int
			    get:
			        return 1
			    set private (value):
			        pass
			val public a.b.Named.label: string
			    get -> "a"
		""".trimIndent().prependIndent("    ")
		val others = arrayOf("a.b.Monster" to "package a.b\nclass:\n    pass", "a.b.Named" to "package a.b\ninterface:\n    pass")
		for (definition in listOf("class:\n", "data(val x: int):\n", "enum:\n    A, B;\n")) {
			assertCommands("$topLevel\n$definition$members\nsay ok", "say ok", others = others)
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
		)
		for ((header, expected) in headers) assertSyntaxError(header, expected)
		val property = "val private public string.x: int\n    get -> 1"
		val conflict = error(1, ErrorKind.CONFLICTING_MODIFIERS, "private", "public")
		assertErrors(property, conflict, error(1, ErrorKind.MISPLACED_MODIFIER, "private", "val"))
		assertErrors("class:\n${property.prependIndent("    ")}", conflict.copy(line = 2))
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
	fun `拡張プロパティの宣言の間違いを、エラーにする`() {
		val get = "\n    get -> 1"
		val set = "\n    set (value):\n        pass"
		val declarations = mapOf(
			"val string?.x: int$get" to listOf(error(1, ErrorKind.NULLABLE_RECEIVER, "string?")),
			"val Unknown?.x: int$get" to listOf(error(1, ErrorKind.NULLABLE_RECEIVER, "Unknown?")),
			"val Unknown.x: int$get" to listOf(error(1, ErrorKind.UNKNOWN_CLASS, "Unknown")),
			"val string.x: int = 1$get" to listOf(error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "x")),
			"val string.x = 1$get" to listOf(error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "x")),
			"val string.x$get" to listOf(error(1, ErrorKind.MISSING_PROPERTY_TYPE, "x")),
			"val string.x: Unknown$get" to listOf(error(1, ErrorKind.UNKNOWN_CLASS, "Unknown")),
			"val string.x: int" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, "x", "get")),
			"val string.x: int\n    get" to listOf(error(2, ErrorKind.MISSING_BLOCK_COLON)),
			"var string.x: int" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, "x", "get"), error(1, ErrorKind.MISSING_ACCESSOR, "x", "set")),
			"var string.x: int$get" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, "x", "set")),
			"var string.x: int$get\n    set" to listOf(error(3, ErrorKind.UNEXPECTED_END)),
			"var string.x: int$set" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, "x", "get")),
			"val string.x: int$get$set" to listOf(error(3, ErrorKind.INVALID_ACCESSOR, "set")),
			"val string.x: int$get$get" to listOf(error(3, ErrorKind.INVALID_ACCESSOR, "get")),
			"var string.x: int$get$set$set" to listOf(error(5, ErrorKind.INVALID_ACCESSOR, "set")),
			"val string.x: int\n    get private -> 1" to listOf(error(2, ErrorKind.MISPLACED_MODIFIER, "private", "get")),
			"var string.x: int$get\n    set static (value):\n        pass" to listOf(error(3, ErrorKind.MISPLACED_MODIFIER, "static", "set")),
			"val static string.x: int$get" to listOf(error(1, ErrorKind.MISPLACED_MODIFIER, "static", "val")),
			"val open string.x: int$get" to listOf(error(1, ErrorKind.MISPLACED_MODIFIER, "open", "val")),
			"var abstract string.x: int$get$set" to listOf(error(1, ErrorKind.MISPLACED_MODIFIER, "abstract", "var")),
			"val override string.x: int$get" to listOf(error(1, ErrorKind.MISPLACED_MODIFIER, "override", "val")),
			// 前の 4 つの間違いは 1 つだけ、残りはすべて報告する。
			"var static string?.x = 1" to listOf(
				error(1, ErrorKind.NULLABLE_RECEIVER, "string?"),
				error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "x"),
				error(1, ErrorKind.MISSING_ACCESSOR, "x", "get"),
				error(1, ErrorKind.MISSING_ACCESSOR, "x", "set"),
				error(1, ErrorKind.MISPLACED_MODIFIER, "static", "var"),
			),
		)
		for ((declaration, expected) in declarations) {
			assertErrors(declaration, *expected.toTypedArray())
			for (definition in listOf("class:", "data(val a: int):", "enum:\n    A;")) {
				val offset = definition.lines().size
				assertErrors(
					"$definition\n${declaration.prependIndent("    ")}",
					*expected.map { it.copy(line = it.line + offset) }.toTypedArray(),
				)
			}
		}
	}

	@Test
	fun `処理の無い set private を、処理の書かれた set とはみなさない`() {
		val property = "class:\n    var string.x: int\n        get -> 1\n        set private"
		assertErrors(property, error(2, ErrorKind.MISSING_ACCESSOR, "x", "set"))
		assertErrors("$property\n        set (value):\n            pass", error(5, ErrorKind.INVALID_ACCESSOR, "set"))
	}

	@Test
	fun `トップレベルの拡張プロパティのアクセス修飾子を、エラーにする`() {
		for (access in listOf("public", "protected", "private")) {
			assertErrors("val $access string.x: int\n    get -> 1", error(1, ErrorKind.MISPLACED_MODIFIER, access, "val"))
			val setter = "var string.x: int\n    get -> 1\n    set $access (value):\n        pass"
			assertErrors(setter, error(3, ErrorKind.MISPLACED_MODIFIER, access, "set"))
			assertCommands("class:\n${setter.prependIndent("    ")}\n    val $access int.x: int\n        get -> 1\nsay ok", "say ok")
		}
	}

	@Test
	fun `拡張する型と名前が同じ拡張プロパティを、エラーにする`() {
		val types = arrayOf("a.Animal" to "package a\nclass open:\n    pass")
		assertErrors(
			"""
				import a.Animal
				val string.x: int
				    get -> 1
				val a.Animal.x: int
				    get -> 1
				class:
				    val string.x: string
				        get -> "a"
				    var int.x: int
				        get -> 1
				        set (value):
				            pass
				    val int.x: int = 1
				        get -> 1
				val Animal.x: int
				    get -> 1
			""",
			error(7, ErrorKind.DUPLICATE_EXTENSION_PROPERTY, "string.x"),
			error(13, ErrorKind.DUPLICATE_EXTENSION_PROPERTY, "int.x"),
			error(13, ErrorKind.STORED_EXTENSION_PROPERTY, "x"),
			error(15, ErrorKind.DUPLICATE_EXTENSION_PROPERTY, "a.Animal.x"),
			others = types,
		)
		// 拡張する型が分からなければ、同じ型かどうかも分からない。
		assertErrors(
			"val Unknown.x: int\n    get -> 1\nval Unknown.x: int\n    get -> 1",
			error(1, ErrorKind.UNKNOWN_CLASS, "Unknown"), error(3, ErrorKind.UNKNOWN_CLASS, "Unknown"),
		)
	}

	@Test
	fun `型の違う拡張プロパティ、拡張関数、メンバーと、同じ名前を付けられる`() = assertCommands(
		"""
			val string.x: int
			    get -> 1
			val int.x: int
			    get -> 1
			fun string.x() -> int:
			    return 2
			class:
			    val x: int = 3
			    val long.x: int
			        get -> 1
			    val Test.x: int
			        get -> 1
			    fun int.x() -> int:
			        return 4
			    fun x() -> int:
			        return 5
			say §{"a".x()} §{new Test().x} §{new Test().x()}
		""",
		"say 2 3 5",
	)

	@Test
	fun `拡張プロパティを、データクラスと列挙型で自動で作る関数に含めない`() {
		val property = "\n    val string.extra: int\n        get -> 1\n    var Test.x: int\n        get -> 1\n        set (value):\n            pass"
		val data = "data(val x: int, val y: int):\n    pass"
		val dataUse = "\nval a = new Test(1, 2)\nsay §a §{a.copy(y = 3)} §{a == new Test(1, 2)} §{a.hash() == new Test(1, 2).hash()}"
		assertCommands(data + property + dataUse, "say Test(x=1, y=2) Test(x=1, y=3) true true")
		val enum = "enum:\n    A, B;"
		val enumUse = "\nsay §{Test.B} §{Test.valueOf(\"A\") == Test.A} §{Test.byOrdinal(1) == Test.B} §{Test.B.ordinal}"
		assertCommands(enum + property + enumUse, "say B true true 1")
	}

	@Test
	fun `拡張プロパティを、継承とインターフェースの実装に含めない`() {
		val others = arrayOf(
			"Named" to "interface:\n    val label: string",
			"Parent" to "class open:\n    val string.x: int\n        get -> 1\n    val y: int = 1",
		)
		assertCommands("class:\n    L extends Parent\n    val x: int = 2\n    val string.y: int\n        get -> 1\nsay §{new Test().x}", "say 2", others = others)
		assertErrors(
			"class:\n    L Named\n    val string.label: string\n        get -> \"a\"",
			error(1, ErrorKind.NOT_IMPLEMENTED, "label", "Named"),
			others = others,
		)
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

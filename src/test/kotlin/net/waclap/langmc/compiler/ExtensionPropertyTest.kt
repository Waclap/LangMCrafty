// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.McvmRuntimeException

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
			    get -> "'§{this}'"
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
				"$block\n${property.prependIndent(indent)}$end$USE",
				error(block.lines().size + 1, ErrorKind.MISPLACED_EXTENSION_PROPERTY, "x"),
			)
		}
		assertErrors("when 1:\n${property.prependIndent("    ")}\n    case 1:\n        pass", error(2, ErrorKind.INVALID_WHEN_LINE))
		assertErrors("interface:\n    val string?.x: int\n    val a: int$USE", error(2, ErrorKind.MISPLACED_EXTENSION_PROPERTY, "x"))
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
			"val ((int, int) -> int).x: int" to "(",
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
			assertErrors(declaration + USE, *expected.toTypedArray())
			for (definition in listOf("class:", "data(val a: int):", "enum:\n    A;")) {
				val offset = definition.lines().size
				assertErrors(
					"$definition\n${declaration.prependIndent("    ")}$USE",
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

	@Test
	fun `間違いのある変数とフィールドの宣言に「．」があっても、使った行にエラーを追加しない`() {
		val lines = mapOf(
			"val a b.c" to error(1, ErrorKind.UNEXPECTED_TOKEN, "b"),
			"val a b.c: int" to error(1, ErrorKind.UNEXPECTED_TOKEN, "b"),
			"var a += b.c" to error(1, ErrorKind.UNEXPECTED_TOKEN, "+="),
			"val a -> \"b\".c" to error(1, ErrorKind.UNEXPECTED_TOKEN, "->"),
		)
		for ((line, expected) in lines) {
			val uses = "say §{a}\n§ a.foo()"
			assertErrors("$line\n$uses", expected)
			assertErrors("fun f():\n${"$line\n$uses".prependIndent("    ")}", expected.copy(line = 2))
			assertErrors("class:\n    $line\n    fun f():\n        say §{a} §{this.a}\n        § a.foo()", expected.copy(line = 2))
		}
		// 2 つ以上の変数の宣言では、正しい `,` と `(` を間違いとみなさない。
		val declarations = mapOf("a, b c.d" to "c", "(a, b) c.d" to "c", "(a.x, b) = c" to ".", "(a, b.x) = c" to ".", "(a.x: int, b) = c" to ".")
		for ((declaration, text) in declarations) {
			val source = "val $declaration\nsay §{a}"
			assertErrors(source, error(1, ErrorKind.UNEXPECTED_TOKEN, text))
			assertErrors("fun f():\n${source.prependIndent("    ")}", error(2, ErrorKind.UNEXPECTED_TOKEN, text))
		}
		// 代入されるはずだった変数を使っても、代入されていないとは報告しない。
		assertErrors(
			"""
				val n: int
				if true:
				    val a b.c
				else:
				    n = 1
				say §{n}
			""",
			error(3, ErrorKind.UNEXPECTED_TOKEN, "b"),
		)
	}

	/** `Animal` と、それを継承して `Named` と `Aged` を実装する `Dog`。 */
	private val animals = arrayOf(
		"Named" to "interface:\n    val name: string",
		"Aged" to "interface:\n    val age: int",
		"Animal" to "class open:\n    val legs = 4\n    val private secret = 1\n    val protected limited = 2\n    fun open sound() -> string:\n        return \"...\"",
		"Dog" to """
			class:
			    L extends Animal
			    L Named
			    L Aged
			    val override name: string
			        get -> "Pochi"
			    val override age: int
			        get -> 3
			    fun override sound() -> string:
			        return "Wan"
		""",
	)

	@Test
	fun `拡張プロパティを、宣言より前の行、関数、クラスの中で読み取る`() = assertCommands(
		"""
			say §{"a".quoted} §{5.next.next} §{true.number} §{new Dog().info} §{new Dog().hello}
			say §{f("b")} §{new Test(2).total()} §{new Test(3).twice}
			const MARK = "'"
			val string.quoted: string
			    get -> surround(MARK, this)
			val int.next: int
			    get:
			        val result = this + 1
			        return result
			val Animal.info: string
			    get -> "§{this.legs} §{this.sound()}"
			fun surround(mark: string, text: string) -> string:
			    return mark + text + mark
			fun f(text: string) -> string:
			    return text.quoted.quoted
			class:
			    val x: int
			    constructor(x: int):
			        § this.x = x
			    val bool.number: int
			        get -> this ? one() : 0
			    val Named.hello: string
			        get -> "I am §{this.name}" + MARK
			    val private Test.twice: int
			        get -> this.x * 2
			    fun static one() -> int:
			        return 1
			    fun total() -> int:
			        return this.twice + x.next
		""",
		"say 'a' 7 1 4 Wan I am Pochi'", "say ''b'' 7 6",
		others = animals,
	)

	@Test
	fun `拡張プロパティを、読み取るたびに計算する`() = assertCommands(
		"""
			class:
			    var x = 0
			val Test.count: int
			    get:
			        § this.x += 1
			        say count
			        return this.x
			fun create() -> Test:
			    say create
			    return new Test()
			val a = new Test()
			say §{a.count} §{a.count}
			say §{create().count}
		""",
		"say count", "say count", "say 1 2", "say create", "say count", "say 1",
	)

	@Test
	fun `使わない拡張プロパティの get と set も出力する`() {
		val property = "var string.x: int\n    get -> this == \"a\" ? 1 : 2\n    set (value):\n        say §{this} §value"
		assertCommands("$property\nsay ok", "say ok")
		assertCommands("class:\n${property.prependIndent("    ")}\nsay ok", "say ok")
	}

	@Test
	fun `拡張プロパティを、コンパイル時の型で選ぶ`() = assertCommands(
		"""
			val Animal.x: string
			    get -> "animal"
			val Dog.x: string
			    get -> "dog"
			val Object.x: string
			    get -> "object"
			val int.x: string
			    get -> "int"
			class:
			    val double.x: string
			        get -> "double §{this}"
			    val double.half: double
			        get -> this / 2
			    val Animal.y: string
			        get -> this.x
			val dog = new Dog()
			val animal: Animal = dog
			val named: Named = dog
			val i = 3
			say §{dog.x} §{animal.x} §{named.x} §{new Test().x} §{dog.y}
			say §{i.x} §{0.5f.x} §{0.5d.x} §{i.half}
		""",
		"say dog animal object object animal", "say int double 0.5 double 0.5 1.5",
		others = animals,
	)

	@Test
	fun `数値リテラルを、選んだ拡張する型の値として読む`() = assertCommands(
		"""
			val double.isTenth: bool
			    get -> this == 0.1d
			val double.sign: int
			    get -> this < 0 ? -1 : 1
			val long.twice: long
			    get -> this * 2l
			say §{0.1.isTenth} §{(-0.1).isTenth} §{(-1).sign} §{1.sign} §{3000000000l.twice}
		""",
		"say true false -1 1 6000000000",
	)

	@Test
	fun `1 つに決まらない拡張プロパティを、使った場所でエラーにする`() {
		val properties = "val Named.x: int\n    get -> 1\nclass:\n    val Aged.x: int\n        get -> 2"
		assertCommands("$properties\nval dog = new Dog()\nval named: Named = dog\nval aged: Aged = dog\nsay §{named.x} §{aged.x}", "say 1 2", others = animals)
		assertErrors(
			"$properties\nval dog = new Dog()\nsay §{dog.x}\nval x: string = dog.x",
			error(7, ErrorKind.AMBIGUOUS_EXTENSION_PROPERTY, "x", "Named.x, Aged.x"),
			error(8, ErrorKind.AMBIGUOUS_EXTENSION_PROPERTY, "x", "Named.x, Aged.x"),
			others = animals,
		)
	}

	@Test
	fun `読み取れるフィールドを、拡張プロパティより優先する`() = assertCommands(
		"""
			val Dog.legs: string
			    get -> "extension"
			val Dog.name: string
			    get -> "extension"
			val Test.x: string
			    get -> "extension"
			val Test.y: string
			    get -> "extension y"
			val Test.Z: string
			    get -> "extension Z"
			class:
			    val private x = "field"
			    var static y = "static"
			    const Z = "constant"
			val dog = new Dog()
			val test = new Test()
			say §{dog.legs} §{dog.name} §{test.x} §{test.y} §{Test.y} §{test.Z} §{Test.Z}
		""",
		"say 4 Pochi field extension y static extension Z constant",
		others = animals,
	)

	@Test
	fun `使えない拡張プロパティの読み取りを、エラーにする`() = assertErrors(
		"""
			val string.x: int
			    get -> 1
			val Animal.y: int
			    get -> x + this.z
			class:
			    val Test.z: int
			        get -> z
			    fun f() -> int:
			        return z
			say §x
			say §{1.x}
			say §{new Animal().x}
			say §{Test.z}
			val animal: Animal? = null
			say §{animal.y}
			val text: string = "a".x
		""",
		error(4, ErrorKind.UNKNOWN_VARIABLE, "x"),
		error(4, ErrorKind.UNKNOWN_MEMBER, "Animal", "z"),
		error(7, ErrorKind.UNKNOWN_VARIABLE, "z"),
		error(9, ErrorKind.UNKNOWN_VARIABLE, "z"),
		error(10, ErrorKind.UNKNOWN_VARIABLE, "x"),
		error(11, ErrorKind.UNSUPPORTED_SYNTAX, "."),
		error(12, ErrorKind.UNKNOWN_MEMBER, "Animal", "x"),
		error(13, ErrorKind.UNKNOWN_MEMBER, "Test", "z"),
		error(15, ErrorKind.NULLABLE_VALUE, "Animal?"),
		error(16, ErrorKind.TYPE_MISMATCH, "string", "int"),
		others = animals,
	)

	@Test
	fun `get と set の中の間違いを、エラーにする`() {
		val property = """
			var Animal.x: int
			    get:
			        § this.secret
			        § this.limited
			        return "a"
			    set (value):
			        § field = value
			        § value = 1
			        val text: string = value
			val Animal.y: int
			    get -> field
			val Animal.z: int
			    get:
			        pass
			val Animal.w: string
			    get -> variable
		""".trimIndent()
		fun errors(offset: Int) = listOf(
			error(3, ErrorKind.INACCESSIBLE_MEMBER, "secret", "private"),
			error(4, ErrorKind.INACCESSIBLE_MEMBER, "limited", "protected"),
			error(5, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error(7, ErrorKind.UNKNOWN_VARIABLE, "field"),
			error(8, ErrorKind.PARAMETER_ASSIGNMENT, "value"),
			error(9, ErrorKind.TYPE_MISMATCH, "string", "int"),
			error(11, ErrorKind.UNKNOWN_VARIABLE, "field"),
			error(13, ErrorKind.MISSING_RETURN, "z"),
			error(16, ErrorKind.TOP_LEVEL_VARIABLE, "variable"),
		).map { it.copy(line = it.line + offset) }.toTypedArray()
		assertErrors("$property\nval variable = \"a\"", *errors(0), others = animals)
		assertErrors("class:\n${property.prependIndent("    ")}\nval variable = \"a\"", *errors(1), others = animals)
	}

	@Test
	fun `クラスの中の拡張プロパティでは、クラスのインスタンスを使えない`() = assertErrors(
		"""
			class:
			    L extends Animal
			    val x = 1
			    val Test.y: int
			        get -> this.x + this.limited + x + g()
			    fun g() -> int:
			        return 1
		""",
		error(5, ErrorKind.INSTANCE_IN_STATIC, "x"),
		error(5, ErrorKind.INSTANCE_IN_STATIC, "g"),
		others = animals,
	)

	@Test
	fun `拡張プロパティの中の field を、普通の名前として扱う`() {
		val property = "var int.x: int\n    get:\n        val field = this * 2\n        return field\n    set (field):\n        say §field"
		assertCommands("$property\nsay §{3.x}", "say 6")
		assertCommands("class:\n${property.prependIndent("    ")}\nsay §{3.x}", "say 6")
		val constant = "val int.x: int\n    get -> this + field"
		assertCommands("const field = 10\n$constant\nsay §{3.x}", "say 13")
		assertCommands("const field = 10\nclass:\n${constant.prependIndent("    ")}\nsay §{3.x}", "say 13")
	}

	@Test
	fun `型の分からない拡張プロパティを読み取っても、エラーを追加しない`() {
		val use = "\nval s: string = \"a\".x\nval i: int = \"a\".x + 1\n§ \"a\".x.unknown"
		val declarations = mapOf(
			"val string?.x: int\n    get -> this.unknown" to error(1, ErrorKind.NULLABLE_RECEIVER, "string?"),
			"val Unknown.x: int\n    get -> this.unknown" to error(1, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			"val string.x = 1\n    get -> \"a\"" to error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "x"),
			"val string.x\n    get -> \"a\"" to error(1, ErrorKind.MISSING_PROPERTY_TYPE, "x"),
			"val string.x: Unknown\n    get -> \"a\"" to error(1, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			"val string[].x: int\n    get -> 1" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			"val string.x: int[]\n    get -> 1" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			"val string.x:\n    get -> 1" to error(1, ErrorKind.UNEXPECTED_END),
			"val string.x: int =\n    get -> 1" to error(1, ErrorKind.UNEXPECTED_END),
			"val string.x: int get -> 1\n    get -> 1" to error(1, ErrorKind.UNEXPECTED_TOKEN, "get"),
			"val private public string.x: int\n    get -> 1" to error(1, ErrorKind.CONFLICTING_MODIFIERS, "private", "public"),
		)
		for ((declaration, expected) in declarations) {
			val isConflict = expected.kind == ErrorKind.CONFLICTING_MODIFIERS
			// 型の分かる宣言では、型の間違いを調べる。
			val reading = if (isConflict) USE else use
			val misplaced = if (isConflict) arrayOf(error(1, ErrorKind.MISPLACED_MODIFIER, "private", "val")) else emptyArray()
			assertErrors(declaration + reading, expected, *misplaced)
			assertErrors("class:\n${declaration.prependIndent("    ")}$reading", expected.copy(line = 2))
			assertErrors(
				"interface:\n${declaration.prependIndent("    ")}$use",
				if (expected.kind in SYNTAX_ERRORS) expected.copy(line = 2) else error(2, ErrorKind.MISPLACED_EXTENSION_PROPERTY, "x"),
			)
		}
	}

	@Test
	fun `分からない拡張プロパティと同じ名前のものを読み取っても、エラーを追加しない`() {
		val use = "\nval a: string = \"a\".x\nval b: int = \"a\".x\nsay §{1.x}"
		assertErrors(
			"val string.x: int\n    get -> 1\nclass:\n    val string.x: string\n        get -> \"a\"$use",
			error(4, ErrorKind.DUPLICATE_EXTENSION_PROPERTY, "string.x"),
		)
		assertErrors(
			"class:\n    val string.x: int\n        get -> 1\nval string.x: string\n    get -> \"a\"$use",
			error(4, ErrorKind.DUPLICATE_EXTENSION_PROPERTY, "string.x"),
		)
		assertErrors(
			"val string.x: int\n    get -> 1\nfun f():\n    val string.x: string$use",
			error(4, ErrorKind.MISPLACED_EXTENSION_PROPERTY, "x"),
		)
		// 読み取れるフィールドは、分からない拡張プロパティより優先する。
		assertErrors(
			"val Unknown.x: int\n    get -> 1\nclass:\n    val x = 1\nval a: string = new Test().x",
			error(1, ErrorKind.UNKNOWN_CLASS, "Unknown"), error(5, ErrorKind.TYPE_MISMATCH, "string", "int"),
		)
	}

	@Test
	fun `分からない親クラスのフィールドかもしれない名前で、エラーを追加しない`() = assertErrors(
		"""
			val Animal.x: int
			    get -> 1
			val Named.x: int
			    get -> 1
			val Animal.y: int
			    get -> 1
			class:
			    L extends Unknown
			    fun f():
			        val a: string = this.x
			        val b: string = this.y
		""",
		error(8, ErrorKind.UNKNOWN_CLASS, "Unknown"),
		others = animals,
	)

	@Test
	fun `拡張プロパティに代入すると、set を呼び出す`() {
		fun source(body: String) = """
			var Test.x: int
			    get:
			        say get
			        return this.value
			    set (value):
			        say set §{this.value} §value
			        § this.value = value
			class:
			    var value = 5
			    var private Test.y: double
			        get -> this.value
			        set private (value):
			            say y §value
			    fun f():
			        § this.x = 8
			        § this.y = 9
			fun create() -> Test:
			    say create
			    return new Test()
			val a = new Test()
		""".trimIndent() + "\n$body"
		val bodies = mapOf(
			"§ a.x = 1" to listOf("say set 5 1"),
			"val b = a.x = 1\nsay §b" to listOf("say set 5 1", "say 1"),
			"§ a.x += 2" to listOf("say get", "say set 5 7"),
			"val b = a.x += 2\nsay §b" to listOf("say get", "say set 5 7", "say 7"),
			"§ a.x++" to listOf("say get", "say set 5 6"),
			"§ --a.x" to listOf("say get", "say set 5 4"),
			"val b = a.x++\nsay §b §{a.value}" to listOf("say get", "say set 5 6", "say 5 6"),
			"val b = --a.x\nsay §b §{a.value}" to listOf("say get", "say set 5 4", "say 4 4"),
			"val b = a.y = 1\nsay §b" to listOf("say y 1.0", "say 1.0"),
			"§ a.f()" to listOf("say set 5 8", "say y 9.0"),
		)
		for ((body, commands) in bodies) assertCommands(source(body), *commands.toTypedArray())
		// 対象の値は、1 回だけ計算する。
		for (use in listOf("§ create().x = 1", "val b = create().x = 1")) assertCommands(source(use), "say create", "say set 5 1")
		for (use in listOf("§ create().x += 1", "val b = create().x += 1", "§ create().x++", "val b = create().x++", "val b = ++create().x")) {
			assertCommands(source(use), "say create", "say get", "say set 5 6")
		}
	}

	@Test
	fun `定数の拡張プロパティに代入する`() {
		val properties = """
			var string.x: int
			    get -> 5
			    set (value):
			        say §{this} §value
			var double.x: int
			    get -> this == 0.1d ? 1 : 2
			    set (value):
			        say §{this == 0.1d} §{this} §value
			const TEXT = "b"
		""".trimIndent()
		val bodies = mapOf(
			"§ \"a\".x = 1" to listOf("say a 1"),
			"val b = \"a\".x = 1\nsay §b" to listOf("say a 1", "say 1"),
			"§ \"a\".x += 1" to listOf("say a 6"),
			"val b = \"a\".x += 1\nsay §b" to listOf("say a 6", "say 6"),
			"§ \"a\".x++" to listOf("say a 6"),
			"val b = \"a\".x++\nsay §b" to listOf("say a 6", "say 5"),
			"val b = --\"a\".x\nsay §b" to listOf("say a 4", "say 4"),
			"§ TEXT.x = 1" to listOf("say b 1"),
			"§ 1.x += 1" to listOf("say false 1.0 3"),
			"§ 0.1.x = 4" to listOf("say true 0.1 4"),
			"val b = 0.1.x++\nsay §b" to listOf("say true 0.1 2", "say 1"),
		)
		for ((body, commands) in bodies) assertCommands("$properties\n$body", *commands.toTypedArray())
	}

	@Test
	fun `代入する値の計算で対象の変数が変わっても、元の値の set を呼び出す`() = assertCommands(
		"""
			var string.x: int
			    get -> 1
			    set (value):
			        say §{this} §value
			fun f(text: string) -> int:
			    return 2
			var a = "a"
			§ a.x = f((a = "b"))
			§ a.x += f((a = "c"))
			say §a
		""",
		"say a 2", "say b 3", "say c",
	)

	@Test
	fun `拡張プロパティの値の演算子の関数を使う`() = assertCommands(
		"""
			val string.list: Test
			    get -> new Test(1)
			var string.item: Test
			    get -> new Test(1)
			    set (value):
			        say §{this} §{value.size}
			class:
			    val size: int
			    constructor(size: int):
			        § this.size = size
			    fun operator plusAssign(other: string):
			        say add §other
			    fun operator plus(other: int) -> Test:
			        return new Test(size + other)
			    fun operator inc() -> Test:
			        return new Test(size + 1)
			§ "a".list += "b"
			§ "a".item += 4
			val b = "a".item++
			say §{b.size}
		""",
		"say add b", "say a 5", "say a 2", "say 1",
	)

	@Test
	fun `書き込めない拡張プロパティへの代入を、エラーにする`() {
		val property = "val string.x: int\n    get -> 1"
		val uses = listOf(
			"§ \"a\".x = 1", "§ \"a\".x += 1", "§ \"a\".x++", "val b = \"a\".x = 1", "val b = \"a\".x += 1", "val b = \"a\".x++", "val b = --\"a\".x",
			"val a = \"a\"\n§ a.x = 1", "val a = \"a\"\nval b = a.x++",
		)
		for (use in uses) {
			assertErrors("$property\n$use", error(2 + use.lines().size, ErrorKind.READ_ONLY_VARIABLE, "x"))
			assertErrors("class:\n${property.prependIndent("    ")}\n$use", error(3 + use.lines().size, ErrorKind.READ_ONLY_VARIABLE, "x"))
		}
		assertErrors(
			"""
				var string.x: int
				    get -> 1
				    set (value):
				        pass
				§ "a".x = "b"
				§ "a".x += true
				var Animal.x: int
				    get -> 1
				    set (value):
				        pass
				val a: Animal? = null
				§ a.x = 1
				§ a.x++
			""",
			error(5, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error(6, ErrorKind.INVALID_OPERANDS, "+", "int", "bool"),
			error(12, ErrorKind.NULLABLE_VALUE, "Animal?"),
			error(13, ErrorKind.NULLABLE_VALUE, "Animal?"),
			others = animals,
		)
	}

	@Test
	fun `コンストラクターの中でも、val の拡張プロパティには代入できない`() {
		val property = "\n    val Test.x: int\n        get -> 1"
		for (use in listOf("this.x = 1", "val b = this.x = 1")) {
			val statement = if (use.startsWith("val")) use else "§ $use"
			assertErrors(
				"class:\n    val a: int\n    constructor():\n        $statement\n        § a = 1$property",
				error(4, ErrorKind.READ_ONLY_VARIABLE, "x"),
			)
		}
		assertErrors(
			"class:\n    val a: int\n    constructor():\n        § a = 1\n        § this.x += 1\n        § this.x++$property",
			error(5, ErrorKind.READ_ONLY_VARIABLE, "x"), error(6, ErrorKind.READ_ONLY_VARIABLE, "x"),
		)
		assertErrors(
			"data(val a: int):\n    init:\n        § this.x = 1$property",
			error(3, ErrorKind.READ_ONLY_VARIABLE, "x"),
		)
	}

	@Test
	fun `読み取れても書き込めないフィールドへの代入を、拡張プロパティへの代入とみなさない`() {
		val box = "Box" to "class:\n    val a = 1\n    var b: int = 1\n        set private\n    val c: int\n        get -> 1"
		val properties = listOf("a", "b", "c").joinToString("\n") { "var Box.$it: int\n    get -> 2\n    set (value):\n        say §value" }
		assertErrors(
			"$properties\nval box = new Box()\n§ box.a = 1\n§ box.b = 1\n§ box.c = 1\n§ box.a += 1\n§ box.b++",
			error(14, ErrorKind.READ_ONLY_VARIABLE, "a"),
			error(15, ErrorKind.INACCESSIBLE_MEMBER, "b", "private"),
			error(16, ErrorKind.READ_ONLY_VARIABLE, "c"),
			error(17, ErrorKind.READ_ONLY_VARIABLE, "a"),
			error(18, ErrorKind.INACCESSIBLE_MEMBER, "b", "private"),
			others = arrayOf(box),
		)
	}

	@Test
	fun `読み取りと代入で、同じ拡張プロパティを選ぶ`() {
		val properties = """
			var Animal.x: int
			    get -> 1
			    set (value):
			        say animal §value
			val Dog.x: int
			    get -> 2
			var Dog.y: int
			    get -> 3
			    set (value):
			        say dog §value
			val Animal.y: int
			    get -> 4
			val dog = new Dog()
			val animal: Animal = dog
		""".trimIndent()
		assertCommands("$properties\n§ animal.x = 5\n§ animal.x += 5\n§ dog.y = 5\n§ dog.y += 5", "say animal 5", "say animal 6", "say dog 5", "say dog 8", others = animals)
		assertErrors(
			"$properties\n§ dog.x = 5\n§ dog.x += 5\n§ dog.x++\n§ animal.y = 5",
			*(15..17).map { error(it, ErrorKind.READ_ONLY_VARIABLE, "x") }.toTypedArray(), error(18, ErrorKind.READ_ONLY_VARIABLE, "y"),
			others = animals,
		)
	}

	@Test
	fun `1 つに決まらない拡張プロパティへの代入を、エラーにする`() {
		val accessors = ": int\n    get -> 1\n    set (value):\n        pass"
		val uses = listOf("§ dog.x = 1", "§ dog.x += 1", "§ dog.x++", "val b = dog.x = 1")
		assertErrors(
			"var Named.x$accessors\nvar Aged.x$accessors\nval dog = new Dog()\n${uses.joinToString("\n")}",
			*uses.indices.map { error(10 + it, ErrorKind.AMBIGUOUS_EXTENSION_PROPERTY, "x", "Named.x, Aged.x") }.toTypedArray(),
			others = animals,
		)
	}

	@Test
	fun `間違いのある拡張プロパティに代入しても、エラーを追加しない`() {
		val get = "\n    get -> 1"
		val set = "\n    set (value):\n        pass"
		val declarations = mapOf(
			"var string?.x: int$get$set" to listOf(error(1, ErrorKind.NULLABLE_RECEIVER, "string?")),
			"var Unknown.x: int$get$set" to listOf(error(1, ErrorKind.UNKNOWN_CLASS, "Unknown")),
			"var string.x: int = 1$get$set" to listOf(error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "x")),
			"var string.x = 1$get$set" to listOf(error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "x")),
			"var string.x$get$set" to listOf(error(1, ErrorKind.MISSING_PROPERTY_TYPE, "x")),
			"var string.x: Unknown$get$set" to listOf(error(1, ErrorKind.UNKNOWN_CLASS, "Unknown")),
			"var string.x: int" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, "x", "get"), error(1, ErrorKind.MISSING_ACCESSOR, "x", "set")),
			"var string.x: int$get" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, "x", "set")),
			"var string.x: int$set" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, "x", "get")),
			"var string.x: int$get\n    set" to listOf(error(3, ErrorKind.UNEXPECTED_END)),
			"var string.x: int$get\n    set:\n        pass" to listOf(error(3, ErrorKind.UNEXPECTED_TOKEN, ":")),
			"var string.x: int$get\n    set ():\n        pass" to listOf(error(3, ErrorKind.UNEXPECTED_TOKEN, ")")),
			"var string.x: int$get\n    set (a, b):\n        pass" to listOf(error(3, ErrorKind.UNEXPECTED_TOKEN, ",")),
			"var string.x: int$get\n    set -> 1" to listOf(error(3, ErrorKind.UNEXPECTED_TOKEN, "->")),
			"var string.x: int$get$set$set" to listOf(error(5, ErrorKind.INVALID_ACCESSOR, "set")),
			"var string.x: int$get$get$set" to listOf(error(3, ErrorKind.INVALID_ACCESSOR, "get")),
			"var string.x: int$get\n    set static (value):\n        pass" to listOf(error(3, ErrorKind.MISPLACED_MODIFIER, "static", "set")),
			"var static string.x: int$get$set" to listOf(error(1, ErrorKind.MISPLACED_MODIFIER, "static", "var")),
			"var string[].x: int$get$set" to listOf(error(1, ErrorKind.UNSUPPORTED_SYNTAX, "[")),
			"var string.x: int[]$get$set" to listOf(error(1, ErrorKind.UNSUPPORTED_SYNTAX, "[")),
			"var string.x:$get$set" to listOf(error(1, ErrorKind.UNEXPECTED_END)),
			"var string.x: int =$get$set" to listOf(error(1, ErrorKind.UNEXPECTED_END)),
			"var string.x: int get -> 1$get$set" to listOf(error(1, ErrorKind.UNEXPECTED_TOKEN, "get")),
		)
		for ((declaration, expected) in declarations) {
			assertErrors(declaration + ASSIGNMENTS, *expected.toTypedArray())
			assertErrors("class:\n${declaration.prependIndent("    ")}$ASSIGNMENTS", *expected.map { it.copy(line = it.line + 1) }.toTypedArray())
		}

		val property = "var string.x: int$get$set"
		for (block in listOf("fun f():", "if true:", "class:\n    fun f():", "interface:")) {
			val indent = block.lines().last().takeWhile { it == ' ' } + "    "
			assertErrors(
				"$block\n${property.prependIndent(indent)}$ASSIGNMENTS",
				error(block.lines().size + 1, ErrorKind.MISPLACED_EXTENSION_PROPERTY, "x"),
			)
		}
		assertErrors("$property\nclass:\n${property.prependIndent("    ")}$ASSIGNMENTS", error(6, ErrorKind.DUPLICATE_EXTENSION_PROPERTY, "string.x"))
	}

	@Test
	fun `間違いのある val の拡張プロパティへの代入では、val に代入していることだけを追加する`() {
		val get = "\n    get -> 1"
		val readOnly = mapOf(
			"val string.x: int = 1$get" to error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "x"),
			"val string.x: int" to error(1, ErrorKind.MISSING_ACCESSOR, "x", "get"),
			"val string.x: int$get\n    set (value):\n        pass" to error(3, ErrorKind.INVALID_ACCESSOR, "set"),
		)
		for ((declaration, expected) in readOnly) {
			val first = declaration.lines().size + 1
			val assignments = ASSIGNMENTS.trim().lines().indices.map { error(first + it, ErrorKind.READ_ONLY_VARIABLE, "x") }
			assertErrors(declaration + ASSIGNMENTS, expected, *assignments.toTypedArray())
		}
		// 型が分からなければ、`+=` は、代入しない `plusAssign` の呼び出しかもしれない。
		assertErrors(
			"val string.x$get$ASSIGNMENTS",
			error(1, ErrorKind.MISSING_PROPERTY_TYPE, "x"),
			*listOf(3, 5, 6, 8, 9).map { error(it, ErrorKind.READ_ONLY_VARIABLE, "x") }.toTypedArray(),
		)
		// 登録できない宣言では、どの拡張プロパティのつもりか分からないので、何も追加しない。
		assertErrors("val string?.x: int$get$ASSIGNMENTS", error(1, ErrorKind.NULLABLE_RECEIVER, "string?"))
	}

	/** 次の値を持つ `Node`。 */
	private val node = "Node" to """
		class:
		    var next: Node? = null
		    var count: int = 0
		    val name: string
		    constructor(name: string, next: Node? = null):
		        § this.name = name
		        § this.next = next
	"""

	/** `Node` のフィールドと同じ型の拡張プロパティ。`get` と `set` を実行したことを say で知らせる。 */
	private val nodeProperties = """
		val Node.label: string
		    get:
		        say label §{this.name}
		        return "<§{this.name}>"
		var Node.size: int
		    get:
		        say size §{this.name}
		        return this.count
		    set (value):
		        say set §{this.name} §value
		        § this.count = value
		var Node.after: Node?
		    get:
		        say after §{this.name}
		        return this.next
		    set (value):
		        § this.next = value
	""".trimIndent()

	@Test
	fun `「？．」で読み取ると、null のときに get を実行しない`() {
		fun source(body: String) = """
			fun create(value: Node?) -> Node?:
			    say create
			    return value
			val none: Node? = null
			val some: Node? = new Node("a", new Node("b"))
		""".trimIndent() + "\n$nodeProperties\n$body"
		val bodies = mapOf(
			"say §{none?.label ?: \"none\"} §{none?.size ?: 5} §{none?.after??}" to listOf("say none 5 true"),
			"§ none?.label\n§ none?.size\n§ none?.after" to emptyList(),
			"§ some?.label\n§ some?.size\n§ some?.after" to listOf("say label a", "say size a", "say after a"),
			"say §{some?.label ?: \"none\"} §{some?.size ?: 5} §{some?.after??}" to
				listOf("say label a", "say size a", "say after a", "say <a> 0 false"),
			"val x: Node? = some?.after\nsay §{x??}" to listOf("say after a", "say false"),
			"say §{none?.after?.after?.label ?: \"end\"}" to listOf("say end"),
			"say §{some?.after?.label ?: \"end\"}" to listOf("say after a", "say label b", "say <b>"),
			"say §{some?.after?.after?.label ?: \"end\"}" to listOf("say after a", "say after b", "say end"),
			"say §{create(none)?.size ?: 1} §{create(some)?.size ?: 1}" to listOf("say create", "say create", "say size a", "say 1 0"),
			// 「？：」の両側の型を揃える。
			"say §{some?.size ?: 1.5}" to listOf("say size a", "say 0.0"),
		)
		for ((body, commands) in bodies) assertCommands(source(body), *commands.toTypedArray(), others = arrayOf(node))
	}

	@Test
	fun `null かもしれない値の拡張プロパティを、フィールドと同じエラーにする`() {
		// 同じ型のフィールドと拡張プロパティで、エラーが変わらないことを確かめる。
		for ((count, next) in listOf("count" to "next", "size" to "after")) {
			assertErrors(
				"""
					val a: Node? = null
					§ a.COUNT
					say §{a.NEXT??}
					§ a.COUNT = 1
					§ a.COUNT += 1
					§ a?.NEXT.COUNT
					§ a?.NEXT.COUNT = 1
					§ null.COUNT
					§ null?.COUNT
					val x = a?.COUNT
					say §{a?.COUNT}
					val y: Node = a?.NEXT
					val z: string = a?.COUNT ?: 1
					§ 1?.COUNT
					§ a?.missing
					§ a?.COUNT = 1
					§ a?.COUNT += 1
					§ a?.COUNT++
				""".trimIndent().replace("COUNT", count).replace("NEXT", next) + "\n$nodeProperties",
				error(2, ErrorKind.NULLABLE_VALUE, "Node?"),
				error(3, ErrorKind.NULLABLE_VALUE, "Node?"),
				error(4, ErrorKind.NULLABLE_VALUE, "Node?"),
				error(5, ErrorKind.NULLABLE_VALUE, "Node?"),
				error(6, ErrorKind.NULLABLE_VALUE, "Node?"),
				error(7, ErrorKind.NULLABLE_VALUE, "Node?"),
				error(8, ErrorKind.NULLABLE_VALUE, "null"),
				error(9, ErrorKind.NULLABLE_VALUE, "null"),
				error(10, ErrorKind.MISSING_NULL_VALUE),
				error(11, ErrorKind.MISSING_NULL_VALUE),
				error(12, ErrorKind.TYPE_MISMATCH, "Node", "Node?"),
				error(13, ErrorKind.TYPE_MISMATCH, "string", "int"),
				error(14, ErrorKind.INVALID_OPERAND, "?.", "int"),
				error(15, ErrorKind.UNKNOWN_MEMBER, "Node", "missing"),
				error(16, ErrorKind.INVALID_ASSIGNMENT_TARGET, "="),
				error(17, ErrorKind.INVALID_ASSIGNMENT_TARGET, "+="),
				error(18, ErrorKind.INVALID_ASSIGNMENT_TARGET, "++"),
				others = arrayOf(node),
			)
		}
		// プリミティブ型の値には null が無いので、型の間違いだけを報告する。
		assertErrors(
			"val string.x: int\n    get -> 1\nval a: string? = null\n§ a.x\n§ a?.x\nval b = a?.x ?: 1",
			error(3, ErrorKind.NULLABLE_PRIMITIVE, "string"),
		)
	}

	@Test
	fun `null を確認した値の拡張プロパティを、「．」で使う`() {
		assertCommands(
			"""
				var a: Node? = new Node("a", new Node("b"))
				if a != null:
				    § a.size = 3
				    say §{a.size}
				§ a != null && a.size == 1
				say §{a?? ? "none" : a.label}
				if a??:
				    return 0
				§ a.size++
				val next = a.after
				if next != null:
				    say §{next.label}
			""".trimIndent() + "\n$nodeProperties",
			"say set a 3", "say size a", "say 3",
			"say size a",
			"say label a", "say <a>",
			"say size a", "say set a 4",
			"say after a", "say label b", "say <b>",
			others = arrayOf(node),
		)
		assertErrors(
			"""
				var a: Node? = new Node("a")
				if a??:
				    return 0
				if a.after != null:
				    say §{a.after.label}
				§ a = null
				say §{a.label}
			""".trimIndent() + "\n$nodeProperties",
			error(5, ErrorKind.NULLABLE_VALUE, "Node?"), error(7, ErrorKind.NULLABLE_VALUE, "Node?"),
			others = arrayOf(node),
		)
	}

	@Test
	fun `拡張プロパティを、文字列、コマンド行、制御構文、引数の中で読み取る`() {
		val properties = "val string.quoted: string\n    get -> \"'\" + this + \"'\"\nval int.next: int\n    get -> this + 1\nval int.isBig: bool\n    get -> this > 2"
		val bodies = mapOf(
			"val b = \"x §{a.quoted} §{\"§{n.next}\".quoted}\"\nsay §b" to listOf("say x 'a' '2'"),
			"val b = \"\"\"x §{a.quoted}\"\"\"\nsay §b" to listOf("say x 'a'"),
			"say §{a.quoted}§{n.next}" to listOf("say 'a'2"),
			"§ run(\"say \" + a.quoted)" to listOf("say 'a'"),
			"when n.next:\n    case 1:\n        say 1\n    case 2:\n        say 2" to listOf("say 2"),
			"when 2:\n    case 3.next, n.next:\n        say matched" to listOf("say matched"),
			"val b = when a.quoted:\n    case \"'a'\" -> n.next\n    else -> 0\nsay §b" to listOf("say 2"),
			"if n.isBig:\n    say big\nelif n.next.next.isBig:\n    say next" to listOf("say next"),
			"var i = 0\nwhile !i.isBig:\n    § i = i.next\nsay §i" to listOf("say 3"),
			"say §{n.isBig ? a : a.quoted} §{max(n.next, 1)} §{-n.next} §{n.next * 2.5} §{(double) n.next}" to listOf("say 'a' 2 -2 5.0 2.0"),
			"fun f(x: int, y: string = a().quoted, z: int = 5.next) -> string:\n    return \"§x §{y.quoted} §z\"\n" +
				"fun a() -> string:\n    return \"b\"\nsay §{f(1)} §{f(n.next, y = a.quoted)}" to listOf("say 1 ''b'' 6 2 ''a'' 6"),
			"fun int.f(x: int = 3.next) -> int:\n    return this.next + x\nsay §{n.f()}" to listOf("say 6"),
		)
		for ((body, commands) in bodies) assertCommands("$properties\nval a = \"a\"\nval n = 1\n$body", *commands.toTypedArray())
	}

	@Test
	fun `拡張プロパティを、クラスのデフォルト値とフィールドの初期値の中で読み取る`() {
		val quoted = "val string.quoted: string\n    get -> \"'\" + this + \"'\""
		assertCommands(
			"""
				class:
				    val a: string
				    val b = "b".quoted
				    var c = b.quoted
				    val static D = "d".quoted
				    constructor(a: string = "a".quoted):
				        § this.a = a
				    fun f(x: string = D.quoted) -> string:
				        return x
				val test = new Test()
				say §{test.a} §{test.b} §{test.c} §{Test.D} §{test.f()}
			""".trimIndent() + "\n$quoted",
			"say 'a' 'b' ''b'' 'd' ''d''",
		)
		assertCommands("data(val a: string, val b: string = \"b\".quoted):\n    pass\nsay §{new Test(\"a\").b}\n$quoted", "say 'b'")
		assertCommands("enum:\n    A(\"a\".quoted);\n    val text: string\n    constructor(text: string):\n        § this.text = text\nsay §{Test.A.text}\n$quoted", "say 'a'")
	}

	@Test
	fun `型を省略したフィールドの型を、ファイルの順番によらず拡張プロパティの型から決める`() {
		val a = "A" to "val int.half: double\n    get -> this / 2.0d\nclass:\n    val x = new B().y.half\n    val B.twice: int\n        get -> this.y * 2\n    val z = new B().twice"
		val b = "B" to "class:\n    val y = 1 + 4"
		assertRuns("User" to "val a = new A()\nsay §{a.x} §{a.z}", a, b, expected = listOf("say 2.5 10"))
		assertFileErrors(
			"User" to "val x: string = new A().x\nval z: string = new A().z", a, b,
			expected = listOf(
				fileError("User", 1, ErrorKind.TYPE_MISMATCH, "string", "double"),
				fileError("User", 2, ErrorKind.TYPE_MISMATCH, "string", "int"),
			),
		)
	}

	@Test
	fun `execute 的構文の中で使うと、get と set を使った場所の文脈で実行する`() {
		fun contexts(source: String): List<Pair<String, String>> {
			val kit = ScriptTestKit().apply {
				expansions["as @a"] = ScriptTestKit.Expansion.Targets("alice", "bob")
				expansions["at @s"] = ScriptTestKit.Expansion.Targets("here")
			}
			load("Test" to source, kit = kit).run()
			assertEquals(0, kit.sourceDepth)
			return kit.sourcedEvents
		}

		val property = "var string.x: int\n    get:\n        say get\n        return 1\n    set (value):\n        say set §value"
		val body = """
			§ "a".x = 5
			as("@a"):
			    say §{"a".x}
			    at("@s"):
			        § "a".x = 2
			        § "a".x += 2
			    val b = "a".x = 4
			§ "a".x
		""".trimIndent()
		val expected = listOf("server" to "say set 5") + listOf("alice", "bob").flatMap { name ->
			listOf(
				"server/$name" to "say get", "server/$name" to "say 1",
				"server/$name/here" to "say set 2", "server/$name/here" to "say get", "server/$name/here" to "say set 3",
				"server/$name" to "say set 4",
			)
		} + ("server" to "say get")
		assertEquals(expected, contexts("$property\n$body"))
		assertEquals(expected, contexts("class:\n${property.prependIndent("    ")}\n$body"))

		// `get` と `set` の中で変えた文脈は、使った場所に影響しない。
		assertEquals(
			listOf("server/alice" to "say in 1", "server/bob" to "say in 1", "server" to "say 1", "server/alice" to "say in 2", "server" to "say end"),
			contexts(
				"var int.x: int\n    get:\n        as(\"@a\"):\n            say in §{this}\n        return 1\n" +
					"    set (value):\n        as(\"@a\"):\n            say in §value\n            return\nsay §{1.x}\n§ 1.x = 2\nsay end",
			),
		)
	}

	@Test
	fun `拡張プロパティの get と set の中の例外を、書かれているファイルの行で報告する`() {
		val property = """
			var int.x: int
			    get:
			        say get
			        return 1 / this
			    set (value):
			        say set
			        § 1 / value
		""".trimIndent()
		val uses = mapOf(
			"say §{0.x}" to 4, "§ 0.x" to 4, "§ 0.x += 1" to 4, "§ 0.x++" to 4,
			"§ 1.x = 0" to 7, "val b = 1.x = 0" to 7, "§ 1.x -= 1" to 7, "val b = 1.x--" to 7,
			// 使った場所の計算で起きた例外は、使った行のままにする。
			"§ 1.x = 1 / 0" to 10, "say §{1 / (1.x - 1)}" to 10,
		)
		for ((use, line) in uses) {
			val files = listOf(
				// トップレベルの宣言を、同じファイルの 10 行目で使う。
				listOf("Test" to "$property\n\n\n$use") to ScriptError("ArithmeticException", "division by zero", "lmc/p/Test.lmc", line),
				// クラスの中の宣言を使う関数を、ほかのファイルから呼び出す。
				listOf("Test" to "§ Foo.use()", "Foo" to "class:\n${property.prependIndent("    ")}\n    fun static use():\n${use.prependIndent("        ")}") to
					ScriptError("ArithmeticException", "division by zero", "lmc/p/Foo.lmc", if (line == 10) 10 else line + 1),
			)
			for ((sources, expected) in files) {
				val kit = load(*sources.toTypedArray())
				val exception = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic("Test", "main()I") }
				assertEquals(expected, kit.compiler.describe(exception), "${sources.last().second}\n$use")
			}
		}
	}

	@Test
	fun `コンストラクターで、フィールドに値が揃う前の this の拡張プロパティを使えない`() {
		fun source(body: String) = """
			var Test.x: int
			    get -> this.a
			    set (value):
			        § this.b = value
			class:
			    var a: int
			    var b: int
			    constructor(other: Test):
			BODY
		""".trimIndent().replace("BODY", body.prependIndent("        "))
		val uses = listOf(
			"say §{this.x}", "§ this.x", "val c = this.x", "§ this.x = 1", "val c = this.x = 1", "§ this.x += 1", "§ this.x++", "val c = --this.x",
			"say §{this?.x ?: 0}",
		)
		for (use in uses) {
			assertErrors(source("§ b = 1\n$use\n§ a = 1"), error(10, ErrorKind.USE_BEFORE_ASSIGNED, "this", "a"))
			assertErrors(source("§ a = 1\n$use\n§ b = 1"), error(10, ErrorKind.USE_BEFORE_ASSIGNED, "this", "b"))
			assertErrors(source("§ a = 1\n§ b = 1\n$use"))
		}
		assertErrors(source("§ other.x = other.x\n§ a = 1\n§ b = 1"))
		assertErrors(
			source("if other.a == 1:\n    § a = 1\n§ b = 1\n§ this.x = 1\n§ a = 1"),
			error(12, ErrorKind.USE_BEFORE_ASSIGNED, "this", "a"),
		)
		// 初期値の中でも、初期値の無いフィールドに値が入る前には使えない。
		assertErrors(
			"val Test.x: int\n    get -> this.a\nclass:\n    var a: int\n    var b = this.x\n    constructor():\n        § a = 1",
			error(5, ErrorKind.USE_BEFORE_ASSIGNED, "this", "a"),
		)
		assertCommands(
			"val Test.x: int\n    get -> this.a\nclass:\n    val a = 2\n    val b = this.x\nsay §{new Test().b}",
			"say 2",
		)
	}

	/** 引数の違う `invoke` を持つ、拡張プロパティの値のクラス。 */
	private val tag = "Tag" to """
		class:
		    val name: string
		    constructor(name: string):
		        § this.name = name
		    fun operator invoke(n: int, [by] scale: int = 1) -> string:
		        say call §{this.name}
		        return "§{this.name}§{n * scale}"
		    fun operator invoke() -> Tag:
		        return new Tag(this.name + "+")
	"""

	@Test
	fun `メソッド、拡張関数、フィールド、拡張プロパティの順に、呼び出せるものを選ぶ`() = assertCommands(
		"""
			class:
			    val field = new Tag("field")
			    val static shared = new Tag("static")
			    fun method(text: string) -> string:
			        return "method " + text
			    fun field(text: string) -> string:
			        return "method " + text
			    fun all() -> string:
			        return this.method(1) + this.property(2)
			val Test.method: Tag
			    get -> new Tag("property")
			val Test.extension: Tag
			    get -> new Tag("property")
			fun Test.extension(text: string) -> string:
			    return "extension " + text
			val Test.field: Tag
			    get -> new Tag("property")
			val Test.shared: Tag
			    get -> new Tag("property")
			val Test.property: Tag
			    get -> new Tag("property")
			val t = new Test()
			say §{t.method("a")} §{t.extension("a")} §{t.field("a")}
			say §{t.method(1)}
			say §{t.extension(1)}
			say §{t.field(1)}
			say §{t.shared(1)}
			say §{t.property(3, by 2)}
			say §{t.property()()(1)}
			say §{t.all()}
		""",
		"say method a extension a method a",
		"say call property", "say property1",
		"say call property", "say property1",
		"say call field", "say field1",
		"say call property", "say property1",
		"say call property", "say property6",
		"say call property++", "say property++1",
		"say call property", "say call property", "say property1property2",
		others = arrayOf(tag),
	)

	@Test
	fun `使えないメソッドしか無ければ、拡張プロパティを呼び出す`() = assertCommands(
		"val Other.x: Tag\n    get -> new Tag(\"property\")\nsay §{new Other().x(1)}",
		"say call property", "say property1",
		others = arrayOf(tag, "Other" to "class:\n    fun private x(n: int) -> int:\n        return n"),
	)

	@Test
	fun `プリミティブ型の値とインターフェースの値の拡張プロパティを呼び出す`() = assertCommands(
		"""
			fun operator string.invoke(n: int) -> string:
			    return "§{this}-§n"
			val string.x: string
			    get -> this + this
			val double.x: string
			    get -> "double §{this}"
			val bool.x: string
			    get -> "bool §{this}"
			val Named.x: string
			    get -> this.name
			fun string.x(text: string) -> string:
			    return this + text
			const TEXT = "t"
			val n = 5
			say §{"a".x(1)} §{"a".x("b")} §{TEXT.x(2)} §{"a".x(1).x(2)}
			say §{1.x(2)} §{n.x(3)} §{0.5.x(4)} §{true.x(5)} §{new Dog().x(6)}
		""",
		"say aa-1 ab tt-2 aa-1aa-1-2", "say double 1.0-2 double 5.0-3 double 0.5-4 bool true-5 Pochi-6",
		others = animals,
	)

	@Test
	fun `呼び出す拡張プロパティの対象の値を、1 回だけ、引数より先に計算する`() = assertCommands(
		"""
			fun create(node: Node?) -> Node?:
			    say create
			    return node
			fun some() -> Node:
			    say some
			    return new Node("b")
			fun log(n: int) -> int:
			    say log §n
			    return n
			val Node.tag: Tag
			    get:
			        say get §{this.name}
			        return new Tag(this.name)
			fun Node.tag(text: string) -> string:
			    return this.name + text
			val a: Node? = new Node("a")
			say §{some().tag(log(1), by log(2))}
			say §{some().tag("c")}
			say §{create(a)?.tag(log(3)) ?: "none"}
			say §{create(null)?.tag(log(4)) ?: "none"}
			if a != null:
			    say §{a.tag(5)}
		""",
		"say some", "say get b", "say log 1", "say log 2", "say call b", "say b2",
		"say some", "say bc",
		"say create", "say get a", "say log 3", "say call a", "say a3",
		"say create", "say none",
		"say get a", "say call a", "say a5",
		others = arrayOf(node, tag),
	)

	@Test
	fun `型を省略したフィールドの初期値で、拡張プロパティを呼び出す`() = assertCommands(
		"""
			val Test.size: Tag
			    get -> new Tag("property")
			val Test.label: Tag
			    get -> new Tag("label")
			class:
			    val size = this.size(1)
			    val text = this.label(2)
			    fun size(n: int) -> int:
			        return n + 10
			val t = new Test()
			val size: int = t.size
			val text: string = t.text
			say §size §text
		""",
		"say call label", "say 11 label2",
		others = arrayOf(tag),
	)

	@Test
	fun `標準の format を、拡張プロパティの値より優先する`() {
		val properties = """
			val double.format: Tag
			    get -> new Tag("double")
			val float.format: Tag
			    get -> new Tag("float")
			val string.format: Tag
			    get -> new Tag("string")
		""".trimIndent()
		assertCommands(
			"$properties\nval x = 2.5d\nsay §{1.5.format(1)} §{x.format(digits = 2)}\nsay §{x.format().name} §{x.format(1, by 2)}\nsay §{\"a\".format(1)}",
			"say 1.5 2.50", "say call double", "say double+ double2", "say call string", "say string1",
			others = arrayOf(tag),
		)
		// どちらにも渡せなければ、標準の `format` のエラーにする。
		assertErrors(
			"$properties\n§ 1.5.format(\"a\")\n§ 1.5.format(1, 2, 3)\n§ 1.5.format(unknown)",
			error(7, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error(8, ErrorKind.TOO_MANY_ARGUMENTS, "format", "1", "3"),
			error(9, ErrorKind.UNKNOWN_VARIABLE, "unknown"),
			others = arrayOf(tag),
		)
		// 値に `invoke` が無ければ、拡張プロパティが無いときと同じにする。
		val body = "say §{1.5.format(1)}\n§ 1.5.format(\"a\")\n§ 1.5.format()\n§ \"a\".format(1)\n§ 1.format(1)"
		for (source in listOf(body, "$body\nval double.format: int\n    get -> 1\nval string.format: int\n    get -> 1\nval int.format: int\n    get -> 1")) {
			assertErrors(
				source,
				error(2, ErrorKind.TYPE_MISMATCH, "int", "string"),
				error(3, ErrorKind.MISSING_ARGUMENT, "format", "digits"),
				error(4, ErrorKind.INVALID_OPERAND, "format", "string"),
				error(5, ErrorKind.INVALID_OPERAND, "format", "int"),
			)
		}
	}

	@Test
	fun `呼び出せない拡張プロパティを、エラーにする`() {
		val signatures = "Tag.invoke(n: int, [by] scale: int) -> string, Tag.invoke() -> Tag"
		assertErrors(
			"""
				val t = new Test()
				val n: Test? = find()
				§ t.tag("a")
				§ t.count(1)
				§ "a".count(1)
				§ t.size(1)
				§ t.maybe(1)
				§ n.tag(1)
				§ t.f("a")
				§ t.f(missing)
				§ t.g(1)
				§ 1.tag("a")
				val x: int = t.tag(1)
				§ t.tag(m = 1)
				§ Test.tag(1)
				fun find() -> Test?:
				    return null
				val Test.tag: Tag
				    get -> new Tag("a")
				val int.tag: Tag
				    get -> new Tag("a")
				val Test.count: int
				    get -> 1
				val string.count: int
				    get -> 1
				val Test.size: Tag
				    get -> new Tag("a")
				val Test.maybe: Tag?
				    get -> null
				val Test.f: Tag
				    get -> new Tag("a")
				val Test.g: int
				    get -> 1
				fun Test.g(text: string):
				    pass
				class:
				    val size = 1
				    fun f(n: int):
				        pass
			""",
			error(3, ErrorKind.NO_MATCHING_FUNCTION, "invoke", "string", signatures),
			error(4, ErrorKind.UNKNOWN_MEMBER, "Test", "count"),
			error(5, ErrorKind.UNSUPPORTED_SYNTAX, "."),
			error(6, ErrorKind.UNKNOWN_MEMBER, "Test", "size"),
			error(7, ErrorKind.NULLABLE_VALUE, "Tag?"),
			error(8, ErrorKind.NULLABLE_VALUE, "Test?"),
			error(9, ErrorKind.NO_MATCHING_FUNCTION, "f", "string", "f(n: int)"),
			error(10, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			error(11, ErrorKind.TYPE_MISMATCH, "string", "int"),
			error(12, ErrorKind.NO_MATCHING_FUNCTION, "invoke", "string", signatures),
			error(13, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error(14, ErrorKind.NO_MATCHING_FUNCTION, "invoke", "int", signatures),
			error(15, ErrorKind.UNKNOWN_MEMBER, "Test", "tag"),
			others = arrayOf(tag),
		)
	}

	@Test
	fun `1 つに決まらない拡張プロパティの呼び出しを、ほかに呼び出せるものが無いときだけエラーにする`() {
		val properties = "val Named.x: Tag\n    get -> new Tag(\"a\")\nval Aged.x: Tag\n    get -> new Tag(\"b\")\nval dog = new Dog()"
		val ambiguous = error(6, ErrorKind.AMBIGUOUS_EXTENSION_PROPERTY, "x", "Named.x, Aged.x")
		val others = arrayOf(tag, *animals)
		assertErrors("$properties\n§ dog.x(1)", ambiguous, others = others)
		assertErrors("$properties\n§ dog.x(\"a\", unknown)", ambiguous, error(6, ErrorKind.UNKNOWN_VARIABLE, "unknown"), others = others)
		val extension = "fun Dog.x(n: int) -> int:\n    return n"
		assertCommands("$properties\nsay §{dog.x(1)}\n$extension", "say 1", others = others)
		assertErrors("$properties\n§ dog.x(\"a\")\n$extension", ambiguous, others = others)
		val method = "Dog" to "class:\n    L Named\n    L Aged\n    val override name: string\n        get -> \"a\"\n    val override age: int\n        get -> 1\n    fun x(n: int) -> int:\n        return n"
		val othersWithMethod = arrayOf(tag, *animals.filter { it.first != "Dog" }.toTypedArray(), method)
		assertCommands("$properties\nsay §{dog.x(1)}", "say 1", others = othersWithMethod)
		assertErrors("$properties\n§ dog.x(\"a\")", ambiguous, others = othersWithMethod)
	}

	@Test
	fun `間違いのある拡張プロパティを呼び出しても、エラーを追加しない`() {
		val calls = "\n§ \"a\".x(1)\nval s: string = \"a\".x(1)\n§ \"a\".x(1, 2).unknown"
		val get = "\n    get -> new Tag(\"a\")"
		val unknown = mapOf(
			"val string?.x: Tag$get" to error(1, ErrorKind.NULLABLE_RECEIVER, "string?"),
			"val Unknown.x: Tag$get" to error(1, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			"val string.x = 1$get" to error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "x"),
			"val string.x$get" to error(1, ErrorKind.MISSING_PROPERTY_TYPE, "x"),
			"val string.x: Unknown$get" to error(1, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			"val string[].x: Tag$get" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			"val string.x: Tag[]$get" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			"val string.x:$get" to error(1, ErrorKind.UNEXPECTED_END),
		)
		// 型の分かる宣言では、渡せる引数で呼び出す。
		val known = mapOf(
			"val string.x: Tag = 1$get" to error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "x"),
			"val string.x: Tag" to error(1, ErrorKind.MISSING_ACCESSOR, "x", "get"),
			"val static string.x: Tag$get" to error(1, ErrorKind.MISPLACED_MODIFIER, "static", "val"),
			"val string.x: Tag$get$get" to error(3, ErrorKind.INVALID_ACCESSOR, "get"),
		)
		val validCalls = "\n§ \"a\".x(1)\nval s: string = \"a\".x(1)"
		for ((declaration, expected) in unknown.mapKeys { it.key to calls } + known.mapKeys { it.key to validCalls }) {
			val (property, uses) = declaration
			assertErrors(property + uses, expected, others = arrayOf(tag))
			assertErrors("class:\n${property.prependIndent("    ")}$uses", expected.copy(line = expected.line + 1), others = arrayOf(tag))
		}
		val property = "val string.x: Tag$get"
		assertErrors("interface:\n${property.prependIndent("    ")}$calls", error(2, ErrorKind.MISPLACED_EXTENSION_PROPERTY, "x"), others = arrayOf(tag))
		assertErrors("fun f():\n${property.prependIndent("    ")}$calls", error(2, ErrorKind.MISPLACED_EXTENSION_PROPERTY, "x"), others = arrayOf(tag))
		assertErrors(
			"$property\nclass:\n${property.prependIndent("    ")}$calls",
			error(4, ErrorKind.DUPLICATE_EXTENSION_PROPERTY, "string.x"),
			others = arrayOf(tag),
		)
		// 同じ名前の関数があっても、渡せなければ、分からない拡張プロパティのつもりだったかもしれない。
		assertErrors(
			"val string?.x: Tag$get\nfun string.x(n: bool) -> int:\n    return 1\nval i: string = \"a\".x(true)$calls\n§ 1.5.format(\"a\")\nval Unknown.format: Tag$get",
			error(1, ErrorKind.NULLABLE_RECEIVER, "string?"),
			error(5, ErrorKind.TYPE_MISMATCH, "string", "int"),
			error(10, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			others = arrayOf(tag),
		)
		// 親クラスが分からなければ、優先するメソッドかフィールドがあるかもしれない。
		assertErrors(
			"class:\n    L extends Unknown\nval Test.x: Tag$get\nval s: int = new Test().x(1)\n§ new Test().x(\"a\")",
			error(2, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			others = arrayOf(tag),
		)
	}

	@Test
	fun `間違いのある拡張プロパティの値に invoke が無くても、呼び出した行にエラーを追加しない`() {
		val get = "\n    get -> 1"
		val set = "\n    set (value):\n        pass"
		val declarations = mapOf(
			"val T.x: int = 1$get" to listOf(error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "x")),
			"val T.x: int" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, "x", "get")),
			"val T.x: int\n    get" to listOf(error(2, ErrorKind.MISSING_BLOCK_COLON)),
			"var T.x: int$get" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, "x", "set")),
			"var T.x: int$set" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, "x", "get")),
			"var T.x: int" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, "x", "get"), error(1, ErrorKind.MISSING_ACCESSOR, "x", "set")),
			"val static T.x: int$get" to listOf(error(1, ErrorKind.MISPLACED_MODIFIER, "static", "val")),
			"val open T.x: int$get" to listOf(error(1, ErrorKind.MISPLACED_MODIFIER, "open", "val")),
			"var T.x: int$get\n    set static (value):\n        pass" to listOf(error(3, ErrorKind.MISPLACED_MODIFIER, "static", "set")),
			"val T.x: int$get$set" to listOf(error(3, ErrorKind.INVALID_ACCESSOR, "set")),
			"val T.x: int$get$get" to listOf(error(3, ErrorKind.INVALID_ACCESSOR, "get")),
			"var T.x: int$get$set$set" to listOf(error(5, ErrorKind.INVALID_ACCESSOR, "set")),
			"val T.x: int\n    get private -> 1" to listOf(error(2, ErrorKind.MISPLACED_MODIFIER, "private", "get")),
		)
		val others = arrayOf("Box" to "class:\n    pass")
		for ((receiver, value) in listOf("Box" to "new Box()", "string" to "\"a\"")) {
			val calls = "\n§ $value.x(1)\nval s: string = $value.x()\n§ $value.x(1).unknown\n§ $value.x(missing)"
			// 同じ名前の関数があれば、その関数に渡せない原因を報告する。
			val function = "\nfun $receiver.x(n: bool) -> int:\n    return 1\nval i: string = $value.x(true)"
			for ((declaration, expected) in declarations) {
				val property = declaration.replace("T.x", "$receiver.x")
				for ((source, offset) in listOf(property to 0, "class:\n${property.prependIndent("    ")}" to 1)) {
					val errors = expected.map { it.copy(line = it.line + offset) }.toTypedArray()
					val end = source.lines().size
					assertErrors(source + calls, *errors, error(end + 4, ErrorKind.UNKNOWN_VARIABLE, "missing"), others = others)
					assertErrors(
						"$source$function\n§ $value.x(1)",
						*errors, error(end + 3, ErrorKind.TYPE_MISMATCH, "string", "int"), error(end + 4, ErrorKind.TYPE_MISMATCH, "bool", "int"),
						others = others,
					)
				}
			}
			val accessError = if (receiver == "Box") error(3, ErrorKind.UNKNOWN_MEMBER, "Box", "x") else error(3, ErrorKind.UNSUPPORTED_SYNTAX, ".")
			assertErrors("val $receiver.x: int$get\n§ $value.x(1)", accessError, others = others)
		}
		// トップレベルでは、アクセス修飾子も使えない。
		assertErrors("val private string.x: int$get\n§ \"a\".x(1)", error(1, ErrorKind.MISPLACED_MODIFIER, "private", "val"))
		// 標準の `format` を呼び出せるときは、今までどおり使う。
		assertErrors(
			"val double.format: int = 1$get\nval s: int = 1.5.format(1)\n§ 1.5.format(\"a\")",
			error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "format"), error(3, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error(4, ErrorKind.TYPE_MISMATCH, "int", "string"),
		)
		assertErrors("val string.format: int = 1$get\n§ \"a\".format(1)", error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "format"))
	}

	@Test
	fun `中身に間違いのある拡張プロパティの値に invoke が無くても、呼び出した行にエラーを追加しない`() {
		val set = "\n    set (value):\n        pass"
		val others = arrayOf(tag, "Box" to "class:\n    pass")
		for ((receiver, value) in listOf("Box" to "new Box()", "string" to "\"a\"")) {
			val invalid = mapOf(
				"val $receiver.x: int\n    get -> new Tag(\"a\")" to error(2, ErrorKind.TYPE_MISMATCH, "int", "Tag"),
				"val $receiver.x: int\n    get -> field" to error(2, ErrorKind.UNKNOWN_VARIABLE, "field"),
				"var $receiver.x: int\n    get -> 1\n    set (value):\n        § field = value" to error(4, ErrorKind.UNKNOWN_VARIABLE, "field"),
				"var $receiver.x: int\n    get:\n        pass$set" to error(2, ErrorKind.MISSING_RETURN, "x"),
			)
			val missing =
				if (receiver == "Box") error(1, ErrorKind.UNKNOWN_MEMBER, "Box", "x") else error(1, ErrorKind.UNSUPPORTED_SYNTAX, ".")
			val calls = listOf("§ $value.x(1)", "val s: string = $value.x()", "§ $value.x(missing)")
			val uses = listOf(calls.joinToString("\n"), "fun f():\n" + calls.joinToString("\n").prependIndent("    "))

			fun check(property: String, errors: List<CompileError>, hasMissing: Boolean) {
				for (use in uses) for ((declaration, offset) in listOf(property to 0, "class:\n${property.prependIndent("    ")}" to 1)) {
					for (isUsedFirst in listOf(true, false)) {
						val useStart = (if (isUsedFirst) 0 else declaration.lines().size) + use.lines().size - calls.size
						val declarationStart = offset + if (isUsedFirst) use.lines().size else 0
						val useErrors = calls.indices.flatMap { index ->
							listOfNotNull(
								missing.copy(line = useStart + index + 1).takeIf { hasMissing },
								error(useStart + index + 1, ErrorKind.UNKNOWN_VARIABLE, "missing").takeIf { index == 2 },
							)
						}
						val expected = (errors.map { it.copy(line = it.line + declarationStart) } + useErrors).sortedBy { it.line }
						val source = if (isUsedFirst) "$use\n$declaration" else "$declaration\n$use"
						assertErrors(source, *expected.toTypedArray(), others = others)
					}
				}
			}
			for ((property, error) in invalid) check(property, listOf(error), hasMissing = false)
			check("var $receiver.x: int\n    get -> 1$set", emptyList(), hasMissing = true)
		}
		assertErrors("§ \"a\".format(1)\nval string.format: int\n    get -> \"a\"", error(3, ErrorKind.TYPE_MISMATCH, "int", "string"))
		// 中身の間違いが、拡張プロパティの値の呼び出しだけなら、その行のエラーを残す。
		assertErrors("val string.x: int\n    get -> this.x(1)", error(2, ErrorKind.UNSUPPORTED_SYNTAX, "."))
		assertErrors(
			"val string.x: int\n    get -> this.y(1)\nval string.y: int\n    get -> this.x(1)",
			error(2, ErrorKind.UNSUPPORTED_SYNTAX, "."), error(4, ErrorKind.UNSUPPORTED_SYNTAX, "."),
		)
	}

	@Test
	fun `クラス名だけで使えるクラスの拡張プロパティを、4 種類の取り込みで使う`() {
		val library = libraryWith(SourceFile("lmc.lang.Texts", "Texts.lmc", library("lmc.lang", "standard").withDollars()))
		val kit = load(
			"p.User" to """
				package p
				import a.Named
				import b.*
				say §{"x".named} §{"x".star} §{"x".same} §{"x".standard} §{"x".own}
				§ "x".named = "1"
				§ "x".star += "2"
				class:
				    val string.own: string
				        get -> this.star
			""",
			"a.Named" to library("a", "named"),
			"b.Star" to library("b", "star"),
			"p.Same" to library("p", "same"),
			kit = ScriptTestKit(library = library),
		)
		kit.vm.invokeStatic("p.User", "main()I")
		assertEquals(listOf("say named x star x same x standard x star x", "say named x 1", "say star x star x2"), kit.commands)
	}

	@Test
	fun `import していないクラスと、ほかのファイルのトップレベルの拡張プロパティは使えない`() {
		val top = "val string.top: string\n    get -> this\nval Animal.top: string\n    get -> \"\""
		assertFileErrors(
			"User" to "import a.Named\nsay §{\"x\".other} §{\"x\".top}\nsay §{new Animal().top}\n§ \"x\".other = \"\"\n§ new Animal().top += 1\n§ \"x\".other(1)\n§ new Animal().top(1)",
			"a.Named" to library("a", "named") + "\nval string.top: string\n    get -> this",
			"a.Other" to library("a", "other"),
			"Top" to top,
			"Animal" to "class:\n    pass",
			expected = listOf(2, 4, 6).map { fileError("User", it, ErrorKind.UNSUPPORTED_SYNTAX, ".") } +
				listOf(3, 5, 7).map { fileError("User", it, ErrorKind.UNKNOWN_MEMBER, "Animal", "top") },
		)
	}

	@Test
	fun `クラス名の優先順位で隠れたクラスの拡張プロパティを、候補に含めない`() {
		assertRuns(
			"User" to "import a.Lib\nimport b.*\nsay §{\"x\".f}",
			"Lib" to library("", "f", "same"), "a.Lib" to library("a", "f", "named"), "b.Lib" to library("b", "f", "star"),
			expected = listOf("say named x"),
		)
		assertRuns(
			"User" to "import b.*\nsay §{\"x\".f}",
			"Lib" to library("", "f", "same"), "b.Lib" to library("b", "f", "star"),
			expected = listOf("say same x"),
		)
	}

	@Test
	fun `アクセス修飾子で使えない拡張プロパティを、候補から除く`() {
		val lib = "a.Lib" to """
			package a
			import Animal
			import Dog
			import Tag
			import Box
			class open:
			    val private Dog.x: string
			        get -> "private"
			    val Animal.x: string
			        get -> "public"
			    var protected string.y: string
			        get -> "protected"
			        set (value):
			            say y §value
			    var private string.z: Tag
			        get -> new Tag("z")
			        set (value):
			            pass
			    val private string.n: int
			        get -> 1
			    val private Box.secret: int
			        get -> 1
			    val private Box.shared: int
			        get -> 1
			    val private Box.w: int
			        get -> 1
			    fun static text() -> string:
			        return new Dog().x + "z".z.name
		"""
		val files = arrayOf(
			lib,
			"Animal" to "class open:\n    pass",
			"Dog" to "class:\n    L extends Animal",
			"Tag" to "class:\n    val name: string\n    constructor(name: string):\n        § this.name = name\n    fun operator invoke(n: int):\n        pass",
			"Box" to "class:\n    val private secret = 1\n    var static shared = 1",
			"a.Hidden" to "package a\nclass private:\n    val string.hidden: int\n        get -> 1",
		)
		assertRuns(
			"User" to "import a.Lib\nsay §{new Dog().x} §{Lib.text()} §{new Child().child()}",
			"Child" to "import a.Lib\nclass:\n    L extends Lib\n    fun child() -> string:\n        § \"x\".y = \"1\"\n        return \"x\".y",
			*files,
			expected = listOf("say y 1", "say public privatez protected"),
		)
		val uses = listOf(
			"say §{\"x\".y}", "§ \"x\".y = \"\"", "§ \"x\".y += \"\"", "§ \"x\".y(1)",
			"val a: int = \"x\".z", "§ \"x\".z = 1", "§ \"x\".z++", "§ \"x\".z(1)", "§ \"x\".z(\"a\")", "§ \"x\".n(1)", "§ new Box().w = 1",
			"§ 1.z(1)", "say §{\"x\".hidden}", "say §{new Lib().z}",
			"say §{new Box().secret}", "say §{new Box().shared}",
		)
		val inaccessible = listOf("y" to "protected", "y" to "protected", "y" to "protected", "y" to "protected") +
			List(5) { "z" to "private" } + listOf("n" to "private", "w" to "private")
		assertFileErrors(
			"User" to "import a.*\n${uses.joinToString("\n")}",
			*files,
			expected = inaccessible.mapIndexed { index, (name, access) -> fileError("User", index + 2, ErrorKind.INACCESSIBLE_MEMBER, name, access) } + listOf(
				fileError("User", 13, ErrorKind.UNSUPPORTED_SYNTAX, "."),
				fileError("User", 14, ErrorKind.UNSUPPORTED_SYNTAX, "."),
				fileError("User", 15, ErrorKind.UNKNOWN_MEMBER, "a.Lib", "z"),
				fileError("User", 16, ErrorKind.INACCESSIBLE_MEMBER, "secret", "private"),
				fileError("User", 17, ErrorKind.STATIC_THROUGH_INSTANCE, "shared", "Box.shared"),
			),
		)
	}

	@Test
	fun `set のアクセス修飾子を、拡張プロパティを宣言したクラスを基準に調べる`() {
		val lib = "Lib" to """
			class open:
			    var Box.a: int
			        get -> 1
			        set private (value):
			            say a §value
			    var Box.b: int
			        get -> 2
			        set protected (value):
			            say b §value
			    fun static write(box: Box):
			        § box.a = 5
			        § box.a += 5
			        § box.b++
		"""
		val writes = listOf("§ box.a = 1", "§ box.a += 1", "§ box.a++", "§ box.b = 1", "§ box.b += 1", "§ --box.b")
		fun method(lines: List<String>, name: String = "write") = "    fun static $name(box: Box):\n" + lines.joinToString("\n").prependIndent("        ")
		assertRuns(
			"User" to "val box = new Box()\nsay §{box.a} §{box.b}\n§ Lib.write(box)\n§ Child.writeChild(box)",
			lib,
			"Child" to "class:\n    L extends Lib\n${method(writes.drop(3), "writeChild")}",
			"Box" to "class:\n    pass",
			expected = listOf("say 1 2", "say a 5", "say a 6", "say b 3", "say b 1", "say b 3", "say b 1"),
		)
		// 対象の値のクラスと、その子クラスからも、書き込めない。
		val privateErrors = List(3) { Triple(it, "a", "private") }
		val allErrors = privateErrors + List(3) { Triple(it + 3, "b", "protected") }
		fun errors(name: String, start: Int, expected: List<Triple<Int, String, String>>) =
			expected.map { (index, property, access) -> fileError(name, start + index, ErrorKind.INACCESSIBLE_MEMBER, property, access) }
		assertFileErrors(
			"User" to "val box = new Box()\n${writes.joinToString("\n")}",
			lib,
			"Box" to "class open:\n${method(writes)}",
			"BoxChild" to "class:\n    L extends Box\n${method(writes, "writeChild")}",
			"Child" to "class:\n    L extends Lib\n${method(writes, "writeChild")}",
			expected = errors("User", 2, allErrors) + errors("Box", 3, allErrors) + errors("BoxChild", 4, allErrors) + errors("Child", 4, privateErrors),
		)
	}

	@Test
	fun `読み取れないフィールドと同じ名前の拡張プロパティを使う`() {
		val box = "Box" to """
			class open:
			    var private x = 1
			    var protected y = 2
			    val private tag = 3
			    fun text() -> string:
			        return "§{this.x} §{this.y} §{this.tag}"
		"""
		val property = { name: String -> "var Box.$name: int\n    get -> 10\n    set (value):\n        say $name §value" }
		val properties = "${property("x")}\n${property("y")}\nval Box.tag: Tag\n    get -> new Tag(\"property\")"
		val uses = "val box = new Box()\nsay §{box.x} §{box.y}\n§ box.x = 5\n§ box.y += 5\n§ box.x++\nsay §{box.tag(1)}\nsay §{box.text()}"
		val expected = listOf("say 10 10", "say x 5", "say y 15", "say x 11", "say call property", "say property1", "say 1 2 3")
		assertRuns("User" to "$uses\n$properties", box, tag, expected = expected)
		assertRuns("User" to uses, "Lib" to "class:\n${properties.prependIndent("    ")}", box, tag, expected = expected)
		// 子クラスからは、`protected` のフィールドを読み取れる。
		assertRuns(
			"User" to "§ new Child().f()",
			"Child" to "class:\n    L extends Box\n    fun f():\n        say §{this.x} §{this.y}",
			"Lib" to "class:\n${properties.prependIndent("    ")}", box, tag,
			expected = listOf("say 10 2"),
		)
	}

	@Test
	fun `2 つのクラスの拡張プロパティの重なりを、使ったときだけ報告する`() {
		val property = { type: String, name: String, value: String ->
			"    var $type.$name: string\n        get -> \"$value\"\n        set (value):\n            pass"
		}
		val files = arrayOf(
			"a.Lib" to "package a\nimport Animal\nclass:\n${property("string", "quoted", "a")}\n${property("Animal", "g", "animal")}",
			"B" to "class:\n${property("string", "quoted", "b")}\n${property("Dog", "g", "dog")}",
			"Animal" to "class open:\n    pass",
			"Dog" to "class:\n    L extends Animal",
		)
		assertRuns("User" to "import a.*\nsay §{new Dog().g} §{new Animal().g}", *files, expected = listOf("say dog animal"))
		val quoted = "B.string.quoted, a.Lib.string.quoted"
		assertErrors(
			"import a.*\nsay §{\"x\".quoted}\n§ \"x\".quoted = \"\"\n§ \"x\".quoted += \"\"\n§ \"x\".quoted(1)\n§ 1.quoted\nsay §{new Dog().g}\nclass:\n${property("Dog", "g", "own")}",
			*(2..5).map { error(it, ErrorKind.AMBIGUOUS_EXTENSION_PROPERTY, "quoted", quoted) }.toTypedArray(),
			error(6, ErrorKind.UNSUPPORTED_SYNTAX, "."),
			error(7, ErrorKind.AMBIGUOUS_EXTENSION_PROPERTY, "g", "Dog.g, B.Dog.g"),
			others = files,
		)
	}

	@Test
	fun `読み取れないファイルに拡張プロパティがあるかもしれないときは、エラーを追加せずに止める`() {
		val unreadable = "a.Lib" to "package a\nclass:\n    1 2"
		val duplicated =
			"a.Lib" to "package a\nclass:\n    val string.x: int\n        get -> 1\n    val string.x: string\n        get -> \"\"\n    val Unknown.x: int\n        get -> 1"
		val uses = listOf(
			"val s: string = \"a\".x", "val i: int = \"a\".x", "§ \"a\".x = 1", "§ \"a\".x += 1", "§ \"a\".x++", "§ \"a\".x(1)", "§ 1.x(1)",
			"§ new Foo().x(1)",
		)
		// 使えないフィールドがあっても、同じ名前の拡張プロパティの宣言に間違いがあれば、そのつもりだったかもしれない。
		val fieldUses = listOf("say §{new Foo().x}", "§ new Foo().x = 1")
		val others = arrayOf("Foo" to "class:\n    var private x = 1", "Bar" to "class:\n    pass")
		for ((broken, brokenUses) in listOf(unreadable to uses, duplicated to uses + fieldUses)) {
			val brokenErrors = compileErrors(broken)
			for (use in brokenUses) {
				val source = "import a.*\n$use\nval Bar.x: int\n    get -> 1"
				assertFileErrors("User" to source, *others, broken, expected = brokenErrors)

				val kit = ScriptTestKit()
				val errors = kit.compile(kit.project("lmc/broken", broken), kit.project("lmc/user", "User" to source.withDollars(), *others))
				assertEquals(
					listOf(CompileError("lmc/user/User.lmc", 2, ErrorKind.PROJECT_STOPPED, listOf("a.Lib", "lmc/broken"))),
					errors["lmc/user"], use,
				)
			}
		}
		assertFileErrors(
			"User" to "import a.*\n${fieldUses.joinToString("\n")}", *others, unreadable,
			expected = compileErrors(unreadable) + listOf(2, 3).map { fileError("User", it, ErrorKind.INACCESSIBLE_MEMBER, "x", "private") },
		)
		// `import` の間違いを直すと、使えるかもしれない。
		assertErrors("import Missing\n${uses.joinToString("\n")}", error(1, ErrorKind.UNKNOWN_CLASS, "Missing"), others = others)
	}

	@Test
	fun `読み取れないファイルがあっても、当てはまるフィールドと拡張プロパティを使うファイルは止めない`() {
		val kit = ScriptTestKit()
		val source = """
			import a.*
			say §{new Foo().x} §{"a".x}
			§ "a".x = 2
			var string.x: int
			    get -> 1
			    set (value):
			        say set §value
		"""
		val errors = kit.compile(
			kit.project("lmc/broken", "a.Lib" to "package a\nval x = ("),
			kit.project("lmc/user", "User" to source.trimIndent(), "Foo" to "class:\n    val x = 5"),
		)
		assertTrue(errors.getValue("lmc/broken").isNotEmpty())
		assertEquals(emptyList(), errors["lmc/user"])
		kit.vm.confirm()
		kit.vm.invokeStatic("User", "main()I")
		assertEquals(listOf("say 5 1", "say set 2"), kit.commands)
	}

	@Test
	fun `ほかのファイルの間違いのある拡張プロパティを使っても、エラーを追加しない`() {
		val get = "\n    get -> 1"
		val set = "\n    set (value):\n        pass"
		val declarations = mapOf(
			"var string?.x: int$get$set" to error(1, ErrorKind.NULLABLE_RECEIVER, "string?"),
			"var Unknown.x: int$get$set" to error(1, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			"var string.x: int = 1$get$set" to error(1, ErrorKind.STORED_EXTENSION_PROPERTY, "x"),
			"var string.x$get$set" to error(1, ErrorKind.MISSING_PROPERTY_TYPE, "x"),
			"var string.x: Unknown$get$set" to error(1, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			"var string.x: int$get" to error(1, ErrorKind.MISSING_ACCESSOR, "x", "set"),
			"var static string.x: int$get$set" to error(1, ErrorKind.MISPLACED_MODIFIER, "static", "var"),
			"var string.x: int$get$get$set" to error(3, ErrorKind.INVALID_ACCESSOR, "get"),
			"var string[].x: int$get$set" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			"var string.x: int\n    get -> \"a\"$set" to error(2, ErrorKind.TYPE_MISMATCH, "int", "string"),
			"var string.x: int\n    get -> field$set" to error(2, ErrorKind.UNKNOWN_VARIABLE, "field"),
			"var string.x: int\n    get:\n        pass$set" to error(2, ErrorKind.MISSING_RETURN, "x"),
			"var string.x: int$get\n    set (value):\n        § missing" to error(4, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		)
		val calls = "\n§ \"a\".x(1)\n§ \"a\".x(1).unknown"
		for ((declaration, expected) in declarations) {
			assertFileErrors(
				"User" to USE.trim() + ASSIGNMENTS + calls,
				"Lib" to "class:\n${declaration.prependIndent("    ")}",
				expected = listOf(expected.copy(path = "lmc/p/Lib.lmc", line = expected.line + 1)),
			)
		}
		// 間違いが無ければ、呼び出せないことを報告する。
		assertFileErrors(
			"User" to "§ \"a\".x(1)", "Lib" to "class:\n    val string.x: int\n        get -> 1",
			expected = listOf(fileError("User", 1, ErrorKind.UNSUPPORTED_SYNTAX, ".")),
		)
	}

	@Test
	fun `分からない親クラスのフィールドかもしれない名前で、static 変数の使い方と使えない拡張プロパティを報告しない`() {
		val uses = "        val a: string = this.y\n        § this.y = 1\n        § this.y(1)\n        say §{this.z}\n        § this.z = 1\n        § this.z(1)"
		assertErrors(
			"val Test.y: int\n    get -> 1\nclass:\n    L extends Unknown\n    var static y = 1\n    fun f():\n$uses",
			error(4, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			others = arrayOf("Lib" to "class:\n    val private Test.z: int\n        get -> 1"),
		)
		// 1 つに決まらないときも、報告しない。
		assertErrors(
			"val Named.y: int\n    get -> 1\nval Aged.y: int\n    get -> 1\nclass:\n    L extends Unknown\n    var static y = 1\n    fun f():\n        say §{this.y}",
			error(6, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			others = animals,
		)
		// 当てはまる拡張プロパティが無ければ、今までどおり報告する。
		assertErrors(
			"class:\n    L extends Unknown\n    var static y = 1\n    fun f():\n        say §{this.y}",
			error(2, ErrorKind.UNKNOWN_CLASS, "Unknown"), error(5, ErrorKind.STATIC_THROUGH_INSTANCE, "y", "Test.y"),
		)
	}

	@Test
	fun `言語ガイドの拡張プロパティの例を実行する`() {
		val properties = """
			val string.quoted: string
			    get -> "\"" + this + "\""

			var Monster.percent: int
			    get -> this.health * 100 / this.maxHealth
			    set (value):
			        § this.health = this.maxHealth * value / 100
		""".trimIndent()
		val uses = """
			say §{"a".quoted}
			val monster = new Monster(7, 20)
			say §{monster.percent}
			§ monster.percent = 50
			say §{monster.health} §{monster.percent}
			§ monster.percent += 25
			say §{monster.health} §{"§{monster.percent}%".quoted}
		""".trimIndent()
		val monster = "Monster" to """
			class:
			    var health: int
			    val maxHealth: int
			    constructor(health: int, maxHealth: int):
			        § this.health = health
			        § this.maxHealth = maxHealth
		"""
		val commands = listOf("say \"a\"", "say 35", "say 10 50", "say 15 \"75%\"")
		assertRuns("User" to "$properties\n\n$uses", monster, expected = commands)
		assertRuns("User" to uses, "Lib" to "class:\n${properties.prependIndent("    ")}", monster, expected = commands)
	}

	@Test
	fun `拡張プロパティ、拡張関数、infix 関数、演算子の関数を、複数のファイルで互いの中から使う`() = assertRuns(
		"User" to """
			import geo.*
			val Vec.label: string
			    get -> "sum §{this.sum}".quoted * 2
			fun operator Vec.minus(other: Vec) -> Vec:
			    return new Vec(this.x - other.x, this.y - other.y)
			fun infix Vec.gap(other: Vec) -> int:
			    return (this - other).norm
			val a = new Vec(1, 2)
			val b = new Vec(3, 5)
			say §{a.label} §{b.norm} §{a dot b}
			say §{a.doubled + b} §{(a + b).doubled.sum} §{a gap b} §{a.doubled over b} §{b over a.doubled}
			§ b.mean = a.doubled.sum
			say §b §{b.mean}
			§ b.mean += a dot a
			say §b §{b.mean++} §{b.scale(a.norm).mean}
			§ a.twin += b
			say §a §{a.twin(3)}
		""",
		"geo.Vec" to """
			package geo
			class:
			    var x: int
			    var y: int
			    constructor(x: int, y: int):
			        § this.x = x
			        § this.y = y
			    fun operator plus(other: Vec) -> Vec:
			        return new Vec(x + other.x, y + other.y)
			    fun operator invoke(scale: int) -> string:
			        return this.scale(scale).text.quoted
			    fun infix dot(other: Vec) -> int:
			        return new Vec(x * other.x, y * other.y).sum
			    fun override toString() -> string:
			        return this.text
		""",
		"geo.Vectors" to """
			package geo
			class:
			    val Vec.sum: int
			        get -> this.x + this.y
			    val Vec.norm: int
			        get -> this dot this
			    val Vec.doubled: Vec
			        get -> this + this
			    val Vec.text: string
			        get -> "(§{this.x}, §{this.y})"
			    var Vec.mean: int
			        get:
			            return this.sum / 2
			        set (value):
			            § this.x = value
			            § this.y = value
			    var Vec.twin: Vec
			        get -> this.scale(1)
			        set (value):
			            § this.mean = value.mean
			    fun Vec.scale(n: int) -> Vec:
			        return new Vec(this.x * n, this.y * n)
			    fun infix Vec.over(other: Vec) -> bool:
			        return this.norm > other.norm
		""",
		"geo.Texts" to """
			package geo
			class:
			    val string.quoted: string
			        get -> "'" + this + "'"
			    fun operator string.mul(count: int) -> string:
			        return count <= 1 ? this : this + this * (count - 1)
		""",
		// b は (3, 5) から (6, 6)、(11, 11)、(12, 12) の順に変わる。a は、(1, 2) + (12, 12) の平均の (13, 13) になる。
		expected = listOf(
			"say 'sum 3''sum 3' 34 13",
			"say (5, 9) 22 13 false true",
			"say (6, 6) 6",
			"say (11, 11) 11 60",
			"say (13, 13) '(39, 39)'",
		),
	)

	@Test
	fun `1 つのファイルに混ぜた拡張プロパティの間違いを、すべて 1 回ずつ報告する`() {
		val get = "\n    get -> 1"
		val set = "\n    set (value):\n        pass"
		val lines = mutableListOf<String>()
		val errors = mutableListOf<CompileError>()

		/** [text] を字下げ [indent] で足す。[expected] の行番号は、[text] の最初の行を 1 とする。 */
		fun add(text: String, vararg expected: CompileError, indent: String = "") {
			expected.mapTo(errors) { it.copy(line = it.line + lines.size) }
			lines += text.prependIndent(indent).lines()
		}

		/** `string` の拡張プロパティ [name] を、読み取り、代入、呼び出しで使う。 */
		fun use(name: String, isReadOnly: Boolean, isCallable: Boolean, indent: String = "") = add(
			"say §{\"a\".$name + 1}\n§ \"a\".$name = 1\n§ \"a\".$name++\n§ \"a\".$name(1)",
			*listOf(2, 3).filter { isReadOnly }.map { error(it, ErrorKind.READ_ONLY_VARIABLE, name) }.toTypedArray(),
			*listOf(4).filter { !isCallable }.map { error(it, ErrorKind.UNSUPPORTED_SYNTAX, ".") }.toTypedArray(),
			indent = indent,
		)

		// 名前ごとの宣言とエラー。
		fun unregistered(name: String) = listOf(
			"var string?.$name: int$get$set" to listOf(error(1, ErrorKind.NULLABLE_RECEIVER, "string?")),
			"val Unknown.$name: int$get" to listOf(error(1, ErrorKind.UNKNOWN_CLASS, "Unknown")),
			"val string[].$name: int$get" to listOf(error(1, ErrorKind.UNSUPPORTED_SYNTAX, "[")),
			"val string.$name:$get" to listOf(error(1, ErrorKind.UNEXPECTED_END)),
			"val string.$name: int get -> 1$get" to listOf(error(1, ErrorKind.UNEXPECTED_TOKEN, "get")),
		)
		fun registered(name: String) = listOf(
			"var string.$name: int = 1$get$set" to listOf(error(1, ErrorKind.STORED_EXTENSION_PROPERTY, name)),
			"val string.$name = 1$get" to listOf(error(1, ErrorKind.STORED_EXTENSION_PROPERTY, name)),
			"var string.$name$get$set" to listOf(error(1, ErrorKind.MISSING_PROPERTY_TYPE, name)),
			"val string.$name: Unknown$get" to listOf(error(1, ErrorKind.UNKNOWN_CLASS, "Unknown")),
			"val string.$name: int" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, name, "get")),
			"var string.$name: int" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, name, "get"), error(1, ErrorKind.MISSING_ACCESSOR, name, "set")),
			"var string.$name: int$get" to listOf(error(1, ErrorKind.MISSING_ACCESSOR, name, "set")),
			"val static string.$name: int$get" to listOf(error(1, ErrorKind.MISPLACED_MODIFIER, "static", "val")),
			"val string.$name: int\n    get private -> 1" to listOf(error(2, ErrorKind.MISPLACED_MODIFIER, "private", "get")),
			"val string.$name: int$get$set" to listOf(error(3, ErrorKind.INVALID_ACCESSOR, "set")),
			"var string.$name: int$get$get$set" to listOf(error(3, ErrorKind.INVALID_ACCESSOR, "get")),
			"val string.$name: int\n    get -> \"a\"" to listOf(error(2, ErrorKind.TYPE_MISMATCH, "int", "string")),
			"val string.$name: int\n    get -> 1 +" to listOf(error(2, ErrorKind.UNEXPECTED_END)),
			"val string.$name: int\n    get:\n        pass" to listOf(error(2, ErrorKind.MISSING_RETURN, name)),
			"var string.$name: int\n    get -> field\n    set (value):\n        § field = value\n        say §{" to listOf(
				error(2, ErrorKind.UNKNOWN_VARIABLE, "field"), error(4, ErrorKind.UNKNOWN_VARIABLE, "field"), error(5, ErrorKind.UNCLOSED_EMBEDDING),
			),
		)
		val unregisteredCount = unregistered("x").size
		val names = List(unregisteredCount + registered("x").size) { it }
		fun declaration(name: String, index: Int) = (unregistered(name) + registered(name))[index]
		// 登録できない宣言では、`val` への代入かどうかが分からない。
		fun isReadOnly(index: Int) = index >= unregisteredCount && declaration("x", index).first.startsWith("val")

		// 中には文を書けるが、拡張プロパティは書けない場所。
		val blocks = listOf("fun block():", "if true:", "while false:", "try:\n    pass\ncatch (e: Exception):", "as(\"@a\"):", "when 1:\n    case 1:")
		val memberBlocks = listOf("constructor():", "fun method():")

		fun useAll(indent: String) {
			for (place in listOf("top", "member")) for (index in names) {
				use("$place$index", isReadOnly(index), isCallable = true, indent)
				use("${place}Valid$index", isReadOnly = false, isCallable = false, indent)
			}
			for (index in (blocks + memberBlocks).indices) use("misplaced$index", isReadOnly = false, isCallable = true, indent)
			use("private0", isReadOnly = true, isCallable = true, indent)
			use("duplicate", isReadOnly = false, isCallable = true, indent)
			add("say §{\"a\".missing}", error(1, ErrorKind.UNSUPPORTED_SYNTAX, "."), indent = indent)
		}

		fun declareAll(place: String, indent: String) {
			for (index in names) {
				val (text, expected) = declaration("$place$index", index)
				add(text, *expected.toTypedArray(), indent = indent)
				add("var string.${place}Valid$index: int$get$set", indent = indent)
			}
		}
		fun misplace(block: String, name: String, indent: String = "") {
			val inner = block.lines().last().takeWhile { it == ' ' } + "    "
			val property = "var string.$name: int$get$set".prependIndent(inner)
			add("$block\n$property", error(block.lines().size + 1, ErrorKind.MISPLACED_EXTENSION_PROPERTY, name), indent = indent)
		}

		add("fun before():")
		useAll("    ")
		declareAll("top", "")
		add("val private string.private0: int$get", error(1, ErrorKind.MISPLACED_MODIFIER, "private", "val"))
		add("var string.duplicate: int$get$set")
		blocks.forEachIndexed { index, block -> misplace(block, "misplaced$index") }
		add("class:")
		declareAll("member", "    ")
		add("var string.duplicate: int$get$set", error(1, ErrorKind.DUPLICATE_EXTENSION_PROPERTY, "string.duplicate"), indent = "    ")
		memberBlocks.forEachIndexed { index, block -> misplace(block, "misplaced${blocks.size + index}", "    ") }
		useAll("")

		assertFileErrors("Test" to lines.joinToString("\n"), expected = errors)

		// インターフェースは、クラスと同じファイルには書けない。
		assertErrors(
			"""
				interface:
				    val string.a: int
				        get -> 1
				    val b: int
				    var string.c: int
				        get -> 1
				        set (value):
				            pass
				val string.d: int
				    get -> "a".a + "a".c + "a".e
				var string.e: int = 1
				§ "a".a = "a".c
				§ "a".c += "a".d
				§ "a".e(1)
				§ "a".d = 1
			""",
			error(2, ErrorKind.MISPLACED_EXTENSION_PROPERTY, "a"),
			error(5, ErrorKind.MISPLACED_EXTENSION_PROPERTY, "c"),
			error(11, ErrorKind.STORED_EXTENSION_PROPERTY, "e"),
			error(11, ErrorKind.MISSING_ACCESSOR, "e", "get"),
			error(11, ErrorKind.MISSING_ACCESSOR, "e", "set"),
			error(15, ErrorKind.READ_ONLY_VARIABLE, "d"),
		)
	}

	/** パッケージ [packageName] に置く、[label] と値を返す `string` の拡張プロパティ [name] を持つクラス。 */
	private fun library(packageName: String, name: String, label: String = name): String {
		val header = if (packageName.isEmpty()) "" else "package $packageName\n"
		return "${header}class:\n    var string.$name: string\n        get -> \"$label \" + this\n        set (value):\n            say $label §{this} §value"
	}
}

/** `string` の拡張プロパティ `x` を、`int` の値として読み取る行。 */
private const val USE = "\nsay §{\"a\".x}\nval used: int = \"a\".x + 1"

/** `string` の拡張プロパティ `x` に、`int` の値を代入する行。 */
private const val ASSIGNMENTS =
	"\n§ \"a\".x = 1\n§ \"a\".x += 1\n§ \"a\".x++\nval b: int = \"a\".x = 1\nval c: int = \"a\".x += 1\nval d: int = \"a\".x++\nval e: int = --\"a\".x"

/** 書けない場所でも、宣言の行の構文の間違いとして報告するもの。 */
private val SYNTAX_ERRORS = setOf(ErrorKind.UNSUPPORTED_SYNTAX, ErrorKind.UNEXPECTED_END, ErrorKind.UNEXPECTED_TOKEN)

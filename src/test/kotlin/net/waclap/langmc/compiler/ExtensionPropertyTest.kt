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
}

/** `string` の拡張プロパティ `x` を、`int` の値として読み取る行。 */
private const val USE = "\nsay §{\"a\".x}\nval used: int = \"a\".x + 1"

/** `string` の拡張プロパティ `x` に、`int` の値を代入する行。 */
private const val ASSIGNMENTS =
	"\n§ \"a\".x = 1\n§ \"a\".x += 1\n§ \"a\".x++\nval b: int = \"a\".x = 1\nval c: int = \"a\".x += 1\nval d: int = \"a\".x++\nval e: int = --\"a\".x"

/** 書けない場所でも、宣言の行の構文の間違いとして報告するもの。 */
private val SYNTAX_ERRORS = setOf(ErrorKind.UNSUPPORTED_SYNTAX, ErrorKind.UNEXPECTED_END, ErrorKind.UNEXPECTED_TOKEN)

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import net.waclap.mcvm.interpreter.McvmRuntimeException

class ExtensionTest : ClassTestKit() {
	/** `Animal` と、それを継承して `Named` を実装する `Dog`。 */
	private val animals = arrayOf(
		"Named" to "interface:\n    val name: string\n    fun greet() -> string",
		"Animal" to """
			class open:
			    val legs = 4
			    val private secret = 1
			    val protected limited = 2
			    fun private hide():
			        pass
			    fun open sound() -> string:
			        return "..."
		""",
		"Dog" to """
			class:
			    L extends Animal
			    L Named
			    val override name: string
			        get:
			            return "Pochi"
			    fun override greet() -> string:
			        return "I am §name"
			    fun override sound() -> string:
			        return "Wan"
		""",
	)

	@Test
	fun `プリミティブ型、クラス、インターフェースの拡張関数を、トップレベルとクラスの中で定義する`() = assertCommands(
		"""
			fun string.quote(mark: string = "'", count: int = 1) -> string:
			    val quoted = mark + this + mark
			    return count > 1 ? quoted.quote(mark, count - 1) : quoted
			fun int.next() -> int:
			    return this + 1
			fun bool.toInt() -> int:
			    return this ? 1 : 0
			fun Animal.describe() -> string:
			    return "§{this.legs} §{this.sound()}"
			class:
			    val x = 3
			    fun Named.hello(other: Named) -> string:
			        return this.greet() + " and " + other.name
			    fun Test.twice() -> int:
			        return this.x * 2 + offset()
			    fun static offset() -> int:
			        return 10
			    fun private char.isA() -> bool:
			        return this == 'a'
			    fun total() -> int:
			        return this.twice() + x.next()
			val n = 5
			say §{"a".quote()} §{"a".quote("|", 2)} §{"a".quote(count = 2, mark = "-")}
			say §{n.next().next()} §{(n > 1).toInt()} §{'a'.isA()}
			say §{new Dog().describe()} §{new Animal().describe()}
			say §{new Dog().hello(new Dog())} §{new Test().total()}
		""",
		"say 'a' ||a|| --a--", "say 7 1 true", "say 4 Wan 4 ...", "say I am Pochi and Pochi 20",
		others = animals,
	)

	@Test
	fun `引数を渡せるメソッドを、拡張関数より優先する`() = assertCommands(
		"""
			fun Test.f(a: int) -> string:
			    return "extension int"
			fun Test.f(a: string) -> string:
			    return "extension string"
			fun Test.g() -> string:
			    return "extension g"
			fun Test.h() -> string:
			    return "extension h"
			class:
			    fun f(a: double) -> string:
			        return "method §a"
			    fun static g() -> string:
			        return "static g"
			    fun h(a: int) -> string:
			        return "method h"
			val x = new Test()
			say §{x.f(1)}, §{x.f("a")}, §{x.g()}, §{Test.g()}, §{x.h()}, §{x.h(1)}
		""",
		"say method 1.0, extension string, extension g, static g, extension h, method h",
	)

	@Test
	fun `拡張関数を、コンパイル時の this の型も含めて選ぶ`() = assertCommands(
		"""
			fun Animal.f() -> string:
			    return "animal"
			fun Dog.f() -> string:
			    return "dog"
			fun Animal.g(other: Animal) -> string:
			    return "animal"
			fun Animal.g(other: Dog) -> string:
			    return "dog"
			fun int.h() -> string:
			    return "int"
			fun double.h() -> string:
			    return "double §{this}"
			val dog = new Dog()
			val animal: Animal = dog
			val i = 1
			val f = 0.5f
			say §{dog.f()} §{animal.f()} §{(animal is Dog) ? animal.f() : ""} §{dog.g(animal)} §{dog.g(dog)} §{i.h()} §{f.h()}
		""",
		"say dog animal dog animal dog int double 0.5",
		others = animals,
	)

	@Test
	fun `数値リテラルに対する呼び出しで、リテラルを拡張する型の値として読む`() = assertCommands(
		"""
			fun double.isTenth() -> bool:
			    return this == 0.1d
			fun double.sign() -> int:
			    return this < 0 ? -1 : 1
			fun double.either(a: double) -> bool:
			    return this == 0.1d && a == 0.2d
			fun double.either(a: string) -> bool:
			    return this == 0.1d
			fun long.twice() -> long:
			    return this * 2l
			say §{0.1.isTenth()} §{(-0.1).isTenth()} §{(-1).sign()} §{0.1.either(0.2)} §{0.1.either("a")} §{(3000000000l).twice()}
		""",
		"say true false -1 true true 6000000000",
	)

	@Test
	fun `値が null なら、引数を計算せずに null を返す`() = assertCommands(
		"""
			fun Animal.pair(other: Animal) -> Animal:
			    say pair
			    return other
			fun Animal.note(text: string):
			    say note §text
			fun create(text: string) -> Animal:
			    say create §text
			    return new Animal()
			fun text() -> string:
			    say text
			    return "a"
			var a: Animal? = null
			§ a?.pair(create("1"))
			§ a?.note(text())
			say §{(a?.pair(create("2")))??}
			§ a = create("3")
			§ a?.note(text())
			say §{(a?.pair(create("4")))??}
		""",
		"say true", "say create 3", "say text", "say note a", "say create 4", "say pair", "say false",
		others = animals,
	)

	@Test
	fun `値と引数を、書かれた順に 1 回ずつ計算する`() = assertCommands(
		"""
			fun string.join(a: string, b: string) -> string:
			    return this + a + b
			fun string.join(a: string, b: int) -> string:
			    return this + a + b.show("i")
			fun int.show(prefix: string) -> string:
			    return "§prefix§{this}"
			fun log(text: string) -> string:
			    say §text
			    return text
			say §{log("1").join(b = log("2"), a = log("3"))} §{log("4").join(b = 5, a = log("6"))}
		""",
		"say 1", "say 2", "say 3", "say 4", "say 6", "say 132 46i5",
	)

	@Test
	fun `標準の format と標準関数と同じ名前の拡張関数を定義する`() = assertCommands(
		"""
			fun double.format(text: string) -> string:
			    return "§text§{this}"
			fun int.format(digits: int) -> string:
			    return "int §{this} §digits"
			fun Animal.print() -> string:
			    return "printed"
			val x = 0.5d
			say §{x.format("x")} §{x.format(2)} §{0.125.format(2)} §{1.format(2)} §{0.25f.format("f")} §{new Animal().print()}
		""",
		"say x0.5 0.50 0.13 int 1 2 f0.25 printed",
		others = animals,
	)

	@Test
	fun `拡張関数と同じ名前の関数と変数を、別のものとして扱う`() {
		assertCommands(
			"""
				fun f(a: Test) -> string:
				    return "function"
				fun Test.f() -> string:
				    return "extension"
				class:
				    val f = "field"
				    fun f(a: int) -> string:
				        return "method"
				val x = new Test()
				say §{f(x)} §{x.f()} §{x.f} §{x.f(1)}
			""",
			"say function extension field method",
		)
		assertErrors(
			"fun string.f():\n    pass\nclass:\n    fun string.g():\n        pass\n§ f()\n§ f(\"a\")\n§ Test.g(\"a\")",
			error(6, ErrorKind.UNKNOWN_FUNCTION, "f"),
			error(7, ErrorKind.UNKNOWN_FUNCTION, "f"),
			error(8, ErrorKind.UNKNOWN_MEMBER, "Test", "g"),
		)
	}

	@Test
	fun `データクラスと列挙型の中でも、自動で作る関数と同じ名前の拡張関数を定義する`() = assertRuns(
		"User" to "val p = new Point(1)\nsay §{p.copy(x = 2).x} §{p.text()} §{Color.RED.text()} §{Color.valueOf(\"RED\")??}",
		"Point" to "data(val x: int):\n    fun string.copy() -> string:\n        return this + this\n    fun text() -> string:\n        return \"a\".copy()",
		"Color" to "enum:\n    RED;\n    fun string.valueOf() -> string:\n        return \"value \" + this\n    fun text() -> string:\n        return \"a\".valueOf()",
		expected = listOf("say 2 aa value a false"),
	)

	@Test
	fun `拡張する型のメンバーを、使える範囲の中でだけ使う`() {
		assertErrors(
			"""
				fun Animal.f() -> int:
				    § this.hide()
				    § this.limited
				    return this.secret + legs
				class:
				    fun Animal.g() -> int:
				        return this.limited
			""",
			error(2, ErrorKind.INACCESSIBLE_MEMBER, "hide", "private"),
			error(3, ErrorKind.INACCESSIBLE_MEMBER, "limited", "protected"),
			error(4, ErrorKind.INACCESSIBLE_MEMBER, "secret", "private"),
			error(4, ErrorKind.UNKNOWN_VARIABLE, "legs"),
			error(7, ErrorKind.INACCESSIBLE_MEMBER, "limited", "protected"),
			others = animals,
		)
		assertCommands(
			"""
				fun Test.f() -> int:
				    § this.x += 1
				    return this.x
				class:
				    L extends Animal
				    var private x = 1
				    fun Test.g() -> int:
				        return this.x + this.limited
				val test = new Test()
				say §{test.f()} §{test.g()}
			""",
			"say 2 4",
			others = animals,
		)
	}

	@Test
	fun `拡張関数の中では、クラスのインスタンスを使えない`() = assertErrors(
		"""
			class:
			    val x = 1
			    fun f():
			        pass
			    fun Test.g(a: int = 1):
			        § this.f()
			        § f()
			        § print(x)
			        § super.toString()
			    fun string.h(a: string = this):
			        pass
		""",
		error(7, ErrorKind.INSTANCE_IN_STATIC, "f"),
		error(8, ErrorKind.INSTANCE_IN_STATIC, "x"),
		error(9, ErrorKind.INSTANCE_IN_STATIC, "super"),
		error(10, ErrorKind.INSTANCE_IN_STATIC, "this"),
	)

	@Test
	fun `書けない拡張関数の定義を、エラーにする`() {
		assertErrors(
			"""
				fun Animal?.f():
				    § this.unknown
				fun string?.g():
				    pass
				fun static string.h():
				    pass
				fun Unknown.i():
				    § this.unknown
				fun string.main():
				    pass
				fun string.noReturn() -> int:
				    pass
				class open:
				    fun static string.a():
				        pass
				    fun open string.b():
				        pass
				    fun abstract string.c()
				    fun override string.toString() -> string:
				        return this
				    fun string.d()
				    fun Animal?.e():
				        pass
				§ new Animal().f()
				§ "a".g()
				§ "a".h()
				§ new Animal().i()
			""",
			error(1, ErrorKind.NULLABLE_RECEIVER, "Animal?"),
			error(3, ErrorKind.NULLABLE_RECEIVER, "string?"),
			error(5, ErrorKind.MISPLACED_MODIFIER, "static", "fun"),
			error(7, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			error(9, ErrorKind.RESERVED_FUNCTION_NAME, "main"),
			error(11, ErrorKind.MISSING_RETURN, "noReturn"),
			error(14, ErrorKind.MISPLACED_MODIFIER, "static", "fun"),
			error(16, ErrorKind.MISPLACED_MODIFIER, "open", "fun"),
			error(18, ErrorKind.MISPLACED_MODIFIER, "abstract", "fun"),
			error(19, ErrorKind.MISPLACED_MODIFIER, "override", "fun"),
			error(21, ErrorKind.MISSING_BODY, "d"),
			error(22, ErrorKind.NULLABLE_RECEIVER, "Animal?"),
			others = animals,
		)
		assertErrors(
			"interface:\n    fun string.f() -> int:\n        return 1\n    fun static string.g()\n    fun h()",
			error(2, ErrorKind.INTERFACE_EXTENSION, "f"),
			error(4, ErrorKind.INTERFACE_EXTENSION, "g"),
		)
	}

	@Test
	fun `拡張する型と引数がすべて同じ拡張関数を、エラーにする`() = assertErrors(
		"""
			fun string.f(a: int):
			    pass
			fun string.f(b: int = 1) -> int:
			    return 1
			fun int.f(a: int):
			    pass
			fun string.f(a: string):
			    pass
			fun f(a: int):
			    pass
			class:
			    fun int.f(c: int):
			        pass
			    fun f(a: int, b: int):
			        pass
			§ "a".f(1, 2)
			§ f(1)
		""",
		error(3, ErrorKind.DUPLICATE_FUNCTION, "f"),
		error(12, ErrorKind.DUPLICATE_FUNCTION, "f"),
	)

	@Test
	fun `使えない拡張関数の呼び出しを、エラーにする`() = assertErrors(
		"""
			fun Animal.f(a: int):
			    pass
			fun Animal.g(a: Animal):
			    pass
			fun Animal.g(a: Named):
			    pass
			fun Named.h():
			    pass
			fun Animal.h():
			    pass
			val a: Animal? = create()
			val dog = new Dog()
			fun create() -> Animal?:
			    return new Dog()
			§ a.f(1)
			§ null.f(1)
			§ dog.f("a")
			§ dog.f()
			§ dog.g(dog)
			§ dog.h()
			§ dog.g(1)
			§ dog.i()
			§ "a".f(1)
			§ 1.f(1)
			val x: int = dog.f(1)
			§ a.format()
			fun Animal.format():
			    pass
		""",
		error(15, ErrorKind.NULLABLE_VALUE, "Animal?"),
		error(16, ErrorKind.NULLABLE_VALUE, "null"),
		error(17, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(18, ErrorKind.MISSING_ARGUMENT, "f", "a"),
		error(19, ErrorKind.AMBIGUOUS_FUNCTION, "g", "Animal.g(a: Animal), Animal.g(a: Named)"),
		error(20, ErrorKind.AMBIGUOUS_FUNCTION, "h", "Named.h(), Animal.h()"),
		error(21, ErrorKind.NO_MATCHING_FUNCTION, "g", "int", "Animal.g(a: Animal), Animal.g(a: Named)"),
		error(22, ErrorKind.UNKNOWN_MEMBER, "Dog", "i"),
		error(23, ErrorKind.UNSUPPORTED_SYNTAX, "."),
		error(24, ErrorKind.UNSUPPORTED_SYNTAX, "."),
		error(25, ErrorKind.NO_RETURN_VALUE),
		error(26, ErrorKind.NULLABLE_VALUE, "Animal?"),
		others = animals,
	)

	@Test
	fun `定義に間違いのある拡張関数を使っても、エラーを追加しない`() {
		assertErrors(
			"""
				fun string.f(a: Unknown):
				    pass
				fun string.g(a):
				    § this.g(1)
				    § this + 1 2
				fun string.f(a: int):
				    pass
				fun string.h(a: int):
				    pass
				§ "a".f("b")
				§ "a".g()
				§ 1.g()
				§ "a".h("b")
				§ missing.h(1)
				§ "a".h(missing)
			""",
			error(1, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			error(3, ErrorKind.UNEXPECTED_TOKEN, ")"),
			error(5, ErrorKind.UNEXPECTED_TOKEN, "2"),
			error(13, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error(14, ErrorKind.UNKNOWN_CLASS, "missing"),
			error(15, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		)
	}

	@Test
	fun `拡張関数の行の構文の間違いを、エラーにする`() {
		val headers = mapOf(
			"fun string.():" to error(1, ErrorKind.UNEXPECTED_TOKEN, "("),
			"fun string.if():" to error(1, ErrorKind.INVALID_NAME, "if"),
			"fun if.f():" to error(1, ErrorKind.UNEXPECTED_TOKEN, "if"),
			"fun string f():" to error(1, ErrorKind.INVALID_NAME, "string"),
			"fun string.f:" to error(1, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"fun string.f()" to error(1, ErrorKind.MISSING_BLOCK_COLON),
		)
		for ((header, expected) in headers) assertErrors("$header\n    pass", expected)
	}

	@Test
	fun `まだ対応していない型の拡張関数を、エラーにする`() {
		val headers = mapOf(
			"fun string[].f():" to "[", "fun Box[].f():" to "[", "fun a.Box<int>.f():" to "<", "fun Box?[].f():" to "[",
			"fun <T> Box.f():" to "<", "fun string.f<T>(a: T):" to "<",
			"fun source string.f():" to "source",
		)
		for ((header, text) in headers) {
			assertErrors("$header\n    § this.x.y z\n§ \"a\".f(1)", error(1, ErrorKind.UNSUPPORTED_SYNTAX, text))
			assertErrors("class:\n    $header\n        § this.x.y z", error(2, ErrorKind.UNSUPPORTED_SYNTAX, text))
		}
		assertErrors("fun ((int) -> int).f():\n    § this.x.y z", error(1, ErrorKind.UNSUPPORTED_SYNTAX, "("))

	}

	@Test
	fun `コンストラクターで、フィールドに代入する前の this を拡張関数に渡せない`() = assertErrors(
		"""
			fun Test.f() -> int:
			    return 1
			class:
			    val x: int
			    constructor():
			        § this.f()
			        § x = 1
			        § this.f()
		""",
		error(6, ErrorKind.USE_BEFORE_ASSIGNED, "this", "x"),
	)

	@Test
	fun `拡張関数の中の例外を、書かれているファイルの行で報告する`() {
		val kit = load("Test" to "fun int.divide(a: int) -> int:\n    return this / a\nsay §{1.divide(0)}")
		val exception = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic("Test", "main()I") }
		assertEquals(ScriptError("ArithmeticException", "division by zero", "lmc/p/Test.lmc", 2), kit.compiler.describe(exception))
	}

	@Test
	fun `クラス名だけで使えるクラスの拡張関数を、4 種類の取り込みで使う`() {
		val library = libraryWith(SourceFile("lmc.lang.Texts", "Texts.lmc", library("lmc.lang", "standard").withDollars()))
		val kit = load(
			"p.User" to """
				package p
				import a.Named
				import b.*
				say §{"x".named()} §{"x".star()} §{"x".same()} §{"x".standard()} §{"x".own()}
				class:
				    fun string.own() -> string:
				        return this.star()
			""",
			"a.Named" to library("a", "named"),
			"b.Star" to library("b", "star"),
			"p.Same" to library("p", "same"),
			kit = ScriptTestKit(library = library),
		)
		kit.vm.invokeStatic("p.User", "main()I")
		assertEquals(listOf("say named x star x same x standard x star x"), kit.commands)
	}

	@Test
	fun `import していないクラスと、ほかのファイルのトップレベルの拡張関数は使えない`() = assertFileErrors(
		"User" to "import a.Named\nsay §{\"x\".other()} §{\"x\".top()}\n§ new Animal().other()",
		"a.Named" to library("a", "named") + "\nfun string.top() -> string:\n    return this",
		"a.Other" to library("a", "other"),
		"Top" to "fun string.top() -> string:\n    return this",
		"Animal" to "class:\n    pass",
		expected = listOf(
			fileError("User", 2, ErrorKind.UNSUPPORTED_SYNTAX, "."),
			fileError("User", 3, ErrorKind.UNKNOWN_MEMBER, "Animal", "other"),
		),
	)

	@Test
	fun `クラス名の優先順位で隠れたクラスの拡張関数を、候補に含めない`() {
		assertRuns(
			"User" to "import a.Lib\nimport b.*\nsay §{\"x\".f()}",
			"Lib" to library("", "f", "same"), "a.Lib" to library("a", "f", "named"), "b.Lib" to library("b", "f", "star"),
			expected = listOf("say named x"),
		)
		assertRuns(
			"User" to "import b.*\nsay §{\"x\".f()}",
			"Lib" to library("", "f", "same"), "b.Lib" to library("b", "f", "star"),
			expected = listOf("say same x"),
		)
		assertFileErrors(
			"User" to "import a.*\nimport b.*\nsay §{\"x\".f()}\nsay §{\"x\".g()}",
			"Lib" to "class private:\n    pass",
			"a.Texts" to library("a", "f"), "b.Texts" to library("b", "f"), "b.Lib" to library("b", "g"),
			expected = listOf(fileError("User", 3, ErrorKind.UNSUPPORTED_SYNTAX, "."), fileError("User", 4, ErrorKind.UNSUPPORTED_SYNTAX, ".")),
		)
	}

	@Test
	fun `アクセス修飾子で使えない拡張関数を、候補から除く`() {
		val lib = "a.Lib" to """
			package a
			class open:
			    fun private string.f(a: int) -> string:
			        return "private"
			    fun string.f(a: double) -> string:
			        return "public §{this.f(1)}"
			    fun protected string.g() -> string:
			        return "protected"
			    fun private string.h():
			        pass
		"""
		assertRuns(
			"User" to "import a.Lib\nsay §{\"x\".f(1)} §{new Child().text()}",
			"Child" to "import a.Lib\nclass:\n    L extends Lib\n    fun text() -> string:\n        return \"x\".g()",
			lib,
			expected = listOf("say public private protected"),
		)
		assertFileErrors(
			"User" to "import a.*\n§ \"x\".g()\n§ \"x\".h()\n§ 1.h()\n§ \"x\".hidden()\n§ new Lib().h()",
			lib,
			"a.Hidden" to "package a\nclass private:\n    fun string.hidden():\n        pass",
			expected = listOf(
				fileError("User", 2, ErrorKind.INACCESSIBLE_MEMBER, "g", "protected"),
				fileError("User", 3, ErrorKind.INACCESSIBLE_MEMBER, "h", "private"),
				fileError("User", 4, ErrorKind.UNSUPPORTED_SYNTAX, "."),
				fileError("User", 5, ErrorKind.UNSUPPORTED_SYNTAX, "."),
				fileError("User", 6, ErrorKind.UNKNOWN_MEMBER, "a.Lib", "h"),
			),
		)
	}

	@Test
	fun `2 つのクラスの拡張関数の重なりを、使ったときだけ報告する`() {
		val files = arrayOf(
			"A" to "class:\n    fun string.f():\n        pass\n    fun Animal.g() -> string:\n        return \"animal\"",
			"B" to "class:\n    fun string.f():\n        pass\n    fun Dog.g() -> string:\n        return \"dog\"",
			"Animal" to "class open:\n    pass",
			"Dog" to "class:\n    L extends Animal",
		)
		assertRuns("User" to "say §{new Dog().g()} §{new Animal().g()}", *files, expected = listOf("say dog animal"))
		assertErrors(
			"§ \"x\".f()\n§ 1.f()\nfun string.h():\n    pass\nclass:\n    fun Dog.g() -> string:\n        return \"\"\n§ new Dog().g()",
			error(1, ErrorKind.AMBIGUOUS_FUNCTION, "f", "A.string.f(), B.string.f()"),
			error(2, ErrorKind.UNSUPPORTED_SYNTAX, "."),
			error(8, ErrorKind.AMBIGUOUS_FUNCTION, "g", "Dog.g() -> string, B.Dog.g() -> string"),
			others = files,
		)
	}

	@Test
	fun `パッケージから書いた型と、import した型を、同じ拡張する型として扱う`() {
		val point = "a.Point" to "package a\nclass:\n    val x = 1"
		assertRuns(
			"User" to "import a.Point\nfun a.Point.f() -> int:\n    return this.x\nfun Point.g() -> int:\n    return this.f() + 1\nsay §{new Point().g()}",
			point,
			expected = listOf("say 2"),
		)
		assertErrors(
			"import a.Point\nfun a.Point.f():\n    pass\nfun Point.f():\n    pass",
			error(4, ErrorKind.DUPLICATE_FUNCTION, "f"),
			others = arrayOf(point),
		)
	}

	@Test
	fun `共通側からは、ワールド側の拡張関数を候補にしない`() {
		val shared = "p.Shared" to "package p\nclass:\n    fun string.f() -> string:\n        return \"shared\""
		val world = "p.World" to "package p\nclass:\n    fun string.f() -> string:\n        return \"world\"\n    fun string.g() -> string:\n        return \"world\""
		fun compile(sharedUser: String, worldUser: String): Pair<ScriptTestKit, Map<String, List<CompileError>>> {
			val kit = ScriptTestKit()
			return kit to kit.compile(kit.project("lmc/p", "p.A" to "package p\n$sharedUser", shared), kit.project("world/w", "p.B" to "package p\n$worldUser", world))
		}

		val (kit, errors) = compile("say §{\"x\".f()}", "say §{\"x\".g()}")
		assertEquals(emptyList(), errors.values.flatten())
		kit.vm.confirm()
		for (name in listOf("p.A", "p.B")) kit.vm.invokeStatic(name, "main()I")
		assertEquals(listOf("say shared", "say world"), kit.commands)

		assertEquals(
			mapOf(
				"lmc/p" to listOf(CompileError("lmc/p/p/A.lmc", 2, ErrorKind.UNSUPPORTED_SYNTAX, listOf("."))),
				"world/w" to listOf(CompileError("world/w/p/B.lmc", 2, ErrorKind.AMBIGUOUS_FUNCTION, listOf("f", "p.Shared.string.f() -> string, p.World.string.f() -> string"))),
			),
			compile("§ \"x\".g()", "§ \"x\".f()").second,
		)
	}

	@Test
	fun `間違いのあるプロジェクトの拡張関数を使ったファイルを止める`() {
		val kit = ScriptTestKit()
		val errors = kit.compile(
			kit.project("lmc/broken", "a.Lib" to library("a", "f"), "a.Broken" to "package a\n§ missing"),
			kit.project("lmc/user", "User" to "import a.*\nsay a\nsay §{\"x\".f()}"),
			kit.project("lmc/good", "Good" to "import a.*\nsay a\nsay §{0.5.format(1)}"),
		)
		assertEquals(
			mapOf(
				"lmc/broken" to listOf(CompileError("lmc/broken/a/Broken.lmc", 2, ErrorKind.UNKNOWN_VARIABLE, listOf("missing"))),
				"lmc/user" to listOf(CompileError("lmc/user/User.lmc", 3, ErrorKind.PROJECT_STOPPED, listOf("a.Lib", "lmc/broken"))),
				"lmc/good" to emptyList(),
			),
			errors,
		)
	}

	@Test
	fun `読み取れないファイルに定義があるかもしれないときは、エラーを追加せずに止める`() {
		val broken = "a.Lib" to "package a\nclass:\n    fun string.f(a: string:\n        pass\n    1 2"
		val syntaxErrors = compileErrors(broken)
		for (call in listOf("\"x\".f(\"a\")", "\"x\".unknown()", "new Foo().unknown()", "new Foo().f(\"a\")", "\"x\".format(1)", "\"x\".g(true)")) {
			val source = "import a.*\n§ CALL\nfun string.g(a: int):\n    pass".replace("CALL", call)
			val foo = "Foo" to "class:\n    fun f(a: int):\n        pass"
			assertFileErrors("User" to source, foo, broken, expected = syntaxErrors)

			val kit = ScriptTestKit()
			val errors = kit.compile(kit.project("lmc/broken", broken), kit.project("lmc/user", "User" to source, foo))
			assertEquals(
				listOf(CompileError("lmc/user/User.lmc", 2, ErrorKind.PROJECT_STOPPED, listOf("a.Lib", "lmc/broken"))),
				errors["lmc/user"], call,
			)
		}
	}

	@Test
	fun `読み取れないファイルがあっても、渡せる関数を使うファイルは止めない`() {
		val kit = ScriptTestKit()
		val source = """
			import a.*
			fun string.g(a: double) -> string:
			    return "g §{a == 0.1d}"
			say §{new Foo().f(0.1)} §{"x".g(0.1)} §{0.5.format(1)} §{0.1.isTenth()}
			fun double.isTenth() -> bool:
			    return this == 0.1d
		"""
		val errors = kit.compile(
			kit.project("lmc/broken", "a.Lib" to "package a\nval x = ("),
			kit.project("lmc/user", "User" to source.trimIndent(), "Foo" to "class:\n    fun f(a: double) -> string:\n        return \"f §{a == 0.1d}\""),
		)
		assertTrue(errors.getValue("lmc/broken").isNotEmpty())
		assertEquals(emptyList(), errors["lmc/user"])
		kit.vm.confirm()
		kit.vm.invokeStatic("User", "main()I")
		assertEquals(listOf("say f true g true 0.5 true"), kit.commands)
	}

	@Test
	fun `読み取れない修飾子のためにクラス名が 1 つに決まらないクラスの拡張関数を使うファイルは止める`() {
		for (isReversed in listOf(false, true)) {
			val kit = ScriptTestKit()
			val projects = listOf(
				kit.project("lmc/broken", "a.Lib" to "package a\nclass foo bar:\n    pass"),
				kit.project("lmc/library", "b.Lib" to library("b", "f")),
				kit.project("lmc/user", "User" to "import a.*\nimport b.*\nsay §{\"x\".f()}"),
				// 名前を指定した `import` では、クラスが 1 つに決まる。
				kit.project("lmc/named", "Named" to "import a.*\nimport b.Lib\nsay §{\"x\".f()}"),
			)
			val errors = kit.compile(*(if (isReversed) projects.reversed() else projects).toTypedArray())
			assertEquals(listOf(CompileError("lmc/user/User.lmc", 3, ErrorKind.PROJECT_STOPPED, listOf("a.Lib", "lmc/broken"))), errors["lmc/user"])
			assertEquals(emptyList(), errors["lmc/library"])
			assertEquals(emptyList(), errors["lmc/named"])
		}
	}

	/** パッケージ [packageName] に置く、[label] と値を返す `string` の拡張関数 [name] を持つクラス。 */
	private fun library(packageName: String, name: String, label: String = name): String {
		val header = if (packageName.isEmpty()) "" else "package $packageName\n"
		return "${header}class:\n    fun string.$name() -> string:\n        return \"$label \" + this"
	}
}

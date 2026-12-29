// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OverloadTest : ClassTestKit() {
	private val named = createSymbol("Named", ClassKind.INTERFACE)
	private val walker = createSymbol("Walker", ClassKind.INTERFACE)
	private val animal = createSymbol("Animal").apply { interfaces = listOf(named) }
	private val dog = createSymbol("Dog").apply {
		parent = animal
		interfaces = listOf(walker)
	}
	private val namedType = Type.Reference(named)
	private val walkerType = Type.Reference(walker)
	private val animalType = Type.Reference(animal)
	private val dogType = Type.Reference(dog)

	@Test
	fun `子クラスとインターフェースの値から、より具体的な引数の関数を選ぶ`() {
		assertSelected(listOf(0), listOf(dogType), listOf(dogType), listOf(animalType), listOf(namedType))
		assertSelected(listOf(1), listOf(dogType), listOf(namedType), listOf(animalType))
		assertSelected(listOf(0), listOf(animalType), listOf(namedType), listOf(dogType))
		assertSelected(listOf(0, 1), listOf(dogType), listOf(animalType), listOf(walkerType))
		assertSelected(listOf(0, 1), listOf(dogType, dogType), listOf(dogType, animalType), listOf(animalType, dogType))
		assertSelected(listOf(2), listOf(dogType, dogType), listOf(dogType, animalType), listOf(animalType, dogType), listOf(dogType, dogType))
		assertSelected(emptyList(), listOf(namedType), listOf(animalType), listOf(walkerType))
	}

	@Test
	fun `nullable 型の値と null から、渡せる引数の関数を選ぶ`() {
		assertSelected(listOf(0), listOf(dogType), listOf(dogType), listOf(dogType.withNull))
		assertSelected(listOf(1), listOf(dogType.withNull), listOf(dogType), listOf(dogType.withNull))
		assertSelected(listOf(1), listOf(dogType.withNull), listOf(animalType), listOf(namedType.withNull))
		assertSelected(listOf(0, 1), listOf(dogType), listOf(animalType), listOf(dogType.withNull))
		assertSelected(listOf(1), listOf(Type.NULL), listOf(dogType), listOf(dogType.withNull), listOf(animalType.withNull))
		assertSelected(listOf(0, 1), listOf(Type.NULL), listOf(namedType.withNull), listOf(walkerType.withNull))
		assertSelected(emptyList(), listOf(Type.NULL), listOf(dogType), listOf(Type.STRING))
	}

	@Test
	fun `数値は、変換せずに渡せる関数を優先し、変換する型どうしは比べない`() {
		assertSelected(listOf(1), listOf(Type.INT), listOf(Type.DOUBLE), listOf(Type.INT))
		assertSelected(listOf(0), listOf(Type.INT), listOf(Type.DOUBLE), listOf(Type.LONG))
		assertSelected(listOf(0, 1), listOf(Type.INT), listOf(Type.FLOAT), listOf(Type.DOUBLE))
		assertSelected(listOf(1), listOf(Type.INT, dogType), listOf(Type.DOUBLE, dogType), listOf(Type.INT, namedType))
		assertSelected(emptyList(), listOf(Type.LONG), listOf(Type.INT), listOf(Type.DOUBLE))
	}

	@Test
	fun `型の分からない値は、どの引数にも渡せるとみなす`() {
		assertSelected(listOf(0, 1), listOf(Type.UNKNOWN), listOf(Type.INT), listOf(Type.STRING))
		assertSelected(listOf(1), listOf(Type.UNKNOWN, Type.INT), listOf(Type.INT, Type.STRING), listOf(Type.STRING, Type.INT))
		assertSelected(listOf(1), listOf(Type.UNKNOWN), listOf(animalType), listOf(dogType))
		assertSelected(emptyList(), listOf(Type.UNKNOWN, Type.INT), listOf(Type.INT, Type.STRING))
	}

	/** [arguments] の型の値を渡したとき、[candidates] のうち [expected] の番号のものが残ることを確かめる。1 つなら選ばれ、2 つ以上なら 1 つに決まらず、空なら渡せるものが無い。 */
	private fun assertSelected(expected: List<Int>, arguments: List<Type>, vararg candidates: List<Type>) {
		val functions = candidates.map { Function(animal, "f", parameters = emptyList(), returnTypes = emptyList()) }
		val actual = when (val result = selectFunction(functions.zip(candidates, ::Candidate), arguments)) {
			is SelectionResult.Selected -> listOf(result.function)
			is SelectionResult.Ambiguous -> result.functions.also { assertTrue(it.size > 1) }
			SelectionResult.None -> emptyList()
		}
		assertEquals(expected, actual.map(functions::indexOf))
	}

	private fun createSymbol(name: String, kind: ClassKind = ClassKind.CLASS) = ClassSymbol(
		name,
		SourceProject("lmc/p", isShared = false, scripts = emptyList()),
		kind,
		Access.PUBLIC,
		isOpen = true,
		isAbstract = kind == ClassKind.INTERFACE,
		isUnreadable = false,
		hasUnknownAccess = false,
	)

	private val animals = arrayOf(
		"Named" to "interface:\n    fun name() -> string",
		"Animal" to "class open:\n    L Named\n    fun override open name() -> string:\n        return \"animal\"",
		"Dog" to "class:\n    L extends Animal\n    fun override name() -> string:\n        return \"dog\"",
	)

	@Test
	fun `引数の数か型が違う、同じ名前のトップレベルの関数を呼び出す`() = assertCommands(
		"""
			fun f() -> string:
			    return "none"
			fun f(a: int) -> string:
			    return "int §a"
			fun f(a: string) -> string:
			    return "string §a"
			fun f(a: int, b: int) -> string:
			    return "§{a + b}"
			say §{f()}, §{f(1)}, §{f("a")}, §{f(1, 2)}, §{f(b = 3, a = 4)}, §{f(f(f(5)))}
		""",
		"say none, int 1, string a, 3, 7, string string int 5",
	)

	@Test
	fun `メソッド、static の関数、トップレベルの関数に、同じ名前を付ける`() = assertCommands(
		"""
			fun f(a: bool) -> string:
			    return "top §a"
			class:
			    fun f(a: int) -> string:
			        return "method §a"
			    fun static f(a: string) -> string:
			        return "static §a"
			    fun private f(a: char) -> string:
			        return "private §a"
			    fun all() -> string:
			        return f(true) + f(1) + f("a") + f('c') + this.f(2)
			    fun static statics() -> string:
			        return f(false) + f("b")
			say §{f(true)} §{new Test().f(3)} §{Test.f("c")}
			say §{new Test().all()}
			say §{Test.statics()}
		""",
		"say top true method 3 static c",
		"say top truemethod 1static aprivate cmethod 2",
		"say top falsestatic b",
	)

	@Test
	fun `子クラス、インターフェース、nullable 型では、より具体的な型の関数を選ぶ`() {
		assertCommands(
			"""
				fun f(a: Named) -> string:
				    return "named"
				fun f(a: Animal) -> string:
				    return "animal"
				fun f(a: Dog) -> string:
				    return "dog"
				fun f(a: Dog?) -> string:
				    return "dog?"
				val dog = new Dog()
				val animal: Animal = dog
				val named: Named = dog
				val optional: Dog? = dog
				say §{f(dog)} §{f(animal)} §{f(named)} §{f(optional)} §{f(null)}
			""",
			"say dog animal named dog? dog?",
			others = animals,
		)
		assertCommands(
			"""
				fun f(a: Animal) -> string:
				    return "a"
				fun f(a: Animal?) -> string:
				    return "a?"
				fun f(a: Animal, b: Animal?) -> string:
				    return "a, b?"
				fun f(a: Animal?, b: Animal) -> string:
				    return "a?, b"
				say §{f(new Animal())} §{f(null)} §{f(new Dog(), null)} §{f(null, new Dog())}
			""",
			"say a a? a, b? a?, b",
			others = animals,
		)
	}

	@Test
	fun `数値は、変換しない関数を優先し、リテラルは選んだ引数の型で読む`() = assertCommands(
		"""
			fun f(a: int) -> string:
			    return "int"
			fun f(a: long) -> string:
			    return "long"
			fun f(a: double) -> string:
			    return "double §a"
			fun g(a: double, b: string) -> string:
			    return "§{a == 0.1d}"
			fun g(a: string, b: string) -> string:
			    return a
			val i = 1
			val x = 0.1
			val c = true
			say §{f(1)} §{f(i)} §{f(1L)} §{f(0.1)} §{f(-0.1)} §{f(c ? 0.1 : 0.2)}
			say §{g(0.1, "")} §{g(x, "")} §{g(b = "", a = 0.1)} §{g(i, "")}
		""",
		"say int int long double 0.1 double -0.1 double 0.1",
		"say true false true false",
	)

	@Test
	fun `デフォルト値のある同じ名前の関数で、それぞれのデフォルト値を使う`() {
		assertCommands(
			"""
				fun f(a: int, b: int = 1) -> string:
				    return "int §a §b"
				fun f(a: string, b: int = 2) -> string:
				    return "string §a §b"
				say §{f(0)}, §{f("a")}, §{f("a", 3)}, §{f(b = 4, a = 5)}
			""",
			"say int 0 1, string a 2, string a 3, int 5 4",
		)
		assertCommands(
			"""
				class:
				    fun f(a: Test, b: string = "a") -> string:
				        return b
				    fun f(a: Test?, b: string = "b") -> string:
				        return b
				val t = new Test()
				say §{t.f(t)} §{t.f(null)}
			""",
			"say a b",
		)
	}

	@Test
	fun `引数の式を、書かれた順に 1 回だけ実行する`() = assertCommands(
		"""
			fun next(name: string) -> int:
			    say §name
			    return 1
			fun f(a: int, b: int, c: float) -> int:
			    return a + b
			fun f(a: string, b: int, c: float) -> int:
			    return b
			var x = 0
			say §{f(c = 0.5, b = next("b"), a = next("a"))} §{f((x = x + 1), (x = x + 1), 1)}
			say §x
		""",
		"say b", "say a", "say 2 3", "say 2",
	)

	@Test
	fun `引数の中での確認と代入を、選んだ後の処理に反映する`() = assertErrors(
		"""
			fun f(a: bool, b: int):
			    pass
			fun f(a: string, b: int):
			    pass
			var t: Test? = new Test()
			if t != null:
			    § f(true, (t = null) == null ? 1 : 2)
			    § t.g()
			class:
			    fun g():
			        pass
		""",
		error(8, ErrorKind.NULLABLE_VALUE, "Test?"),
	)

	@Test
	fun `引数がすべて同じ定義を、エラーにする`() = assertErrors(
		"""
			fun f(a: int):
			    pass
			fun f(b: int) -> int:
			    return b
			fun g(a: int, b: int):
			    pass
			fun g(a: int, b: int = 1):
			    pass
			fun h(a: string):
			    pass
			class:
			    fun h(a: string):
			        pass
			    fun h(a: int):
			        pass
			    fun static h(a: int):
			        pass
			    fun main(a: int):
			        pass
			§ f("a")
			§ g()
			§ new Test().h(true)
		""",
		error(3, ErrorKind.DUPLICATE_FUNCTION, "f"),
		error(7, ErrorKind.DUPLICATE_FUNCTION, "g"),
		error(12, ErrorKind.DUPLICATE_FUNCTION, "h"),
		error(16, ErrorKind.DUPLICATE_FUNCTION, "h"),
		error(18, ErrorKind.RESERVED_FUNCTION_NAME, "main"),
	)

	@Test
	fun `1 つに決まらない呼び出しを、候補とともに報告する`() = assertErrors(
		"""
			fun f(a: float) -> int:
			    return 1
			fun f(a: double):
			    pass
			fun g(a: int):
			    pass
			fun g(a: int, b: int = 0):
			    pass
			fun h(a: Animal, b: Dog):
			    pass
			fun h(a: Dog, b: Animal):
			    pass
			fun h(a: Animal, b: Animal):
			    pass
			§ f(1)
			§ g(1)
			§ h(new Dog(), new Dog())
		""",
		error(15, ErrorKind.AMBIGUOUS_FUNCTION, "f", "f(a: float) -> int, f(a: double)"),
		error(16, ErrorKind.AMBIGUOUS_FUNCTION, "g", "g(a: int), g(a: int, b: int)"),
		error(17, ErrorKind.AMBIGUOUS_FUNCTION, "h", "h(a: Animal, b: Dog), h(a: Dog, b: Animal)"),
		others = animals,
	)

	@Test
	fun `渡せる関数が無い呼び出しを、候補とともに報告する`() = assertErrors(
		"""
			fun f(a: int):
			    pass
			fun f(a: Test):
			    pass
			§ f()
			§ f("a")
			§ f(null)
			§ f(1, 2)
			§ f(b = 1)
			§ f(a = 1, a = 2)
			val x: int = f(true)
			§ new Other().g(1L, "a")
			§ Other.s(1L)
			class:
			    pass
		""",
		error(5, ErrorKind.NO_MATCHING_FUNCTION, "f", "", "f(a: int), f(a: Test)"),
		error(6, ErrorKind.NO_MATCHING_FUNCTION, "f", "string", "f(a: int), f(a: Test)"),
		error(7, ErrorKind.NO_MATCHING_FUNCTION, "f", "null", "f(a: int), f(a: Test)"),
		error(8, ErrorKind.NO_MATCHING_FUNCTION, "f", "int, int", "f(a: int), f(a: Test)"),
		error(9, ErrorKind.NO_MATCHING_FUNCTION, "f", "int", "f(a: int), f(a: Test)"),
		error(10, ErrorKind.NO_MATCHING_FUNCTION, "f", "int, int", "f(a: int), f(a: Test)"),
		error(11, ErrorKind.NO_MATCHING_FUNCTION, "f", "bool", "f(a: int), f(a: Test)"),
		error(12, ErrorKind.NO_MATCHING_FUNCTION, "g", "long, string", "Other.g(), Other.g(a: int)"),
		error(13, ErrorKind.NO_MATCHING_FUNCTION, "s", "long", "Other.s(), Other.s(a: int)"),
		others = arrayOf(
			"Other" to """
				class:
				    fun g():
				        pass
				    fun g(a: int):
				        pass
				    fun static s():
				        pass
				    fun static s(a: int):
				        pass
			""",
		),
	)

	@Test
	fun `引数や宣言に間違いがあるときは、選択のエラーを追加しない`() {
		assertErrors(
			"""
				fun f(a: int, b: int):
				    pass
				fun f(a: string, b: int):
				    pass
				§ f(missing, 1)
				§ f(missing, "a")
				fun g(a: int):
				    pass
				fun g(a: Unknown):
				    pass
				§ g("a")
			""",
			error(5, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			error(6, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			error(9, ErrorKind.UNKNOWN_CLASS, "Unknown"),
		)
		assertErrors(
			"""
				class:
				    L extends Unknown
				    fun f(a: int):
				        pass
				    fun g():
				        § f("a")
				        § this.f("a")
				        § h(this)
				fun h(a: Animal):
				    pass
				fun h(a: Named):
				    pass
			""",
			error(2, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			others = animals,
		)
	}

	@Test
	fun `アクセス修飾子と static の有無で使えない関数を、候補から除く`() {
		val base = "Base" to """
			class open:
			    fun private f(a: int) -> string:
			        return "private"
			    fun protected f(a: long) -> string:
			        return "protected"
			    fun f(a: double) -> string:
			        return "public"
			    fun static g(a: int) -> string:
			        return "static"
			    fun g(a: double) -> string:
			        return "method"
		"""
		assertRuns(
			"User" to "say §{new Base().f(1)} §{new Child().h()} §{new Base().g(1)} §{Base.g(1)}",
			base,
			"Child" to "class:\n    L extends Base\n    fun h() -> string:\n        return f(1) + super.f(1L)",
			expected = listOf("say public publicprotected method static"),
		)
	}

	@Test
	fun `使える関数が 1 つも無ければ、使えない原因を報告する`() = assertErrors(
		"""
			§ new Other().f(1)
			§ new Other().s(1)
			§ Other.m(1)
			§ s(1)
			§ m(1)
			class:
			    fun static s(a: int):
			        pass
			    fun static s(a: string):
			        pass
			    fun m(a: int):
			        pass
			    fun m(a: string):
			        pass
		""",
		error(1, ErrorKind.INACCESSIBLE_MEMBER, "f", "private"),
		error(2, ErrorKind.STATIC_THROUGH_INSTANCE, "s", "Other.s"),
		error(3, ErrorKind.UNKNOWN_MEMBER, "Other", "m"),
		error(4, ErrorKind.MISSING_CLASS_NAME, "s", "Test.s"),
		error(5, ErrorKind.INSTANCE_IN_STATIC, "m"),
		others = arrayOf(
			"Other" to """
				class:
				    fun private f(a: int):
				        pass
				    fun private f(a: string):
				        pass
				    fun static s(a: int):
				        pass
				    fun static s(a: string):
				        pass
				    fun m(a: int):
				        pass
				    fun m(a: string):
				        pass
			""",
		),
	)

	@Test
	fun `継承した関数と引数が違えば、open が無くても別の関数として定義する`() = assertRuns(
		"User" to """
			val child = new Child()
			val base: Base = child
			val sized: Sized = child
			say §{child.f(1)} §{child.f("a")} §{child.f()} §{child.f(true)}
			say §{base.f(1)} §{base.f("a")} §{sized.f(true)} §{sized.f()}
			say §{child.parents()}
		""",
		"Sized" to "interface:\n    fun f() -> string\n    fun f(a: bool) -> string",
		"Base" to """
			class open:
			    fun f(a: int) -> string:
			        return "base int"
			    fun open f(a: string) -> string:
			        return "base string"
		""",
		"Child" to """
			class:
			    L extends Base Sized
			    fun override f() -> string:
			        return "child"
			    fun override f(a: string) -> string:
			        return "child string"
			    fun override f(a: bool) -> string:
			        return "child bool"
			    fun parents() -> string:
			        return super.f(1) + ", " + super.f("a")
		""",
		expected = listOf(
			"say base int child string child child bool",
			"say base int child string child bool child",
			"say base int, base string",
		),
	)

	@Test
	fun `nullable 型だけが違う関数を、別々に上書きし、ブリッジ関数でも正しい実装を呼び出す`() = assertRuns(
		"User" to """
			val child = new Child()
			val base: Base = child
			val maker: Maker = child
			val v = new V()
			say §{base.f(v).name()} §{base.f(null).name()} §{maker.f(v).name()} §{maker.f(null).name()} §{child.f(v).name()} §{child.f(null).name()}
		""",
		"V" to "class open:\n    fun open name() -> string:\n        return \"v\"",
		"W" to "class:\n    L extends V\n    val text: string\n    constructor(text: string):\n        § this.text = text\n    fun override name() -> string:\n        return text",
		"Maker" to "interface:\n    fun f(a: V) -> V\n    fun f(a: V?) -> V",
		"Base" to "class abstract:\n    fun abstract f(a: V) -> V\n    fun open f(a: V?) -> V:\n        return new V()",
		"Child" to """
			class:
			    L extends Base Maker
			    fun override f(a: V) -> W:
			        return new W("known")
			    fun override f(a: V?) -> W:
			        return new W("optional")
		""",
		expected = listOf("say known optional known optional known optional"),
	)

	@Test
	fun `継承した複数の関数で、インターフェースの同じ名前の関数を実装する`() = assertRuns(
		"User" to "val maker: Maker = new Child()\nsay §{maker.f(1).name()} §{maker.f(\"a\").name()}",
		"V" to "class open:\n    fun open name() -> string:\n        return \"v\"",
		"W" to "class:\n    L extends V\n    fun override name() -> string:\n        return \"w\"",
		"Maker" to "interface:\n    fun f(a: int) -> V\n    fun f(a: string) -> V",
		"Base" to "class open:\n    fun f(a: int) -> W:\n        return new W()\n    fun f(a: string) -> V:\n        return new V()",
		"Child" to "class:\n    L extends Base Maker",
		expected = listOf("say w v"),
	)

	@Test
	fun `データクラスに equals と toString の別の引数の定義を足しても、自動の関数は変わらない`() = assertRuns(
		"User" to "val a = new Point(1)\nsay §{a == new Point(1)} §{a == new Point(2)} §{a.equals(new Point(2))} §{a.equals(5)} §a §{a.toString(3)}",
		"Point" to """
			data(val x: int):
			    fun equals(other: int) -> bool:
			        return true
			    fun toString(count: int) -> string:
			        return "count §count"
		""",
		expected = listOf("say true false false true Point(x=1) count 3"),
	)

	@Test
	fun `列挙型に、equals と hash の別の引数の定義を足す`() = assertCommands(
		"enum:\n    A, B;\n    fun hash(seed: int) -> int:\n        return seed + ordinal\nsay §{Test.B.hash(5)} §{Test.A == Test.B}",
		"say 6 false",
	)

	@Test
	fun `同じ名前の関数の上書きと実装の間違いを報告する`() = assertFileErrors(
		"I" to "interface:\n    fun f(a: int)\n    fun f(a: string)",
		"A" to """
			class open:
			    fun open g(a: int):
			        pass
			    fun h(a: int):
			        pass
		""",
		"B" to """
			class:
			    L extends A I
			    fun override f(a: int):
			        pass
			    fun override g(a: string):
			        pass
			    fun override h(a: string):
			        pass
			    fun h(a: int):
			        pass
			    fun g(a: int):
			        pass
		""",
		"C" to "class:\n    L extends A\nfun h(a: string):\n    pass\nfun h(a: int):\n    pass",
		"D" to "class:\n    L I\n    fun f(a: int):\n        pass\n    fun override f(a: bool):\n        pass",
		"E" to "class:\n    fun operator equals(other: E) -> bool:\n        return true",
		expected = listOf(
			fileError("B", 1, ErrorKind.NOT_IMPLEMENTED, "f", "I"),
			fileError("B", 5, ErrorKind.OVERRIDE_MISMATCH, "g", "A", "g(a: int)"),
			fileError("B", 7, ErrorKind.NOTHING_TO_OVERRIDE, "h"),
			fileError("B", 9, ErrorKind.OVERRIDE_NOT_OPEN, "h", "A"),
			fileError("B", 11, ErrorKind.MISSING_OVERRIDE, "g", "A"),
			fileError("C", 5, ErrorKind.DUPLICATE_FUNCTION, "h"),
			fileError("D", 3, ErrorKind.MISSING_OVERRIDE, "f", "I"),
			fileError("D", 5, ErrorKind.OVERRIDE_MISMATCH, "f", "I", "f(a: int)"),
			fileError("E", 2, ErrorKind.UNSUPPORTED_SYNTAX, "operator"),
		),
	)

	@Test
	fun `2 つ以上のコンストラクターから、new と super の引数で選ぶ`() = assertRuns(
		"User" to """
			say §{new Base().text} §{new Base(1).text} §{new Base("a").text} §{new Base(0.1).text}
			say §{new Child().text} §{new Child(2).text} §{new Child("b").text} §{new Omitted().text}
		""",
		"Base" to """
			class open:
			    val text: string
			    constructor():
			        § text = "none"
			    constructor(a: int, b: int = 5):
			        § text = "int §a §b"
			    constructor(a: string, b: int = 6):
			        § text = "string §a §b"
			    constructor(a: double):
			        § text = "double §a"
		""",
		"Child" to """
			class:
			    L extends Base
			    constructor():
			        pass
			    constructor(a: int):
			        § super(a, 7)
			    constructor(a: string):
			        § super(a + "!")
		""",
		"Omitted" to "class:\n    L extends Base",
		expected = listOf("say none int 1 5 string a 6 double 0.1", "say none int 2 7 string b! 6 none"),
	)

	@Test
	fun `nullable 型だけが違うコンストラクターを、どちらも使う`() {
		assertRuns(
			"User" to """
				val v = new V()
				say §{new C(v).text} §{new C(null).text} §{new C(v, 1).text} §{new C(null, 2).text}
				say §{new D(v).text} §{new D(null).text}
			""",
			"V" to "class:\n    pass",
			"C" to """
				class open:
				    val text: string
				    constructor(a: V):
				        § text = "known"
				    constructor(a: V?):
				        § text = "optional"
				    constructor(a: V, b: int):
				        § text = "known §b"
				    constructor(a: V?, b: int):
				        § text = "optional §b"
			""",
			"D" to """
				class:
				    L extends C
				    constructor(a: V):
				        § super(a)
				    constructor(a: V?):
				        § super(a, 3)
			""",
			expected = listOf("say known optional known 1 optional 2", "say known optional 3"),
		)
		assertRuns(
			"User" to "say §{Key.A.text} §{Key.B.text} §{Key.B.name} §{Key.B.ordinal}",
			"V" to "class:\n    pass",
			"Key" to """
				enum:
				    A(new V()), B(null);
				    val text: string
				    constructor(a: V):
				        § text = "known"
				    constructor(a: V?):
				        § text = "optional"
			""",
			expected = listOf("say known optional B 1"),
		)
	}

	@Test
	fun `列挙型の要素と例外クラスで、コンストラクターを選ぶ`() {
		assertCommands(
			"""
				enum:
				    A, B(2), C("c");
				    val text: string
				    constructor():
				        § text = name
				    constructor(a: int):
				        § text = "int §{a + ordinal}"
				    constructor(a: string):
				        § text = "string §a"
				say §{Test.A.text} §{Test.B.text} §{Test.C.text}
			""",
			"say A int 3 string c",
		)
		assertCommands(
			"""
				class:
				    L extends Exception
				    constructor():
				        § super("default")
				    constructor(code: int):
				        § super("code §code")
				say §{new Test().message} §{new Test(4).message} §{new Exception("a").message}
			""",
			"say default code 4 a",
		)
	}

	@Test
	fun `コンストラクターごとに、定義と呼び出しの間違いを報告する`() {
		assertErrors(
			"""
				class:
				    val a: int
				    val b: int = 1
				    constructor():
				        § a = 1
				    constructor(x: int):
				        pass
				    constructor(x: string):
				        § a = 1
				        § a = 2
				val t = new Test(true)
				val u = new Test(1, 2)
			""",
			error(6, ErrorKind.MISSING_FIELD_VALUE, "a"),
			error(10, ErrorKind.READ_ONLY_VARIABLE, "a"),
			error(11, ErrorKind.NO_MATCHING_FUNCTION, "Test", "bool", "constructor(), constructor(x: int), constructor(x: string)"),
			error(12, ErrorKind.NO_MATCHING_FUNCTION, "Test", "int, int", "constructor(), constructor(x: int), constructor(x: string)"),
		)
		assertErrors(
			"""
				class:
				    constructor(x: int):
				        pass
				    constructor(y: int = 1):
				        pass
				§ new Test("a")
			""",
			error(4, ErrorKind.DUPLICATE_FUNCTION, "constructor"),
		)
		assertFileErrors(
			"Base" to "class open:\n    constructor(a: int):\n        pass\n    constructor(a: string):\n        pass",
			"Child" to "class:\n    L extends Base",
			"Vague" to "class open:\n    constructor(a: int = 1):\n        pass\n    constructor(a: string = \"\"):\n        pass",
			"VagueChild" to "class:\n    L extends Vague",
			"Wrong" to "class:\n    L extends Base\n    constructor():\n        § super(true)",
			"Key" to "enum:\n    A(true);\n    constructor():\n        pass\n    constructor(a: int):\n        pass",
			expected = listOf(
				fileError("Child", 1, ErrorKind.MISSING_SUPER_CALL, "Base"),
				fileError("VagueChild", 1, ErrorKind.AMBIGUOUS_FUNCTION, "super", "Vague.constructor(a: int), Vague.constructor(a: string)"),
				fileError("Wrong", 4, ErrorKind.NO_MATCHING_FUNCTION, "super", "bool", "Base.constructor(a: int), Base.constructor(a: string)"),
				fileError("Key", 2, ErrorKind.NO_MATCHING_FUNCTION, "A", "bool", "constructor(), constructor(a: int)"),
			),
		)
	}

	@Test
	fun `標準関数と同じ名前の関数を定義し、渡せないときだけ標準関数を使う`() {
		assertCommands(
			"""
				fun max(a: Test, b: Test) -> string:
				    return "tests"
				fun max(a: string, b: string) -> string:
				    return a + b
				fun run(count: int) -> int:
				    return count * 100
				val t = new Test()
				say §{max(t, t)} §{max("a", "b")} §{max(1, 2)} §{max(0.5, 2)} §{max(b = 3L, a = 4L)}
				say §{run(3)} §{run("return 5")}
				class:
				    fun min(a: int) -> int:
				        return -a
				    fun f() -> int:
				        return min(5) + min(1, 2)
				say §{t.f()} §{min(3, 4)} §{t.min(1)}
			""",
			"say tests ab 2 2.0 4",
			"return 5",
			"say 300 5",
			"say -4 3 -1",
		)
		val kit = load(
			"Test" to """
				fun print(value: int):
				    say int §value
				class:
				    fun print(a: Test):
				        say test
				    fun all():
				        § print(this)
				        § print(1)
				        § print("a")
				§ print(2)
				§ print("b")
				§ new Test().all()
			""",
		)
		kit.vm.invokeStatic("Test", "main()I")
		assertEquals(listOf("say int 2", "print: b", "say test", "say int 1", "print: a"), kit.events)
	}

	@Test
	fun `数値の自動変換で渡せる利用者の関数を、標準関数より優先する`() = assertCommands(
		"fun max(a: double, b: double) -> string:\n    return \"mine\"\nsay §{max(1, 2)} §{max(1L, 2L)}",
		"say mine 2",
	)

	@Test
	fun `format という名前のメソッドと関数を定義する`() = assertCommands(
		"""
			fun format(a: string) -> string:
			    return "top §a"
			class:
			    fun format(digits: int) -> string:
			        return "method §digits"
			    fun static format() -> string:
			        return "static"
			say §{format("1")} §{new Test().format(2)} §{Test.format()} §{0.125.format(2)}
		""",
		"say top 1 method 2 static 0.13",
	)

	@Test
	fun `標準関数と利用者の関数のどちらにも渡せなければ、報告する`() = assertErrors(
		"fun max(a: Test):\n    pass\n§ max(\"a\", 1)\n§ max(missing, 1)\nclass:\n    fun main():\n        pass",
		error(3, ErrorKind.NO_MATCHING_FUNCTION, "max", "string, int", "max(a: Test)"),
		error(4, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		error(6, ErrorKind.RESERVED_FUNCTION_NAME, "main"),
	)
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

/** 親クラスの継承と、コンストラクターの実行順のテスト。 */
class InheritanceTest : ClassTestKit() {
	private val animal = "Animal" to """
		class open:
		    val name: string
		    var legs: int = 4
		    var private secret: int = 1
		    var protected age: int = 2
		    constructor(name: string):
		        § this.name = name
		    fun describe() -> string:
		        return "§name §legs §secret"
		    fun protected grow():
		        § age++
		    fun private hide():
		        pass
	"""

	@Test
	fun `親クラスのフィールドとメソッドを、子クラスの中と外で使う`() = assertRuns(
		"User" to """
			val dog = new Dog("pochi")
			§ dog.legs = 3
			§ dog.walk()
			say §{dog.describe()} §{dog.name} §{dog.speed}
		""",
		"Dog" to """
			class:
			    L extends Animal
			    var speed: int = 10
			    constructor(name: string):
			        § super("dog " + name)
			    fun walk():
			        § speed += legs
			        § this.legs += 1
			        § grow()
			        § this.grow()
			        say §age §{describe()} §{this.describe()}
		""",
		animal,
		expected = listOf("say 4 dog pochi 4 1 dog pochi 4 1", "say dog pochi 4 1 dog pochi 13"),
	)

	@Test
	fun `3 段の継承で、親のコンストラクターを、子クラスの初期値と本体より前に実行する`() = assertRuns(
		"User" to "§ new C(1)",
		"A" to """
			fun log(text: string) -> int:
			    say §text
			    return 0
			class open:
			    val a: int = log("a field")
			    constructor(x: int, y: int = log("a default")):
			        say a body §x §y
		""",
		"B" to """
			fun log(text: string) -> int:
			    say §text
			    return 0
			class open:
			    L extends A
			    val b: int = log("b field")
			    constructor(x: int):
			        § super(x + log("b argument"))
			        say b body §x
		""",
		"C" to """
			fun log(text: string) -> int:
			    say §text
			    return 0
			class:
			    L extends B
			    val c: int = log("c field")
			    constructor(x: int):
			        § super(x + 1)
			        say c body §x
		""",
		expected = listOf(
			"say b argument", "say a default", "say a field", "say a body 2 0",
			"say b field", "say b body 2", "say c field", "say c body 1",
		),
	)

	@Test
	fun `親のコンストラクターを引数なしで呼べれば、super を省略できる`() {
		val base = "Base" to "class open:\n    constructor(x: int = 7):\n        say base §x"
		assertRuns("User" to "§ new Foo()", "Foo" to "class:\n    L extends Base\n    val a: int = 1", base, expected = listOf("say base 7"))
		assertRuns(
			"User" to "§ new Foo()",
			"Foo" to "class:\n    L extends Base\n    constructor():\n        say foo",
			base,
			expected = listOf("say base 7", "say foo"),
		)
		assertRuns(
			"User" to "§ new Foo()",
			"Foo" to "class:\n    L extends Base",
			"Base" to "class open:\n    val a: int = 1",
			expected = emptyList(),
		)
	}

	@Test
	fun `親クラスの無いクラスでも、引数の無い super を書ける`() {
		assertRuns("User" to "§ new Foo()", "Foo" to "class:\n    constructor():\n        § super()\n        say foo", expected = listOf("say foo"))
		assertErrors(
			"class:\n    constructor():\n        § super(1)",
			error(3, ErrorKind.TOO_MANY_ARGUMENTS, "super", "0", "1"),
		)
	}

	@Test
	fun `子クラスのフィールドは、すべての型で、親クラスのフィールドと別の場所に保存する`() = assertRuns(
		"User" to """
			val foo = new Foo()
			say §{foo.a} §{foo.b} §{foo.c} §{foo.d} §{foo.e} §{foo.base.a} §{foo.t}
		""",
		"Base" to "class open:\n    val a: int = 1\n    val b: string = \"b\"\n    val t: long = 9L",
		"Foo" to """
			class:
			    L extends Base
			    val c: int = 2
			    val d: string
			    val e: long = 3L
			    val base: Base = new Base()
			    constructor():
			        § d = "§b§a"
		""",
		expected = listOf("say 1 b 2 b1 3 1 9"),
	)

	@Test
	fun `子クラスの値を、親クラスの型の場所で使う`() = assertRuns(
		"User" to """
			fun name(a: A) -> string:
			    return a.name
			fun make(b: B) -> A:
			    return b
			class:
			    var a: A = new C()
			val c = new C()
			var a: A = c
			§ a = new B()
			val user = new User()
			§ user.a = c
			val x: A = if (true) c else new B()
			val y: A = true ? new A() : c
			val z = false ? new A() : c
			val w: A = when 1:
			    case 1 -> new B()
			    else -> c
			say §{name(c)} §{name(make(c))} §{name(user.a)} §{a.name} §{x.name} §{y.name} §{z.name} §{w.name}
		""",
		"A" to "class open:\n    var name: string = \"a\"",
		"B" to "class open:\n    L extends A\n    constructor():\n        § name = \"b\"",
		"C" to "class:\n    L extends B\n    constructor():\n        § name = \"c\"",
		expected = listOf("say c c c b c a c b"),
	)

	@Test
	fun `親クラスの値を、子クラスの型の場所で使うと、エラーにする`() = assertFileErrors(
		"User" to """
			val a: B = new A()
			val b: A = new Other()
			val c = true ? new B() : new Other()
			val d: B = true ? new A() : new B()
		""",
		"A" to "class open:\n    pass",
		"B" to "class:\n    L extends A",
		"Other" to "class:\n    pass",
		expected = listOf(
			fileError("User", 1, ErrorKind.TYPE_MISMATCH, "B", "A"),
			fileError("User", 2, ErrorKind.TYPE_MISMATCH, "A", "Other"),
			fileError("User", 3, ErrorKind.BRANCH_TYPE_MISMATCH, "B", "Other"),
			fileError("User", 4, ErrorKind.TYPE_MISMATCH, "B", "A"),
		),
	)

	@Test
	fun `protected のメンバーを、離れた子クラスのファイルから使い、ほかのファイルではエラーにする`() {
		val puppy = "a.Puppy" to """
			package a
			import Animal
			import Dog
			class:
			    L extends Dog
			    fun f(other: Animal):
			        § age += other.age
			        § other.grow()
			        say §{age}
			fun top(puppy: Puppy):
			    § puppy.grow()
			    say §{puppy.age}
			val puppy = new Puppy()
			§ puppy.f(new Dog())
			§ top(puppy)
		"""
		val dog = "Dog" to "class open:\n    L extends Animal\n    constructor():\n        § super(\"dog\")"
		assertRuns("User" to "§ a.Puppy.main()", puppy, dog, animal, expected = listOf("say 4", "say 5"))
		assertFileErrors(
			"User" to "val dog = new Dog()\n§ dog.grow()\n§ dog.age = 1\n§ dog.secret = 1",
			dog,
			animal,
			expected = listOf(
				fileError("User", 2, ErrorKind.INACCESSIBLE_MEMBER, "grow", "protected"),
				fileError("User", 3, ErrorKind.INACCESSIBLE_MEMBER, "age", "protected"),
				fileError("User", 4, ErrorKind.INACCESSIBLE_MEMBER, "secret", "private"),
			),
		)
	}

	@Test
	fun `親クラスの private のメンバーを、子クラスから使うと、エラーにする`() = assertFileErrors(
		"Dog" to """
			class:
			    L extends Animal
			    constructor():
			        § super("dog")
			        § secret = 1
			        § this.hide()
			        § hide()
			        say §secret
		""",
		animal,
		expected = listOf(
			fileError("Dog", 5, ErrorKind.INACCESSIBLE_MEMBER, "secret", "private"),
			fileError("Dog", 6, ErrorKind.INACCESSIBLE_MEMBER, "hide", "private"),
			fileError("Dog", 7, ErrorKind.INACCESSIBLE_MEMBER, "hide", "private"),
			fileError("Dog", 8, ErrorKind.INACCESSIBLE_MEMBER, "secret", "private"),
		),
	)

	@Test
	fun `親クラスのファイルから、子クラスの値の private のメンバーを使う`() = assertRuns(
		"User" to "§ Base.main()",
		"Base" to """
			class open:
			    var private secret: int = 1
			    fun private hide() -> int:
			        return secret
			    fun read(child: Child) -> int:
			        return child.secret + child.hide()
			say §{new Base().read(new Child())}
		""",
		"Child" to "class:\n    L extends Base",
		expected = listOf("say 2"),
	)

	@Test
	fun `トップレベルの定数より親クラスの見えるフィールドを、見えないフィールドよりトップレベルの定数を優先する`() = assertRuns(
		"User" to "§ new Child().f()",
		"Base" to "class open:\n    val a: int = 1\n    val private b: int = 2",
		"Child" to "const a = 10\nconst b = 20\nclass:\n    L extends Base\n    fun f():\n        say §a §b\nsay §a",
		expected = listOf("say 1 20"),
	)

	@Test
	fun `トップレベルのコードで、親クラスのインスタンスのメンバーを名前だけで使うと、エラーにする`() = assertFileErrors(
		"Child" to "class:\n    L extends Base\n§ f()\nsay §a",
		"Base" to "class open:\n    val a: int = 1\n    fun f():\n        pass",
		expected = listOf(
			fileError("Child", 3, ErrorKind.INSTANCE_IN_STATIC, "f"),
			fileError("Child", 4, ErrorKind.INSTANCE_IN_STATIC, "a"),
		),
	)

	@Test
	fun `継承できないクラスを継承すると、エラーにする`() = assertFileErrors(
		"A" to "class:\n    L extends Closed",
		"B" to "class:\n    L extends Script",
		"C" to "class:\n    L extends Unknown\n    fun f():\n        § g()\n        § x = y.z\n        say §{this.w}",
		"D" to "class:\n    L extends Base extends Other",
		"E" to "class:\n    L extends Base\n    L extends Other\n    fun f():\n        § g()",
		"F" to "class:\n    L Base",
		"Closed" to "class:\n    pass",
		"Script" to "say a",
		"Base" to "class open:\n    pass",
		"Other" to "class open:\n    pass",
		expected = listOf(
			fileError("A", 2, ErrorKind.CLASS_NOT_OPEN, "Closed"),
			fileError("B", 2, ErrorKind.MISSING_CLASS_DEFINITION, "Script"),
			fileError("C", 2, ErrorKind.UNKNOWN_CLASS, "Unknown"),
			fileError("D", 2, ErrorKind.MULTIPLE_PARENTS),
			fileError("E", 3, ErrorKind.MULTIPLE_PARENTS),
			fileError("F", 2, ErrorKind.INVALID_PARENT, "Base", "interface"),
		),
	)

	@Test
	fun `L の行の構文の間違いを、メンバーを使う場所にエラーを追加せずに報告する`() {
		val lines = mapOf(
			"L" to error(2, ErrorKind.UNEXPECTED_END),
			"L extends" to error(2, ErrorKind.UNEXPECTED_END),
			"L extends 1" to error(2, ErrorKind.UNEXPECTED_TOKEN, "1"),
			"L extends Foo, Bar" to error(2, ErrorKind.UNEXPECTED_TOKEN, ","),
			"L extends Foo:" to error(2, ErrorKind.UNEXPECTED_TOKEN, ":"),
			"L extends Foo<int>" to error(2, ErrorKind.UNSUPPORTED_SYNTAX, "<"),
			"L extends class" to error(2, ErrorKind.INVALID_NAME, "class"),
		)
		for ((line, expected) in lines) {
			assertErrors("class:\n    $line\n    fun f() -> int:\n        § g(this.a)\n        return a.b\nsay §{new Test().h()}", expected)
		}
		assertErrors("L extends Foo", error(1, ErrorKind.UNEXPECTED_TOKEN, "L"))
	}

	@Test
	fun `継承の循環を、循環に含まれるクラスだけで報告する`() {
		assertFileErrors(
			"A" to "class open:\n    L extends B",
			"B" to "class open:\n    L extends C",
			"C" to "class open:\n    L extends A\n    fun f():\n        § g()",
			"D" to "class open:\n    L extends A\n    fun f():\n        § g()",
			expected = listOf(
				fileError("A", 2, ErrorKind.CIRCULAR_INHERITANCE, "A"),
				fileError("B", 2, ErrorKind.CIRCULAR_INHERITANCE, "B"),
				fileError("C", 2, ErrorKind.CIRCULAR_INHERITANCE, "C"),
			),
		)
		assertErrors("class open:\n    L extends Test", error(2, ErrorKind.CIRCULAR_INHERITANCE, "Test"))
	}

	@Test
	fun `親クラスと同じ名前のフィールドを宣言すると、エラーにする`() = assertFileErrors(
		"A" to "class open:\n    val a: int = 1\n    val private b: int = 1",
		"B" to "class open:\n    L extends A\n    val c: int = 1",
		"C" to "class:\n    L extends B\n    val a: string = \"\"\n    val b: int = 1\n    val c = 1\n    val d = 1",
		expected = listOf(
			fileError("C", 3, ErrorKind.INHERITED_NAME, "a", "A"),
			fileError("C", 4, ErrorKind.INHERITED_NAME, "b", "A"),
			fileError("C", 5, ErrorKind.INHERITED_NAME, "c", "B"),
		),
	)

	@Test
	fun `継承した関数と同じ名前の、トップレベルの fun を定義すると、エラーにする`() = assertFileErrors(
		"A" to "class open:\n    fun f():\n        pass\n    fun private g():\n        pass\nfun h():\n    pass",
		"B" to "class:\n    L extends A\nfun f():\n    pass\nfun g():\n    pass\nfun h():\n    pass",
		expected = listOf(fileError("B", 3, ErrorKind.DUPLICATE_FUNCTION, "f")),
	)

	@Test
	fun `super を省略できないか、書く場所が違うと、エラーにする`() = assertFileErrors(
		"Base" to "class open:\n    constructor(x: int):\n        pass",
		"A" to "class:\n    L extends Base",
		"B" to "class:\n    L extends Base\n    constructor():\n        pass",
		"C" to "class:\n    L extends Base\n    constructor():\n        say a\n        § super(1)",
		"D" to "class:\n    L extends Base\n    constructor():\n        § super(1)\n        if true:\n            § super(1)\n    fun f():\n        § super(1)\n§ super(1)",
		"E" to "class:\n    L extends Base\n    constructor():\n        § super()",
		"F" to "class:\n    L extends Base\n    constructor():\n        § super(\"\")",
		"G" to "class:\n    L extends Base\n    constructor():\n        § super(1 2)",
		"H" to "class:\n    L extends Base\n    constructor():\n        val x = super(1)",
		expected = listOf(
			fileError("A", 1, ErrorKind.MISSING_SUPER_CALL, "Base"),
			fileError("B", 3, ErrorKind.MISSING_SUPER_CALL, "Base"),
			fileError("C", 5, ErrorKind.MISPLACED_SUPER_CALL),
			fileError("D", 6, ErrorKind.MISPLACED_SUPER_CALL),
			fileError("D", 8, ErrorKind.MISPLACED_SUPER_CALL),
			fileError("D", 9, ErrorKind.MISPLACED_SUPER_CALL),
			fileError("E", 4, ErrorKind.MISSING_ARGUMENT, "super", "x"),
			fileError("F", 4, ErrorKind.TYPE_MISMATCH, "int", "string"),
			fileError("G", 4, ErrorKind.UNEXPECTED_TOKEN, "2"),
			fileError("H", 4, ErrorKind.MISPLACED_SUPER_CALL),
		),
	)

	@Test
	fun `super の引数で、this とインスタンスのメンバーを使うと、エラーにする`() = assertFileErrors(
		"Base" to "class open:\n    val a: int = 1\n    constructor(x: int):\n        pass\n    fun f() -> int:\n        return 1",
		"Foo" to """
			class:
			    L extends Base
			    val b: int = 1
			    constructor(c: int):
			        § super(c + a + b + f() + this.g())
			        say §a §b §{f()}
			    fun g() -> int:
			        return 1
		""",
		expected = listOf("a", "b", "f", "this").map { fileError("Foo", 5, ErrorKind.INSTANCE_IN_STATIC, it) },
	)

	@Test
	fun `子クラスのコンストラクターで、値の揃う前に継承したメソッドを使うと、エラーにする`() = assertFileErrors(
		"Base" to "class open:\n    val a: int = 1\n    var b: int = 1\n    fun f():\n        pass",
		"Foo" to """
			class:
			    L extends Base
			    val c: int
			    constructor():
			        § b = a
			        § f()
			        § c = 1
			        § f()
			        § a = 2
		""",
		expected = listOf(
			fileError("Foo", 6, ErrorKind.USE_BEFORE_ASSIGNED, "f", "c"),
			fileError("Foo", 9, ErrorKind.READ_ONLY_VARIABLE, "a"),
		),
	)

	@Test
	fun `親クラスのエラーを、子クラスとそれを使うファイルで繰り返さない`() = assertFileErrors(
		"Base" to "class open:\n    val a: int =\n    fun f() -> int:\n        return \"\"",
		"Foo" to "class:\n    L extends Base\n    fun g():\n        § h()\n        say §a §b §{c.d}",
		"User" to "val foo = new Foo()\n§ foo.h()\nval base: Base = foo\nsay §{foo.x}",
		expected = listOf(fileError("Base", 2, ErrorKind.UNEXPECTED_END), fileError("Base", 4, ErrorKind.TYPE_MISMATCH, "int", "string")),
	)

	@Test
	fun `型を省略した継承したフィールドの型を、ほかのファイルの初期値から決める`() = assertRuns(
		"User" to "say §{new Child().b}",
		"Base" to "class open:\n    val a = new Other().x",
		"Child" to "class:\n    L extends Base\n    val b = a + 1",
		"Other" to "class:\n    val x = 5",
		expected = listOf("say 6"),
	)

	@Test
	fun `エラーのあるプロジェクトのクラスを継承すると、止める`() {
		val kit = ScriptTestKit()
		val errors = kit.compile(
			kit.project("lmc/a", "Foo" to "class:\n    L extends Base"),
			kit.project("lmc/b", "Base" to "class open:\n    pass\n§ x"),
		)
		assertEquals(
			listOf(CompileError("lmc/a/Foo.lmc", 2, ErrorKind.PROJECT_STOPPED, listOf("Base", "lmc/b"))),
			errors.getValue("lmc/a"),
		)
	}

	@Test
	fun `継承したメソッドとコンストラクターの例外を、書かれているファイルの行番号で報告する`() {
		for ((source, line) in mapOf("§ new Foo(1).f()" to 6, "§ new Foo(0)" to 4)) {
			val kit = ScriptTestKit()
			val errors = kit.compile(
				kit.project(
					"lmc/p",
					"Test" to source,
					"Foo" to "class:\n    L extends Base\n    constructor(x: int):\n        § super(x)",
					"Base" to "class open:\n    val x: int\n    constructor(x: int):\n        § this.x = 1 / x\n    fun f():\n        § 1 / (x - 1)",
				),
			)
			assertEquals(emptyList(), errors.values.flatten())
			kit.vm.confirm()
			val error = kit.runError()
			assertEquals("ArithmeticException" to ("lmc/p/Base.lmc" to line), error.kind to (error.path to error.line))
		}
	}

	@Test
	fun `間違いのある親クラスの private の関数と同じ名前の fun に、エラーを追加しない`() = assertFileErrors(
		"Base" to "class open:\n    fun private g() -> Foo:\n        pass",
		"Child" to "class:\n    L extends Base\nfun g():\n    pass",
		expected = listOf(fileError("Base", 2, ErrorKind.UNKNOWN_CLASS, "Foo")),
	)

	@Test
	fun `分からない親クラスか宣言があるときは、親クラスの private のメンバーと同じ名前を使ってもエラーを追加しない`() {
		val base = "Base" to """
			class open:
			    const private A = 1
			    var private static count: int = 1
			    val private size: int = 1
			    fun private f(x: int):
			        pass
			    fun private static make(x: int):
			        pass
		"""
		val child = "Child" to """
			class:
			    L extends Base Shape
			    const B = A
			    fun g():
			        say §{A} §{size} §{this.size} §{count}
			        § f()
			        § this.f()
			        § super.f()
			        § make()
		"""
		val user = "User" to "say §{Child.A} §{Child.count}\n§ Child.make()"
		assertFileErrors(
			base,
			child,
			user,
			"Shape" to "interface: )\n    const A = 1",
			expected = listOf(fileError("Shape", 1, ErrorKind.BLOCK_ON_SAME_LINE)),
		)
		assertFileErrors(
			base,
			"Child" to "class:\n    L extends Base Unknown\n    fun g(base: Base):\n        § base.f(1)\n        say §{Base.A}",
			expected = listOf(
				fileError("Child", 2, ErrorKind.UNKNOWN_CLASS, "Unknown"),
				fileError("Child", 4, ErrorKind.INACCESSIBLE_MEMBER, "f", "private"),
				fileError("Child", 5, ErrorKind.INACCESSIBLE_MEMBER, "A", "private"),
			),
		)
		assertFileErrors(
			base,
			"Child" to "const A = 1 )\nclass:\n    L extends Base\n    const B = A\n    fun g():\n        say §A §{count}",
			expected = listOf(
				fileError("Child", 1, ErrorKind.UNEXPECTED_TOKEN, ")"),
				fileError("Child", 6, ErrorKind.INACCESSIBLE_MEMBER, "count", "private"),
			),
		)
	}
}

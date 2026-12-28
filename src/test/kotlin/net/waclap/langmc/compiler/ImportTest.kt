// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import net.waclap.langmc.compiler.ScriptTestKit.Expansion
import net.waclap.mcvm.interpreter.McvmRuntimeException

class ImportTest {
	@Test
	fun `名前を指定した import、同じパッケージ、すべてを表す import、lmc lang の順に優先する`() {
		val x = "x.Foo" to "package x\nsay x"
		val a = "a.Foo" to "package a\nsay a"
		val b = "b.Foo" to "package b\nsay b"
		val library = libraryWith(SourceFile("lmc.lang.Foo", "library/Foo.lmc", "package lmc.lang\nsay library"))
		val user = "a.User" to "package a\nimport b.*\nimport x.Foo\n§ Foo.main()"
		val userWithoutName = "a.User" to "package a\nimport b.*\n§ Foo.main()"

		assertEquals(listOf("say x"), run(user, x, a, b, library = library))
		assertEquals(listOf("say a"), run(userWithoutName, x, a, b, library = library))
		assertEquals(listOf("say b"), run(userWithoutName, x, b, library = library))
		assertEquals(listOf("say library"), run("a.User" to "package a\n§ Foo.main()", x, b, library = library))
	}

	@Test
	fun `パッケージから書いた名前と、直下のファイルのクラスを使える`() {
		val files = arrayOf("a.b.C" to "package a.b\nsay c", "Root" to "say root")
		// 直下のファイルのクラスは、パッケージの無い `import` で使えるようにする。
		assertEquals(listOf("say c", "say root"), run("x.User" to "package x\nimport Root\n§ a.b.C.main()\n§ Root.main()", *files))
		assertEquals(listOf("say c", "say root"), run("User" to "import a.b.*\n§ C.main()\n§ Root.main()", *files))
		assertEquals(
			listOf(error("x.User", 2, ErrorKind.UNKNOWN_CLASS, "Root")),
			compileErrors("x.User" to "package x\n§ Root.main()", *files),
		)
	}

	@Test
	fun `すべてを表す import は、下の階層のパッケージを含まない`() = assertEquals(
		listOf(error("User", 2, ErrorKind.UNKNOWN_CLASS, "C")),
		compileErrors("User" to "import a.*\n§ C.main()", "a.A" to "package a", "a.b.C" to "package a.b"),
	)

	@Test
	fun `変数と同じ名前のクラスより、変数を優先する`() = assertEquals(
		listOf(
			error("User", 2, ErrorKind.UNSUPPORTED_SYNTAX, "."),
			error("User", 5, ErrorKind.TOP_LEVEL_VARIABLE, "Foo"),
		),
		compileErrors("User" to "val Foo = 1\n§ Foo.main()\nfun f():\n    pass\n    § Foo.main()", "Foo" to "say foo"),
	)

	@Test
	fun `すべてを表す import どうしで重なったクラスは、使った場所でだけエラーにする`() {
		val files = arrayOf("a.Foo" to "package a", "b.Foo" to "package b\nsay b", "a.A" to "package a\nsay a")

		assertEquals(listOf("say a", "say b"), run("User" to "import a.*\nimport b.*\n§ A.main()\n§ b.Foo.main()", *files))
		assertEquals(listOf("say b"), run("User" to "import b.*\nimport b.*\nimport b.Foo\nimport a.*\n§ Foo.main()", *files))
		assertEquals(
			listOf(
				error("User", 3, ErrorKind.AMBIGUOUS_CLASS, "Foo", "a.Foo, b.Foo"),
				error("User", 5, ErrorKind.AMBIGUOUS_CLASS, "Foo", "a.Foo, b.Foo"),
			),
			compileErrors("User" to "import a.*\nimport b.*\n§ Foo.main()\n§ A.main()\nval x: Foo = 1", *files),
		)
	}

	@Test
	fun `名前を指定した import どうしで、違うクラスの名前が重なると、エラーにする`() {
		val files = arrayOf("a.Foo" to "package a\nsay a", "b.Foo" to "package b", "c.Foo" to "package c")

		assertEquals(listOf("say a"), run("User" to "import a.Foo\nimport a.Foo\n§ Foo.main()", *files))
		// どちらのつもりか分からないので、使った場所にはエラーを追加しない。
		assertEquals(
			listOf(error("User", 2, ErrorKind.DUPLICATE_IMPORT, "Foo")),
			compileErrors("User" to "import a.Foo\nimport b.Foo\nimport c.Foo\n§ Foo.main(1)\n§ Foo.unknown", *files),
		)
	}

	@Test
	fun `存在しないクラスとパッケージを、エラーにする`() {
		val files = arrayOf("a.b.C" to "package a.b")
		assertEquals(
			listOf(
				error("User", 1, ErrorKind.UNKNOWN_CLASS, "a.b.D"),
				error("User", 2, ErrorKind.UNKNOWN_PACKAGE, "a.c"),
				error("User", 3, ErrorKind.UNKNOWN_CLASS, "None"),
			),
			compileErrors("User" to "import a.b.D\nimport a.c.C\nimport None\n§ D.main()\n§ C.main()\nval x: None = 1", *files),
		)
		assertEquals(
			listOf(
				error("User", 1, ErrorKind.UNKNOWN_CLASS, "D"),
				error("User", 2, ErrorKind.UNKNOWN_CLASS, "a.b.D"),
				error("User", 3, ErrorKind.UNKNOWN_CLASS, "D"),
				error("User", 4, ErrorKind.UNKNOWN_CLASS, "a.b.D"),
				error("User", 5, ErrorKind.UNKNOWN_CLASS, "D"),
				error("User", 5, ErrorKind.UNKNOWN_VARIABLE, "x"),
			),
			compileErrors("User" to "§ D.main()\n§ a.b.D.main()\nval a: D = 1\nval b: a.b.D = 1\n§ D.main(x)", *files),
		)
		// パッケージの名前の間違いが原因かもしれないので、使った場所にはエラーを追加しない。パッケージから書いた名前は調べる。
		assertEquals(
			listOf(error("User", 1, ErrorKind.UNKNOWN_PACKAGE, "a.c"), error("User", 3, ErrorKind.UNKNOWN_CLASS, "a.c.D")),
			compileErrors("User" to "import a.c.*\n§ D.main()\n§ a.c.D.main()", *files),
		)
	}

	@Test
	fun `クラスの定義の無いファイルのクラスは、型として使えない`() = assertEquals(
		listOf(error("User", 1, ErrorKind.MISSING_CLASS_DEFINITION, "Foo"), error("User", 2, ErrorKind.MISSING_CLASS_DEFINITION, "a.Bar")),
		compileErrors("User" to "val x: Foo = 1\nfun f(y: a.Bar?) -> int:\n    return y", "Foo" to "", "a.Bar" to "package a"),
	)

	@Test
	fun `import の位置の間違いをエラーにし、クラスは使えるようにする`() {
		val foo = "a.Foo" to "package a"
		fun misplaced(line: Int, name: String = "import") = error("b.User", line, ErrorKind.MISPLACED_HEADER, name)

		assertEquals(listOf(misplaced(2, "package")), compileErrors("b.User" to "import a.Foo\npackage b\n§ Foo.main()", foo))
		for (first in listOf("args: ()", "say a", "val x = 1", "const X = 1", "fun f():\n    pass")) {
			val line = 2 + first.lines().size
			assertEquals(listOf(misplaced(line)), compileErrors("b.User" to "package b\n$first\nimport a.Foo\n§ Foo.main()", foo), first)
		}
		assertEquals(listOf(misplaced(3)), compileErrors("b.User" to "package b\nif true:\n    import a.*\n§ Foo.main()", foo))
	}

	@Test
	fun `import の構文の間違いを、使った場所にエラーを追加せずに報告する`() {
		val errors = mapOf(
			"import" to error("User", 1, ErrorKind.UNEXPECTED_END),
			"import a." to error("User", 1, ErrorKind.UNEXPECTED_END),
			"import *" to error("User", 1, ErrorKind.UNEXPECTED_TOKEN, "*"),
			"import a.*.b" to error("User", 1, ErrorKind.UNEXPECTED_TOKEN, "."),
			"import a.Foo b" to error("User", 1, ErrorKind.UNEXPECTED_TOKEN, "b"),
			"import \"a\"" to error("User", 1, ErrorKind.UNEXPECTED_TOKEN, "\"a\""),
		)
		for ((line, expected) in errors) {
			assertEquals(listOf(expected), compileErrors("User" to "$line\n§ Foo.main()", "a.Foo" to "package a"), line)
		}
	}

	@Test
	fun `構文エラーのあるファイルと内容の分からないファイルのクラスを使っても、エラーを追加しない`() {
		val kit = ScriptTestKit()
		val source = "import a.Broken\nimport a.Unreadable\n" +
			listOf("Broken", "a.Unreadable").joinToString("\n") { "§ $it.main(1, \"\")\n§ $it.f()\nval x${it.last()}: $it = 1\nval y${it.last()}: string = $it.X" }
		val project = kit.project("lmc/p", "User" to source, "a.Broken" to "package a\n§ 1 2", unknownScripts = setOf("a.Unreadable"))

		assertEquals(listOf(error("a.Broken", 2, ErrorKind.UNEXPECTED_TOKEN, "2")), kit.compile(project).values.single())
		assertNull(kit.vm.findClass("User"))
	}

	@Test
	fun `ほかのファイルの main を、引数の規則に従って呼び出し、戻り値を受け取る`() {
		val called = "a.Called" to """
			package a
			args: (name: string, size: int = BASE + next(), rate: double = 1)
			const BASE = 10
			fun next() -> int:
			    say next
			    return 5
			say §name §size §rate
			if size == 0:
			    return
			return size
		""".trimIndent()
		val user = "User" to """
			import a.Called
			say result §{Called.main("a")}
			say result §{Called.main("b", 2)}
			say result §{Called.main(rate = 0.5, name = "c")}
			say result §{a.Called.main("d", 0, 3)}
			val x: int = Called.main("e", size = Called.main("f", 7))
			return x
		""".trimIndent()

		assertEquals(
			listOf(
				"say next", "say a 15 1.0", "say result 15", "say b 2 1.0", "say result 2",
				"say next", "say c 15 0.5", "say result 15", "say d 0 3.0", "say result 1",
				"say f 7 1.0", "say e 7 1.0",
			),
			run(user, called, expectedResult = 7),
		)
	}

	@Test
	fun `デフォルト値、関数の中、自分自身からも main を呼び出せる`() {
		val user = "User" to """
			args: (count: int = Foo.main() + Foo.main(2))
			fun next(value: int = Foo.main(3)) -> int:
			    return value + Foo.main()
			say count §count
			if count > 0:
			    return User.main(0)
			return next()
		""".trimIndent()

		assertEquals(
			listOf("say foo 1", "say foo 2", "say count 3", "say count 0", "say foo 3", "say foo 1"),
			run(user, "Foo" to "args: (a: int = 1)\nsay foo §a\nreturn a", expectedResult = 4),
		)
	}

	@Test
	fun `main の戻り値は定数にならない`() {
		val errors = compileErrors("User" to "const X = Foo.main()", "Foo" to "return 1")
		assertEquals(listOf("lmc/p/User.lmc" to 1), errors.map { it.path to it.line })
	}

	@Test
	fun `main の引数の間違いを、呼び出した場所のエラーにする`() = assertEquals(
		listOf(
			error("User", 1, ErrorKind.MISSING_ARGUMENT, "main", "a"),
			error("User", 2, ErrorKind.TOO_MANY_ARGUMENTS, "main", "2", "3"),
			error("User", 3, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error("User", 4, ErrorKind.UNKNOWN_ARGUMENT, "main", "c"),
			error("User", 5, ErrorKind.TYPE_MISMATCH, "string", "int"),
		),
		compileErrors(
			"User" to "§ Foo.main()\n§ Foo.main(1, 2, 3)\n§ Foo.main(\"\")\n§ Foo.main(1, c = 2)\nval x: string = Foo.main(1)",
			"Foo" to "args: (a: int, b: int = 1)",
		),
	)

	@Test
	fun `args の宣言に間違いのあるファイルの main を呼び出しても、エラーを追加しない`() = assertEquals(
		listOf(error("Foo", 1, ErrorKind.MISSING_DEFAULT_VALUE, "b")),
		compileErrors("User" to "§ Foo.main()\n§ Foo.main(1, 2, 3)", "Foo" to "args: (a: int = 1, b: int)"),
	)

	@Test
	fun `ほかのファイルのトップレベルの宣言と、存在しないメンバーをエラーにする`() = assertEquals(
		listOf(
			error("User", 2, ErrorKind.UNKNOWN_MEMBER, "a.Foo", "f"),
			error("User", 3, ErrorKind.UNKNOWN_MEMBER, "a.Foo", "C"),
			error("User", 4, ErrorKind.UNKNOWN_MEMBER, "a.Foo", "x"),
			error("User", 5, ErrorKind.UNKNOWN_MEMBER, "a.Foo", "x"),
			error("User", 6, ErrorKind.UNKNOWN_MEMBER, "a.Foo", "C"),
			error("User", 7, ErrorKind.UNKNOWN_MEMBER, "a.Foo", "main"),
			error("User", 8, ErrorKind.UNKNOWN_FUNCTION, "f"),
			error("User", 9, ErrorKind.UNKNOWN_VARIABLE, "C"),
		),
		compileErrors(
			"User" to "import a.Foo\n§ Foo.f(1)\nval c: int = Foo.C\nsay §{a.Foo.x}\n§ Foo.x.main()\n§ a.Foo.C.d\n§ Foo.main\n§ f(1)\n§ C",
			"a.Foo" to "package a\nconst C = 1\nvar x = 1\nfun f(a: int):\n    pass",
		),
	)

	@Test
	fun `import しただけのファイルは実行しない`() =
		assertEquals(listOf("say user"), run("User" to "import a.Foo\nimport a.*\nsay user", "a.Foo" to "package a\nsay foo"))

	@Test
	fun `呼び出した main を、呼び出し元の文脈で実行する`() {
		val kit = ScriptTestKit()
		kit.expansions["as @a"] = Expansion.Targets("alice", "bob")
		kit.expansions["at @s"] = Expansion.Targets("here")
		val user = "as(\"@a\"):\n    § Foo.main()\n    say after\n§ Foo.main()"
		val project = kit.project("lmc/p", "User" to user, "Foo" to "at(\"@s\"):\n    say foo\n    return 2")

		assertEquals(emptyList(), kit.compile(project).values.single())
		kit.vm.confirm()
		kit.vm.invokeStatic("User", "main()I")

		assertEquals(
			listOf(
				"server/alice/here" to "say foo", "server/alice" to "say after",
				"server/bob/here" to "say foo", "server/bob" to "say after", "server/here" to "say foo",
			),
			kit.sourcedEvents,
		)
		assertEquals(0, kit.sourceDepth)
	}

	@Test
	fun `互いに import し合うファイルを、渡す順によらず同じ結果にする`() {
		val a = "a.A" to "package a\nimport b.B\nargs: (count: int = 2)\nsay a §count\nif count > 0:\n    return B.main(count - 1)\nreturn 10"
		val b = "b.B" to "package b\nimport a.*\nargs: (count: int)\nsay b §count\nreturn A.main(count) + 1"
		val user = "User" to "import a.A\nreturn A.main()"
		for (files in listOf(listOf(user, a, b), listOf(b, a, user))) {
			assertEquals(
				listOf("say a 2", "say b 1", "say a 1", "say b 0", "say a 0"),
				run(*files.toTypedArray(), expectedResult = 12),
			)
		}

		val broken = "b.B" to "package b\nimport a.A\nargs: (count: int)\n§ A.main(\"\")\nval x: string = A.main()"
		val errors = listOf(listOf(user, a, broken), listOf(broken, a, user)).map { compileErrors(*it.toTypedArray()) }
		assertEquals(
			listOf(
				error("b.B", 4, ErrorKind.TYPE_MISMATCH, "int", "string"),
				error("b.B", 5, ErrorKind.TYPE_MISMATCH, "string", "int"),
			),
			errors.distinct().single(),
		)
	}

	@Test
	fun `呼び出した main の中の例外を、書かれているファイルの行で報告する`() {
		val kit = ScriptTestKit()
		val project = kit.project("lmc/p", "User" to "\n§ Foo.main(0)", "Foo" to "args: (a: int, b: int =\n    1 / 0)\n§ 1 / a")
		assertEquals(emptyList(), kit.compile(project).values.single())
		kit.vm.confirm()

		val exception = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic("User", "main()I") }

		assertEquals(ScriptError("ArithmeticException", "division by zero", "lmc/p/Foo.lmc", 2), kit.compiler.describe(exception))
	}

	@Test
	fun `パッケージから書いたクラスを、キャストと is に使う`() {
		assertEquals(
			listOf(error("User", 5, ErrorKind.INVALID_CAST, "int", "a.b.C"), error("User", 6, ErrorKind.UNSUPPORTED_SYNTAX, "<")),
			compileErrors(
				"User" to "val x: a.b.C? = null\n§ (a.b.C?) x\nif x is a.b.C:\n    § ((a.b.C) x).f()\n§ (a.b.C) 1\n§ a.b.C.f<Int>(1)",
				"a.b.C" to "package a.b\nclass:\n    fun f():\n        pass",
			),
		)
	}

	@Test
	fun `複数のファイルの間違いを、ファイルの順、行番号の順に、それぞれのパスで報告する`() = assertEquals(
		listOf(
			error("B", 1, ErrorKind.UNKNOWN_VARIABLE, "x"),
			error("B", 2, ErrorKind.UNEXPECTED_TOKEN, "2"),
			error("a.A", 2, ErrorKind.TYPE_MISMATCH, "int", "bool"),
			error("a.A", 3, ErrorKind.UNKNOWN_VARIABLE, "z"),
		),
		compileErrors("B" to "§ x\n§ 1 2", "Good" to "say ok", "a.A" to "package a\nval y: int = true\n§ z"),
	)

	/** 1 つのプロジェクトの [files] をコンパイルし、`User` という名前のファイルを実行して、実行したコマンドを返す。 */
	private fun run(
		vararg files: Pair<String, String>,
		library: StandardLibrary = STANDARD_LIBRARY,
		expectedResult: Int = 1,
	): List<String> {
		val kit = ScriptTestKit(library = library)
		assertEquals(emptyList(), kit.compile(kit.project("lmc/p", *files)).values.single())
		kit.vm.confirm()
		kit.vm.invokeStatic(files.map { it.first }.single { it.substringAfterLast('.') == "User" }, "main()I")
		assertEquals(expectedResult, kit.vm.popInt())
		return kit.commands
	}

	private fun compileErrors(vararg files: Pair<String, String>): List<CompileError> {
		val kit = ScriptTestKit()
		return kit.compile(kit.project("lmc/p", *files)).values.single()
	}

	private fun error(className: String, line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("lmc/p/${className.replace('.', '/')}.lmc", line, kind, args.toList())
}

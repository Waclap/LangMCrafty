// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import net.waclap.mcvm.interpreter.McvmRuntimeException

/** `operator` の付いた `literal` の定義と、`:{...}` での呼び出し。 */
class LiteralFunctionTest : ClassTestKit() {
	@Test
	fun `引数の数と型で literal を選ぶ`() = assertCommands(
		"""
			class:
			    val text: string
			    constructor(text: string):
			        § this.text = text
			    fun static operator literal() -> Test:
			        return new Test("empty")
			    fun static operator literal(a: int) -> Test:
			        return new Test("int §{a}")
			    fun static operator literal(a: string) -> string:
			        return "string §{a}"
			    fun static operator literal(a: int, b: Test?) -> bool:
			        return b == null
			    fun static operator literal(x: int, y: int, z: int = 9) -> int:
			        return x * 100 + y * 10 + z
			    fun inner() -> string:
			        return :{5}.text + :{"b"}
			say §{:{}.text} §{:{1}.text} §{:{"a"}} §{:{1, null}} §{:{1, :{2}}} §{:{1, 2}} §{:{1, 2, 3}}
			val v: Test = :{7}
			say §{v.text} §{v.inner()} §{Test.literal(8).text}
		""",
		"say empty int 1 string a true false 129 123", "say int 7 int 5string b int 8",
	)

	@Test
	fun `数値リテラルを、最初から引数の型の値として読む`() {
		val checks = "x == 0.1d && y == 2.0d && z == -3.0d"
		assertCommands(
			"class:\n    fun static operator literal(x: double, y: double, z: double) -> bool:\n        return $checks\nsay §{:{0.1, 2, -3}}",
			"say true",
		)
		// 2 つ以上から選んだときも、引数の型で読む。
		assertCommands(
			"""
				class:
				    fun static operator literal(x: double, y: double, z: double) -> bool:
				        return $checks
				    fun static operator literal(x: string) -> bool:
				        return false
				say §{:{0.1, 2, -3}} §{:{true ? 0.1 : 5, 2, -3}}
			""",
			"say true true",
		)
	}

	@Test
	fun `途中の改行と、埋め込みと、ほかの式の中で使う`() = assertCommands(
		"""
			class:
			    var x: int
			    constructor(x: int):
			        § this.x = x
			    fun static operator literal(x: int, y: int) -> Test:
			        return new Test(x * 10 + y)
			    fun operator plus(other: Test) -> Test:
			        return new Test(x + other.x)
			    fun infix join(other: Test) -> Test:
			        return new Test(x * 100 + other.x)
			    fun operator get(i: Test) -> int:
			        return x + i.x
			    fun operator plusAssign(other: Test):
			        § x += other.x
			fun f(a: int = 0, [at] b: Test = new Test(1)) -> int:
			    return a * 1000 + b.x
			val a = :{
			    1,
			    2
			}
			val b = :{1, 2}.x + :{
			    0, 1}.x
			say §{a.x} §{"[§{:{3, 4}.x}]"} §{b}
			say §{f(at :{0, 5})} §{f(2, at :{0, 5} + a)} §{f(at a join :{3, 4})} §{(a + :{1, 1}).x} §{a[:{0, 1}]}
			say §{(true ? :{1, 1} : :{2, 2}).x} §{((Test) :{4, 2}).x} §{:{:{1, 0}.x, 1}.x}
			§ a += :{1, 0}
			if :{1, 2} != a:
			    say §{a.x}
		""",
		"say 12 [34] 13", "say 5 2017 1234 23 13", "say 11 42 101", "say 22",
	)

	@Test
	fun `ブロックを始める行と case で、ブロックのコロンと区別する`() {
		val definition = """
			class:
			    val x: int
			    constructor(x: int):
			        § this.x = x
			    fun static operator literal(a: int) -> int:
			        return a
			    fun static operator literal(a: string) -> Test:
			        return new Test(1)
			    fun operator contains(a: int) -> bool:
			        return x == a
			    fun infix int.same(b: int) -> bool:
			        return this == b
			    fun infix int.join(b: int) -> int:
			        return this * 10 + b
			val t = true
		""".trimIndent() + "\n"
		val conditions = listOf(
			":{1} == 1", "1 same :{1}", "1 == :{1}", "1 in :{\"\"}", "2 !in :{\"\"}", "t && 1 same :{1}", "(1) same :{1}", "1 same :{1} && 2 same :{2}",
			"1 == if (t) :{1} else :{2}", "2 == if (!t) :{1} else :{2}", "t ? 1 same :{1} : false", "!t ? false : 1 same :{1}", "(int) :{1} == 1",
			"1 same :{\n    1}",
		)
		for (condition in conditions) {
			assertCommands("${definition}if $condition:\n    say yes", "say yes")
			assertCommands("${definition}if false:\n    pass\nelif $condition:\n    say yes", "say yes")
			assertCommands("${definition}while $condition:\n    say yes\n    break", "say yes")
		}
		val cases = listOf(":{2}", "1, :{2}", ":{1}, :{2}", "0 join :{2}", "1, 0 join :{2}", "if (!t) :{1} else :{2}", "t ? 0 join :{2} : 1")
		for (case in cases) {
			assertCommands("${definition}when 0 join :{2}:\n    case $case:\n        say yes", "say yes")
			assertCommands("${definition}val r = when 0 join :{2}:\n    case $case -> 5\n    else -> :{6}\nsay §{r}", "say 5")
			assertErrors("${definition}when 2:\n    case $case -> 5", error(17, ErrorKind.WRONG_CASE_SEPARATOR, "->", ":"))
		}
		for (condition in listOf("t", "(t)", "1 same :{1}", "1 == 1")) {
			for (content in listOf("{1}", " {1}", " say a")) {
				assertErrors("${definition}if $condition:$content", error(16, ErrorKind.BLOCK_ON_SAME_LINE))
			}
		}
		assertErrors("${definition}if t == :{1}\n    say a", error(16, ErrorKind.MISSING_BLOCK_COLON))
		assertErrors("${definition}when 1:\n    case 1, :{1}\n        say a", error(17, ErrorKind.MISSING_BLOCK_COLON))
	}

	@Test
	fun `書かれた順に 1 回ずつ計算する`() = assertCommands(
		"""
			fun f(a: int) -> int:
			    say f §{a}
			    return a
			class:
			    fun static operator literal(a: double, b: int) -> string:
			        return "double §{a} §{b}"
			    fun static operator literal(a: string, b: int) -> string:
			        return "string"
			say §{:{f(1), f(2)}}
		""",
		"say f 1", "say f 2", "say double 1.0 2",
	)

	@Test
	fun `ほかの種類のクラスでも定義する`() {
		assertCommands("data(val x: int, val y: int):\n    fun static operator literal(x: int, y: int) -> Test:\n        return new Test(x, y)\nsay §{:{1, 2}}", "say Test(x=1, y=2)")
		assertCommands("enum:\n    A,\n    B;\n    fun static operator literal(i: int) -> Test?:\n        return Test.byOrdinal(i)\nsay §{:{1} == Test.B}", "say true")
	}

	@Test
	fun `フィールドの初期値と、型を省略した static 変数で使う`() = assertCommands(
		"""
			class:
			    val x = :{1, 2}
			    val static ORIGIN = :{3, 4}
			    fun static operator literal(a: int, b: int) -> string:
			        return "§{a}/§{b}"
			say §{new Test().x} §{Test.ORIGIN}
		""",
		"say 1/2 3/4",
	)

	@Test
	fun `中で代入した変数の、null の確認の結果を使わない`() {
		fun source(value: String) = """
			class:
			    fun f():
			        pass
			    fun static operator literal(a: bool) -> int:
			        return 1
			fun g(b: Test?):
			    var a = b
			    if a != null:
			        while true:
			            § a.f()
			            § :{$value}
		"""
		assertErrors(source("a == null"))
		assertErrors(source("(a = null) == null"), error(10, ErrorKind.NULLABLE_VALUE, "Test?"))
	}

	@Test
	fun `使えない場所と形の literal の定義を、使った場所にエラーを追加せずに報告する`() {
		val invalid = error(2, ErrorKind.INVALID_LITERAL)
		val headers = listOf(
			"fun operator literal(a: int) -> Test:", "fun static operator literal(a: int):", "fun static operator literal(a: int) -> int, int:",
			"fun operator string.literal(a: int) -> int:", "fun static operator string.literal(a: int) -> int:",
		)
		for (header in headers) assertErrors("class:\n    $header\n        throw new Exception(\"a\")\n§ :{1}", invalid)
		for (header in listOf("fun operator literal(a: int) -> int:", "fun static operator literal(a: int) -> int:", "fun operator string.literal(a: int) -> int:")) {
			assertErrors("§ :{1}\n$header\n    return 1", invalid)
		}
		for (header in listOf("fun static operator literal(a: int) -> int", "fun operator literal(a: int) -> int", "fun static operator string.literal(a: int) -> int")) {
			assertErrors("interface:\n    $header\n§ :{1}", invalid)
		}
		// ほかのファイルで使っても、エラーを追加しない。
		assertFileErrors(
			"User" to "§ :{1}", "Test" to "pass\nfun operator literal(a: int) -> int:\n    return 1",
			expected = listOf(invalid),
		)
	}

	@Test
	fun `読み取れない literal の定義があれば、使った場所のエラーを追加しない`() {
		assertErrors("class:\n    fun static operator literal(a: Missing) -> int:\n        return 1\n§ :{1}", error(2, ErrorKind.UNKNOWN_CLASS, "Missing"))
		assertErrors("class:\n    fun static operator literal(a int) -> int:\n        return 1\n§ :{1}", error(2, ErrorKind.UNEXPECTED_TOKEN, "int"))
	}

	@Test
	fun `引数の型がすべて同じ literal をエラーにする`() = assertErrors(
		"""
			class:
			    fun static operator literal(a: int) -> int:
			        return 1
			    fun static operator literal(b: int) -> string:
			        return ""
			§ :{"a"}
		""",
		error(4, ErrorKind.DUPLICATE_FUNCTION, "literal"),
	)

	@Test
	fun `operator の無い literal は、普通の関数として扱う`() {
		assertCommands("fun literal(a: int) -> int:\n    return a\nclass:\n    fun literal() -> int:\n        return 2\nsay §{literal(1)} §{new Test().literal()}", "say 1 2")
		assertErrors("class:\n    fun static literal(a: int) -> int:\n        return a\n§ :{1}", error(4, ErrorKind.UNKNOWN_FUNCTION, "literal"))
		// 修飾子ではない。
		assertErrors("fun literal f():\n    pass", error(1, ErrorKind.UNEXPECTED_TOKEN, "f"))
	}

	@Test
	fun `渡せる literal が無い使い方をエラーにする`() {
		assertErrors("§ :{}\n§ :{1, missing}", error(1, ErrorKind.UNKNOWN_FUNCTION, "literal"), error(2, ErrorKind.UNKNOWN_FUNCTION, "literal"), error(2, ErrorKind.UNKNOWN_VARIABLE, "missing"))
		val one = "class:\n    fun static operator literal(a: int) -> int:\n        return a\n"
		assertErrors(
			"$one§ :{}\n§ :{\n    1, 2}\n§ :{\"a\"}\n§ :{missing}",
			error(4, ErrorKind.MISSING_ARGUMENT, "literal", "a"),
			error(6, ErrorKind.TOO_MANY_ARGUMENTS, "literal", "1", "2"),
			error(7, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error(8, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		)
		assertErrors(
			"$one    fun static operator literal(a: bool) -> int:\n        return 1\n§ :{\"a\"}\n§ :{missing}",
			error(6, ErrorKind.NO_MATCHING_FUNCTION, "literal", "string", "literal(a: int) -> int, literal(a: bool) -> int"),
			error(7, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		)
	}

	@Test
	fun `定数の値には使えない`() = assertErrors(
		"class:\n    const A = :{1}\n    fun static operator literal(a: int) -> int:\n        return a\nconst B = :{1}",
		error(2, ErrorKind.NOT_CONSTANT), error(5, ErrorKind.NOT_CONSTANT),
	)

	@Test
	fun `リテラルの構文の間違いをエラーにする`() {
		val literals = mapOf(
			":{1, }" to error(1, ErrorKind.UNEXPECTED_TOKEN, "}"), ":{, 1}" to error(1, ErrorKind.UNEXPECTED_TOKEN, ","),
			":{1 2}" to error(1, ErrorKind.UNEXPECTED_TOKEN, "2"), ":{1)" to error(1, ErrorKind.UNCLOSED_BRACKET, "{"),
			":{1" to error(1, ErrorKind.UNCLOSED_BRACKET, "{"), ":[1]" to error(1, ErrorKind.UNEXPECTED_TOKEN, ":"),
			":{at x}" to error(1, ErrorKind.UNEXPECTED_TOKEN, "x"), ":{1} = 2" to error(1, ErrorKind.INVALID_ASSIGNMENT_TARGET, "="),
		)
		for ((literal, expected) in literals) assertErrors("§ $literal", expected)
	}

	@Test
	fun `クラス名だけで使えるクラスの literal を、4 種類の取り込みで使う`() {
		val library = libraryWith(SourceFile("lmc.lang.Texts", "Texts.lmc", library("lmc.lang", "a: string, b: string, c: string, d: string", "standard").withDollars()))
		val kit = load(
			"p.User" to """
				package p
				import a.Named
				import b.*
				say §{:{"x"}} §{:{"x", "x"}} §{:{"x", "x", "x"}} §{:{"x", "x", "x", "x"}} §{:{}}
				class:
				    fun static operator literal() -> string:
				        return "own"
			""",
			"a.Named" to library("a", "a: string", "named"),
			"b.Star" to library("b", "a: string, b: string", "star"),
			"p.Same" to library("p", "a: string, b: string, c: string", "same"),
			kit = ScriptTestKit(library = library),
		)
		kit.vm.invokeStatic("p.User", "main()I")
		assertEquals(listOf("say named star same standard own"), kit.commands)
	}

	@Test
	fun `クラス名だけで使えないクラスの literal を、候補に含めない`() {
		assertFileErrors(
			"User" to "import a.Named\n§ :{}\n§ :{\"x\"}",
			"a.Named" to library("a", "a: string", "named"), "a.Other" to library("a", "", "other"),
			expected = listOf(fileError("User", 2, ErrorKind.MISSING_ARGUMENT, "literal", "a")),
		)
		// `a.Lib` と `b.Lib` は、名前が重なるので、どちらも使えない。
		assertFileErrors(
			"User" to "import a.*\nimport b.*\n§ :{}",
			"a.Lib" to library("a", "", "a"), "b.Lib" to library("b", "", "b"),
			expected = listOf(fileError("User", 3, ErrorKind.UNKNOWN_FUNCTION, "literal")),
		)
		assertRuns(
			"User" to "import a.Lib\nimport b.*\nsay §{:{}}",
			"Lib" to library("", "", "same"), "a.Lib" to library("a", "", "named"), "b.Lib" to library("b", "", "star"),
			expected = listOf("say named"),
		)
	}

	@Test
	fun `アクセス修飾子で使えない literal を、候補から除く`() {
		val lib = "a.Lib" to """
			package a
			class open:
			    fun static private operator literal(a: int) -> string:
			        return "private"
			    fun static operator literal(a: double) -> string:
			        return "public " + :{1}
			    fun static protected operator literal(a: string) -> string:
			        return "protected"
		"""
		assertRuns(
			"User" to "import a.Lib\nsay §{:{1}} §{new Child().text()}",
			"Child" to "import a.Lib\nclass:\n    L extends Lib\n    fun text() -> string:\n        return :{\"x\"}",
			lib,
			expected = listOf("say public private protected"),
		)
		assertFileErrors(
			"User" to "import a.*\n§ :{1}",
			"a.Lib" to "package a\nclass:\n    fun static private operator literal(a: int) -> int:\n        return a",
			expected = listOf(fileError("User", 2, ErrorKind.INACCESSIBLE_MEMBER, "literal", "private")),
		)
	}

	@Test
	fun `2 つのクラスの literal の重なりを、使ったときだけ報告する`() {
		val files = arrayOf(
			"A" to "class:\n    fun static operator literal(a: int) -> string:\n        return \"a\"\n    fun static operator literal(a: Animal) -> string:\n        return \"animal\"",
			"B" to "class:\n    fun static operator literal(b: int) -> string:\n        return \"b\"\n    fun static operator literal(a: Dog) -> string:\n        return \"dog\"",
			"Animal" to "class open:\n    pass",
			"Dog" to "class:\n    L extends Animal",
		)
		assertRuns("User" to "say §{:{new Dog()}} §{:{new Animal()}}", *files, expected = listOf("say dog animal"))
		assertErrors(
			"§ :{1}\n§ :{new Dog()}",
			error(1, ErrorKind.AMBIGUOUS_FUNCTION, "literal", "A.literal(a: int) -> string, B.literal(b: int) -> string"),
			others = files,
		)
	}

	@Test
	fun `共通側からは、ワールド側の literal を候補にしない`() {
		val kit = ScriptTestKit()
		val errors = kit.compile(
			kit.project("lmc/p", "A" to "§ :{}"),
			kit.project("world/w", "World" to library("", "", "world"), "B" to "§ :{}"),
		)
		assertEquals(
			mapOf("lmc/p" to listOf(CompileError("lmc/p/A.lmc", 1, ErrorKind.UNKNOWN_FUNCTION, listOf("literal"))), "world/w" to emptyList()),
			errors,
		)
	}

	@Test
	fun `間違いのあるプロジェクトの literal を使ったファイルを止める`() {
		for (broken in listOf("package a\n§ missing" to true, "package a\nclass:\n    fun static operator literal(a: int -> int:\n        return 1" to false)) {
			val (source, hasLibrary) = broken
			val kit = ScriptTestKit()
			val files = listOfNotNull("a.Broken" to source, ("a.Lib" to library("a", "", "a")).takeIf { hasLibrary })
			val errors = kit.compile(
				kit.project("lmc/broken", *files.toTypedArray()),
				kit.project("lmc/user", "User" to "import a.*\nsay a\nsay §{:{}}"),
				kit.project("lmc/good", "Good" to "import a.*\nsay a"),
			)
			val cause = if (hasLibrary) "a.Lib" else "a.Broken"
			assertEquals(listOf(CompileError("lmc/user/User.lmc", 3, ErrorKind.PROJECT_STOPPED, listOf(cause, "lmc/broken"))), errors["lmc/user"])
			assertEquals(emptyList(), errors["lmc/good"])
		}
	}

	@Test
	fun `literal の中の例外を、書かれているファイルの行で報告する`() {
		val kit = load("User" to "§ :{0}", "Lib" to "class:\n    fun static operator literal(a: int) -> int:\n        return 1 / a")
		val exception = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic("User", "main()I") }
		assertEquals(ScriptError("ArithmeticException", "division by zero", "lmc/p/Lib.lmc", 3), kit.compiler.describe(exception))
	}

	/** パッケージ [packageName] に置く、[label] を返す、引数が [parameters] の `literal` を持つクラス。 */
	private fun library(packageName: String, parameters: String, label: String): String {
		val header = if (packageName.isEmpty()) "" else "package $packageName\n"
		return "${header}class:\n    fun static operator literal($parameters) -> string:\n        return \"$label\""
	}
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test

class OperatorFunctionTest : ClassTestKit() {
	/** `operator` を付けられる関数の、名前と引数と戻り値の型。 */
	private val operatorFunctions =
		listOf("plus", "minus", "mul", "div", "rem", "pow", "or", "and", "xor", "shl", "shr", "ushr", "rangeTo", "rangeUntil").map { "$it(b: int) -> string" } +
			listOf("plusUnary", "minusUnary", "inv", "length", "inc", "dec").map { "$it() -> string" } +
			listOf("plus", "minus", "mul", "div", "rem", "pow", "or", "and", "xor", "shl", "shr", "ushr").flatMap {
				listOf("${it}Assign(b: int)", "${it}Assign(b: string) -> string")
			} +
			listOf(
				"compareTo(b: int) -> int", "contains(a: int) -> bool",
				"get(i: int) -> string", "get(i: int, j: int) -> string", "set(i: int, v: int)", "set(i: int, j: int, v: string) -> string",
				"invoke()", "invoke(a: int) -> string", "invoke(a: string) -> int, int",
			)

	private val values = mapOf("string" to "\"a\"", "int" to "1", "bool" to "true")

	/** [signature] の関数の、実行されたことが分かる本体。 */
	private fun createBody(signature: String, indent: String): String {
		val returnTypes = signature.substringAfter("-> ", "").split(", ").filter { it.isNotEmpty() }
		return "$indent    say $signature\n" + if (returnTypes.isEmpty()) "" else "$indent    return ${returnTypes.joinToString { values.getValue(it) }}\n"
	}

	/** [receiver] の関数 [signature] を、名前で呼び出す行。 */
	private fun createCall(receiver: String, signature: String): String {
		val types = Regex(": (\\w+)").findAll(signature.substringBefore(" ->")).map { values.getValue(it.groupValues[1]) }
		return "§ $receiver.${signature.substringBefore('(')}(${types.joinToString()})\n"
	}

	@Test
	fun `すべての operator 関数を、メソッド、インターフェースの関数、拡張関数で定義し、名前で呼び出す`() {
		val expected = operatorFunctions.map { "say $it" }.toTypedArray()
		val methods = operatorFunctions.joinToString("", "class:\n") { "    fun operator $it:\n" + createBody(it, "    ") }
		assertCommands("val t = new Test()\n" + operatorFunctions.joinToString("") { createCall("t", it) } + methods, *expected)

		val implementations = operatorFunctions.joinToString("", "class:\n    L I\n") { "    fun override operator $it:\n" + createBody(it, "    ") }
		assertCommands(
			"val t: I = new Test()\n" + operatorFunctions.joinToString("") { createCall("t", it) } + implementations, *expected,
			others = arrayOf("I" to operatorFunctions.joinToString("\n", "interface:\n") { "    fun operator $it" }),
		)

		val calls = operatorFunctions.joinToString("") { createCall("\"a\"", it) }
		assertCommands(operatorFunctions.joinToString("") { "fun operator string.$it:\n" + createBody(it, "") } + calls, *expected)
		assertCommands(
			calls + operatorFunctions.joinToString("", "class:\n") { "    fun operator string.$it:\n" + createBody(it, "    ") }, *expected,
		)
	}

	@Test
	fun `operator を付けられない名前を、エラーにする`() {
		for (name in listOf("not", "andAnd", "same", "elvis", "add", "plusassign", "hash")) {
			assertErrors("interface:\n    fun operator $name() -> int", error(2, ErrorKind.UNKNOWN_OPERATOR_FUNCTION, name))
			assertErrors("fun operator int.$name() -> int:\n    return 1\n§ 1.$name()", error(1, ErrorKind.UNKNOWN_OPERATOR_FUNCTION, name))
		}
	}

	@Test
	fun `operator 関数の引数と戻り値が条件に合わなければ、エラーにする`() {
		val headers = mapOf(
			"plus(b: B) -> C" to listOf("plus() -> int", "plus(a: int, b: int = 1) -> int", "plus(a: int)", "plus(a: int) -> int, int"),
			"ushr(b: B) -> C" to listOf("ushr() -> int"),
			"rangeUntil(b: B) -> C" to listOf("rangeUntil(a: int)"),
			"minusUnary() -> B" to listOf("minusUnary(a: int) -> int", "minusUnary()", "minusUnary() -> int, int"),
			"length() -> B" to listOf("length()"),
			"compareTo(b: B) -> int" to listOf("compareTo(a: Test) -> long", "compareTo() -> int", "compareTo(a: Test)"),
			"contains(a: A) -> bool" to listOf("contains(a: int) -> int", "contains() -> bool"),
			"plusAssign(b: B)" to listOf("plusAssign()", "plusAssign(a: int, b: int)", "plusAssign(a: int) -> int, int"),
			"inc() -> B" to listOf("inc(a: int) -> int", "inc()"),
			"get(i: I, ...) -> V" to listOf("get() -> int", "get(i: int)", "get(i: int) -> int, int"),
			"set(i: I, ..., v: V)" to listOf(
				"set()", "set(v: int)", "set(i: int, v: int) -> int, int", "set(i: int, v: int) -> string", "set(i: int, v: float) -> int",
				"set(i: int, v: Test) -> Test?", "set(i: int, v: Test) -> Object",
			),
		)
		for ((signature, functions) in headers) {
			for (function in functions) {
				val expected = error(2, ErrorKind.INVALID_OPERATOR_SIGNATURE, signature.substringBefore('('), signature)
				assertErrors("interface:\n    fun operator $function", expected)
			}
		}
		assertCommands("say a\nclass:\n    pass", "say a", others = arrayOf(
			"I" to "interface:\n    fun operator set(i: int, v: I?) -> I\n    fun operator set(i: int, v: Object) -> I\n    fun operator set(i: int, v: I) -> I",
		))
		// 型の間違いだけを報告する。
		assertErrors("interface:\n    fun operator compareTo(a: Test) -> Missing", error(2, ErrorKind.UNKNOWN_CLASS, "Missing"))
	}

	@Test
	fun `条件に合わない operator 関数を呼び出しても、エラーを追加しない`() = assertErrors(
		"""
			fun operator string.minus() -> int:
			    return 1
			val t = new Test()
			§ t.plus(1)
			§ "a".minus(1)
			class:
			    fun operator plus() -> int:
			        return 1
		""",
		error(1, ErrorKind.INVALID_OPERATOR_SIGNATURE, "minus", "minus(b: B) -> C"),
		error(7, ErrorKind.INVALID_OPERATOR_SIGNATURE, "plus", "plus(b: B) -> C"),
	)

	@Test
	fun `operator の付いた equals は、Object の equals の上書きだけにする`() {
		val invalid = ErrorKind.INVALID_EQUALS_OPERATOR
		assertErrors("class:\n    fun operator equals(other: Test) -> bool:\n        return true", error(2, invalid))
		assertErrors("interface:\n    fun operator equals(other: Test) -> bool", error(2, invalid))
		assertErrors("fun operator string.equals(other: int) -> bool:\n    return true", error(1, invalid))
		assertErrors(
			"class:\n    L extends Exception\n    constructor():\n        § super(\"\")\n    fun operator equals(other: Test) -> bool:\n        return true",
			error(5, invalid),
		)
		assertCommands(
			"say §{new Test() == new Test()}\nclass:\n    L I\n    fun override operator equals(other: Object) -> bool:\n        return true", "say true",
			others = arrayOf("I" to "interface:\n    fun operator equals(other: Object) -> bool"),
		)
	}

	@Test
	fun `operator を書けない場所をエラーにする`() {
		val static = ErrorKind.MISPLACED_MODIFIER
		assertErrors("class:\n    fun static operator plus(a: int) -> int:\n        return a\n§ Test.plus(1)", error(2, static, "static", "fun"))
		assertErrors("interface:\n    fun static operator plus(a: int) -> int", error(2, static, "static", "fun"))
		assertErrors("interface:\n    fun static operator equals(other: Object) -> bool", error(2, static, "static", "fun"))
		assertErrors("fun static operator string.plus(a: int) -> int:\n    return a", error(1, static, "static", "fun"))
		assertErrors("fun operator plus(a: int) -> int:\n    return a\n§ plus(1)", error(1, static, "operator", "fun"))
		assertErrors("class:\n    var operator x = 1", error(2, static, "operator", "var"))
	}

	@Test
	fun `上書きの元に operator があれば、上書きする側にも必要とする`() = assertFileErrors(
		"I" to "interface:\n    fun operator plus(a: int) -> int\n    fun minus(a: int) -> int",
		"A" to "class open:\n    fun open operator mul(a: int) -> int:\n        return a",
		"B" to """
			class:
			    L extends A I
			    fun override plus(a: int) -> int:
			        return a
			    fun override operator minus(a: int) -> int:
			        return a
			    fun override mul(a: int) -> int:
			        return a
		""",
		expected = listOf(
			fileError("B", 3, ErrorKind.MISSING_MODIFIER, "operator", "plus"),
			fileError("B", 7, ErrorKind.MISSING_MODIFIER, "operator", "mul"),
		),
	)

	/** `x` に数値を持ち、[functions] を足した `Test`。 */
	private fun createClass(functions: String) =
		"\nclass:\n    val x: int\n    constructor(x: int):\n        § this.x = x\n" + functions.trimIndent().prependIndent("    ")

	/** 計算の演算子と、対応する関数の名前。 */
	private val arithmeticOperators = mapOf(
		"+" to "plus", "-" to "minus", "*" to "mul", "/" to "div", "%" to "rem", "**" to "pow", "|" to "or", "&" to "and", "^" to "xor",
		"<<" to "shl", ">>" to "shr", ">>>" to "ushr",
	)

	@Test
	fun `計算と比較の演算子で、メソッドを呼び出す`() {
		for ((operator, name) in arithmeticOperators) {
			assertCommands(
				"val a = new Test(1)\nval b = new Test(2)\nsay §{a $operator b} §{a $operator 0.1} §{a $operator \"b\"}" + createClass(
					"""
						fun operator $name(other: Test) -> string:
						    return "$name §x §{other.x}"
						fun operator $name(other: double) -> string:
						    return "§other"
						fun operator $name(other: string) -> string:
						    return "§x§other"
					""",
				),
				"say $name 1 2 0.1 1b",
			)
		}
		assertCommands(
			"val a = new Test(1)\nsay §{+a} §{-a} §{~a} §{-a ** 2} §{-(a)} §{- a + 1}" + createClass(
				"""
					fun operator plusUnary() -> string:
					    return "+§x"
					fun operator minusUnary() -> int:
					    return -x
					fun operator inv() -> string:
					    return "~§x"
					fun operator pow(n: int) -> int:
					    return x + 100
				""",
			),
			"say +1 -1 ~1 -101 -1 0",
		)
		val comparisons = listOf("a < b", "a <= b", "a > b", "a >= b", "a < a", "a <= a", "a > a", "a >= a", "a < 1", "!(a < b)")
		assertCommands(
			"val a = new Test(1)\nval b = new Test(3)\nsay ${comparisons.joinToString(" ") { "§{$it}" }}\nif a < b && b > a:\n    say if" + createClass(
				"""
					fun operator compareTo(other: Test) -> int:
					    return x - other.x
					fun operator compareTo(other: int) -> int:
					    return x - other
				""",
			),
			"say true true false false false true false true false false", "say if",
		)
	}

	@Test
	fun `計算と比較の演算子で、拡張関数を呼び出す`() {
		for ((operator, name) in arithmeticOperators) {
			assertCommands(
				"""
					fun operator Test.$name(k: double) -> string:
					    return "§{this.x} §k"
					fun operator double.$name(v: Test) -> string:
					    return "§{this} §{v.x}"
					fun operator string.$name(n: long) -> string:
					    return "§{this}§n"
					val v = new Test(3)
					val f = 2.5
					say §{0.1 $operator v} §{(-0.1) $operator v} §{1 $operator v} §{f $operator v} §{v $operator 0.1} §{v $operator 2} §{"a" $operator 5l}
				""".trimIndent() + createClass("pass"),
				"say 0.1 3 -0.1 3 1.0 3 2.5 3 3 0.1 3 2.0 a5",
			)
		}
		assertCommands(
			"""
				fun operator string.minusUnary() -> string:
				    return "-§{this}"
				fun operator bool.plusUnary() -> string:
				    return "+§{this}"
				fun operator double.inv() -> double:
				    return 1.0d / this
				fun operator string.compareTo(other: string) -> int:
				    return this == other ? 0 : 1
				fun operator double.compareTo(other: string) -> int:
				    return this == 0.1d ? 5 : -5
				say §{-"a"} §{+true} §{~0.1} §{~-0.1} §{"a" < "b"} §{"a" <= "a"} §{0.1 > "a"}
			""",
			"say -a +true 10.0 -10.0 false true true",
		)
	}

	@Test
	fun `演算子の左側、右側の順に 1 回ずつ計算してから、関数を呼び出す`() = assertCommands(
		"""
			fun log(x: int) -> Test:
			    say log §x
			    return new Test(x)
			fun operator Test.div(other: Test) -> int:
			    say extension
			    return this.x / other.x
			val a = log(1) - log(2) * log(3)
			val b = log(6) / log(2)
			val c = log(1) < log(2)
			say §{a.x} §b §c
		""".trimIndent() + createClass(
			"""
				fun operator minus(other: Test) -> Test:
				    say minus
				    return new Test(x - other.x)
				fun operator mul(other: Test) -> Test:
				    say mul
				    return new Test(x * other.x)
				fun operator compareTo(other: Test) -> int:
				    say compare
				    return x - other.x
			""",
		),
		"say log 1", "say log 2", "say log 3", "say mul", "say minus", "say log 6", "say log 2", "say extension",
		"say log 1", "say log 2", "say compare", "say -5 3 true",
	)

	@Test
	fun `演算子でも、引数を渡せるメソッドを優先し、コンパイル時の型と引数の型で選ぶ`() = assertCommands(
		"""
			fun operator Object.plus(other: string) -> string:
			    return "Object"
			fun operator Base.plus(other: string) -> string:
			    return "extension"
			fun operator Base.plus(other: int) -> string:
			    return "unused"
			val a: Base = new Child()
			val b: Object = a
			val c: I = a
			say §{a + 1} §{a + "a"} §{b + "a"} §{c * 2} §{a + (a == b ? 1 : 2)} §{a + 0.1}
		""",
		"say Child 1 extension Object 2 Child 1 double 0.1",
		others = arrayOf(
			"I" to "interface:\n    fun operator mul(k: int) -> int",
			"Base" to """
				class open:
				    L I
				    fun open operator plus(other: int) -> string:
				        return "Base"
				    fun operator plus(other: double) -> string:
				        return "double §other"
				    fun override operator mul(k: int) -> int:
				        return k
			""",
			"Child" to """
				class:
				    L extends Base
				    fun override operator plus(other: int) -> string:
				        return "Child §other"
			""",
		),
	)

	@Test
	fun `プリミティブ型の計算と等しさの比較は、operator 関数で変えられない`() = assertCommands(
		"""
			fun operator int.plus(b: int) -> int:
			    return 100
			fun operator int.minusUnary() -> int:
			    return 100
			fun operator int.compareTo(b: int) -> int:
			    return 0
			fun operator string.plus(b: string) -> string:
			    return "x"
			val a = 1
			val b = 2
			say §{a + b} §{-a} §{a < b} §{"a" + "b"} §{a.plus(b)} §{new Test(1) == new Test(1)} §{a + 0.5}
		""".trimIndent() + createClass("fun operator compareTo(other: Test) -> int:\n    return 0"),
		"say 3 -1 true ab 100 false 1.5",
	)

	@Test
	fun `使えない演算子を、エラーにする`() = assertErrors(
		"""
			fun operator string.minus(a: int) -> int:
			    return a
			val t = new Test(1)
			val n: Test? = t.find()
			§ t + 1
			§ t - 1
			§ t * "a"
			§ t / "a"
			§ -t
			§ ~t
			§ +t
			§ n - 1
			§ n * 1
			§ n + 1
			§ -n
			§ 1 - t
			§ "a" - "b"
			§ t < 1
			§ t > "a"
			§ null * 1
			§ n < t
			§ missing + t
			§ t + missing
			var v = t
			§ v *= 1
		""".trimIndent() + createClass(
			"""
				fun minus(a: int) -> int:
				    return a
				fun operator mul(a: int) -> int:
				    return a
				fun operator div(a: int) -> int:
				    return a
				fun operator div(a: Test) -> int:
				    return 1
				fun inv() -> int:
				    return 1
				fun operator plusUnary() -> Missing:
				    return 1
				fun operator minusUnary() -> int:
				    return 1
				fun compareTo(a: int) -> int:
				    return a
				fun find() -> Test?:
				    return null
			""",
		),
		error(5, ErrorKind.INVALID_OPERANDS, "+", "Test", "int"),
		error(6, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "minus"),
		error(7, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(8, ErrorKind.NO_MATCHING_FUNCTION, "div", "string", "div(a: int) -> int, div(a: Test) -> int"),
		error(10, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "inv"),
		error(12, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "minus"),
		error(13, ErrorKind.NULLABLE_VALUE, "Test?"),
		error(14, ErrorKind.INVALID_OPERANDS, "+", "Test?", "int"),
		error(15, ErrorKind.NULLABLE_VALUE, "Test?"),
		error(16, ErrorKind.INVALID_OPERANDS, "-", "int", "Test"),
		error(17, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(18, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "compareTo"),
		error(19, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "compareTo"),
		error(20, ErrorKind.INVALID_OPERANDS, "*", "null", "int"),
		error(21, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "compareTo"),
		error(22, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		error(23, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		// 代入を伴う演算子には、まだ対応していない。
		error(25, ErrorKind.INVALID_OPERANDS, "*", "Test", "int"),
		error(40, ErrorKind.UNKNOWN_CLASS, "Missing"),
	)

	@Test
	fun `使えない場所にある operator 関数と、間違いのあるクラスの値の計算を調べる`() = assertErrors(
		"""
			§ new A() + 1
			§ new A() < 1
			§ new A() - 1
			§ 1 in new A()
			§ new B() + 1
			§ -new B()
			§ 1 in new B()
		""",
		error(1, ErrorKind.INACCESSIBLE_MEMBER, "plus", "private"),
		error(3, ErrorKind.INVALID_OPERANDS, "-", "A", "int"),
		error(4, ErrorKind.INVALID_OPERANDS, "in", "int", "A"),
		fileError("B", 2, ErrorKind.UNKNOWN_CLASS, "Missing"),
		others = arrayOf(
			"A" to "class:\n    fun private operator plus(a: int) -> int:\n        return a\n    fun operator compareTo(a: int) -> int:\n        return a",
			"B" to "class:\n    L extends Missing",
		),
	)

	@Test
	fun `1 つに決まらない operator 関数を、使った場所でエラーにする`() = assertErrors(
		"""
			fun operator Test.plus(a: Object) -> int:
			    return 1
			fun operator Object.plus(a: Test) -> int:
			    return 1
			val t = new Test(1)
			§ t + t
		""".trimIndent() + createClass("pass"),
		error(6, ErrorKind.AMBIGUOUS_FUNCTION, "plus", "Test.plus(a: lmc.lang.Object) -> int, lmc.lang.Object.plus(a: Test) -> int"),
	)

	@Test
	fun `ほかのクラスの operator の拡張関数を使い、間違いがあればエラーを追加しない`() {
		assertCommands(
			"say §{\"a\" * 3}", "say aaa",
			others = arrayOf("Texts" to "class:\n    fun operator string.mul(n: int) -> string:\n        return n == 1 ? this : this + this * (n - 1)"),
		)
		assertErrors(
			"§ \"a\" * 3\n§ -\"a\"\n§ \"a\" - 1",
			error(2, ErrorKind.INVALID_OPERAND, "-", "string"),
			error(3, ErrorKind.INVALID_OPERANDS, "-", "string", "int"),
			fileError("Texts", 2, ErrorKind.UNKNOWN_CLASS, "Missing"),
			others = arrayOf("Texts" to "class:\n    fun operator string.mul(n: Missing) -> string:\n        return this"),
		)
	}

	/** 整数の範囲を表すクラスと、それを作る拡張関数。 */
	private val rangeClasses = arrayOf(
		"Range" to """
			class:
			    val first: int
			    val last: int
			    constructor(first: int, last: int):
			        § this.first = first
			        § this.last = last
			    fun operator contains(x: int) -> bool:
			        return first <= x && x <= last
			    fun operator length() -> int:
			        return last - first + 1
			    fun override toString() -> string:
			        return "§first..§last"
		""",
		"Ranges" to """
			class:
			    fun operator int.rangeTo(last: int) -> Range:
			        return new Range(this, last)
			    fun operator int.rangeUntil(end: int) -> Range:
			        return new Range(this, end - 1)
		""",
	)

	@Test
	fun `範囲を作り、値が含まれるかを調べて、長さを求める`() = assertCommands(
		"""
			val n = 5
			val r = 1..3
			say §{1..2} §{1 ..< n} §{n - 1..n * 2} §{r.first}
			say §{3 in r} §{4 in r} §{3 !in r} §{4 !in r} §{n in 1..5} §{n !in 1..<5} §{n in 0..n - 1} §{n - 1 in 0..n - 1}
			say §{#r} §{#r ** 2} §{-#r} §{#(1..n) * 2} §{# r + 1} §{#r in 1..3} §{r.length()}
			if n in 1..9 && !(n in r) && n !in 6..9 || false:
			    say yes
			val m: Range? = null
			say §{m ?: 1..2} §{(m ?: r) == r} §{1 | 2..3 | 4}
			say §{1 in r == true} §{n in r ? 1 : 2} §{(n) in r} §{(n) !in r}
			val a = #r + #r
			val b = (
			    # コメント
			    1 + #r)
			# say §a
			say §a §b
		""",
		"say 1..2 1..4 4..10 1", "say true false false true true true false true", "say 3 9 -3 10 4 true 3", "say yes",
		"say 1..2 true 3..7", "say true 2 false true", "say 6 4",
		others = rangeClasses,
	)

	@Test
	fun `前置詞の後と infix 関数の式で、範囲と含まれるかの演算子を使う`() = assertCommands(
		"""
			fun f([at] a: bool = false, b: bool = false) -> string:
			    return "§a:§b"
			fun g([at] a: int = 0, b: int = 0) -> string:
			    return "§a:§b"
			fun infix int.to(last: int) -> Range:
			    return new Range(this, last)
			val at = 2
			val r = 1..3
			say §{f(at 1 in r)} §{f(at in r)} §{f(at at in r)} §{f(at 5 !in r)} §{f(at at !in r)} §{3 in 1 to 4} §{5 !in 1 to #r} §{g(at #r)} §{g(#r)} §{g(at #r + at)}
		""",
		"say true:false true:false true:false true:false false:false true true 3:0 3:0 5:0",
		others = rangeClasses,
	)

	@Test
	fun `in の左側、右側の順に 1 回ずつ計算してから、右側の関数を呼び出す`() = assertCommands(
		"""
			fun log(x: int) -> int:
			    say log §x
			    return x
			fun logTest(x: int) -> Test:
			    say Test §x
			    return new Test(x)
			val a = log(1) in logTest(2)
			val b = log(2) !in logTest(2)
			val c = (log(3) == 3 ? 3 : 4) in logTest(3)
			val d = 1 in logTest(1)
			val e = log(1) in log(1)..log(2)
			say §a §b §c §d §e
		""".trimIndent() + createClass("fun operator contains(a: double) -> bool:\n    say contains\n    return a == x"),
		"say log 1", "say Test 2", "say contains", "say log 2", "say Test 2", "say contains", "say log 3", "say Test 3", "say contains",
		"say Test 1", "say contains", "say log 1", "say log 1", "say log 2", "say false false true true true",
		others = rangeClasses,
	)

	@Test
	fun `長さ、範囲、含まれるかの演算子で、メソッドと拡張関数を選ぶ`() = assertCommands(
		"""
			fun operator string.length() -> int:
			    return 7
			fun operator string.contains(c: char) -> bool:
			    return c == 'a'
			fun operator string.contains(c: double) -> bool:
			    return c == 0.1d
			fun operator Test.rangeTo(other: string) -> string:
			    return "§{this.x} to §other"
			val t = new Test(3)
			say §{#"abc"} §{'a' in "b"} §{0.1 in "b"} §{0.2 !in "b"} §{t.."z"} §{t..t} §{t..<0.1} §{t in t} §{#t} §{t.contains(t)}
		""".trimIndent() + createClass(
			"""
				fun operator rangeTo(other: Test) -> int:
				    return x + other.x
				fun operator rangeUntil(other: double) -> double:
				    return other
				fun operator contains(other: Object) -> bool:
				    return this === other
				fun operator length() -> string:
				    return "length"
			""",
		),
		"say 7 true true true 3 to z 6 0.1 true length true",
	)

	@Test
	fun `長さ、範囲、含まれるかの演算子の間違いを、エラーにする`() {
		assertErrors(
			"""
				val t = new Test(1)
				val n: Test? = t.find()
				§ #t
				§ #n
				§ #1
				§ t..1
				§ 1..<t
				§ 1 in t
				§ 1 !in t
				§ 1 in n
				§ n in t
				§ "a" in t
				§ t in 1
				§ t !in 1
				§ t in null
				§ missing in t
				§ t in missing
			""".trimIndent() + createClass(
				"""
					fun operator length() -> int:
					    return 1
					fun rangeTo(a: int) -> int:
					    return a
					fun operator contains(a: int) -> bool:
					    return true
					fun find() -> Test?:
					    return null
				""",
			),
			error(4, ErrorKind.NULLABLE_VALUE, "Test?"),
			error(5, ErrorKind.INVALID_OPERAND, "#", "int"),
			error(6, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "rangeTo"),
			error(7, ErrorKind.INVALID_OPERANDS, "..<", "int", "Test"),
			error(10, ErrorKind.NULLABLE_VALUE, "Test?"),
			error(11, ErrorKind.TYPE_MISMATCH, "int", "Test?"),
			error(12, ErrorKind.TYPE_MISMATCH, "int", "string"),
			error(13, ErrorKind.INVALID_OPERANDS, "in", "Test", "int"),
			error(14, ErrorKind.INVALID_OPERANDS, "!in", "Test", "int"),
			error(15, ErrorKind.INVALID_OPERANDS, "in", "Test", "null"),
			error(16, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			error(17, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		)
		val sources = mapOf(
			"§ 1 in 2 in 3" to error(1, ErrorKind.CHAINED_COMPARISON, "in"),
			"§ 1 in 2 !in 3" to error(1, ErrorKind.CHAINED_COMPARISON, "!in"),
			"§ 1 < 2 in 3" to error(1, ErrorKind.CHAINED_COMPARISON, "in"),
			"§ 1 in 2 > 3" to error(1, ErrorKind.CHAINED_COMPARISON, ">"),
			"§ 1 in 2 is Test" to error(1, ErrorKind.CHAINED_COMPARISON, "is"),
			"§ 1.." to error(1, ErrorKind.UNEXPECTED_END),
			"§ 1.. <2" to error(1, ErrorKind.UNEXPECTED_TOKEN, "<"),
			"§ 1...2" to error(1, ErrorKind.UNEXPECTED_TOKEN, "."),
			"§ 1 ..= 2" to error(1, ErrorKind.UNEXPECTED_TOKEN, "="),
			"§ in 1" to error(1, ErrorKind.INVALID_NAME, "in"),
			"§ !in 1" to error(1, ErrorKind.INVALID_NAME, "in"),
			"§ 1 #" to error(1, ErrorKind.UNEXPECTED_TOKEN, "#"),
		)
		for ((source, expected) in sources) assertErrors(source, expected)
	}

	@Test
	fun `定数の値には、operator 関数を使えない`() = assertErrors(
		"fun operator string.mul(n: int) -> string:\n    return this\nconst A = \"a\" * 2", error(3, ErrorKind.NOT_CONSTANT),
	)

	@Test
	fun `まだ対応していない literal を、使った場所にエラーを追加せずに報告する`() {
		for (header in listOf("fun static operator literal(a: int) -> Test:", "fun operator literal() -> int:", "fun operator string.literal() -> int:")) {
			assertErrors("class:\n    $header\n        § 1 2", error(2, ErrorKind.UNSUPPORTED_SYNTAX, "literal"))
		}
	}
}

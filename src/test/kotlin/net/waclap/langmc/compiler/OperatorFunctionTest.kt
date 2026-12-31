// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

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
		error(25, ErrorKind.TYPE_MISMATCH, "Test", "int"),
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
			fun operator int.length() -> int:
			    return 8
			fun operator bool.length() -> int:
			    return 9
			fun operator string.contains(c: char) -> bool:
			    return c == 'a'
			fun operator string.contains(c: double) -> bool:
			    return c == 0.1d
			fun operator Test.rangeTo(other: string) -> string:
			    return "§{this.x} to §other"
			val t = new Test(3)
			say §{#"abc"} §{"abc".length()} §{#-1} §{(1).length()} §{#true} §{'a' in "b"} §{0.1 in "b"} §{0.2 !in "b"} §{t.."z"} §{t..t} §{t..<0.1} §{t in t} §{#t} §{t.contains(t)}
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
		"say 3 7 1 8 9 true true true 3 to z 6 0.1 true length true",
	)

	@Test
	fun `長さ、範囲、含まれるかの演算子の間違いを、エラーにする`() {
		assertErrors(
			"""
				val t = new Test(1)
				val n: Test? = t.find()
				§ #t
				§ #n
				§ #true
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
			error(5, ErrorKind.INVALID_OPERAND, "#", "bool"),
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
	fun `代入を伴う演算子で、代入せずに関数を実行する`() {
		for ((operator, name) in arithmeticOperators) {
			val body = """
				fun operator ${name}Assign(n: double):
				    say $name §{this.x} §n
				fun operator ${name}Assign(s: string) -> string:
				    return "§{this.x}§s"
				fun operator $name(n: int) -> Test:
				    say unused
				    return new Test(100)
			""".trimIndent()
			val main = "val a = new Test(1)\nvar b = a\n§ a $operator= 0.1\n§ b $operator= 2\nval c = b $operator= \"s\"\nsay §c §{a $operator= \"t\"} §{a === b}"
			assertCommands(main + createClass(body), "say $name 1 0.1", "say $name 1 2.0", "say 1s 1t true")
			val extensions = body.replace("operator ", "operator Test.") + "\n"
			assertCommands(extensions + main + createClass("pass"), "say $name 1 0.1", "say $name 1 2.0", "say 1s 1t true")
		}
	}

	@Test
	fun `代入を伴う関数を使えなければ、代入の無い演算子の結果を代入する`() {
		for ((operator, name) in arithmeticOperators) {
			assertCommands(
				"var a = new Test(1)\nval b = a\n§ a $operator= 2\nsay §{a.x} §{b.x} §{(a $operator= 3).x} §{a.x}" + createClass(
					"""
						fun operator $name(n: int) -> Test:
						    return new Test(x * 10 + n)
						fun operator ${name}Assign(s: string):
						    say unused
						fun ${name}Assign(n: int, m: int):
						    say unused
					""",
				),
				"say 12 1 123 123",
			)
		}
		assertCommands(
			"""
				fun operator string.mul(n: int) -> string:
				    return n == 1 ? this : this + this * (n - 1)
				fun operator double.plus(t: Test) -> double:
				    return this + t.x
				var s = "a"
				§ s *= 3
				var d = 0.1d
				§ d += new Test(2)
				var o: Object = new Test(1)
				§ o -= 1
				say §s §d §{((Test) o).x}
			""".trimIndent() + "\nfun operator Object.minus(n: int) -> Test:\n    return new Test(n + 5)" + createClass("pass"),
			"say aaa 2.1 6",
		)
	}

	@Test
	fun `プリミティブ型の計算として扱える代入では、関数を実行しない`() = assertCommands(
		"""
			fun operator int.plusAssign(n: int):
			    say unused
			fun operator int.plusAssign(t: Test):
			    say int §{this} §{t.x}
			fun operator string.plusAssign(s: string):
			    say unused
			fun operator int.inc() -> int:
			    return 100
			val v = 5
			var a = 1
			var s = "a"
			§ v += new Test(3)
			§ a += 1
			§ s += "b"
			§ a++
			say §a §s §{a++} §{--a}
		""".trimIndent() + createClass("pass"),
		"say int 5 3", "say 3 ab 3 3",
	)

	@Test
	fun `フィールドと static 変数の更新で、レシーバーを 1 回だけ計算する`() = assertCommands(
		"""
			fun box() -> Box:
			    say box
			    return Box.shared
			fun one() -> int:
			    say one
			    return 1
			§ box().list += one()
			§ box().value -= one()
			§ box().value++
			§ --box().value
			val a = box().value++
			val b = ++box().value
			val c = box().value -= 5
			say §{a.x} §{b.x} §{c.x} §{Box.shared.value.x}
			§ box().property -= 1
			val d = box().property++
			say §{d.x} §{Box.shared.property.x}
			§ Box.count -= 3
			§ Box.count++
			say §{Box.count.x} §{Box.count++.x} §{Box.count.x}
		""".trimIndent() + createClass(
			"""
				fun operator plusAssign(n: int):
				    say add §n
				fun operator minus(n: int) -> Test:
				    return new Test(x - n)
				fun operator inc() -> Test:
				    return new Test(x + 1)
				fun operator dec() -> Test:
				    return new Test(x - 1)
			""",
		),
		"say box", "say one", "say add 1", "say box", "say one", "say box", "say box", "say box", "say box", "say box", "say 9 11 6 6",
		"say box", "say get", "say set 19", "say box", "say get", "say set 20", "say get", "say 19 20", "say -2 -2 -1",
		others = arrayOf(
			"Box" to """
				class:
				    val static shared = new Box()
				    var static count = new Test(0)
				    val list = new Test(1)
				    var value = new Test(10)
				    var property = new Test(20)
				        get:
				            say get
				            return field
				        set(v):
				            say set §{v.x}
				            § field = v
			""",
		),
	)

	@Test
	fun `1 増やすか減らす演算子で、関数の戻り値を代入する`() = assertCommands(
		"""
			fun operator string.inc() -> string:
			    return this + "+"
			fun operator string.dec() -> string:
			    return this + "-"
			var a = new Test(1)
			val b = a
			§ a++
			say §{a.x} §{b.x}
			val c = a++
			val d = ++a
			val e = a--
			val f = --a
			say §{c.x} §{d.x} §{e.x} §{f.x} §{a.x} §{b.x}
			var s = "s"
			§ s++
			say §{s--} §{++s} §s
			var o: Object = a
			val g = o--
			say §{((Test) o).x} §{g === a}
		""".trimIndent() + "\nfun operator Object.dec() -> Test:\n    return new Test(50)" + createClass(
			"""
				fun operator inc() -> Test:
				    return new Test(x + 1)
				fun operator dec() -> Test:
				    return new Test(x - 1)
			""",
		),
		"say 2 1", "say 2 4 4 2 2 1", "say s+ s+-+ s+-+", "say 50 true",
	)

	@Test
	fun `引数とコンストラクターの中のフィールドも、代入しなければ更新できる`() = assertCommands(
		"""
			fun add(t: Test):
			    § t += 1
			§ add(new Test(3))
			class:
			    val x: int
			    val child: string
			    constructor(x: int):
			        § this.x = x
			        § child = "c"
			        § child += 2
			    fun operator plusAssign(n: int):
			        say §x §n
			    fun operator string.plusAssign(n: int):
			        say child §n
		""",
		"say child 2", "say 3 1",
	)

	/** `+=` に代入しない関数を、`-=` と `++` に代入する関数を使う、null を返すこともあるクラス。 */
	private val updatedClass = createClass(
		"""
			fun operator plusAssign(n: int):
			    say add §n
			fun operator minus(n: int) -> Test:
			    return new Test(x - n)
			fun operator inc() -> Test:
			    return new Test(x + 1)
			fun static find() -> Test?:
			    return new Test(1)
		""",
	)

	@Test
	fun `代入しない更新では、null の確認の結果を保つ`() {
		assertCommands(
			"""
				var a = Test.find()
				if a != null:
				    § a += 1
				    § a += a.x
				    say §{a.x}
				    val old = a++
				    say §{old.x}
				val b = Test.find()
				var i = 0
				if b != null:
				    while i < 2:
				        § b += i
				        say §{b.x}
				        § i++
				    try:
				        say try
				    finally:
				        § b += 5
				    say §{b.x}
			""".trimIndent() + updatedClass,
			"say add 1", "say add 1", "say 1", "say 1", "say add 0", "say 1", "say add 1", "say 1", "say try", "say add 5", "say 1",
		)
		assertErrors(
			"""
				var a = Test.find()
				if a != null:
				    § a -= 1
				    say §{a.x}
				var b = Test.find()
				if b != null:
				    § b++
				    say §{b.x}
				var c = Test.find()
				if c != null:
				    while true:
				        § c += 1
			""".trimIndent() + updatedClass,
			error(4, ErrorKind.NULLABLE_VALUE, "Test?"),
			error(8, ErrorKind.NULLABLE_VALUE, "Test?"),
			error(12, ErrorKind.NULLABLE_VALUE, "Test?"),
		)
	}

	@Test
	fun `代入を伴う演算子の間違いを、エラーにする`() = assertErrors(
		"""
			val a = new Test(1)
			var b = a
			val n = Test.find()
			§ a -= 1
			§ a++
			§ --a
			§ b *= 1
			§ b /= 1
			§ b %= 1
			§ b += "a"
			§ n += 1
			§ n -= 1
			§ n++
			val c = b += 1
			§ b--
			§ b |= 1
			§ b &= 1
			§ a -= "a"
			§ a += missing
			§ b -= missing
			fun f(t: Test):
			    § t -= 1
			    § t++
			§ a.x += 1
			§ b ^= 1
			§ a ^= new Test(2)
		""".trimIndent() + createClass(
			"""
				fun operator plusAssign(n: int):
				    say add §n
				fun operator minus(n: int) -> Test:
				    return this
				fun operator inc() -> Test:
				    return this
				fun operator mul(n: int) -> int:
				    return n
				fun div(n: int) -> Test:
				    return this
				fun remAssign(n: int):
				    pass
				fun operator dec() -> int:
				    return 1
				fun operator orAssign(o: Object):
				    pass
				fun operator orAssign(n: int):
				    pass
				fun operator xorAssign(a: Test):
				    pass
				fun operator xorAssign(a: string):
				    pass
				fun static find() -> Test?:
				    return null
			""",
		),
		error(4, ErrorKind.READ_ONLY_VARIABLE, "a"),
		error(5, ErrorKind.READ_ONLY_VARIABLE, "a"),
		error(6, ErrorKind.READ_ONLY_VARIABLE, "a"),
		error(6, ErrorKind.TYPE_MISMATCH, "Test", "int"),
		error(7, ErrorKind.TYPE_MISMATCH, "Test", "int"),
		error(8, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "div"),
		error(9, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "remAssign"),
		error(10, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(11, ErrorKind.NULLABLE_VALUE, "Test?"),
		error(12, ErrorKind.READ_ONLY_VARIABLE, "n"),
		error(12, ErrorKind.NULLABLE_VALUE, "Test?"),
		error(13, ErrorKind.READ_ONLY_VARIABLE, "n"),
		error(13, ErrorKind.NULLABLE_VALUE, "Test?"),
		error(14, ErrorKind.NO_RETURN_VALUE),
		error(15, ErrorKind.TYPE_MISMATCH, "Test", "int"),
		error(17, ErrorKind.INVALID_OPERANDS, "&", "Test", "int"),
		error(18, ErrorKind.READ_ONLY_VARIABLE, "a"),
		error(18, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(19, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		error(20, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		error(22, ErrorKind.PARAMETER_ASSIGNMENT, "t"),
		error(23, ErrorKind.PARAMETER_ASSIGNMENT, "t"),
		error(24, ErrorKind.READ_ONLY_VARIABLE, "x"),
		error(25, ErrorKind.NO_MATCHING_FUNCTION, "xorAssign", "int", "xorAssign(a: Test), xorAssign(a: string)"),
	)

	@Test
	fun `更新に使う関数が 1 つに決まらないか、間違いのあるファイルにあるかもしれなければ、代入とはみなさない`() {
		assertErrors(
			"""
				fun operator Test.plusAssign(a: Object):
				    pass
				fun operator Object.plusAssign(a: Test):
				    pass
				val t = new Test(1)
				§ t += t
			""".trimIndent() + createClass("fun operator plus(a: Test) -> Test:\n    return a"),
			error(6, ErrorKind.AMBIGUOUS_FUNCTION, "plusAssign", "Test.plusAssign(a: lmc.lang.Object), lmc.lang.Object.plusAssign(a: Test)"),
		)
		assertErrors(
			"val t = new A()\n§ t += 1\nval n = 1\n§ n += 1",
			error(4, ErrorKind.READ_ONLY_VARIABLE, "n"),
			fileError("A", 4, ErrorKind.UNKNOWN_CLASS, "Missing"),
			others = arrayOf("A" to "class:\n    fun operator plus(a: int) -> A:\n        return this\n    fun operator plusAssign(a: Missing):\n        pass"),
		)
	}

	/** 番号か文字列ごとに値を持ち、使われた関数を表示する `Grid`。 */
	private val grid = "Grid" to """
		class:
		    var a = 10
		    var b = 20
		    fun operator get(i: int) -> int:
		        say get §i
		        return i == 0 ? a : b
		    fun operator set(i: int, value: int) -> int:
		        say set §i §value
		        if i == 0:
		            § a = value
		        else:
		            § b = value
		        return value + 1000
		    fun operator get(x: int, y: double) -> string:
		        return "§x,§y"
		    fun operator set(x: int, y: double, value: string):
		        say set §x,§y §value
		    fun operator get(key: string) -> Item:
		        return new Item(key)
		    fun operator set(key: string, item: Item):
		        say set §key §{item.name}
	"""

	/** [grid] の `set` の一覧の、エラーでの表示。 */
	private val setFunctions =
		"Grid.set(i: int, value: int) -> int, Grid.set(x: int, y: double, value: string), Grid.set(key: string, item: Item)"

	private val item = "Item" to """
		class:
		    var name: string
		    constructor(name: string):
		        § this.name = name
		    fun operator plusAssign(n: int):
		        say add §name §n
		    fun operator minus(n: int) -> Item:
		        return new Item(name + "-")
		    fun operator inc() -> Item:
		        return new Item(name + "+")
	"""

	/** 実行された順番が分かるように、行を表示してから値を返す関数。 */
	private val loggers = """
		fun grid() -> Grid:
		    say grid
		    return Grid.shared
		fun log(i: int) -> int:
		    say log §i
		    return i
	""".trimIndent() + "\n"

	private val sharedGrid = grid.copy(second = grid.second.replaceFirst("class:\n", "class:\n\t\t    val static shared = new Grid()\n"))

	@Test
	fun `インデックスで値を読み書きする`() {
		assertCommands(
			"""
				val g = new Grid()
				§ g[0] = 1
				val b = g[1] = 2
				say §b
				say §{g[0] + g[1]}
				§ g[0]
				§ g[1, 0.1] = "v"
				say §{g[1, 2]} §{g["k"].name} §{(g)["k"].name} §{new Grid()["n"].name}
				§ g["k"] = new Item("i")
				§ g[
				    0 // 番号
				] = g[1] = 5
				§ g["k"].name = "z"
				val at = 1
				val a = g[at]
				say §{-g[0]} §{(int) g[1]} §{g[0] == 1005 ? "x" : "y"}
			""",
			"say set 0 1", "say set 1 2", "say 1002", "say get 0", "say get 1", "say 3", "say get 0", "say set 1,0.1 v", "say 1,2.0 k k n", "say set k i",
			"say set 1 5", "say set 0 1005", "say get 1", "say get 0", "say get 1", "say get 0", "say -1005 5 x",
			others = arrayOf(grid, item),
		)
		assertCommands(
			"""
				fun operator string.get(i: int) -> string:
				    return "§{this}:§i"
				fun operator double.get(i: double) -> double:
				    return this + i
				fun f([at] a: string = "", b: string = "") -> string:
				    return "§a|§b"
				val at = "at"
				val pos = "pos"
				say §{"a"[1]} §{"a"[1][2]} §{0.1[0.2]} §{f(at[0])} §{f(at pos[0])} §{f(at at[0])} §{f("a"[0], at[1])}
			""",
			"say a:1 a:1:2 0.30000000000000004 at:0| pos:0| at:0| a:0|at:1",
		)
	}

	@Test
	fun `インデックスでの更新で、関数を使い分け、レシーバーと番号を 1 回だけ計算する`() {
		assertCommands(
			loggers + """
				§ grid()[log(0)] = log(1)
				§ grid()[log(0)] += log(2)
				§ grid()[log(1)]++
				val a = grid()[log(0)]++
				val b = --grid()[log(0)]
				val c = grid()[log(0)] *= 5
				say §a §b §c
			""".trimIndent(),
			"say grid", "say log 0", "say log 1", "say set 0 1",
			"say grid", "say log 0", "say get 0", "say log 2", "say set 0 3",
			"say grid", "say log 1", "say get 1", "say set 1 21",
			"say grid", "say log 0", "say get 0", "say set 0 4",
			"say grid", "say log 0", "say get 0", "say set 0 3",
			"say grid", "say log 0", "say get 0", "say set 0 15",
			"say 3 3 15",
			others = arrayOf(sharedGrid, item),
		)
		assertCommands(
			"""
				val g = new Grid()
				§ g["a"] += 1
				§ g["b"] -= 1
				§ g["c"]++
				val a = g["d"]++
				val b = ++g["e"]
				val c = g["f"] -= 1
				say §{a.name} §{b.name} §{c.name}
				§ g[1, 0.1] += "!"
				var i = 0
				§ g[i++] += i
				§ g[true ? 0 : 1] += 1
				say §i
			""",
			"say add a 1", "say set b b-", "say set c c+", "say set d d+", "say set e e+", "say set f f-", "say d e+ f-",
			"say set 1,0.1 1,0.1!", "say get 0", "say set 0 11", "say get 0", "say set 0 12", "say 1",
			others = arrayOf(grid, item),
		)
		assertCommands(
			"""
				fun operator Item.get(i: double) -> double:
				    return i
				fun operator Item.set(i: double, value: double):
				    say set §i §value
				§ new Item("a")[0.1] += 1
				§ new Item("a")[1] *= 0.1
				val a: Item? = new Item("a")
				if a != null:
				    § a[0]++
				    § a[0] = 1
			""",
			"say set 0.1 1.1", "say set 1.0 0.1", "say set 0.0 1.0", "say set 0.0 1.0", others = arrayOf(item),
		)
	}

	@Test
	fun `インデックスの中で代入した変数の、null の確認の結果を外す`() = assertErrors(
		"""
			val g = new Grid()
			var a = Test.find()
			if a != null:
			    § g[a = null] = 1
			    § a.f()
			var b = Test.find()
			if b != null:
			    while true:
			        § b.f()
			        § g[b = null]
			var c = Test.find()
			if c != null:
			    while true:
			        § c.f()
			        § g[0] = (c = null) == null ? 1 : 2
			class:
			    fun static find() -> Test?:
			        return null
			    fun f():
			        pass
		""",
		error(5, ErrorKind.NULLABLE_VALUE, "Test?"),
		error(9, ErrorKind.NULLABLE_VALUE, "Test?"),
		error(14, ErrorKind.NULLABLE_VALUE, "Test?"),
		others = arrayOf(
			"Grid" to "class:\n    fun operator get(a: Test?) -> int:\n        return 1\n    fun operator set(a: Test?, v: int):\n        pass\n" +
				"    fun operator set(i: int, v: int):\n        pass",
		),
	)

	@Test
	fun `インデックスの間違いを、エラーにする`() {
		assertErrors(
			"""
				val g = new Grid()
				val n: Grid? = g.find()
				val t = new Test(1)
				val a = g["k"] = new Item("i")
				§ n[0]
				§ n[0] = 1
				§ n[0] += 1
				§ t[0]
				§ t[0] = 1
				§ t["a"]
				§ t["a", 1]
				§ 1[0]
				§ g[0] = "a"
				§ g[missing] = 1
				§ missing[0]
				§ g[0] += "a"
				§ g[0] += 0.5
				§ g["k"] *= 2
				§ t[0]++
				§ null[0]
				§ g[0] = missing
				§ t["a"] += 1
			""".trimIndent() + createClass(
				"""
					fun operator get(key: string) -> int:
					    return 1
					fun set(i: int, v: int):
					    pass
				""",
			),
			error(4, ErrorKind.NO_RETURN_VALUE),
			error(5, ErrorKind.NULLABLE_VALUE, "Grid?"),
			error(6, ErrorKind.NULLABLE_VALUE, "Grid?"),
			error(7, ErrorKind.NULLABLE_VALUE, "Grid?"),
			error(8, ErrorKind.TYPE_MISMATCH, "string", "int"),
			error(9, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "set"),
			error(11, ErrorKind.TOO_MANY_ARGUMENTS, "get", "1", "2"),
			error(12, ErrorKind.INVALID_OPERAND, "[]", "int"),
			error(13, ErrorKind.NO_MATCHING_FUNCTION, "set", "int, string", setFunctions),
			error(14, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			error(15, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			error(16, ErrorKind.INVALID_OPERANDS, "+", "int", "string"),
			error(17, ErrorKind.NO_MATCHING_FUNCTION, "set", "int, float", setFunctions),
			error(18, ErrorKind.INVALID_OPERANDS, "*", "Item", "int"),
			error(19, ErrorKind.TYPE_MISMATCH, "string", "int"),
			error(19, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "set"),
			error(20, ErrorKind.INVALID_OPERAND, "[]", "null"),
			error(21, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			error(22, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "set"),
			others = arrayOf(grid.copy(second = grid.second.trimIndent() + "\n    fun find() -> Grid?:\n        return null"), item),
		)
		assertErrors("§ \"a\"[0] = 1\n§ \"a\"[0] += 1", error(1, ErrorKind.INVALID_OPERAND, "[]=", "string"), error(2, ErrorKind.INVALID_OPERAND, "[]", "string"))
		assertErrors("§ f(1 2)[0]", error(1, ErrorKind.UNEXPECTED_TOKEN, "2"))
		assertErrors("§ f()[1 2]", error(1, ErrorKind.UNEXPECTED_TOKEN, "2"))
		assertErrors("const A = \"a\"[0]\nfun operator string.get(i: int) -> int:\n    return i", error(1, ErrorKind.NOT_CONSTANT))
		assertErrors(
			"§ \"a\"[0] += 1\n§ \"a\"[missing] += 1\nfun operator string.get(k: string) -> int:\n    return 1\nfun operator string.set(k: string, v: int):\n    pass",
			error(1, ErrorKind.TYPE_MISMATCH, "string", "int"),
			error(2, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		)
		assertErrors("§ a[] = 1\n§ a[\n]", error(1, ErrorKind.EMPTY_INDEX), error(2, ErrorKind.EMPTY_INDEX))
	}

	@Test
	fun `インデックスの中の例外が、書かれた行を示す`() {
		val kit = ScriptTestKit()
		kit.load("fun operator string.get(i: int) -> int:\n    return i\n\$ \"a\"[\n    1 / 0\n]")
		assertEquals(4, kit.runError().line)
	}

	/** 引数の違う `invoke` を持つクラス。 */
	private val counter = "Counter" to """
		class:
		    var total: int
		    constructor(total: int):
		        § this.total = total
		    fun operator invoke() -> int:
		        return total
		    fun operator invoke(n: int, [by] scale: int = 1) -> Counter:
		        say call §n §scale
		        § total += n * scale
		        return this
	"""

	@Test
	fun `値を関数のように呼び出す`() {
		assertCommands(
			"""
				fun create(n: int) -> Counter:
				    say create
				    return new Counter(n)
				fun use(c: Counter) -> int:
				    return c() + c.total
				val c = new Counter(1)
				§ c(2)
				§ c(3, by 2)
				§ c(scale = 5, n = 1)
				say §{c()} §{use(c)}
				say §{create(5)()} §{c(1)(2)()} §{(create(7))()} §{new Counter(8)()}
				§ create(n = 1)(log("a"), by log("bc"))
				fun log(s: string) -> int:
				    say §s
				    return s == "a" ? 1 : 2
			""",
			"say call 2 1", "say call 3 2", "say call 1 5", "say 14 28",
			"say create", "say call 1 1", "say call 2 1", "say create", "say 5 17 7 8",
			"say create", "say a", "say bc", "say call 1 2",
			others = arrayOf(counter),
		)
		assertCommands(
			"""
				fun operator string.invoke(n: int) -> string:
				    return "§{this}§n"
				fun operator double.invoke(n: double) -> double:
				    return this + n
				const TEXT = "t"
				val s = "s"
				say §{s(1)} §{TEXT(2)} §{"a"(3)(4)} §{0.5(0.25)}
			""",
			"say s1 t2 a34 0.75",
		)
	}

	@Test
	fun `フィールドの値を呼び出す`() {
		assertCommands(
			"""
				val t = new Test(1)
				say §{t.c()} §{t.own()} §{Test.shared()} §{Test.NAME(1)} §{t.format(2).total}
				val n: Test? = t
				say §{n?.c() ?: 0}
				§ n?.c(4)
				say §{t.c()}
				fun operator string.invoke(n: int) -> string:
				    return "§{this}§n"
			""".trimIndent() + createClass(
				"""
					var c = new Counter(10)
					val format = new Counter(20)
					val static shared = new Counter(30)
					const NAME = "n"
					fun own() -> int:
					    § c = new Counter(c() + 1)
					    return c() + this.c() + shared()
				""",
			),
			"say call 2 1", "say 10 52 30 n1 22", "say 11", "say call 4 1", "say 15",
			others = arrayOf(counter),
		)
	}

	@Test
	fun `呼び出せる関数を、同じ名前の値より優先する`() {
		assertCommands(
			"""
				fun c(n: int) -> int:
				    return n * 100
				fun f(n: int) -> int:
				    return n
				val c = new Counter(1)
				val max = new Counter(2)
				val f = 1
				say §{c(3)} §{c()} §{max(3, 4)} §{max()} §{f(5)}
				val t = new Test(1)
				say §{t.size(2)} §{t.size()} §{Test.make(1)} §{Test.make()} §{t.extra(1)} §{t.extra()} §{t.all(1)} §{Test.kind}
				fun Test.extra(n: int) -> int:
				    return n + 6
			""".trimIndent() + createClass(
				"""
					val size = new Counter(3)
					val extra = new Counter(5)
					val static make = new Counter(4)
					val static kind = kind(1)
					fun static kind(n: int) -> int:
					    return n + 40
					fun size(n: int) -> int:
					    return n + 7
					fun static make(n: int) -> int:
					    return n + 8
					fun all(n: int) -> int:
					    return size(n) * 100 + size()
				""",
			),
			"say 300 1 4 2 5", "say 9 3 9 4 7 5 803 41",
			others = arrayOf(counter),
		)
	}

	@Test
	fun `呼び出す値を、引数より先に計算する`() {
		assertCommands(
			"""
				var c = new Counter(1)
				var o: Counter? = new Counter(2)
				say §{c(swap(0)).total}
				if o != null:
				    say §{o((o = null) == null ? 5 : 6).total}
				fun swap(n: int) -> int:
				    say swap
				    return n
			""",
			"say swap", "say call 0 1", "say 1", "say call 5 1", "say 7",
			others = arrayOf(counter),
		)
	}

	@Test
	fun `呼び出せない値を、エラーにする`() {
		val signatures = "Counter.invoke() -> int, Counter.invoke(n: int, [by] scale: int) -> Counter"
		assertErrors(
			"""
				val c = new Counter(1)
				val n: Counter? = find()
				val i = 1
				val t = new Test(1)
				§ c("a")
				§ n()
				§ i()
				§ 1()
				§ null()
				§ t(1)
				§ t.hidden()
				§ t.x()
				§ t.none()
				§ c()(1)
				§ (t.x + 1)()
				§ find()()
				§ c(missing)
				§ missing()
				§ missing.x()()
				§ print(1)()
				§ c(m = 1)
				§ Test.hidden()
				§ t.shared()
				fun find() -> Counter?:
				    § c()
				    return null
			""".trimIndent() + createClass(
				"""
					val private hidden = new Counter(1)
					val static shared = new Counter(1)
					fun invoke(n: int):
					    § hidden()
				""",
			),
			error(5, ErrorKind.NO_MATCHING_FUNCTION, "invoke", "string", signatures),
			error(6, ErrorKind.NULLABLE_VALUE, "Counter?"),
			error(7, ErrorKind.UNKNOWN_FUNCTION, "i"),
			error(8, ErrorKind.INVALID_OPERAND, "()", "int"),
			error(9, ErrorKind.INVALID_OPERAND, "()", "null"),
			error(10, ErrorKind.MISSING_FUNCTION_MODIFIER, "operator", "invoke"),
			error(12, ErrorKind.UNKNOWN_MEMBER, "Test", "x"),
			error(13, ErrorKind.UNKNOWN_MEMBER, "Test", "none"),
			error(14, ErrorKind.INVALID_OPERAND, "()", "int"),
			error(15, ErrorKind.INVALID_OPERAND, "()", "int"),
			error(16, ErrorKind.NULLABLE_VALUE, "Counter?"),
			error(17, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			error(18, ErrorKind.UNKNOWN_FUNCTION, "missing"),
			error(19, ErrorKind.UNKNOWN_CLASS, "missing"),
			error(20, ErrorKind.NO_RETURN_VALUE),
			error(21, ErrorKind.NO_MATCHING_FUNCTION, "invoke", "int", signatures),
			error(22, ErrorKind.UNKNOWN_MEMBER, "Test", "hidden"),
			error(23, ErrorKind.STATIC_THROUGH_INSTANCE, "shared", "Test.shared"),
			error(25, ErrorKind.TOP_LEVEL_VARIABLE, "c"),
			others = arrayOf(counter),
		)
		// 関数にも値にも渡せなければ、関数のエラーにする。
		assertErrors(
			"""
				fun c(n: int) -> int:
				    return n
				val c = new Counter(1)
				val max = new Counter(1)
				§ c("a")
				§ max("a", 1)
				§ max(missing)
				val o = new Other()
				§ o.size("a")
				§ o.hidden()
				§ o.secret(1)
				§ Other.make()
				§ Other.make("a")
			""",
			error(5, ErrorKind.NO_MATCHING_FUNCTION, "c", "string", "c(n: int) -> int"),
			error(6, ErrorKind.INVALID_OPERANDS, "max", "string", "int"),
			error(7, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			error(9, ErrorKind.NO_MATCHING_FUNCTION, "size", "string", "Other.size(n: int) -> int"),
			error(10, ErrorKind.INACCESSIBLE_MEMBER, "hidden", "private"),
			error(11, ErrorKind.INACCESSIBLE_MEMBER, "secret", "private"),
			error(13, ErrorKind.NO_MATCHING_FUNCTION, "invoke", "string", signatures),
			others = arrayOf(
				counter,
				"Other" to """
					class:
					    val size = new Counter(1)
					    val private hidden = new Counter(1)
					    val private secret = new Counter(1)
					    val static make = new Counter(1)
					    fun size(n: int) -> int:
					        return n
					    fun private secret(n: int) -> int:
					        return n
				""",
			),
		)
	}

	@Test
	fun `フィールドの初期値での呼び出しの間違いを、関数のエラーにする`() {
		val errors = mapOf(
			"val static size = size(\"x\")" to error(2, ErrorKind.TYPE_MISMATCH, "int", "string"),
			"val static size = size()" to error(2, ErrorKind.MISSING_ARGUMENT, "size", "n"),
			"val static size = Test.size(\"x\")" to error(2, ErrorKind.TYPE_MISMATCH, "int", "string"),
			"val size = this.size(\"x\")" to error(2, ErrorKind.STATIC_THROUGH_INSTANCE, "size", "Test.size"),
			"val static max = max(\"x\", 1)" to error(2, ErrorKind.INVALID_OPERANDS, "max", "string", "int"),
			"val static none = none(1)" to error(2, ErrorKind.UNKNOWN_FUNCTION, "none"),
			"val static none = Test.none(1)" to error(2, ErrorKind.UNKNOWN_MEMBER, "Test", "none"),
		)
		for ((field, expected) in errors) assertErrors("class:\n    $field\n    fun static size(n: int) -> int:\n        return n", expected)
		assertErrors(
			"class:\n    val static a = b(1)\n    val static b = a(1)",
			error(2, ErrorKind.UNKNOWN_FIELD_TYPE, "a"),
			error(3, ErrorKind.UNKNOWN_FIELD_TYPE, "b"),
		)
	}

	@Test
	fun `親クラスに間違いがあれば、値を呼び出せないことを報告しない`() {
		assertErrors(
			"""
				class:
				    L extends Base
				    val f = new Counter(3)
				    val static s = new Counter(3)
				    fun go():
				        § f("q")
				        § this.f("q")
				        § s("q")
				        § Test.s("q")
			""",
			fileError("Base", 2, ErrorKind.UNKNOWN_CLASS, "Missing"),
			others = arrayOf(counter, "Base" to "class open:\n    L extends Missing"),
		)
	}

	@Test
	fun `定数の値には、operator 関数を使えない`() = assertErrors(
		"fun operator string.mul(n: int) -> string:\n    return this\nconst A = \"a\" * 2", error(3, ErrorKind.NOT_CONSTANT),
	)
}

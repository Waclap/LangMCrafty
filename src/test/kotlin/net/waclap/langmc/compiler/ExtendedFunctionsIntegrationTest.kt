// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

/** 言語ガイドの演算子、`infix`、リテラル、前置詞、拡張関数の例と、それらを組み合わせたプロジェクト。 */
class ExtendedFunctionsIntegrationTest : ClassTestKit() {
	private val vec3 = "geo.Vec3" to """
		package geo
		class:
		    val x: double
		    val y: double
		    val z: double
		    constructor(x: double, y: double, z: double):
		        § this.x = x
		        § this.y = y
		        § this.z = z
		    constructor(all: double):
		        § this.x = all
		        § this.y = all
		        § this.z = all
		    fun static operator literal(x: double, y: double, z: double) -> Vec3:
		        return new Vec3(x, y, z)
		    fun operator plus(other: Vec3) -> Vec3:
		        return new Vec3(x + other.x, y + other.y, z + other.z)
		    fun operator minus(other: Vec3) -> Vec3:
		        return new Vec3(x - other.x, y - other.y, z - other.z)
		    fun operator mul(scale: double) -> Vec3:
		        return new Vec3(x * scale, y * scale, z * scale)
		    fun operator mul(other: Vec3) -> Vec3:
		        return new Vec3(x * other.x, y * other.y, z * other.z)
		    fun operator minusUnary() -> Vec3:
		        return this * -1
		    fun operator length() -> double:
		        return (x * x + y * y + z * z) ** 0.5
		    fun operator compareTo(other: Vec3) -> int:
		        return #this < #other ? -1 : #this > #other ? 1 : 0
		    fun operator get(i: int) -> double:
		        return i == 0 ? x : i == 1 ? y : z
		    fun operator rangeTo(last: Vec3) -> Box:
		        return new Box(this, last)
		    fun operator inc() -> Vec3:
		        return this + new Vec3(1)
		    fun override toString() -> string:
		        return "§x §y §z"
	"""

	/** [vec3] の範囲。`set` と `plusAssign` で、中身を変更できる。 */
	private val box = "geo.Box" to """
		package geo
		class:
		    var first: Vec3
		    var last: Vec3
		    constructor(first: Vec3, last: Vec3):
		        § this.first = first
		        § this.last = last
		    fun operator contains(v: Vec3) -> bool:
		        return first.x <= v.x && v.x <= last.x && first.y <= v.y && v.y <= last.y && first.z <= v.z && v.z <= last.z
		    fun operator get(i: int) -> Vec3:
		        return i == 0 ? first : last
		    fun operator set(i: int, v: Vec3) -> Vec3:
		        if i == 0:
		            § first = v
		        else:
		            § last = v
		        return v
		    fun operator plusAssign(offset: Vec3):
		        § first += offset
		        § last += offset
		    fun operator invoke(ratio: double, [from] start: Vec3? = null) -> Vec3:
		        val origin = start ?: first
		        return origin + (last - origin) * ratio
	"""

	private val vectors = "geo.Vectors" to """
		package geo
		class:
		    fun infix Vec3.dot(other: Vec3) -> double:
		        return this.x * other.x + this.y * other.y + this.z * other.z
		    fun operator double.mul(v: Vec3) -> Vec3:
		        return v * this
		    fun Vec3.with(x: double = 0, [at] y: double = 0.5) -> Vec3:
		        return :{x, y, this.z}
		    fun string.quote() -> string:
		        return "\"" + this + "\""
	"""

	@Test
	fun `言語ガイドの演算子、infix、リテラルの例を、別のパッケージの Vec3 で実行する`() = assertRuns(
		"User" to """
			import geo.Vec3
			import geo.Vectors
			fun distance(a: Vec3, b: Vec3) -> double:
			    return #(a - b)
			val v = :{1.0, 2.0, 3.0}
			val a = :{3, 4, 0}
			val b = :{0, 5, 0}
			say §v §{distance(a, :{0, 0, 0})}
			val cos = (a dot b) / (#a * #b)
			say §cos §{a dot b + b dot b} §{1.0 + #a ** 2} §{-a} §{2.0 * a + b * 2}
			say §{a < v} §{a >= b} §{a[1]} §{0.1 * new Vec3(10)}
		""",
		vec3, box, vectors,
		expected = listOf("say 1.0 2.0 3.0 5.0", "say 0.8 45.0 26.0 -3.0 -4.0 -0.0 6.0 18.0 0.0", "say false true 4.0 1.0 1.0 1.0"),
	)

	@Test
	fun `言語ガイドの、同じ名前の関数、引数の渡し方、前置詞、拡張関数の例を実行する`() = assertRuns(
		"User" to """
			fun say(message: string, selector: string = "@s"):
			    say §selector §message
			fun summon(type: string, nbt: string = "{}", [at] position: string = "~ ~ ~"):
			    summon §type §position §nbt
			fun f(a: Animal):
			    § print("animal")
			fun f(a: Dog):
			    § print("dog")
			fun print(text: string):
			    say §{text.quote()}
			fun string.quote() -> string:
			    return "\"" + this + "\""
			§ say("self")
			§ say("all", "@a")
			§ say(selector = "@a", "hello, everyone")
			§ summon("creeper", at "0 70 0")
			§ summon("zombie", at "~ ~10 ~", nbt = "{Health: 30}")
			§ summon("zombie", position = "~ ~10 ~")
			§ f(new Dog())
			val animal: Animal = new Dog()
			§ f(animal)
		""",
		"Animal" to "class open:\n    pass", "Dog" to "class:\n    L extends Animal",
		expected = listOf(
			"say @s self", "say @a all", "say @a hello, everyone",
			"summon creeper 0 70 0 {}", "summon zombie ~ ~10 ~ {Health: 30}", "summon zombie ~ ~10 ~ {}",
			"say \"dog\"", "say \"animal\"",
		),
	)

	@Test
	fun `言語ガイドの、前置詞と式を見分ける例を実行する`() = assertRuns(
		"User" to """
			import geo.*
			fun f(value: double = 0, [at] position: double = 0) -> string:
			    return "§value/§position"
			fun at(x: double) -> double:
			    return x * 100
			fun pos(x: double) -> double:
			    return x + 0.5
			val at = 7.0
			val x = 3.0
			val y = 1.0
			val a = :{1, 2, 3}
			val b = :{2, 0, 1}
			say §{f(at -1)} §{f(at (x))} §{f(position = -1)}
			say §{f(a dot b)} §{f(at a dot b)} §{f(at pos(1))} §{f(at x - y)} §{f((a dot -b))}
			say §{f(at :{1, 1, 1} dot b)} §{a.with(at 9)} §{b.with(5, at x - y)} §{a.with(4)}
		""",
		vec3, box, vectors,
		expected = listOf("say 6.0/0.0 300.0/0.0 0.0/-1.0", "say 5.0/0.0 0.0/5.0 0.0/1.5 0.0/2.0 -5.0/0.0", "say 0.0/3.0 0.0 9.0 3.0 5.0 2.0 1.0 4.0 0.5 3.0"),
	)

	@Test
	fun `言語ガイドのインターフェースの operator 関数を、実装したデータクラスで使う`() = assertRuns(
		"User" to """
			val a: Vector3 = new Point(1, 2, 2)
			val b = a + a
			say §b §{#b} §{b == new Point(2, 4, 4)}
		""",
		"Vector3" to """
			interface public:
			    val x: double
			    val y: double
			    val z: double

			    fun operator plus(other: Vector3) -> Vector3
			    fun operator length() -> double
		""",
		"Point" to """
			data(val x: double, val y: double, val z: double):
			    L Vector3
			    fun public override operator plus(other: Vector3) -> Point:
			        return new Point(x + other.x, y + other.y, z + other.z)
			    fun override operator length() -> double:
			        return (x * x + y * y + z * z) ** 0.5
		""",
		expected = listOf("say Point(x=2.0, y=4.0, z=4.0) 6.0 true"),
	)

	@Test
	fun `範囲、インデックス、呼び出し、代入を伴う演算子を、複数のファイルで続けて使う`() = assertRuns(
		"User" to """
			import geo.*
			fun next(label: string, value: int) -> int:
			    say §label
			    return value
			val area = :{0, 0, 0}..:{4, 4, 4}
			say §{:{1, 2, 3} in area} §{:{1, 2, 5} !in area} §{:{1, 0, 0} * 5 in area}
			§ area += :{1, 1, 1}
			say §{area[0]} §{area[1]} §{area(0.5)} §{area(0.5, from :{1, 1, 1} * 3)}
			val written = area[next("index", 0)] = :{2, 2, 2}
			§ area[next("update", 1)] += 2 * written
			say §{area.first} §{area.last} §{area[0]++} §{++area[0]}
			var v = area[0]
			§ v *= :{1, 0, 2}
			§ v -= :{0, 1, 0} * 0.5
			say §v §{area.first}
			if area[0] < area[1] && v !in area:
			    say done
		""",
		vec3, box, vectors,
		expected = listOf(
			"say true true false", "say 1.0 1.0 1.0 5.0 5.0 5.0 3.0 3.0 3.0 4.0 4.0 4.0", "say index", "say update",
			"say 2.0 2.0 2.0 9.0 9.0 9.0 2.0 2.0 2.0 4.0 4.0 4.0", "say 4.0 -0.5 8.0 4.0 4.0 4.0", "say done",
		),
	)

	@Test
	fun `定義の間違いを、書かれているファイルの名前と行番号で報告する`() = assertFileErrors(
		"User" to "pass",
		"a.Functions" to """
			package a
			class:
			    fun f(a: int):
			        pass
			    fun f(b: int) -> int:
			        return b
			    fun int?.g():
			        pass
			    fun h([at] a: int):
			        pass
			    fun i([at] a: int = 0, [at] b: int = 0):
			        pass
			    fun infix int.j() -> int:
			        return 1
		""",
		"a.Operators" to """
			package a
			class:
			    fun operator not() -> bool:
			        return true
			    fun operator plus() -> int:
			        return 1
			    fun operator plusAssign():
			        pass
			    fun operator get() -> int:
			        return 1
			    fun operator equals(other: int) -> bool:
			        return true
			    fun operator literal(a: int) -> int:
			        return a
			    fun static operator minus(a: int) -> int:
			        return a
		""",
		"b.Extended" to "package b\ninterface:\n    fun int.f() -> int",
		expected = listOf(
			fileError("a.Functions", 5, ErrorKind.DUPLICATE_FUNCTION, "f"),
			fileError("a.Functions", 7, ErrorKind.NULLABLE_RECEIVER, "int?"),
			fileError("a.Functions", 9, ErrorKind.MISSING_PREPOSITION_DEFAULT, "a"),
			fileError("a.Functions", 11, ErrorKind.DUPLICATE_PREPOSITION, "at"),
			fileError("a.Functions", 13, ErrorKind.INVALID_INFIX, "j"),
			fileError("a.Operators", 3, ErrorKind.UNKNOWN_OPERATOR_FUNCTION, "not"),
			fileError("a.Operators", 5, ErrorKind.INVALID_OPERATOR_SIGNATURE, "plus", "plus(b: B) -> C"),
			fileError("a.Operators", 7, ErrorKind.INVALID_OPERATOR_SIGNATURE, "plusAssign", "plusAssign(b: B)"),
			fileError("a.Operators", 9, ErrorKind.INVALID_OPERATOR_SIGNATURE, "get", "get(i: I, ...) -> V"),
			fileError("a.Operators", 11, ErrorKind.INVALID_EQUALS_OPERATOR),
			fileError("a.Operators", 13, ErrorKind.INVALID_LITERAL),
			fileError("a.Operators", 15, ErrorKind.MISPLACED_MODIFIER, "static", "fun"),
			fileError("b.Extended", 3, ErrorKind.INTERFACE_EXTENSION, "f"),
		),
	)

	@Test
	fun `使い方の間違いを、使ったファイルの名前と行番号で報告する`() = assertFileErrors(
		"User" to """
			import geo.*
			val a = :{1, 2, 3}
			val n: Vec3? = null
			§ a + 1
			§ n + a
			§ n dot a
			§ n[0]
			§ n.with(1)
			§ a with a
			§ a.with(to 1)
			§ a[]
			§ :{"a", 1, 2}
			§ a[0] = 1
			§ a += a
			§ a.both(a, a)
		""",
		"app.Usage" to """
			package app
			import geo.*
			class:
			    fun f(a: Vec3, b: Box):
			        § a(1)
			        § b < b
			        val c: int = b += a
			        § a in a
			        § #b
			        § "a" * a
			        § a * true
		""",
		"geo.Both" to """
			package geo
			class:
			    fun Vec3.both(a: Vec3, b: Vec3?):
			        pass
			    fun Vec3.both(a: Vec3?, b: Vec3):
			        pass
		""",
		vec3, box, vectors,
		expected = listOf(
			fileError("User", 4, ErrorKind.TYPE_MISMATCH, "geo.Vec3", "int"),
			fileError("User", 5, ErrorKind.NULLABLE_VALUE, "geo.Vec3?"),
			fileError("User", 6, ErrorKind.NULLABLE_VALUE, "geo.Vec3?"),
			fileError("User", 7, ErrorKind.NULLABLE_VALUE, "geo.Vec3?"),
			fileError("User", 8, ErrorKind.NULLABLE_VALUE, "geo.Vec3?"),
			fileError("User", 9, ErrorKind.MISSING_FUNCTION_MODIFIER, "infix", "with"),
			fileError("User", 10, ErrorKind.UNKNOWN_PREPOSITION, "with", "to"),
			fileError("User", 11, ErrorKind.EMPTY_INDEX),
			fileError("User", 12, ErrorKind.TYPE_MISMATCH, "double", "string"),
			fileError("User", 13, ErrorKind.INVALID_OPERAND, "[]=", "geo.Vec3"),
			fileError("User", 14, ErrorKind.READ_ONLY_VARIABLE, "a"),
			fileError(
				"User", 15, ErrorKind.AMBIGUOUS_FUNCTION, "both",
				"geo.Both.geo.Vec3.both(a: geo.Vec3, b: geo.Vec3?), geo.Both.geo.Vec3.both(a: geo.Vec3?, b: geo.Vec3)",
			),
			fileError("app.Usage", 5, ErrorKind.UNKNOWN_FUNCTION, "a"),
			fileError("app.Usage", 6, ErrorKind.INVALID_OPERANDS, "<", "geo.Box", "geo.Box"),
			fileError("app.Usage", 7, ErrorKind.NO_RETURN_VALUE),
			fileError("app.Usage", 8, ErrorKind.INVALID_OPERANDS, "in", "geo.Vec3", "geo.Vec3"),
			fileError("app.Usage", 9, ErrorKind.INVALID_OPERAND, "#", "geo.Box"),
			fileError("app.Usage", 10, ErrorKind.INVALID_OPERANDS, "*", "string", "geo.Vec3"),
			fileError("app.Usage", 11, ErrorKind.NO_MATCHING_FUNCTION, "mul", "bool", "geo.Vec3.mul(scale: double) -> geo.Vec3, geo.Vec3.mul(other: geo.Vec3) -> geo.Vec3"),
		),
	)

	@Test
	fun `拡張関数、infix 関数、operator 関数の中の例外を、定義されたファイルの行で報告する`() {
		val failing = "lib.Failing" to """
			package lib
			class:
			    fun int.extension() -> int:
			        return this / 0
			    fun infix int.over(b: int) -> int:
			        return this / b
			    fun operator plus(b: int) -> int:
			        return 1 / b
			    fun operator minusUnary() -> int:
			        return 1 / 0
			    fun operator compareTo(b: int) -> int:
			        return 1 / b
			    fun operator contains(b: int) -> bool:
			        return 1 / b == 0
			    fun operator rangeTo(b: int) -> int:
			        return 1 / b
			    fun operator plusAssign(b: int):
			        § 1 / b
			    fun operator inc() -> Failing:
			        throw new ArithmeticException("division by zero")
			    fun operator get(i: int) -> int:
			        return 1 / i
			    fun operator set(i: int, v: int):
			        § 1 / i
			    fun operator invoke(a: int) -> int:
			        return 1 / a
			    fun static operator literal(a: int) -> int:
			        return 1 / a
			    fun prepositional([by] a: int = 1) -> int:
			        return 1 / a
			    fun operator string.mul(b: int) -> int:
			        return 1 / b
		"""
		val lines = mapOf(
			"1.extension()" to 4, "1 over 0" to 6, "a + 0" to 8, "-a" to 10, "a < 0" to 12, "0 in a" to 14, "0 !in a" to 14, "a..0" to 16,
			"a += 0" to 18, "a++" to 20, "a[0]" to 22, "a[0] = 1" to 24, "a[0] += 1" to 22, "a(0)" to 26, ":{0}" to 28,
			"a.prepositional(by 0)" to 30, "\"a\" * 0" to 32,
		)
		for ((expression, line) in lines) {
			val kit = load("Test" to "import lib.Failing\nvar a = new Failing()\nsay start\n§ $expression\nsay end", failing)
			assertEquals(ScriptError("ArithmeticException", "division by zero", "lmc/p/lib/Failing.lmc", line), kit.runError(), expression)
			assertEquals(listOf("say start"), kit.commands, expression)
		}
	}

	@Test
	fun `範囲外の構文は、コンパイルエラーのままにする`() {
		val sources = mapOf(
			"fun <T> f(a: T):\n    pass" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "<"),
			"fun <T> Set<T>.hasAll(other: T[]) -> bool:\n    return true" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "<"),
			"fun Set<Int>.f():\n    pass" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "<"),
			"fun int[].f():\n    pass" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			"fun ((int) -> int).f():\n    pass" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "("),
			"fun f(a: int[]):\n    pass" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			"val a: int[] = 1" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			"val a = [1, 2]" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			"when 1:\n    case in :{0, 0, 0}..:{1, 1, 1}:\n        pass" to error(2, ErrorKind.UNSUPPORTED_SYNTAX, "case in"),
			"for 0..<10: (i)\n    say a" to error(1, ErrorKind.UNSUPPORTED_LINE, "for"),
			"for :{0, 0, 0}..:{1, 1, 1}: (v)\n    say a" to error(1, ErrorKind.UNSUPPORTED_LINE, "for"),
			"class:\n    fun source positioned() -> Vec3:\n        return new Vec3(1)" to error(2, ErrorKind.UNSUPPORTED_SYNTAX, "source"),
			"fun source Vec3.at() -> Vec3:\n    return this" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "source"),
			"val a = 0..10" to error(1, ErrorKind.INVALID_OPERANDS, "..", "int", "int"),
		)
		for ((source, expected) in sources) assertErrors(source, expected, others = arrayOf(vec3, box))
	}
}

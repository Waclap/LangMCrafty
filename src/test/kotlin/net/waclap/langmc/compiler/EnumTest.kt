// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test

/** 列挙型のテスト。 */
class EnumTest : ClassTestKit() {
	private val color = "Color" to "enum:\n    RED, GREEN, BLUE;"

	@Test
	fun `1 行と複数行の要素の並びを、間違い無しで検査する`() {
		val sources = listOf(
			"enum:\n    A;",
			"enum:\n    A, B, C;",
			"enum private:\n    A,\n    B, C,\n\n    # コメント\n        D; // 終わり",
			"enum public:\n    A(1), B(y = 2, x = max(1,\n        2)),\n    C(\n        3\n    );\n    constructor(x: int, y: int = 0):\n        pass",
			"enum:\n    L Named Sized\n    L Other\n    L, M;",
			"enum:\n    L(1);\n    constructor(x: int):\n        pass",
			"enum:\n    A,\n    L;",
			"enum:\n    init, data, get, say, field;",
		)
		val interfaces = arrayOf("Named", "Sized", "Other").map { it to "interface:\n    pass" }.toTypedArray()
		for (source in sources) assertErrors(source, others = interfaces)
	}

	@Test
	fun `要素の後に、クラスと同じメンバーを書く`() = assertErrors(
		"""
			enum:
			    L Named
			    A(1), B(2);
			    const MAX = 3
			    val static first: Test = A
			    var static count = 0
			    val size: int
			    var label: string = "x"
			        get -> field
			        set (value):
			            § field = value
			    val override title: string
			        get -> label
			    constructor(size: int):
			        § this.size = size
			    fun next() -> Test:
			        return this === A ? B : A
			    fun static find() -> Test:
			        return Test.B
			    pass
			val value: Test = Test.A
			say §{value.size} §{Test.B.next().size} §{Test.MAX}
		""",
		others = arrayOf("Named" to "interface:\n    val title: string"),
	)

	@Test
	fun `要素の並びの終わりが無いことを報告し、後の行にエラーを増やさない`() {
		val sources = mapOf(
			"enum:\n    A, B" to 2,
			"enum:\n    A, B," to 2,
			"enum:\n    A,\n    B\n    fun f() -> Test:\n        return B" to 3,
			"enum:\n    A,\n    val x: int = 1" to 2,
			"enum:\n    A\n    B;\n    fun f() -> Test:\n        return B" to 2,
			"enum:\n    A\n    B\n    C" to 2,
			"enum:\n    A(1,\n        2)\n    constructor(x: int, y: int):\n        pass" to 3,
			"enum:\n    A,\n    L Named" to 2,
			"enum:\n    pass" to 1,
			"enum:\n    L Named" to 1,
			"enum:\n    fun f():\n        pass" to 1,
			"enum:\n    val x: int = 1\n    A, B;\n    fun f() -> Test:\n        return A" to 3,
		)
		for ((source, line) in sources) {
			assertErrors(source, error(line, ErrorKind.MISSING_ENTRY_END), others = arrayOf("Named" to "interface:\n    pass"))
		}
	}

	@Test
	fun `要素の書き方の間違いを報告し、ほかの行を続けて調べる`() {
		val entries = mapOf(
			"A B;" to error(2, ErrorKind.UNEXPECTED_TOKEN, "B"),
			"A, ;" to error(2, ErrorKind.UNEXPECTED_TOKEN, ";"),
			"A, B,, C;" to error(2, ErrorKind.UNEXPECTED_TOKEN, ","),
			"A; B;" to error(2, ErrorKind.UNEXPECTED_TOKEN, "B"),
			"A = 1, B;" to error(2, ErrorKind.UNEXPECTED_TOKEN, "="),
			"A, if;" to error(2, ErrorKind.INVALID_NAME, "if"),
			"A(1;" to error(2, ErrorKind.UNCLOSED_BRACKET, "("),
			";" to error(2, ErrorKind.UNEXPECTED_TOKEN, ";"),
		)
		for ((line, expected) in entries) {
			assertErrors(
				"enum:\n    $line\n    fun f() -> Test:\n        § z = 1\n        return A",
				*listOfNotNull(expected, error(4, ErrorKind.UNKNOWN_VARIABLE, "z"), error(5, ErrorKind.UNKNOWN_VARIABLE, "A").takeIf { 'A' !in line }).toTypedArray(),
			)
		}
		assertErrors(
			"enum:\n    A = 1,\n    B, C\n    fun f() -> Test:\n        return C",
			error(2, ErrorKind.UNEXPECTED_TOKEN, "="),
			error(3, ErrorKind.MISSING_ENTRY_END),
		)
		assertErrors(
			"enum:\n    A;\n    B, C;\n    say a",
			error(3, ErrorKind.INVALID_CLASS_LINE),
			error(4, ErrorKind.INVALID_CLASS_LINE),
		)
	}

	@Test
	fun `定義の行の間違いを報告する`() {
		val headers = mapOf(
			"enum" to error(1, ErrorKind.MISSING_BLOCK_COLON),
			"enum Color:" to error(1, ErrorKind.UNEXPECTED_TOKEN, "Color"),
			"enum <T>:" to error(1, ErrorKind.ENUM_TYPE_PARAMETERS),
			"enum <T : Object> public:" to error(1, ErrorKind.ENUM_TYPE_PARAMETERS),
			"enum static:" to error(1, ErrorKind.MISPLACED_MODIFIER, "static", "enum"),
			"enum: pass" to error(1, ErrorKind.BLOCK_ON_SAME_LINE),
		)
		for ((header, expected) in headers) assertErrors("$header\n    A;\nsay §{Test.A}", expected)
		assertErrors("enum:", error(1, ErrorKind.EMPTY_BLOCK))
		assertErrors(
			"enum:\n    A;\nenum:\n    B;\nif true:\n    enum:\n        C;",
			error(3, ErrorKind.MULTIPLE_CLASSES),
			error(6, ErrorKind.UNEXPECTED_TOKEN, "enum"),
		)
	}

	@Test
	fun `要素の名前の重なりを報告する`() {
		assertErrors(
			"""
				enum:
				    A, B, A, C, D;
				    var static B: int = 1
				    const C = 1
				    val D: int = 1
			""",
			error(2, ErrorKind.DUPLICATE_MEMBER, "A"),
			error(3, ErrorKind.DUPLICATE_MEMBER, "B"),
			error(4, ErrorKind.DUPLICATE_MEMBER, "C"),
			error(5, ErrorKind.DUPLICATE_MEMBER, "D"),
		)
		assertErrors(
			"enum:\n    L Named\n    A;",
			error(3, ErrorKind.INHERITED_NAME, "A", "Named"),
			others = arrayOf("Named" to "interface:\n    val A: string"),
		)
	}

	@Test
	fun `name、ordinal、valueOf、byOrdinal と重なる宣言を報告する`() {
		assertErrors(
			"""
				enum:
				    A;
				    val name: string = "a"
				    var static ordinal: int = 1
				    fun valueOf():
				        pass
				    fun static byOrdinal(ordinal: int) -> int:
				        return ordinal
			""",
			error(3, ErrorKind.DUPLICATE_MEMBER, "name"),
			error(4, ErrorKind.DUPLICATE_MEMBER, "ordinal"),
			error(5, ErrorKind.DUPLICATE_FUNCTION, "valueOf"),
			error(7, ErrorKind.DUPLICATE_FUNCTION, "byOrdinal"),
		)
		assertErrors(
			"enum:\n    A, name;\n    const ordinal = 1\nfun valueOf():\n    pass",
			error(2, ErrorKind.DUPLICATE_MEMBER, "name"),
			error(3, ErrorKind.DUPLICATE_MEMBER, "ordinal"),
			error(4, ErrorKind.DUPLICATE_FUNCTION, "valueOf"),
		)
		assertCommands(
			"class:\n    val name = \"a\"\n    fun static valueOf() -> int:\n        return 1\nsay §{new Test().name} §{Test.valueOf()}",
			"say a 1",
		)
	}

	@Test
	fun `列挙型を new で作れず、要素に代入できない`() = assertFileErrors(
		"User" to "§ new Color()\n§ new Color(missing)\n§ Color.RED = Color.BLUE\nval c: Color = Color.PINK\nval d = Color.RED.GREEN",
		"Color" to "enum:\n    RED, GREEN, BLUE;\n    fun f():\n        § RED = BLUE\n        § new Color()",
		expected = listOf(
			fileError("User", 1, ErrorKind.ENUM_INSTANCE, "Color"),
			fileError("User", 2, ErrorKind.ENUM_INSTANCE, "Color"),
			fileError("User", 2, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			fileError("User", 3, ErrorKind.READ_ONLY_VARIABLE, "RED"),
			fileError("User", 4, ErrorKind.UNKNOWN_MEMBER, "Color", "PINK"),
			fileError("User", 5, ErrorKind.STATIC_THROUGH_INSTANCE, "GREEN", "Color.GREEN"),
			fileError("Color", 4, ErrorKind.READ_ONLY_VARIABLE, "RED"),
			fileError("Color", 5, ErrorKind.ENUM_INSTANCE, "Color"),
		),
	)

	@Test
	fun `要素名だけで使えるのは、列挙型の中だけ`() = assertErrors(
		"enum:\n    A;\n    fun f() -> Test:\n        return A\nval a = A",
		error(5, ErrorKind.MISSING_CLASS_NAME, "A", "Test.A"),
	)

	@Test
	fun `equals と hash の上書きを報告する`() {
		assertErrors(
			"""
				enum:
				    A;
				    fun operator override equals(other: Object) -> bool:
				        return true
				    fun override hash() -> int:
				        return 1
				    fun override toString() -> string:
				        return "a"
			""",
			error(3, ErrorKind.ENUM_OVERRIDE, "equals"),
			error(5, ErrorKind.ENUM_OVERRIDE, "hash"),
		)
		assertErrors("enum:\n    A;\n    fun hash() -> int:\n        return 1", error(3, ErrorKind.ENUM_OVERRIDE, "hash"))
	}

	@Test
	fun `列挙型は、クラスを継承できず、親にもできない`() = assertFileErrors(
		"Child" to "enum:\n    L Named extends Base\n    A;",
		"Base" to "class open:\n    pass",
		"Named" to "interface:\n    pass",
		color,
		"A" to "class:\n    L extends Color",
		"B" to "class:\n    L Color",
		"C" to "enum:\n    L Color\n    X;",
		expected = listOf(
			fileError("Child", 2, ErrorKind.EXTENDS_NOT_ALLOWED, "enum"),
			fileError("A", 2, ErrorKind.INVALID_PARENT, "Color", "class"),
			fileError("B", 2, ErrorKind.INVALID_PARENT, "Color", "interface"),
			fileError("C", 2, ErrorKind.INVALID_PARENT, "Color", "interface"),
		),
	)

	@Test
	fun `列挙型とその関数には、open と abstract を付けられない`() {
		for (modifier in listOf("open", "abstract")) {
			assertErrors("enum $modifier:\n    A;", error(1, ErrorKind.MISPLACED_MODIFIER, modifier, "enum"))
		}
		assertErrors(
			"enum:\n    A;\n    fun open f():\n        pass\n    fun abstract g()",
			error(3, ErrorKind.MISPLACED_MODIFIER, "open", "fun"),
			error(5, ErrorKind.ABSTRACT_IN_CONCRETE_CLASS, "g"),
		)
	}

	@Test
	fun `列挙型に init は書けない`() = assertErrors(
		"enum:\n    A;\n    init:\n        § z = 1\n    fun init():\n        pass",
		error(3, ErrorKind.MISPLACED_INIT),
	)

	@Test
	fun `引数のある要素と無い要素を作り、フィールドとメソッドを使う`() = assertRuns(
		"User" to """
			say start
			fun show(type: MessageType):
			    say §{type.isSafe()}
			§ show(Type.ERROR)
			§ show(Type.SAFE)
			say §{Type.ERROR.safe} §{Type.SAFE.safe} §{Type.SAFE.label("!")}
			§ Type.WARNING.count += 2
			say §{Type.WARNING.count} §{Type.ERROR.count} §{Type.find().count}
		""",
		"MessageType" to "interface:\n    fun isSafe() -> bool",
		"Type" to """
			enum:
			    L MessageType
			    ERROR, WARNING, SAFE(true);

			    val safe: bool
			    var count: int = 1

			    constructor(safe: bool = false):
			        § this.safe = safe

			    fun override isSafe() -> bool:
			        return safe
			    fun label(suffix: string) -> string:
			        return "§safe§suffix"
			    fun static find() -> Type:
			        return WARNING
		""",
		expected = listOf("say start", "say false", "say true", "say false true true!", "say 3 1 3"),
	)

	@Test
	fun `要素の引数を、関数の引数と同じ規則でコンストラクターに渡す`() = assertCommands(
		"""
			enum:
			    A(1l), B(b = "x", a = 2l), C(value(3l),
			        "y"),
			    D(MAX);
			    const MAX = 9l
			    val a: long
			    val b: string
			    constructor(a: long, b: string = "z"):
			        § this.a = a
			        § this.b = b
			    fun static value(x: long) -> long:
			        say value §x
			        return x * 2l
			say §{Test.A.a}§{Test.A.b} §{Test.B.a}§{Test.B.b} §{Test.C.a}§{Test.C.b} §{Test.D.a}§{Test.D.b}
		""",
		"say value 3", "say 1z 2x 6y 9z",
	)

	@Test
	fun `要素の引数の間違いを、要素の行で報告する`() = assertErrors(
		"""
			enum:
			    A,
			    B(1, 2),
			    C("s"),
			    D(y = 1),
			    E(missing);
			    constructor(x: int):
			        pass
		""",
		error(2, ErrorKind.MISSING_ARGUMENT, "A", "x"),
		error(3, ErrorKind.TOO_MANY_ARGUMENTS, "B", "1", "2"),
		error(4, ErrorKind.TYPE_MISMATCH, "int", "string"),
		error(5, ErrorKind.UNKNOWN_ARGUMENT, "D", "y"),
		error(6, ErrorKind.UNKNOWN_VARIABLE, "missing"),
	)

	@Test
	fun `要素の引数では、this とインスタンスのフィールドを使えない`() = assertErrors(
		"enum:\n    A(size), B(this), C(name);\n    val size: int = 1\n    constructor(x: Object):\n        pass",
		error(2, ErrorKind.INSTANCE_IN_STATIC, "size"),
		error(2, ErrorKind.INSTANCE_IN_STATIC, "this"),
		error(2, ErrorKind.INSTANCE_IN_STATIC, "name"),
	)

	@Test
	fun `同じ要素は、いつも同じインスタンスになる`() = assertRuns(
		"User" to """
			val red = Color.RED
			say §{red == Color.RED} §{red === Color.RED} §{red != Color.BLUE} §{red === Color.BLUE} §{red.equals(Color.RED)}
			say §{red.hash() == Color.RED.hash()}
			val none: Color? = null
			say §{none == Color.RED} §{none != red}
			val text = when red:
			    case Color.BLUE -> "blue"
			    case Color.RED -> "red"
			    else -> "other"
			say §text §{new Paint(Color.RED) == new Paint(red)} §{new Paint(Color.RED)}
		""",
		color,
		"Paint" to "data(val color: Color)",
		expected = listOf("say true true true false true", "say true", "say false true", "say red true Paint(color=RED)"),
	)

	@Test
	fun `最初に使われたときに、要素を書かれた順に作ってから、static 変数の初期値を計算する`() {
		assertRuns(
			"User" to "say start\nval a = Order.B\nsay §{Order.count} §{Order.first.name}\nval b = Order.A",
			"Order" to """
				enum:
				    A("a"), B("b");
				    var static count: int = log("count", 5)
				    val static first: Order = A
				    constructor(id: string):
				        say new §id §name §ordinal
				    fun static log(name: string, count: int) -> int:
				        say §name
				        return count
			""",
			expected = listOf("say start", "say new a A 0", "say new b B 1", "say count", "say 5 A"),
		)
	}

	@Test
	fun `name と ordinal を、どこからでも読める`() = assertRuns(
		"User" to """
			val named: Named = Level.HIGH
			say §{Level.LOW.name} §{Level.LOW.ordinal} §{Level.HIGH.name} §{Level.HIGH.ordinal}
			say §{named.name} §{named.ordinal} §{Level.HIGH.label} §{Level.HIGH.key} §{Level.LOW.next()}
			val name: string = Level.LOW.name
			val ordinal: int = Level.LOW.ordinal
			say §{name}§{ordinal}
		""",
		"Named" to "interface:\n    val name: string\n    val ordinal: int",
		"Level" to """
			enum:
			    L Named
			    LOW("l"), HIGH("h");
			    val key = "§name§ordinal"
			    val label: string
			    constructor(name: string):
			        § label = "§name§{this.name}§{this.ordinal}§ordinal"
			    fun next() -> int:
			        return ordinal + 1 + this.ordinal
		""",
		expected = listOf("say LOW 0 HIGH 1", "say HIGH 1 hHIGH11 HIGH1 1", "say LOW0"),
	)

	@Test
	fun `name と ordinal に代入できない`() = assertErrors(
		"""
			enum:
			    A;
			    constructor():
			        § name = "x"
			        § this.ordinal = 1
			    fun f():
			        § name = "x"
			        § this.ordinal += 1
			§ Test.A.name = "x"
			§ Test.A.ordinal++
		""",
		error(4, ErrorKind.READ_ONLY_VARIABLE, "name"),
		error(5, ErrorKind.READ_ONLY_VARIABLE, "ordinal"),
		error(7, ErrorKind.READ_ONLY_VARIABLE, "name"),
		error(8, ErrorKind.READ_ONLY_VARIABLE, "ordinal"),
		error(9, ErrorKind.READ_ONLY_VARIABLE, "name"),
		error(10, ErrorKind.READ_ONLY_VARIABLE, "ordinal"),
	)

	@Test
	fun `name のプロパティと型が違えば報告する`() = assertErrors(
		"enum:\n    L Named\n    A;",
		error(1, ErrorKind.OVERRIDE_MISMATCH, "name", "Named", "name: int"),
		others = arrayOf("Named" to "interface:\n    val name: int"),
	)

	@Test
	fun `要素を文字列にすると、要素の名前になる`() = assertRuns(
		"User" to """
			val object: Object = Color.GREEN
			say §{Color.RED} §{Color.BLUE.toString()} §object §{"<§{Color.RED}>"}
			§ print(Color.RED)
			say §{Size.SMALL} §{Size.BIG.toString()} §{Size.BIG.name}
		""",
		color,
		"Size" to """
			enum:
			    SMALL, BIG;
			    fun override toString() -> string:
			        return "size-§ordinal"
		""",
		expected = listOf("say RED BLUE GREEN <RED>", "say size-0 size-1 BIG"),
	)

	@Test
	fun `要素を作るときの例外を、列挙型を使った場所へ伝える`() = assertRuns(
		"User" to "try:\n    say §{Bad.A}\ncatch (e: Exception):\n    say failed",
		"Bad" to "enum:\n    A;\n    constructor():\n        throw new Exception(\"x\")",
		expected = listOf("say failed"),
	)

	@Test
	fun `フィールドの代入漏れを、クラスと同じように報告する`() = assertErrors(
		"enum:\n    A;\n    val x: int\n    constructor():\n        pass",
		error(4, ErrorKind.MISSING_FIELD_VALUE, "x"),
	)

	@Test
	fun `valueOf と byOrdinal で、名前と番号から要素を探す`() = assertRuns(
		"User" to """
			fun byName(name: string) -> string:
			    val found = Color.valueOf(name)
			    return found == null ? "none" : "§{found.name}§{found.ordinal}"
			fun byNumber(number: int) -> string:
			    val found: Color? = Color.byOrdinal(ordinal = number)
			    return found == null ? "none" : "§{found.name}§{found.ordinal}"
			say §{byName("RED")} §{byName("BLUE")} §{byName("red")} §{byName("PINK")} §{byName("")} §{byName("RED ")}
			say §{byNumber(0)} §{byNumber(2)} §{byNumber(3)} §{byNumber(-1)} §{byNumber(2147483647)} §{byNumber(-2147483648)}
			say §{Color.valueOf("RED") === Color.RED} §{(Color.byOrdinal(1) ?: Color.RED).name} §{Color.valueOf(name = "x")??}
		""",
		color,
		expected = listOf("say RED0 BLUE2 none none none none", "say RED0 BLUE2 none none none none", "say true GREEN true"),
	)

	@Test
	fun `列挙型の中では、valueOf と byOrdinal を名前だけで呼び出す`() = assertCommands(
		"""
			enum:
			    A, B;
			    val static last: Test? = byOrdinal(1)
			    fun next() -> Test:
			        return byOrdinal(ordinal + 1) ?: A
			    fun static find(name: string) -> Test?:
			        return valueOf(name)
			    fun override toString() -> string:
			        return "x"
			say §{Test.A.next().name} §{Test.B.next().name} §{Test.find("B")?.name ?: "none"} §{Test.last?.name ?: "none"}
		""",
		"say B A B B",
	)

	@Test
	fun `valueOf と byOrdinal の使い方の間違いを報告する`() = assertFileErrors(
		"User" to """
			val a: Color = Color.valueOf("RED")
			say §{Color.byOrdinal(0).name}
			say §{Color.valueOf("RED")}
			§ Color.valueOf(1)
			§ Color.byOrdinal("RED")
			§ Color.byOrdinal(0l)
			§ Color.valueOf()
			§ Color.RED.valueOf("RED")
			§ Plain.valueOf("RED")
		""",
		color,
		"Plain" to "class:\n    pass",
		expected = listOf(
			fileError("User", 1, ErrorKind.TYPE_MISMATCH, "Color", "Color?"),
			fileError("User", 2, ErrorKind.NULLABLE_VALUE, "Color?"),
			fileError("User", 3, ErrorKind.NULLABLE_VALUE, "Color?"),
			fileError("User", 4, ErrorKind.TYPE_MISMATCH, "string", "int"),
			fileError("User", 5, ErrorKind.TYPE_MISMATCH, "int", "string"),
			fileError("User", 6, ErrorKind.TYPE_MISMATCH, "int", "long"),
			fileError("User", 7, ErrorKind.MISSING_ARGUMENT, "valueOf", "name"),
			fileError("User", 8, ErrorKind.STATIC_THROUGH_INSTANCE, "valueOf", "Color.valueOf"),
			fileError("User", 9, ErrorKind.UNKNOWN_MEMBER, "Plain", "valueOf"),
		),
	)

	@Test
	fun `valueOf で、インターフェースの static の関数を実装する`() {
		assertRuns(
			"User" to "say §{Key.valueOf(\"A\")?.name ?: \"none\"}",
			"Finder" to "interface:\n    fun static valueOf(name: string) -> Key?",
			"Key" to "enum:\n    L Finder\n    A;",
			expected = listOf("say A"),
		)
		assertErrors(
			"enum:\n    L Finder\n    A;",
			error(1, ErrorKind.NOT_IMPLEMENTED, "valueOf", "Finder"),
			error(1, ErrorKind.OVERRIDE_MISMATCH, "byOrdinal", "Finder", "byOrdinal(id: long) -> Test?"),
			others = arrayOf("Finder" to "interface:\n    fun valueOf(name: string) -> Test?\n    fun static byOrdinal(id: long) -> Test?"),
		)
	}

	@Test
	fun `valueOf だけを使ったときも、先に要素を作る`() = assertRuns(
		"User" to "say start\nval found = Late.valueOf(\"B\")\nsay §{found?.name ?: \"none\"}",
		"Late" to "enum:\n    A, B;\n    constructor():\n        say new §name",
		expected = listOf("say start", "say new A", "say new B", "say B"),
	)

	@Test
	fun `閉じられていない括弧やコンストラクターの間違いがあっても、要素の行にエラーを増やさない`() {
		assertErrors(
			"enum:\n    A(\n        1,\n    B;\n    fun f() -> Test:\n        § z = 1\n        return B",
			error(2, ErrorKind.UNCLOSED_BRACKET, "("),
			error(6, ErrorKind.UNKNOWN_VARIABLE, "z"),
		)
		assertErrors(
			"enum:\n    A(1), B(missing);\n    constructor(x: int, y):\n        pass",
			error(2, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			error(3, ErrorKind.UNEXPECTED_TOKEN, ")"),
		)
		assertErrors(
			"enum:\n    A(1);\n    constructor(x: int):\n        pass\n    constructor(y: int):\n        pass",
			error(5, ErrorKind.DUPLICATE_FUNCTION, "constructor"),
		)
	}

	@Test
	fun `要素の行の間違いに続くブロックは、読み飛ばす`() {
		val function = "\n    fun f() -> Test:\n        return B"
		assertErrors("enum:\n    A:\n        pass\n    B;$function", error(2, ErrorKind.UNEXPECTED_TOKEN, ":"))
		assertErrors("enum:\n    A {\n        val x: int\n    }\n    B;$function", error(2, ErrorKind.UNCLOSED_BRACKET, "{"))
		assertErrors("enum:\n    A = 1,\n        B;$function", error(2, ErrorKind.UNEXPECTED_TOKEN, "="))
	}

	@Test
	fun `要素をすべて書いた when では、else を省略できる`() = assertRuns(
		"User" to """
			fun code(color: Color) -> int:
			    return when color:
			        case Color.RED -> 1
			        case Color.GREEN, Color.BLUE -> 2
			fun nullable(color: Color?) -> string:
			    return when color:
			        case null -> "none"
			        case Color.BLUE, Color.GREEN -> "cold"
			        case Color.RED -> "hot"
			fun checked(color: Color?) -> int:
			    if color == null:
			        return 0
			    return 10 + when color:
			        case Color.RED -> 1
			        case Color.GREEN -> 2
			        case Color.BLUE -> 3
			fun withElse(color: Color) -> int:
			    return when color:
			        case Color.RED -> 1
			        case Color.GREEN -> 2
			        case Color.BLUE -> 3
			        else -> 4
			say §{code(Color.RED)} §{code(Color.GREEN)} §{code(Color.BLUE)}
			say §{nullable(null)} §{nullable(Color.RED)} §{nullable(Color.GREEN)} §{nullable(Color.BLUE)}
			say §{checked(null)} §{checked(Color.RED)} §{checked(Color.BLUE)}
			say §{withElse(Color.RED)} §{withElse(Color.BLUE)}
			say §{Color.RED.next()} §{Color.BLUE.next()}
			§ when Color.GREEN:
			    case Color.RED -> print(1)
			    case Color.GREEN -> print(2)
			    case Color.BLUE -> print(3)
		""",
		"Color" to """
			enum:
			    RED, GREEN, BLUE;
			    fun next() -> Color:
			        return when this:
			            case RED -> GREEN
			            case Color.GREEN -> BLUE
			            case BLUE -> RED
		""",
		expected = listOf("say 1 2 2", "say none hot cold cold", "say 0 11 13", "say 1 3", "say GREEN RED"),
	)

	@Test
	fun `else の無い値の when に足りない要素を、名前で報告する`() = assertFileErrors(
		"User" to """
			val color = Color.RED
			val found = Color.valueOf("RED")
			val a: string = when color:
			    case Color.GREEN -> 1
			val b = when found:
			    case Color.RED, Color.GREEN, Color.BLUE -> 1
			val c = when found:
			    case null -> 1
			    case Color.BLUE -> 2
			val d = when color:
			    case color -> 1
			    case is Color -> 2
			    case Color.BLUE -> 3
			val object: Object = color
			val e = when object:
			    case Color.RED, Color.GREEN, Color.BLUE -> 1
			val f = 1 + when color:
			    case Color.RED -> when color:
			        case Color.RED -> 1
			    case Color.GREEN, Color.BLUE -> 2
			when color:
			    case Color.RED:
			        pass
		""",
		color,
		expected = listOf(
			fileError("User", 3, ErrorKind.MISSING_ENUM_CASES, "RED, BLUE"),
			fileError("User", 3, ErrorKind.TYPE_MISMATCH, "string", "int"),
			fileError("User", 5, ErrorKind.MISSING_ENUM_CASES, "null"),
			fileError("User", 7, ErrorKind.MISSING_ENUM_CASES, "RED, GREEN"),
			fileError("User", 10, ErrorKind.MISSING_ENUM_CASES, "RED, GREEN"),
			fileError("User", 15, ErrorKind.MISSING_ELSE_VALUE, "when", "else"),
			fileError("User", 18, ErrorKind.MISSING_ENUM_CASES, "GREEN, BLUE"),
		),
	)

	@Test
	fun `調べる値か case の値に間違いがあれば、else が無いことを報告しない`() {
		assertFileErrors(
			"User" to """
				val color = Color.RED
				val a = when missing:
				    case Color.RED -> 1
				val b = when color:
				    case Color.PINK -> 1
				val c = when color:
				    case 1 -> 1
				val d = when color:
				    case Color.RED 1 -> 1
				val e = when color:
				    case Color.RED -> missing
			""",
			color,
			expected = listOf(
				fileError("User", 2, ErrorKind.UNKNOWN_VARIABLE, "missing"),
				fileError("User", 5, ErrorKind.UNKNOWN_MEMBER, "Color", "PINK"),
				fileError("User", 7, ErrorKind.INVALID_OPERANDS, "==", "Color", "int"),
				fileError("User", 9, ErrorKind.UNEXPECTED_TOKEN, "1"),
				fileError("User", 10, ErrorKind.MISSING_ENUM_CASES, "GREEN, BLUE"),
				fileError("User", 11, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			),
		)
		// 要素がすべて分かるとは限らない。
		assertFileErrors(
			"User" to "val a = when Broken.A:\n    case Broken.A -> 1",
			"Broken" to "enum:\n    A, B C;",
			expected = listOf(fileError("Broken", 2, ErrorKind.UNEXPECTED_TOKEN, "C")),
		)
	}

	@Test
	fun `else を省略した when の後では、どの case でも代入した変数を使える`() {
		assertRuns(
			"User" to """
				fun f(color: Color) -> string:
				    val x: int
				    val y = when color:
				        case Color.RED -> (x = 1)
				        case Color.GREEN -> (x = 2)
				        case Color.BLUE -> (x = 3)
				    return "§x §y"
				say §{f(Color.RED)} §{f(Color.BLUE)}
			""",
			color,
			expected = listOf("say 1 1 3 3"),
		)
		assertFileErrors(
			"User" to """
				fun f(color: Color) -> int:
				    val x: int
				    val y = when color:
				        case Color.RED -> (x = 1)
				        case Color.GREEN, Color.BLUE -> 2
				    return x + y
				fun g(color: Color) -> int:
				    val x: int
				    when color:
				        case Color.RED, Color.GREEN, Color.BLUE:
				            § x = 1
				    return x
			""",
			color,
			expected = listOf(
				fileError("User", 6, ErrorKind.UNASSIGNED_VARIABLE, "x"),
				fileError("User", 12, ErrorKind.UNASSIGNED_VARIABLE, "x"),
			),
		)
	}

	@Test
	fun `要素を作っている途中の when では、どの値も選ばずに先へ進まない`() = assertRuns(
		"User" to "try:\n    say §{Early.A.name}\ncatch (e: Exception):\n    say caught",
		"Early" to """
			enum:
			    A, B;
			    constructor():
			        val number = 1 + when this:
			            case A -> 1
			            case B -> 2
			        say §number
		""",
		expected = listOf("say caught"),
	)
}

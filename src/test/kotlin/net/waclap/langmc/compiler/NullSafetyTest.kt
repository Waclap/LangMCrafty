// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import net.waclap.mcvm.interpreter.McvmRuntimeException

/** nullable 型と、null を扱う演算子のテスト。 */
class NullSafetyTest : ClassTestKit() {
	private val node = "Node" to """
		class open:
		    var next: Node? = null
		    var count: int = 0
		    val name: string
		    constructor(name: string, next: Node? = null):
		        § this.name = name
		        § this.next = next
		    fun find(other: Node?) -> Node?:
		        say find
		        return other
	"""

	@Test
	fun `変数、フィールド、引数、戻り値で null を受け渡す`() = assertCommands(
		"""
			fun echo(value: Node?) -> Node?:
			    return value
			fun nothing(value: Node? = null) -> Node?:
			    return null
			fun both() -> Node?, int, Node?:
			    return null, 1, new Node("b")
			val a: Node? = null
			val b: Node? = new Node("b")
			var c: Node?
			§ c = b
			say §{a??} §{b??} §{c??}
			§ c = null
			say §{c??} §{echo(a)??} §{echo(b)??} §{echo(new Node("c"))??} §{echo(null)??} §{nothing()??}
			val node = new Node("d", b)
			say §{node.next??} §{new Node("e").next??} §{node.find(null)??} §{node.find(node)??}
			§ node.next = null
			say §{node.next??} §{(node.next = b)??} §{node.next??}
			val x, y, z = both()
			say §{x??} §y §{z??}
			val chosen = y == 1 ? node : null
			val other = if (y == 2) new Node("f") else a
			val third = when y:
			    case 1 -> null
			    else -> node
			say §{chosen??} §{other??} §{third??}
			§ null
			§ node.find(null)
		""",
		"say true false false",
		"say true true false false true true",
		"say find", "say find",
		"say false true true false",
		"say true false false",
		"say true 1 false",
		"say false true true",
		"say find",
		others = arrayOf(node),
	)

	@Test
	fun `null と比べる書き方は、どれも equals を呼ばずに null かどうかを調べる`() = assertCommands(
		"""
			class:
			    fun override operator equals(other: Object) -> bool:
			        say equals
			        return true
			val a: Test? = null
			val b = new Test()
			say §{a??} §{a == null} §{null == a} §{a != null} §{null != a}
			say §{b??} §{b == null} §{null == b} §{b != null} §{null != b}
			say §{null == null} §{null != null} §{null??}
			if a??:
			    say if
			while b??:
			    say while
			when b:
			    case null:
			        say null
			    else:
			        say else
			when a:
			    case null:
			        say null
		""",
		"say true true true false false",
		"say false false false true true",
		"say true false true",
		"say if",
		"say else",
		"say null",
	)

	@Test
	fun `「？？」を、「==」と同じ優先順位の、続けて書けない演算子として読む`() {
		assertCommands(
			"""
				class:
				    pass
				val a: Test? = null
				val b: Test? = new Test()
				say §{a?? && b??} §{a?? || b??} §{a?? ? 1 : 2} §{b?? ? 1 : 2}
			""",
			"say false true 1 2",
		)
		assertErrors(
			"""
				class:
				    pass
				val a: Test? = null
				§ a?? == true
				§ a == a??
				§ a????
				§ 1 + 1??
				§ 1 < 2??
			""",
			error(4, ErrorKind.CHAINED_COMPARISON, "=="),
			error(5, ErrorKind.CHAINED_COMPARISON, "??"),
			error(6, ErrorKind.CHAINED_COMPARISON, "??"),
			error(7, ErrorKind.INVALID_OPERAND, "??", "int"),
			error(8, ErrorKind.INVALID_OPERAND, "??", "bool"),
		)
		assertErrors("val a: Test? = null\n§ !a??\nclass:\n    pass", error(2, ErrorKind.INVALID_OPERAND, "!", "Test?"))
	}

	@Test
	fun `null を入れられない場所での、null と nullable 型の値をエラーにする`() = assertErrors(
		"""
			fun f(value: Node) -> Node:
			    return null
			fun g(value: Node?, count: int = null) -> Node:
			    return value
			val a: Node? = null
			val b: Node = null
			val c: Node = a
			var d = new Node("d")
			§ d = a
			§ d = null
			§ f(a)
			§ f(null)
			§ g(null, 1)
			val e: int = null
			val h: string = null
			val i: Node = true ? d : null
			§ new Node(null)
		""",
		error(2, ErrorKind.TYPE_MISMATCH, "Node", "null"),
		error(3, ErrorKind.TYPE_MISMATCH, "int", "null"),
		error(4, ErrorKind.TYPE_MISMATCH, "Node", "Node?"),
		error(6, ErrorKind.TYPE_MISMATCH, "Node", "null"),
		error(7, ErrorKind.TYPE_MISMATCH, "Node", "Node?"),
		error(9, ErrorKind.TYPE_MISMATCH, "Node", "Node?"),
		error(10, ErrorKind.TYPE_MISMATCH, "Node", "null"),
		error(11, ErrorKind.TYPE_MISMATCH, "Node", "Node?"),
		error(12, ErrorKind.TYPE_MISMATCH, "Node", "null"),
		error(14, ErrorKind.TYPE_MISMATCH, "int", "null"),
		error(15, ErrorKind.TYPE_MISMATCH, "string", "null"),
		error(16, ErrorKind.TYPE_MISMATCH, "Node", "Node?"),
		error(17, ErrorKind.TYPE_MISMATCH, "string", "null"),
		others = arrayOf(node),
	)

	@Test
	fun `プリミティブ型の「？」と、型の無い null での初期化を、使う場所にエラーを追加せずに報告する`() = assertErrors(
		"""
			class:
			    val x = null
			    val y: string? = ""
			    fun f(a: int?) -> bool?:
			        return a
			val a: int? = null
			val b = null
			val c = true ? null : null
			§ print(a + b)
			§ b.x
			§ new Test().x.y
			const D = null
		""",
		error(2, ErrorKind.UNKNOWN_NULL_TYPE, "x"),
		error(3, ErrorKind.NULLABLE_PRIMITIVE, "string"),
		error(4, ErrorKind.NULLABLE_PRIMITIVE, "bool"),
		error(4, ErrorKind.NULLABLE_PRIMITIVE, "int"),
		error(6, ErrorKind.NULLABLE_PRIMITIVE, "int"),
		error(7, ErrorKind.UNKNOWN_NULL_TYPE, "b"),
		error(8, ErrorKind.UNKNOWN_NULL_TYPE, "c"),
		error(12, ErrorKind.NOT_CONSTANT),
	)

	@Test
	fun `null を確認していない値のメンバーの使用と埋め込みを、エラーにする`() = assertErrors(
		"""
			val a: Node? = null
			§ a.name
			§ a.find(null)
			§ a.count = 1
			§ a.count++
			§ a.next.next
			§ null.name
			say §a
			say §{null}
			§ print("§{a}")
			§ print(a)
			§ print(null)
			§ new Node("b").next.name
			§ a.missing
		""",
		error(2, ErrorKind.NULLABLE_VALUE, "Node?"),
		error(3, ErrorKind.NULLABLE_VALUE, "Node?"),
		error(4, ErrorKind.NULLABLE_VALUE, "Node?"),
		error(5, ErrorKind.NULLABLE_VALUE, "Node?"),
		error(6, ErrorKind.NULLABLE_VALUE, "Node?"),
		error(7, ErrorKind.NULLABLE_VALUE, "null"),
		error(8, ErrorKind.NULLABLE_VALUE, "Node?"),
		error(9, ErrorKind.NULLABLE_VALUE, "null"),
		error(10, ErrorKind.NULLABLE_VALUE, "Node?"),
		error(11, ErrorKind.NULLABLE_VALUE, "Node?"),
		error(12, ErrorKind.NULLABLE_VALUE, "null"),
		error(13, ErrorKind.NULLABLE_VALUE, "Node?"),
		error(14, ErrorKind.NULLABLE_VALUE, "Node?"),
		others = arrayOf(node),
	)

	@Test
	fun `null とプリミティブ型の比較や、null の計算を、エラーにする`() = assertErrors(
		"""
			val a: Node? = null
			§ 1 == null
			§ null != "a"
			§ a == 1
			§ null + null
			§ a < null
			when 1:
			    case null:
			        pass
			if null:
			    pass
			§ -null
		""",
		error(2, ErrorKind.INVALID_OPERANDS, "==", "int", "null"),
		error(3, ErrorKind.INVALID_OPERANDS, "!=", "null", "string"),
		error(4, ErrorKind.INVALID_OPERANDS, "==", "Node?", "int"),
		error(5, ErrorKind.INVALID_OPERANDS, "+", "null", "null"),
		error(6, ErrorKind.INVALID_OPERANDS, "<", "Node?", "null"),
		error(8, ErrorKind.INVALID_OPERANDS, "==", "int", "null"),
		error(10, ErrorKind.TYPE_MISMATCH, "bool", "null"),
		error(12, ErrorKind.INVALID_OPERAND, "-", "null"),
		others = arrayOf(node),
	)

	@Test
	fun `子クラスの nullable 型の値を、親クラスの nullable 型にだけ変換する`() {
		val leaf = "Leaf" to "class:\n    L extends Node\n    constructor():\n        § super(\"leaf\")"
		assertCommands(
			"""
				val leaf: Leaf? = new Leaf()
				val a: Node? = leaf
				val b: Node? = new Leaf()
				val c = true ? leaf : new Node("n")
				val d: Node? = c
				say §{a??} §{b??} §{d??}
			""",
			"say false false false",
			others = arrayOf(node, leaf),
		)
		assertErrors(
			"val leaf: Leaf? = null\nval a: Node = leaf\nval b: Node? = null\nval c: Leaf? = b\nval d: Node = true ? leaf : new Node(\"n\")",
			error(2, ErrorKind.TYPE_MISMATCH, "Node", "Leaf?"),
			error(4, ErrorKind.TYPE_MISMATCH, "Leaf?", "Node?"),
			error(5, ErrorKind.TYPE_MISMATCH, "Node", "Node?"),
			others = arrayOf(node, leaf),
		)
	}

	@Test
	fun `戻り値から null を除いた上書きを、すべての型の値から実行する`() {
		val values = arrayOf(
			"V" to "class open:\n    val text: string = \"v\"",
			"W" to "class:\n    L extends V",
			"I" to "interface:\n    fun make(value: V?) -> V?",
			"A" to "class open:\n    fun open make(value: V?) -> V?:\n        return value",
		)
		assertRuns(
			"User" to """
				val b = new B()
				val a: A = b
				val i: I = b
				say §{b.make(null).text} §{a.make(null)??} §{i.make(null)??} §{new A().make(null)??}
				val c: A = new C()
				say §{c.make(null)??} §{new C().make(null).text}
			""",
			*values,
			"B" to "class:\n    L extends A I\n    fun override make(value: V?) -> V:\n        return new V()",
			"C" to "class:\n    L extends A\n    fun override make(value: V?) -> W:\n        return new W()",
			expected = listOf("say v false false true", "say false v"),
		)
		assertFileErrors(
			*values,
			"P" to "class open:\n    fun open f(value: V?) -> V:\n        return new V()",
			"Q" to "class:\n    L extends P\n    fun override f(value: V?) -> V?:\n        return value",
			"R" to "class:\n    L extends P\n    fun override f(value: V) -> V:\n        return value",
			expected = listOf(
				fileError("Q", 3, ErrorKind.OVERRIDE_MISMATCH, "f", "P", "f(value: V?) -> V"),
				fileError("R", 3, ErrorKind.OVERRIDE_MISMATCH, "f", "P", "f(value: V?) -> V"),
			),
		)
	}

	@Test
	fun `行末の nullable 型の戻り値の後に、ブロックの「：」を書く`() {
		assertCommands(
			"""
				fun a() -> Node?:
				    return null
				fun b() -> int, Node? :
				    return 1, null
				fun c() -> Node?, int:
				    return null, 2
				val x, y = b()
				val z, w = c()
				say §{a()??} §x §{y??} §{z??} §w
			""",
			"say true 1 true true 2",
			others = arrayOf(node),
		)
		for (header in listOf("fun f() -> Node?: say a", "fun f() -> Node? : say a", "fun f() -> Node?, int: say a")) {
			assertErrors(header, error(1, ErrorKind.BLOCK_ON_SAME_LINE), others = arrayOf(node))
		}
		assertErrors("val a: Node?: = null", error(1, ErrorKind.UNEXPECTED_TOKEN, "?:"), others = arrayOf(node))
	}

	@Test
	fun `null を入れられるフィールドは、値を入れる前に読み取っても例外にならない`() = assertCommands(
		"§ new Child()",
		"say true",
		others = arrayOf(
			node,
			"Parent" to "class open:\n    constructor():\n        § show()\n    fun open show():\n        pass",
			"Child" to "class:\n    L extends Parent\n    val node: Node? = new Node(\"a\")\n    fun override show():\n        say §{node??}",
		),
	)

	/** 評価したことを say で知らせる関数。 */
	private val tracing = """
		fun trace(value: int) -> int:
		    say trace §value
		    return value
		fun node(name: string) -> Node?:
		    say node §name
		    return new Node(name)
		val none: Node? = null
		val some: Node? = new Node("some")
	""".trimIndent()

	private fun traced(source: String) = "$tracing\n${source.trimIndent()}"

	private val tracedNode = "Node" to """
		class open:
		    var next: Node? = null
		    var count: int = 3
		    var big: long = 5L
		    var ratio: double = 1.25
		    val name: string
		    constructor(name: string):
		        § this.name = name
		    fun add(value: int) -> int:
		        § count = count + value
		        return count
		    fun self() -> Node:
		        say self
		        return this
		    fun nothing(value: int):
		        say nothing §value
		    fun both(value: int) -> int, string:
		        say both §value
		        return value, "b"
	"""

	@Test
	fun `「？．」は、値が null なら、メンバーと引数を実行しない`() = assertCommands(
		traced(
			"""
				§ none?.add(trace(1))
				§ none?.nothing(trace(2))
				§ none?.both(trace(3))
				§ none?.count
				say §{none?.self()??} §{none?.next??}
				§ some?.add(trace(4))
				§ some?.nothing(trace(5))
				§ some?.both(trace(6))
				§ some?.count
				say §{some?.self()??} §{some?.next??} §{some?.count ?: 0}
				§ node("a")?.nothing(1)
				§ true ? some?.nothing(8) : none?.nothing(9)
			""",
		),
		"say true true",
		"say trace 4", "say trace 5", "say nothing 5", "say trace 6", "say both 6",
		"say self", "say false true 7",
		"say node a", "say nothing 1", "say nothing 8",
		others = arrayOf(tracedNode),
	)

	@Test
	fun `「？．」を続けて書くと、途中の null で残りのメンバーを使わない`() = assertCommands(
		traced(
			"""
				say §{some?.self()?.next?.self()??} §{none?.self()?.self()??}
				val last = new Node("last")
				val first = new Node("first")
				§ first.next = last
				say §{first.next?.name ?: "none"} §{first.next?.next?.name ?: "none"}
				say §{(some?.self() ?: last).name}
			""",
		),
		"say self", "say true true",
		"say last none",
		"say self", "say some",
		others = arrayOf(tracedNode),
	)

	@Test
	fun `「？：」は、左側が null のときだけ右側を実行し、両側の型を揃える`() = assertCommands(
		traced(
			"""
				say §{none?.count ?: trace(1)} §{some?.count ?: trace(2)}
				say §{(none ?: node("b"))??} §{(some ?: node("c"))??}
				say §{none?.count ?: 1.5} §{some?.count ?: 1.5} §{none?.big ?: 1l} §{some?.ratio ?: 0} §{none?.ratio ?: 2}
				val a: Node = none ?: some ?: new Node("d")
				val b = none ?: new Node("e")
				val c = none ?: null
				val d = null ?: new Node("f")
				say §{a.name} §{b.name} §{c??} §{d.name}
				say §{none?.name ?: "x" + "y"} §{none?.count ?: 1 + 2 < 4}
				§ none?.count ?: trace(3)
				§ some?.self() ?: node("g")
				val x: double = none?.count ?: 7
				say §x
			""",
		),
		"say trace 1", "say 1 3",
		"say node b", "say false false",
		"say 1.5 3.0 1 1.25 2.0",
		"say some e true f",
		"say xy true",
		"say trace 3", "say self", "say 7.0",
		others = arrayOf(tracedNode),
	)

	@Test
	fun `「？：」の両側を、共通の親クラスの型にする`() = assertCommands(
		"""
			val leaf: Leaf? = null
			val a = leaf ?: new Node("a")
			val b: Node = new Leaf() ?: new Node("b")
			val c: Node = leaf ?: new Other()
			say §{a.name} §{b.name} §{c.name}
		""",
		"say a leaf other",
		others = arrayOf(
			node,
			"Leaf" to "class:\n    L extends Node\n    constructor():\n        § super(\"leaf\")",
			"Other" to "class:\n    L extends Node\n    constructor():\n        § super(\"other\")",
		),
	)

	@Test
	fun `結果がプリミティブ型の「？．」は、「？：」の左側と、結果を捨てる文でだけ使える`() = assertErrors(
		"""
			val a: Node? = null
			val x = a?.count
			say §{a?.count}
			§ print(a?.name)
			§ a?.count + 1
			if a?.count == 1:
			    pass
			val y: int = true ? a?.count : 1
			§ a?.count??
			val z = a?.count ?: a?.count
			val w, v = a?.both()
			val u = a?.nothing()
			§ a?.count
			§ a?.both()
			§ a?.nothing()
			return a?.count
		""",
		error(2, ErrorKind.MISSING_NULL_VALUE),
		error(3, ErrorKind.MISSING_NULL_VALUE),
		error(4, ErrorKind.MISSING_NULL_VALUE),
		error(5, ErrorKind.MISSING_NULL_VALUE),
		error(6, ErrorKind.MISSING_NULL_VALUE),
		error(8, ErrorKind.MISSING_NULL_VALUE),
		error(9, ErrorKind.MISSING_NULL_VALUE),
		error(10, ErrorKind.MISSING_NULL_VALUE),
		error(11, ErrorKind.NULLABLE_VALUE, "Node?"),
		error(12, ErrorKind.NO_RETURN_VALUE),
		error(16, ErrorKind.MISSING_NULL_VALUE),
		others = arrayOf(
			"Node" to "class:\n    var count: int = 0\n    val name: string = \"\"\n    fun both() -> int, int:\n        return 1, 2\n" +
				"    fun nothing():\n        pass",
		),
	)

	@Test
	fun `「？．」と「？：」を使えない値と、合わない型をエラーにする`() = assertErrors(
		"""
			val a: Node? = null
			§ 1?.count
			§ 1.5?.format(1)
			§ 1 ?: 2
			§ a ?: 1
			§ a?.count ?: "a"
			§ a?.count ?: a
			§ a ?: new Other()
			§ null?.count
			§ a?.missing
			§ a?.find(1, 2)
			§ a?.next.name
			val b: Node = a ?: null
			§ Node?.main()
			§ a?.count ?: 1 ?: 2
			§ null ?: 1
		""",
		error(2, ErrorKind.INVALID_OPERAND, "?.", "int"),
		error(3, ErrorKind.INVALID_OPERAND, "?.", "float"),
		error(4, ErrorKind.INVALID_OPERAND, "?:", "int"),
		error(5, ErrorKind.INVALID_OPERANDS, "?:", "Node?", "int"),
		error(6, ErrorKind.INVALID_OPERANDS, "?:", "int", "string"),
		error(7, ErrorKind.INVALID_OPERANDS, "?:", "int", "Node?"),
		error(8, ErrorKind.INVALID_OPERANDS, "?:", "Node?", "Other"),
		error(9, ErrorKind.NULLABLE_VALUE, "null"),
		error(10, ErrorKind.UNKNOWN_MEMBER, "Node", "missing"),
		error(11, ErrorKind.TOO_MANY_ARGUMENTS, "find", "1", "2"),
		error(12, ErrorKind.NULLABLE_VALUE, "Node?"),
		error(13, ErrorKind.TYPE_MISMATCH, "Node", "Node?"),
		error(14, ErrorKind.UNKNOWN_VARIABLE, "Node"),
		error(15, ErrorKind.INVALID_OPERAND, "?:", "int"),
		error(16, ErrorKind.INVALID_OPERANDS, "?:", "null", "int"),
		others = arrayOf(node, "Other" to "class:\n    pass"),
	)

	@Test
	fun `「？．」のメンバーには代入できない`() {
		for ((statement, operator) in mapOf("a?.count = 1" to "=", "a?.count += 1" to "+=", "a?.count++" to "++", "++a?.count" to "++")) {
			assertErrors(
				"val a: Node? = null\n§ $statement",
				error(2, ErrorKind.INVALID_ASSIGNMENT_TARGET, operator),
				others = arrayOf(node),
			)
		}
		assertErrors("val a: Node? = null\n§ a?.next.count = 1", error(2, ErrorKind.NULLABLE_VALUE, "Node?"), others = arrayOf(node))
	}

	@Test
	fun `「？．」の引数と「？：」の右側での代入を、実行されないことがあるものとして調べる`() = assertErrors(
		"""
			val a: Node? = new Node("a")
			var x: Node?
			var y: int
			§ a?.find((x = null))
			§ a?.count ?: (y = 1)
			say §{x??}
			say §y
			const C = null ?: a
			const D = a?.count ?: 1
		""",
		error(6, ErrorKind.UNASSIGNED_VARIABLE, "x"),
		error(7, ErrorKind.UNASSIGNED_VARIABLE, "y"),
		error(8, ErrorKind.NOT_CONSTANT),
		error(9, ErrorKind.NOT_CONSTANT),
		others = arrayOf(node),
	)

	@Test
	fun `null ではないと確認した範囲で、null を入れられない型として扱う`() = assertCommands(
		"""
			fun branch(a: Node?) -> string:
			    if a??:
			        return "null"
			    elif a.count == 1:
			        return "one " + a.name
			    else:
			        return a.name
			fun both(a: Node?, b: Node?) -> string:
			    if a != null && b != null && a.name == b.name:
			        return a.name + b.name
			    if a?? || b?? || a.count > b.count:
			        return "none"
			    return a.name + "," + b.name
			fun inverted(a: Node?) -> string:
			    if !(a?? || a.name == "x"):
			        return a.name
			    if !!(null != a):
			        return "x"
			    return "null"
			fun nested(a: Node?) -> Node:
			    if a == null:
			        if true:
			            return new Node("new")
			        else:
			            return new Node("other")
			    return a
			fun chosen(a: Node?) -> string:
			    val x = a?? ? "null" : a.name
			    val y = if (a != null) a.name else "null"
			    val z = a?? || a.count == 0 && a.name != "" ? 1 : a.count
			    return "§x§y§z"
			val a = new Node("a")
			val b = new Node("b")
			§ b.count = 1
			say §{branch(null)} §{branch(a)} §{branch(b)}
			say §{both(a, null)} §{both(a, a)} §{both(b, a)} §{both(a, b)}
			say §{inverted(null)} §{inverted(a)} §{inverted(new Node("x"))}
			say §{nested(null).name} §{nested(a).name}
			say §{chosen(null)} §{chosen(b)}
		""",
		"say null a one b",
		"say none aa none a,b",
		"say null a x",
		"say new a",
		"say nullnull1 bb1",
		others = arrayOf(node),
	)

	@Test
	fun `ループの条件と、抜けた後の処理で、null を入れられない型として扱う`() = assertCommands(
		"""
			val c = new Node("c")
			val b = new Node("b", c)
			var a: Node? = new Node("a", b)
			while a != null:
			    say §{a.name}
			    § a = a.next
			§ a = b
			while true:
			    if a??:
			        break
			    say §{a.name}
			    § a = a.next
			var i = 0
			val list: Node? = c
			while i < 2:
			    § i++
			    if list?? || i == 1:
			        continue
			    say §{list.name} §i
			while a??:
			    § a = b
			say §{a.name}
			while true:
			    if a != null:
			        break
			say §{a.name}
			when i:
			    case 1:
			        return 0
			    case 2:
			        if list??:
			            return 0
			    else:
			        if list == null:
			            return 0
			say §{list.name}
		""",
		"say a", "say b", "say c",
		"say b", "say c",
		"say c 2", "say b", "say b", "say c",
		others = arrayOf(node),
	)

	@Test
	fun `execute 的構文の中と後で、確認した値を null を入れられない型として扱う`() {
		val source = """
			val a: Node? = new Node("a")
			val b: Node? = new Node("b")
			if a??:
			    return 0
			as("@a"):
			    if b??:
			        continue
			    say §{a.name} §{b.name}
			say §{a.name}
		""".trimIndent()
		val kit = ScriptTestKit()
		kit.expansions["as @a"] = ScriptTestKit.Expansion.Targets("x", "y")
		assertEquals(emptyList(), kit.compile(kit.project("lmc/p", "Test" to source, node.first to node.second.trimIndent())).values.single())
		kit.vm.confirm()
		kit.vm.invokeStatic("Test", "main()I")
		assertEquals(listOf("say a b", "say a b", "say a"), kit.commands.map { it.substring(it.indexOf("say")) })
	}

	@Test
	fun `確認が成り立たなくなった場所では、nullable 型として扱う`() {
		val sources = mapOf(
			// 確認していない分岐と、確認の範囲の外。
			"if a??:\n    § a.name" to listOf(2),
			"if a != null:\n    pass\nelse:\n    § a.name\n§ a.name" to listOf(4, 5),
			"if a != null || b != null:\n    § a.name" to listOf(2),
			"if a?? && b??:\n    return 0\n§ a.name" to listOf(3),
			"§ a != null || a.count == 1\n§ a.name" to listOf(1, 2),
			"§ a?? ? a.count : 1\n§ a.name" to listOf(1, 2),
			"if a != null && b?? || c??:\n    § a.name" to listOf(2),
			"if a??:\n    if b??:\n        return 0\n§ a.name" to listOf(4),
			"while a??:\n    break\n§ a.name" to listOf(3),
			"while a != null:\n    pass\n§ a.name" to listOf(3),
			"while true:\n    if a != null:\n        break\n    if b??:\n        break\n§ a.name" to listOf(6),
			"when 1:\n    case 1:\n        if a??:\n            return 0\n§ a.name" to listOf(5),
			"as(\"@a\"):\n    if a??:\n        return 0\n§ a.name" to listOf(4),
			// 書き換えた後。
			"if a != null:\n    § a = b\n    § a.name" to listOf(3),
			"if a != null:\n    § a = new Node(\"b\")\n    § a.name" to listOf(3),
			"if a != null && (a = b)?? && a.count == 1:\n    § a.name" to listOf(1, 2),
			"if a??:\n    return 0\nif b??:\n    § a = null\n§ a.name" to listOf(5),
			"if a??:\n    return 0\n§ print((a = null)?? ? a.count : a.count)" to listOf(3),
			"if a??:\n    return 0\n§ true || (a = null)??\n§ a.name" to listOf(4),
			"if a??:\n    return 0\n§ b ?: (a = null)\n§ a.name" to listOf(4),
			"if a??:\n    return 0\n§ b?.find((a = null))\n§ a.name" to listOf(4),
			// 2 回目以降の実行。
			"if a??:\n    return 0\nwhile b??:\n    § a.name\n    § a = null" to listOf(4),
			"if a??:\n    return 0\nwhile a.count == 1:\n    if b??:\n        § a = b" to listOf(3),
			"if a??:\n    return 0\nwhile (a = b)??:\n    pass\n§ a.name" to listOf(5),
			"if a??:\n    return 0\nas(\"@a\"):\n    § a.name\n    when 1:\n        case 1:\n            say §{(a = null)??}\n§ a.name" to listOf(4, 8),
			// 実行と違う順で調べる式。
			"if a??:\n    return 0\n§ ((a = null)?? ? 1 : 2) + a.count" to listOf(3),
			"if a??:\n    return 0\n§ max((a = null)?? ? 1 : 2, a.count)" to listOf(3),
			"if a??:\n    return 0\nwhen (a = null)?? ? 1 : 2:\n    case a.count:\n        pass" to listOf(4),
			"if a??:\n    return 0\nwhen 1:\n    case (a = null)?? ? 1 : 2, a.count:\n        § a.name\n§ a.name" to listOf(4, 5, 6),
			// フィールドと、式の値。
			"if h.next != null:\n    § h.next.name" to listOf(2),
			"if h.next??:\n    return 0\n§ h.next.name" to listOf(3),
			"if (a = b) != null:\n    § a.name" to listOf(2),
		)
		val declarations = "var a: Node? = null\nvar b: Node? = null\nval c: Node? = null\nval h = new Node(\"h\")\n"
		for ((source, lines) in sources) {
			assertErrors(
				declarations + source,
				*lines.map { error(it + 4, ErrorKind.NULLABLE_VALUE, "Node?") }.toTypedArray(),
				others = arrayOf(node),
			)
		}
		assertErrors(
			"class:\n    val next: Test? = null\n    fun f():\n        if next != null:\n            § next.f()\n        if this.next??:\n" +
				"            return\n        § next.f()",
			error(5, ErrorKind.NULLABLE_VALUE, "Test?"),
			error(8, ErrorKind.NULLABLE_VALUE, "Test?"),
		)
	}

	@Test
	fun `実行と違う順で調べる式でも、前に書いた確認と、後に書いた代入を正しく扱う`() = assertCommands(
		"""
			var a: Node? = new Node("a")
			if a??:
			    return 0
			§ a.count = 5
			say §{1 + a.count} §{(a.count == 5 ? 1 : 2) + a.count} §{(a?? ? 1 : 2) + a.count}
			say §{max(a.count > 1 ? 1 : 2, ((a = null)?? ? 3.5 : 1.0))}
			§ a = new Node("b")
			when a?? ? 1 : 2:
			    case a?? ? 1 : 2, a?.count ?: 3:
			        say matched
		""",
		"say 6 6 7", "say 3.5", "say matched",
		others = arrayOf(node),
	)

	@Test
	fun `確認の書かれた行に間違いがあるとき、確認した値の使用にエラーを追加しない`() {
		val sources = mapOf(
			"if a != nul:\n    § a.name" to error(2, ErrorKind.UNKNOWN_VARIABLE, "nul"),
			"if a == null return\n§ a.name" to error(2, ErrorKind.MISSING_BLOCK_COLON),
			"while a != null && missing:\n    § a.name" to error(2, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			"if a??:\n    break\n§ a.name" to error(3, ErrorKind.JUMP_OUTSIDE_LOOP, "break"),
			"if a??:\n    return missing\n§ a.name" to error(3, ErrorKind.UNKNOWN_VARIABLE, "missing"),
		)
		for ((source, expected) in sources) {
			assertErrors("val a: Node? = null\n$source", expected, others = arrayOf(node))
		}
		assertErrors(
			"val a = 1\nif a == missing:\n    val b: string = a",
			error(2, ErrorKind.UNKNOWN_VARIABLE, "missing"),
			error(3, ErrorKind.TYPE_MISMATCH, "string", "int"),
		)
	}

	private val shapes = arrayOf(
		"Shape" to "class open:\n    val name: string = \"shape\"",
		"Circle" to "class open:\n    L extends Shape Sized\n    val radius: int = 2\n    fun override size() -> int:\n        return radius",
		"Ring" to "class:\n    L extends Circle\n    val hole: int = 1",
		"Square" to "class:\n    L extends Shape\n    val side: int = 3",
		"Sized" to "interface:\n    fun size() -> int",
	)

	@Test
	fun `is と !is で、値のクラスが、書いたクラスかその子クラスかを調べる`() = assertCommands(
		"""
			fun check(x: Shape?) -> string:
			    return "§{x is Shape} §{x is Circle} §{x is Ring} §{x is Square} §{x !is Circle}"
			say §{check(new Shape())}
			say §{check(new Circle())}
			say §{check(new Ring())}
			say §{check(new Square())}
			say §{check(null)}
			val a: Sized = new Ring()
			val b = new Shape()
			say §{a is Ring} §{a is Shape} §{a is Square} §{b is Shape} §{null is Shape} §{(b) !is Ring}
			val x = a is Ring ? 1 : 2
			val y = b is Ring || a is Circle && !(b !is Shape) ? 1 : 2
			say §x §y
		""",
		"say true false false false true",
		"say true true false false false",
		"say true true true false false",
		"say true false false true true",
		"say false false false false true",
		"say true true false true false true",
		"say 1 1",
		others = shapes,
	)

	@Test
	fun `is で確認した範囲で、確認した型として扱う`() = assertCommands(
		"""
			fun describe(x: Shape?) -> string:
			    if x is Ring:
			        return "ring §{x.hole} §{x.radius}"
			    elif x is Circle && x.radius == 2:
			        return "circle §{x.size()}"
			    if x !is Square:
			        return x?.name ?: "null"
			    return "square §{x.side}"
			fun radius(x: Shape) -> int:
			    if !(x is Circle):
			        return x is Square ? x.side : 0
			    if x is Shape:
			        return x.radius
			    return -1
			fun merge(x: Shape?) -> string:
			    if x is Circle:
			        if x is Ring:
			            say §{x.hole}
			        return "§{x.radius}"
			    elif x is Square:
			        say square
			    else:
			        return "none"
			    return x.name
			fun both(x: Shape?, n: int) -> string:
			    when n:
			        case 1:
			            if x !is Circle:
			                return "a"
			        else:
			            if x !is Square:
			                return "b"
			    return x.name
			say §{describe(new Ring())}, §{describe(new Circle())}, §{describe(new Square())}, §{describe(new Shape())}, §{describe(null)}
			say §{radius(new Ring())} §{radius(new Square())} §{radius(new Shape())}
			say §{merge(new Ring())} §{merge(new Square())} §{merge(null)}
			say §{both(new Ring(), 1)} §{both(new Square(), 2)} §{both(new Ring(), 2)}
		""",
		"say ring 1 2, circle 2, square 3, shape, null",
		"say 2 3 0",
		"say 1", "say square", "say 2 shape none",
		"say shape shape b",
		others = shapes,
	)

	@Test
	fun `case is に合った値を、その中で、確認した型として扱う`() = assertCommands(
		"""
			fun describe(x: Shape?) -> string:
			    when x:
			        case null:
			            return "null"
			        case is Ring:
			            return "ring §{x.hole}"
			        case is Square, is Circle:
			            return x is Circle ? "circle §{x.radius}" : "square"
			        else:
			            return "other"
			fun value(x: Shape) -> int:
			    val size = when x:
			        case is Circle -> x.radius
			        case is Square -> x.side
			        else -> 0
			    return size
			say §{describe(null)}, §{describe(new Ring())}, §{describe(new Circle())}, §{describe(new Square())}, §{describe(new Shape())}
			say §{value(new Ring())} §{value(new Square())} §{value(new Shape())}
			when new Circle():
			    case is Shape:
			        say matched
		""",
		"say null, ring 1, circle 2, square, other",
		"say 2 3 0",
		"say matched",
		others = shapes,
	)

	@Test
	fun `クラスへのキャストで、同じインスタンスを、書いた型の値として使う`() = assertCommands(
		"""
			val a: Shape = new Ring()
			val b: Shape? = new Square()
			val c: Shape? = null
			val d: Sized = new Ring()
			say §{((Ring) a).hole} §{((Circle) (a)).radius} §{((Ring) d).hole}
			say §{((Square?) b)?.side ?: 0} §{((Square?) c)??} §{((Shape?) null)??} §{((Shape) new Ring()).name}
			val e = (Shape) (Circle) a
			say §{e is Ring} §{(b is Square ? (Square) b : new Square()).side}
			fun self(x: Shape) -> Shape:
			    return (Shape) x
			say §{((Ring) self(a)).hole} §{((Ring) if (true) a else b ?: a).hole}
		""",
		"say 1 2 1",
		"say 3 true true shape",
		"say true 3",
		"say 1 1",
		others = shapes,
	)

	@Test
	fun `指定したクラスのインスタンスではない値のキャストで、ClassCastException を起こす`() {
		for (cast in listOf("(Circle) a", "(Ring?) b", "(Circle) (Shape) new Square()", "(Square) d")) {
			val kit = ScriptTestKit()
			val source = "val a: Shape = new Shape()\nval b: Shape? = new Circle()\nval d: Sized = new Ring()\nsay before\n§ $cast\nsay after"
			assertEquals(emptyList(), kit.compile(kit.project("lmc/p", "Test" to source, *shapes)).values.single(), cast)
			kit.vm.confirm()

			val exception = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic("Test", "main()I") }

			val error = kit.compiler.describe(exception)
			assertEquals("ClassCastException", error.kind)
			assertEquals(5, error.line)
			assertEquals(listOf("say before"), kit.commands)
		}
	}

	@Test
	fun `(名前) の後の符号を計算として、「（」をキャストとして読む`() {
		assertCommands("val a = 5\nsay §{(a) - 1} §{(a) + 1} §{(a) -1} §{(int) -1}", "say 4 6 4 -1")
		assertErrors(
			"val a = 1\n§ (a) (1)\n§ (a) 1\n§ (a) ~1\n§ (Test) - 1",
			error(2, ErrorKind.UNKNOWN_CLASS, "a"),
			error(3, ErrorKind.UNKNOWN_CLASS, "a"),
			error(4, ErrorKind.UNKNOWN_CLASS, "a"),
			error(5, ErrorKind.UNKNOWN_VARIABLE, "Test"),
		)
	}

	@Test
	fun `is を、「＜」と同じ優先順位の、続けて書けない演算子として読む`() {
		assertCommands(
			"""
				val a: Shape? = null
				say §{a ?: new Ring() is Ring} §{a is Ring == false} §{a !is Ring && true} §{a is Ring ? 1 : 2}
			""",
			"say true true true 2",
			others = shapes,
		)
		assertErrors(
			"""
				val a: Shape? = null
				§ a is Ring is Ring
				§ a is Ring !is Ring
				§ a is Ring < 1
				§ 1 < 2 is Ring
				§ a is
				§ a is 1
				§ a is Ring<int>
				§ a is Ring[]
			""",
			error(2, ErrorKind.CHAINED_COMPARISON, "is"),
			error(3, ErrorKind.CHAINED_COMPARISON, "!is"),
			error(4, ErrorKind.CHAINED_COMPARISON, "<"),
			error(5, ErrorKind.CHAINED_COMPARISON, "is"),
			error(6, ErrorKind.UNEXPECTED_END),
			error(7, ErrorKind.UNEXPECTED_TOKEN, "1"),
			error(8, ErrorKind.UNSUPPORTED_SYNTAX, "<"),
			error(9, ErrorKind.UNSUPPORTED_SYNTAX, "["),
			others = shapes,
		)
		assertErrors(
			"val a: Shape? = null\n§ !a is Ring\n§ a.name",
			error(2, ErrorKind.INVALID_OPERAND, "!", "Shape?"),
			error(3, ErrorKind.NULLABLE_VALUE, "Shape?"),
			others = shapes,
		)
	}

	@Test
	fun `インターフェースとプリミティブ型での型の確認とキャストを、エラーにする`() = assertErrors(
		"""
			val a = new Ring()
			val b: Shape? = a
			§ a is Sized
			§ a !is Sized
			§ (Sized) a
			§ (Sized?) a
			§ 1 is Ring
			§ a is int
			§ 1 is int
			when new Ring():
			    case is Sized:
			        pass
			    case is int:
			        pass
			when 1:
			    case is Ring:
			        pass
			    case 1:
			        pass
			§ (Ring) 1
			§ (int) a
			§ (Shape) b
			§ (Ring) null
			§ (int?) 1
			§ a is Missing
			§ (Missing) a
			const C = a is Ring
			const D = (Shape) a
		""",
		error(3, ErrorKind.INVALID_TYPE_CHECK, "Sized"),
		error(4, ErrorKind.INVALID_TYPE_CHECK, "Sized"),
		error(5, ErrorKind.INVALID_TYPE_CHECK, "Sized"),
		error(6, ErrorKind.INVALID_TYPE_CHECK, "Sized?"),
		error(7, ErrorKind.INVALID_TYPE_CHECK, "int"),
		error(8, ErrorKind.INVALID_TYPE_CHECK, "int"),
		error(9, ErrorKind.INVALID_TYPE_CHECK, "int"),
		error(11, ErrorKind.INVALID_TYPE_CHECK, "Sized"),
		error(13, ErrorKind.INVALID_TYPE_CHECK, "int"),
		error(16, ErrorKind.INVALID_TYPE_CHECK, "int"),
		error(20, ErrorKind.INVALID_CAST, "int", "Ring"),
		error(21, ErrorKind.INVALID_CAST, "Ring", "int"),
		error(22, ErrorKind.INVALID_CAST, "Shape?", "Shape"),
		error(23, ErrorKind.INVALID_CAST, "null", "Ring"),
		error(24, ErrorKind.NULLABLE_PRIMITIVE, "int"),
		error(25, ErrorKind.UNKNOWN_CLASS, "Missing"),
		error(26, ErrorKind.UNKNOWN_CLASS, "Missing"),
		error(27, ErrorKind.NOT_CONSTANT),
		error(28, ErrorKind.NOT_CONSTANT),
		others = shapes,
	)

	@Test
	fun `確認が成り立たない場所では、元の型として扱う`() {
		val sources = mapOf(
			"if x !is Ring:\n    § x.hole" to 2,
			"if x is Ring || x is Square:\n    § x.hole" to 2,
			"if x is Ring:\n    § x = new Shape()\n    § x.hole" to 3,
			"when x:\n    case is Ring, is Circle:\n        § x.hole" to 3,
			"when x:\n    case is Ring:\n        pass\n    else:\n        § x.hole" to 5,
			"when x:\n    case ((x = y)?? ? null : null):\n        pass\n    case is Ring:\n        § x.hole" to 5,
			"when x:\n    case is Ring:\n        § x = y\n        § x.hole" to 4,
			"if x is Ring:\n    while true:\n        § x.hole\n        § x = y" to 3,
		)
		for ((source, line) in sources) {
			val errors = compileErrors("Test" to "var x: Shape = new Shape()\nvar y: Shape = x\n$source", *shapes)
			val expected = error(line + 2, ErrorKind.UNKNOWN_MEMBER, "Shape", "hole")
			assertEquals(listOf(expected), errors.filter { it.kind == ErrorKind.UNKNOWN_MEMBER }, source)
		}
	}

	@Test
	fun `型の確認に間違いがあるとき、確認した値の使用にエラーを追加しない`() = assertErrors(
		"""
			val x: Shape? = null
			if x is Missing:
			    § x.missing()
			when x:
			    case is Missing:
			        § x.missing()
			    case is Sized:
			        § x.size()
			val y: Missing = (Missing) x
			§ y.missing()
			§ ((Missing) x).missing()
		""",
		error(2, ErrorKind.UNKNOWN_CLASS, "Missing"),
		error(5, ErrorKind.UNKNOWN_CLASS, "Missing"),
		error(7, ErrorKind.INVALID_TYPE_CHECK, "Sized"),
		error(9, ErrorKind.UNKNOWN_CLASS, "Missing"),
		error(11, ErrorKind.UNKNOWN_CLASS, "Missing"),
		others = shapes,
	)
}

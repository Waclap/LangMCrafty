// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

/** 言語ガイドのデータクラスと列挙型の例と、それらを組み合わせたプロジェクト。 */
class DataAndEnumIntegrationTest : ClassTestKit() {
	private val messageType = "MessageType" to "interface:\n    fun isSafe() -> bool"
	private val type = "Type" to """
		enum:
		    L MessageType
		    ERROR, WARNING, SAFE(true);

		    val safe: bool

		    constructor(safe: bool = false):
		        § this.safe = safe

		    fun override isSafe() -> bool:
		        return safe
	"""
	private val log = "Log" to """
		data(val message: string, val type: Type = Type.ERROR):
		    fun public static getLog() -> Log:
		        return getLatestLog()
		    fun static getLatestLog() -> Log:
		        return new Log("latest", Type.WARNING)
	"""
	private val level = "Level" to """
		data(val level: int, val name: string):
		    init:
		        if name == "":
		            throw new Exception("名前がありません")
		        § this.level = max(1, level)
	"""

	@Test
	fun `言語ガイドのデータクラスと分解の例を実行する`() = assertRuns(
		"User" to """
			fun getLog() -> Log:
			    return Log.getLog()
			val (message, type) = getLog()
			tellraw @a "[§type] §message"
			val (_, second) = getLog()
			say §second
			say §{new Log("abc")} §{new Log("abc") == new Log("abc", Type.ERROR)}
		""",
		log, type, messageType,
		expected = listOf("tellraw @a \"[WARNING] latest\"", "say WARNING", "say Log(message=abc, type=ERROR) true"),
	)

	@Test
	fun `言語ガイドの init の例を実行する`() {
		assertRuns(
			"User" to """
				val first = new Level(-5, "a")
				say §first §{first.copy(level = 7)} §{first.copy(level = 0)}
				try:
				    § first.copy(name = "")
				catch (e: Exception):
				    say §{e.message}
			""",
			level,
			expected = listOf("say Level(level=1, name=a) Level(level=7, name=a) Level(level=1, name=a)", "say 名前がありません"),
		)
		assertEquals(
			ScriptError("Exception", "名前がありません", "lmc/p/Level.lmc", 4),
			load("Test" to "§ new Level(1, \"\")", level).runError(),
		)
	}

	@Test
	fun `言語ガイドの列挙型と when の例を実行する`() = assertRuns(
		"User" to """
			fun show(type: Type):
			    when type:
			        case Type.ERROR:
			            say error
			        case Type.WARNING, Type.SAFE:
			            say ok
			        else:
			            say unknown
			fun color(type: Type) -> string:
			    val color = when type:
			        case Type.ERROR -> "red"
			        case Type.WARNING -> "yellow"
			        else -> "gray"
			    return color
			fun colorOfAll(type: Type) -> string:
			    return when type:
			        case Type.ERROR -> "red"
			        case Type.WARNING -> "yellow"
			        case Type.SAFE -> "gray"
			§ show(Type.ERROR)
			§ show(Type.SAFE)
			say §{color(Type.WARNING)} §{color(Type.SAFE)} §{colorOfAll(Type.ERROR)} §{colorOfAll(Type.SAFE)}
			val message: MessageType = Type.SAFE
			say §{message.isSafe()} §{Type.ERROR.isSafe()} §{Type.ERROR.name} §{Type.SAFE.ordinal}
			say §{Type.byOrdinal(1)?.name ?: "none"} §{Type.byOrdinal(3)?.name ?: "none"}
			say §{Type.valueOf("SAFE")?.name ?: "none"} §{Type.valueOf("safe")?.name ?: "none"}
		""",
		type, messageType,
		expected = listOf("say error", "say ok", "say yellow gray red gray", "say true false ERROR 2", "say WARNING none", "say SAFE none"),
	)

	@Test
	fun `列挙型を持つデータクラスの、比較、複製、表示、分解、when を、複数のファイルで続けて使う`() = assertRuns(
		"User" to """
			import game.*
			import game.item.Rarity
			val sword = new Item("sword", Rarity.COMMON)
			val better = sword.upgrade()
			say §sword §better
			say §{sword == better} §{sword == new Item("sword")} §{sword.hash() == new Item("sword").hash()}
			val best = better.copy(owner = new Owner("alice", Rarity.LEGEND)).upgrade()
			val (name, rarity, owner) = best
			say §name §rarity §{owner?.name ?: "none"} §{Shop.price(best)} §{Shop.price(sword)}
			val label = when rarity:
			    case Rarity.COMMON -> "white"
			    case Rarity.RARE, Rarity.LEGEND -> best.owner == new Owner("alice", rarity) ? "mine" : "other"
			say §label §{best.copy() == best} §{best.copy() === best}
			val (_, next, _) = best.upgrade()
			say §{next === rarity} §best
		""",
		"game.Item" to """
			package game
			import game.item.Rarity
			data(val name: string, val rarity: Rarity = Rarity.COMMON, val owner: Owner? = null):
			    init:
			        if owner != null && rarity == Rarity.COMMON:
			            § this.rarity = Rarity.RARE
			    fun upgrade() -> Item:
			        return copy(rarity = rarity.next())
		""",
		"game.Owner" to "package game\nimport game.item.Rarity\ndata(val name: string, val favorite: Rarity)",
		"game.Shop" to """
			package game
			import game.item.Rarity
			class:
			    fun static price(item: Item) -> int:
			        val (_, rarity, owner) = item
			        val base = when rarity:
			            case Rarity.COMMON -> 1
			            case Rarity.RARE -> 10
			            case Rarity.LEGEND -> 100
			        return when owner?.favorite:
			            case null -> base
			            case Rarity.LEGEND -> base * 2
			            case Rarity.COMMON, Rarity.RARE -> base * 3
		""",
		"game.item.Rarity" to """
			package game.item
			enum:
			    COMMON, RARE, LEGEND;
			    fun next() -> Rarity:
			        return Rarity.byOrdinal(ordinal + 1) ?: this
		""",
		expected = listOf(
			"say Item(name=sword, rarity=COMMON, owner=null) Item(name=sword, rarity=RARE, owner=null)",
			"say false true true",
			"say sword LEGEND alice 200 1",
			"say mine true false",
			"say true Item(name=sword, rarity=LEGEND, owner=Owner(name=alice, favorite=LEGEND))",
		),
	)

	@Test
	fun `複数のファイルの間違いを、それぞれのファイル名と行番号で報告する`() = assertFileErrors(
		"User" to """
			val log = new Log("a", Type.INFO)
			val (message) = new Log("a")
			val color = when new Log("a").type:
			    case Type.ERROR -> "red"
		""",
		"Log" to "data(val message: string, val type: Type = Type.ERROR):\n    L extends Base",
		"Base" to "class open:\n    pass",
		type, messageType,
		"Other" to "enum:\n    L extends Base\n    A;",
		expected = listOf(
			fileError("User", 1, ErrorKind.UNKNOWN_MEMBER, "Type", "INFO"),
			fileError("User", 2, ErrorKind.WRONG_VARIABLE_COUNT, "2", "1"),
			fileError("User", 3, ErrorKind.MISSING_ENUM_CASES, "WARNING, SAFE"),
			fileError("Log", 2, ErrorKind.EXTENDS_NOT_ALLOWED, "data"),
			fileError("Other", 2, ErrorKind.EXTENDS_NOT_ALLOWED, "enum"),
		),
	)

	@Test
	fun `範囲外の構文は、コンパイルエラーのままにする`() {
		val sources = mapOf(
			"data<T>(val value: T)" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "<"),
			"data<T>(val value: T):\n    pass" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "<"),
			"for logs: (message, type)\n    say a" to error(1, ErrorKind.UNSUPPORTED_LINE, "for"),
			"§ each({ (message, type) -> 1 })" to error(1, ErrorKind.UNSUPPORTED_SYNTAX, "{"),
			"struct(val message: string):\n    init:\n        pass" to error(1, ErrorKind.UNSUPPORTED_LINE, "struct"),
			"val all = Type.entries" to error(1, ErrorKind.UNKNOWN_MEMBER, "Type", "entries"),
		)
		for ((source, expected) in sources) assertErrors(source, expected, others = arrayOf(type, messageType))
	}
}

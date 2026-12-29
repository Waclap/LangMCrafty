// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test

/** クラスの機能を組み合わせた、複数のファイルのプロジェクト。 */
class ClassIntegrationTest : ClassTestKit() {
	private val sample = listOf(
		"User" to """
			import game.*
			import game.unit.Knight
			import game.unit.Mage

			fun describe(unit: game.unit.Unit?) -> string:
			    when unit:
			        case null:
			            return "none"
			        case is Knight:
			            return "knight §{unit.armor}"
			    if unit !is Mage:
			        return "other"
			    return "mage §{unit.mana}"

			val knight = new Knight("Ann")
			val mage: game.unit.Unit = new Mage("Bob", mana = 3)
			say §{Registry.count} §{Registry.last?.name ?: "none"} §{describe(knight)}, §{describe(mage)}, §{describe(null)}
			§ knight.hit(5)
			§ mage.hit(5)
			§ mage.hit(100)
			say §knight §mage §{mage.isDead ? "dead" : "alive"}
			val target: Target = mage
			§ target.heal()
			say §{target.label} §{((Mage) mage).mana} §{Registry.describe(target)}
			say §{knight == new Knight("Ann")} §{knight === new Knight("Ann")} §{knight !== mage} §{knight != mage}
			say §{Knight.create("Eve").name} §{Mage.create("Dan").name} §{Registry.main(2)} §{Registry.count}
		""",
		"game.Rules" to """
			package game
			import game.unit.Knight
			interface:
			    const MAX_HEALTH = 20
			    const TITLE = "<§{Knight.RANK}/§{Registry.LIMIT}>"
		""",
		"game.Target" to """
			package game
			interface:
			    val label: string
			    fun heal(amount: int = Rules.MAX_HEALTH / 2) -> int
		""",
		"game.unit.Creatable" to """
			package game.unit
			interface private:
			    fun static create(name: string) -> Unit
		""",
		"game.Registry" to """
			package game
			import game.unit.*
			args: (scale: int = 1)
			class public:
			    const LIMIT = Rules.MAX_HEALTH * 5
			    var static count: int = 0
			        set private(value):
			            § field = min(value, LIMIT)
			    var static last: Unit? = null
			        set private
			    val static first: Unit = new Knight("First")
			    fun static add(unit: Unit) -> int:
			        § last = unit
			        return ++count
			    fun static describe(target: Target) -> string:
			        val name = last?.name ?: "nobody"
			        return "§{target.label} after §name of §{first.name}"
			return Registry.count * scale
		""",
		"game.unit.Unit" to """
			package game.unit
			import game.*
			class abstract:
			    L Rules Target
			    val name: string
			    var protected health: int = MAX_HEALTH
			        set(value):
			            § field = max(0, min(value, MAX_HEALTH))
			    val isDead: bool
			        get -> health == 0
			    val override label: string
			        get:
			            return "§TITLE §name"
			    constructor(name: string):
			        § this.name = name
			        § Registry.add(this)
			    fun hit(damage: int):
			        § health -= reduce(damage)
			    fun abstract protected reduce(damage: int) -> int
			    fun override heal(amount: int) -> int:
			        return health += amount
			    fun override open toString() -> string:
			        return "§name:§health"
		""",
		"game.unit.Knight" to """
			package game.unit
			class open:
			    L extends Unit Creatable
			    const RANK = "K"
			    val static private BASE_ARMOR: int = 2
			    var armor: int = BASE_ARMOR
			    constructor(name: string):
			        § super(name)
			    fun override protected reduce(damage: int) -> int:
			        return max(damage - armor, 0)
			    fun override toString() -> string:
			        return RANK + super.toString()
			    fun override operator equals(other: Object) -> bool:
			        return other is Knight && other.name == name
			    fun override hash() -> int:
			        return armor
			    fun static override create(name: string) -> Unit:
			        return new Knight(name)
		""",
		"game.unit.Mage" to """
			package game.unit
			class:
			    L extends Unit Creatable
			    val mana: int
			    constructor(name: string, mana: int = 1):
			        § super(name)
			        § this.mana = mana
			    fun override protected reduce(damage: int) -> int:
			        return damage * mana
			    fun static override create(name: string) -> Unit:
			        return new Mage(name)
		""",
	).map { (name, source) -> name to source.trimIndent() }

	@Test
	fun `継承、インターフェース、static、定数、import を組み合わせたプロジェクトは、ファイルの順番によらず同じ結果になる`() {
		val expected = listOf(
			"say 3 Bob knight 2, mage 3, none",
			"say KAnn:17 Bob:0 dead",
			"say <K/100> Bob 3 <K/100> Bob after Bob of First",
			"say true false true true",
			"say Eve Dan 14 7",
		)
		for (files in orders(sample)) assertRuns(*files.toTypedArray(), expected = expected)
	}

	@Test
	fun `複数のファイルの宣言、継承、中身の間違いを、ファイルの順番によらず 1 回ずつ報告する`() {
		val files = listOf(
			"User" to """
				import shop.*
				import shop.Missing
				val item: Item = new Sword()
				§ item.unknown()
				say §{item.price} §{Item.TAX} §x
				val text: string = new Sword().getPrice()
				§ new Item("a")
			""",
			"shop.Item" to """
				package shop
				class abstract:
				    L Priced
				    const TAX = 10
				    const LOOP = Sword.BACK
				    val name: string
				    var protected price: int = "a"
				    var size: int = 1
				    var size: int = 2
				    constructor(name: string):
				        if name == "":
				            § this.name = name
				    fun abstract show()
				    fun override getPrice() -> int:
				        return price + y
			""",
			"shop.Priced" to "package shop\ninterface:\n    fun getPrice() -> int\n    fun discount(rate: int) -> int:\n        return rate",
			"shop.Sword" to """
				package shop
				class:
				    L extends Item
				    const TAX = 5
				    const BACK = Item.LOOP
				    fun show():
				        pass
				    fun override getPrice() -> int:
				        return "1"
				    fun override sell():
				        return 1
			""",
			"shop.A" to "package shop\nclass open:\n    L extends B",
			"shop.B" to "package shop\nclass open:\n    L extends A\n§ z",
			"shop.Broken" to "package shop\nclass:\n    if true:\n        pass\n    fun f(:\n        pass\n    fun g() -> int:\n        pass",
			"shop.Good" to "package shop\nclass:\n    val item: Item = new Sword()",
		).map { (name, source) -> name to source.trimIndent() }
		val expected = listOf(
			fileError("User", 2, ErrorKind.UNKNOWN_CLASS, "shop.Missing"),
			fileError("User", 4, ErrorKind.UNKNOWN_MEMBER, "shop.Item", "unknown"),
			fileError("User", 5, ErrorKind.INACCESSIBLE_MEMBER, "price", "protected"),
			fileError("User", 5, ErrorKind.UNKNOWN_VARIABLE, "x"),
			fileError("User", 6, ErrorKind.TYPE_MISMATCH, "string", "int"),
			fileError("User", 7, ErrorKind.ABSTRACT_INSTANCE, "shop.Item"),
			fileError("shop.Item", 5, ErrorKind.CIRCULAR_CONSTANT, "LOOP"),
			fileError("shop.Item", 7, ErrorKind.TYPE_MISMATCH, "int", "string"),
			fileError("shop.Item", 9, ErrorKind.DUPLICATE_MEMBER, "size"),
			fileError("shop.Item", 10, ErrorKind.MISSING_FIELD_VALUE, "name"),
			fileError("shop.Item", 15, ErrorKind.UNKNOWN_VARIABLE, "y"),
			fileError("shop.Priced", 4, ErrorKind.UNEXPECTED_BODY, "discount"),
			fileError("shop.Sword", 2, ErrorKind.NOT_IMPLEMENTED, "discount", "shop.Priced"),
			fileError("shop.Sword", 2, ErrorKind.MISSING_SUPER_CALL, "shop.Item"),
			fileError("shop.Sword", 4, ErrorKind.INHERITED_NAME, "TAX", "shop.Item"),
			fileError("shop.Sword", 5, ErrorKind.CIRCULAR_CONSTANT, "BACK"),
			fileError("shop.Sword", 6, ErrorKind.MISSING_OVERRIDE, "show", "shop.Item"),
			fileError("shop.Sword", 8, ErrorKind.OVERRIDE_NOT_OPEN, "getPrice", "shop.Item"),
			fileError("shop.Sword", 9, ErrorKind.TYPE_MISMATCH, "int", "string"),
			fileError("shop.Sword", 10, ErrorKind.NOTHING_TO_OVERRIDE, "sell"),
			fileError("shop.Sword", 11, ErrorKind.WRONG_RETURN_COUNT, "sell", "0", "1"),
			fileError("shop.A", 3, ErrorKind.CIRCULAR_INHERITANCE, "shop.A"),
			fileError("shop.B", 3, ErrorKind.CIRCULAR_INHERITANCE, "shop.B"),
			fileError("shop.B", 4, ErrorKind.UNKNOWN_VARIABLE, "z"),
			fileError("shop.Broken", 3, ErrorKind.INVALID_CLASS_LINE),
			fileError("shop.Broken", 5, ErrorKind.UNCLOSED_BRACKET, "("),
			fileError("shop.Broken", 7, ErrorKind.MISSING_RETURN, "g"),
		)
		for (ordered in orders(files)) assertFileErrors(*ordered.toTypedArray(), expected = expected)
	}

	/** [files] の並びを 1 つずつずらしたもの。 */
	private fun <T> orders(files: List<T>): List<List<T>> = files.indices.map { files.drop(it) + files.take(it) }
}

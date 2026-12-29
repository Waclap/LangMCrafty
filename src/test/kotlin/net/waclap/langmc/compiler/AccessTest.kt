// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class AccessTest : ClassTestKit() {
	private val foo = "a.Foo" to """
		package a
		class:
		    var private secret: int = 1
		    var protected family: int = 2
		    var public open: int = 3
		    var count: int = 4
		        set private
		    var level: int = 5
		        set protected (value):
		            § field = value
		    fun private hide() -> int:
		        return secret
		    fun protected inherit() -> int:
		        return hide()
		    fun public show(other: Foo) -> int:
		        § other.count = 40
		        return other.secret + other.inherit() + other.hide()
		fun top(foo: Foo):
		    § foo.secret += 1
		    § foo.count += 1
		    say §{foo.hide()} §{foo.inherit()} §{foo.count}
		val foo = new Foo()
		§ foo.secret = 10
		§ foo.family = 20
		§ foo.level = 50
		§ top(foo)
		say §{foo.show(foo)} §{foo.count}
	"""

	@Test
	fun `クラスと同じファイルのトップレベルのコードと fun から、すべてのメンバーを使う`() =
		assertEquals(listOf("say 11 11 5", "say 33 40"), run(foo))

	@Test
	fun `ほかのファイルから、制限されたメンバーを使うと、エラーにする`() {
		for (name in listOf("a.User", "User")) {
			val header = if (name == "a.User") "package a" else "import a.Foo"
			assertEquals(
				listOf(
					fileError(name, 3, ErrorKind.INACCESSIBLE_MEMBER, "secret", "private"),
					fileError(name, 4, ErrorKind.INACCESSIBLE_MEMBER, "family", "protected"),
					fileError(name, 5, ErrorKind.INACCESSIBLE_MEMBER, "hide", "private"),
					fileError(name, 6, ErrorKind.INACCESSIBLE_MEMBER, "inherit", "protected"),
					fileError(name, 7, ErrorKind.INACCESSIBLE_MEMBER, "count", "private"),
					fileError(name, 8, ErrorKind.INACCESSIBLE_MEMBER, "level", "protected"),
					fileError(name, 9, ErrorKind.INACCESSIBLE_MEMBER, "count", "private"),
					fileError(name, 10, ErrorKind.INACCESSIBLE_MEMBER, "secret", "private"),
					fileError(name, 13, ErrorKind.INACCESSIBLE_MEMBER, "secret", "private"),
					fileError(name, 14, ErrorKind.TYPE_MISMATCH, "string", "int"),
					fileError(name, 14, ErrorKind.INACCESSIBLE_MEMBER, "secret", "private"),
				).sortedBy { it.line },
				compileErrors(
					name to """
						$header
						val foo = new Foo()
						§ foo.secret
						§ foo.family = 1
						§ foo.hide()
						§ foo.inherit()
						§ foo.count = 1
						§ foo.level += 1
						§ foo.count++
						§ foo.secret += 1
						class:
						    fun f(foo: Foo):
						        § foo.secret = 1
						val x: string = foo.secret
					""".trimIndent(),
					foo,
				).sortedWith(compareBy({ it.line }, { it.kind != ErrorKind.TYPE_MISMATCH })),
			)
		}
	}

	@Test
	fun `ほかのファイルから、制限の無いメンバーと、書き込みだけが制限されたフィールドの値を使う`() = assertEquals(
		listOf("say 3 4 5", "say 4 3 40"),
		run(
			"User" to "import a.Foo\nval foo = new Foo()\nsay §{foo.open} §{foo.count} §{foo.level}\n§ foo.open++\nsay §{foo.open} §{foo.show(foo)} §{foo.count}",
			foo,
		),
	)

	@Test
	fun `private のクラスを、同じパッケージの中だけで使う`() {
		val hidden = "a.Hidden" to "package a\nclass private:\n    val x = 1\nsay hidden"
		val maker = "a.Maker" to "package a\nclass public:\n    fun create() -> Hidden:\n        return new Hidden()\n    fun read(hidden: a.Hidden) -> int:\n        return hidden.x\n§ Hidden.main()"

		assertEquals(listOf("say hidden"), run(maker, hidden))
		// 名前を書かずに使うのは、クラスの使用に数えない。
		assertEquals(
			listOf("say 1"),
			run("User" to "import a.Maker\nval maker = new Maker()\nsay §{maker.read(maker.create())}", maker, hidden),
		)
		fun inaccessible(line: Int) = fileError("User", line, ErrorKind.INACCESSIBLE_CLASS, "a.Hidden")
		assertEquals(
			listOf(inaccessible(1), inaccessible(3), inaccessible(4), inaccessible(5)),
			compileErrors("User" to "import a.Hidden\n§ new Hidden()\n§ new a.Hidden()\nval x: a.Hidden = 1\n§ a.Hidden.main()\n§ Hidden.main()", hidden),
		)
		assertEquals(
			listOf(fileError("User", 2, ErrorKind.UNKNOWN_CLASS, "Hidden")),
			compileErrors("User" to "import a.*\n§ new Hidden()", hidden),
		)
	}

	@Test
	fun `すべてを表す import で、見えない private のクラスより、見えるクラスを使う`() = assertEquals(
		listOf("say b"),
		run(
			"User" to "import a.*\nimport b.*\nsay §{new Foo().x}",
			"a.Foo" to "package a\nclass private:\n    val x = \"a\"",
			"b.Foo" to "package b\nclass:\n    val x = \"b\"",
		),
	)

	@Test
	fun `修飾子を読み取れないクラスがあるときは、どのクラスか決まらなくてもエラーを追加しない`() {
		val user = "User" to "import a.*\nimport b.*\nsay §{new Foo().x}"
		val other = "b.Foo" to "package b\nclass:\n    val x = 1"
		assertEquals(
			listOf(fileError("a.Foo", 2, ErrorKind.BLOCK_ON_SAME_LINE)),
			compileErrors(user, other, "a.Foo" to "package a\nclass private: )\n    val x = 1"),
		)
		assertEquals(
			listOf(
				fileError("a.Foo", 3, ErrorKind.UNEXPECTED_TOKEN, ")"),
				fileError("User", 3, ErrorKind.AMBIGUOUS_CLASS, "Foo", "a.Foo, b.Foo"),
			),
			compileErrors("a.Foo" to "package a\nclass:\n    val x = 1 )", user, other),
		)
	}
}

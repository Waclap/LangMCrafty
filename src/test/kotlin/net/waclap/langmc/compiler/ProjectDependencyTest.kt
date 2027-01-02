// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.Test
import kotlin.test.assertEquals

class ProjectDependencyTest {
	private val kit = ScriptTestKit()

	@Test
	fun `間違いのあるプロジェクトのクラスは 1 つも登録せず、残りのプロジェクトを動かす`() {
		val large = "say a\n".repeat(11_000)
		val errors = kit.compile(
			kit.project("lmc/broken", "A" to "say a", "B" to "§ x"),
			kit.project("lmc/good", "C" to "say c", "D" to "say d"),
			kit.project("lmc/settings", "E" to "say e", "F" to "§ y", hasErrors = true),
			kit.project("lmc/large", "G" to large, "H" to "§ z", "I" to "say i"),
		)

		assertEquals(
			mapOf(
				"lmc/broken" to listOf(CompileError("lmc/broken/B.lmc", 1, ErrorKind.UNKNOWN_VARIABLE, listOf("x"))),
				"lmc/good" to emptyList(),
				"lmc/settings" to listOf(CompileError("lmc/settings/F.lmc", 1, ErrorKind.UNKNOWN_VARIABLE, listOf("y"))),
				"lmc/large" to listOf(
					CompileError("lmc/large/G.lmc", 1, ErrorKind.TOP_LEVEL_TOO_LARGE),
					CompileError("lmc/large/H.lmc", 1, ErrorKind.UNKNOWN_VARIABLE, listOf("z")),
				),
			),
			errors,
		)
		assertEquals(listOf("C", "D"), registeredScripts('A'..'I'))
		kit.vm.confirm()
		for (name in listOf("C", "D")) kit.vm.invokeStatic(name, "main()I")
		assertEquals(listOf("say c", "say d"), kit.commands)
	}

	@Test
	fun `共通側どうし、ワールド側どうし、ワールド側から共通側へのクラスの使用を認める`() {
		val errors = kit.compile(
			kit.project("world/w", "A" to "§ B.main()\n§ C.main()\n§ D.main()"),
			kit.project("world/x", "B" to "say b"),
			kit.project("lmc/y", "C" to "say c"),
			kit.project("lmc/z", "D" to "§ C.main()"),
		)

		assertEquals(emptyList(), errors.values.flatten())
		kit.vm.confirm()
		kit.vm.invokeStatic("A", "main()I")
		assertEquals(listOf("say b", "say c", "say c"), kit.commands)
	}

	@Test
	fun `共通側からワールド側のクラスを使うと、エラーにする`() {
		val errors = kit.compile(
			kit.project(
				"lmc/shared",
				"A" to "import w.*\nimport w.W\n§ W.main(1)\n§ W.unknown",
				"B" to "import w.*\n§ W.main(1)\nval x: w.W = 1",
				"C" to "import w.*\nsay c",
			),
			kit.project("world/world", "w.W" to "package w\nsay w"),
		)

		fun sharedError(file: String, line: Int) =
			CompileError("lmc/shared/$file.lmc", line, ErrorKind.SHARED_USES_WORLD, listOf("w.W"))
		assertEquals(
			mapOf(
				"lmc/shared" to listOf(sharedError("A", 2), sharedError("B", 2), sharedError("B", 3)),
				"world/world" to emptyList(),
			),
			errors,
		)
	}

	@Test
	fun `エラーのあるプロジェクトを、間に別のプロジェクトを挟んで使うプロジェクトも止める`() {
		val projects = listOf(
			kit.project("lmc/a", "A" to "say a\n§ B.main()\n§ B.main()", "E" to "import B\nsay e", "F" to "say f"),
			kit.project("lmc/b", "B" to "fun f():\n    § C.main()\nsay b"),
			kit.project("lmc/c", "C" to "§ x"),
			kit.project("lmc/d", "D" to "say d"),
		)
		for (ordered in listOf(projects, projects.reversed())) {
			val kit = ScriptTestKit()
			assertEquals(
				mapOf(
					// 使っているファイルごとに、最初の 1 か所だけ報告する。
					"lmc/a" to listOf(stopped("lmc/a/A.lmc", 2, "B", "lmc/c"), stopped("lmc/a/E.lmc", 1, "B", "lmc/c")),
					"lmc/b" to listOf(stopped("lmc/b/B.lmc", 2, "C", "lmc/c")),
					"lmc/c" to listOf(CompileError("lmc/c/C.lmc", 1, ErrorKind.UNKNOWN_VARIABLE, listOf("x"))),
					"lmc/d" to emptyList(),
				),
				kit.compile(*ordered.toTypedArray()),
			)
			assertEquals(listOf("D"), listOf("A", "B", "C", "D", "E", "F").filter { kit.vm.findClass(it) != null })
			kit.vm.confirm()
			kit.vm.invokeStatic("D", "main()I")
			assertEquals(listOf("say d"), kit.commands)
		}
	}

	@Test
	fun `自分のエラーがあるプロジェクトには、使っているプロジェクトの停止を追加しない`() = assertEquals(
		mapOf(
			"lmc/a" to listOf(stopped("lmc/a/A.lmc", 1, "B", "lmc/b")),
			"lmc/b" to listOf(CompileError("lmc/b/B.lmc", 1, ErrorKind.TOO_MANY_ARGUMENTS, listOf("main", "0", "2"))),
			"lmc/c" to listOf(CompileError("lmc/c/C.lmc", 1, ErrorKind.UNKNOWN_VARIABLE, listOf("x"))),
		),
		kit.compile(
			kit.project("lmc/a", "A" to "§ B.main()"),
			kit.project("lmc/b", "B" to "§ C.main(1, 2)"),
			kit.project("lmc/c", "C" to "§ x"),
		),
	)

	@Test
	fun `使い合うプロジェクトは、片方にエラーがあれば両方を止め、無ければ両方を動かす`() {
		fun projects(source: String) = listOf(
			kit.project("lmc/a", "A" to "say a\n§ B.main()", "C" to source),
			kit.project("lmc/b", "B" to "say b\nif false:\n    § A.main()"),
		)
		for (reverse in listOf(false, true)) {
			val ordered = projects("§ x").let { if (reverse) it.reversed() else it }
			assertEquals(
				mapOf(
					"lmc/a" to listOf(CompileError("lmc/a/C.lmc", 1, ErrorKind.UNKNOWN_VARIABLE, listOf("x"))),
					"lmc/b" to listOf(stopped("lmc/b/B.lmc", 3, "A", "lmc/a")),
				),
				ScriptTestKit().compile(*ordered.toTypedArray()),
			)
		}

		assertEquals(emptyList(), kit.compile(*projects("say c").toTypedArray()).values.flatten())
		kit.vm.confirm()
		kit.vm.invokeStatic("A", "main()I")
		assertEquals(listOf("say a", "say b"), kit.commands)
	}

	@Test
	fun `設定のエラー、読み取れないファイル、構文エラーのあるプロジェクトを使うプロジェクトも止める`() {
		val broken = listOf(
			kit.project("lmc/b", "B" to "say b", hasErrors = true),
			kit.project("lmc/b", unknownScripts = setOf("B"), hasErrors = true),
		)
		for (project in broken) {
			val kit = ScriptTestKit()
			val errors = kit.compile(kit.project("world/a", "A" to "§ B.main()"), project)
			assertEquals(mapOf("world/a" to listOf(stopped("world/a/A.lmc", 1, "B", "lmc/b")), "lmc/b" to emptyList()), errors)
			assertEquals(null, kit.vm.findClass("A"))
		}

		val errors = kit.compile(kit.project("world/a", "A" to "§ B.main()"), kit.project("lmc/b", "B" to "§ 1 2"))
		assertEquals(listOf(stopped("world/a/A.lmc", 1, "B", "lmc/b")), errors["world/a"])
	}

	@Test
	fun `原因が複数あるときは、渡した順によらず同じプロジェクトを示す`() {
		val projects = listOf(
			kit.project("lmc/z", "A" to "§ B.main()\n§ C.main()"),
			kit.project("lmc/y", "B" to "§ D.main()\n§ C.main()"),
			kit.project("lmc/x", "C" to "§ x"),
			kit.project("lmc/w", "D" to "§ x"),
		)
		val results = listOf(projects, projects.reversed()).map { ScriptTestKit().compile(*it.toTypedArray()) }

		assertEquals(listOf(stopped("lmc/z/A.lmc", 1, "B", "lmc/w")), results.first()["lmc/z"])
		assertEquals(listOf(stopped("lmc/y/B.lmc", 1, "D", "lmc/w")), results.first()["lmc/y"])
		assertEquals(results.first(), results.last())
	}

	@Test
	fun `標準クラスにエラーがあれば、使うプロジェクトだけを止める`() {
		val kit = ScriptTestKit(library = libraryWith(SourceFile("lmc.lang.L", "library/L.lmc", "package lmc.lang\n\$ x")))
		val user = kit.project("lmc/a", "A" to "§ L.main()")
		val other = kit.project("lmc/b", "B" to "say b")

		val result = kit.compiler.compile(listOf(user, other))

		assertEquals(listOf(CompileError("library/L.lmc", 2, ErrorKind.UNKNOWN_VARIABLE, listOf("x"))), result.libraryErrors)
		assertEquals(mapOf(user to listOf(stopped("lmc/a/A.lmc", 1, "lmc.lang.L", "langmc/library")), other to emptyList()), result.errors)
		assertEquals(listOf("B"), listOf("A", "B", "lmc.lang.L").filter { kit.vm.findClass(it) != null })
	}

	@Test
	fun `ワールド側から共通側の拡張プロパティを使え、共通側からはワールド側のものを候補にしない`() {
		val shared = arrayOf(
			"p.Box" to "package p\nclass:\n    var x = 1",
			"p.Shared" to "package p\nclass:\n    var Box.twice: int\n        get -> this.x * 2\n        set (value):\n            § this.x = value / 2",
		)
		// 共通側から見えると、`twice` が 1 つに決まらなくなる。
		val world = "p.World" to
			"package p\nclass:\n    var Box.twice: int\n        get -> 0\n        set (value):\n            pass\n    var Box.g: int\n        get -> this.x\n        set (value):\n            § this.x = value"
		val use = "val box = new Box()\n§ box.twice = 10\nsay §{box.x} §{box.twice}\n§ box.twice += 4\nsay §{box.x}"

		val errors = kit.compile(
			kit.project("lmc/shared", "p.A" to "package p\n$use", *shared),
			kit.project("world/w", "p.B" to "package p\nval box = new Box()\n§ box.g = 3\nsay §{box.g}", world),
			kit.project("world/user", "User" to "import p.Box\nimport p.Shared\n$use"),
		)
		assertEquals(emptyList(), errors.values.flatten())
		kit.vm.confirm()
		for (name in listOf("p.A", "p.B", "User")) kit.vm.invokeStatic(name, "main()I")
		assertEquals(listOf("say 5 10", "say 7", "say 3", "say 5 10", "say 7"), kit.commands)

		fun sharedError(line: Int) = CompileError("lmc/shared/p/A.lmc", line, ErrorKind.UNKNOWN_MEMBER, listOf("p.Box", "g"))
		val invalid = ScriptTestKit().compile(
			kit.project("lmc/shared", "p.A" to "package p\nsay §{new Box().g}\n§ new Box().g = 1\n§ new Box().g(1)", *shared),
			kit.project("world/w", world),
		)
		assertEquals(
			mapOf(
				"lmc/shared" to listOf(sharedError(2), sharedError(3), sharedError(4)),
				// 拡張する型の `p.Box` が、共通側のクラスである。
				"world/w" to listOf(stopped("world/w/p/World.lmc", 3, "p.Box", "lmc/shared")),
			),
			invalid,
		)
	}

	@Test
	fun `エラーのあるプロジェクトの拡張プロパティを使うプロジェクトを止め、使った行を示す`() {
		val library = """
			package a
			class:
			    var string.x: int
			        get -> 1
			        set (value):
			            pass
			    val string.tag: b.Tag
			        get -> new b.Tag()
		""".trimIndent()
		val uses = listOf("say §{\"s\".x}", "§ \"s\".x = 1", "§ \"s\".x += 1", "§ \"s\".x++", "§ \"s\".tag(1)")
		for (use in uses) {
			val kit = ScriptTestKit()
			val errors = kit.compile(
				kit.project("lmc/broken", "a.Lib" to library, "a.Broken" to "package a\n§ missing"),
				kit.project("lmc/tag", "b.Tag" to "package b\nclass:\n    fun operator invoke(a: int):\n        say tag §a"),
				kit.project("lmc/user", "User" to "import a.*\nsay a\n$use\n$use"),
				kit.project("world/next", "Next" to "§ User.main()"),
				kit.project("lmc/good", "Good" to "import a.*\nsay good"),
			)
			assertEquals(
				mapOf(
					"lmc/broken" to listOf(CompileError("lmc/broken/a/Broken.lmc", 2, ErrorKind.UNKNOWN_VARIABLE, listOf("missing"))),
					"lmc/tag" to emptyList(),
					"lmc/user" to listOf(stopped("lmc/user/User.lmc", 3, "a.Lib", "lmc/broken")),
					"world/next" to listOf(stopped("world/next/Next.lmc", 1, "User", "lmc/broken")),
					"lmc/good" to emptyList(),
				),
				errors, use,
			)
			assertEquals(listOf("b.Tag", "Good"), listOf("a.Lib", "a.Broken", "b.Tag", "User", "Next", "Good").filter { kit.vm.findClass(it) != null }, use)
		}
	}

	@Test
	fun `間違いのある拡張プロパティを invoke の無い値として呼び出すプロジェクトも止める`() {
		val declarations = mapOf(
			"val string.x: int = 1\n        get -> 1" to CompileError("lmc/broken/a/Lib.lmc", 3, ErrorKind.STORED_EXTENSION_PROPERTY, listOf("x")),
			"val string.x: int\n        get -> missing" to CompileError("lmc/broken/a/Lib.lmc", 4, ErrorKind.UNKNOWN_VARIABLE, listOf("missing")),
		)
		for ((declaration, expected) in declarations) {
			val projects = listOf(
				kit.project("lmc/broken", "a.Lib" to "package a\nclass:\n    $declaration"),
				kit.project("lmc/user", "User" to "import a.*\nsay a\n§ \"s\".x(1)"),
			)
			for (ordered in listOf(projects, projects.reversed())) {
				val kit = ScriptTestKit()
				assertEquals(
					mapOf("lmc/broken" to listOf(expected), "lmc/user" to listOf(stopped("lmc/user/User.lmc", 3, "a.Lib", "lmc/broken"))),
					kit.compile(*ordered.toTypedArray()), declaration,
				)
				assertEquals(null, kit.vm.findClass("User"))
			}
		}
	}

	@Test
	fun `拡張プロパティを使わないときは、拡張関数と同じように、名前を指定した import だけで止める`() {
		for (member in listOf("fun string.x() -> int:\n        return 1", "val string.x: int\n        get -> 1")) {
			val errors = ScriptTestKit().compile(
				kit.project("lmc/broken", "a.Lib" to "package a\nclass:\n    $member", "a.Broken" to "package a\n§ missing"),
				kit.project("lmc/named", "Named" to "import a.Lib\nsay a"),
				kit.project("lmc/all", "All" to "import a.*\nsay a"),
			)
			assertEquals(listOf(stopped("lmc/named/Named.lmc", 1, "a.Lib", "lmc/broken")), errors["lmc/named"], member)
			assertEquals(emptyList(), errors["lmc/all"], member)
		}
	}

	private fun stopped(path: String, line: Int, className: String, cause: String) =
		CompileError(path, line, ErrorKind.PROJECT_STOPPED, listOf(className, cause))

	/** 1 文字の [names] のうち、VM に登録されているもの。 */
	private fun registeredScripts(names: Iterable<Char>): List<String> =
		names.map { "$it" }.filter { kit.vm.findClass(it) != null }
}

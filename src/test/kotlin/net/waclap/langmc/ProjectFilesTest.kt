// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import kotlin.io.path.createParentDirectories
import kotlin.io.path.getPosixFilePermissions
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.io.TempDir

class ProjectFilesTest {
	@TempDir
	lateinit var game: Path

	@Test
	fun `lmc フォルダが無ければ、プロジェクトは無い`() {
		assertEquals(emptyList(), find())
	}

	@Test
	fun `lmc フォルダの中のファイルだけでは、プロジェクトは無い`() {
		write("lmc/Main.lmc")
		write("lmc/settings.json")

		assertEquals(emptyList(), find())
	}

	@Test
	fun `共通側、ワールド側の順に、それぞれプロジェクト名の順で返す`() {
		write("world/lmc/a/Main.lmc")
		write("world/lmc/c/Main.lmc")
		write("lmc/d/Main.lmc")
		write("lmc/b/Main.lmc")

		val projects = find()

		assertEquals(listOf("b", "d", "a", "c"), projects.map { it.name })
		assertEquals(listOf("lmc/b", "lmc/d", "world/lmc/a", "world/lmc/c"), projects.map { it.path })
		assertEquals(listOf(true, true, false, false), projects.map { it.isShared })
	}

	@Test
	fun `すべての階層の lmc ファイルを読み、フォルダの構成とファイル名からスクリプト名を決める`() {
		write("lmc/sample/Main.lmc", "say main")
		write("lmc/sample/net/waclap/Hello.lmc", "package net.waclap\nsay こんにちは")
		write("lmc/sample/net/waclap/note.txt", "メモ")
		write("lmc/sample/net/Hello.lmc", "package net")

		val project = find().single()

		assertEquals(
			listOf(
				Triple("Main", "lmc/sample/Main.lmc", "say main"),
				Triple("net.Hello", "lmc/sample/net/Hello.lmc", "package net"),
				Triple("net.waclap.Hello", "lmc/sample/net/waclap/Hello.lmc", "package net.waclap\nsay こんにちは"),
			),
			project.scripts.map { Triple(it.name, it.path, it.text) },
		)
		assertNull(project.settingsText)
		assertEquals(emptyList(), project.errors)
	}

	@Test
	fun `直下の settings json だけを、設定として読む`() {
		write("lmc/a/settings.json", """{"load": []}""")
		write("lmc/b/sub/settings.json", "{}")

		assertEquals(listOf("""{"load": []}""", null), find().map { it.settingsText })
	}

	@Test
	fun `ワールドフォルダがゲームフォルダの外にあっても、パスを表示できる`(@TempDir other: Path) {
		write("lmc/a/Main.lmc")
		other.resolve("lmc/b/Main.lmc").createParentDirectories().writeText("")

		val scripts = findProjects(game, other).flatMap { it.scripts }

		assertEquals(listOf("lmc/a/Main.lmc", "../${other.fileName}/lmc/b/Main.lmc"), scripts.map { it.path })
	}

	@Test
	fun `正規化していないフォルダを渡しても、表示用のパスは変わらない`() {
		write("world/lmc/a/Main.lmc")

		val projects = findProjects(game.resolve("world/.."), game.resolve("./world/."))

		assertEquals(listOf("world/lmc/a/Main.lmc"), projects.flatMap { it.scripts }.map { it.path })
	}

	@Test
	fun `UTF-8 でないファイルをエラーにし、残りを読み続ける`() {
		val invalid = byteArrayOf(0x82.toByte(), 0xA0.toByte())
		game.resolve("lmc/a/A.lmc").createParentDirectories().writeBytes(invalid)
		game.resolve("lmc/a/settings.json").writeBytes(invalid)
		write("lmc/a/B.lmc", "say b")
		write("lmc/b/C.lmc", "say c")

		val (a, b) = find()

		assertEquals(
			listOf(
				LoadError("lmc/a/A.lmc", null, "langmc.file.not_utf8"),
				LoadError("lmc/a/settings.json", null, "langmc.file.not_utf8"),
			),
			a.errors,
		)
		assertEquals(listOf("A" to null, "B" to "say b"), a.scripts.map { it.name to it.text })
		assertNull(a.settingsText)
		assertEquals(emptyList(), b.errors)
		assertEquals(listOf("say c"), b.scripts.map { it.text })
	}

	@Test
	fun `読み取れないファイルとフォルダをエラーにし、残りを読み続ける`() {
		write("lmc/a/A.lmc", "say a")
		write("lmc/a/B.lmc", "say b")
		write("lmc/a/sub/C.lmc", "say c")

		val project = whileUnreadable(game.resolve("lmc/a/A.lmc")) {
			whileUnreadable(game.resolve("lmc/a/sub")) { find().single() }
		}

		assertEquals(
			setOf("lmc/a/A.lmc" to "langmc.file.unreadable", "lmc/a/sub" to "langmc.file.unreadable"),
			project.errors.map { it.path to it.key }.toSet(),
		)
		assertEquals(listOf("A" to null, "B" to "say b"), project.scripts.map { it.name to it.text })
	}

	@Test
	fun `読み取れない lmc フォルダをエラーにし、もう片方を読み続ける`() {
		write("lmc/a/A.lmc")
		write("world/lmc/b/B.lmc")

		val projects = whileUnreadable(game.resolve("lmc")) { find() }

		assertEquals(listOf("lmc" to "langmc.file.unreadable"), projects.flatMap { it.errors }.map { it.path to it.key })
		assertEquals(listOf(true, false), projects.map { it.isShared })
		assertEquals(listOf("B"), projects.flatMap { it.scripts }.map { it.name })
	}

	@Test
	fun `ピリオドを含む名前は、フォルダの区切りとみなさずにエラーにする`() {
		write("lmc/a/My.Script.lmc")
		write("lmc/a/net.waclap/Main.lmc")
		write("lmc/a/my-dir/1.lmc")

		val project = find().single()

		assertEquals(
			listOf(
				LoadError("lmc/a/My.Script.lmc", 1, "langmc.error.invalid_script_name", listOf("My.Script")),
				LoadError("lmc/a/net.waclap/Main.lmc", 1, "langmc.error.invalid_script_name", listOf("net.waclap")),
			),
			project.errors,
		)
		// ほかの間違いは、コンパイラが報告する。
		assertEquals(listOf("my-dir.1"), project.scripts.map { it.name })
	}

	@Test
	fun `同じスクリプト名のファイルは、該当するすべてをエラーにする`() {
		write("lmc/a/net/Main.lmc")
		write("lmc/b/net/Main.lmc")
		write("lmc/b/Main.lmc")
		game.resolve("world/lmc/a/net/Main.lmc").createParentDirectories().writeBytes(byteArrayOf(-1))

		val paths = listOf("lmc/a/net/Main.lmc", "lmc/b/net/Main.lmc", "world/lmc/a/net/Main.lmc")
		assertEquals(
			paths.map { path ->
				LoadError(path, null, "langmc.file.duplicate_script", listOf("net.Main", (paths - path).joinToString(", ")))
			},
			findDuplicates(find()),
		)
	}

	@Test
	fun `スクリプト名が違えば、重複のエラーは無い`() {
		write("lmc/a/Main.lmc")
		write("lmc/a/net/Main.lmc")
		write("world/lmc/a/Other.lmc")

		assertEquals(emptyList(), findDuplicates(find()))
	}

	/** プロジェクトを探し、エラーの文言がすべての言語にあることを確かめる。 */
	private fun find(): List<Project> = findProjects(game, game.resolve("world")).also { projects ->
		for (error in projects.flatMap { it.errors } + findDuplicates(projects)) assertTextsUse(error.key, error.args)
	}

	private fun write(path: String, text: String = "") {
		game.resolve(path).createParentDirectories().writeText(text)
	}

	/** [path] の読み取りを禁止して、[action] を実行する。 */
	private fun <T> whileUnreadable(path: Path, action: () -> T): T {
		val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
		if (view == null) {
			val permissions = path.getPosixFilePermissions()
			path.setPosixFilePermissions(emptySet())
			return try {
				action()
			} finally {
				path.setPosixFilePermissions(permissions)
			}
		}
		val acl = view.acl
		val denial = AclEntry.newBuilder()
			.setType(AclEntryType.DENY)
			.setPrincipal(view.owner)
			.setPermissions(AclEntryPermission.READ_DATA)
			.build()
		view.acl = listOf(denial) + acl
		return try {
			action()
		} finally {
			view.acl = acl
		}
	}
}

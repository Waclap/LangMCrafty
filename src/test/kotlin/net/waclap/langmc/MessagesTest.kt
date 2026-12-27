// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import java.nio.file.FileSystems
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.waclap.langmc.compiler.languages
import net.waclap.langmc.compiler.placeholderNumbers
import org.junit.jupiter.api.io.TempDir

/** すべての言語ファイルに [key] の文言があり、[args] を過不足なく使うことを確かめる。 */
fun assertTextsUse(key: String, args: List<String>) {
	for ((file, texts) in languages) {
		assertEquals((1..args.size).toSet(), texts[key]?.let(::placeholderNumbers), "$file の $key")
	}
}

class MessagesTest {
	private val texts = Languages(
		mapOf(
			"en_us" to mapOf("greeting" to "Hello, %s and %s", "only_english" to "English %s"),
			"ja_jp" to mapOf("greeting" to "%2\$s と %1\$s、こんにちは"),
		),
	)
	private val greeting = Message("greeting", listOf("Alex", "Steve"))

	private var now = 0L
	private val filter = RepeatFilter { now }

	@Test
	fun `指定した言語の文言に、値を順に入れる`() {
		assertEquals("Hello, Alex and Steve", texts.translate(greeting, "en_us"))
		assertEquals("Steve と Alex、こんにちは", texts.translate(greeting, "ja_jp"))
	}

	@Test
	fun `言語を指定しなければ、en_us の文言を使う`() {
		assertEquals("Hello, Alex and Steve", texts.translate(greeting))
	}

	@Test
	fun `言語が無ければ、en_us の文言を使う`() {
		assertEquals("Hello, Alex and Steve", texts.translate(greeting, "fr_fr"))
		assertEquals("Hello, Alex and Steve", texts.translate(greeting, "../lang/ja_jp"))
	}

	@Test
	fun `言語に文言が無ければ、en_us の文言を使う`() {
		assertEquals("English 1", texts.translate(Message("only_english", listOf("1")), "ja_jp"))
	}

	@Test
	fun `値の中のパーセント記号は、そのまま表示する`() {
		assertEquals("English 100%s", texts.translate(Message("only_english", listOf("100%s"))))
	}

	@Test
	fun `読み込みのエラーは、パス、行番号、文言の順に表示する`() {
		assertEquals("a/Main.lmc:3: English 1", texts.translate(LoadError("a/Main.lmc", 3, "only_english", listOf("1"))))
		assertEquals("a/settings.json: English 1", texts.translate(LoadError("a/settings.json", null, "only_english", listOf("1"))))
		assertEquals("a: Steve と Alex、こんにちは", texts.translate(LoadError("a", null, greeting.key, greeting.args), "ja_jp"))
	}

	@Test
	fun `mod の言語ファイルを、すべて読む`() {
		val message = Message("langmc.error.top_level_too_large")
		val actual = readLanguages(Path.of("src/main/resources/assets/langmc/lang"))

		assertTrue(languages.keys.containsAll(listOf("en_us.json", "ja_jp.json")))
		for ((file, expected) in languages) {
			assertEquals(expected[message.key], actual.translate(message, file.removeSuffix(".json")), file)
		}
	}

	@Test
	fun `jar の中の言語ファイルを読む`(@TempDir folder: Path) {
		FileSystems.newFileSystem(folder.resolve("mod.jar"), mapOf("create" to "true")).use { jar ->
			val lang = jar.getPath("assets/langmc/lang").createDirectories()
			lang.resolve("en_us.json").writeText("""{"a": "English"}""")
			lang.resolve("ja_jp.json").writeText("""{"a": "日本語"}""")

			val actual = readLanguages(lang)

			assertEquals("English", actual.translate(Message("a")))
			assertEquals("日本語", actual.translate(Message("a"), "ja_jp"))
		}
	}

	@Test
	fun `すべての言語ファイルに同じキーがあり、文言が使う値も同じである`() {
		val expected = languages.getValue("en_us.json").mapValues { (_, text) -> placeholderNumbers(text) }

		for ((file, texts) in languages) {
			assertEquals(expected, texts.mapValues { (_, text) -> placeholderNumbers(text) }, file)
		}
	}

	@Test
	fun `すべての文言に、値を入れられる`() {
		for ((file, texts) in languages) {
			val language = Languages(mapOf("en_us" to texts))
			for ((key, text) in texts) {
				val args = placeholderNumbers(text).map { "<$it>" }
				val actual = language.translate(Message(key, args))
				assertTrue(args.all { it in actual }, "$file の $key: $actual")
			}
		}
	}

	@Test
	fun `同じ内容は、1 分に 1 回だけ通す`() {
		assertTrue(filter.shouldShow("a"))
		now = 59_999
		assertFalse(filter.shouldShow("a"))

		// 省いた時刻ではなく、最後に通した時刻から数える。
		now = 60_000
		assertTrue(filter.shouldShow("a"))
		now = 119_999
		assertFalse(filter.shouldShow("a"))
		now = 120_000
		assertTrue(filter.shouldShow("a"))
	}

	@Test
	fun `違う内容は、別々に数える`() {
		assertTrue(filter.shouldShow(listOf("a", 1)))
		now = 30_000
		assertTrue(filter.shouldShow(listOf("a", 2)))
		assertFalse(filter.shouldShow(listOf("a", 1)))

		now = 60_000
		assertTrue(filter.shouldShow(listOf("a", 1)))
		assertFalse(filter.shouldShow(listOf("a", 2)))
	}
}

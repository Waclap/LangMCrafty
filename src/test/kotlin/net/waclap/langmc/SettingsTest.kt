// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import kotlin.test.Test
import kotlin.test.assertEquals

class SettingsTest {
	private val errors = mutableListOf<Pair<String, List<String>>>()

	@Test
	fun `すべての項目を読む`() {
		val settings = read(
			"""
			{
			  "load": ["net.waclap.Setup", "Main"],
			  "tick": ["Main"],
			  "permissions": {"net.waclap.Setup": 0, "Main": 4},
			  "externalCommands": ["othermod", "another"]
			}
			""".trimIndent(),
		)

		assertEquals(emptyList(), errors)
		assertEquals(listOf("net.waclap.Setup", "Main"), settings.load)
		assertEquals(listOf("Main"), settings.tick)
		assertEquals(mapOf("net.waclap.Setup" to 0, "Main" to 4), settings.permissions)
		assertEquals(setOf("othermod", "another"), settings.externalCommands)
	}

	@Test
	fun `すべての項目を省略できる`() {
		val settings = read("{}")

		assertEquals(emptyList(), errors)
		assertEquals(emptyList(), settings.load)
		assertEquals(emptyList(), settings.tick)
		assertEquals(emptyMap(), settings.permissions)
		assertEquals(emptySet(), settings.externalCommands)
	}

	@Test
	fun `JSON の構文の間違いは、行と列を示す`() {
		assertErrors("{\n  \"load\": [\"Main\"\n", error("invalid_json", "3", "1"))
		assertErrors("{\n  // コメント\n}", error("invalid_json", "2", "4"))
		assertErrors("{}\n{}", error("invalid_json", "2", "2"))
	}

	@Test
	fun `全体がオブジェクトでなければ、エラーにする`() {
		for (text in listOf("", "null", "[]", "\"load\"")) assertErrors(text, error("root_not_object"))
	}

	@Test
	fun `文字列の配列でなければ、項目の名前を示す`() {
		for (item in listOf("load", "tick", "externalCommands")) {
			for (value in listOf("\"Main\"", "null", "{}", "[1]", "[\"Main\", null]", "[[\"Main\"]]")) {
				assertErrors("{\"$item\": $value}", error("not_string_array", item))
			}
		}
	}

	@Test
	fun `permissions がオブジェクトでなければ、エラーにする`() {
		for (value in listOf("[]", "2", "null")) {
			assertErrors("{\"permissions\": $value}", error("not_object", "permissions"))
		}
	}

	@Test
	fun `プロジェクトに無いスクリプト名を、項目の名前とともに示す`() {
		assertErrors(
			"""{"load": ["Main", "A"], "tick": ["B"], "permissions": {"C": 0}, "externalCommands": ["D"]}""",
			error("unknown_script", "load", "A"),
			error("unknown_script", "tick", "B"),
			error("unknown_script", "permissions", "C"),
		)
	}

	@Test
	fun `権限レベルは、0 から 4 までの整数だけを受け付ける`() {
		for (value in listOf("-1", "5", "1.5", "99999999999", "\"2\"", "true", "null", "[2]")) {
			assertErrors(
				"{\"permissions\": {\"net.waclap.Setup\": $value}}",
				error("invalid_permission_level", "permissions.net.waclap.Setup"),
			)
		}
	}

	@Test
	fun `知らない項目をエラーにする`() {
		assertErrors("""{"Load": [], "tick": [], "version": 1}""", error("unknown_item", "Load"), error("unknown_item", "version"))
	}

	@Test
	fun `同じキーが 2 回以上あれば、キーごとに 1 件のエラーにする`() {
		assertErrors("""{"load": [], "tick": [], "load": ["Main"], "load": []}""", error("duplicate_item", "load"))
		assertErrors("""{"permissions": {"Main": 3, "Main": 0}}""", error("duplicate_item", "permissions.Main"))
		// エスケープで書き方が違っても、同じキーになる。
		assertErrors("""{"permissions": {"Main": 3, "\u004dain": 0}}""", error("duplicate_item", "permissions.Main"))
		assertErrors("""{"permissions": {"Main": 3}, "permissions": {"Main": 0}}""", error("duplicate_item", "permissions"))
		assertErrors("""{"load": ["Main", "Main"], "tick": ["Main"], "permissions": {"Main": 0}}""")
	}

	@Test
	fun `すべての間違いをまとめて報告し、正しい項目は読む`() {
		val settings = read("""{"load": 1, "tick": ["Main"], "permissions": {"A": 9}, "other": 1}""")

		assertEquals(
			setOf(
				error("not_string_array", "load"),
				error("unknown_script", "permissions", "A"),
				error("invalid_permission_level", "permissions.A"),
				error("unknown_item", "other"),
			),
			errors.toSet(),
		)
		assertEquals(listOf("Main"), settings.tick)
	}

	private fun read(text: String): Settings =
		readSettings(text, setOf("Main", "net.waclap.Setup")) { key, args ->
			assertTextsUse(key, args)
			errors += key to args
		}

	private fun assertErrors(text: String, vararg expected: Pair<String, List<String>>) {
		errors.clear()
		read(text)
		assertEquals(expected.toList(), errors, text)
	}

	private fun error(name: String, vararg args: String): Pair<String, List<String>> =
		"langmc.settings.$name" to args.toList()
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import net.minecraft.util.StrictJsonParser

/**
 * `settings.json` の内容。
 *
 * @property permissions スクリプト名と、`/lmc` に必要な権限レベル。
 */
class Settings(
	val load: List<String> = emptyList(),
	val tick: List<String> = emptyList(),
	val permissions: Map<String, Int> = emptyMap(),
	val externalCommands: Set<String> = emptySet(),
)

private val ITEMS = setOf("load", "tick", "permissions", "externalCommands")
private val PERMISSION_LEVELS = 0..4

/** Gson のメッセージの中の、間違いの位置。 */
private val JSON_POSITION = Regex("""at line (\d+) column (\d+)""")

/**
 * [text] を設定として読む。
 *
 * 間違いは [report] に渡し、間違いのある項目は省略されたものとする。[scriptNames] は、プロジェクトにあるスクリプトの名前。
 */
fun readSettings(text: String, scriptNames: Set<String>, report: (key: String, args: List<String>) -> Unit): Settings {
	val root = try {
		StrictJsonParser.parse(text)
	} catch (exception: JsonParseException) {
		val position = JSON_POSITION.find(exception.message.orEmpty())?.destructured?.toList()
		report("langmc.settings.invalid_json", position ?: listOf("?", "?"))
		return Settings()
	}
	if (root !is JsonObject) {
		report("langmc.settings.root_not_object", emptyList())
		return Settings()
	}

	fun readStrings(item: String): List<String> {
		val value = root[item] ?: return emptyList()
		if (value !is JsonArray || !value.all { it is JsonPrimitive && it.isString }) {
			report("langmc.settings.not_string_array", listOf(item))
			return emptyList()
		}
		return value.map { it.asString }
	}

	fun checkScript(item: String, name: String) {
		if (name !in scriptNames) report("langmc.settings.unknown_script", listOf(item, name))
	}

	fun readScripts(item: String): List<String> = readStrings(item).onEach { checkScript(item, it) }

	fun readPermissions(): Map<String, Int> {
		val value = root["permissions"] ?: return emptyMap()
		if (value !is JsonObject) {
			report("langmc.settings.not_object", listOf("permissions"))
			return emptyMap()
		}
		return buildMap {
			for ((name, element) in value.entrySet()) {
				checkScript("permissions", name)
				val level = readLevel(element)
				if (level == null) {
					report("langmc.settings.invalid_permission_level", listOf("permissions.$name"))
				} else {
					put(name, level)
				}
			}
		}
	}

	for (item in JsonReader(StringReader(text)).readDuplicateKeys()) report("langmc.settings.duplicate_item", listOf(item))
	for (item in root.keySet() - ITEMS) report("langmc.settings.unknown_item", listOf(item))
	return Settings(readScripts("load"), readScripts("tick"), readPermissions(), readStrings("externalCommands").toSet())
}

/** 権限レベル。0 から 4 までの整数でなければ null。 */
private fun readLevel(value: JsonElement): Int? =
	(value as? JsonPrimitive)?.takeIf { it.isNumber }?.asString?.toIntOrNull()?.takeIf { it in PERMISSION_LEVELS }

/**
 * オブジェクトを読み、2 回以上書かれたキーを、[prefix] を付けて返す。`permissions` の中も調べる。
 *
 * [JsonObject] には最後の値しか残らないので、書かれたとおりに読み直す。
 */
private fun JsonReader.readDuplicateKeys(prefix: String = ""): Set<String> {
	val keys = mutableSetOf<String>()
	val duplicates = mutableSetOf<String>()
	beginObject()
	while (hasNext()) {
		val key = prefix + nextName()
		if (!keys.add(key)) duplicates += key
		if (key == "permissions" && peek() == JsonToken.BEGIN_OBJECT) {
			duplicates += readDuplicateKeys("permissions.")
		} else {
			skipValue()
		}
	}
	endObject()
	return duplicates
}

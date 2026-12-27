// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import net.minecraft.ChatFormatting
import net.minecraft.commands.CommandSourceStack
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.permissions.Permissions
import net.minecraft.util.StrictJsonParser

private const val DEFAULT_LANGUAGE = "en_us"
private const val REPEAT_MILLIS = 60_000L

/** 翻訳する前の文言。[args] は、文言の `%s` に順に入れる値。 */
class Message(val key: String, val args: List<String> = emptyList())

/** [texts] は、言語名ごとの、キーと文言。 */
class Languages(private val texts: Map<String, Map<String, String>>) {
	/** [language] に文言が無ければ、`en_us` を使う。 */
	fun translate(message: Message, language: String = DEFAULT_LANGUAGE): String {
		val text = texts[language]?.get(message.key) ?: texts[DEFAULT_LANGUAGE]?.get(message.key) ?: return message.key
		return text.format(*message.args.toTypedArray())
	}

	/** `パス:行番号: 文言` の形にする。行番号が無ければ省く。 */
	fun translate(error: LoadError, language: String = DEFAULT_LANGUAGE): String {
		val position = listOfNotNull(error.path, error.line).joinToString(":")
		return "$position: ${translate(Message(error.key, error.args), language)}"
	}
}

/** [folder] の言語ファイルをすべて読む。言語名は、ファイル名から拡張子を除いたものとする。 */
fun readLanguages(folder: Path): Languages = Languages(
	folder.listDirectoryEntries("*.json").associate { file ->
		val texts = StrictJsonParser.parse(file.readText()).asJsonObject
		file.nameWithoutExtension to texts.asMap().mapValues { it.value.asString }
	},
)

/**
 * [source] のコマンドを入力した人の言語。プレイヤーでなければ `en_us`。
 *
 * `execute as` で実行者が変わっていても、入力した人の言語を返す。
 */
fun languageOf(source: CommandSourceStack): String =
	source.server.playerList.players.find { it.commandSource() === source.source }?.clientInformation()?.language()
		?: DEFAULT_LANGUAGE

/**
 * [players] のうち、権限レベル 2 以上のプレイヤーのチャットに、[translate] の結果をエラーとして赤い文字で表示する。
 *
 * mod の無いクライアントでも読めるように、プレイヤーの言語を [translate] に渡し、翻訳済みの文字列を送る。
 */
fun sendErrorToOperators(players: List<ServerPlayer>, translate: (language: String) -> String) {
	for (player in players) {
		if (!player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) continue
		player.sendSystemMessage(Component.literal(translate(player.clientInformation().language())).withStyle(ChatFormatting.RED))
	}
}

/** 同じ内容を、1 分に 1 回だけ通す。[currentMillis] は、戻ることのない時刻を返す。 */
class RepeatFilter(private val currentMillis: () -> Long) {
	/** 通した内容と時刻。通した順に並ぶので、古いものほど前にある。 */
	private val shownTimes = LinkedHashMap<Any, Long>()

	fun shouldShow(key: Any): Boolean {
		val now = currentMillis()
		val times = shownTimes.values.iterator()
		while (times.hasNext() && now - times.next() >= REPEAT_MILLIS) times.remove()
		return shownTimes.putIfAbsent(key, now) == null
	}
}

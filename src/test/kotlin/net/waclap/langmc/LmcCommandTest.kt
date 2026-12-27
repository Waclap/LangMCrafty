// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.StringReader
import com.mojang.brigadier.arguments.ArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.arguments.StringArgumentType.StringType
import com.mojang.brigadier.builder.ArgumentBuilder
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.builder.RequiredArgumentBuilder
import com.mojang.brigadier.exceptions.BuiltInExceptionProvider
import com.mojang.brigadier.exceptions.CommandExceptionType
import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.brigadier.tree.ArgumentCommandNode
import com.mojang.brigadier.tree.CommandNode
import com.mojang.brigadier.tree.LiteralCommandNode
import com.mojang.brigadier.tree.RootCommandNode
import io.netty.buffer.Unpooled
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.protocol.game.ClientboundCommandsPacket
import net.minecraft.resources.Identifier
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.waclap.langmc.compiler.ScriptParameter
import net.waclap.langmc.compiler.Type
import org.junit.jupiter.api.BeforeAll

class LmcCommandTest {
	private val command = LmcCommand(Languages(emptyMap()), { "en_us" }) { null }
	private val dispatcher = CommandDispatcher<CommandSourceStack>()
	private val source = createSource(permissions = LevelBasedPermissionSet.GAMEMASTER)

	/** 必須の引数と、デフォルト値のある引数を持つスクリプト。 */
	private val menu = LoadedScript(
		"a.Menu",
		listOf(
			ScriptParameter("title", Type.STRING, hasDefault = false),
			ScriptParameter("size", Type.INT, hasDefault = false),
			ScriptParameter("flag", Type.BOOL, hasDefault = true),
			ScriptParameter("note", Type.STRING, hasDefault = true),
		),
		permissionLevel = 2,
	)

	@Test
	fun `6 つの型の値を、宣言の順に読む`() {
		val parameters = listOf(Type.STRING, Type.INT, Type.LONG, Type.FLOAT, Type.DOUBLE, Type.BOOL).map(::required)

		assertEquals(
			listOf("a", -1, 3_000_000_000L, 0.5f, 1.25, true),
			read(" a -1 3000000000 0.5 1.25 true", parameters),
		)
	}

	@Test
	fun `引数の無いスクリプトでは、何も読まない`() {
		assertEquals(emptyList(), read("", emptyList()))
	}

	@Test
	fun `引用符で囲んだ文字列を、空白も含めて 1 つの値として読む`() {
		val parameters = listOf(required(Type.STRING), required(Type.STRING))

		assertEquals(listOf("a b  c", "日本 語"), read(""" "a b  c" "日本 語"""", parameters))
		assertEquals(listOf("", """"\"""), read(""" "" "\"\\"""", parameters))
	}

	@Test
	fun `引用符の無い文字列を、日本語や記号も含めて、次の空白の手前まで読む`() {
		val parameters = listOf(required(Type.STRING), required(Type.STRING))

		assertEquals(listOf("こんにちは、世界！", "@a[tag=x]"), read(" こんにちは、世界！ @a[tag=x]", parameters))
		// `'` と、途中にある `"` は、値の一部とする。
		assertEquals(listOf("'a", "b\"c"), read(" 'a b\"c", parameters))
	}

	@Test
	fun `デフォルト値のある引数は、後ろから省略できる`() {
		val parameters = listOf(required(Type.STRING), optional(Type.INT), optional(Type.BOOL))

		assertEquals(listOf("a"), read(" a", parameters))
		assertEquals(listOf("a", 1), read(" a 1", parameters))
		assertEquals(listOf("a", 1, false), read(" a 1 false", parameters))
		assertEquals(emptyList(), read("", parameters.drop(1)))
	}

	@Test
	fun `型に合わない値をエラーにする`() {
		assertReadError(" 1.5", Type.INT) { readerInvalidInt() }
		assertReadError(" a", Type.INT) { readerExpectedInt() }
		assertReadError(" a", Type.LONG) { readerExpectedLong() }
		assertReadError(" a", Type.FLOAT) { readerExpectedFloat() }
		assertReadError(" 1.2.3", Type.DOUBLE) { readerInvalidDouble() }
		assertReadError(" 1", Type.BOOL) { readerInvalidBool() }
		assertReadError(" 1a", Type.INT) { dispatcherExpectedArgumentSeparator() }
	}

	@Test
	fun `型の範囲に収まらない数値をエラーにする`() {
		assertReadError(" 2147483648", Type.INT) { readerInvalidInt() }
		assertReadError(" 9223372036854775808", Type.LONG) { readerInvalidLong() }
		assertReadError(" 1" + "0".repeat(39), Type.FLOAT) { floatTooHigh() }
		assertReadError(" -1" + "0".repeat(39), Type.FLOAT) { floatTooLow() }
		assertReadError(" 1" + "0".repeat(309), Type.DOUBLE) { doubleTooHigh() }
	}

	@Test
	fun `閉じていない引用符と、引用符の直後の文字をエラーにする`() {
		assertReadError(" \"a b", Type.STRING) { readerExpectedEndOfQuote() }
		assertReadError(" \"a\"b", Type.STRING) { dispatcherExpectedArgumentSeparator() }
	}

	@Test
	fun `必須の引数の不足をエラーにする`() {
		assertReadError("", Type.INT) { dispatcherUnknownCommand() }
		assertReadError(" 1", Type.INT, Type.STRING) { dispatcherUnknownCommand() }
		// 空白だけでは、空の文字列を渡したことにしない。
		assertReadError(" ", Type.STRING) { dispatcherUnknownCommand() }
		assertReadError("  a", Type.STRING) { dispatcherUnknownCommand() }
	}

	@Test
	fun `余分な引数をエラーにする`() {
		assertReadError(" 1") { dispatcherUnknownArgument() }
		assertReadError(" 1 2", Type.INT) { dispatcherUnknownArgument() }
		assertReadError(" a b", Type.STRING) { dispatcherUnknownArgument() }
	}

	@Test
	fun `string の引数は、レジストリを変えずに、標準の string としてクライアントに送る`() {
		val registered = BuiltInRegistries.COMMAND_ARGUMENT_TYPE.toList()
		registerStringArgument()

		command.register(dispatcher, listOf(menu))
		val title = sendToClient(dispatcher.root).getChild("lmc").getChild("a.Menu").getChild("title")
		val note = title.getChild("size").getChild("flag").getChild("note")

		assertEquals(StringType.QUOTABLE_PHRASE, stringType(title))
		assertEquals(StringType.GREEDY_PHRASE, stringType(note))
		assertEquals(registered, BuiltInRegistries.COMMAND_ARGUMENT_TYPE.toList())
	}

	@Test
	fun `引数を宣言の順に並べ、省略できる位置ごとに実行できるようにする`() {
		command.register(dispatcher, listOf(menu, LoadedScript("Empty", emptyList(), 2)))

		assertEquals(
			listOf("<title> <size>", "<title> <size> <flag>", "<title> <size> <flag> <note>"),
			dispatcher.getAllUsage(dispatcher.findNode(listOf("lmc", "a.Menu")), source, true).toList(),
		)
		assertEquals(listOf(""), dispatcher.getAllUsage(dispatcher.findNode(listOf("lmc", "Empty")), source, true).toList())

		for (valid in listOf("a.Menu 題名 1", "a.Menu \"a b\" 1 true", "a.Menu a 1 true メモ", "Empty")) {
			dispatcher.parseCommand("lmc $valid", source)
		}
	}

	@Test
	fun `読み込んだスクリプトの引数の間違いは、構文の間違いになる`() {
		command.register(dispatcher, listOf(menu, LoadedScript("Empty", emptyList(), 2)))

		assertSyntaxError("a.Menu a b") { readerExpectedInt() }
		assertSyntaxError("a.Menu a 1.5") { readerInvalidInt() }
		assertSyntaxError("a.Menu a 1 yes") { readerInvalidBool() }
		assertSyntaxError("a.Menu a 1 true b c") { dispatcherUnknownArgument() }
		assertSyntaxError("Empty 1") { dispatcherUnknownArgument() }
		// 引数が足りなければ、実行できる位置に着いていない。
		assertSyntaxError("a.Menu a") { null }
		assertSyntaxError("a.Menu") { null }
	}

	@Test
	fun `読み込んでいない名前は、引数も含めて受け付ける`() {
		for (scripts in listOf(emptyList(), listOf(menu))) {
			command.register(dispatcher, scripts)
			dispatcher.parseCommand("lmc a.Other", source)
			dispatcher.parseCommand("lmc a.Other あ 1 \"b c\"", source)
		}
	}

	@Test
	fun `script という名前のスクリプトがあっても、読み込んでいない名前を受け付ける`() {
		command.register(dispatcher, listOf(LoadedScript("script", listOf(required(Type.INT)), 2)))

		dispatcher.parseCommand("lmc Other", source)
		dispatcher.parseCommand("lmc Other 1", source)
		assertSyntaxError("script") { null }
		assertSyntaxError("script abc") { readerExpectedInt() }
	}

	@Test
	fun `スクリプト名と bool の値を、入力補完の候補に出す`() {
		command.register(dispatcher, listOf(menu, LoadedScript("Empty", emptyList(), 2)))

		assertEquals(listOf("a.Menu", "Empty"), suggest("lmc "))
		assertEquals(listOf("a.Menu"), suggest("lmc a"))
		assertEquals(listOf("false", "true"), suggest("lmc a.Menu a 1 "))
	}

	@Test
	fun `権限の足りない人には、候補を出さず、構文も使わせない`() {
		command.register(dispatcher, listOf(0, 2, 3).map { LoadedScript("Level$it", emptyList(), it) })

		// サーバーは、使えるノードだけをクライアントに送り、クライアントはその中から候補を出す。
		fun sentNames(source: CommandSourceStack): List<String> =
			dispatcher.root.getChild("lmc").children.filter { it is LiteralCommandNode && it.canUse(source) }.map { it.name }
		assertEquals(listOf("Level0", "Level2"), sentNames(source))
		assertEquals(listOf("Level0"), sentNames(source.withPermission(LevelBasedPermissionSet.MODERATOR)))
		assertSyntaxError("Level3") { dispatcherUnknownArgument() }
		dispatcher.parseCommand("lmc Level3", source.withPermission(LevelBasedPermissionSet.ADMIN))
	}

	@Test
	fun `差し替えると、前のスクリプトの構文が残らない`() {
		val size = ScriptParameter("size", Type.INT, hasDefault = false)
		val name = ScriptParameter("name", Type.STRING, hasDefault = false)
		command.register(dispatcher, listOf(menu, LoadedScript("Changed", listOf(size), 2)))
		command.register(dispatcher, listOf(LoadedScript("Changed", listOf(name), 0), LoadedScript("New", emptyList(), 2)))

		assertEquals(listOf("Changed", "New"), suggest("lmc "))
		assertEquals(listOf("<name>"), dispatcher.getAllUsage(dispatcher.findNode(listOf("lmc", "Changed")), source, true).toList())
		// 前の名前は、どの名前も受け付ける構文で解析される。
		dispatcher.parseCommand("lmc a.Menu", source)
		assertEquals(1, dispatcher.root.children.size)
	}

	@Test
	fun `引数の名前の重複や、デフォルト値の順序の間違いがあっても、構文を組み立てる`() {
		val parameters = listOf(optional(Type.INT), required(Type.STRING), optional(Type.INT))
		command.register(dispatcher, listOf(LoadedScript("Main", parameters, 2)))

		dispatcher.parseCommand("lmc Main 1 a", source)
		assertSyntaxError("Main 1") { null }
	}

	private fun suggest(input: String): List<String> =
		dispatcher.getCompletionSuggestions(dispatcher.parse(input, source)).get().list.map { it.text }

	/** `lmc` に続けて [arguments] を書くと、構文の間違いになることを確かめる。実行できる位置に着かないだけなら、[expected] は null を返す。 */
	private fun assertSyntaxError(arguments: String, expected: BuiltInExceptionProvider.() -> CommandExceptionType?) {
		val type = CommandSyntaxException.BUILT_IN_EXCEPTIONS.expected()
		if (type == null) {
			assertFailsWith<NoSuchElementException>(arguments) { dispatcher.parseCommand("lmc $arguments", source) }
		} else {
			val exception = assertFailsWith<CommandSyntaxException>(arguments) { dispatcher.parseCommand("lmc $arguments", source) }
			assertEquals(type, exception.type, "$arguments: ${exception.message}")
		}
	}

	private fun required(type: Type) = ScriptParameter("a", type, hasDefault = false)

	private fun optional(type: Type) = ScriptParameter("a", type, hasDefault = true)

	/** スクリプト名の後の [text] を、[parameters] に合わせて読む。 */
	private fun read(text: String, parameters: List<ScriptParameter>): List<Any> =
		readArguments(StringReader("lmc A$text").apply { cursor = "lmc A".length }, parameters)

	private fun assertReadError(text: String, vararg types: Type, expected: BuiltInExceptionProvider.() -> CommandExceptionType) {
		val exception = assertFailsWith<CommandSyntaxException>(text) { read(text, types.map(::required)) }
		assertEquals(CommandSyntaxException.BUILT_IN_EXCEPTIONS.expected(), exception.type, "$text: ${exception.message}")
	}

	private fun stringType(node: CommandNode<*>): StringType =
		assertIs<StringArgumentType>(assertIs<ArgumentCommandNode<*, *>>(node).type).type

	/** [root] をパケットに書き込み、mod の無いクライアントと同じ処理で読み直す。 */
	private fun sendToClient(root: RootCommandNode<CommandSourceStack>): RootCommandNode<CommandSourceStack> {
		val inspector = object : ClientboundCommandsPacket.NodeInspector<CommandSourceStack> {
			override fun suggestionId(node: ArgumentCommandNode<CommandSourceStack, *>): Identifier? = null

			override fun isExecutable(node: CommandNode<CommandSourceStack>): Boolean = node.command != null

			override fun isRestricted(node: CommandNode<CommandSourceStack>): Boolean = false
		}
		val builder = object : ClientboundCommandsPacket.NodeBuilder<CommandSourceStack> {
			override fun createLiteral(id: String): ArgumentBuilder<CommandSourceStack, *> = LiteralArgumentBuilder.literal<CommandSourceStack>(id)

			override fun createArgument(id: String, argumentType: ArgumentType<*>, suggestionId: Identifier?): ArgumentBuilder<CommandSourceStack, *> =
				@Suppress("UNCHECKED_CAST")
				RequiredArgumentBuilder.argument<CommandSourceStack, Any?>(id, argumentType as ArgumentType<Any?>)

			override fun configure(input: ArgumentBuilder<CommandSourceStack, *>, executable: Boolean, restricted: Boolean): ArgumentBuilder<CommandSourceStack, *> =
				if (executable) input.executes { 1 } else input
		}
		val buffer = FriendlyByteBuf(Unpooled.buffer())
		ClientboundCommandsPacket.STREAM_CODEC.encode(buffer, ClientboundCommandsPacket(root, inspector))
		return ClientboundCommandsPacket.STREAM_CODEC.decode(buffer)
			.getRoot(Commands.createValidationContext(VanillaRegistries.createLookup()), builder)
	}

	companion object {
		@BeforeAll
		@JvmStatic
		fun start() = startMinecraft()
	}
}

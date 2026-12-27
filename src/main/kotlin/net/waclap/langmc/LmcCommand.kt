// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import com.google.gson.JsonObject
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.CommandDispatcher.ARGUMENT_SEPARATOR_CHAR
import com.mojang.brigadier.StringReader
import com.mojang.brigadier.arguments.ArgumentType
import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.FloatArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.LongArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.ArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.context.ContextChain
import com.mojang.brigadier.exceptions.CommandSyntaxException
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.execution.ChainModifiers
import net.minecraft.commands.execution.CustomCommandExecutor
import net.minecraft.commands.execution.ExecutionControl
import net.minecraft.commands.execution.TraceCallbacks
import net.minecraft.commands.synchronization.ArgumentTypeInfo
import net.minecraft.commands.synchronization.ArgumentTypeInfos
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentUtils
import net.minecraft.server.MinecraftServer
import net.minecraft.server.permissions.Permission
import net.minecraft.server.permissions.PermissionLevel
import net.waclap.langmc.compiler.ScriptParameter
import net.waclap.langmc.compiler.Type

private const val NAME = "lmc"

/** どの名前も受け付けるノードの名前。同じ名前のスクリプトのノードと結合されないように、ファイル名に使えない文字を入れる。 */
private const val ANY_SCRIPT = "script/name"

private const val QUOTE = '"'

/**
 * `/lmc` コマンドの構文と実行。
 *
 * 構文は、入力補完と入力中の確認のためだけに使う。実行するときは、どのノードで解析されたかによらず、
 * 今の [currentScripts] から名前を探し、引数を原文から読み直す。
 * `/reload` の前に解析されたコマンドからも、新しい内容を実行するためである。
 *
 * @param languageOf コマンドを入力した人の言語。
 */
class LmcCommand(
	private val languages: Languages,
	private val languageOf: (CommandSourceStack) -> String,
	private val currentScripts: () -> LoadedScripts?,
) : CustomCommandExecutor.CommandAdapter<CommandSourceStack> {
	/** 実行中の、最も外側の `/lmc` の文脈。 */
	private var outermost: CommandSourceStack? = null

	/**
	 * [scripts] の名前と引数に合わせた構文を、前の構文と置き換えて登録する。
	 *
	 * どの名前も受け付ける構文も、いつも登録する。
	 * サーバーの起動時の mcfunction は、スクリプトを読み込む前に解析されるためである。
	 * 文字が一致する名前があれば Brigadier はほかのノードを試さないので、[scripts] の引数の間違いは構文の間違いになる。
	 */
	fun register(dispatcher: CommandDispatcher<CommandSourceStack>, scripts: Collection<LoadedScript> = emptyList()) {
		// 同じ名前のノードは結合されるため、先に取り除かないと、前のスクリプトの構文が残る。
		dispatcher.root.children.removeIf { it.name == NAME }
		val root = Commands.literal(NAME)
		for (script in scripts) root.then(Commands.literal(script.name).requires(script::canRun).withArguments(script.parameters))
		dispatcher.register(
			root.then(
				Commands.argument(ANY_SCRIPT, StringArgumentType.word()).executes(this)
					.then(Commands.argument("args", StringArgumentType.greedyString()).executes(this)),
			),
		)
	}

	/** このノードの下に、残りの引数 [parameters] を宣言の順に並べる。残りをすべて省略できるノードは、実行できる。 */
	private fun <T : ArgumentBuilder<CommandSourceStack, T>> T.withArguments(parameters: List<ScriptParameter>): T {
		if (parameters.all { it.hasDefault }) executes(this@LmcCommand)
		val next = parameters.firstOrNull() ?: return this
		return then(Commands.argument(next.name, next.argumentType(isLast = parameters.size == 1)).withArguments(parameters.drop(1)))
	}

	override fun run(
		sender: CommandSourceStack,
		currentStep: ContextChain<CommandSourceStack>,
		modifiers: ChainModifiers,
		output: ExecutionControl<CommandSourceStack>,
	) {
		// Minecraft のコマンドと同じく、対象ごとにキューに入れる。`return run` では、最初の対象だけを実行する。
		output.queueNext { context, frame ->
			context.incrementCost()
			val result = run(sender, currentStep.topContext, context.tracer())
			val isSuccess = result != null
			sender.callback().onResult(isSuccess, result ?: 0)
			if (modifiers.isReturn) {
				frame.returnValueConsumer().onResult(isSuccess, result ?: 0)
				frame.discard()
			}
		}
	}

	/** [context] に書かれたスクリプトを実行し、戻り値を返す。実行できないか、途中で止まれば null。 */
	private fun run(source: CommandSourceStack, context: CommandContext<CommandSourceStack>, tracer: TraceCallbacks?): Int? {
		// スクリプトの `runOrThrow` は、tracer に渡したメッセージを例外にする。
		fun trace(message: Message) = tracer?.onError(languages.translate(message))

		fun fail(message: Message): Int? {
			source.show(message)
			trace(message)
			return null
		}

		// 最初のノードは `lmc` で、次のノードがスクリプト名になる。
		val nameRange = context.nodes[1].range
		val name = nameRange.get(context.input)
		val scripts = currentScripts()
		val script = scripts?.find(name) ?: return fail(Message("langmc.command.unknown_script", listOf(name)))
		if (!script.canRun(source)) {
			return fail(Message("langmc.command.no_permission", listOf(name, "${script.permissionLevel}")))
		}
		val arguments = try {
			readArguments(StringReader(context.input).apply { cursor = nameRange.end }, script.parameters)
		} catch (exception: CommandSyntaxException) {
			source.sendFailure(
				Component.empty().append(ComponentUtils.fromMessage(exception.rawMessage)).append("\n${exception.context}"),
			)
			tracer?.onError(exception.message.orEmpty())
			return null
		}
		// スクリプトの中では出力を抑止しているため、中から呼び出した `/lmc` の例外は、最も外側の文脈で表示する。
		val previous = outermost
		val display = previous ?: source
		outermost = display
		try {
			return scripts.run(script, arguments, source) { message, isShown ->
				// サーバーのコンソールには、ログと同じ内容が 2 回出ないようにする。
				if (isShown && display.source !is MinecraftServer) display.show(message)
				trace(message)
			}
		} finally {
			outermost = previous
		}
	}

	/** コマンドを入力した人の言語で、[message] をエラーとして表示する。 */
	private fun CommandSourceStack.show(message: Message) =
		sendFailure(Component.literal(languages.translate(message, languageOf(this))))
}

/** [source] の権限レベルで、`/lmc` から実行できるか。 */
private fun LoadedScript.canRun(source: CommandSourceStack): Boolean =
	source.permissions().hasPermission(Permission.HasCommandLevel(PermissionLevel.byId(permissionLevel)))

/**
 * `string` の引数の型。`"` で始まれば閉じる `"` まで、それ以外は次の空白の手前までを読む。
 *
 * Brigadier の `string` は、引用符の外の日本語を受け付けないため、サーバーでだけこの型を使う。
 *
 * @property isLast 最後の引数なら true。
 */
internal class ScriptStringArgument(val isLast: Boolean) : ArgumentType<String> {
	override fun parse(reader: StringReader): String {
		if (reader.canRead() && reader.peek() == QUOTE) return reader.readQuotedString()
		val start = reader.cursor
		while (reader.canRead() && reader.peek() != ARGUMENT_SEPARATOR_CHAR) reader.skip()
		if (reader.cursor == start) throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().createWithContext(reader)
		return reader.string.substring(start, reader.cursor)
	}
}

/** [ScriptStringArgument] を、標準の `string` の型に置き換えてクライアントに送る。 */
private object ScriptStringInfo : ArgumentTypeInfo<ScriptStringArgument, ArgumentTypeInfo.Template<ScriptStringArgument>> {
	/**
	 * パケットの書き込みは、ここで返した値の `type()` に任される。そのため、この object のほかの関数は呼ばれない。
	 *
	 * クライアントの `string` も引用符の外の日本語を受け付けないので、最後の引数では、すべての文字を受け付ける型を使う。
	 */
	override fun unpack(argument: ScriptStringArgument): ArgumentTypeInfo.Template<ScriptStringArgument> {
		val type = if (argument.isLast) StringArgumentType.greedyString() else StringArgumentType.string()
		@Suppress("UNCHECKED_CAST")
		return ArgumentTypeInfos.unpack(type) as ArgumentTypeInfo.Template<ScriptStringArgument>
	}

	override fun serializeToNetwork(template: ArgumentTypeInfo.Template<ScriptStringArgument>, out: FriendlyByteBuf) = notUsed()

	override fun deserializeFromNetwork(input: FriendlyByteBuf): ArgumentTypeInfo.Template<ScriptStringArgument> = notUsed()

	override fun serializeToJson(template: ArgumentTypeInfo.Template<ScriptStringArgument>, out: JsonObject) = notUsed()

	private fun notUsed(): Nothing = throw UnsupportedOperationException("ScriptStringArgument is sent as a vanilla string argument")
}

/**
 * [ScriptStringArgument] を含むコマンドツリーを、クライアントに送れるようにする。
 *
 * レジストリに登録すると、mod の無いクライアントと内容が合わなくなるため、変換の対応表にだけ加える。
 */
internal fun registerStringArgument() {
	ArgumentTypeInfos.BY_CLASS[ScriptStringArgument::class.java] = ScriptStringInfo
}

/** この引数を読む型。[isLast] は、最後の引数なら true。 */
private fun ScriptParameter.argumentType(isLast: Boolean): ArgumentType<out Any> = when (type) {
	Type.STRING -> ScriptStringArgument(isLast)
	Type.INT -> IntegerArgumentType.integer()
	Type.LONG -> LongArgumentType.longArg()
	Type.FLOAT -> FloatArgumentType.floatArg()
	Type.DOUBLE -> DoubleArgumentType.doubleArg()
	Type.BOOL -> BoolArgumentType.bool()
	else -> error("Unsupported args type: $type")
}

/**
 * スクリプト名の直後にある [reader] の残りを、[parameters] の順に読む。
 *
 * 後ろの引数が省略されていれば、書かれた分だけを返す。
 *
 * @throws CommandSyntaxException 型に合わない値、必須の引数の不足、余分な引数があるとき。
 */
internal fun readArguments(reader: StringReader, parameters: List<ScriptParameter>): List<Any> {
	val errors = CommandSyntaxException.BUILT_IN_EXCEPTIONS
	val values = mutableListOf<Any>()
	for (parameter in parameters) {
		if (!reader.canRead()) {
			if (parameter.hasDefault) break
			throw errors.dispatcherUnknownCommand().createWithContext(reader)
		}
		reader.expect(ARGUMENT_SEPARATOR_CHAR)
		values += parameter.argumentType(isLast = parameter === parameters.last()).parse(reader)
		if (reader.canRead() && reader.peek() != ARGUMENT_SEPARATOR_CHAR) {
			throw errors.dispatcherExpectedArgumentSeparator().createWithContext(reader)
		}
	}
	if (reader.canRead()) throw errors.dispatcherUnknownArgument().createWithContext(reader)
	return values
}

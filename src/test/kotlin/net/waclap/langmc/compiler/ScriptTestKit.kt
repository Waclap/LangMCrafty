// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import com.google.gson.JsonParser
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.BuiltinExceptionKind
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmCommandException
import net.waclap.mcvm.interpreter.McvmCommandExecutor
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.interpreter.throwException
import net.waclap.mcvm.memory.pushDouble
import net.waclap.mcvm.memory.pushFloat
import net.waclap.mcvm.model.NativeProcess

/** 実行時の警告。 */
data class Warning(val path: String, val line: Int, val message: String)

/** 言語ファイルの名前と、その中のキーと文言。 */
val languages: Map<String, Map<String, String>> =
	File("src/main/resources/assets/langmc/lang").listFiles().orEmpty().associate { file ->
		file.name to JsonParser.parseString(file.readText()).asJsonObject.asMap().mapValues { it.value.asString }
	}

private val PLACEHOLDER = Regex("""%(?:(\d+)\$)?s""")

/** [text] の `%s` と `%1$s` が使う値の番号。1 から数える。 */
fun placeholderNumbers(text: String): Set<Int> {
	var next = 1
	return PLACEHOLDER.findAll(text.replace("%%", ""))
		.map { it.groupValues[1].toIntOrNull() ?: next++ }
		.toSet()
}

/** `§` を `$` に置き換える。Kotlin の埋め込みと区別するため、テストのソースでは `$` の代わりに `§` と書く。 */
fun String.withDollars(): String = replace('§', '$')

/** mod に含まれる標準クラスに、[sources] と [natives] を加えたもの。 */
internal fun libraryWith(vararg sources: SourceFile, natives: Map<String, NativeProcess> = emptyMap()) =
	StandardLibrary(STANDARD_LIBRARY.sources + sources, STANDARD_LIBRARY.natives + natives)

/** [ScriptTestKit] で失敗するコマンドと、`runOrThrow` で実行したときの例外のメッセージ。 */
val COMMAND_FAILURES = mapOf(
	"fail" to "command failed: fail: nothing changed",
	"invalid" to "unknown command: invalid",
)

/**
 * ソースを `Test.lmc` としてコンパイルして実行し、実行したコマンド、表示、警告を記録する。
 *
 * コマンドの結果は、最初の語で決まる。`execute if` があれば、その次の語を使う。
 * - `return 5`: 結果は 5。
 * - `fail`: 対象が見つからないときのように、実行時に失敗する。
 * - `invalid`: 構文の間違いか権限の不足で、実行できない。
 * - `crash`: コマンドの失敗ではない例外が起きる。
 * - ほかの語: 結果は 1。
 *
 * コンパイル時のコマンドの検査は、[commandExists] と [findCommandError] で決める。省略すると、すべて正しいとみなす。
 *
 * 標準クラスは、[library] のものにする。
 *
 * 修飾を展開した結果は、修飾の文字列ごとに [expansions] で決める。修飾の検査では、[Expansion.Invalid] だけを間違いとする。
 */
class ScriptTestKit internal constructor(
	commandExists: (name: String) -> Boolean = { true },
	findCommandError: (command: String) -> String? = { null },
	vm: Mcvm = Mcvm.create(),
	library: StandardLibrary = STANDARD_LIBRARY,
) {
	val commands = mutableListOf<String>()
	val printed = mutableListOf<String>()
	val warnings = mutableListOf<Warning>()

	/** コマンド、表示、警告を、起きた順に並べたもの。 */
	val events = mutableListOf<String>()

	/** コマンドと表示を、実行したときの文脈と組にして、起きた順に並べたもの。文脈の書き方は [FakeSourceStack] にある。 */
	val sourcedEvents = mutableListOf<Pair<String, String>>()

	/** `execute` に続けて書く修飾の文字列ごとの、展開の結果。ここに無い修飾を展開すると、テストが失敗する。 */
	val expansions = mutableMapOf<String, Expansion>()

	/** 展開しようとした修飾を、順に並べたもの。失敗したものも含む。 */
	val expandedModifiers = mutableListOf<String>()

	private val sources = FakeSourceStack { modifiers ->
		expandedModifiers += modifiers
		when (val expansion = expansions[modifiers]) {
			is Expansion.Targets -> expansion.names
			is Expansion.Invalid -> throw McvmCommandException(expansion.message)
			is Expansion.Failed -> throw McvmCommandException(expansion.message)
			// VM がコマンドの失敗に変換しないように、Error にする。
			null -> throw AssertionError("展開の結果を決めていない修飾: $modifiers")
		}
	}

	/** 文脈スタックに残っている、展開した修飾の数。 */
	val sourceDepth: Int
		get() = sources.depth

	val vm: Mcvm = vm.apply {
		val executor = McvmCommandExecutor { command ->
			commands += command
			events += command
			sourcedEvents += sources.current to command
			val words = command.removePrefix("execute if ").split(' ')
			when (words.first()) {
				"return" -> words[1].toInt()
				"fail" -> throw McvmCommandException("nothing changed")
				"invalid" -> throwException(BuiltinExceptionKind.COMMAND, "unknown command: $command")
				"crash" -> throwException(BuiltinExceptionKind.ARITHMETIC, "crashed")
				else -> 1
			}
		}
		installSources(executor, sources)
	}

	val compiler = Compiler(
		vm,
		CompilerHost(
			commandExists,
			findCommandError,
			findModifierError = { modifiers -> (expansions[modifiers] as? Expansion.Invalid)?.message },
			print = {
				printed += it
				events += "print: $it"
				sourcedEvents += sources.current to "print: $it"
			},
			warn = { path, line, message ->
				warnings += Warning(path, line, message)
				events += "warn $path:$line: $message"
			},
		),
		library,
	)

	/** [source] をコンパイルし、[run] で実行できる状態にする。 */
	fun load(source: String, externalCommands: Set<String> = emptySet()) {
		assertEquals(emptyList(), compile(source, externalCommands), source.take(1000))
		vm.confirm()
	}

	/** `args` に [arguments] を渡して実行し、戻り値を返す。 */
	fun run(vararg arguments: Any): Int {
		val types = arguments.map { argument ->
			when (argument) {
				is String -> Type.STRING.also { vm.pushString(argument) }
				is Int -> Type.INT.also { vm.pushInt(argument) }
				is Long -> Type.LONG.also { vm.pushLong(argument) }
				is Float -> Type.FLOAT.also { vm.pushFloat(argument) }
				is Double -> Type.DOUBLE.also { vm.pushDouble(argument) }
				is Boolean -> Type.BOOL.also { vm.pushInt(if (argument) 1 else 0) }
				else -> error("Unknown argument: $argument")
			}
		}
		vm.invokeStatic(CLASS_NAME, "main(${types.joinToString(";") { it.signature }})I")
		return vm.popInt()
	}

	/** 実行が例外で止まることを確かめ、その例外を返す。 */
	fun runError(vararg arguments: Any): ScriptError =
		compiler.describe(assertFailsWith<McvmRuntimeException> { run(*arguments) })

	/** [source] のコンパイルが失敗することを確かめ、エラーを返す。 */
	fun compileErrors(source: String, className: String = CLASS_NAME): List<CompileError> =
		compile(SourceFile(className, "Test.lmc", source)).also { assertTrue(it.isNotEmpty(), source.take(1000)) }

	fun compile(source: String, externalCommands: Set<String> = emptySet()): List<CompileError> =
		compile(SourceFile(CLASS_NAME, "Test.lmc", source, externalCommands))

	/** [sources] を 1 つのプロジェクトとしてコンパイルし、エラーを返す。空なら、登録されている。1 つの [ScriptTestKit] で 1 回だけ使える。 */
	fun compile(vararg sources: SourceFile): List<CompileError> =
		compile(SourceProject("lmc/test", isShared = true, sources.map(compiler::parse))).values.single()

	/**
	 * [projects] をまとめてコンパイルし、プロジェクトのパスごとのエラーを返す。1 つの [ScriptTestKit] で 1 回だけ使える。
	 *
	 * すべての言語の文言が、エラーの値を過不足なく使うことも確かめる。
	 */
	fun compile(vararg projects: SourceProject): Map<String, List<CompileError>> {
		val result = compiler.compile(projects.asList())
		assertEquals(emptyList(), result.libraryErrors)
		val errors = result.errors.mapKeys { it.key.path }
		for (error in errors.values.flatten()) {
			for ((file, texts) in languages) {
				val text = texts.getValue(error.kind.translationKey)
				assertEquals((1..error.args.size).toSet(), placeholderNumbers(text), "$file の ${error.kind}")
			}
		}
		return errors
	}

	/**
	 * クラス名とソースの組 [scripts] を持つプロジェクト。ソースの `§` は `$` に置き換える。
	 *
	 * [name] が `world/` で始まれば、ワールド側のプロジェクトにする。ファイルのパスは、`<name>/<フォルダ>/<ファイル名>.lmc`。
	 */
	fun project(
		name: String,
		vararg scripts: Pair<String, String>,
		unknownScripts: Set<String> = emptySet(),
		hasErrors: Boolean = unknownScripts.isNotEmpty(),
	) = SourceProject(
		name,
		isShared = !name.startsWith("world/"),
		scripts.map { (className, text) ->
			compiler.parse(SourceFile(className, "$name/${className.replace('.', '/')}.lmc", text.withDollars()))
		},
		unknownScripts,
		hasErrors,
	)

	/** 修飾を展開した結果。 */
	sealed interface Expansion {
		/** 対象が [names] の順に並ぶ。空なら、対象が 1 つも無い。 */
		class Targets(vararg names: String) : Expansion {
			val names: List<String> = names.asList()
		}

		/** 構文の間違い、使えない修飾、権限の不足。 */
		class Invalid(val message: String) : Expansion

		/** 構文は正しいが、適用に失敗する。 */
		class Failed(val message: String) : Expansion
	}

	companion object {
		const val CLASS_NAME = "Test"
	}
}

/**
 * VM の内部のインターフェース `VmSourceStack` の、テスト用の実装。モジュールの外では実装できないので、[Proxy] を通して VM に渡す。
 *
 * 文脈は、`server/alice/here` のように、最初の文脈 `server` に、適用した対象の名前を外側から順につなげて表す。
 */
private class FakeSourceStack(private val expand: (modifiers: String) -> List<String>) : InvocationHandler {
	/** 展開した対象の反復。最初の対象へ進むまでは、展開する前の文脈 [origin] のまま。 */
	private class Iteration(val origin: String, val targets: Iterator<String>) {
		var current = origin
	}

	private val iterations = mutableListOf<Iteration>()

	val depth: Int
		get() = iterations.size

	val current: String
		get() = iterations.lastOrNull()?.current ?: "server"

	override fun invoke(proxy: Any, method: Method, arguments: Array<out Any?>?): Any? {
		val argument = arguments?.firstOrNull()
		return when (method.name) {
			"getDepth" -> depth
			"expand" -> {
				val origin = current
				iterations += Iteration(origin, expand(argument as String).iterator())
				null
			}
			"hasIterationAbove" -> depth > argument as Int
			"advance" -> advance()
			"popIteration" -> {
				iterations.removeLast()
				null
			}
			// 積むのは反復だけなので、どちらも同じ動きになる。
			"rewind", "dropIterations" -> {
				while (depth > argument as Int) iterations.removeLast()
				null
			}
			else -> throw UnsupportedOperationException(method.name)
		}
	}

	private fun advance(): Boolean {
		val iteration = iterations.last()
		if (!iteration.targets.hasNext()) {
			iterations.removeLast()
			return false
		}
		iteration.current = "${iteration.origin}/${iteration.targets.next()}"
		return true
	}
}

/**
 * [executor] と [sources] を、修飾の展開に対応した実行器として設定する。
 *
 * 公開の `commandExecutor` では展開に対応できないので、VM の内部の `installCommandExecutor` をリフレクションで呼ぶ。
 */
private fun Mcvm.installSources(executor: McvmCommandExecutor, sources: FakeSourceStack) {
	// 内部の関数の名前には、`$` とモジュール名が付く。
	val install = Mcvm::class.java.methods.single { it.name.startsWith("installCommandExecutor$") && it.parameterCount == 3 }
	val (_, routeType, sourcesType) = install.parameterTypes
	val route = createProxy(routeType) { _, _, arguments -> executor.execute(arguments.first() as String) }
	install.invoke(this, executor, route, createProxy(sourcesType, sources))
}

private fun createProxy(type: Class<*>, handler: InvocationHandler): Any =
	Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler)

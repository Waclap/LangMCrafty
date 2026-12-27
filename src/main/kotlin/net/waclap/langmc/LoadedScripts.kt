// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import net.minecraft.commands.CommandSourceStack
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.waclap.langmc.compiler.Compiler
import net.waclap.langmc.compiler.ScriptParameter
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmInstructionLimitException
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.memory.pushDouble
import net.waclap.mcvm.memory.pushFloat
import net.waclap.mcvm.minecraft.withSource

/**
 * 実行できるスクリプト。
 *
 * @property permissionLevel `/lmc` での実行に必要な権限レベル。
 */
class LoadedScript(val name: String, val parameters: List<ScriptParameter>, val permissionLevel: Int)

/**
 * 1 回の読み込みの結果。読み込みのたびに、VM も含めて作り直す。
 *
 * @param log 実行が止まった理由を、ログに出す。[repeatFilter] で省いたものは渡さない。
 * @param notifyOperators `load` と `tick` の実行が止まった理由を、管理者に知らせる。[log] に渡したものだけを渡す。
 * @param scripts 実行できるスクリプトと、その名前。エラーのあるプロジェクトのものは含まない。
 * @property load サーバーの起動時と `/reload` 時に実行するスクリプト。実行する順に並ぶ。
 * @property tick 毎ティック実行するスクリプト。実行する順に並ぶ。
 * @property errors 読み込みで見つかったすべての間違い。
 */
class LoadedScripts(
	private val vm: Mcvm,
	private val compiler: Compiler,
	private val repeatFilter: RepeatFilter,
	private val log: (Message) -> Unit,
	private val notifyOperators: (Message) -> Unit,
	private val scripts: Map<String, LoadedScript>,
	val load: List<LoadedScript>,
	val tick: List<LoadedScript>,
	val errors: List<LoadError>,
) {
	/** スクリプトを実行している途中なら true。 */
	val isExecuting: Boolean
		get() = vm.isExecuting

	/** スクリプト [name]。存在しないか、プロジェクトを止めていれば null。 */
	fun find(name: String): LoadedScript? = scripts[name]

	/** `load` の項目を [source] で順に実行する。命令数は、項目ごとに数え直す。 */
	fun runLoad(source: CommandSourceStack) {
		for (script in load) {
			vm.resetInstructionCount()
			try {
				invoke(script, emptyList(), source)
			} catch (exception: McvmRuntimeException) {
				reportToOperators(script, exception)
			}
		}
		vm.resetInstructionCount()
	}

	/** `tick` の項目を [source] で順に実行する。命令数の上限に達したら、残りの項目を実行しない。 */
	fun runTick(source: CommandSourceStack) {
		for (script in tick) {
			try {
				invoke(script, emptyList(), source)
			} catch (exception: McvmRuntimeException) {
				reportToOperators(script, exception)
				// 残りの項目も、同じティックではすぐに打ち切られる。
				if (exception is McvmInstructionLimitException) return
			}
		}
	}

	/**
	 * [script] を [arguments] で実行し、戻り値を返す。
	 *
	 * 途中で止まれば、理由をログに出し、[onStop] に渡してから null を返す。
	 * ほかのスクリプトの中から呼び出され、命令数の上限で止まったときは、最も外側で 1 回だけ報告するため、例外を投げ直す。
	 *
	 * @param arguments 宣言の順に並べた引数の値。デフォルト値のある引数は、後ろから省略できる。
	 * @param onStop 止まった理由と、それを表示するかを受け取る。くり返しの制限で省くときは、表示しない。
	 */
	fun run(
		script: LoadedScript,
		arguments: List<Any>,
		source: CommandSourceStack,
		onStop: (message: Message, isShown: Boolean) -> Unit,
	): Int? = try {
		invoke(script, arguments, source)
	} catch (exception: McvmRuntimeException) {
		if (exception is McvmInstructionLimitException && isExecuting) throw exception
		reportStop(script, exception, onStop)
		null
	}

	/**
	 * [script] を実行し、戻り値を返す。
	 *
	 * 実行者、位置、向き、ワールドは [source] のまま変えず、権限レベルは 2 にして、コマンドの成功と失敗のメッセージを出さない。
	 */
	private fun invoke(script: LoadedScript, arguments: List<Any>, source: CommandSourceStack): Int =
		vm.withSource(source.withPermission(LevelBasedPermissionSet.GAMEMASTER).withSuppressedOutput()) {
			for (argument in arguments) push(argument)
			val types = script.parameters.take(arguments.size).joinToString(";") { it.type.signature }
			invokeStatic(script.name, "main($types)I")
			popInt()
		}

	private fun push(argument: Any) = when (argument) {
		is String -> vm.pushString(argument)
		is Int -> vm.pushInt(argument)
		is Long -> vm.pushLong(argument)
		is Float -> vm.pushFloat(argument)
		is Double -> vm.pushDouble(argument)
		is Boolean -> vm.pushInt(if (argument) 1 else 0)
		else -> error("Unsupported argument: $argument")
	}

	/** [script] の実行を止めた [exception] を、ログに出して [onStop] に渡す。 */
	private fun reportStop(
		script: LoadedScript,
		exception: McvmRuntimeException,
		onStop: (message: Message, isShown: Boolean) -> Unit,
	) {
		val isShown: Boolean
		val message: Message
		if (exception is McvmInstructionLimitException) {
			isShown = repeatFilter.shouldShow(script.name)
			message = Message("langmc.run.instruction_limit", listOf(script.name, "${exception.limit}"))
		} else {
			val error = compiler.describe(exception)
			val summary = listOfNotNull(error.kind, error.message).joinToString(": ")
			val position = error.path?.let { "\n  " + listOfNotNull(it, error.line).joinToString(":") }.orEmpty()
			isShown = repeatFilter.shouldShow(error)
			message = Message("langmc.run.exception", listOf(summary + position))
		}
		if (isShown) log(message)
		onStop(message, isShown)
	}

	/** `load` と `tick` の項目を止めた [exception] を、ログに出して管理者に知らせる。 */
	private fun reportToOperators(script: LoadedScript, exception: McvmRuntimeException) =
		reportStop(script, exception) { message, isShown -> if (isShown) notifyOperators(message) }
}

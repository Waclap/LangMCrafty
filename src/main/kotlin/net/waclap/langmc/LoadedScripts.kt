// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import net.minecraft.commands.CommandSourceStack
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.waclap.langmc.compiler.Compiler
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmInstructionLimitException
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.minecraft.withSource

/**
 * 1 回の読み込みの結果。読み込みのたびに、VM も含めて作り直す。
 *
 * @param report 実行が止まった理由の出力先。[repeatFilter] で省いたものは渡さない。
 * @property load サーバーの起動時と `/reload` 時に実行するスクリプトの名前。実行する順に並ぶ。
 * @property tick 毎ティック実行するスクリプトの名前。実行する順に並ぶ。
 * @property errors 読み込みで見つかったすべての間違い。
 */
class LoadedScripts(
	private val vm: Mcvm,
	private val compiler: Compiler,
	private val repeatFilter: RepeatFilter,
	private val report: (Message) -> Unit,
	val load: List<String>,
	val tick: List<String>,
	val errors: List<LoadError>,
) {
	/** スクリプトを実行している途中なら true。 */
	val isExecuting: Boolean
		get() = vm.isExecuting

	/** `load` の項目を [source] で順に実行する。命令数は、項目ごとに数え直す。 */
	fun runLoad(source: CommandSourceStack) {
		for (name in load) {
			vm.resetInstructionCount()
			run(name, source)
		}
		vm.resetInstructionCount()
	}

	/** `tick` の項目を [source] で順に実行する。命令数の上限に達したら、残りの項目を実行しない。 */
	fun runTick(source: CommandSourceStack) {
		for (name in tick) {
			try {
				invoke(name, source)
			} catch (exception: McvmRuntimeException) {
				reportStop(name, exception)
				// 残りの項目も、同じティックではすぐに打ち切られる。
				if (exception is McvmInstructionLimitException) return
			}
		}
	}

	/** スクリプト [name] を実行し、戻り値を返す。途中で止まれば、理由を報告して null を返す。 */
	private fun run(name: String, source: CommandSourceStack): Int? = try {
		invoke(name, source)
	} catch (exception: McvmRuntimeException) {
		reportStop(name, exception)
		null
	}

	/**
	 * スクリプト [name] を実行し、戻り値を返す。
	 *
	 * 実行者、位置、向き、ワールドは [source] のまま変えず、権限レベルは 2 にして、コマンドの成功と失敗のメッセージを出さない。
	 */
	private fun invoke(name: String, source: CommandSourceStack): Int =
		vm.withSource(source.withPermission(LevelBasedPermissionSet.GAMEMASTER).withSuppressedOutput()) {
			invokeStatic(name, "main()I")
			popInt()
		}

	/** スクリプト [name] の実行を止めた [exception] を報告する。 */
	private fun reportStop(name: String, exception: McvmRuntimeException) {
		if (exception is McvmInstructionLimitException) {
			if (repeatFilter.shouldShow(name)) {
				report(Message("langmc.run.instruction_limit", listOf(name, "${exception.limit}")))
			}
			return
		}
		val error = compiler.describe(exception)
		if (!repeatFilter.shouldShow(error)) return
		val summary = listOfNotNull(error.kind, error.message).joinToString(": ")
		val position = error.path?.let { "\n  " + listOfNotNull(it, error.line).joinToString(":") }.orEmpty()
		report(Message("langmc.run.exception", listOf(summary + position)))
	}
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.context.ContextChain
import net.minecraft.SharedConstants
import net.minecraft.commands.CommandResultCallback
import net.minecraft.commands.CommandSource
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.execution.ExecutionContext
import net.minecraft.commands.execution.TraceCallbacks
import net.minecraft.network.chat.Component
import net.minecraft.server.Bootstrap
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.minecraft.server.permissions.PermissionSet
import net.minecraft.util.profiling.InactiveProfiler
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3

/** レジストリなどを使えるようにする。何度呼んでもよい。 */
fun startMinecraft() {
	SharedConstants.tryDetectVersion()
	Bootstrap.bootStrap()
}

/** コマンドを実行する文脈。Kotlin から null を渡せないワールドとサーバーを、無いままにして作る。 */
fun createSource(
	source: CommandSource = CommandSource.NULL,
	permissions: PermissionSet = LevelBasedPermissionSet.OWNER,
): CommandSourceStack = CommandSourceStack::class.java.constructors.single { it.parameterCount == 9 }.newInstance(
	source, Vec3(1.0, 2.0, 3.0), Vec2(4f, 5f), null, permissions, "Test", Component.literal("Test"), null, null,
) as CommandSourceStack

/** 解析に成功した [command]。 */
fun CommandDispatcher<CommandSourceStack>.parseCommand(command: String, source: CommandSourceStack): ContextChain<CommandSourceStack> {
	val parsed = parse(command, source)
	Commands.validateParseResults(parsed)
	return ContextChain.tryFlatten(parsed.context.build(command)).orElseThrow()
}

/** サーバーと同じ手順で、キューが空になるまで実行する。[returned] は `return` の値を受け取る。 */
fun ContextChain<CommandSourceStack>.execute(
	source: CommandSourceStack,
	returned: CommandResultCallback = CommandResultCallback.EMPTY,
	tracer: TraceCallbacks? = null,
) {
	ExecutionContext<CommandSourceStack>(1000, 1000, InactiveProfiler.INSTANCE).use { context ->
		context.tracer(tracer)
		ExecutionContext.queueInitialCommandExecution(context, topContext.input, this, source, returned)
		context.runCommandQueue()
	}
}

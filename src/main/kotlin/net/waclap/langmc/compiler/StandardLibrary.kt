// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.model.McvmInstance
import net.waclap.mcvm.model.NativeProcess

/**
 * 標準クラスのファイル [sources]。利用者のプロジェクトと同じ処理でコンパイルする。
 *
 * [natives] は、`fun native` の処理。キーは、`lmc.lang.Object.hash()I` のような、クラス名と VM のシグネチャをつなげたもの。
 * 処理は、最後の引数から順に、レシーバーまでをスタックから取り出す。
 */
internal class StandardLibrary(val sources: List<SourceFile>, val natives: Map<String, NativeProcess>)

/** mod に含まれる標準クラス。 */
internal val STANDARD_LIBRARY = StandardLibrary(
	listOf(OBJECT_CLASS).map(::readLibrarySource),
	mapOf(
		"$OBJECT_CLASS.hash()I" to NativeProcess { it.pushInt(System.identityHashCode(it.popObject())) },
		"$OBJECT_CLASS.$TO_STRING()T" to NativeProcess { it.pushString(it.popObject().className) },
	),
)

/** すべてのクラスの親になるクラス。 */
internal const val OBJECT_CLASS = "lmc.lang.Object"

/** `==` で呼び出す、[OBJECT_CLASS] の関数の名前。 */
internal const val EQUALS = "equals"

/** 文字列への変換で呼び出す、[OBJECT_CLASS] の関数の名前。 */
internal const val TO_STRING = "toString"

/** パッケージを除いたクラス名。 */
private val McvmObject?.className: String
	get() = (this as McvmInstance).mcvmClass.name.substringAfterLast('.')

/** mod のリソースにある、標準クラス [className] のファイル。 */
private fun readLibrarySource(className: String): SourceFile {
	val path = "langmc/library/${className.replace('.', '/')}.lmc"
	val stream = StandardLibrary::class.java.classLoader.getResourceAsStream(path) ?: error("$path is missing")
	return SourceFile(className, path, stream.use { it.readBytes().decodeToString() })
}

// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import net.waclap.mcvm.interpreter.BuiltinExceptionKind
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
		"$OBJECT_CLASS.$HASH()I" to NativeProcess { it.pushInt(System.identityHashCode(it.popObject())) },
		"$OBJECT_CLASS.$TO_STRING()T" to NativeProcess { it.pushString(it.popObject().className) },
	),
)

/** すべてのクラスの親になるクラス。 */
internal const val OBJECT_CLASS = "lmc.lang.Object"

/** `==` で呼び出す、[OBJECT_CLASS] の関数の名前。 */
internal const val EQUALS = "equals"

/** ハッシュ値を計算する、[OBJECT_CLASS] の関数の名前。 */
internal const val HASH = "hash"

/** 文字列への変換で呼び出す、[OBJECT_CLASS] の関数の名前。 */
internal const val TO_STRING = "toString"

/** 言語で使える VM の例外と、そのクラス名。[BuiltinExceptionKind.BASE] のほかは、すべてその子クラスになる。 */
private val EXCEPTION_NAMES: Map<BuiltinExceptionKind, String> = listOf(
	BuiltinExceptionKind.BASE,
	BuiltinExceptionKind.ARITHMETIC,
	BuiltinExceptionKind.INDEX_OUT_OF_BOUNDS,
	BuiltinExceptionKind.CLASS_CAST,
	BuiltinExceptionKind.NEGATIVE_ARRAY_SIZE,
	BuiltinExceptionKind.STACK_OVERFLOW,
	BuiltinExceptionKind.COMMAND,
	BuiltinExceptionKind.NULL_POINTER,
	BuiltinExceptionKind.CLASS_INIT,
).associateWith { "lmc.lang.${it.className.removePrefix(BUILTIN_PACKAGE)}" }

/** [className] が、標準の例外のクラス名か。 */
internal fun isStandardException(className: String): Boolean = className in EXCEPTION_NAMES.values

/** 標準ライブラリの [project] のクラスとして使う、標準の例外。VM にあるクラスを表すので、ファイルは無い。 */
internal fun createStandardExceptions(project: SourceProject): List<ClassSymbol> {
	val classes = EXCEPTION_NAMES.mapValues { (kind, name) ->
		ClassSymbol(
			name,
			project,
			ClassKind.CLASS,
			Access.PUBLIC,
			isOpen = kind == BuiltinExceptionKind.BASE,
			isAbstract = false,
			isUnreadable = false,
			hasUnknownAccess = false,
			vmName = kind.className,
		)
	}
	val base = classes.getValue(BuiltinExceptionKind.BASE)
	val message = FieldSymbol(base, "message", Access.PUBLIC, Access.PUBLIC, isReadOnly = true, getterKind = FunctionKind.VIRTUAL)
	message.knownType = Type.STRING
	base.fields = mapOf(message.name to message)
	// VM は、最初のフィールドにメッセージを入れる。
	base.instanceFieldCount = 1
	val defaultMessage = Function(base, "constructor:message", emptyList(), listOf(Type.STRING))
	for (symbol in classes.values) {
		if (symbol != base) symbol.parent = base
		val parameters = listOf(FunctionParameter("message", Type.STRING, defaultMessage))
		symbol.constructors = listOf(Function(symbol, "constructor", parameters, emptyList(), FunctionKind.CONSTRUCTOR))
	}
	return classes.values.toList()
}

/** パッケージを除いたクラス名。 */
private val McvmObject?.className: String
	get() = (this as McvmInstance).mcvmClass.name.substringAfterLast('.')

/** mod のリソースにある、標準クラス [className] のファイル。 */
private fun readLibrarySource(className: String): SourceFile {
	val path = "langmc/library/${className.replace('.', '/')}.lmc"
	val stream = StandardLibrary::class.java.classLoader.getResourceAsStream(path) ?: error("$path is missing")
	return SourceFile(className, path, stream.use { it.readBytes().decodeToString() })
}

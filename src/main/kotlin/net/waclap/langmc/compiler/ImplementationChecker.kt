// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** [scope] の抽象クラスではないクラスに、上書きしていない抽象メソッドがあれば報告する。すべてのファイルの宣言を調べた後に呼び出す。 */
internal fun checkImplemented(scope: FileScope) {
	val definition = scope.script.script.classDeclaration ?: return
	val file = scope.file
	if (file.isAbstract || file.hasUnknownMembers) return
	// 抽象クラスではない親クラスに不足しているものは、そのクラスで報告する。
	val functions = file.lineage.drop(1).takeWhile { it.isAbstract }.flatMap { it.functions.values }.filterNotNull()
	for (function in functions.distinctBy { it.name }) {
		// 子クラスに近いクラスにも同じ名前の関数があれば、間違いもそのクラスで報告済み。
		if (!function.isAbstract || function.access == Access.PRIVATE || function.name in file.functions) continue
		scope.report(definition.line, ErrorKind.NOT_IMPLEMENTED, function.name, function.owner.name)
	}
}

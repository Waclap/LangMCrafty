// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/**
 * 型を省略したすべてのフィールドの型を、初期値から決める。決められなければ、報告して [Type.UNKNOWN] にする。
 *
 * [files] は、すべてのファイルと、その宣言。初期値は、[createChecker] で作った、間違いを報告しない [Checker] で調べる。
 */
internal fun inferFieldTypes(files: Map<FileScope, Declarations>, createChecker: (FileScope, Declarations) -> Checker) {
	val fields = files.flatMap { (scope, declarations) ->
		val checker by lazy { createChecker(scope, declarations) }
		declarations.fields.filter { it.symbol.knownType == null }.map { it.symbol to UntypedField(it.declaration, scope) { checker } }
	}.toMap()
	for (first in fields.keys) {
		// 初期値の中で使うほかのフィールドを、先に調べる。長く連なっていてもよいように、再帰しない。
		val pending = mutableListOf(first)
		while (pending.isNotEmpty()) {
			val symbol = pending.last()
			val field = fields.getValue(symbol)
			val value = field.declaration.value
			try {
				if (symbol.knownType == null) {
					val type = if (value == null) Type.UNKNOWN else field.checker().inferType(value)
					if (type == Type.NULL) field.scope.report(field.declaration.line, ErrorKind.UNKNOWN_NULL_TYPE, field.declaration.name)
					symbol.knownType = type.takeUnless { it == Type.NULL } ?: Type.UNKNOWN
				}
				pending.removeLast()
			} catch (e: UnknownFieldTypeException) {
				val start = pending.indexOf(e.field)
				if (start < 0) {
					pending += e.field
					continue
				}
				// 互いの型を使っている。
				val circular = pending.subList(start, pending.size)
				for (other in circular) {
					other.knownType = Type.UNKNOWN
					val (declaration, scope) = fields.getValue(other)
					scope.report(declaration.line, ErrorKind.UNKNOWN_FIELD_TYPE, declaration.name)
				}
				circular.clear()
			}
		}
	}
}

private data class UntypedField(val declaration: FieldDeclaration, val scope: FileScope, val checker: () -> Checker)

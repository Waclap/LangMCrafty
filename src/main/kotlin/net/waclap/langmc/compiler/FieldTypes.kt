// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/**
 * 型を省略したすべてのフィールドの型を、初期値から決める。決められなければ、報告して [Type.UNKNOWN] にする。
 *
 * [files] は、すべてのファイルと、その宣言。初期値の間違いは、ここでは報告しない。
 */
internal fun inferFieldTypes(files: Map<FileScope, Declarations>, createChecker: (FileScope, Declarations) -> Checker) {
	val fields = files.flatMap { (scope, declarations) ->
		val checker by lazy { createChecker(scope.copy(), declarations) }
		declarations.fields.filter { it.symbol.knownType == null }.map { it.symbol to UntypedField(it.declaration, scope) { checker } }
	}.toMap()
	resolveInOrder(
		fields.keys,
		resolve = { symbol ->
			val field = fields.getValue(symbol)
			val value = field.declaration.value
			try {
				if (symbol.knownType == null) {
					val type = if (value == null) Type.UNKNOWN else field.checker().inferType(value, symbol.isStatic)
					if (type == Type.NULL) field.scope.report(field.declaration.line, ErrorKind.UNKNOWN_NULL_TYPE, field.declaration.name)
					symbol.knownType = type.takeUnless { it == Type.NULL } ?: Type.UNKNOWN
				}
				null
			} catch (e: UnknownFieldTypeException) {
				e.field
			}
		},
		// 互いの型を使っている。
		breakCircle = { circular ->
			for (symbol in circular) {
				symbol.knownType = Type.UNKNOWN
				val (declaration, scope) = fields.getValue(symbol)
				scope.report(declaration.line, ErrorKind.UNKNOWN_FIELD_TYPE, declaration.name)
			}
		},
	)
}

/**
 * [symbols] のすべてを [resolve] で決める。ほかのものを先に決める必要があれば、[resolve] はそれを返し、後でもう一度呼び出される。
 *
 * 互いを必要としているものは、[breakCircle] に渡して決める。長く連なっていてもよいように、再帰しない。
 */
internal fun <T> resolveInOrder(symbols: Iterable<T>, resolve: (T) -> T?, breakCircle: (List<T>) -> Unit) {
	for (first in symbols) {
		val pending = linkedSetOf(first)
		while (pending.isNotEmpty()) {
			val symbol = pending.last()
			val required = resolve(symbol)
			if (required == null) {
				pending -= symbol
			} else if (!pending.add(required)) {
				val circular = pending.dropWhile { it != required }
				breakCircle(circular)
				pending -= circular.toSet()
			}
		}
	}
}

private data class UntypedField(val declaration: FieldDeclaration, val scope: FileScope, val checker: () -> Checker)

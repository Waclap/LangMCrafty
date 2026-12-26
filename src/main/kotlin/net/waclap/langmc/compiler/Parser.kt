// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** [source] を構文木にする。間違いは [errors] に集める。 */
internal class Parser(private val source: SourceFile) {
	val errors = mutableListOf<CompileError>()

	fun parse(): List<CommandLine> = readLines(source.text).mapNotNull(::parseLine)

	private fun parseLine(line: SourceLine): CommandLine? {
		when {
			line.isIndented -> report(line, ErrorKind.UNSUPPORTED_INDENT)
			line.isCode -> report(line, ErrorKind.UNSUPPORTED_LINE, line.head)
			line.text.endsWith('\\') -> report(line, ErrorKind.UNSUPPORTED_CONTINUATION)
			EMBEDDING in line.text -> report(line, ErrorKind.UNSUPPORTED_EMBEDDING)
			else -> return CommandLine(line.number, line.text)
		}
		return null
	}

	private fun report(line: SourceLine, kind: ErrorKind, vararg args: String) {
		errors += CompileError(source.path, line.number, kind, args.toList())
	}

	private companion object {
		/** `$名前`、`${式}`、`\$` のどれか。 */
		val EMBEDDING = Regex("""\$[A-Za-z_{]|\\\$""")
	}
}

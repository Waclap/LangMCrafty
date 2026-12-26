// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** [source] を構文木にする。間違いは [errors] に集める。 */
internal class Parser(private val source: SourceFile) {
	val errors = mutableListOf<CompileError>()

	private val reader = LineReader(source.text)

	/** ファイルで最初に使われたインデントの文字。 */
	private var indentChar: Char? = null
	private var hasMixedIndent = false

	fun parse(): List<CommandLine> {
		val script = mutableListOf<CommandLine>()
		val width = reader.peek()?.indent?.length ?: 0
		var previousWidth = width
		while (true) {
			val line = reader.next() ?: return script
			// スペースとタブの幅は比べられないので、混在した行では幅を調べない。
			if (checkIndentChars(line)) {
				val lineWidth = line.indent.length
				// 同じ幅でずれた行が続くときは、最初の行だけを報告する。
				if (lineWidth != width && lineWidth != previousWidth) {
					report(line.number, ErrorKind.INCONSISTENT_INDENT, "$width", "$lineWidth")
				}
				previousWidth = lineWidth
			}
			parseLine(line)?.let { script += it }
		}
	}

	/** [line] のインデントが、ファイルで最初に使われた文字だけなら true。混在は最初の 1 か所だけを報告する。 */
	private fun checkIndentChars(line: SourceLine): Boolean {
		val expected = indentChar ?: line.indent.firstOrNull()
		indentChar = expected
		if (line.indent.all { it == expected }) return true

		if (!hasMixedIndent) report(line.number, ErrorKind.MIXED_INDENT)
		hasMixedIndent = true
		return false
	}

	private fun parseLine(line: SourceLine): CommandLine? = when {
		line.head == "*" -> parseCommand(line.number, line.text.drop(1).trimStart())
		line.isCode -> {
			report(line.number, ErrorKind.UNSUPPORTED_LINE, line.head)
			skipBlock(line)
			null
		}
		else -> parseCommand(line.number, line.text)
	}

	private fun parseCommand(number: Int, text: String): CommandLine? {
		val parts = reader.readContinued(text)
		if (parts.last().endsWith('\\')) {
			report(number + parts.lastIndex, ErrorKind.MISSING_CONTINUATION)
			return null
		}

		val command = parts.joinToString("") { it.removeSuffix("\\") }.trimEnd()
		val embedding = EMBEDDING.find(command) ?: return CommandLine(number, command)
		var end = 0
		val part = parts.indexOfFirst {
			end += it.removeSuffix("\\").length
			embedding.range.first < end
		}
		report(number + part, ErrorKind.UNSUPPORTED_EMBEDDING)
		return null
	}

	/** [owner] より深くインデントされた行を読み飛ばす。中の間違いは報告しない。 */
	private fun skipBlock(owner: SourceLine) {
		while (true) {
			val line = reader.peek() ?: return
			if (line.indent.length <= owner.indent.length) return
			reader.next()
			// コマンド行の続きは、インデントが浅くてもブロックの一部になる。
			if (!line.isCode) reader.readContinued(line.text)
		}
	}

	private fun report(line: Int, kind: ErrorKind, vararg args: String) {
		errors += CompileError(source.path, line, kind, args.toList())
	}

	private companion object {
		/** `$名前`、`${式}`、`\$` のどれか。 */
		val EMBEDDING = Regex("""\$[A-Za-z_{]|\\\$""")
	}
}

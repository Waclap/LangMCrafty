// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

import kotlin.test.assertEquals

/** 1 つのプロジェクトに置いた、クラスの定義のあるファイルを調べるテストの共通処理。 */
abstract class ClassTestKit {
	/** [source] を `Test` というファイルとして、[others] と一緒にコンパイルして実行し、実行したコマンドを確かめる。 */
	protected fun assertCommands(source: String, vararg expected: String, others: Array<Pair<String, String>> = emptyArray()) =
		assertEquals(expected.toList(), run("Test" to source, *others), source.take(1000))

	/** [source] を `Test` というファイルとして、[others] と一緒にコンパイルしたときのエラーを確かめる。 */
	protected fun assertErrors(source: String, vararg expected: CompileError, others: Array<Pair<String, String>> = emptyArray()) =
		assertEquals(expected.toList(), compileErrors("Test" to source, *others), source.take(1000))

	/** 1 つのプロジェクトの [files] をコンパイルし、最初のファイルか `User` という名前のファイルを実行して、実行したコマンドを返す。 */
	protected fun run(vararg files: Pair<String, String>): List<String> {
		val kit = load(*files)
		val names = files.map { it.first }
		kit.vm.invokeStatic(names.find { it.substringAfterLast('.') == "User" } ?: names.first(), "main()I")
		assertEquals(1, kit.vm.popInt())
		return kit.commands
	}

	/** 1 つのプロジェクトの [files] を [kit] でコンパイルし、実行できる状態にする。 */
	protected fun load(vararg files: Pair<String, String>, kit: ScriptTestKit = ScriptTestKit()): ScriptTestKit {
		assertEquals(emptyList(), kit.compile(kit.project("lmc/p", *files.trimmed())).values.single(), files.first().second.take(1000))
		kit.vm.confirm()
		return kit
	}

	/** [files] の順番を入れ替えても、[run] で [expected] のコマンドを実行することを確かめる。 */
	protected fun assertRuns(vararg files: Pair<String, String>, expected: List<String>) {
		assertEquals(expected, run(*files))
		assertEquals(expected, run(*files.reversedArray()))
	}

	/** [files] の順番を入れ替えても、エラーが [expected] だけであることを確かめる。 */
	protected fun assertFileErrors(vararg files: Pair<String, String>, expected: List<CompileError>) {
		val order = compareBy<CompileError>({ it.path }, { it.line }, { it.kind })
		assertEquals(expected.sortedWith(order), compileErrors(*files).sortedWith(order))
		assertEquals(expected.sortedWith(order), compileErrors(*files.reversedArray()).sortedWith(order))
	}

	protected fun compileErrors(vararg files: Pair<String, String>): List<CompileError> {
		val kit = ScriptTestKit()
		return kit.compile(kit.project("lmc/p", *files.trimmed())).values.single()
	}

	private fun Array<out Pair<String, String>>.trimmed() =
		map { (name, source) -> name to if (source.startsWith("\n")) source.trimIndent() else source }.toTypedArray()

	protected fun error(line: Int, kind: ErrorKind, vararg args: String) = fileError("Test", line, kind, *args)

	protected fun fileError(className: String, line: Int, kind: ErrorKind, vararg args: String) =
		CompileError("lmc/p/${className.replace('.', '/')}.lmc", line, kind, args.toList())
}

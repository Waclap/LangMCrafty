// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.nio.file.DirectoryIteratorException
import java.nio.file.FileSystemException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.absolute
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.relativeToOrNull
import kotlin.io.path.visitFileTree
import net.waclap.langmc.compiler.ErrorKind
import net.waclap.langmc.compiler.isValidName

/**
 * 1 つのプロジェクト。
 *
 * @property path エラーに表示する、プロジェクトフォルダのパス。
 * @property isShared すべてのワールドで使う共通側のプロジェクトなら true、ワールド側のプロジェクトなら false。
 * @property settingsText `settings.json` の内容。ファイルが無いか、読み取れなければ null。
 * @property errors 読み取れなかったファイルと、スクリプト名を決められないファイルのエラー。
 */
class Project(
	val name: String,
	val path: String,
	val isShared: Boolean,
	val scripts: List<ScriptFile>,
	val settingsText: String?,
	val errors: List<LoadError>,
)

/**
 * `.lmc` のファイル。
 *
 * @property name フォルダの構成とファイル名から決めたスクリプト名。
 * @property path エラーに表示するパス。
 * @property text ファイルの内容。読み取れなければ null。
 */
class ScriptFile(val name: String, val path: String, val text: String?)

/** 読み込みで見つかった間違い。[line] は、行が分からなければ null。 */
data class LoadError(val path: String, val line: Int?, val key: String, val args: List<String> = emptyList())

/** 共通側、ワールド側の順に、それぞれプロジェクト名の順で返す。 */
fun findProjects(gameFolder: Path, worldFolder: Path): List<Project> {
	val root = gameFolder.absolute().normalize()
	return findProjectsIn(root.resolve("lmc"), root, isShared = true) +
		findProjectsIn(worldFolder.absolute().normalize().resolve("lmc"), root, isShared = false)
}

private fun findProjectsIn(folder: Path, root: Path, isShared: Boolean): List<Project> {
	if (!folder.isDirectory()) return emptyList()
	// どのプロジェクトがあるか分からないので、フォルダを 1 つのプロジェクトとみなしてエラーを報告する。
	fun unreadable(exception: IOException): List<Project> {
		val path = displayPath(folder, root)
		return listOf(Project(folder.name, path, isShared, emptyList(), null, listOf(readError(path, exception))))
	}
	val entries = try {
		folder.listDirectoryEntries()
	} catch (exception: IOException) {
		return unreadable(exception)
	} catch (exception: DirectoryIteratorException) {
		// 一覧の途中で読み取れなくなったとき。
		return unreadable(exception.cause ?: IOException(exception))
	}
	return entries.filter { it.isDirectory() }.sortedBy { it.name }.map { readProject(it, root, isShared) }
}

private fun readProject(folder: Path, root: Path, isShared: Boolean): Project {
	val errors = mutableListOf<LoadError>()
	fun reportFailure(path: Path, exception: IOException) {
		errors += readError(displayPath(path, root), exception)
	}
	fun readText(file: Path): String? = try {
		// Kotlin の readText は、UTF-8 でない部分をエラーにせずに置き換える。
		Files.readString(file)
	} catch (exception: IOException) {
		reportFailure(file, exception)
		null
	}

	val files = mutableListOf<Path>()
	folder.visitFileTree(followLinks = true) {
		onVisitFile { file, _ ->
			if (file.extension == "lmc") files.add(file)
			FileVisitResult.CONTINUE
		}
		onVisitFileFailed { path, exception ->
			reportFailure(path, exception)
			FileVisitResult.CONTINUE
		}
		onPostVisitDirectory { path, exception ->
			if (exception != null) reportFailure(path, exception)
			FileVisitResult.CONTINUE
		}
	}

	val scripts = files.sortedBy { displayPath(it, root) }.mapNotNull { file ->
		val path = displayPath(file, root)
		val names = folder.relativize(file).map { it.name }.dropLast(1) + file.nameWithoutExtension
		if (names.any { '.' in it }) {
			// `.` でつなげると、フォルダの区切りと見分けられなくなる。
			names.filterNot(::isValidName).mapTo(errors) {
				LoadError(path, 1, ErrorKind.INVALID_SCRIPT_NAME.translationKey, listOf(it))
			}
			null
		} else {
			ScriptFile(names.joinToString("."), path, readText(file))
		}
	}
	val settings = folder.resolve("settings.json")
	val settingsText = if (settings.exists()) readText(settings) else null
	return Project(folder.name, displayPath(folder, root), isShared, scripts, settingsText, errors)
}

private fun readError(path: String, exception: IOException): LoadError {
	if (exception is CharacterCodingException) return LoadError(path, null, "langmc.file.not_utf8")
	val reason = (exception as? FileSystemException)?.reason ?: exception.javaClass.simpleName
	return LoadError(path, null, "langmc.file.unreadable", listOf(reason))
}

/** [root] からの相対パス。別のドライブにあって相対パスを作れなければ、絶対パスにする。 */
private fun displayPath(path: Path, root: Path): String =
	(path.relativeToOrNull(root) ?: path).invariantSeparatorsPathString

/** 同じスクリプト名のファイルのエラー。該当するすべてのファイルについて返す。 */
fun findDuplicates(projects: List<Project>): List<LoadError> =
	projects.flatMap { it.scripts }.groupBy { it.name }.values.filter { it.size > 1 }.flatMap { scripts ->
		scripts.map { script ->
			val others = scripts.filter { it !== script }.joinToString(", ") { it.path }
			LoadError(script.path, null, "langmc.file.duplicate_script", listOf(script.name, others))
		}
	}

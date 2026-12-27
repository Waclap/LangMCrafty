// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** 標準クラスのファイル [sources]。利用者のプロジェクトと同じ処理でコンパイルする。 */
internal class StandardLibrary(val sources: List<SourceFile>)

/** mod に含まれる標準クラス。 */
internal val STANDARD_LIBRARY = StandardLibrary(emptyList())

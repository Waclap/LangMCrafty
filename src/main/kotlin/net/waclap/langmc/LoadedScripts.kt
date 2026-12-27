// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc

/**
 * 1 回の読み込みの結果。
 *
 * @property load サーバーの起動時と `/reload` 時に実行するスクリプトの名前。実行する順に並ぶ。
 * @property tick 毎ティック実行するスクリプトの名前。実行する順に並ぶ。
 * @property errors 読み込みで見つかったすべての間違い。
 */
class LoadedScripts(val load: List<String>, val tick: List<String>, val errors: List<LoadError>)

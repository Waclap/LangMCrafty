// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** 文の途中で見つかった構文エラー。その文の残りを読むのをやめるために投げる。 */
internal class SyntaxException(val line: Int, val kind: ErrorKind, vararg val args: String) : Exception()

internal sealed interface Token {
	val line: Int

	/** ソースでの表記。 */
	val text: String

	class Name(override val line: Int, override val text: String) : Token

	/** 型と値は、必要な型が分かる [Checker] で決める。[suffix] は小文字で、無ければ空。 */
	class Number(
		override val line: Int,
		override val text: String,
		val suffix: String,
		val isDecimal: Boolean,
	) : Token

	class Symbol(override val line: Int, override val text: String) : Token

	/** 文の終わり。 */
	class End(override val line: Int) : Token {
		override val text = ""
	}
}

/** コードの行 [text] をトークンに分ける。最後の要素は [Token.End]。 */
internal fun tokenize(line: Int, text: String): List<Token> {
	val tokens = mutableListOf<Token>()
	var index = 0
	while (index < text.length) {
		val char = text[index]
		if (char.isSpaceOrTab) {
			index++
			continue
		}
		// 中身をトークンとして読まないように、ここで止める。
		if (char == '"' || char == '\'') throw SyntaxException(line, ErrorKind.UNSUPPORTED_SYNTAX, "$char")

		val token = when {
			char in '0'..'9' -> readNumber(line, text, index)
			char.isNameChar -> Token.Name(line, text.nameAt(index))
			else -> Token.Symbol(line, String(Character.toChars(text.codePointAt(index))))
		}
		tokens += token
		index += token.text.length
	}
	return tokens + Token.End(line)
}

private fun String.nameAt(start: Int): String = substring(start).takeWhile { it.isNameChar }

private val DECIMAL_NUMBER =
	Regex("""(?:0x[0-9a-fA-F]+p[+-]?\d+|0b[01]+p[+-]?\d+|\d+\.\d+(?:e[+-]?\d+)?|\d+e[+-]?\d+)([fFdD]?)""")

/** 16 進数の `b` `d` `f` は、接尾辞ではなく数字として読む。 */
private val INTEGER_NUMBER = Regex("""0x[0-9a-fA-F]+([lLsS]?)|(?:0b[01]+|\d+)([lLbBsSfFdD]?)""")

private fun readNumber(line: Int, text: String, start: Int): Token.Number {
	val decimal = DECIMAL_NUMBER.matchAt(text, start)
	val match = decimal ?: INTEGER_NUMBER.matchAt(text, start)
	val rest = text.nameAt(start + (match?.value?.length ?: 0))
	if (match == null || rest.isNotEmpty()) {
		throw SyntaxException(line, ErrorKind.INVALID_NUMBER, match?.value.orEmpty() + rest)
	}
	val suffix = match.groupValues.drop(1).joinToString("").lowercase()
	return Token.Number(line, match.value, suffix, decimal != null)
}

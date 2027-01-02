// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/**
 * 1 つのファイル。[statements] は、トップレベルのコード。[functions] は、トップレベルの `fun`。[classDeclaration] は、最初のクラスの定義で、無ければ null。
 *
 * [extensionProperties] は、拡張プロパティの宣言。クラスの中のものは [ClassDeclaration.fields] に入る。書けない場所のものは、読み取れなかった宣言としてここに入る。
 *
 * [packageDeclaration] は、書かれていなければ null。[imports] は、書かれた順に並ぶ。[parameters] は `args` の引数で、`args` が無いか、間違いがあれば空。
 */
internal class Script(
	val packageDeclaration: PackageDeclaration?,
	val imports: List<ImportDeclaration>,
	val parameters: List<Parameter>,
	val statements: List<Statement>,
	val functions: List<FunctionDeclaration>,
	val extensionProperties: List<FieldDeclaration>,
	val classDeclaration: ClassDeclaration?,
)

/** ファイルの `package`。[name] は、間違いがあって読み取れなければ null。 */
internal class PackageDeclaration(val line: Int, val name: String?)

/**
 * `import`。[name] は、パッケージから書いたクラスの名前か、`*` の前に書かれたパッケージの名前。間違いがあって読み取れなければ null。
 *
 * [isPackage] は、`*` が書かれていれば true。
 */
internal class ImportDeclaration(val line: Int, val name: String?, val isPackage: Boolean)

/**
 * `class` か `interface` か `data` か `enum` の定義。[parents]、[components]、[entries]、[fields]、[constructors]、[functions] は、それぞれ書かれた順に並ぶ。
 *
 * [components] は、データクラスの定義フィールド。値は、引数のデフォルト値。ほかの種類では空。[entries] は、列挙型の要素。ほかの種類では空。
 * [init] は、書かれていなければ null。
 * [modifiers] と、[parents] の要素は、間違いがあって読み取れなければ null。
 */
internal class ClassDeclaration(
	val line: Int,
	val kind: ClassKind,
	val modifiers: Set<Modifier>?,
	val parents: List<ParentReference?>,
	val components: List<FieldDeclaration>,
	val entries: List<EnumEntry>,
	val fields: List<FieldDeclaration>,
	val constructors: List<ConstructorDeclaration>,
	val init: InitDeclaration?,
	val functions: List<FunctionDeclaration>,
)

/** `L` の行に書かれたクラス。[name] は、短い名前か、パッケージから書いた名前。[isExtended] は、`extends` の後に書かれていれば true。 */
internal class ParentReference(val line: Int, val name: String, val isExtended: Boolean)

/** 列挙型の要素。[arguments] は、コンストラクターに渡す引数。[isValid] は、[FieldDeclaration.isValid] と同じ。 */
internal class EnumEntry(val line: Int, val name: String, val arguments: List<Argument>, val isValid: Boolean = true) {
	/** 要素の値を保存する `static` 変数の宣言。 */
	fun toField() = FieldDeclaration(
		line, name, DeclarationKind.VAL, setOf(Modifier.STATIC), type = null, value = null, accessors = emptyList(), isValid,
	)
}

/**
 * フィールドか、クラスの中の定数の宣言。[type] と [value] は、省略されていれば null。
 *
 * [isValid] が false なら、間違いがあって読み取れなかった宣言で、[name] を使う場所でエラーを追加しないために残す。
 *
 * [receiver] は、拡張プロパティの、名前の前に書かれた型。拡張プロパティでなければ null。
 */
internal class FieldDeclaration(
	val line: Int,
	val name: String,
	val kind: DeclarationKind,
	val modifiers: Set<Modifier>,
	val type: TypeReference?,
	val value: Expression?,
	val accessors: List<AccessorDeclaration>,
	val isValid: Boolean = true,
	val receiver: TypeReference? = null,
) {
	/** 定義フィールドに値を渡す、コンストラクターの引数。 */
	fun toParameter() = Parameter(line, name, type, value)
}

/**
 * フィールドの `get` か `set`。[parameters] は、`set` の引数の名前。行に間違いがあれば、引数の名前かもしれない語のすべて。
 *
 * [body] は、`set private` のように、処理が書かれていなければ null。[hasSyntaxError] は、[FunctionDeclaration.hasSyntaxError] と同じ。
 */
internal class AccessorDeclaration(
	val line: Int,
	val kind: AccessorKind,
	val modifiers: Set<Modifier>,
	val parameters: List<String>,
	val body: List<Statement>?,
	val hasSyntaxError: Boolean,
)

/** [keyword] は、ソースでの行頭の語。 */
internal enum class AccessorKind(val keyword: String) {
	GET("get"),
	SET("set");

	companion object {
		/** 行頭の語が [head] の種類。`get` でも `set` でもなければ null。 */
		fun of(head: String): AccessorKind? = entries.find { it.keyword == head }
	}
}

/** コンストラクター。[hasSyntaxError] は、[FunctionDeclaration.hasSyntaxError] と同じ。 */
internal class ConstructorDeclaration(
	val line: Int,
	val modifiers: Set<Modifier>,
	val parameters: List<Parameter>,
	val body: List<Statement>,
	val hasSyntaxError: Boolean,
)

/** データクラスの `init:` のブロック。[hasSyntaxError] は、[FunctionDeclaration.hasSyntaxError] と同じ。 */
internal class InitDeclaration(val line: Int, val body: List<Statement>, val hasSyntaxError: Boolean)

/** 定義の名前の前に書く修飾子。[access] は、アクセス修飾子でなければ null。 */
internal enum class Modifier(val keyword: String, val access: Access? = null) {
	PUBLIC("public", Access.PUBLIC),
	PROTECTED("protected", Access.PROTECTED),
	PRIVATE("private", Access.PRIVATE),
	STATIC("static"),
	ABSTRACT("abstract"),
	OVERRIDE("override"),
	OPEN("open"),
	OPERATOR("operator"),
	INFIX("infix"),
	SOURCE("source"),
	NATIVE("native");

	companion object {
		fun of(keyword: String): Modifier? = entries.find { it.keyword == keyword }
	}
}

/** 使える範囲。 */
internal enum class Access { PUBLIC, PROTECTED, PRIVATE }

/** アクセス修飾子で指定された範囲。書かれていなければ null。 */
internal val Set<Modifier>.access: Access?
	get() = firstNotNullOfOrNull { it.access }

/**
 * `fun` で定義した関数。[body] は、本体が書かれていなければ null。
 *
 * [hasSyntaxError] なら、[body] に書かれていた `return` が、構文木に残っているとは限らない。
 */
internal class FunctionDeclaration(
	val line: Int,
	val modifiers: Set<Modifier>,
	val header: FunctionHeader,
	val body: List<Statement>?,
	val hasSyntaxError: Boolean,
)

/** ソースに書かれた型。[name] は、組み込みの型か、クラスの名前。[isNullable] は、後に `?` が付いていれば true。 */
internal class TypeReference(val line: Int, val name: String, val isNullable: Boolean)

/**
 * 関数の名前、引数、戻り値の型。
 *
 * [receiver] は、拡張関数の、名前の前に書かれた型。拡張関数でなければ null。
 * [name] と [returnTypes] は、間違いがあって読み取れなければ null。
 * [otherNames] は、間違いがあって、[name] のほかに関数の名前かもしれない語。
 * [hasBlock] は、行末に `:` があり、本体が続くか。
 */
internal class FunctionHeader(
	val name: String?,
	val parameters: List<Parameter>,
	val returnTypes: List<TypeReference>?,
	val otherNames: List<String> = emptyList(),
	val hasBlock: Boolean = true,
	val receiver: TypeReference? = null,
)

/**
 * 関数か `args` の引数。[default] は、デフォルト値が無ければ null。間違いがあって型を読み取れなければ、[type] は null。
 *
 * [preposition] は、`[前置詞]` が書かれていなければ null。
 */
internal class Parameter(
	val line: Int,
	val name: String,
	val type: TypeReference?,
	val default: Expression?,
	val preposition: String? = null,
)

/**
 * 呼び出しに書かれた引数。[name] は、名前の指定が無ければ null。[line] は、引数の最初の行。
 *
 * [preposition] は、`前置詞 値` と書かれていれば、その前置詞。[name] と両方が付くことは無い。
 */
internal class Argument(val line: Int, val name: String?, val value: Expression, val preposition: String? = null)

/** 構文木の文。 */
internal sealed interface Statement {
	val line: Int

	/** Minecraft のコマンドとして実行する行。 */
	class Command(override val line: Int, val command: Expression) : Statement

	/** 式を実行し、値を捨てる行。 */
	class Evaluate(override val line: Int, val expression: Expression) : Statement

	/** 変数か定数の宣言。[type] と [value] は、省略されていれば null。両方が null になることと、定数の [value] が null になることは無い。 */
	class Declare(
		override val line: Int,
		val name: String,
		val kind: DeclarationKind,
		val type: TypeReference?,
		val value: Expression?,
	) : Statement

	/** 複数の値を返す [value] の結果を、[names] の変数で順に受け取る宣言。`_` で捨てる値の名前は null。[kind] は定数にならない。 */
	class Receive(
		override val line: Int,
		val names: List<String?>,
		val kind: DeclarationKind,
		val value: Expression,
	) : Statement

	/** データクラスの [value] を分解し、定義フィールドの値を [names] の変数で順に受け取る宣言。`_` で捨てる値の名前は null。[kind] は定数にならない。 */
	class Destructure(
		override val line: Int,
		val names: List<String?>,
		val kind: DeclarationKind,
		val value: Expression,
	) : Statement

	/** `if` と、それに続く `elif` と `else`。[branches] を上から順に調べ、最初に条件に合ったものだけを実行する。 */
	class If(override val line: Int, val branches: List<Branch>) : Statement

	/** `when` の文。[subject] を [cases] の値と上から順に比べ、最初に合ったものだけを実行する。間違いがあれば、[subject] は null。 */
	class When(override val line: Int, val subject: Expression?, val cases: List<Case<List<Statement>>>) : Statement

	/** [condition] が true の間、[body] を繰り返す。[labels] は、間違いが無ければ 1 つ以下。間違いがあって読み取れなければ、[condition] は null。 */
	class While(
		override val line: Int,
		val labels: List<String>,
		val condition: Expression?,
		val body: List<Statement>,
	) : Statement

	/** execute 的構文。[modifiers] は書かれた順に並び、間違いがあって読み取れなければ空。 */
	class SourceBlock(
		override val line: Int,
		val modifiers: List<SourceModifier>,
		val body: List<Statement>,
	) : Statement

	/** `break` か `continue`。[label] が null なら、一番内側のループに対して働く。 */
	class Jump(override val line: Int, val kind: JumpKind, val label: String?) : Statement

	/** `return`。[values] は、書かれていなければ空。 */
	class Return(override val line: Int, val values: List<Expression>) : Statement

	/** `try` と、それに続く `catch` と `finally`。[finallyBody] は、書かれていなければ null。 */
	class Try(
		override val line: Int,
		val body: List<Statement>,
		val catches: List<CatchClause>,
		val finallyBody: List<Statement>?,
	) : Statement

	/** `throw`。 */
	class Throw(override val line: Int, val value: Expression) : Statement

	/** 何もしない行。 */
	class Pass(override val line: Int) : Statement

	/** 間違いがあって読み取れなかった宣言。[names] を使う後の行で、エラーを追加しないために残す。 */
	class InvalidDeclare(override val line: Int, val names: List<String>) : Statement

	/** 構文かインデントに間違いのある文の、直前に置く目印。その文に書かれていた代入や `break` は、構文木に残っているとは限らない。 */
	class Invalid(override val line: Int) : Statement
}

/** [condition] が true のときに実行するブロック。`else` と、条件に間違いがあって読み取れなかったときは、[condition] が null。 */
internal class Branch(val condition: Expression?, val body: List<Statement>)

/** `catch` とそのブロック。[names] は変数の名前。行に間違いがあるか、書けない位置にあれば、[type] は null で、[names] は変数の名前かもしれない語のすべて。 */
internal class CatchClause(val line: Int, val names: List<String>, val type: TypeReference?, val body: List<Statement>)

/**
 * `when` の `case` か `else`。
 *
 * [values] のどれかに合ったときに、[content] を使う。`else` では [values] が null、間違いがあって読み取れなかった `case` では空。
 */
internal class Case<T>(val values: List<Expression>?, val content: T)

/** `as("@a")` のような 1 つの構文。[keyword] は、`execute` での語と同じ。 */
internal class SourceModifier(val line: Int, val keyword: String, val argument: Expression)

/** 宣言の種類。[keyword] は、ソースでの行頭の語。 */
internal enum class DeclarationKind(val keyword: String) {
	VAL("val"),
	VAR("var"),
	CONST("const");

	companion object {
		/** 行頭の語が [head] の宣言の種類。宣言でなければ null。 */
		fun of(head: String): DeclarationKind? = entries.find { it.keyword == head }
	}
}

/** ループから抜ける処理と、次の繰り返しへ進む処理。[keyword] は、ソースでの行頭の語。 */
internal enum class JumpKind(val keyword: String) {
	BREAK("break"),
	CONTINUE("continue");

	companion object {
		/** 行頭の語が [head] の処理の種類。`break` でも `continue` でもなければ null。 */
		fun of(head: String): JumpKind? = entries.find { it.keyword == head }
	}
}

/** 構文木の式。 */
internal sealed interface Expression {
	val line: Int

	/** [text] は、直接付いた `-` と接尾辞を含む表記。[suffix] は小文字で、無ければ空。 */
	class NumberLiteral(
		override val line: Int,
		val text: String,
		val suffix: String,
		val isDecimal: Boolean,
	) : Expression

	class BoolLiteral(override val line: Int, val value: Boolean) : Expression

	class StringLiteral(override val line: Int, val value: String) : Expression

	/** 値を埋め込んだ文字列かコマンド行。[parts] の値を文字にして、順につなげる。 */
	class Template(override val line: Int, val parts: List<Expression>) : Expression

	class CharLiteral(override val line: Int, val value: Char) : Expression

	class Null(override val line: Int) : Expression

	class Variable(override val line: Int, val name: String) : Expression

	class This(override val line: Int) : Expression

	/** `instance`。[Member.receiver] にだけある。 */
	class Instance(override val line: Int) : Expression

	/** インスタンスの作成。[className] は、短い名前か、パッケージから書いた名前。 */
	class New(override val line: Int, val className: String, val arguments: List<Argument>) : Expression

	/** `super.f(...)` か `super(...)`。[name] は、親クラスのコンストラクターを呼び出す `super(...)` では null。[line] は、[name] か `super` のある行。 */
	class SuperCall(override val line: Int, val name: String?, val arguments: List<Argument>) : Expression

	/** `a.b` のような、値かクラスのメンバー。[isSafe] なら、`a?.b` と書かれている。[line] は、[name] のある行。 */
	class Member(override val line: Int, val receiver: Expression, val name: String, val isSafe: Boolean) : Expression

	/** [receiver] は、`x.format(2)` の `x` のように `.` か `?.` の前に書かれた値かクラス。無ければ null。[isSafe] なら、`?.` の後に書かれている。[line] は、[name] のある行。 */
	class Call(
		override val line: Int,
		val name: String,
		val arguments: List<Argument>,
		val receiver: Expression? = null,
		val isSafe: Boolean = false,
	) : Expression

	/** `a[i, j, ...]`。[indices] は 1 つ以上。[line] は、`[` のある行。 */
	class Index(override val line: Int, val receiver: Expression, val indices: List<Expression>) : Expression

	/** 値 [target] を関数のように呼び出す `(式)(...)`。`f(...)` と `x.f(...)` は [Call]。[line] は、`(` のある行。 */
	class Invoke(override val line: Int, val target: Expression, val arguments: List<Argument>) : Expression

	/** `:{a, b, ...}`。[line] は、`:{` のある行。 */
	class Literal(override val line: Int, val values: List<Expression>) : Expression

	/** [line] は、演算子のある行。 */
	class Unary(override val line: Int, val operator: UnaryOperator, val value: Expression) : Expression

	/** [line] は、演算子のある行。 */
	class Binary(
		override val line: Int,
		val operator: BinaryOperator,
		val left: Expression,
		val right: Expression,
	) : Expression

	/** infix 関数 [name] を使う `a 名前 b`。[line] は、[name] のある行。 */
	class Infix(override val line: Int, val left: Expression, val name: String, val right: Expression) : Expression

	/** `a??`。[line] は、`??` のある行。 */
	class IsNull(override val line: Int, val value: Expression) : Expression

	/** `a ?: b`。[line] は、`?:` のある行。 */
	class Elvis(override val line: Int, val left: Expression, val right: Expression) : Expression

	/** `if (a) b else c` と `a ? b : c`。[line] は、`if` か `?` のある行。 */
	class Conditional(
		override val line: Int,
		val condition: Expression,
		val whenTrue: Expression,
		val whenFalse: Expression,
	) : Expression

	/**
	 * 値として使う `when`。[subject] と [cases] の値は、間違いがあって読み取れなければ null。[line] は、`when` のある行。
	 *
	 * [isMissingElse] は、`else` が無ければ true。`else` があるはずの行を読み取れなかったときは false。
	 */
	class When(
		override val line: Int,
		val subject: Expression?,
		val cases: List<Case<Expression?>>,
		val isMissingElse: Boolean,
	) : Expression

	class Cast(override val line: Int, val type: TypeReference, val value: Expression) : Expression

	/** `a is C`。`a !is C` は、[UnaryOperator.NOT] で囲む。[line] は、`is` のある行。 */
	class Is(override val line: Int, val value: Expression, val type: TypeReference) : Expression

	/** `case is C` の `is C`。[Case.values] にだけある。 */
	class TypePattern(override val line: Int, val type: TypeReference) : Expression

	/** [target] は、[Variable] か [Member] か [Index]。[operator] は、複合代入で計算に使う演算子。`=` では null。[line] は、`=` や `+=` のある行。 */
	class Assign(
		override val line: Int,
		val target: Expression,
		val operator: BinaryOperator?,
		val value: Expression,
	) : Expression

	/** `++` と `--`。[target] は、[Variable] か [Member] か [Index]。[operator] は、`++` なら [BinaryOperator.ADD]、`--` なら [BinaryOperator.SUBTRACT]。 */
	class Increment(
		override val line: Int,
		val target: Expression,
		val operator: BinaryOperator,
		val isPostfix: Boolean,
	) : Expression
}

/** 前置の演算子。[rank] は優先順位で、小さいほど強く結び付く。 */
internal enum class UnaryOperator(val symbol: String, val rank: Int) {
	LENGTH("#", 2),
	COMPLEMENT("~", 2),
	NOT("!", 2),
	NEGATE("-", 4),
	PLUS("+", 4),
}

/** 二項演算子。[rank] は優先順位で、小さいほど強く結び付く。[RANGE] と [IN] の間には、`?:` がある。 */
internal enum class BinaryOperator(val symbol: String, val rank: Int) {
	POWER("**", 3),
	MULTIPLY("*", 5),
	DIVIDE("/", 5),
	REMAINDER("%", 5),
	SHIFT_LEFT("<<", 5),
	SHIFT_RIGHT(">>", 5),
	UNSIGNED_SHIFT_RIGHT(">>>", 5),
	ADD("+", 6),
	SUBTRACT("-", 6),
	AND("&", 7),
	XOR("^", 8),
	OR("|", 9),
	RANGE("..", 10),
	RANGE_UNTIL("..<", 10),
	IN("in", 12),
	NOT_IN("!in", 12),
	LESS("<", 12),
	LESS_OR_EQUAL("<=", 12),
	GREATER(">", 12),
	GREATER_OR_EQUAL(">=", 12),
	EQUAL("==", 13),
	NOT_EQUAL("!=", 13),
	SAME("===", 13),
	NOT_SAME("!==", 13),
	LOGICAL_AND("&&", 14),
	LOGICAL_OR("||", 15);

	/** `+=` のように、後に `=` を付けて代入に使えるか。 */
	val hasAssignment: Boolean
		get() = rank <= OR.rank

	val isRightAssociative: Boolean
		get() = this == POWER

	/** 結果が `bool` になる比較か。同じ順位の比較は、続けて書けない。 */
	val isComparison: Boolean
		get() = rank == LESS.rank || rank == EQUAL.rank
}

/** 変数と関数の名前に使えない語。 */
internal val INVALID_NAMES = setOf(
	"_", "if", "else", "elif", "when", "case", "while", "for", "continue", "break", "return", "try", "catch",
	"finally", "throw", "pass", "package", "import", "const", "val", "var", "fun", "class", "struct", "enum",
	"interface", "constructor", "new", "this", "super", "instance", "is", "in", "true", "false", "null", "bool",
	"char", "byte", "short", "int", "long", "float", "double", "string",
)

/** [name] を、変数や関数の名前に使えるか。 */
internal fun isValidName(name: String): Boolean =
	name.isNotEmpty() && name.all { it.isNameChar } && !name.first().isDigit() && name !in INVALID_NAMES

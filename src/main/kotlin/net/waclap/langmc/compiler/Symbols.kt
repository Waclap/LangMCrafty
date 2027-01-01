// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** ファイルに書かれた定義の種類。[keyword] は、ソースでの行頭の語。[NONE] は、定義の無いファイル。 */
internal enum class ClassKind(val keyword: String) {
	CLASS("class"),
	INTERFACE("interface"),
	DATA("data"),
	ENUM("enum"),
	NONE("");

	companion object {
		/** 行頭の語が [head] の定義の種類。定義でなければ null。 */
		fun of(head: String): ClassKind? = entries.find { it != NONE && it.keyword == head }
	}
}

/**
 * 1 つのファイルが表すクラスか、ファイルの無い標準の例外。
 *
 * @property name パッケージから書いた名前。
 * @property access `private` なら、同じパッケージの中だけで使える。
 * @property isOpen 継承できるか。`abstract` でも true。
 * @property isAbstract 抽象クラスかインターフェースで、`new` で作れないか。
 * @property isUnreadable 構文エラーがあるか、内容が分からず、このファイルに書かれているメンバーがすべて分かるとは限らないか。
 * @property hasUnknownAccess クラスの修飾子が分からず、[access] が正しいとは限らないか。
 * @property vmName VM でのクラス名。標準の例外でだけ、[name] と違う。
 */
internal class ClassSymbol(
	val name: String,
	val project: SourceProject,
	val kind: ClassKind,
	val access: Access,
	val isOpen: Boolean,
	val isAbstract: Boolean,
	val isUnreadable: Boolean,
	val hasUnknownAccess: Boolean,
	val vmName: String = name,
) {
	/** VM に組み込まれていて、ファイルの無い標準の例外か。 */
	val isBuiltIn: Boolean
		get() = vmName != name

	val packageName: String
		get() = name.substringBeforeLast('.', "")

	/** パッケージを除いた名前。 */
	val shortName: String
		get() = name.substringAfterLast('.')

	/** 親クラス。[resolveParents] が決める。書かれていないクラスと、インターフェースでは [OBJECT_CLASS]。[OBJECT_CLASS]、標準の例外の `Exception`、クラスの定義の無いファイルと、間違いがあって分からないときは null。 */
	var parent: ClassSymbol? = null

	/** 直接実装するインターフェース。[resolveParents] が決め、書かれた順に並べる。 */
	var interfaces = emptyList<ClassSymbol>()

	/** `L` の行に書かれているもののうち、間違いがあって [parent] にも [interfaces] にも入れられなかったものがあるか。 */
	var hasUnknownParent = false

	/** このクラスから、親クラスを近い順に並べたもの。 */
	val superclasses: Sequence<ClassSymbol>
		get() = generateSequence(this) { it.parent }

	/** 標準の例外か、それを継承した独自の例外クラスか。[OBJECT_CLASS] を継承しないので、その関数を持たない。 */
	val isException: Boolean
		get() = superclasses.any { it.isBuiltIn }

	/** 親クラスが実装するものも含むインターフェース。 */
	val allInterfaces: Sequence<ClassSymbol>
		get() = superclasses.flatMap { it.interfaces }.distinct()

	/** [superclasses] の後に、[allInterfaces] を並べたもの。同じ名前のメンバーは、先のものを優先する。 */
	val lineage: Sequence<ClassSymbol>
		get() = superclasses + allInterfaces

	/** 継承したメンバーが、すべて分かるとは限らないか。 */
	val hasUnknownInheritance: Boolean
		get() = hasUnknownParent || lineage.drop(1).any { it.isUnreadable || it.hasUnknownParent }

	/** 継承したものも含めて、メンバーがすべて分かるとは限らないか。 */
	val hasUnknownMembers: Boolean
		get() = isUnreadable || hasUnknownInheritance

	/** トップレベルのコード。[ClassChecker] が決める。[isBuiltIn] のクラスと、間違いがあって呼び出し方が分からないときは null。 */
	var main: Function? = null

	/** コンストラクター。クラスの定義が無いか、間違いがあって呼び出し方が分からなければ null。 */
	var constructors: List<Function>? = null

	/** クラスの中で定義されたフィールド。`static` 変数も含む。 */
	var fields = emptyMap<String, FieldSymbol>()

	/** データクラスの定義フィールドを、書かれた順に並べたもの。ほかの種類では空。 */
	var components = emptyList<FieldSymbol>()

	/** クラスの中で定義された定数。 */
	var constants = emptyMap<String, ConstantSymbol>()

	/** インスタンスに値を保存する、このクラスのフィールド。ファイルの検査が終わると決まる。 */
	var storedFields = emptyList<FieldSymbol>()

	/** クラスに値を保存する、このクラスの `static` 変数。ファイルの検査が終わると決まる。 */
	var staticFields = emptyList<FieldSymbol>()

	/** 親クラスのものも含む、インスタンスに値を保存するフィールドの数。[isBuiltIn] のクラスのほかは、[indexFields] が決める。 */
	var instanceFieldCount = 0

	/** クラスの中で定義された関数。間違いがあって呼び出し方が分からない名前では null。 */
	var functions = emptyMap<String, List<Function>?>()

	/** クラスの中で定義された拡張関数。null の意味は [functions] と同じ。 */
	var extensions = emptyMap<String, List<Function>?>()

	/** クラスの中で宣言された拡張プロパティ。[fields] には含まない。null の意味は [functions] と同じ。 */
	var extensionProperties = emptyMap<String, List<FieldSymbol>?>()

	/** [functions] のうち、呼び出し方が分かるもの。 */
	val knownFunctions: List<Function>
		get() = functions.values.filterNotNull().flatten()

	/** 上書きか実装のつもりの関数の型が、元の関数と合わないことを報告した名前。同じ原因で、実装が無いことを報告しない。 */
	val mismatchedFunctions = mutableSetOf<String>()

	/** [other] か、その子クラスか、[other] を実装するクラスか。親クラスに分からないものがあれば、[other] かもしれないので true にする。 */
	infix fun isChildOf(other: ClassSymbol): Boolean = hasUnknownInheritance || lineage.any { it === other }

	/** 継承したものも含むフィールド [name]。ほかのファイルからは使えないものも返す。無ければ null。 */
	fun findField(name: String): FieldSymbol? = lineage.firstNotNullOfOrNull { it.fields[name] }

	/**
	 * 名前だけか、クラス名を付けて書いた [name] が表すかもしれない、フィールドと定数。2 つ以上あれば、どれを表すか決められない。
	 *
	 * 継承したものも含む。当てはまるものが無ければ、継承できない `private` のものを返す。
	 */
	fun findMembers(name: String): List<MemberSymbol> {
		fun find(symbol: ClassSymbol) = symbol.constants[name] ?: symbol.fields[name]
		fun findVisible(symbol: ClassSymbol) = find(symbol)?.takeIf { symbol === this || it.access != Access.PRIVATE }

		val nearest = superclasses.firstNotNullOfOrNull(::findVisible)
		if (nearest?.owner === this) return listOf(nearest)
		// 親クラスが実装しているインターフェースのものより、その親クラスのものを優先する。
		val hidden = nearest?.owner?.allInterfaces?.toSet().orEmpty()
		val (constants, properties) = allInterfaces.filter { it !in hidden }.mapNotNull(::findVisible).partition { it is ConstantSymbol }
		// 同じ名前のプロパティは、1 つの `get` で実装する。
		val members = listOfNotNull(nearest ?: properties.firstOrNull()) + constants
		return members.ifEmpty { listOfNotNull(lineage.firstNotNullOfOrNull(::find)) }
	}

	/** 継承したものも含む関数 [name]。引数の型が同じものは、近いクラスのものだけを含む。ほかのファイルからは使えないものも含む。 */
	fun findFunctions(name: String): FoundFunctions = findFunctions(name, lineage)

	/** [findFunctions] と同じだが、このクラスの関数を除いて探す。 */
	fun findParentFunctions(name: String): FoundFunctions = findFunctions(name, lineage.drop(1))

	private fun findFunctions(name: String, symbols: Sequence<ClassSymbol>): FoundFunctions {
		val declared = symbols.filter { name in it.functions }.map { it.functions[name] }.toList()
		val (inherited, hidden) = declared.filterNotNull().flatten().partition { it.owner === this || it.access != Access.PRIVATE }
		val nearest = mutableListOf<Function>()
		for (function in inherited) if (nearest.none { it hasSameParameters function }) nearest += function
		// `private` の関数は継承しないので、ほかに無いときだけ返す。
		return FoundFunctions(nearest.ifEmpty { hidden }, isUncertain = null in declared)
	}

	/** [storedFields] の番号を、親クラスのフィールドに続けて決め、[staticFields] の番号を 0 から決める。親クラスから順に呼び出す。 */
	fun indexFields() {
		staticFields.forEachIndexed { index, field -> field.index = index }
		val start = parent?.instanceFieldCount ?: 0
		storedFields.forEachIndexed { index, field -> field.index = start + index }
		instanceFieldCount = start + storedFields.size
	}
}

/**
 * 同じ名前の関数。[isUncertain] は、間違いのある宣言のために、ほかにも同じ名前の関数があるかもしれなければ true。
 *
 * [uncertainClasses] は、拡張関数で、ほかにも定義しているかもしれないほかのファイルのクラス。
 */
internal class FoundFunctions(val functions: List<Function>, val isUncertain: Boolean, val uncertainClasses: List<ClassSymbol> = emptyList())

/** 同じ名前の拡張プロパティ。[isUncertain] と [uncertainClasses] の意味は [FoundFunctions] と同じ。 */
internal class FoundProperties(val properties: List<FieldSymbol>, val isUncertain: Boolean, val uncertainClasses: List<ClassSymbol>)

/** クラスの中で、名前を共有するフィールドと定数。 */
internal sealed interface MemberSymbol {
	val owner: ClassSymbol
	val name: String
	val access: Access
}

/** 定数 [constant] の値が、まだ決まっていない。 */
internal class UnevaluatedConstantException(val constant: ConstantSymbol) : Exception(null, null, false, false)

/**
 * クラスの定数か、[evaluateConstants] の中で使うトップレベルの定数。
 *
 * @property line 宣言した行。
 */
internal class ConstantSymbol(
	override val owner: ClassSymbol,
	override val name: String,
	override val access: Access,
	val line: Int,
) : MemberSymbol {
	/** [value] が決まっているか。 */
	var isEvaluated = false
		private set

	/** 値。間違いがあって決められなければ null。[evaluateConstants] が決めるまでは、読み取ると [UnevaluatedConstantException] を投げる。 */
	var value: CheckedExpression.Constant? = null
		get() = if (isEvaluated) field else throw UnevaluatedConstantException(this)
		set(value) {
			field = value
			isEvaluated = true
		}
}

/** 型を省略したフィールド [field] の型が、まだ決まっていない。 */
internal class UnknownFieldTypeException(val field: FieldSymbol) : Exception(null, null, false, false)

/**
 * クラスのフィールドか、`static` 変数か、拡張プロパティ。
 *
 * @param getterKind 処理の書かれた `get` の種類。無ければ null。
 * @param setterKind 処理の書かれた `set` の種類。無ければ null。
 * @param setterParameters `set` の引数の名前。宣言に間違いがあれば、2 つ以上か空のことがある。
 * @property setterAccess 書き込める範囲。
 * @property isStatic インスタンスではなく、クラスに 1 つだけあるか。
 * @property isEnumEntry 列挙型の要素か。
 * @property receiver 拡張する型。拡張プロパティでなければ null。拡張プロパティの `get` と `set` は [FunctionKind.STATIC] で、対象の値を最初に受け取る。
 */
internal class FieldSymbol(
	override val owner: ClassSymbol,
	override val name: String,
	override val access: Access,
	val setterAccess: Access,
	val isReadOnly: Boolean,
	val isStatic: Boolean = false,
	val isEnumEntry: Boolean = false,
	getterKind: FunctionKind? = null,
	setterKind: FunctionKind? = null,
	setterParameters: List<String> = emptyList(),
	val receiver: Type? = null,
) : MemberSymbol {
	/** ソースに書かれた型か、初期値から決めた型。まだ決まっていなければ null。 */
	var knownType: Type? = null

	/** 型。まだ決まっていなければ [UnknownFieldTypeException] を投げる。 */
	val type: Type
		get() = knownType ?: throw UnknownFieldTypeException(this)

	/** 読み取るときに呼び出す `get`。無ければ null。 */
	val getter: Function? by lazy { getterKind?.let { Function(owner, "get::$name", emptyList(), listOf(type), it, receiver = receiver) } }

	/** 書き込むときに呼び出す `set`。無ければ null。 */
	val setter: Function? by lazy {
		setterKind?.let { Function(owner, "set::$name", setterParameters.map { FunctionParameter(it, type) }, emptyList(), it, receiver = receiver) }
	}

	/** 値をオブジェクトかクラスに保存するか。[Checker] が `get` と `set` の中で `field` を見つけると、true に変える。 */
	var isStored = false

	/** オブジェクトの中か、`static` 変数ではクラスの中での番号。値を保存しないか、[ClassSymbol.indexFields] で決めていなければ null。 */
	var index: Int? = null

	/** 拡張プロパティの宣言か、`get` と `set` の中に間違いがあるか。拡張プロパティでなければ false。すべてのファイルの中身を調べるまでは決まらない。 */
	var hasInvalidDeclaration = false
}

/**
 * 関数の種類。呼び出しに使う VM の命令が決まる。[STATIC] と [INITIALIZER] のほかは、インスタンスに対して呼び出す。
 *
 * [INITIALIZER] は、`static` 変数に初期値を入れる関数。クラスが最初に使われるときに VM が実行するので、呼び出す式は無い。
 */
internal enum class FunctionKind { STATIC, VIRTUAL, PRIVATE, CONSTRUCTOR, INITIALIZER }

/**
 * 呼び出せる関数。
 *
 * @property owner 関数を登録するクラス。
 * @property name VM での名前。拡張関数では、[EXTENSION_PREFIX] を付けたもの。
 * @property parameters 引数。`this` は含まない。
 * @property returnTypes 戻り値の型を返す順に並べたもの。戻り値が無ければ空。
 * @property isOpen 子クラスで上書きできるか。`abstract` でも true。
 * @property isAbstract 本体が無く、子クラスで上書きする必要があるか。
 * @property isNative 本体が無く、[StandardLibrary.natives] の処理を実行するか。
 * @property isTopLevel トップレベルに書かれたか。
 * @property receiver 拡張する型。拡張関数でも、拡張プロパティの `get` と `set` でもなければ null。どちらも [FunctionKind.STATIC] で、`this` の値を、[parameters] の前に渡す。
 * @property isOperator `operator` が付いていて、演算子から呼び出せるか。
 * @property isInfix `infix` が付いていて、`a 名前 b` の形で呼び出せるか。
 */
internal class Function(
	val owner: ClassSymbol,
	val name: String,
	val parameters: List<FunctionParameter>,
	val returnTypes: List<Type>,
	val kind: FunctionKind = FunctionKind.STATIC,
	val access: Access = Access.PUBLIC,
	val isOpen: Boolean = false,
	val isAbstract: Boolean = false,
	val isNative: Boolean = false,
	val isTopLevel: Boolean = false,
	val receiver: Type? = null,
	val isOperator: Boolean = false,
	val isInfix: Boolean = false,
) {
	/** ソースに書かれた引数。[createEnumParameter] と [createExtraParameter] で作ったものを除く。 */
	val writtenParameters: List<FunctionParameter>
		get() = parameters.filterNot { ':' in it.name }

	/** VM に登録するシグネチャ。 */
	val signature = (if (kind == FunctionKind.CONSTRUCTOR) "" else name + nullableMark) +
		"(${(listOf(receiver).filterNotNull() + parameters.map { it.type }).joinToString(";") { it?.signature.orEmpty() }})" +
		returnTypes.joinToString(";") { it.signature }

	/** nullable 型の引数の位置を表す、VM での名前の末尾。型の表記には null の可否が入らないので、`f(a: A)` と `f(a: A?)` を区別するために付ける。 */
	private val nullableMark: String
		get() {
			val positions = parameters.indices.filter { parameters[it].type?.isNullable == true }
			return if (positions.isEmpty()) "" else positions.joinToString(",", prefix = ":?")
		}

	/** [StandardLibrary.natives] でのキー。 */
	val nativeKey: String
		get() = "${owner.name}.$signature"

	/** エラーに表示する名前。`get` と `set` では、フィールドの名前。[FunctionKind.INITIALIZER] では、`static`。 */
	val sourceName: String
		get() = name.substringAfter("::")

	/** エラーに表示する、名前、引数、戻り値の型。 */
	val sourceSignature: String
		get() {
			val parameters = writtenParameters.joinToString { parameter ->
				"${parameter.preposition?.let { "[$it] " }.orEmpty()}${parameter.name}: ${parameter.type?.sourceName}"
			}
			val returnType = if (returnTypes.isEmpty()) "" else " -> ${returnTypes.joinToString { it.sourceName }}"
			val receiverName = receiver?.let { "${it.sourceName}." }.orEmpty()
			return "$receiverName$sourceName($parameters)$returnType"
		}

	/** 引数の数と型と、[receiver] が [other] と同じか。間違いのある型は、どの型とも違うとみなす。 */
	infix fun hasSameParameters(other: Function): Boolean =
		receiver == other.receiver && receiver != Type.UNKNOWN && hasParameterTypes(other.writtenParameters.map { it.type })

	/** 引数の型が、順に [types] と同じか。間違いのある型は、どの型とも違うとみなす。 */
	fun hasParameterTypes(types: List<Type?>): Boolean = Type.UNKNOWN !in types && writtenParameters.map { it.type } == types

	/** 引数と戻り値の型が、[original] を上書きできるものか。戻り値の型は、`static` でなければ、子クラスにもできる。間違いのある型は調べない。 */
	infix fun matches(original: Function): Boolean {
		val canNarrow = kind != FunctionKind.STATIC
		fun isSame(type: Type?, other: Type?) = type == other || type == Type.UNKNOWN || other == Type.UNKNOWN
		return parameters.size == original.parameters.size && returnTypes.size == original.returnTypes.size &&
			parameters.zip(original.parameters).all { (parameter, other) -> isSame(parameter.type, other.type) } &&
			returnTypes.zip(original.returnTypes).all { (type, other) -> isSame(type, other) || canNarrow && type is Type.Reference && type widensTo other }
	}
}

/** 拡張関数の、VM での名前の先頭。`:` は言語の名前に使えないので、同じ名前と引数の普通の関数と重ならない。 */
internal const val EXTENSION_PREFIX = "extension::"

/** 列挙型の `name` か `ordinal` の [field] の値を受け取る、コンストラクターの引数。`:` は言語の名前に使えないので、ソースに書かれた引数と重ならない。 */
internal fun createEnumParameter(field: FieldSymbol) = FunctionParameter("enum:${field.name}", field.type)

/**
 * VM でのシグネチャが、同じクラスのほかのコンストラクターと重ならないように加える引数。値は使わない。
 *
 * `(a: A)` と `(a: A?)` は、VM では同じ型になる。コンストラクターには、関数と違って、区別するための名前を付けられない。
 */
internal fun createExtraParameter() = FunctionParameter("extra:", Type.INT)

/**
 * 呼び出すときに値を渡す引数。
 *
 * @property type どの型の値も渡せる標準関数の引数では null。
 * @property default 引数が省略されたときに呼び出し、デフォルト値を計算する関数。無ければ null。
 * @property copiedField データクラスの [COPY] の引数で、省略されたときに、呼び出したインスタンスから値を読むフィールド。ほかの引数では null。
 * @property preposition 名前の代わりに、`前置詞 値` の形で渡すときの前置詞。無ければ null。
 */
internal class FunctionParameter(
	val name: String,
	val type: Type?,
	val default: Function? = null,
	val copiedField: FieldSymbol? = null,
	val preposition: String? = null,
)

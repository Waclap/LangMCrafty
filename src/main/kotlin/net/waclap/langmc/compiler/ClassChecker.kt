// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/**
 * 1 つのファイルの宣言を調べた結果。
 *
 * @property functions トップレベルとクラスの `fun` の宣言と、その関数。書かれた順に並ぶ。
 * @property topLevelFunctions トップレベルの関数。間違いがあって呼び出し方が分からない名前では null。
 * @property topLevelExtensions トップレベルの拡張関数。null の意味は [topLevelFunctions] と同じ。
 * @property fields 読み取れたフィールドの宣言。名前が重複したものも含み、書かれた順に並ぶ。
 * @property extensionProperties 読み取れた拡張プロパティの宣言。トップレベルとクラスのものを含み、書かれた順に並ぶ。
 * @property topLevelExtensionProperties トップレベルの拡張プロパティ。null の意味は [topLevelFunctions] と同じ。
 * @property constants 読み取れたクラス定数の宣言。並び方は [fields] と同じ。
 * @property generated コンパイラが中身を作る関数。
 * @property enumFields 列挙型の `name` と `ordinal`。この順に並ぶ。ほかの種類では空。
 * @property init データクラスの `init:` を実行する関数。無ければ null。
 * @property constructors コンストラクターの宣言と、その関数。クラスの定義があって、コンストラクターが書かれていなければ、宣言は null。
 */
internal class Declarations(
	val main: Function,
	val functions: List<Pair<FunctionDeclaration, Function>>,
	val topLevelFunctions: Map<String, List<Function>?>,
	val topLevelExtensions: Map<String, List<Function>?>,
	val fields: List<DeclaredField>,
	val extensionProperties: List<DeclaredField>,
	val topLevelExtensionProperties: Map<String, List<FieldSymbol>?>,
	val constants: List<DeclaredConstant>,
	val generated: List<GeneratedFunction>,
	val enumFields: List<FieldSymbol>,
	val init: Function?,
	val constructors: List<Pair<ConstructorDeclaration?, Function>>,
)

/** コンパイラが中身を作る関数。[Declarations.generated] に並べる。[field] は、[GeneratedKind.GETTER] で読み取る定義フィールドか、列挙型の `name` か `ordinal`。ほかの種類では null。 */
internal data class GeneratedFunction(val kind: GeneratedKind, val function: Function, val field: FieldSymbol? = null)

internal enum class GeneratedKind { GETTER, EQUALS, HASH, TO_STRING, COPY, VALUE_OF, BY_ORDINAL }

/** フィールドの宣言と、そのうち検査する `get` と `set`。無ければ null。 */
internal data class DeclaredField(
	val declaration: FieldDeclaration,
	val symbol: FieldSymbol,
	val getter: AccessorDeclaration?,
	val setter: AccessorDeclaration?,
)

/** クラス定数の宣言。 */
internal data class DeclaredConstant(val declaration: FieldDeclaration, val symbol: ConstantSymbol)

/** [scopes] のすべてのファイルの親クラスとインターフェースを決め、それらを使うクラスより前になるように並べ直す。 */
internal fun resolveParents(scopes: List<FileScope>): List<FileScope> {
	for (scope in scopes) resolveParent(scope)
	val circular = findCircularClasses(scopes.map { it.file })
	for (scope in scopes) {
		if (scope.file !in circular) continue
		val reference = scope.script.script.classDeclaration?.parents?.find { it?.isExtended == true } ?: continue
		scope.report(reference.line, ErrorKind.CIRCULAR_INHERITANCE, scope.file.name)
		scope.file.parent = null
		scope.file.hasUnknownParent = true
	}
	for (scope in scopes) if (scope.file.isException) removeInterfaces(scope)
	val scopeOf = scopes.associateBy { it.file }
	val ordered = linkedSetOf<ClassSymbol>()
	for (scope in scopes) ordered += scope.file.lineage.filter { it !in ordered }.toList().asReversed()
	// 標準の例外にはファイルが無い。
	return ordered.mapNotNull(scopeOf::get)
}

private fun resolveParent(scope: FileScope) {
	val definition = scope.script.script.classDeclaration ?: return
	val (invalid, references) = definition.parents.partition { it?.isExtended == true && definition.kind != ClassKind.CLASS }
	for (reference in invalid.filterNotNull()) scope.report(reference.line, ErrorKind.EXTENDS_NOT_ALLOWED, definition.kind.keyword)
	val extended = references.filter { it?.isExtended == true }
	extended.getOrNull(1)?.let { scope.report(it.line, ErrorKind.MULTIPLE_PARENTS) }
	// 読み取れなかった `L` の行には、親クラスが書かれているかもしれない。
	if (extended.isEmpty() && null !in references) scope.file.parent = scope.useObjectClass(definition.line)
	for (reference in references) {
		val symbol = reference?.let { scope.resolveDefinition(it.line, it.name) }
		if (reference == null || symbol == null) {
			scope.file.hasUnknownParent = true
		} else if (symbol.kind != reference.parentKind) {
			scope.report(reference.line, ErrorKind.INVALID_PARENT, symbol.name, reference.parentKind.keyword)
			scope.file.hasUnknownParent = true
		} else if (!reference.isExtended) {
			if (symbol !in scope.file.interfaces) scope.file.interfaces += symbol
		} else if (extended.size > 1) {
			// どちらを継承するつもりか分からない。
			scope.file.hasUnknownParent = true
		} else {
			if (!symbol.isOpen) scope.report(reference.line, ErrorKind.CLASS_NOT_OPEN, symbol.name)
			scope.file.parent = symbol
		}
	}
}

/** この書き方で親にできるクラスの種類。 */
private val ParentReference.parentKind: ClassKind
	get() = if (isExtended) ClassKind.CLASS else ClassKind.INTERFACE

/** 例外クラスが実装しようとしたインターフェースを報告し、[resolveParent] で見つからなかったものと同じように扱う。 */
private fun removeInterfaces(scope: FileScope) {
	val file = scope.file
	if (file.interfaces.isEmpty()) return
	// 名前の間違いは、報告済み。
	val names = scope.copy()
	for (reference in scope.script.script.classDeclaration?.parents.orEmpty()) {
		if (reference == null || names.resolveDefinition(reference.line, reference.name) !in file.interfaces) continue
		scope.report(reference.line, ErrorKind.EXCEPTION_INTERFACE, file.name)
	}
	file.interfaces = emptyList()
	file.hasUnknownParent = true
}

/** [files] のうち、親クラスをたどると自分自身に戻るもの。 */
private fun findCircularClasses(files: List<ClassSymbol>): Set<ClassSymbol> {
	val visited = mutableSetOf<ClassSymbol>()
	val circular = mutableSetOf<ClassSymbol>()
	for (file in files) {
		val path = linkedSetOf<ClassSymbol>()
		var symbol: ClassSymbol? = file
		while (symbol != null && symbol !in visited && path.add(symbol)) symbol = symbol.parent
		if (symbol in path) circular += path.dropWhile { it != symbol }
		visited += path
	}
	return circular
}

/**
 * [scope] のファイルの宣言を調べ、ほかのファイルからも使えるようにする。親クラスから順に調べる。関数の中身は [Checker] が調べる。
 *
 * [natives] は、`fun native` の処理がある関数の [Function.nativeKey]。`fun native` を書けない、利用者のファイルでは null。
 */
internal class ClassChecker(private val scope: FileScope, private val natives: Set<String>?) {
	/** 書かれた関数と、自動で作る関数。間違いのあるものも含む。 */
	private val functions = mutableListOf<Function>()

	/** 間違いがあって、呼び出し方が分からない関数の [Function.name]。読み取れない `fun` の行にあり、関数の名前かもしれないだけの語も含む。 */
	private val unknownNames = mutableSetOf<String>()

	/** 内容が分かり、名前で使えるようにする拡張プロパティ。 */
	private val knownExtensionProperties = mutableMapOf<FieldDeclaration, FieldSymbol>()

	/** これまでに [createFunction] で作った関数の数。デフォルト値を計算する関数の名前を、同じ名前の関数の間で区別するために使う。 */
	private var createdCount = 0

	/** [Declarations.enumFields] になるもの。 */
	private val enumFields = mutableListOf<FieldSymbol>()
	private val isInterface = scope.file.kind == ClassKind.INTERFACE

	fun check(): Declarations {
		val script = scope.script.script
		checkPackage(script.packageDeclaration)
		val definition = script.classDeclaration
		if (definition != null) checkClassModifiers(definition)
		val methods = definition?.functions.orEmpty().toSet()
		val declared = (script.functions + methods).sortedBy { it.line }.map { declaration ->
			val isMethod = declaration in methods
			checkFunctionModifiers(declaration, definition.takeIf { isMethod })
			declaration to declareFunction(declaration, isMethod)
		}
		val main = createFunction("main", script.parameters, resolveTypes(script.parameters), listOf(Type.INT))
		val isCallable = checkParameters(script.parameters, main)
		scope.file.main = main.takeIf { isCallable && !scope.file.isUnreadable }
		val (members, memberProperties) = definition?.fields.orEmpty().partition { it.receiver == null }
		val (constants, fields) = members.partition { it.kind == DeclarationKind.CONST }
		val components = definition?.components.orEmpty() + createEnumFields(definition)
		val entries = definition?.entries.orEmpty().map { it.toField() }
		val declaredFields = declareFields(components.toSet(), entries.toSet(), fields)
		val declaredConstants = declareConstants(constants, components + entries + fields)
		val extensionProperties = declareExtensionProperties(script.extensionProperties.toSet(), memberProperties)
		scope.file.extensionProperties = groupExtensionProperties(memberProperties)
		val getters = (scope.file.components + enumFields)
			.mapNotNull { field -> field.getter?.let { GeneratedFunction(GeneratedKind.GETTER, it, field) } }
		val generated = when (definition?.kind) {
			ClassKind.DATA -> declareGenerated(definition.line, createDataFunctions())
			ClassKind.ENUM -> declareGenerated(definition.line, createEnumFunctions())
			else -> emptyList()
		}
		// 必ず自動で作る関数の名前がトップレベルの `fun` と重なるときも、メソッドとして呼び出したことの間違いを報告しない。
		val methodNames = methods.flatMap { it.header.names }
		// 使えない場所に書かれた `literal` も、`:{...}` の間違いを追加しないように、分からない関数として残す。
		scope.file.functions = groupFunctions(methodNames + scope.file.kind.reservedFunctions + LITERAL) { !it.isTopLevel }
		scope.file.extensions = groupExtensions(methodNames) { !it.isTopLevel }
		val topLevelNames = script.functions.flatMap { it.header.names }
		val topLevelFunctions = groupFunctions(topLevelNames) { it.isTopLevel }
		val topLevelExtensions = groupExtensions(topLevelNames) { it.isTopLevel }
		val init = definition?.init?.let { Function(scope.file, INIT_NAME, emptyList(), emptyList(), FunctionKind.PRIVATE, Access.PRIVATE) }
		val constructors = definition?.takeUnless { isInterface }?.let(::declareConstructors).orEmpty()
		return Declarations(
			main, declared, topLevelFunctions, topLevelExtensions,
			declaredFields, extensionProperties, groupExtensionProperties(script.extensionProperties), declaredConstants,
			getters + generated, enumFields, init, constructors,
		)
	}

	/** 拡張関数を除く [functions] のうち [isIncluded] に当てはまるものを、名前ごとに分ける。[names] のうち、呼び出し方が分からないものは null にする。 */
	private fun groupFunctions(names: List<String>, isIncluded: (Function) -> Boolean): Map<String, List<Function>?> =
		functions.filter { it.receiver == null && isIncluded(it) }.groupBy { it.name } + names.filter { it in unknownNames }.associateWith { null }

	/** 拡張関数を、[groupFunctions] と同じように、ソースでの名前ごとに分ける。 */
	private fun groupExtensions(names: List<String>, isIncluded: (Function) -> Boolean): Map<String, List<Function>?> =
		functions.filter { it.receiver != null && isIncluded(it) }.groupBy { it.sourceName } +
			names.filter { EXTENSION_PREFIX + it in unknownNames }.associateWith { null }

	/** [declarations] の拡張プロパティを、名前ごとに分ける。内容が分からないものがある名前は null にする。 */
	private fun groupExtensionProperties(declarations: List<FieldDeclaration>): Map<String, List<FieldSymbol>?> =
		declarations.groupBy { it.name }
			.mapValues { (_, same) -> same.mapNotNull(knownExtensionProperties::get).takeIf { it.size == same.size } }

	/** 関数の名前か、間違いがあって、関数の名前かもしれない語。 */
	private val FunctionHeader.names: List<String>
		get() = otherNames + listOfNotNull(name)

	private fun checkClassModifiers(definition: ClassDeclaration) {
		val modifiers = definition.modifiers.orEmpty()
		val allowed = mutableSetOf(Modifier.PUBLIC, Modifier.PRIVATE)
		if (definition.kind == ClassKind.CLASS) allowed += if (Modifier.ABSTRACT in modifiers) Modifier.ABSTRACT else Modifier.OPEN
		reportMisplaced(definition.line, modifiers - allowed, definition.kind.keyword)
	}

	/** [definition] は、関数を定義したクラス。トップレベルの `fun` では null。 */
	private fun checkFunctionModifiers(declaration: FunctionDeclaration, definition: ClassDeclaration?) {
		val modifiers = declaration.modifiers
		val isNative = Modifier.NATIVE in modifiers
		if (isNative && natives == null) return scope.report(declaration.line, ErrorKind.NATIVE_IN_SCRIPT)
		val isExtension = declaration.header.receiver != null
		// [checkLiteral] が、修飾子も含めて報告する。
		if (declaration.isLiteral && (definition == null || isInterface || isExtension)) return
		if (definition == null) {
			// `infix` の間違いは、[checkInfix] が報告する。
			val misplaced = modifiers - Modifier.INFIX
			return reportMisplaced(declaration.line, if (isExtension) misplaced - Modifier.OPERATOR else misplaced, "fun")
		}

		val name = declaration.header.name.orEmpty()
		if (isInterface && isExtension) return scope.report(declaration.line, ErrorKind.INTERFACE_EXTENSION, name)
		// 読み取れなかった行では、本体の有無も分からない。
		val hasBody = if (declaration.header.returnTypes == null) null else declaration.body != null
		if (isInterface) {
			reportMisplaced(declaration.line, modifiers - setOf(Modifier.PUBLIC, Modifier.STATIC, Modifier.OPERATOR, Modifier.INFIX), "fun")
			if (hasBody == true) scope.report(declaration.line, ErrorKind.UNEXPECTED_BODY, name)
			return
		}
		val isAbstract = Modifier.ABSTRACT in modifiers
		if (isExtension) {
			reportMisplaced(declaration.line, modifiers.filter { it in EXTENSION_MISPLACED_MODIFIERS }, "fun")
			if (isNative && hasBody == true) scope.report(declaration.line, ErrorKind.UNEXPECTED_BODY, name)
			if (!isAbstract && !isNative && hasBody == false) scope.report(declaration.line, ErrorKind.MISSING_BODY, name)
			return
		}
		// 上書きできる種類の関数か。子クラスから見えない関数と `static` の関数は、上書きできない。
		val isVirtual = modifiers.access != Access.PRIVATE && Modifier.STATIC !in modifiers
		// クラスの修飾子を読み取れなければ、どの種類のクラスか分からない。
		val canBeAbstract = scope.file.isAbstract || definition.modifiers == null
		val canBeOpen = scope.file.isOpen || definition.modifiers == null
		val misplaced = mutableListOf<Modifier>()
		if (Modifier.OPEN in modifiers && (isAbstract || !isVirtual || !canBeOpen)) misplaced += Modifier.OPEN
		if (isAbstract && !isVirtual && canBeAbstract) misplaced += Modifier.ABSTRACT
		if (isAbstract && isNative) misplaced += Modifier.NATIVE
		reportMisplaced(declaration.line, misplaced, "fun")

		if (isAbstract && !canBeAbstract) scope.report(declaration.line, ErrorKind.ABSTRACT_IN_CONCRETE_CLASS, name)
		if ((isAbstract || isNative) && hasBody == true) scope.report(declaration.line, ErrorKind.UNEXPECTED_BODY, name)
		if (!isAbstract && !isNative && hasBody == false) scope.report(declaration.line, ErrorKind.MISSING_BODY, name)
	}

	private fun reportMisplaced(line: Int, modifiers: Collection<Modifier>, target: String) {
		for (modifier in modifiers) scope.report(line, ErrorKind.MISPLACED_MODIFIER, modifier.keyword, target)
	}

	/** 列挙型の [definition] に、書かれなくてもある `name` と `ordinal` の宣言。ほかの種類では空。 */
	private fun createEnumFields(definition: ClassDeclaration?): List<FieldDeclaration> {
		if (definition?.kind != ClassKind.ENUM) return emptyList()
		return listOf("name" to Type.STRING, "ordinal" to Type.INT).map { (name, type) ->
			val reference = TypeReference(definition.line, type.sourceName, isNullable = false)
			FieldDeclaration(definition.line, name, DeclarationKind.VAL, emptySet(), reference, value = null, accessors = emptyList())
		}
	}

	/**
	 * データクラスの定義フィールドか列挙型の `name` と `ordinal` の [components]、列挙型の要素の [entries]、本体の [declarations] のフィールドを決め、名前で使えるようにする。
	 *
	 * 省略された型は、[inferFieldTypes] が決める。
	 */
	private fun declareFields(
		components: Set<FieldDeclaration>,
		entries: Set<FieldDeclaration>,
		declarations: List<FieldDeclaration>,
	): List<DeclaredField> {
		val fields = mutableMapOf<String, FieldSymbol>()
		val declared = mutableListOf<DeclaredField>()
		for (declaration in components + entries + declarations) {
			val name = declaration.name
			if (!declaration.isValid) {
				fields.putIfAbsent(name, createUnknownField(name))
				continue
			}
			val field = when {
				isInterface -> declareProperty(declaration)
				declaration in components -> declareComponent(declaration).also {
					if (scope.file.kind == ClassKind.DATA) scope.file.components += it.symbol else enumFields += it.symbol
				}
				declaration in entries -> declareEntry(declaration)
				else -> declareField(declaration)
			}
			declared += field
			// 要素では、インターフェースのプロパティも実装できない。
			val parents = if (declaration in entries) scope.file.lineage else scope.file.superclasses
			val inherited = parents.drop(1).firstNotNullOfOrNull { it.fields[name] }
			if (name in fields) {
				scope.report(declaration.line, ErrorKind.DUPLICATE_MEMBER, name)
			} else if (inherited != null) {
				scope.report(declaration.line, ErrorKind.INHERITED_NAME, name, inherited.owner.name)
			}
			// `get` の無い `override` は、[ImplementationChecker] が報告する。
			val isIncomplete = Modifier.OVERRIDE in declaration.modifiers && field.getter == null
			// どの宣言のつもりか分からないので、使う場所の間違いを報告しない。
			fields[name] = if (name in fields || isIncomplete) createUnknownField(name) else field.symbol
		}
		scope.file.fields = fields
		return declared
	}

	/** [declarations] の定数を、名前で使えるようにする。[fields] は、[declareFields] で決めた後のフィールドの宣言。値は、[evaluateConstants] が決める。 */
	private fun declareConstants(declarations: List<FieldDeclaration>, fields: List<FieldDeclaration>): List<DeclaredConstant> {
		// 読み取れなかった宣言は、すでに報告している。
		val fieldLines = fields.filter { it.isValid }.associate { it.name to it.line }
		val topLevelLines = scope.script.script.statements.filterIsInstance<Statement.Declare>()
			.filter { it.kind == DeclarationKind.CONST }.associate { it.name to it.line }
		val constants = mutableMapOf<String, ConstantSymbol>()
		val declared = declarations.map { declaration ->
			val name = declaration.name
			reportMisplaced(declaration.line, declaration.modifiers.filter { it.access == null }, declaration.kind.keyword)
			val symbol = ConstantSymbol(scope.file, name, declaration.modifiers.access ?: Access.PUBLIC, declaration.line)
			val duplicateLine = fieldLines[name] ?: constants[name]?.line
			if (duplicateLine == null) {
				constants[name] = symbol
			} else {
				scope.report(maxOf(declaration.line, duplicateLine), ErrorKind.DUPLICATE_MEMBER, name)
				// どの宣言のつもりか分からないので、使う場所の間違いを報告しない。
				constants[name] = ConstantSymbol(scope.file, name, Access.PUBLIC, declaration.line).apply { value = null }
			}
			topLevelLines[name]?.let { scope.report(maxOf(declaration.line, it), ErrorKind.DUPLICATE_MEMBER, name) }
			scope.file.lineage.drop(1).firstNotNullOfOrNull { it.constants[name] }
				?.let { scope.report(declaration.line, ErrorKind.INHERITED_NAME, name, it.owner.name) }
			DeclaredConstant(declaration, symbol)
		}
		scope.file.constants = constants
		return declared
	}

	private fun createUnknownField(name: String) =
		FieldSymbol(scope.file, name, Access.PUBLIC, Access.PUBLIC, isReadOnly = false).apply { knownType = Type.UNKNOWN }

	/** インターフェースのプロパティ。実装するクラスの `get` で読み取る。 */
	private fun declareProperty(declaration: FieldDeclaration): DeclaredField {
		reportMisplaced(declaration.line, declaration.modifiers - Modifier.PUBLIC, declaration.kind.keyword)
		val access = Access.PUBLIC
		val symbol = FieldSymbol(scope.file, declaration.name, access, access, isReadOnly = true, getterKind = access.methodKind)
		symbol.knownType = scope.resolveType(declaration.type)
		return DeclaredField(declaration, symbol, getter = null, setter = null)
	}

	/** 列挙型の要素。 */
	private fun declareEntry(declaration: FieldDeclaration): DeclaredField {
		val access = Access.PUBLIC
		val symbol = FieldSymbol(scope.file, declaration.name, access, access, isReadOnly = true, isStatic = true, isEnumEntry = true)
		symbol.knownType = Type.Reference(scope.file)
		symbol.isStored = true
		return DeclaredField(declaration, symbol, getter = null, setter = null)
	}

	/** データクラスの定義フィールドか、列挙型の `name` と `ordinal`。インターフェースのプロパティと同じ名前なら、それを実装する `get` も持つ。 */
	private fun declareComponent(declaration: FieldDeclaration): DeclaredField {
		reportMisplaced(declaration.line, declaration.modifiers, declaration.kind.keyword)
		val access = Access.PUBLIC
		val isProperty = scope.file.allInterfaces.any { declaration.name in it.fields }
		val symbol = FieldSymbol(
			scope.file, declaration.name, access, access,
			isReadOnly = declaration.kind == DeclarationKind.VAL,
			getterKind = if (isProperty) access.methodKind else null,
		)
		val type = scope.resolveType(declaration.type)
		// `==` でも文字列でも使えないので、`equals` と `toString` を作れない。
		if (type.isException) scope.report(declaration.line, ErrorKind.EXCEPTION_COMPONENT, declaration.name, type.sourceName)
		symbol.knownType = if (type.isException) Type.UNKNOWN else type
		symbol.isStored = true
		return DeclaredField(declaration, symbol, getter = null, setter = null)
	}

	private fun declareField(declaration: FieldDeclaration): DeclaredField {
		val isReadOnly = declaration.kind == DeclarationKind.VAL
		val isStatic = Modifier.STATIC in declaration.modifiers
		// インターフェースのプロパティを実装できるのは、`val` だけ。
		val misplacedModifiers = declaration.modifiers.filter { it.access == null && it != Modifier.STATIC && !(it == Modifier.OVERRIDE && isReadOnly) }
		reportMisplaced(declaration.line, misplacedModifiers, declaration.kind.keyword)

		val accessors = findAccessors(declaration)
		val access = declaration.modifiers.access ?: Access.PUBLIC
		val setterAccess = findSetterAccess(declaration, accessors)
		val getter = accessors[AccessorKind.GET]?.takeIf { it.body != null }
		val setter = accessors[AccessorKind.SET]?.takeIf { it.body != null }
		val symbol = FieldSymbol(
			scope.file,
			declaration.name,
			access,
			setterAccess,
			isReadOnly,
			isStatic,
			getterKind = getter?.let { if (isStatic) FunctionKind.STATIC else access.methodKind },
			setterKind = setter?.let { if (isStatic) FunctionKind.STATIC else setterAccess.methodKind },
			setterParameters = setter?.parameters.orEmpty(),
		)
		if (declaration.type != null) symbol.knownType = scope.resolveType(declaration.type)
		symbol.isStored = getter == null || declaration.value != null
		return DeclaredField(declaration, symbol, getter, setter)
	}

	/** [declaration] の `get` と `set`。同じ種類のものが 2 つ以上あれば、最初のもの。重複、`val` の `set`、使えない修飾子は報告する。 */
	private fun findAccessors(declaration: FieldDeclaration, isTopLevel: Boolean = false): Map<AccessorKind, AccessorDeclaration> {
		val accessors = mutableMapOf<AccessorKind, AccessorDeclaration>()
		for (accessor in declaration.accessors) {
			val kind = accessor.kind
			// 読み取りだけを制限することはできない。
			val misplaced = accessor.modifiers.filter { it.access == null || kind == AccessorKind.GET || isTopLevel }
			reportMisplaced(accessor.line, misplaced, kind.keyword)
			if (kind in accessors || kind == AccessorKind.SET && declaration.kind == DeclarationKind.VAL) {
				scope.report(accessor.line, ErrorKind.INVALID_ACCESSOR, kind.keyword)
			}
			accessors.putIfAbsent(kind, accessor)
		}
		return accessors
	}

	/** [declaration] に書き込める範囲。[accessors] は、[findAccessors] の結果。 */
	private fun findSetterAccess(declaration: FieldDeclaration, accessors: Map<AccessorKind, AccessorDeclaration>): Access {
		val access = declaration.modifiers.access ?: Access.PUBLIC
		return maxOf(access, accessors[AccessorKind.SET]?.modifiers?.access ?: access)
	}

	/** トップレベルの [topLevel] とクラスの中の [members] の拡張プロパティを、書かれた順に決める。 */
	private fun declareExtensionProperties(topLevel: Set<FieldDeclaration>, members: List<FieldDeclaration>): List<DeclaredField> {
		val declared = mutableListOf<DeclaredField>()
		for (declaration in (topLevel + members).filter { it.isValid }.sortedBy { it.line }) {
			val reference = declaration.receiver ?: continue
			val name = declaration.name
			val errorCount = scope.errors.size
			val receiver = if (reference.isNullable) Type.UNKNOWN else scope.resolveType(reference)
			val isDuplicate = receiver != Type.UNKNOWN && declared.any { it.symbol.name == name && it.symbol.receiver == receiver }
			if (reference.isNullable) {
				scope.report(reference.line, ErrorKind.NULLABLE_RECEIVER, "${reference.name}?")
			} else if (isDuplicate) {
				scope.report(declaration.line, ErrorKind.DUPLICATE_EXTENSION_PROPERTY, "${receiver.sourceName}.$name")
			}
			val field = declareExtensionProperty(declaration, receiver, declaration in topLevel)
			// `get` と `set` の中の間違いは、[Checker] が加える。
			field.symbol.hasInvalidDeclaration = scope.errors.size > errorCount || declaration.accessors.any { it.hasSyntaxError }
			declared += field
			// どの宣言のつもりか分からないので、使う場所の間違いを報告しない。
			if (receiver != Type.UNKNOWN && !isDuplicate) knownExtensionProperties[declaration] = field.symbol
		}
		return declared
	}

	/** [receiver] の型の拡張プロパティ。値を保存しないので、処理の書かれた `get` と、`var` では `set` も必要になる。 */
	private fun declareExtensionProperty(declaration: FieldDeclaration, receiver: Type, isTopLevel: Boolean): DeclaredField {
		val name = declaration.name
		val isReadOnly = declaration.kind == DeclarationKind.VAL
		if (declaration.value != null) {
			scope.report(declaration.line, ErrorKind.STORED_EXTENSION_PROPERTY, name)
		} else if (declaration.type == null) {
			scope.report(declaration.line, ErrorKind.MISSING_PROPERTY_TYPE, name)
		}
		for (kind in if (isReadOnly) listOf(AccessorKind.GET) else AccessorKind.entries) {
			// 重複したものの 1 つに処理があれば、足りないのではなく、重複だけを報告する。
			if (declaration.accessors.none { it.kind == kind && it.body != null }) {
				scope.report(declaration.line, ErrorKind.MISSING_ACCESSOR, name, kind.keyword)
			}
		}
		reportMisplaced(declaration.line, declaration.modifiers.filter { it.access == null || isTopLevel }, declaration.kind.keyword)

		val accessors = findAccessors(declaration, isTopLevel)
		val getter = accessors[AccessorKind.GET]?.takeIf { it.body != null }
		val setter = accessors[AccessorKind.SET]?.takeIf { it.body != null }
		val symbol = FieldSymbol(
			scope.file,
			name,
			declaration.modifiers.access ?: Access.PUBLIC,
			findSetterAccess(declaration, accessors),
			isReadOnly,
			// 処理が書かれていなくても、使う場所では値を保存するフィールドとして扱わない。
			getterKind = FunctionKind.STATIC,
			setterKind = FunctionKind.STATIC.takeIf { !isReadOnly || setter != null },
			setterParameters = setter?.parameters.orEmpty(),
			receiver = receiver,
		)
		symbol.knownType = scope.resolveType(declaration.type)
		return DeclaredField(declaration, symbol, getter, setter)
	}

	/** [definition] のコンストラクターを決め、`new` で使えるようにする。 */
	private fun declareConstructors(definition: ClassDeclaration): List<Pair<ConstructorDeclaration?, Function>> {
		if (definition.kind == ClassKind.DATA) {
			val parameters = definition.components.map { it.toParameter() }
			val function = createConstructor(parameters)
			if (checkParameters(parameters, function)) scope.file.constructors = listOf(function)
			return listOf(null to function)
		}
		if (definition.constructors.isEmpty()) {
			val function = createConstructor(emptyList())
			scope.file.constructors = listOf(function)
			return listOf(null to function)
		}
		val constructors = mutableListOf<Function>()
		var isUnknown = false
		for (declaration in definition.constructors) {
			reportMisplaced(declaration.line, declaration.modifiers, CONSTRUCTOR_NAME)
			val function = createConstructor(declaration.parameters, constructors)
			val isDuplicate = constructors.any { it hasSameParameters function }
			if (isDuplicate) scope.report(declaration.line, ErrorKind.DUPLICATE_FUNCTION, CONSTRUCTOR_NAME)
			if (!checkParameters(declaration.parameters, function) || isDuplicate || function.hasUnknownParameters) isUnknown = true
			constructors += function
		}
		// どのコンストラクターのつもりか分からないときは、`new` の間違いを報告しない。
		if (!isUnknown) scope.file.constructors = constructors
		return definition.constructors.zip(constructors)
	}

	/** スクリプト名が名前の規則に合い、[declaration] がフォルダの構成と一致することを確かめる。 */
	private fun checkPackage(declaration: PackageDeclaration?) {
		val names = scope.script.source.className.split('.')
		for (name in names) {
			if (!isValidName(name)) scope.report(1, ErrorKind.INVALID_SCRIPT_NAME, name)
		}
		val folders = names.dropLast(1)
		val expected = folders.joinToString(".")
		when {
			folders.isEmpty() -> if (declaration != null) scope.report(declaration.line, ErrorKind.UNEXPECTED_PACKAGE)
			// フォルダの名前を直すと、正しい `package` も変わる。
			!folders.all(::isValidName) -> {}
			declaration == null -> scope.report(1, ErrorKind.MISSING_PACKAGE, expected)
			declaration.name != null && declaration.name != expected ->
				scope.report(declaration.line, ErrorKind.PACKAGE_MISMATCH, expected)
		}
	}

	/** [declaration] の引数と戻り値の型を決め、名前で呼び出せるようにする。 */
	private fun declareFunction(declaration: FunctionDeclaration, isMethod: Boolean): Function {
		val header = declaration.header
		if (header.receiver != null) return declareExtension(declaration, header.receiver, isMethod)
		val returnTypes = header.returnTypes?.map(scope::resolveType) ?: listOf(Type.UNKNOWN)
		val types = resolveTypes(header.parameters)
		val isStatic = !isMethod || Modifier.STATIC in declaration.modifiers
		// インターフェースの関数は、修飾子が無くても `public` で、本体が無い。
		val modifiers = if (isMethod && isInterface) declaration.modifiers.intersect(setOf(Modifier.OPERATOR, Modifier.INFIX)) + Modifier.ABSTRACT else declaration.modifiers
		val access = modifiers.access ?: Access.PUBLIC
		val kind = if (isStatic) FunctionKind.STATIC else access.methodKind
		val overridden = findOverridden(header.name.orEmpty(), types)
		val function = createFunction(
			header.name.orEmpty(), header.parameters, types, returnTypes, kind, modifiers, if (isMethod) overridden else emptyList(), isTopLevel = !isMethod,
		)
		checkNative(declaration.line, function)
		// どの名前のつもりか分からないので、どれを呼び出してもエラーを追加しない。
		addOtherNames(header)
		val name = header.name ?: return function
		val isReserved = name == "main"
		// 継承した関数は、トップレベルの `fun` では上書きできない。
		val isDuplicate = functions.any { it.name == name && it hasSameParameters function } || !isMethod && overridden.isNotEmpty() ||
			name in scope.file.kind.reservedFunctions
		if (isReserved) {
			scope.report(declaration.line, ErrorKind.RESERVED_FUNCTION_NAME, name)
		} else if (isDuplicate) {
			scope.report(declaration.line, ErrorKind.DUPLICATE_FUNCTION, name)
		} else if (isMethod && scope.file.kind == ClassKind.ENUM && (name == EQUALS || name == HASH) && overridden.any { it.owner == scope.objectClass }) {
			scope.report(declaration.line, ErrorKind.ENUM_OVERRIDE, name)
		} else if (isMethod && !isInterface && header.returnTypes != null) {
			checkOverride(declaration, function, overridden)
		}
		val isOverride = Modifier.OVERRIDE in declaration.modifiers
		// 上書きの元の関数が分からなければ、そこに書かれたデフォルト値の有無も分からない。
		val hasUnknownOriginal = isOverride && (overridden.isEmpty() || isUnknownInherited(name))
		val hasValidParameters = checkParameters(header.parameters, function, isOverride, hasUnknownOriginal)
		// デフォルト値は、上書きの元の関数にだけ書かれている。
		val hasUnknownDefaults = isOverride && header.parameters.isNotEmpty() && isUnknownInherited(name)
		val hasValidOperator = checkInfix(declaration, function) && checkOperator(declaration, function, overridden)
		// どの定義や引数のつもりか分からないときは、呼び出しの間違いを報告しない。
		val isUnknown = isReserved || isDuplicate || Type.UNKNOWN in function.returnTypes || function.hasUnknownParameters ||
			!hasValidParameters || hasUnknownDefaults || !hasValidOperator
		if (isUnknown) unknownNames += name
		functions += function
		return function
	}

	/** [declaration] の、[reference] の型の拡張関数の引数と戻り値の型を決め、その型の値から呼び出せるようにする。 */
	private fun declareExtension(declaration: FunctionDeclaration, reference: TypeReference, isMethod: Boolean): Function {
		val header = declaration.header
		val receiver = scope.resolveType(TypeReference(reference.line, reference.name, isNullable = false))
		if (reference.isNullable) scope.report(reference.line, ErrorKind.NULLABLE_RECEIVER, "${reference.name}?")
		val returnTypes = header.returnTypes?.map(scope::resolveType) ?: listOf(Type.UNKNOWN)
		val name = header.name.orEmpty()
		val function = createFunction(
			EXTENSION_PREFIX + name, header.parameters, resolveTypes(header.parameters), returnTypes,
			modifiers = declaration.modifiers - EXTENSION_MISPLACED_MODIFIERS,
			isTopLevel = !isMethod,
			receiver = if (reference.isNullable) Type.UNKNOWN else receiver,
		)
		checkNative(declaration.line, function)
		addOtherNames(header)
		val isReserved = name == "main"
		val isDuplicate = functions.any { it.name == function.name && it hasSameParameters function }
		if (isReserved) {
			scope.report(declaration.line, ErrorKind.RESERVED_FUNCTION_NAME, name)
		} else if (isDuplicate) {
			scope.report(declaration.line, ErrorKind.DUPLICATE_FUNCTION, name)
		}
		val hasValidParameters = checkParameters(header.parameters, function)
		val hasValidOperator = checkInfix(declaration, function) && checkOperator(declaration, function)
		// どの定義や引数のつもりか分からないときは、呼び出しの間違いを報告しない。
		val isUnknown = isReserved || isDuplicate || function.receiver == Type.UNKNOWN || Type.UNKNOWN in function.returnTypes ||
			function.hasUnknownParameters || !hasValidParameters || !hasValidOperator
		if (isUnknown) unknownNames += function.name
		functions += function
		return function
	}

	/** [declaration] に `infix` が付いていれば、[function] を `a 名前 b` の形で呼び出せることを確かめる。呼び出せなければ、報告して false を返す。 */
	private fun checkInfix(declaration: FunctionDeclaration, function: Function): Boolean {
		// 読み取れなかった行は、報告済み。
		if (!function.isInfix || declaration.header.returnTypes == null) return true
		val hasReceiver = function.receiver != null || function.kind != FunctionKind.STATIC
		if (hasReceiver && function.parameters.size == 1 && function.returnTypes.size == 1) return true
		scope.report(declaration.line, ErrorKind.INVALID_INFIX, function.sourceName)
		return false
	}

	/**
	 * [declaration] に `operator` が付いていれば、[function] の名前、引数、戻り値が、演算子で使うための条件に合うことを確かめる。
	 *
	 * 間違いがあって、[function] を呼び出す方法が分からなければ false を返す。[overridden] は、[function] が上書きする関数。
	 */
	private fun checkOperator(declaration: FunctionDeclaration, function: Function, overridden: List<Function> = emptyList()): Boolean {
		if (declaration.isLiteral) return checkLiteral(declaration, function)
		// 読み取れなかった行と、トップレベルの、拡張関数ではない `fun` は、報告済み。
		if (!function.isOperator || declaration.header.returnTypes == null || function.isTopLevel && function.receiver == null) return true
		val line = declaration.line
		val name = function.sourceName
		val rule = OPERATOR_RULES[name]
		if (rule == null && name != EQUALS) {
			scope.report(line, ErrorKind.UNKNOWN_OPERATOR_FUNCTION, name)
			return true
		}
		if (function.receiver == null && function.kind == FunctionKind.STATIC) {
			// `static` ではない関数の上書きなら、[checkOverride] が報告する。
			if (isInterface || overridden.none { it.kind != FunctionKind.STATIC }) reportMisplaced(line, listOf(Modifier.STATIC), "fun")
			return false
		}
		if (rule == null) {
			val isObjectFunction = scope.file == scope.objectClass || overridden.any { it.owner == scope.objectClass }
			// 上書きする相手が無いことは、[checkOverride] が報告する。
			val isMissingOriginal = function.receiver == null && overridden.isEmpty() && (Modifier.OVERRIDE in declaration.modifiers || isUnknownInherited(name))
			if (!isObjectFunction && !isMissingOriginal) scope.report(line, ErrorKind.INVALID_EQUALS_OPERATOR)
			return true
		}
		if (function.hasUnknownParameters || Type.UNKNOWN in function.returnTypes || rule.accepts(function)) return true
		scope.report(line, ErrorKind.INVALID_OPERATOR_SIGNATURE, name, rule.signature)
		return false
	}

	/** `:{...}` で呼び出す [function] が、クラスの中の `static` の関数で、戻り値が 1 つであることを確かめる。違えば、報告して false を返す。 */
	private fun checkLiteral(declaration: FunctionDeclaration, function: Function): Boolean {
		val isInClass = !function.isTopLevel && !isInterface && function.receiver == null
		if (isInClass && function.kind == FunctionKind.STATIC && function.returnTypes.size == 1) return true
		scope.report(declaration.line, ErrorKind.INVALID_LITERAL)
		unknownNames += LITERAL
		return false
	}

	/** `:{...}` で呼び出す関数の、読み取れた宣言か。 */
	private val FunctionDeclaration.isLiteral: Boolean
		get() = Modifier.OPERATOR in modifiers && header.name == LITERAL && header.returnTypes != null

	/** 読み取れなかった [header] の、関数の名前かもしれない語を [unknownNames] に加える。拡張関数の名前かどうかも分からない。 */
	private fun addOtherNames(header: FunctionHeader) {
		if (header.returnTypes == null) unknownNames += header.names.flatMap { listOf(it, EXTENSION_PREFIX + it) }
	}

	/** 間違いがあって、型の分からない引数があるか。 */
	private val Function.hasUnknownParameters: Boolean
		get() = parameters.any { it.type == Type.UNKNOWN }

	/** データクラスの関数。 */
	private fun createDataFunctions(): List<GeneratedFunction> {
		val parameters = scope.file.components.map { FunctionParameter(it.name, it.type, copiedField = it) }
		val copy = Function(scope.file, COPY, parameters, listOf(Type.Reference(scope.file)), FunctionKind.VIRTUAL)
		return createOverrides(EQUALS to GeneratedKind.EQUALS, HASH to GeneratedKind.HASH, TO_STRING to GeneratedKind.TO_STRING) +
			GeneratedFunction(GeneratedKind.COPY, copy)
	}

	/** 列挙型の関数。 */
	private fun createEnumFunctions(): List<GeneratedFunction> {
		val found = listOf(Type.Reference(scope.file, isNullable = true))
		return createOverrides(TO_STRING to GeneratedKind.TO_STRING) + listOf(
			GeneratedFunction(GeneratedKind.VALUE_OF, Function(scope.file, VALUE_OF, listOf(FunctionParameter("name", Type.STRING)), found)),
			GeneratedFunction(GeneratedKind.BY_ORDINAL, Function(scope.file, BY_ORDINAL, listOf(FunctionParameter("ordinal", Type.INT)), found)),
		)
	}

	/** [OBJECT_CLASS] の [functions] を上書きする関数。 */
	private fun createOverrides(vararg functions: Pair<String, GeneratedKind>): List<GeneratedFunction> = functions.mapNotNull { (name, kind) ->
		val original = scope.objectClass?.functions?.get(name)?.firstOrNull()
		original?.let { GeneratedFunction(kind, Function(scope.file, name, it.parameters, it.returnTypes, FunctionKind.VIRTUAL)) }
	}

	/** [candidates] のうち、[line] の行で始まる定義に書かれていないものを、名前で呼び出せるようにする。 */
	private fun declareGenerated(line: Int, candidates: List<GeneratedFunction>): List<GeneratedFunction> {
		val generated = candidates.filter { (_, function) ->
			val name = function.name
			name !in unknownNames && functions.none { it.name == name && it hasSameParameters function }
		}
		val components = scope.file.components
		// 定義の間違いのために、どの引数があるか分からないときは、呼び出しの間違いを報告しない。
		val hasUnknownParameters = scope.file.isUnreadable || components.distinctBy { it.name }.size != components.size
		for ((kind, function) in generated) {
			val isUnknown = kind == GeneratedKind.COPY && hasUnknownParameters
			if (isUnknown) unknownNames += function.name else checkGenerated(line, function)
			functions += function
		}
		return generated
	}

	/** 自動で作る [function] が、インターフェースの関数の実装になることを確かめる。合わなければ、クラスの定義の [line] の行で報告する。 */
	private fun checkGenerated(line: Int, function: Function) {
		val name = function.name
		val originals = findOverridden(name, function.parameters.map { it.type }).ifEmpty {
			// 必ず自動で作る関数と同じ名前の関数は、引数の型が違っても、ファイルに書いて実装することはできない。
			if (name in scope.file.kind.reservedFunctions) scope.file.findParentFunctions(name).functions else emptyList()
		}
		val other = originals.find { (it.kind == FunctionKind.STATIC) != (function.kind == FunctionKind.STATIC) }
		if (other != null) return scope.report(line, ErrorKind.NOT_IMPLEMENTED, name, other.owner.name)
		originals.find { !(function matches it) }
			?.let { reportMismatch(line, name, it) }
	}

	/** [line] の行の関数 [name] の型が、上書きか実装をする [original] と合わないことを報告する。 */
	private fun reportMismatch(line: Int, name: String, original: Function) {
		scope.report(line, ErrorKind.OVERRIDE_MISMATCH, name, original.owner.name, original.sourceSignature)
		scope.file.mismatchedFunctions += name
	}

	/** [function] が `fun native` なら、対応する処理があることを確かめる。型に間違いがあれば、どの処理か分からないので調べない。 */
	private fun checkNative(line: Int, function: Function) {
		if (!function.isNative || function.isAbstract || natives == null || function.nativeKey in natives) return
		val types = function.parameters.map { it.type } + function.returnTypes + function.receiver
		if (Type.UNKNOWN !in types) scope.report(line, ErrorKind.MISSING_NATIVE, function.nativeKey)
	}

	/** 引数の型が [types] の、このクラスの関数 [name] が上書きする関数。間違いがあって呼び出し方が分からないものは含まない。 */
	private fun findOverridden(name: String, types: List<Type?>): List<Function> {
		fun find(symbol: ClassSymbol) = symbol.functions[name]?.find { it.access != Access.PRIVATE && it.hasParameterTypes(types) }
		val inherited = scope.file.lineage.drop(1).firstNotNullOfOrNull(::find)
		// 親クラスの関数が実装しているインターフェースとの違いは、そのクラスで報告する。
		val checked = inherited?.owner?.lineage?.toSet().orEmpty()
		return listOfNotNull(inherited) + scope.file.allInterfaces.filter { it !in checked }.mapNotNull(::find)
	}

	/** [declaration] の [function] が、[overridden] を正しく上書きしていることを確かめる。 */
	private fun checkOverride(declaration: FunctionDeclaration, function: Function, overridden: List<Function>) {
		val line = declaration.line
		val name = function.name
		val isOverride = Modifier.OVERRIDE in declaration.modifiers
		if (overridden.isEmpty()) {
			if (isOverride) checkMissingOriginal(line, function)
			return
		}
		val original = overridden.find { !it.isOpen } ?: overridden.first()
		if (!original.isOpen) return scope.report(line, ErrorKind.OVERRIDE_NOT_OPEN, name, original.owner.name)
		val isStatic = function.kind == FunctionKind.STATIC
		// `override` を付けても上書きできないので、先に調べる。
		if (isStatic && overridden.any { it.kind != FunctionKind.STATIC }) return reportMisplaced(line, listOf(Modifier.STATIC), "fun")
		if (!isOverride) return scope.report(line, ErrorKind.MISSING_OVERRIDE, name, original.owner.name)
		if (!isStatic && overridden.any { it.kind == FunctionKind.STATIC }) {
			return scope.report(line, ErrorKind.MISSING_MODIFIER, Modifier.STATIC.keyword, name)
		}
		val missingModifiers = listOfNotNull(
			Modifier.OPERATOR.takeIf { !function.isOperator && overridden.any { it.isOperator } },
			Modifier.INFIX.takeIf { !function.isInfix && overridden.any { it.isInfix } },
		)
		for (modifier in missingModifiers) scope.report(line, ErrorKind.MISSING_MODIFIER, modifier.keyword, name)
		overridden.find { function.access > it.access }
			?.let { scope.report(line, ErrorKind.NARROWER_ACCESS, name, it.access.name.lowercase()) }
		overridden.find { !(function matches it) }
			?.let { reportMismatch(line, name, it) }
		for (parameter in declaration.header.parameters) {
			if (parameter.default != null) scope.report(parameter.line, ErrorKind.OVERRIDE_DEFAULT_VALUE, parameter.name)
		}
	}

	/** `override` の付いた [function] と、名前と引数の型が同じ関数が無いことを、[line] の行で報告する。 */
	private fun checkMissingOriginal(line: Int, function: Function) {
		val name = function.name
		if (function.hasUnknownParameters || isUnknownInherited(name)) return
		val similar = scope.file.findParentFunctions(name).functions.find { it.isOpen && it.access != Access.PRIVATE }
		if (similar == null) scope.report(line, ErrorKind.NOTHING_TO_OVERRIDE, name) else reportMismatch(line, name, similar)
	}

	/** 関数 [name] を継承しているかもしれないが、間違いがあって分からないか。 */
	private fun isUnknownInherited(name: String): Boolean =
		scope.file.hasUnknownInheritance || scope.file.lineage.drop(1).any { name in it.functions && it.functions[name] == null }

	/**
	 * [function] の、ソースに書かれた引数 [declarations] に値を渡す方法が決まれば true。デフォルト値の無い引数が、デフォルト値の書かれた引数より後にあるときと、
	 * 前置詞の間違いがあるときは報告する。
	 *
	 * [isOverride] は、`override` が付いていれば true。[hasUnknownOriginal] は、上書きの元の関数が分からなければ true。
	 */
	private fun checkParameters(
		declarations: List<Parameter>,
		function: Function,
		isOverride: Boolean = false,
		hasUnknownOriginal: Boolean = false,
	): Boolean {
		val hasValidPrepositions = checkPrepositions(declarations, function, hasUnknownOriginal)
		// 前置詞の付いた引数のデフォルト値が無いことは、[checkPrepositions] が報告する。
		val required = declarations.dropWhile { it.default == null && it.preposition == null }.find { it.default == null && it.preposition == null }
		// 名前の重複は、引数を変数として宣言するときに報告する。上書きする関数には、デフォルト値そのものを書けない。
		if (required == null || isOverride) return hasValidPrepositions && declarations.distinctBy { it.name }.size == declarations.size
		scope.report(required.line, ErrorKind.MISSING_DEFAULT_VALUE, required.name)
		return false
	}

	/** [checkParameters] のうち、前置詞を調べる。前置詞とデフォルト値は、上書きの元の関数から引き継いだものも含む。 */
	private fun checkPrepositions(declarations: List<Parameter>, function: Function, hasUnknownOriginal: Boolean): Boolean {
		var isValid = true
		val used = mutableSetOf<String>()
		for ((declaration, parameter) in declarations.zip(function.writtenParameters)) {
			val preposition = parameter.preposition ?: continue
			if (declaration.preposition != null && parameter.default == null && !hasUnknownOriginal) {
				scope.report(declaration.line, ErrorKind.MISSING_PREPOSITION_DEFAULT, declaration.name)
				isValid = false
			}
			if (!used.add(preposition)) {
				scope.report(declaration.line, ErrorKind.DUPLICATE_PREPOSITION, preposition)
				isValid = false
			}
		}
		return isValid
	}

	private fun resolveTypes(parameters: List<Parameter>): List<Type> = parameters.map { scope.resolveType(it.type) }

	/** [declarations] の引数を持つコンストラクターを作る。[others] は、同じクラスのほかのコンストラクター。 */
	private fun createConstructor(declarations: List<Parameter>, others: List<Function> = emptyList()): Function {
		var function = createFunction(CONSTRUCTOR_NAME, declarations, resolveTypes(declarations), emptyList(), FunctionKind.CONSTRUCTOR)
		while (others.any { it.signature == function.signature }) {
			function = Function(scope.file, CONSTRUCTOR_NAME, function.parameters + createExtraParameter(), emptyList(), FunctionKind.CONSTRUCTOR)
		}
		return function
	}

	/**
	 * [declarations] に書かれた、型が [types] の引数を持つ関数を作る。[overridden] は、上書きする関数。[receiver] は、[Function.receiver] と同じ。
	 *
	 * 列挙型のコンストラクターでは、その前に `name` と `ordinal` を受け取る引数も加える。
	 */
	private fun createFunction(
		name: String,
		declarations: List<Parameter>,
		types: List<Type>,
		returnTypes: List<Type>,
		kind: FunctionKind = FunctionKind.STATIC,
		modifiers: Set<Modifier> = emptySet(),
		overridden: List<Function> = emptyList(),
		isTopLevel: Boolean = false,
		receiver: Type? = null,
	): Function {
		val number = createdCount++
		val writtenParameters = declarations.mapIndexed { index, parameter ->
			val type = types[index]
			// `:` は言語の名前に使えないので、スクリプトの関数と重ならない。
			val default = parameter.default?.let { Function(scope.file, "$name:$number:${parameter.name}", emptyList(), listOf(type)) }
			val originals = overridden.mapNotNull { it.parameters.getOrNull(index) }
			FunctionParameter(
				parameter.name, type,
				default = originals.firstNotNullOfOrNull { it.default } ?: default,
				preposition = parameter.preposition ?: originals.firstNotNullOfOrNull { it.preposition },
			)
		}
		val parameters = if (kind == FunctionKind.CONSTRUCTOR) enumFields.map(::createEnumParameter) + writtenParameters else writtenParameters
		val isAbstract = Modifier.ABSTRACT in modifiers
		val isOpen = isAbstract || Modifier.OPEN in modifiers
		return Function(
			scope.file, name, parameters, returnTypes, kind, modifiers.access ?: Access.PUBLIC, isOpen, isAbstract, Modifier.NATIVE in modifiers,
			isTopLevel, receiver, Modifier.OPERATOR in modifiers, Modifier.INFIX in modifiers,
		)
	}
}

/** この種類の定義では必ずコンパイラが作るので、ファイルに書けない関数の名前。 */
private val ClassKind.reservedFunctions: Set<String>
	get() = when (this) {
		ClassKind.DATA -> setOf(COPY)
		ClassKind.ENUM -> setOf(VALUE_OF, BY_ORDINAL)
		else -> emptySet()
	}

/** このアクセス修飾子が付いた、インスタンスの関数の種類。 */
private val Access.methodKind: FunctionKind
	get() = if (this == Access.PRIVATE) FunctionKind.PRIVATE else FunctionKind.VIRTUAL

/** 上書きできず、いつも `static` の関数として登録するので、拡張関数には付けられない修飾子。 */
private val EXTENSION_MISPLACED_MODIFIERS = setOf(Modifier.STATIC, Modifier.OPEN, Modifier.ABSTRACT, Modifier.OVERRIDE)

/** `init:` を実行する関数の名前。`:` は言語の名前に使えないので、スクリプトの関数と重ならない。 */
private const val INIT_NAME = "init::init"

/** データクラスのインスタンスを複製する関数の名前。 */
internal const val COPY = "copy"

/** 名前から、列挙型の要素を探す関数の名前。 */
private const val VALUE_OF = "valueOf"

/** 番号から、列挙型の要素を探す関数の名前。 */
private const val BY_ORDINAL = "byOrdinal"

/** コンストラクターの、エラーに表示する名前。 */
private const val CONSTRUCTOR_NAME = "constructor"

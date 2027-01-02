// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.langmc.compiler

/** [projects] のすべてのクラスと、ファイルの無い [standardExceptions]。 */
internal class ClassTable(projects: List<SourceProject>, standardExceptions: List<ClassSymbol>) {
	/** 検査するファイルと、そのクラス。渡された順に並ぶ。 */
	val files: Map<ParsedScript, ClassSymbol> = projects.flatMap { project ->
		project.scripts.map { it to createSymbol(it, project) }
	}.toMap()

	private val classes: Map<String, ClassSymbol>

	/** パッケージごとのクラス。 */
	private val packages: Map<String, List<ClassSymbol>>

	init {
		// 重複したファイルは、複数のプロジェクトにあることもある。どれを使っても、渡された順によらず同じ結果になるようにする。
		val unknownClasses = projects
			.sortedWith(compareBy({ !it.isShared }, { it.path }))
			.flatMap { project -> project.unknownScripts.map { createUnknownSymbol(it, project) } }
		classes = (unknownClasses.asReversed() + files.values + standardExceptions).associateBy { it.name }
		packages = classes.values.groupBy { it.packageName }
	}

	private fun createUnknownSymbol(name: String, project: SourceProject) =
		ClassSymbol(name, project, ClassKind.NONE, Access.PUBLIC, isOpen = false, isAbstract = false, isUnreadable = true, hasUnknownAccess = true)

	private fun createSymbol(script: ParsedScript, project: SourceProject): ClassSymbol {
		val declaration = script.script.classDeclaration
		val modifiers = declaration?.modifiers.orEmpty()
		val kind = declaration?.kind ?: ClassKind.NONE
		return ClassSymbol(
			script.source.className,
			project,
			kind,
			// クラスの `protected` は書けない。
			if (modifiers.access == Access.PRIVATE) Access.PRIVATE else Access.PUBLIC,
			isOpen = kind == ClassKind.CLASS && (Modifier.OPEN in modifiers || Modifier.ABSTRACT in modifiers),
			isAbstract = kind == ClassKind.CLASS && Modifier.ABSTRACT in modifiers || kind == ClassKind.INTERFACE,
			script.hasErrors,
			hasUnknownAccess = declaration != null && declaration.modifiers == null,
		)
	}

	/** [OBJECT_CLASS] のクラス。 */
	val objectClass: ClassSymbol?
		get() = classes[OBJECT_CLASS]

	/** すべての例外の親になるクラス。 */
	val exceptionClass: ClassSymbol = standardExceptions.single { it.parent == null }

	/** パッケージから書いた [name] のクラス。無ければ null。 */
	operator fun get(name: String): ClassSymbol? = classes[name]

	/** [packageName] に、クラスが 1 つ以上あるか。 */
	fun hasPackage(packageName: String): Boolean = packageName in packages

	/** [packageName] にあるクラス。下の階層のパッケージのものは含まない。 */
	fun findClasses(packageName: String): List<ClassSymbol> = packages[packageName].orEmpty()

	/** [name] が、パッケージの名前か、その先頭の部分か。 */
	fun isPackageName(name: String): Boolean = packages.keys.any { it == name || it.startsWith("$name.") }
}

/** [line] の行で、クラス [symbol] を使っていること。`import` も含む。 */
internal class ClassUse(val line: Int, val symbol: ClassSymbol)

/**
 * クラス [file] の、1 つのファイル [script] から見えるクラス名。
 *
 * このファイルの検査で見つかった間違いを [errors] に、使ったクラスを [uses] に集める。
 */
internal class FileScope(private val table: ClassTable, val script: ParsedScript, val file: ClassSymbol) {
	val errors = mutableListOf<CompileError>()
	val uses = mutableListOf<ClassUse>()

	/** [errors] のうち、拡張プロパティの宣言に間違いがあれば除くものの番号と、その拡張プロパティ。 */
	private val heldErrors = mutableMapOf<Int, FieldSymbol>()

	/** 除くことのない [errors] の数。 */
	val fixedErrorCount: Int
		get() = errors.size - heldErrors.size

	/** このファイルのすべての定数を計算する。 */
	val constantEvaluator = ConstantEvaluator()

	/** 名前を指定した `import` のクラス名。間違いがあって、どのクラスか分からないものは null。 */
	private val namedImports = mutableMapOf<String, ClassSymbol?>()

	/** `*` で `import` したパッケージ。 */
	private val importedPackages = mutableSetOf<String>()

	/** クラス名だけでクラスを使えるパッケージを、優先する順に並べたもの。 */
	private val visiblePackages = listOf(setOf(file.packageName), importedPackages, setOf("lmc.lang"))

	/** 間違いがあって、使えるようになる名前が分からない `import` があるか。 */
	private var hasUnknownImport = false

	init {
		for (declaration in script.script.imports) import(declaration)
	}

	private fun import(declaration: ImportDeclaration) {
		val line = declaration.line
		val name = declaration.name
		if (name == null) {
			hasUnknownImport = true
		} else if (!declaration.isPackage) {
			importClass(line, name)
		} else if (table.hasPackage(name)) {
			importedPackages += name
		} else {
			report(line, ErrorKind.UNKNOWN_PACKAGE, name)
			hasUnknownImport = true
		}
	}

	private fun importClass(line: Int, name: String) {
		val shortName = name.substringAfterLast('.')
		val packageName = name.substringBeforeLast('.', "")
		val symbol = table[name]
		if (symbol == null) {
			if (packageName.isEmpty() || table.hasPackage(packageName)) {
				report(line, ErrorKind.UNKNOWN_CLASS, name)
			} else {
				report(line, ErrorKind.UNKNOWN_PACKAGE, packageName)
			}
		}
		val imported = symbol?.let { use(line, it) }
		val previous = namedImports.getOrDefault(shortName, imported)
		if (previous != null && imported != null && previous != imported) report(line, ErrorKind.DUPLICATE_IMPORT, shortName)
		namedImports[shortName] = imported.takeIf { it == previous }
	}

	/** [name] が、クラス名として見えるか。間違いのある `import` の名前と、1 つに決まらない名前も含む。報告も記録もしない。 */
	fun isClassName(name: String): Boolean = name in namedImports || findCandidates(name).isNotEmpty()

	/** [name] が、パッケージの名前か、その先頭の部分か。 */
	fun isPackageName(name: String): Boolean = table.isPackageName(name)

	/** 短い名前か、パッケージから書いた [name] のクラスを、[line] の行で使う。間違いがあれば、報告済みの場合を除いて報告し、null を返す。 */
	fun resolve(line: Int, name: String): ClassSymbol? {
		if (name in namedImports) return namedImports[name]?.let { use(line, it) }
		val candidates = findCandidates(name)
		if (candidates.size == 1) return use(line, candidates.single())
		if (candidates.isNotEmpty()) {
			// このファイルから見えない `private` のクラスかもしれない。
			val uncertain = candidates.filter { it.hasUnknownAccess }
			if (uncertain.isEmpty()) report(line, ErrorKind.AMBIGUOUS_CLASS, name, candidates.joinToString { it.name })
			// その間違いのために決められないので、このファイルも実行できない。
			uses += uncertain.map { ClassUse(line, it) }
		} else if (!hasUnknownImport || '.' in name) {
			report(line, ErrorKind.UNKNOWN_CLASS, name)
		}
		return null
	}

	/** 名前を指定した `import` を除いて探す。当てはまるもののうち、最も優先するクラスを返す。 */
	private fun findCandidates(name: String): List<ClassSymbol> {
		if ('.' in name) return listOfNotNull(table[name])
		return visiblePackages.asSequence()
			.map { packages -> packages.mapNotNull { table[if (it.isEmpty()) name else "$it.$name"] }.filter { it.isAccessible } }
			.firstOrNull { it.isNotEmpty() }
			.orEmpty()
	}

	/**
	 * このファイルのクラスと、クラス名だけで使えるクラス。内容が分からないものも含む。
	 *
	 * 名前が 1 つに決まらないものは含まないが、このファイルから見えない `private` のクラスがあるために決まらないだけかもしれないものは含む。
	 */
	private val visibleClasses: Set<ClassSymbol> by lazy {
		val names = visiblePackages.flatten().flatMap(table::findClasses).map { it.shortName }.toSet() - namedImports.keys
		val found = names.map(::findCandidates).filter { candidates -> candidates.size == 1 || candidates.any { it.hasUnknownAccess } }.flatten()
		(namedImports.values.filterNotNull() + found).filter { it.isInUsableProject }.toSet() + file
	}

	/** [findExtensions] で探した結果。 */
	private val foundExtensions = mutableMapOf<String, FoundFunctions>()

	/**
	 * [visibleClasses] の拡張関数 [name]。アクセス修飾子のためにこのファイルから使えないものも含む。
	 *
	 * すべてのファイルの宣言を調べた後に使う。
	 */
	fun findExtensions(name: String): FoundFunctions = foundExtensions.getOrPut(name) { findVisible(name, { it.extensions }, ::FoundFunctions) }

	/** [findExtensionProperties] で探した結果。 */
	private val foundExtensionProperties = mutableMapOf<String, FoundProperties>()

	/** [visibleClasses] の拡張プロパティ [name]。[findExtensions] と同じように、使えないものも含み、すべてのファイルの宣言を調べた後に使う。 */
	fun findExtensionProperties(name: String): FoundProperties =
		foundExtensionProperties.getOrPut(name) { findVisible(name, { it.extensionProperties }, ::FoundProperties) }

	/** [visibleClasses] の、`:{...}` で呼び出す関数。[findExtensions] と同じように、使えないものも含み、すべてのファイルの宣言を調べた後に使う。 */
	val literals: FoundFunctions by lazy {
		val found = findVisible(LITERAL, { it.functions }, ::FoundFunctions)
		FoundFunctions(found.functions.filter { it.isOperator }, found.isUncertain, found.uncertainClasses)
	}

	/** [visibleClasses] の、[membersOf] で選んだ関数か拡張プロパティのうち、名前が [name] のもの。[create] には、[FoundFunctions] と同じ順の値を渡す。 */
	private fun <T, R> findVisible(
		name: String,
		membersOf: (ClassSymbol) -> Map<String, List<T>?>,
		create: (List<T>, Boolean, List<ClassSymbol>) -> R,
	): R {
		val members = visibleClasses.flatMap { membersOf(it)[name].orEmpty() }
		fun isUnknown(symbol: ClassSymbol) = membersOf(symbol).let { name in it && it[name] == null }
		// このファイルの読み取れない宣言は、名前が分かる。
		val uncertain = visibleClasses.filter { it != file && (it.isUnreadable || isUnknown(it)) }
		val isUncertain = uncertain.isNotEmpty() || isUnknown(file) || hasUnknownImport || null in namedImports.values
		return create(members, isUncertain, uncertain)
	}

	/** [findExtensions]、[findExtensionProperties]、[literals] のどれかで見つけた [symbol] の関数か拡張プロパティを、[line] の行で使ったことを記録する。 */
	fun useFunctionOf(line: Int, symbol: ClassSymbol) {
		uses += ClassUse(line, symbol)
		if (symbol == file || symbol.shortName in namedImports) return
		val candidates = findCandidates(symbol.shortName)
		// ほかの候補の間違いのために、[symbol] がクラス名だけで使えるか決められないので、このファイルも実行できない。
		if (candidates.size > 1) uses += candidates.filter { it.hasUnknownAccess }.map { ClassUse(line, it) }
	}

	/** このファイルから使えるプロジェクトのクラスか。 */
	private val ClassSymbol.isInUsableProject: Boolean
		get() = !file.project.isShared || project.isShared

	/** このファイルから使えるアクセス修飾子が付いているか。 */
	private val ClassSymbol.isAccessible: Boolean
		get() = access == Access.PUBLIC || packageName == file.packageName

	/** [symbol] を、[line] の行で使ったことを記録する。使えないプロジェクトかパッケージのクラスなら、報告して null を返す。 */
	private fun use(line: Int, symbol: ClassSymbol): ClassSymbol? {
		if (!symbol.isInUsableProject) {
			report(line, ErrorKind.SHARED_USES_WORLD, symbol.name)
			return null
		}
		if (!symbol.isAccessible) {
			report(line, ErrorKind.INACCESSIBLE_CLASS, symbol.name)
			return null
		}
		uses += ClassUse(line, symbol)
		return symbol
	}

	/** 見つかった間違いを捨てたいときに使う、同じファイルの新しい [FileScope]。 */
	fun copy() = FileScope(table, script, file)

	/** すべてのクラスの親になるクラス。標準クラスに無ければ null。 */
	val objectClass: ClassSymbol?
		get() = table.objectClass

	/** すべての例外の親になるクラス。 */
	val exceptionClass: ClassSymbol
		get() = table.exceptionClass

	/** [line] の行で定義されたクラスの、書かれていない親として [objectClass] を使う。このファイルが [objectClass] なら null を返す。 */
	fun useObjectClass(line: Int): ClassSymbol? = objectClass?.takeIf { it != file }?.let { use(line, it) }

	/**
	 * [resolve] と同じようにクラスを使う。クラスの定義が無ければ報告し、定義に構文エラーがあって内容が分からないときも null を返す。
	 *
	 * 継承したメンバーがすべて分かるとは限らないクラスも返す。
	 */
	fun resolveDefinition(line: Int, name: String): ClassSymbol? {
		val symbol = resolve(line, name)
		if (symbol == null || symbol.isUnreadable) return null
		if (symbol.kind != ClassKind.NONE) return symbol
		report(line, ErrorKind.MISSING_CLASS_DEFINITION, name)
		return null
	}

	/** [resolveDefinition] と同じようにクラスを使う。継承したメンバーがすべて分かるとは限らないときも null を返す。 */
	fun resolveDefinedClass(line: Int, name: String): ClassSymbol? =
		resolveDefinition(line, name)?.takeUnless { it.hasUnknownInheritance }

	/** ソースに書かれた [reference] の型。使えない型なら、エラーを報告する。[reference] が null なら、報告済みとみなす。 */
	fun resolveType(reference: TypeReference?): Type {
		if (reference == null) return Type.UNKNOWN
		val builtIn = findBuiltInType(reference.name)
			?: return resolveDefinedClass(reference.line, reference.name)?.let { Type.Reference(it, reference.isNullable) } ?: Type.UNKNOWN
		if (!reference.isNullable) return builtIn
		report(reference.line, ErrorKind.NULLABLE_PRIMITIVE, reference.name)
		return Type.UNKNOWN
	}

	fun report(line: Int, kind: ErrorKind, vararg args: String) {
		errors += CompileError(script.source.path, line, kind, args.toList())
	}

	/** [check] が報告した間違いを、拡張プロパティ [property] の宣言に間違いがあれば除くものにする。中身は後で調べることがあるので、[findRemainingErrors] で除く。 */
	fun holdErrors(property: FieldSymbol, check: () -> Unit) {
		val start = errors.size
		check()
		for (index in start..<errors.size) heldErrors[index] = property
	}

	/** [holdErrors] で除くものを除いた [errors]。すべてのファイルの中身を調べた後に使う。 */
	fun findRemainingErrors(): List<CompileError> = errors.filterIndexed { index, _ -> heldErrors[index]?.hasInvalidDeclaration != true }
}

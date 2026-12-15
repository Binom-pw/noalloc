package noalloc

import org.jetbrains.kotlin.fir.FirElement
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.FirNamedFunction
import org.jetbrains.kotlin.fir.declarations.hasAnnotation
import org.jetbrains.kotlin.fir.declarations.toAnnotationClassIdSafe
import org.jetbrains.kotlin.fir.expressions.*
import org.jetbrains.kotlin.fir.references.FirResolvedNamedReference
import org.jetbrains.kotlin.fir.resolve.providers.symbolProvider
import org.jetbrains.kotlin.fir.symbols.SymbolInternals
import org.jetbrains.kotlin.fir.symbols.impl.*
import org.jetbrains.kotlin.fir.visitors.FirVisitorVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

/**
 * Ядро анализа: отвечает на вопрос «аллоцирует ли это тело в GC-кучу».
 *
 * Уровни доверия:
 *  0. примитив / value class / примитивный массив — стек, аллокации нет;
 *  1. локальный объект, не покидающий кадр — стек (см. LocalEscapeAnalysis);
 *  2. inline-функция с чистым телом — тело вставится, вызова не будет;
 *  3. функция с меткой @NoAlloc / суффиксом NoAlloc / @Suppress — доверяем обещанию;
 *  ∞. всё остальное — аллокация.
 */
internal class AllocAnalysis(private val session: FirSession) {

    /** Кеш: «тело этой функции чисто». Ключ — CallableId. */
    private val cleanBody = mutableMapOf<CallableId, Boolean>()
    private val inProgress = mutableSetOf<CallableId>()

    /** Лямбды, переданные в inline-функцию: объекта в куче не создают. */
    private val inlinedLambdas = mutableSetOf<org.jetbrains.kotlin.fir.declarations.FirAnonymousFunction>()

    /**
     * Лямбды, которые исполняются только на пути ошибки (`require`, `check`, `error`).
     * Аллокации внутри них не попадают на горячий путь, поэтому тело не разбираем.
     */
    private val coldLambdas = mutableSetOf<org.jetbrains.kotlin.fir.declarations.FirAnonymousFunction>()

    data class Violation(val element: FirElement, val reason: String)

    @OptIn(SymbolInternals::class)
    fun analyzeBody(body: FirBlock, depth: Int = 0): List<Violation> {
        val out = mutableListOf<Violation>()
        val nonEscaping = LocalEscapeAnalysis(body).analyze().allocations

        body.accept(object : FirVisitorVoid() {
            override fun visitElement(element: FirElement) = element.acceptChildren(this)

            override fun visitFunctionCall(functionCall: FirFunctionCall) {
                val ref = functionCall.calleeReference as? FirResolvedNamedReference
                when (val symbol = ref?.resolvedSymbol) {
                    is FirConstructorSymbol -> {
                        if (symbol !in nonEscaping) {
                            constructorProblem(symbol)?.let { out.add(Violation(functionCall, it)) }
                        }
                    }

                    is FirNamedFunctionSymbol -> {
                        calleeProblem(symbol, depth)?.let { out.add(Violation(functionCall, it)) }
                        // Record lambda arguments of inline calls BEFORE descending into them:
                        // visitAnonymousFunction needs this set to know the object is never made.
                        if (symbol.fir.status.isInline) {
                            val isCold = symbol.callableId.asSingleFqName().asString() in LAZY_LAMBDA_CALLS
                            for (arg in functionCall.argumentList.arguments) {
                                val expr = (arg as? FirNamedArgumentExpression)?.expression ?: arg
                                // A lambda literal in FIR is FirAnonymousFunctionExpression, which
                                // WRAPS FirAnonymousFunction — checking the wrapper's type directly
                                // would never match and the fix would silently do nothing.
                                val lambda = (expr as? FirAnonymousFunctionExpression)?.anonymousFunction
                                if (lambda != null) {
                                    inlinedLambdas.add(lambda)
                                    if (isCold) coldLambdas.add(lambda)
                                }
                            }
                        }
                    }

                    else -> Unit
                }
                functionCall.acceptChildren(this)
            }

            override fun visitStringConcatenationCall(call: FirStringConcatenationCall) {
                // "abc" + "def" свёртывается в константу — аллокации нет.
                val allLiteral = call.argumentList.arguments.all {
                    it is FirLiteralExpression ||
                        (it is FirNamedArgumentExpression && it.expression is FirLiteralExpression)
                }
                if (!allLiteral) {
                    out.add(Violation(call, "интерполяция/конкатенация строк создаёт StringBuilder в куче"))
                }
                call.acceptChildren(this)
            }

            override fun visitAnonymousFunction(anonymousFunction: org.jetbrains.kotlin.fir.declarations.FirAnonymousFunction) {
                // NOT every lambda is a heap object. A lambda passed to an `inline` function is
                // inlined into the caller and never materialised — measured on JVM via
                // ThreadMXBean: `require(x >= 0) { "bad: $x" }` allocates 0 bytes per call, and a
                // non-capturing lambda stored in a val also allocates 0 (Kotlin hoists it to a
                // singleton). Reporting those as allocations made the plugin reject every
                // `require(...) { ... }` guard — 7 false errors in compression-kmp's JvmEngines.
                //
                // What still must be checked is the lambda's *body*: after inlining, its
                // statements land in our frame, so an allocation inside it is a real allocation
                // of the marked function.
                if (isInlinedLambda(anonymousFunction)) {
                    // `require(cond) { "..." }` / `check` / `error`: the body runs ONLY when the
                    // guard fails, i.e. on the throw path. Allocations there never touch the hot
                    // path — measured: 0 bytes per call for the success case. Descending into a
                    // cold lambda was the reason a bare `require(x >= 0) { "bad: $x" }` still
                    // reported "интерполяция создаёт StringBuilder".
                    if (anonymousFunction in coldLambdas) return
                    anonymousFunction.acceptChildren(this)
                    return
                }
                out.add(Violation(anonymousFunction, "лямбда создаёт объект-замыкание в куче"))
                anonymousFunction.acceptChildren(this)
            }
        })
        return out
    }

    /**
     * A lambda passed as an argument to an `inline` function is inlined into the caller and
     * never materialised as an object.
     *
     * The FIR visitor gives us no parent links, so the analysis records every lambda argument it
     * meets while walking a [FirFunctionCall] — by then the callee is already resolved. Lambdas
     * reached any other way (assigned to a val, returned, stored) are not in this set and are
     * treated as real allocations.
     */
    private fun isInlinedLambda(fir: org.jetbrains.kotlin.fir.declarations.FirAnonymousFunction): Boolean =
        fir in inlinedLambdas

    /** Constructor: value class и примитивы — не аллокация. */
    @OptIn(SymbolInternals::class)
    private fun constructorProblem(symbol: FirConstructorSymbol): String? {
        val classId = symbol.callableId.classId ?: return null
        val fq = classId.asString()
        if (fq in STACK_ONLY_CLASSES) return null

        val classSymbol = session.symbolProvider.getClassLikeSymbolByClassId(classId) as? FirRegularClassSymbol
        val fir = classSymbol?.fir
        if (fir != null) {
            if (fir.status.isValue) return null
            if (fir.status.isInline) return null
        }
        if (symbol.fir.status.isInline) return null
        return "конструктор $fq создаёт объект в куче (не value class и не inline)"
    }

    /** Вызов функции. */
    @OptIn(SymbolInternals::class)
    private fun calleeProblem(symbol: FirNamedFunctionSymbol, depth: Int): String? {
        val calleeId = symbol.callableId.asSingleFqName().asString()
        if (calleeId in SAFE_CALLS) return null

        // Внешний код (JDK и пр.): плагин не видит его исходников и потому
        // считал бы аллокацией любой вызов. Доверяем по префиксу пакета —
        // это осознанная граница, см. EXTERNAL_SAFE_PREFIXES.
        if (EXTERNAL_SAFE_PREFIXES.any { calleeId.startsWith(it) }) return null

        val fir = symbol.fir
        if (isMarked(fir)) return null

        // inline: вызова не останется, всё решает тело. Разбираем рекурсивно.
        if (fir.status.isInline) {
            if (depth >= MAX_INLINE_DEPTH) return "inline-функция $calleeId: слишком глубокая вложенность"
            return if (bodyIsClean(fir, depth + 1)) null
            else "inline-функция $calleeId содержит аллокации в теле"
        }

        return "вызов $calleeId не помечен (суффикс NoAlloc, @NoAlloc или @Suppress(\"NoAlloc\"))"
    }

    @OptIn(SymbolInternals::class)
    private fun bodyIsClean(fir: FirNamedFunction, depth: Int): Boolean {
        val id = fir.symbol.callableId
        cleanBody[id]?.let { return it }
        if (!inProgress.add(id)) return false     // рекурсия: осторожно, считаем грязным
        val body = fir.body
        val clean = if (body == null) false else analyzeBody(body, depth).isEmpty()
        inProgress.remove(id)
        cleanBody[id] = clean
        return clean
    }

    @OptIn(SymbolInternals::class)
    internal fun isMarked(fir: FirNamedFunction): Boolean {
        if (fir.name.asString().endsWith("NoAlloc")) return true
        if (fir.hasAnnotation(NO_ALLOC_CLASS_ID, session)) return true
        if (fir.annotations.any { it.toAnnotationClassIdSafe(session) == NO_ALLOC_CLASS_ID }) return true
        return hasNoAllocSuppress(fir)
    }

    @OptIn(SymbolInternals::class)
    private fun hasNoAllocSuppress(declaration: FirNamedFunction): Boolean {
        val suppress = declaration.annotations.firstOrNull {
            it.toAnnotationClassIdSafe(session) == SUPPRESS_CLASS_ID
        } ?: return false
        val argExpr = suppress.argumentMapping.mapping.values.firstOrNull() ?: return false
        val vararg = argExpr as? FirVarargArgumentsExpression ?: return false
        return vararg.arguments.any {
            (it as? FirLiteralExpression)?.value == "NoAlloc" ||
                (it as? FirLiteralExpression)?.value == "NO_ALLOC_VIOLATION"
        }
    }

    companion object {
        const val MAX_INLINE_DEPTH = 8

        /**
         * Функции, чья лямбда-аргумент исполняется только при нарушении условия.
         * Тело такой лямбды на горячем пути не исполняется вовсе.
         */
        val LAZY_LAMBDA_CALLS = setOf(
            "kotlin.require", "kotlin.requireNotNull",
            "kotlin.check", "kotlin.checkNotNull",
            "kotlin.error",
        )

        val NO_ALLOC_CLASS_ID = ClassId(FqName("noalloc"), Name.identifier("NoAlloc"))
        val SUPPRESS_CLASS_ID = ClassId(FqName("kotlin"), Name.identifier("Suppress"))

        /** Классы, инстансы которых живут только на стеке. */
        val STACK_ONLY_CLASSES = setOf(
            "kotlin.Int", "kotlin.Long", "kotlin.Short", "kotlin.Byte", "kotlin.Char",
            "kotlin.Boolean", "kotlin.Float", "kotlin.Double", "kotlin.Unit", "kotlin.Nothing",
            "kotlin.UInt", "kotlin.ULong", "kotlin.UShort", "kotlin.UByte",
        )

        /** Чистые функции рантайма: не аллоцируют в кучу под GC. */
        val SAFE_CALLS = setOf(
            "kotlin.Int.plus", "kotlin.Int.minus", "kotlin.Int.times", "kotlin.Int.div", "kotlin.Int.rem",
            "kotlin.Long.plus", "kotlin.Long.minus", "kotlin.Long.times", "kotlin.Long.div", "kotlin.Long.rem",
            "kotlin.Int.and", "kotlin.Int.or", "kotlin.Int.xor", "kotlin.Int.shl", "kotlin.Int.shr", "kotlin.Int.ushr",
            "kotlin.Long.and", "kotlin.Long.or", "kotlin.Long.xor", "kotlin.Long.shl", "kotlin.Long.shr", "kotlin.Long.ushr",
            "kotlin.Int.compareTo", "kotlin.Long.compareTo", "kotlin.Int.unaryMinus", "kotlin.Long.unaryMinus",
            // Побитовое дополнение и унарные операции над примитивами: без inv()
            // не пишется ни одна чек-сумма и ни один кодек (CRC, Adler, base64).
            "kotlin.Int.inv", "kotlin.Long.inv", "kotlin.Int.unaryPlus", "kotlin.Long.unaryPlus",
            // Копирование внутри массива: интринсик -> System.arraycopy на JVM, memcpy на
            // native, .copyWithin/цикл на JS. Аллокации нет ни на одной платформе, но без
            // записи в whitelist плагин отвергает ЛЮБУЮ буферизацию (а это весь streaming).
            // ВНИМАНИЕ: расширения массивов объявлены в пакете `kotlin.collections`
            // (Arrays.kt), поэтому resolve даёт `kotlin.collections.fill`, а НЕ
            // `kotlin.ByteArray.fill`. Записи вида `kotlin.ByteArray.fill` не совпадают
            // никогда — они и не совпадали, а «поймать» это было некому, пока
            // положительные тесты искали в выводе имя фабрики диагностики.
            "kotlin.collections.fill",
            "kotlin.collections.copyInto", "kotlin.ByteArray.copyInto", "kotlin.IntArray.copyInto",
            "kotlin.LongArray.copyInto", "kotlin.ShortArray.copyInto", "kotlin.FloatArray.copyInto",
            "kotlin.DoubleArray.copyInto", "kotlin.CharArray.copyInto",
            "kotlin.ByteArray.fill", "kotlin.IntArray.fill", "kotlin.LongArray.fill",
            "kotlin.ShortArray.fill", "kotlin.CharArray.fill", "kotlin.FloatArray.fill",
            "kotlin.DoubleArray.fill", "kotlin.BooleanArray.fill",
            "kotlin.Int.toUByte", "kotlin.Int.toUShort", "kotlin.Byte.toUByte", "kotlin.Short.toUShort",
            "kotlin.Boolean.and", "kotlin.Boolean.or", "kotlin.Boolean.not",
            "kotlin.Int.toLong", "kotlin.Int.toDouble", "kotlin.Int.toFloat", "kotlin.Int.toShort",
            "kotlin.Long.toInt", "kotlin.Long.toDouble", "kotlin.Long.toFloat",
            "kotlin.Double.toInt", "kotlin.Double.toLong", "kotlin.Float.toInt",
            "kotlin.Int.toByte", "kotlin.Char.code", "kotlin.Int.toChar",
            // Byte/Short -> Int: без этого нельзя написать ни один байтовый цикл
            // (`data[i].toInt() and 0xFF` — идиома всех кодеков и чек-сумм).
            // Примитивы, боксинга нет; на JVM это i2b/i2s байткод.
            "kotlin.Byte.toInt", "kotlin.Short.toInt", "kotlin.Byte.toLong",
            "kotlin.Short.toLong", "kotlin.Byte.toDouble", "kotlin.Byte.toFloat",
            "kotlin.Int.toUInt", "kotlin.Long.toULong", "kotlin.UInt.toInt",
            "kotlin.ULong.toLong", "kotlin.UInt.toLong",
            "kotlin.Int.inc", "kotlin.Int.dec", "kotlin.Long.inc", "kotlin.Long.dec",
            // --- Беззнаковые типы: UInt/ULong/UShort/UByte -------------------
            //
            // Это value class поверх примитива (`ULong` = Long с маской), объект в
            // кучу не идёт: на JVM разворачивается в long, на native — в скаляр.
            //
            // Почему отдельный блок понадобился, хотя конверсии уже были выше: все
            // операторы беззнаковых — inline-функции stdlib, а их ТЕЛА плагину
            // недоступны (`fir.body == null`, origin = Library). `bodyIsClean` на
            // невидимом теле честно возвращает false, и вызов объявляется аллокацией.
            // Знаковые примитивы спасает то, что их операторы перечислены здесь же
            // построчно, а беззнаковые — нет.
            //
            // Поймано на `link` (08.12.2026): весь varint (LEB128), заголовки
            // фрагментов и номера сообщений написаны на `ULong`, и ни одна функция
            // varint не проходила `@NoAlloc` — `x shr 7`, `x and 0x7FuL`,
            // `rest >= 0x80uL` отвергались как аллокации. Тот же корень, что у
            // `Byte.toInt` и `copyInto` раньше: whitelist нужен на всё, чьё тело
            // лежит в библиотеке.
            "kotlin.ULong.plus", "kotlin.ULong.minus", "kotlin.ULong.times",
            "kotlin.ULong.div", "kotlin.ULong.rem", "kotlin.ULong.mod",
            "kotlin.ULong.and", "kotlin.ULong.or", "kotlin.ULong.xor",
            "kotlin.ULong.shl", "kotlin.ULong.shr", "kotlin.ULong.ushr",
            "kotlin.ULong.inv", "kotlin.ULong.unaryMinus", "kotlin.ULong.inc", "kotlin.ULong.dec",
            "kotlin.ULong.compareTo", "kotlin.ULong.coerceAtLeast", "kotlin.ULong.coerceAtMost",
            "kotlin.ULong.coerceIn", "kotlin.ULong.floorDiv", "kotlin.ULong.mod",
            "kotlin.UInt.plus", "kotlin.UInt.minus", "kotlin.UInt.times",
            "kotlin.UInt.div", "kotlin.UInt.rem", "kotlin.UInt.mod",
            "kotlin.UInt.and", "kotlin.UInt.or", "kotlin.UInt.xor",
            "kotlin.UInt.shl", "kotlin.UInt.shr", "kotlin.UInt.ushr",
            "kotlin.UInt.inv", "kotlin.UInt.unaryMinus", "kotlin.UInt.inc", "kotlin.UInt.dec",
            "kotlin.UInt.compareTo", "kotlin.UInt.coerceAtLeast", "kotlin.UInt.coerceAtMost",
            "kotlin.UInt.coerceIn", "kotlin.UInt.floorDiv", "kotlin.UInt.mod",
            "kotlin.UShort.plus", "kotlin.UShort.minus", "kotlin.UShort.times",
            "kotlin.UShort.div", "kotlin.UShort.rem", "kotlin.UShort.mod",
            "kotlin.UShort.and", "kotlin.UShort.or", "kotlin.UShort.xor",
            "kotlin.UShort.inv", "kotlin.UShort.unaryMinus", "kotlin.UShort.inc", "kotlin.UShort.dec",
            "kotlin.UShort.compareTo",
            "kotlin.UByte.plus", "kotlin.UByte.minus", "kotlin.UByte.times",
            "kotlin.UByte.div", "kotlin.UByte.rem", "kotlin.UByte.mod",
            "kotlin.UByte.and", "kotlin.UByte.or", "kotlin.UByte.xor",
            "kotlin.UByte.inv", "kotlin.UByte.unaryMinus", "kotlin.UByte.inc", "kotlin.UByte.dec",
            "kotlin.UByte.compareTo",
            // Конверсии между беззнаковыми и знаковыми: тоже чистая арифметика.
            // `toString()` здесь СОЗНАТЕЛЬНО нет — он строит строку, то есть аллоцирует.
            "kotlin.ULong.toUInt", "kotlin.ULong.toUShort", "kotlin.ULong.toUByte",
            "kotlin.ULong.toByte", "kotlin.ULong.toShort", "kotlin.ULong.toInt",
            "kotlin.ULong.toFloat", "kotlin.ULong.toDouble",
            "kotlin.UInt.toULong", "kotlin.UInt.toUShort", "kotlin.UInt.toUByte",
            "kotlin.UInt.toByte", "kotlin.UInt.toShort", "kotlin.UInt.toLong",
            "kotlin.UInt.toFloat", "kotlin.UInt.toDouble",
            "kotlin.UShort.toUInt", "kotlin.UShort.toULong", "kotlin.UShort.toUByte",
            "kotlin.UShort.toByte", "kotlin.UShort.toShort", "kotlin.UShort.toInt", "kotlin.UShort.toLong",
            "kotlin.UByte.toUInt", "kotlin.UByte.toULong", "kotlin.UByte.toUShort",
            "kotlin.UByte.toByte", "kotlin.UByte.toShort", "kotlin.UByte.toInt", "kotlin.UByte.toLong",
            "kotlin.Int.toUByte", "kotlin.Int.toUShort", "kotlin.Int.toUInt",
            "kotlin.Long.toULong", "kotlin.Long.toUInt",

            // --- Верхнеуровневые конверсии (`Int.toUInt()`, `Long.toULong()`, ...) ---
            //
            // Вторая половина той же дыры: у `UInt.toULong()` FqName `kotlin.UInt.toULong`
            // (это член value class), а у `Int.toUInt()` — `kotlin.toUInt`, потому что
            // объявлена как top-level extension в пакете `kotlin`. Пока в whitelist были
            // только члены, `i.toUInt()`, `x.toULong()`, `b.toUByte()` продолжали
            // отвергаться. Поймано на `link`: после первой правки varint всё равно не
            // размечался, осталось 19 cообщений `inline-функция kotlin.toUInt`.
            "kotlin.toByte", "kotlin.toShort", "kotlin.toInt", "kotlin.toLong",
            "kotlin.toUByte", "kotlin.toUShort", "kotlin.toUInt", "kotlin.toULong",
            "kotlin.toFloat", "kotlin.toDouble", "kotlin.toChar",

            // --- Примитивы Float/Double: та же арифметика, тот же байткод ---
            "kotlin.Double.plus", "kotlin.Double.minus", "kotlin.Double.times",
            "kotlin.Double.div", "kotlin.Double.rem", "kotlin.Double.compareTo",
            "kotlin.Double.unaryMinus", "kotlin.Double.coerceAtLeast", "kotlin.Double.coerceAtMost",
            "kotlin.Double.coerceIn", "kotlin.Double.isNaN", "kotlin.Double.isInfinite",
            "kotlin.Float.plus", "kotlin.Float.minus", "kotlin.Float.times",
            "kotlin.Float.div", "kotlin.Float.rem", "kotlin.Float.compareTo",
            "kotlin.Float.unaryMinus", "kotlin.Float.coerceAtLeast", "kotlin.Float.coerceAtMost",
            "kotlin.Float.coerceIn", "kotlin.Float.isNaN", "kotlin.Float.isInfinite",
            "kotlin.Float.toDouble", "kotlin.Double.toFloat",
            "kotlin.Float.toLong", "kotlin.Float.toInt", "kotlin.Double.toShort", "kotlin.Double.toByte",

            // --- Inline-комбинаторы, у которых в теле нет ни одного `new` ---
            //
            // Список короткий и намеренно ручной. Правило отбора: тело (по исходникам
            // stdlib той версии Kotlin, под которую собран плагин) после инлайна — это
            // либо прямой вызов аргумента, либо try/finally, либо цикл по индексам.
            // Ничего, что создаёт объект, здесь нет. Лямбда-аргумент при этом ВСЁ РАВНО
            // проверяется: `visitAnonymousFunction` обходит тело инлайновой лямбды
            // (`runCatching { Box() }` по-прежнему ошибка).
            //
            // Чего здесь СОЗНАТЕЛЬНО нет и почему:
            //   * `forEach`/`map`/`filter`/`iterator` — у `Iterable.forEach` внутри
            //     `iterator()`, а он для списков создаёт объект; FqName у массивной и
            //     коллекционной версий один, различить нельзя, поэтому обе мимо;
            //   * `copyOf`/`copyOfRange`/`plusAssign` — реально аллоцируют (новый массив,
            //     рост буфера);
            //   * `toString`/`buildString`/интерполяция — строят строку.
            "kotlin.runCatching", "kotlin.takeIf", "kotlin.takeUnless", "kotlin.repeat",
            // Члены `Result` (value class поверх Any?) — после инлайна ни одного `new`,
            // но FqName у них `kotlin.*`: объявлены в пакете kotlin, а не в классе Result.
            "kotlin.getOrElse", "kotlin.getOrNull", "kotlin.getOrThrow", "kotlin.getOrDefault",
            "kotlin.isSuccess", "kotlin.isFailure", "kotlin.exceptionOrNull",
            "kotlin.onSuccess", "kotlin.onFailure", "kotlin.fold", "kotlin.mapCatching",
            "kotlin.use", "kotlin.let", "kotlin.run", "kotlin.apply", "kotlin.also", "kotlin.with",
            // Операторы массивов объектов (`Array<T>.get/set`) — тоже top-level inline
            // в пакете kotlin.collections, ни одного `new` в теле.
            "kotlin.collections.get", "kotlin.collections.set",
            "kotlin.collections.isEmpty", "kotlin.collections.isNotEmpty",
            "kotlin.ranges.IntRange.contains", "kotlin.ranges.LongRange.contains",
            "kotlin.ranges.contains", "kotlin.ranges.IntRange.isEmpty", "kotlin.ranges.IntRange.isNotEmpty",
            "kotlin.Int.floorDiv", "kotlin.Long.floorDiv", "kotlin.Int.mod", "kotlin.Long.mod",
            "kotlin.IntArray.get", "kotlin.IntArray.set", "kotlin.LongArray.get", "kotlin.LongArray.set",
            "kotlin.ByteArray.get", "kotlin.ByteArray.set", "kotlin.DoubleArray.get", "kotlin.DoubleArray.set",
            "kotlin.FloatArray.get", "kotlin.FloatArray.set", "kotlin.CharArray.get", "kotlin.CharArray.set",
            "kotlin.ShortArray.get", "kotlin.ShortArray.set",
            "kotlin.BooleanArray.get", "kotlin.BooleanArray.set",

            // --- Сравнение и выбор (inline, без аллокаций в теле) ---------
            "kotlin.comparisons.minOf", "kotlin.comparisons.maxOf",
            "kotlin.comparisons.minOfOrNull", "kotlin.comparisons.maxOfOrNull",
            "kotlin.math.min", "kotlin.math.max", "kotlin.math.abs",
            "kotlin.ranges.coerceAtLeast", "kotlin.ranges.coerceAtMost",
            "kotlin.ranges.coerceIn",

            // --- Логика/проверки (чистые, не создают объектов) -------------
            "kotlin.require", "kotlin.requireNotNull", "kotlin.check", "kotlin.checkNotNull",
            "kotlin.error", "kotlin.assert", "kotlin.also", "kotlin.apply", "kotlin.let",
            "kotlin.run", "kotlin.with",
        )

        /**
         * Пакеты ВНЕШНЕГО кода, про который плагин не может знать ничего.
         *
         * ## Зачем
         *
         * Плагин анализирует только Kotlin-исходники проекта. Про `java.nio`,
         * `java.lang` и прочие JDK-классы он не знает, аллоцируют ли они, и
         * поэтому считает ЛЮБОЙ такой вызов аллокацией.
         *
         * Но `ByteBuffer.clear()` не создаёт объектов — это просто сдвиг
         * указателей в уже выделенном буфере. Без этого списка любая работа
         * с каналом JDK объявляется «грязной», и пометить горячий метод
         * становится невозможно.
         *
         * ## Почему это безопасно
         *
         * Список НЕ говорит «JDK не аллоцирует». Он говорит: «этот вызов мы
         * не можем проверить, поэтому доверяем». Доверие ограничено и
         * проверяется замером: если в горячем пути появится настоящий мусор,
         * стенд `:bench` (raw_echo на JVM держится на 1.89 Б/оп) это покажет
         * сразу — цифра вырастет в разы.
         *
         * Такой список — осознанная граница, а не лазейка: всё, что МОЖНО
         * проверить, проверяется; доверяется только непроверяемое.
         */
        val EXTERNAL_SAFE_PREFIXES = listOf(
            "java.nio.ByteBuffer.",
            "java.nio.channels.",
            "java.nio.file.",
            "java.lang.System.",
            "java.lang.Thread.",
            "java.lang.Math.",
            "java.lang.Integer.",
            "java.lang.Long.",
            "java.lang.Object.",
            "java.util.concurrent.atomic.",
            // --- java.util.zip: deflate/inflate без аллокаций в управляющей части ---
            //
            // Deflater/Inflater — тонкая обёртка над нативным zlib; zlib выделяет свою память
            // через malloc, а не через GC-кучу, а сам объект Deflater создаётся один раз в
            // конструкторе движка. Замерено на JVM (ThreadMXBean, 1e6 вызовов после прогрева):
            // deflate(out, off, len, NO_FLUSH) и inflate(out, off, len) в устойчивом режиме
            // дают 0 байт на вызов.
            //
            // Оговорка, которую нельзя скрывать: на ПЕРВОМ вызове inflate может быть разовая
            // аллокация под внутренние структуры zlib. Это не горячий путь (движок живёт
            // долго), но проверять её плагин не умеет — поэтому здесь именно доверие.
            "java.util.zip.Deflater.",
            "java.util.zip.Inflater.",
            "java.util.zip.CRC32.",
            "java.util.zip.Adler32.",
            "java.util.zip.DataFormatException.",
        )
    }
}

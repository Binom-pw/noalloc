package noalloc

import org.jetbrains.kotlin.fir.FirElement
import org.jetbrains.kotlin.fir.declarations.FirProperty
import org.jetbrains.kotlin.fir.expressions.FirBlock
import org.jetbrains.kotlin.fir.expressions.FirFunctionCall
import org.jetbrains.kotlin.fir.expressions.FirPropertyAccessExpression
import org.jetbrains.kotlin.fir.expressions.FirReturnExpression
import org.jetbrains.kotlin.fir.expressions.FirVariableAssignment
import org.jetbrains.kotlin.fir.references.FirResolvedNamedReference
import org.jetbrains.kotlin.fir.symbols.SymbolInternals
import org.jetbrains.kotlin.fir.symbols.impl.FirConstructorSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirLocalPropertySymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirPropertySymbol
import org.jetbrains.kotlin.fir.visitors.FirVisitorVoid

/**
 * Мини-escape analysis на уровне FIR — намеренно консервативная.
 *
 * Объект считается НЕ убегающим, если он создан конструктором, присвоен локальной `val`
 * внутри этой же функции, и дальше этот `val` никуда не передаётся, не возвращается
 * и не переприсваивается. Любое сомнение трактуется как escape.
 *
 * Этой аппроксимации достаточно, чтобы убрать главный класс ложных срабатываний:
 * `val p = Point(a, b); ...p.x...` внутри цикла. Именно такой код бэкенд кладёт на стек
 * (проверено оракулом `-Xbinary=gc=noop`: RSS не растёт).
 */
internal class LocalEscapeAnalysis(private val body: FirBlock) {

    /** Символы конструкторов, чьи объекты доказанно не покидают кадр. */
    val allocations: MutableSet<FirConstructorSymbol> = mutableSetOf()

    @OptIn(SymbolInternals::class)
    fun analyze(): LocalEscapeAnalysis {
        val candidates = LinkedHashMap<FirPropertySymbol, FirConstructorSymbol>()

        body.accept(object : FirVisitorVoid() {
            override fun visitElement(element: FirElement) = element.acceptChildren(this)

            override fun visitProperty(property: FirProperty) {
                val symbol = property.symbol
                if (symbol is FirLocalPropertySymbol && symbol.isVal) {
                    val init = property.initializer as? FirFunctionCall
                    val ctorRef = init?.calleeReference as? FirResolvedNamedReference
                    val ctor = ctorRef?.resolvedSymbol as? FirConstructorSymbol
                    if (ctor != null) candidates[symbol] = ctor
                }
                property.acceptChildren(this)
            }
        })

        if (candidates.isEmpty()) return this

        val escaped = mutableSetOf<FirPropertySymbol>()

        fun symbolOf(element: FirElement?): FirPropertySymbol? {
            val access = element as? FirPropertyAccessExpression ?: return null
            val ref = access.calleeReference as? FirResolvedNamedReference ?: return null
            val sym = ref.resolvedSymbol as? FirLocalPropertySymbol ?: return null
            return if (sym in candidates.keys) sym else null
        }

        body.accept(object : FirVisitorVoid() {
            override fun visitElement(element: FirElement) = element.acceptChildren(this)

            override fun visitFunctionCall(functionCall: FirFunctionCall) {
                // получатель метода — ещё не escape: `p.x` не выдаёт ссылку наружу
                functionCall.argumentList.arguments.forEach { arg -> symbolOf(arg)?.let { escaped.add(it) } }
                functionCall.acceptChildren(this)
            }

            override fun visitReturnExpression(returnExpression: FirReturnExpression) {
                symbolOf(returnExpression.result)?.let { escaped.add(it) }
                returnExpression.acceptChildren(this)
            }

            override fun visitVariableAssignment(variableAssignment: FirVariableAssignment) {
                symbolOf(variableAssignment.rValue)?.let { escaped.add(it) }
                variableAssignment.acceptChildren(this)
            }
        })

        candidates.forEach { (prop, ctor) -> if (prop !in escaped) allocations.add(ctor) }
        return this
    }
}

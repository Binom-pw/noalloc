package noalloc

import org.jetbrains.kotlin.diagnostics.AbstractSourceElementPositioningStrategy
import org.jetbrains.kotlin.diagnostics.DiagnosticReporter
import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactory1
import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactoryToRendererMap
import org.jetbrains.kotlin.diagnostics.KtDiagnosticsContainer
import org.jetbrains.kotlin.diagnostics.Severity
import org.jetbrains.kotlin.diagnostics.SourceElementPositioningStrategies
import org.jetbrains.kotlin.diagnostics.rendering.BaseDiagnosticRendererFactory
import org.jetbrains.kotlin.diagnostics.rendering.CommonRenderers
import org.jetbrains.kotlin.diagnostics.reportOn
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.analysis.checkers.declaration.DeclarationCheckers
import org.jetbrains.kotlin.fir.analysis.checkers.declaration.FirDeclarationChecker
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.declarations.FirNamedFunction
import org.jetbrains.kotlin.fir.symbols.SymbolInternals

object Errors : KtDiagnosticsContainer() {

    val ALLOCATION_IN_NOALLOC_FUNCTION: KtDiagnosticFactory1<String> = KtDiagnosticFactory1(
        "NO_ALLOC_VIOLATION",
        Severity.ERROR,
        SourceElementPositioningStrategies.DEFAULT as AbstractSourceElementPositioningStrategy,
        Any::class,
        Renderer
    )

    override fun getRendererFactory(): BaseDiagnosticRendererFactory = Renderer

    object Renderer : BaseDiagnosticRendererFactory() {
        override val MAP: KtDiagnosticFactoryToRendererMap by KtDiagnosticFactoryToRendererMap("NoAlloc") { map ->
            map.put(Errors.ALLOCATION_IN_NOALLOC_FUNCTION, "{0}", CommonRenderers.STRING)
        }
    }
}

/**
 * Проверяет обещание «нет аллокаций в кучу» для функций, помеченных одним из способов:
 *  1. суффикс имени `NoAlloc` — вообще без зависимостей;
 *  2. `@Suppress("NoAlloc")` — штатная аннотация stdlib;
 *  3. аннотация `noalloc.NoAlloc` — исторический способ (артефакт noalloc-api
 *     удалён в 0.1.0; детекция по ClassId оставлена для совместимости).
 */
class NoAllocChecker(session: FirSession) :
    FirDeclarationChecker<FirNamedFunction>(MppCheckerKind.Common) {

    private val analysis = AllocAnalysis(session)

    context(context: CheckerContext, reporter: DiagnosticReporter)
    @OptIn(SymbolInternals::class)
    override fun check(declaration: FirNamedFunction) {
        val session = context.session
        val analysis = AllocAnalysis(session)
        if (!analysis.isMarked(declaration)) return
        val body = declaration.body ?: return

        for (violation in analysis.analyzeBody(body)) {
            reporter.reportOn(
                violation.element.source,
                Errors.ALLOCATION_IN_NOALLOC_FUNCTION,
                violation.reason,
                context
            )
        }
    }
}

class NoAllocCheckersExtension(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val declarationCheckers: DeclarationCheckers = object : DeclarationCheckers() {
        override val namedFunctionCheckers: Set<FirDeclarationChecker<FirNamedFunction>> =
            setOf(NoAllocChecker(session))
    }
}

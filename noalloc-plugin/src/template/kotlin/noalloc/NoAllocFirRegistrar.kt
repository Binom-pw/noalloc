package noalloc

import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.KotlinCompilerVersion
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrar
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrarAdapter

/**
 * Версия компилятора, под которую собран плагин.
 *
 * Плагин работает через FIR-API, который **не является стабильным**: JetBrains меняет
 * внутренние сигнатуры между минорными версиями. На 2.4.0 и 2.4.10 плагин грузится без
 * ошибки, но `FirAdditionalCheckersExtension` не вызывается — то есть проверки **молча
 * не работают** (exit 0, ноль диагностик). Худший из возможных режимов отказа: сборка
 * зелёная, гарантии нет.
 *
 * Поэтому плагин сам проверяет версию компилятора и предупреждает; см. [NoAllocVersionGuard].
 */
internal object NoAllocBuildInfo {
    /**
     * Версия Kotlin, против которой собран и протестирован плагин.
     *
     * Значение НЕ пишется здесь руками: оно подставляется при сборке из
     * свойства `-PkotlinVersion=X.Y.Z` (см. `noalloc-plugin/build.gradle.kts`,
     * задача `generateBuildInfo`). Так «под что собран» и «что заявил»
     * физически не могут разойтись — их задаёт одно и то же значение.
     */
    const val BUILT_FOR: String = "__NOALLOC_KOTLIN_VERSION__"

    /**
     * Минимальная версия компилятора, на которой FIR-API совместим с плагином.
     * Заполняется тем же значением, что и [BUILT_FOR]: плагин проверяется только
     * на той версии, под которую собран.
     */
    const val MIN_SUPPORTED: String = "__NOALLOC_KOTLIN_VERSION__"
}

@OptIn(ExperimentalCompilerApi::class)
class NoAllocPluginRegistrar : CompilerPluginRegistrar() {
    override val pluginId: String = "noalloc"
    override val supportsK2: Boolean = true

    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        NoAllocVersionGuard.warnIfMismatch(configuration)
        FirExtensionRegistrarAdapter.registerExtension(NoAllocFirRegistrar())
    }
}

class NoAllocFirRegistrar : FirExtensionRegistrar() {
    override fun ExtensionRegistrarContext.configurePlugin() {
        +::NoAllocCheckersExtension
    }
}

/**
 * Проверка версии компилятора.
 *
 * Молчаливый отказ недопустим: если плагин загрузился, но чекеры не вызываются,
 * пользователь считает, что гарантия есть. Поэтому при несовпадении пишем громкое
 * предупреждение в stderr компилятора.
 */
internal object NoAllocVersionGuard {

    /**
     * Компилятор грузит плагин в нескольких classloader'ах, поэтому обычный флаг в объекте
     * не помогает — дедуп держим в системном свойстве.
     */
    private const val WARNED_PROP = "noalloc.version.warned"

    fun warnIfMismatch(configuration: CompilerConfiguration) {
        if (System.getProperty(WARNED_PROP) != null) return
        val actual = KotlinCompilerVersion.getVersion() ?: return
        if (isSupported(actual)) return
        System.setProperty(WARNED_PROP, actual)

        val msg = buildString {
            append("noalloc: ВНИМАНИЕ — плагин собран под Kotlin ")
            append(NoAllocBuildInfo.BUILT_FOR)
            append(", а компилятор — ")
            append(actual)
            append(". FIR-API нестабилен: проверки @NoAlloc могут НЕ ВЫПОЛНЯТЬСЯ.")
            append(" Сборка пройдёт зелёной, но гарантии не будет.")
            append(" Используйте компилятор ")
            append(NoAllocBuildInfo.BUILT_FOR)
            append(" либо пересоберите плагин под свою версию.")
        }
        System.err.println(msg)
    }

    /** Сравнение версий вида 2.4.21 / 2.4.21-RC / 2.4.21-Beta1. */
    fun isSupported(actual: String): Boolean {
        val a = parse(actual) ?: return true      // не смогли разобрать — не мешаем
        val min = parse(NoAllocBuildInfo.MIN_SUPPORTED) ?: return true
        val built = parse(NoAllocBuildInfo.BUILT_FOR) ?: return true

        // Точное совпадение с целевой — безусловно ок.
        if (a == built) return true

        // Младше минимальной — отказ гарантирован (проверено на 2.4.0/2.4.10).
        if (a < min) return false

        // Между min и built — пусть работает, но это непроверенная зона.
        return a <= built
    }

    private fun parse(v: String): IntArray? {
        val core = v.substringBefore('-').substringBefore('+').trim()
        val parts = core.split('.').map { it.toIntOrNull() ?: return null }
        if (parts.size < 2) return null
        return IntArray(3) { i -> parts.getOrElse(i) { 0 } }
    }

    private operator fun IntArray.compareTo(other: IntArray): Int {
        for (i in 0 until maxOf(size, other.size)) {
            val d = getOrElse(i) { 0 } - other.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }
}

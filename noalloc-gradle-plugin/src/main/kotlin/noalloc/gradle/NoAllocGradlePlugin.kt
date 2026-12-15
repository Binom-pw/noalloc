package noalloc.gradle

import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.jetbrains.kotlin.gradle.plugin.KotlinBasePlugin
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilerPluginSupportPlugin
import org.jetbrains.kotlin.gradle.plugin.SubpluginArtifact
import org.jetbrains.kotlin.gradle.plugin.SubpluginOption

/**
 * Gradle-обёртка compiler-плагина noalloc.
 *
 * Потребитель пишет одну строку:
 *
 * ```kotlin
 * plugins { id("pw.binom.noalloc") version "<version>" }
 * ```
 *
 * и KGP сам подставляет `-Xplugin=noalloc-plugin.jar` во ВСЕ компиляции
 * (jvm/native/metadata), без ручных Configuration и freeCompilerArgs.
 *
 * Версия subplugin-артефакта берётся из [NoAllocGradleBuildInfo] — того же
 * значения, что и версия самого плагина (генерация при сборке), поэтому
 * gradle-плагин и compiler-плагин всегда одной сборки.
 */
class NoAllocGradlePlugin : KotlinCompilerPluginSupportPlugin {

    override fun getCompilerPluginId(): String = COMPILER_PLUGIN_ID

    override fun getPluginArtifact(): SubpluginArtifact = SubpluginArtifact(
        GROUP,
        "noalloc-plugin",
        NoAllocGradleBuildInfo.PLUGIN_VERSION,
    )

    /** Плагин применим везде: проверка нужна для всех целей (jvm/native/metadata). */
    override fun isApplicable(kotlinCompilation: KotlinCompilation<*>): Boolean = true

    /** Дополнительных опций (-Xplugin=...) плагину не нужно. */
    override fun applyToCompilation(kotlinCompilation: KotlinCompilation<*>): Provider<List<SubpluginOption>> =
        kotlinCompilation.target.project.provider { emptyList() }

    override fun apply(target: Project) {
        // Страж версии: молчаливый отказ — худший режим (сборка зелёная,
        // проверки не работают). Здесь он громче, чем stderr-предупреждение
        // внутри compiler-плагина: видно сразу при конфигурации проекта.
        VersionGuard.warnIfMismatch(target)
        super.apply(target)
    }

    companion object {
        /** pluginId compiler-плагина (см. NoAllocPluginRegistrar.pluginId). */
        const val COMPILER_PLUGIN_ID: String = "noalloc"
        const val GROUP: String = "pw.binom.noalloc"
    }
}

/**
 * Сравнение версии Kotlin потребителя с версией, под которую собрана пара
 * (gradle-плагин + compiler-плагин). FIR-API нестабилен: при несовпадении
 * compiler-плагин может не работать вообще — предупреждаем явно.
 *
 * Источник версии — KGP-плагин проекта ([KotlinBasePlugin.pluginVersion]),
 * а не `kotlin.KotlinVersion.CURRENT`: та читает stdlib из classloader'а
 * ПЛАГИНА (classpath Gradle-демона), а не проект, и врёт.
 *
 * `withType` срабатывает на каждый KGP-плагин (jvm/mpp/android) — страж
 * может застрекотать дважды в проекте с несколькими Kotlin-плагинами, но
 * это честнее, чем промолчать при сдвиге версии.
 */
internal object VersionGuard {

    fun warnIfMismatch(project: Project) {
        project.plugins.withType(KotlinBasePlugin::class.java) { kotlinPlugin ->
            val actual = kotlinPlugin.pluginVersion
            val builtFor = NoAllocGradleBuildInfo.BUILT_FOR
            if (actual.isBlank() || actual == builtFor) return@withType

            project.logger.warn(
                "noalloc: ВНИМАНИЕ — gradle-плагин собран под Kotlin $builtFor, " +
                    "а в проекте Kotlin $actual. FIR-API нестабилен: проверки " +
                    "@NoAlloc могут НЕ ВЫПОЛНЯТЬСЯ. Сборка пройдёт зелёной, но " +
                    "гарантии не будет. Используйте Kotlin $builtFor либо " +
                    "артефакт noalloc с суффиксом -kotlin$actual.",
            )
        }
    }
}
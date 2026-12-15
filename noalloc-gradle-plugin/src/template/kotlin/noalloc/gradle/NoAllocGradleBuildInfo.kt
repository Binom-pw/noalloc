package noalloc.gradle

/**
 * Версии, зашитые в gradle-плагин при сборке (см. `generateBuildInfo` в build.gradle.kts).
 *
 * Плейсхолдер __NOALLOC_VERSION__ — невалидная версия нарочно: если генерация
 * не отработала, это видно сразу, а плагин не соврёт числом.
 */
internal object NoAllocGradleBuildInfo {
    /** Версия noalloc-plugin, который плагин подключает потребителю. */
    const val PLUGIN_VERSION: String = "__NOALLOC_VERSION__"

    /** Версия Kotlin, под которую собрана пара (gradle-плагин + compiler-плагин). */
    const val BUILT_FOR: String = "__NOALLOC_KOTLIN_VERSION__"
}
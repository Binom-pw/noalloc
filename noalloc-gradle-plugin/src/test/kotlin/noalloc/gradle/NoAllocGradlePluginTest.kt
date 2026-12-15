package noalloc.gradle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Дешёвая приёмка обвязки: координаты subplugin-артефакта и pluginId должны
 * совпадать с тем, что реально публикуется (и с registrar'ом compiler-плагина).
 *
 * Полноценный функциональный прогон (GradleRunner + настоящий KGP) тут не нужен:
 * KGP подставляет -Xplugin сам, а чекер уже покрыт тестами noalloc-plugin
 * через K2JVMCompiler. Здесь ловится только рассинхрон координат/версии —
 * единственный класс отказа, который иначе стал бы молчаливым.
 */
class NoAllocGradlePluginTest {

    private val plugin = NoAllocGradlePlugin()

    @Test
    fun `compiler pluginId совпадает с registrar'ом`() {
        // NoAllocPluginRegistrar.pluginId == "noalloc"
        assertEquals("noalloc", plugin.getCompilerPluginId())
    }

    @Test
    fun `subplugin-артефакт — та же группа и версия, что у плагина`() {
        val artifact = plugin.getPluginArtifact()
        assertEquals("pw.binom.noalloc", artifact.groupId)
        assertEquals("noalloc-plugin", artifact.artifactId)
        // Версия зашита при сборке из project.version — расхождение невозможно
        // по конструкции, но регресс на опечатку в template ловим.
        assertEquals(NoAllocGradleBuildInfo.PLUGIN_VERSION, artifact.version)
    }

    @Test
    fun `версия не плейсхолдер`() {
        // Если generateBuildInfo не отработал, в версии останется __NOALLOC_VERSION__.
        check(NoAllocGradleBuildInfo.PLUGIN_VERSION.isNotBlank())
        check(!NoAllocGradleBuildInfo.PLUGIN_VERSION.startsWith("__")) {
            "generateBuildInfo не отработал: ${NoAllocGradleBuildInfo.PLUGIN_VERSION}"
        }
        check(!NoAllocGradleBuildInfo.BUILT_FOR.startsWith("__")) {
            "generateBuildInfo не отработал: ${NoAllocGradleBuildInfo.BUILT_FOR}"
        }
    }
}
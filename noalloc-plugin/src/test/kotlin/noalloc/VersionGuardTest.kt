package noalloc

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Версионный страж: плагин обязан либо работать, либо громко предупредить.
 *
 * Проверено живьём: на части версий FIR-API другой, чекеры не вызываются,
 * сборка остаётся зелёной. Молчаливый отказ недопустим — поэтому стража тестируем.
 *
 * ⚠️ Версии НЕ хардкодятся: они берутся из [NoAllocBuildInfo]. При подъёме
 * компилятора (2.4.21 → 2.5.0) тесты с литералами падают все сразу, хотя
 * поведение стража осталось верным. Проверено на релизе 0.0.5: четыре теста
 * красные из-за смены константы, а не из-за дефекта.
 */
class VersionGuardTest {

    private val built: String = NoAllocBuildInfo.BUILT_FOR
    private val min: String = NoAllocBuildInfo.MIN_SUPPORTED

    @Test
    fun `целевая версия поддерживается`() {
        assertTrue(NoAllocVersionGuard.isSupported(built))
    }

    @Test
    fun `версия с суффиксом тоже поддерживается`() {
        assertTrue(NoAllocVersionGuard.isSupported("$built-RC"))
        assertTrue(NoAllocVersionGuard.isSupported("$built-Beta1"))
    }

    @Test
    fun `минимальная поддерживаемая версия поддерживается`() {
        assertTrue(NoAllocVersionGuard.isSupported(min))
    }

    @Test
    fun `версия ниже минимальной не поддерживается`() {
        assertFalse(NoAllocVersionGuard.isSupported("2.3.10"))
    }

    @Test
    fun `будущая минорная версия считается неподдерживаемой`() {
        // Новее целевой — непроверенная зона, страж обязан предупредить.
        val future = built.substringBeforeLast('.') + "." + (built.substringAfterLast('.').toInt() + 1)
        assertFalse(NoAllocVersionGuard.isSupported(future))
    }

    @Test
    fun `неразборчивая версия не ломает сборку`() {
        assertTrue(NoAllocVersionGuard.isSupported("not-a-version"))
    }
}

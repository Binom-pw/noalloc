package noalloc

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Версионный страж: плагин обязан либо работать, либо громко предупредить.
 *
 * Проверено живьём на 2.4.0 и 2.4.10: FIR-API там другой, чекеры не вызываются,
 * сборка остаётся зелёной. Молчаливый отказ недопустим — поэтому стража тестируем.
 */
class VersionGuardTest {

    @Test
    fun `целевая версия поддерживается`() {
        assertTrue(NoAllocVersionGuard.isSupported("2.4.21"))
    }

    @Test
    fun `версия с суффиксом тоже поддерживается`() {
        assertTrue(NoAllocVersionGuard.isSupported("2.4.21-RC"))
        assertTrue(NoAllocVersionGuard.isSupported("2.4.21-Beta1"))
    }

    @Test
    fun `2_4_20 поддерживается`() {
        assertTrue(NoAllocVersionGuard.isSupported("2.4.20"))
    }

    @Test
    fun `2_4_10 не поддерживается - там чекеры молчат`() {
        // Проверено: exit 0, ноль диагностик. Это и есть причина стража.
        assertFalse(NoAllocVersionGuard.isSupported("2.4.10"))
    }

    @Test
    fun `2_4_0 не поддерживается`() {
        assertFalse(NoAllocVersionGuard.isSupported("2.4.0"))
    }

    @Test
    fun `2_3_10 не поддерживается - падает при загрузке`() {
        assertFalse(NoAllocVersionGuard.isSupported("2.3.10"))
    }

    @Test
    fun `будущая минорная версия считается неподдерживаемой`() {
        // Старше целевой — непроверенная зона, стража обязана предупредить.
        assertFalse(NoAllocVersionGuard.isSupported("2.5.0"))
    }

    @Test
    fun `неразборчивая версия не ломает сборку`() {
        assertTrue(NoAllocVersionGuard.isSupported("not-a-version"))
    }
}

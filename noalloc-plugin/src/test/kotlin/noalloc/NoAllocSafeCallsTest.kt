package noalloc

import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Границы whitelist'а: что он обязан пропускать и что обязан ловить.
 *
 * Все кейсы ниже — из живой разметки `link` (08.12.2026). Плагин не видит тел
 * inline-функций stdlib (`fir.body == null`, origin = Library), поэтому вызов
 * без записи в `SAFE_CALLS` объявляется аллокацией. Разница между «строго» и
 * «сломан» здесь в одну строку, поэтому обе стороны закреплены тестом:
 *  - пропускаем: конверсии `Int.toUInt()`, `Long.toULong()`, арифметика Float/Double,
 *    `runCatching`, `takeIf`, `repeat`, `use`, операторы массивов `get`/`set`;
 *  - ловим по-прежнему: `forEach`/`map`/`filter` (у них внутри iterator),
 *    `copyOf*` (новый массив) и любая аллокация внутри лямбды, даже если сама
 *    inline-функция в whitelist'е.
 */
class NoAllocSafeCallsTest {

    private fun compile(source: String, tmp: File): String {
        val apiJar = File(System.getProperty("noalloc.apiJar") ?: "")
            .also { require(it.exists()) { "нет jar аннотации: $it" } }
        val pluginJar = File(System.getProperty("noalloc.pluginJar") ?: "")
            .also { require(it.exists()) { "нет jar плагина: $it" } }
        val outDir = File(tmp, "classes").apply { mkdirs() }
        val srcFile = File(tmp, "Fixture.kt").apply { writeText(source) }
        val stream = java.io.ByteArrayOutputStream()
        val code = K2JVMCompiler().exec(
            java.io.PrintStream(stream),
            "-no-stdlib", "-no-reflect",
            "-classpath", System.getProperty("java.class.path") + File.pathSeparator + apiJar.absolutePath,
            "-Xplugin=${pluginJar.absolutePath}",
            "-d", outDir.absolutePath,
            srcFile.absolutePath,
        )
        val output = stream.toString()
        check(code == org.jetbrains.kotlin.cli.common.ExitCode.OK ||
            code == org.jetbrains.kotlin.cli.common.ExitCode.COMPILATION_ERROR) { "unexpected exit: $code\n$output" }
        return output
    }

    private fun assertClean(out: String) = assertTrue(
        !out.contains("NO_ALLOC_VIOLATION") &&
            !out.contains("содержит аллокации") &&
            !out.contains("не помечен @NoAlloc") &&
            !out.contains("создаёт объект"),
        out,
    )

    private fun assertViolation(out: String) = assertTrue(
        out.contains("содержит аллокации") || out.contains("не помечен @NoAlloc") ||
            out.contains("создаёт объект") || out.contains("лямбда"),
        out,
    )

    @Test
    fun `Int toUInt - верхнеуровневая конверсия, не аллокация`(@TempDir tmp: File) = assertClean(
        compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun widen(x: Int): UInt = x.toUInt()

            @NoAlloc
            fun widenL(x: Long): ULong = x.toULong()

            @NoAlloc
            fun narrow(b: Int): UByte = b.toUByte()
            """.trimIndent(), tmp,
        ),
    )

    @Test
    fun `арифметика Double и Float - не аллокация`(@TempDir tmp: File) = assertClean(
        compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun mix(a: Double, b: Float): Double = a * b + a - b.toDouble()

            @NoAlloc
            fun clamp(x: Double): Double = x.coerceIn(0.0, 1.0)
            """.trimIndent(), tmp,
        ),
    )

    @Test
    fun `runCatching без аллокаций в лямбде - не аллокация`(@TempDir tmp: File) = assertClean(
        compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun parseQ(x: Int): Int = runCatching { x * 2 }.getOrElse { 0 }

            @NoAlloc
            fun pick(x: Int): Int = x.takeIf { it > 0 } ?: 0

            @NoAlloc
            fun twice(n: Int, sink: IntArray): Int {
                var acc = 0
                repeat(n) { sink[it] = it }
                // Внимание: `for (i in 0 until n)` сюда НЕЛЬЗЯ — IntProgression.iterator
                // создаёт объект, и плагин честно его ловит (см. тест ниже). На горячем
                // пути пишется while.
                var i = 0
                while (i < n) {
                    acc += sink[i]
                    i++
                }
                return acc
            }
            """.trimIndent(), tmp,
        ),
    )

    @Test
    fun `аллокация внутри лямбды runCatching - ошибка`(@TempDir tmp: File) = assertViolation(
        compile(
            """
            import noalloc.NoAlloc
            class Box(val v: Int)
            @NoAlloc
            fun bad(x: Int): Int = runCatching { Box(x).v }.getOrElse { 0 }
            """.trimIndent(), tmp,
        ),
    )

    @Test
    fun `forEach по списку - по-прежнему ошибка`(@TempDir tmp: File) = assertViolation(
        compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun sum(list: List<Int>): Int {
                var acc = 0
                list.forEach { acc += it }
                return acc
            }
            """.trimIndent(), tmp,
        ),
    )

    @Test
    fun `IntProgression iterator - по-прежнему ошибка`(@TempDir tmp: File) = assertViolation(
        compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun sum(n: Int): Int {
                var acc = 0
                for (i in 0 until n) acc += i
                return acc
            }
            """.trimIndent(), tmp,
        ),
    )

    @Test
    fun `copyOfRange - по-прежнему ошибка`(@TempDir tmp: File) = assertViolation(
        compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun tail(data: IntArray): IntArray = data.copyOfRange(1, data.size)
            """.trimIndent(), tmp,
        ),
    )
}

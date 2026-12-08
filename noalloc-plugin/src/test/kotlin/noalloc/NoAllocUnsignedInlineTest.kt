package noalloc

import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Кейс пойман при разметке `link` (Kotlin 2.5.0, 08.12.2026): горячий код на
 * беззнаковых типах плагин объявляет аллоцирующим.
 *
 * `link` — это байтовые протоколы: varint (LEB128), заголовки фрагментов, номера
 * сообщений. Всё это пишется на `ULong`/`UInt`, и ровно там `@NoAlloc` оказался
 * недостижим: ни одна функция varint проверку не прошла.
 *
 * Причина та же, из-за которой в `SAFE_CALLS` уже лежат `kotlin.Int.and` и
 * `kotlin.Long.shr`: у inline-функций из библиотеки (stdlib jar) тело в FIR
 * недоступно, `bodyIsClean` возвращает false, и вызов считается аллокацией.
 * Whitelist закрывает это для знаковых примитивов, но беззнаковых в нём нет.
 */
class NoAllocUnsignedInlineTest {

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

    /**
     * Внимание: `NO_ALLOC_VIOLATION` — это ИМЯ фабрики диагностики, а не текст.
     * Компилятор его не печатает (`-Xrender-internal-diagnostic-names` выключен),
     * поэтому проверять надо текст сообщения. На этой ловушке уже поймались
     * «положительные» тесты в NoAllocPluginTest: они искали имя и потому были
     * зелёными при любом поведении плагина.
     */
    private fun assertClean(out: String) = assertTrue(
        !out.contains("NO_ALLOC_VIOLATION") &&
            !out.contains("содержит аллокации") &&
            !out.contains("не помечен @NoAlloc"),
        out,
    )

    @Test
    fun `сдвиг ULong - не аллокация`(@TempDir tmp: File) = assertClean(
        compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun shift(x: ULong): ULong = x shr 3
            """.trimIndent(), tmp,
        ),
    )

    @Test
    fun `маска ULong - не аллокация`(@TempDir tmp: File) = assertClean(
        compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun mask(x: ULong): ULong = x and 0x7FuL
            """.trimIndent(), tmp,
        ),
    )

    @Test
    fun `UInt в ULong - не аллокация`(@TempDir tmp: File) = assertClean(
        compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun widen(x: UInt): ULong = x.toULong()
            """.trimIndent(), tmp,
        ),
    )

    @Test
    fun `цикл varint на ULong - не аллокация`(@TempDir tmp: File) = assertClean(
        compile(
            // Дословная форма из link: Varint.sizeOfULong.
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun sizeOf(value: ULong): Int {
                var rest = value
                var size = 1
                while (rest >= 0x80uL) {
                    rest = rest shr 7
                    size++
                }
                return size
            }
            """.trimIndent(), tmp,
        ),
    )

    @Test
    fun `сравнение и инкремент ULong - не аллокация`(@TempDir tmp: File) = assertClean(
        compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun loop(start: ULong, stop: ULong): Int {
                var i = start
                var n = 0
                while (i < stop) {
                    i += 1uL
                    n++
                }
                return n
            }
            """.trimIndent(), tmp,
        ),
    )
}

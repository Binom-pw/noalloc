package noalloc

import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Приёмка плагина: собираем фикстуру настоящим K2JVMCompiler с подключённым
 * плагином и сверяем, что диагностики сработали там, где должны, и НЕ сработали
 * там, где аллокации нет.
 */
class NoAllocPluginTest {

    private fun compile(source: String, apiJar: File, pluginJar: File, outDir: File): String {
        val srcFile = File(outDir.parentFile, "Fixture.kt").apply { writeText(source) }
        val stream = java.io.ByteArrayOutputStream()
        val compiler = K2JVMCompiler()
        val code = compiler.exec(
            java.io.PrintStream(stream),
            "-no-stdlib", "-no-reflect",
            "-classpath", System.getProperty("java.class.path") + File.pathSeparator + apiJar.absolutePath,
            "-Xplugin=${pluginJar.absolutePath}",
            "-d", outDir.absolutePath,
            srcFile.absolutePath,
        )
        val output = stream.toString()
        check(code == ExitCode.OK || code == ExitCode.COMPILATION_ERROR) { "unexpected exit: $code\n$output" }
        return output
    }

    private fun apiJar(): File = File(
        System.getProperty("noalloc.apiJar")
            ?: error("не задано свойство noalloc.apiJar"),
    ).also { require(it.exists()) { "нет jar аннотации: $it" } }

    private fun pluginJar(): File = File(
        System.getProperty("noalloc.pluginJar")
            ?: error("не задано свойство noalloc.pluginJar"),
    ).also { require(it.exists()) { "нет jar плагина: $it" } }

    @Test
    fun `конструктор объекта в помеченной функции - ошибка`(@TempDir tmp: File) {
        val out = compile(
            """
            import noalloc.NoAlloc
            class Point(val x: Int)
            fun sink(p: Point): Int = p.x
            @NoAlloc
            fun bad(n: Int): Long { val p = Point(n); return sink(p).toLong() }
            """.trimIndent(),
            apiJar(), pluginJar(), tmp,
        )
        assertTrue(out.contains("NO_ALLOC_VIOLATION") || out.contains("создаёт объект в куче"), out)
    }

    @Test
    fun `байтовый цикл без аллокаций - компилируется`(@TempDir tmp: File) {
        // Регресс: Byte.toInt отсутствовал в SAFE_CALLS, и на нём падал ЛЮБОЙ
        // байтовый цикл — `data[i].toInt() and 0xFF`, то есть все кодекu,
        // чек-суммы и компрессоры. Поймано на compression-kmp (04.12.2026).
        val out = compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun checksum(data: ByteArray, len: Int): Int {
                var s = 0
                var i = 0
                while (i < len) {
                    s = (s + (data[i].toInt() and 0xFF)) * 31
                    i++
                }
                return s
            }
            """.trimIndent(),
            apiJar(), pluginJar(), tmp,
        )
        assertTrue(!out.contains("NO_ALLOC_VIOLATION"), out)
    }

    @Test
    fun `чек-сумма с inv и toInt - компилируется`(@TempDir tmp: File) {
        // Регресс: Int.inv отсутствовал, а без него не написать CRC-32 (crc.inv()
        // в конце) — то есть половину компрессионного кода. Поймано на compression-kmp.
        val out = compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun crc(data: ByteArray, len: Int): Int {
                var c = -1
                var i = 0
                while (i < len) {
                    c = (c ushr 8) xor ((c xor data[i].toInt()) and 0xFF)
                    i++
                }
                return c.inv()
            }
            """.trimIndent(),
            apiJar(), pluginJar(), tmp,
        )
        assertTrue(!out.contains("NO_ALLOC_VIOLATION"), out)
    }

    @Test
    fun `буферизация через copyInto - компилируется`(@TempDir tmp: File) {
        // Регресс: copyInto отсутствовал в SAFE_CALLS, и плагин отвергал любой
        // промежуточный буфер — то есть весь streaming-код целиком.
        val out = compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun transfer(src: ByteArray, dst: ByteArray, len: Int): Int {
                if (len > dst.size) return 0
                src.copyInto(dst, 0, 0, len)
                dst.fill(0, len, dst.size)
                return len
            }
            """.trimIndent(),
            apiJar(), pluginJar(), tmp,
        )
        assertTrue(!out.contains("NO_ALLOC_VIOLATION"), out)
    }

    @Test
    fun `чистая функция без аллокаций - компилируется`(@TempDir tmp: File) {
        val out = compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun ok(n: Int, acc: Long): Long {
                var s = acc; var i = 0
                while (i < n) { s = (s * 31L + i.toLong()) or 1L; i++ }
                return s
            }
            """.trimIndent(),
            apiJar(), pluginJar(), tmp,
        )
        assertTrue(!out.contains("NoAlloc") || !out.contains("error"), out)
    }

    @Test
    fun `локальный не-убегающий объект - не ошибка`(@TempDir tmp: File) {
        val out = compile(
            """
            import noalloc.NoAlloc
            class Box(val v: Int)
            @NoAlloc
            fun ok(n: Int): Long {
                var s = 0L; var i = 0
                while (i < n) { val b = Box(i); s += b.v.toLong(); i++ }
                return s
            }
            """.trimIndent(),
            apiJar(), pluginJar(), tmp,
        )
        assertTrue(!out.contains("создаёт объект в куче"), out)
    }

    @Test
    fun `суффикс имени NoAlloc работает без аннотации`(@TempDir tmp: File) {
        val out = compile(
            """
            class P(val x: Int)
            fun sink(p: P): Int = p.x
            fun badNoAlloc(n: Int): Long { val p = P(n); return sink(p).toLong() }
            """.trimIndent(),
            apiJar(), pluginJar(), tmp,
        )
        assertTrue(out.contains("создаёт объект в куче"), out)
    }

    @Test
    fun `Suppress NoAlloc тоже включает проверку`(@TempDir tmp: File) {
        val out = compile(
            """
            class P(val x: Int)
            fun sink(p: P): Int = p.x
            @Suppress("NoAlloc")
            fun bad(n: Int): Long { val p = P(n); return sink(p).toLong() }
            """.trimIndent(),
            apiJar(), pluginJar(), tmp,
        )
        assertTrue(out.contains("создаёт объект в куче"), out)
    }

    @Test
    fun `интерполяция строк в помеченной функции - ошибка`(@TempDir tmp: File) {
        val out = compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun bad(n: Int): Int { val s = "v=${'$'}n"; return s.length }
            """.trimIndent(),
            apiJar(), pluginJar(), tmp,
        )
        assertTrue(out.contains("интерполяция"), out)
    }

    @Test
    fun `константная конкатенация - не ошибка`(@TempDir tmp: File) {
        val out = compile(
            """
            import noalloc.NoAlloc
            @NoAlloc
            fun ok(n: Int): Int { var s = 0; var i = 0
                while (i < n) { val t = "abc" + "def"; s += t.length; i++ }
                return s }
            """.trimIndent(),
            apiJar(), pluginJar(), tmp,
        )
        assertTrue(!out.contains("интерполяция"), out)
    }
}

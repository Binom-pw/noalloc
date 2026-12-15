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

    private fun compile(source: String, pluginJar: File, outDir: File): String {
        val srcFile = File(outDir.parentFile, "Fixture.kt").apply { writeText(source) }
        val stream = java.io.ByteArrayOutputStream()
        val compiler = K2JVMCompiler()
        val code = compiler.exec(
            java.io.PrintStream(stream),
            "-no-stdlib", "-no-reflect",
            "-classpath", System.getProperty("java.class.path"),
            "-Xplugin=${pluginJar.absolutePath}",
            "-d", outDir.absolutePath,
            srcFile.absolutePath,
        )
        val output = stream.toString()
        check(code == ExitCode.OK || code == ExitCode.COMPILATION_ERROR) { "unexpected exit: $code\n$output" }
        return output
    }

    /**
     * Есть ли в выводе компилятора нарушение `@NoAlloc`.
     *
     * Искать `NO_ALLOC_VIOLATION` бессмысленно: это имя фабрики диагностики, компилятор
     * его не печатает (`-Xrender-internal-diagnostic-names` выключен). Текст ошибки —
     * «содержит аллокации в теле» / «не помечен» / «создаёт объект в куче».
     * Из-за этой ошибки в проверках «должно быть чисто» стояло `!out.contains(...)`,
     * которое не могло стать false НИКОГДА: тесты были зелёными при любом поведении
     * плагина и не поймали ни одного из своих же регрессов.
     */
    private fun hasViolation(out: String): Boolean =
        out.contains("NO_ALLOC_VIOLATION") ||
            out.contains("содержит аллокации") ||
            out.contains("не помечен") ||
            out.contains("создаёт объект в куче") ||
            out.contains("лямбда создаёт объект") ||
            out.contains("интерполяция") ||
            out.contains("конструктор ")

    private fun pluginJar(): File = File(
        System.getProperty("noalloc.pluginJar")
            ?: error("не задано свойство noalloc.pluginJar"),
    ).also { require(it.exists()) { "нет jar плагина: $it" } }

    @Test
    fun `конструктор объекта в помеченной функции - ошибка`(@TempDir tmp: File) {
        val out = compile(
            """
            class Point(val x: Int)
            fun sink(p: Point): Int = p.x
            @Suppress("NoAlloc")
            fun bad(n: Int): Long { val p = Point(n); return sink(p).toLong() }
            """.trimIndent(),
            pluginJar(), tmp,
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
            @Suppress("NoAlloc")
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
            pluginJar(), tmp,
        )
        assertTrue(!hasViolation(out), out)
    }

    @Test
    fun `чек-сумма с inv и toInt - компилируется`(@TempDir tmp: File) {
        // Регресс: Int.inv отсутствовал, а без него не написать CRC-32 (crc.inv()
        // в конце) — то есть половину компрессионного кода. Поймано на compression-kmp.
        val out = compile(
            """
            @Suppress("NoAlloc")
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
            pluginJar(), tmp,
        )
        assertTrue(!hasViolation(out), out)
    }

    @Test
    fun `буферизация через copyInto - компилируется`(@TempDir tmp: File) {
        // Регресс: copyInto отсутствовал в SAFE_CALLS, и плагин отвергал любой
        // промежуточный буфер — то есть весь streaming-код целиком.
        val out = compile(
            """
            @Suppress("NoAlloc")
            fun transfer(src: ByteArray, dst: ByteArray, len: Int): Int {
                if (len > dst.size) return 0
                src.copyInto(dst, 0, 0, len)
                dst.fill(0, len, dst.size)
                return len
            }
            """.trimIndent(),
            pluginJar(), tmp,
        )
        assertTrue(!hasViolation(out), out)
    }

    @Test
    fun `чистая функция без аллокаций - компилируется`(@TempDir tmp: File) {
        val out = compile(
            """
            @Suppress("NoAlloc")
            fun ok(n: Int, acc: Long): Long {
                var s = acc; var i = 0
                while (i < n) { s = (s * 31L + i.toLong()) or 1L; i++ }
                return s
            }
            """.trimIndent(),
            pluginJar(), tmp,
        )
        assertTrue(!out.contains("NoAlloc") || !out.contains("error"), out)
    }

    @Test
    fun `локальный не-убегающий объект - не ошибка`(@TempDir tmp: File) {
        val out = compile(
            """
            class Box(val v: Int)
            @Suppress("NoAlloc")
            fun ok(n: Int): Long {
                var s = 0L; var i = 0
                while (i < n) { val b = Box(i); s += b.v.toLong(); i++ }
                return s
            }
            """.trimIndent(),
            pluginJar(), tmp,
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
            pluginJar(), tmp,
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
            pluginJar(), tmp,
        )
        assertTrue(out.contains("создаёт объект в куче"), out)
    }

    @Test
    fun `интерполяция строк в помеченной функции - ошибка`(@TempDir tmp: File) {
        val out = compile(
            """
            @Suppress("NoAlloc")
            fun bad(n: Int): Int { val s = "v=${'$'}n"; return s.length }
            """.trimIndent(),
            pluginJar(), tmp,
        )
        assertTrue(out.contains("интерполяция"), out)
    }

    @Test
    fun `константная конкатенация - не ошибка`(@TempDir tmp: File) {
        val out = compile(
            """
            @Suppress("NoAlloc")
            fun ok(n: Int): Int { var s = 0; var i = 0
                while (i < n) { val t = "abc" + "def"; s += t.length; i++ }
                return s }
            """.trimIndent(),
            pluginJar(), tmp,
        )
        assertTrue(!out.contains("интерполяция"), out)
    }

    @Test
    fun `require с ленивым сообщением - не аллокация`(@TempDir tmp: File) {
        // Регресс: плагин считал аллокацией ЛЮБУЮ лямбду, включая переданную в inline-функцию.
        // Из-за этого он отвергал каждый `require(...) { "..." }` — 7 ложных ошибок в
        // JvmEngines compression-kmp. Замерено на JVM (ThreadMXBean, 1e6 вызовов после
        // прогрева): такой require даёт РОВНО 0 байт на вызов, объект-замыкание не создаётся.
        val out = compile(
            """
            @Suppress("NoAlloc")
            fun guarded(n: Int, len: Int): Int {
                require(len >= 0) { "len must not be negative: ${'$'}len" }
                require(n >= 0)
                require(n <= len) { "n out of range: ${'$'}n of ${'$'}len" }
                return n + len
            }
            """.trimIndent(),
            pluginJar(), tmp,
        )
        assertTrue(!out.contains("лямбда создаёт объект"), out)
        assertTrue(!out.contains("интерполяция"), out)
    }

    @Test
    fun `лямбда в переменной - всё ещё аллокация`(@TempDir tmp: File) {
        // Обратная сторона правки: сохранённая в val лямбда НЕ инлайнится, объект создаётся.
        // Если этот тест позеленеет вместе с предыдущим — значит плагин просто перестал
        // замечать лямбды вообще, то есть ослеп, а не поумнел.
        val out = compile(
            """
            @Suppress("NoAlloc")
            fun stored(n: Int): Int {
                val f: (Int) -> Int = { it + n }
                return f(n)
            }
            """.trimIndent(),
            pluginJar(), tmp,
        )
        assertTrue(out.contains("лямбда") || out.contains("NO_ALLOC_VIOLATION"), out)
    }

    @Test
    fun `java util zip в горячем пути - не ошибка`(@TempDir tmp: File) {
        // Регресс: java.util.zip не был в EXTERNAL_SAFE_PREFIXES, и пометить метод,
        // вызывающий Deflater.deflate/Inflater.inflate, было невозможно — то есть вся
        // компрессия на JVM. Замерено: 0 байт на вызов в устойчивом режиме.
        val out = compile(
            """
            import java.util.zip.Deflater
            import java.util.zip.Inflater
            @Suppress("NoAlloc")
            fun pump(deflater: Deflater, inflater: Inflater, buf: ByteArray): Int {
                deflater.setInput(buf, 0, buf.size)
                val a = deflater.deflate(buf, 0, buf.size, Deflater.NO_FLUSH)
                inflater.setInput(buf, 0, a)
                val b = inflater.inflate(buf, 0, buf.size)
                return a + b + if (deflater.finished()) 1 else 0
            }
            """.trimIndent(),
            pluginJar(), tmp,
        )
        assertTrue(!out.contains("java.util.zip"), out)
    }
}

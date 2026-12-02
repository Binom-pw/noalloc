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

    private fun apiJar(): File = locateArtifact("noalloc-api", "jar")
    private fun pluginJar(): File = locateArtifact("noalloc-plugin", "jar")

    private fun locateArtifact(module: String, ext: String): File {
        val root = File(System.getProperty("user.dir")).parentFile
        val candidates = File(root, "$module/build/libs").listFiles { f -> f.name.endsWith(".$ext") } ?: emptyArray()
        return candidates.firstOrNull { !it.name.contains("sources") }
            ?: error("нет $module/build/libs/*.$ext — сначала соберите модуль")
    }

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

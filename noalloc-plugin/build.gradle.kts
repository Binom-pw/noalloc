import com.vanniktech.maven.publish.JavaLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.SourcesJar

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.vanniktech.maven.publish)
}

kotlin {
    compilerOptions {
        jvmToolchain(21)
    }
}

dependencies {
    // Компилятор — compileOnly: плагин грузится внутрь kotlinc, свою копию тащить нельзя.
    compileOnly(libs.kotlin.compiler.embeddable)
    // Stdlib есть внутри kotlinc; в публикуемый POM её тащить нельзя (gradle.properties
    // выключает default-зависимость), но на compile-классpath она нужна.
    compileOnly(libs.kotlin.stdlib)

    // Для тестов — нужен полноценный компилятор, чтобы гонять чекер на фикстурах.
    testImplementation(libs.kotlin.compiler.embeddable)
    // Фикстуры компилируются с -no-stdlib: stdlib обязана лежать на classpath
    // компилятора явно (в публикуемый POM не попадает — gradle.properties).
    testImplementation(libs.kotlin.stdlib)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

/*
 * Версия Kotlin зашивается в исходник при сборке, а не хранится константой.
 *
 * Зачем: страж сравнивает версию компилятора с NoAllocBuildInfo.BUILT_FOR. Если
 * константу править руками, рано или поздно её забудут — и плагин начнёт
 * рапортовать несовпадение там, где его нет, или (хуже) молчать там, где оно
 * есть. Генерация из того же значения, что задаёт версию компилятора, убирает
 * саму возможность расхождения.
 *
 * Плейсхолдер __NOALLOC_KOTLIN_VERSION__ в исходнике намеренно не является
 * валидной версией: если генерация не отработала, это видно сразу — страж
 * напишет «плагин собран под __NOALLOC_KOTLIN_VERSION__», а не соврёт числом.
 */
val noallocKotlinVersion: String = libs.versions.kotlin.get()
val generatedDir = layout.buildDirectory.dir("generated/noalloc")
// Шаблон лежит ВНЕ src/main: если оставить его рядом с остальным кодом, придётся
// исключать его из компиляции по имени — а exclude по относительному пути заденет
// и сгенерированную копию. Разные корни этой ловушки не дают.
val sourceTemplate = layout.projectDirectory.file("src/template/kotlin/noalloc/NoAllocFirRegistrar.kt")

val generateBuildInfo by tasks.registering {
    val out = generatedDir
    val template = sourceTemplate
    val version = noallocKotlinVersion
    inputs.file(template)
    inputs.property("kotlinVersion", version)
    outputs.dir(out)
    doLast {
        val dir = out.get().asFile
        val target = dir.resolve("noalloc/NoAllocFirRegistrar.kt")
        target.parentFile.mkdirs()
        target.writeText(
            template.asFile.readText().replace("__NOALLOC_KOTLIN_VERSION__", version),
        )
    }
}

kotlin.sourceSets.getByName("main").kotlin.srcDir(generatedDir)

tasks.named("compileKotlin") {
    dependsOn(generateBuildInfo)
}

// sourcesJar тоже читает srcDir с сгенерированным исходником: без явной
// зависимости Gradle падает на implicit dependency и релиз не доходит до публикации.
tasks.matching { it.name == "sourcesJar" }.configureEach {
    dependsOn(generateBuildInfo)
}

tasks.test {
    useJUnitPlatform()
    // Тесты гоняют настоящий K2JVMCompiler с плагином, поэтому нужен СОБРАННЫЙ jar.
    dependsOn(tasks.named("jar"))
    systemProperty(
        "noalloc.pluginJar",
        layout.buildDirectory.file("libs/noalloc-plugin-${project.version}.jar").get().asFile.absolutePath,
    )
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    if (project.findProperty("signingInMemoryKey") != null) signAllPublications()

    coordinates("pw.binom.noalloc", "noalloc-plugin", version.toString())

    pom {
        name.set("noalloc-plugin")
        description.set(
            "K2 compiler plugin: compile-time no-allocation checks. " +
                "Use as -Xplugin=<jar>. Bound to one exact Kotlin version — see README.",
        )
        url.set("https://github.com/Binom-pw/noalloc")
        licenses {
            license {
                name.set("MIT License")
                url.set("https://opensource.org/licenses/MIT")
            }
        }
        developers {
            developer {
                id.set("subochev")
                name.set("Anton Subochev")
                email.set("caffeine.mgn@gmail.com")
            }
        }
        scm {
            connection.set("scm:git:git://github.com/Binom-pw/noalloc.git")
            developerConnection.set("scm:git:ssh://git@github.com/Binom-pw/noalloc.git")
            url.set("https://github.com/Binom-pw/noalloc")
        }
        // Точный компилятор, под который собран плагин. Потребитель обязан
        // сверить это со своей версией Kotlin.
        properties.set(
            mapOf(
                "kotlin.version" to libs.versions.kotlin.get(),
            ),
        )
    }
}

// Раскладка для потребителя — zip с jar-ом плагина, jar-ом аннотации и README.
val distZip by tasks.registering(Zip::class) {
    archiveFileName.set("noalloc-plugin-${project.version}.zip")
    destinationDirectory.set(layout.buildDirectory.dir("dist"))
    from(tasks.jar)
    from(project(":noalloc-gradle-plugin").tasks.named("jar"))
    from(rootProject.layout.projectDirectory.file("README.md"))
    from(rootProject.layout.projectDirectory.file("README.ru.md"))
}

tasks.assemble {
    dependsOn(distZip)
}

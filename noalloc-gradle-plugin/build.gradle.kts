import com.vanniktech.maven.publish.JavaLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.SourcesJar

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.vanniktech.maven.publish)
    `java-gradle-plugin`
}

kotlin {
    compilerOptions {
        jvmToolchain(21)
    }
}

dependencies {
    // KGP API — компилятор плагин не тащит: на этапе применения Gradle уже
    // загрузил kotlin-gradle-plugin-api из buildscript потребителя.
    compileOnly(libs.kotlin.gradle.plugin.api)
    // Stdlib есть в classpath Gradle-демона; в публикуемый POM её тащить нельзя.
    compileOnly(libs.kotlin.stdlib)

    testImplementation(libs.kotlin.gradle.plugin.api)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

/*
 * Версия артефакта и версия Kotlin зашиваются в исходник при сборке.
 *
 * getPluginArtifact() обязан вернуть координаты noalloc-plugin ТЕЙ ЖЕ версии,
 * что и сам gradle-плагин (иначе потребитель получит subplugin чужой сборки:
 * матрица версий Kotlin ⇒ суффиксованный артефакт). Одно значение задаёт и
 * версию, и «под что собран» — разойтись физически не могут.
 */
val noallocKotlinVersion: String = libs.versions.kotlin.get()
val noallocPluginVersion: String = project.version.toString()
val generatedDir = layout.buildDirectory.dir("generated/noalloc")
val sourceTemplate = layout.projectDirectory.file("src/template/kotlin/noalloc/gradle/NoAllocGradleBuildInfo.kt")

val generateBuildInfo by tasks.registering {
    val out = generatedDir
    val template = sourceTemplate
    val version = noallocPluginVersion
    val kotlin = noallocKotlinVersion
    inputs.file(template)
    inputs.property("version", version)
    inputs.property("kotlinVersion", kotlin)
    outputs.dir(out)
    doLast {
        val dir = out.get().asFile
        val target = dir.resolve("noalloc/gradle/NoAllocGradleBuildInfo.kt")
        target.parentFile.mkdirs()
        target.writeText(
            template.asFile.readText()
                .replace("__NOALLOC_VERSION__", version)
                .replace("__NOALLOC_KOTLIN_VERSION__", kotlin),
        )
    }
}

kotlin.sourceSets.getByName("main").kotlin.srcDir(generatedDir)

tasks.named("compileKotlin") {
    dependsOn(generateBuildInfo)
}

tasks.matching { it.name == "sourcesJar" }.configureEach {
    dependsOn(generateBuildInfo)
}

tasks.test {
    useJUnitPlatform()
}

gradlePlugin {
    plugins {
        create("noalloc") {
            id = "pw.binom.noalloc"
            implementationClass = "noalloc.gradle.NoAllocGradlePlugin"
            displayName = "noalloc — compile-time no-allocation checks"
            description = "K2 compiler plugin: build fails when a @NoAlloc-marked function allocates."
        }
    }
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    if (project.findProperty("signingInMemoryKey") != null) signAllPublications()

    coordinates("pw.binom.noalloc", "noalloc-gradle-plugin", version.toString())

    pom {
        name.set("noalloc-gradle-plugin")
        description.set(
            "Gradle plugin for noalloc: applies the K2 compiler plugin automatically. " +
                "Usage: plugins { id(\"pw.binom.noalloc\") version \"<version>\" }",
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
        properties.set(
            mapOf(
                "kotlin.version" to noallocKotlinVersion,
            ),
        )
    }
}
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.SourcesJar
import com.vanniktech.maven.publish.JavaLibrary

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.vanniktech.maven.publish)
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmToolchain(21)
    }
}

dependencies {
    // Аннотация — единственный артефакт, который нужен потребителю.
    // Retention.BINARY: в рантайм не попадает.
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    // Подпись включается только когда ключ реально задан: локальная сборка
    // без ключа не должна падать.
    if (project.findProperty("signingInMemoryKey") != null) signAllPublications()

    coordinates("pw.binom.noalloc", "noalloc-api", version.toString())

    pom {
        name.set("noalloc-api")
        description.set(
            "Marker annotation for compile-time no-allocation checks " +
                "(Kotlin/K2 compiler plugin). Retention is BINARY: never reaches the runtime.",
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
        // Точный компилятор, под который собран артефакт. Источник истины при
        // выборе версии потребителем: FIR-API нестабилен, несовпадение = плагин
        // молча не работает.
        properties.set(
            mapOf(
                "kotlin.version" to libs.versions.kotlin.get(),
            ),
        )
    }
}

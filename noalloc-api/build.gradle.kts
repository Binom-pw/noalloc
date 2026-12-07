plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmToolchain(21)
    }
}

java {
    withSourcesJar()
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

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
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
                // Точный компилятор, под который собран артефакт. Это источник
                // истины при выборе версии: FIR-API нестабилен, и несовпадение
                // означает молчаливое бездействие плагина.
                properties.set(
                    mapOf(
                        "kotlin.version" to libs.versions.kotlin.get(),
                    ),
                )
            }
        }
    }
}

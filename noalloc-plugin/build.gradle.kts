plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions {
        jvmToolchain(21)
    }
}

dependencies {
    // Компилятор — compileOnly: плагин грузится внутрь kotlinc, свою копию тащить нельзя.
    compileOnly(libs.kotlin.compiler.embeddable)

    // Для тестов — нужен полноценный компилятор, чтобы гонять чекер на фикстурах.
    testImplementation(libs.kotlin.compiler.embeddable)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    // Тесты гоняют настоящий K2JVMCompiler с плагином, поэтому нужны СОБРАННЫЕ jar'ы.
    dependsOn(tasks.named("jar"), project(":noalloc-api").tasks.named("jar"))
    systemProperty(
        "noalloc.apiJar",
        project(":noalloc-api").layout.buildDirectory.file("libs/noalloc-api-${project.version}.jar")
            .get().asFile.absolutePath,
    )
    systemProperty(
        "noalloc.pluginJar",
        layout.buildDirectory.file("libs/noalloc-plugin-${project.version}.jar").get().asFile.absolutePath,
    )
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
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
                // Точный компилятор, под который собран плагин. Потребитель
                // обязан сверить это со своей версией Kotlin.
                properties.set(
                    mapOf(
                        "kotlin.version" to libs.versions.kotlin.get(),
                    ),
                )
            }
        }
    }
}

// Раскладка для потребителя — zip с jar-ом плагина, jar-ом аннотации и README.
val distZip by tasks.registering(Zip::class) {
    archiveFileName.set("noalloc-plugin-${project.version}.zip")
    destinationDirectory.set(layout.buildDirectory.dir("dist"))
    from(tasks.jar)
    from(project(":noalloc-api").tasks.named("jar"))
    from(rootProject.layout.projectDirectory.file("README.md"))
    from(rootProject.layout.projectDirectory.file("README.ru.md"))
}

tasks.assemble {
    dependsOn(distZip)
}

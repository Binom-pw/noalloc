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
    // Фикстуры-исходники читаются из ресурсов теста.
    systemProperty("noalloc.fixtures", layout.projectDirectory.dir("src/test/fixtures").asFile.absolutePath)
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            pom {
                name.set("noalloc-plugin")
                description.set("K2 compiler plugin: compile-time no-allocation checks. Use as -Xplugin=<jar>.")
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
    from(layout.projectDirectory.file("README.md"))
}

tasks.assemble {
    dependsOn(distZip)
}

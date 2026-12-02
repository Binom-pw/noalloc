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
                description.set("Marker annotation for compile-time no-allocation checks (Kotlin/K2 compiler plugin)")
            }
        }
    }
}

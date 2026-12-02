plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}

group = "pw.binom.noalloc"

// Версия публикации: -Pversion=<тег> в CI; локально — SNAPSHOT.
if (version == "unspecified") {
    version = "1.0.0-SNAPSHOT"
}

// Креды и URL Nexus — только из свойств (CI-переменные). Никакого хардкода.
val binomRepoUrl = (findProperty("binom.repo.url") ?: "http://192.168.76.117/repository/caffeine/").toString()
val binomRepoUser = (findProperty("binom.repo.user") as String? ?: "")
val binomRepoPassword = (findProperty("binom.repo.password") as String? ?: "")

subprojects {
    group = rootProject.group
    version = rootProject.version

    apply(plugin = "maven-publish")

    configure<PublishingExtension> {
        repositories {
            maven {
                name = "caffeine"
                url = uri(binomRepoUrl)
                isAllowInsecureProtocol = true
                credentials {
                    username = binomRepoUser
                    password = binomRepoPassword
                }
            }
        }
    }
}

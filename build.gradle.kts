plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}

group = "pw.binom.noalloc"

// Версия публикации: -Pversion=<тег> в CI; локально — SNAPSHOT.
//
// Схема тегов для нескольких версий компилятора:
//   0.0.10                — под Kotlin из main (самая свежая)
//   0.0.10-kotlin2.4.20   — под Kotlin 2.4.20 (ветка kotlin-2.4.20)
// Суффикс обязателен: без него потребитель не отличит, под какой компилятор
// собран артефакт, а ошибка здесь означает молчаливое бездействие плагина.
if (version == "unspecified") {
    version = "1.0.0-SNAPSHOT"
}

subprojects {
    group = rootProject.group
    version = rootProject.version

    // Репозиторий публикации выбирается свойством:
    //   -Ppub.repo=central  -> Maven Central (Sonatype Central Portal)
    //   -Ppub.repo=nexus    -> внутренний Nexus (caffeine)
    // По умолчанию — central: это публичный проект, приватный реестр здесь
    // вспомогательный.
    val pubRepo = (findProperty("pub.repo") ?: "central").toString()

    val centralUser = (findProperty("central.user") as String? ?: System.getenv("CENTRAL_USERNAME") ?: "")
    val centralPass = (findProperty("central.pass") as String? ?: System.getenv("CENTRAL_PASSWORD") ?: "")

    val nexusUrl = (findProperty("nexus.url")
        ?: System.getenv("NEXUS_URL")
        ?: "http://nexus.xx/repository/caffeine/").toString()
    val nexusUser = (findProperty("nexus.user") as String? ?: System.getenv("NEXUS_USER") ?: "")
    val nexusPass = (findProperty("nexus.pass") as String? ?: System.getenv("NEXUS_PASSWORD") ?: "")

    apply(plugin = "maven-publish")

    configure<PublishingExtension> {
        repositories {
            if (pubRepo == "nexus") {
                maven {
                    name = "caffeine"
                    url = uri(nexusUrl)
                    isAllowInsecureProtocol = true
                    credentials {
                        username = nexusUser
                        password = nexusPass
                    }
                }
            } else {
                maven {
                    name = "central"
                    // Central Portal publishing endpoint. Sonatype sunset the old
                    // oss.sonatype.org staging flow; the portal takes a bundle via
                    // the publisher plugin, but a plain maven deploy still works
                    // against the legacy staging URL for existing namespaces.
                    url = uri("https://s01.oss.sonatype.org/service/local/staging/deploy/maven2/")
                    credentials {
                        username = centralUser
                        password = centralPass
                    }
                }
            }
        }
    }
}

// Подпись артефактов для Maven Central. Централ отвергает публикацию без .asc.
//
// Ключ передаётся ТОЛЬКО через свойства/переменные окружения, никогда не хардкодом:
//   -Psigning.keyId / -Psigning.password / -Psigning.secretKeyRingFile
// либо in-memory (как в ksqlite): -Psigning.inMemoryKey + -Psigning.password.
subprojects {
    apply(plugin = "signing")

    /**
     * Разбор armored-ключа, переданного одним свойством. CI кладёт ключ в
     * секрет, а не в файл: файл пришлось бы создавать и чистить, а секрет
     * доступен только шагу публикации.
     */
    val inMemoryKey = findProperty("signing.inMemoryKey") as String?
    val signPassword = (findProperty("signing.password") as String?) ?: ""
    val keyId = (findProperty("signing.keyId") as String?) ?: ""
    val keyRing = (findProperty("signing.secretKeyRingFile") as String?) ?: ""

    configure<SigningExtension> {
        if (inMemoryKey != null) {
            val decoded = if (inMemoryKey.contains("BEGIN PGP")) {
                inMemoryKey
            } else {
                String(java.util.Base64.getDecoder().decode(inMemoryKey))
            }
            useInMemoryPgpKeys(decoded, signPassword)
            sign(the<PublishingExtension>().publications)
        } else if (keyId.isNotBlank() && keyRing.isNotBlank()) {
            useInMemoryPgpKeys(null, keyId, signPassword)
            sign(the<PublishingExtension>().publications)
        } else {
            logger.lifecycle("[signing] ключ не задан — публикация будет без подписи")
        }
    }
}

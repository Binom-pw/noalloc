// Версия Kotlin для этой сборки. Приходит свойством -PkotlinVersion=X.Y.Z,
// иначе берётся дефолт из libs.versions.toml.
//
// Почему свойством, а не веткой на каждую версию: код плагина от версии Kotlin
// не зависит (проверено — один и тот же исходник проходит все тесты под 2.4.20,
// 2.4.21 и 2.5.0). Зависит только версия компилятора, против которого он собран.
// Ветки означали бы, что срочный фикс надо вносить N раз.
//
// В settings.gradle.kts нет findProperty: свойства проекта приходят через
// providers.gradleProperty / стартовые параметры.
val kotlinVersionOverride: String? = providers.gradleProperty("kotlinVersion")
    .orNull
    ?.takeIf { it.isNotBlank() }

pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
    versionCatalogs {
        create("libs") {
            // Переопределение версии каталога: одна строка меняет и компилятор,
            // и версию, зашитую в NoAllocBuildInfo.
            if (kotlinVersionOverride != null) {
                version("kotlin", kotlinVersionOverride)
            }
        }
    }
}

rootProject.name = "noalloc"

include(":noalloc-plugin")
include(":noalloc-gradle-plugin")

// Свойства подписи из окружения: CI кладёт их в env, локальная сборка может
// передать -P. Vanniktech читает signingInMemoryKey/signingInMemoryKeyPassword.
if (System.getenv("SIGNING_IN_MEMORY_KEY") != null) {
    gradle.beforeProject {
        extensions.extraProperties.set("signingInMemoryKey", System.getenv("SIGNING_IN_MEMORY_KEY"))
    }
}

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.vanniktech.maven.publish) apply false
}

group = "pw.binom.noalloc"

// Версия публикации: -Pversion=<тег> в CI; локально — SNAPSHOT.
//
// Схема тегов для нескольких версий компилятора (собираются одной матрицей):
//   0.0.10                — под самую свежую Kotlin (2.5.0)
//   0.0.10-kotlin2.4.20   — под Kotlin 2.4.20
//   0.0.10-kotlin2.4.21   — под Kotlin 2.4.21
// Суффикс обязателен: FIR-API нестабилен, и потребитель должен отличить, под какой
// компилятор собран артефакт. Ошибка здесь = молчаливое бездействие плагина.
if (version == "unspecified") {
    version = "1.0.0-SNAPSHOT"
}

// Подпроекты наследуют координаты явно: Gradle НЕ копирует group/version
// корня в подпроекты сам, а от них зависят имена jar'ов (тесты ищут
// noalloc-api-<version>.jar) и координаты публикации.
subprojects {
    group = rootProject.group
    version = rootProject.version
}

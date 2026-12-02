# noalloc — проверка отсутствия аллокаций на этапе компиляции

Компиляторный плагин K2: помечаешь функцию как «здесь нет аллокаций в кучу под GC» —
компилятор проверяет обещание и **валит сборку**, если найдёт аллокацию.

Работает в JVM-компиляторе (`kotlinc`) и в **Kotlin/Native** (`konanc`).

```
error: конструктор Point создаёт объект в куче (не value class и не inline)
       val p = Point(n, n)
               ^^^^^^^^^^^
```

> **Язык**: Русский | [English](./README.md)

## Зачем

Горячий такт (аудио-колбэк, AR-кадр, realtime-DSP) не терпит пауз сборщика мусора.
Kotlin/Native уже умеет класть объекты на стек через escape analysis, но делает это
**молча и best-effort**: в дебажной сборке не делает вовсе, гарантий не даёт, диагностик
не выдаёт. Плагин превращает эту оптимизацию в **контракт**.

## Подключение

Published to the internal **Nexus** (`caffeine`), version `0.0.2`. Group — `pw.binom.noalloc`.

```kotlin
repositories {
    maven {
        url = "http://192.168.76.117/repository/caffeine/"   // 192.168.76.117
        isAllowInsecureProtocol = true                 // plain HTTP
    }
}

dependencies {
    compileOnly("pw.binom.noalloc:noalloc-api:0.0.2")   // только аннотация, в рантайм не едет
}
```

Подключение плагина (Kotlin DSL):

```kotlin
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.freeCompilerArgs.addAll(
        "-Xplugin=${configurations.getByName("plugin").singleFile.absolutePath}",
    )
}
```

Plain `kotlinc`:

```bash
kotlinc -Xplugin=noalloc-plugin-0.0.2.jar -classpath noalloc-api-0.0.2.jar src -d out
```

Kotlin/Native:

```bash
konanc -p library -o noalloc-api noalloc-api/src/main/kotlin/noalloc/NoAlloc.kt   # once
konanc -Xplugin=noalloc-plugin-0.0.2.jar -l noalloc-api.klib -opt -o app App.kt
```

Latest version:

```bash
curl -s "http://192.168.76.117/service/rest/v1/search?repository=caffeine&group=pw.binom.noalloc" \
  | grep -oE '"version":"[^"]+"'
```

## Три способа пометить функцию — ни один не требует артефакта в рантайме

| Способ | Пример | Что в рантайме |
|---|---|---|
| Суффикс имени | `fun hotNoAlloc(...)` | ничего, вообще без зависимостей |
| `@Suppress` | `@Suppress("NoAlloc")` | ничего (штатный `kotlin.Suppress`) |
| Аннотация | `@NoAlloc` | ничего (`Retention.BINARY`) |

Проверено: `strings` на собранном `kexe` — **0 вхождений** «NoAlloc»; бинарник с плагином
и без плагина **побитово идентичен** (`sha256` совпадает). Плагин не меняет кодогенерацию.

## Что проверяется

| Конструкция | Вердикт |
|---|---|
| `Point(a, b)` **не** покидает кадр (только чтение полей) | молчим — бэкенд положит на стек |
| `Point(a, b)` → аргументом / возвратом / в глобал | **error** |
| `value class`, примитив, `IntArray.get/set` | молчим — стек |
| `"v=$n"` (интерполяция) | **error** |
| `"abc" + "def"` (только литералы) | молчим — свернётся в константу |
| лямбда | **error** |
| `inline fun f(x) = x + 1` (чистое тело) | молчим — тело разобрано рекурсивно |
| `inline fun f(x) = x to x` (аллоцирует) | **error** |
| вызов функции без метки | **error** |
| `@NoAlloc` → `@NoAlloc` | молчим, отношение одностороннее |
| `i++`, `toLong`, `xor`, `ushr`, `Int.plus` | молчим (whitelist) |

## Границы — читать обязательно

- **Whitelist ручной** (~60 функций): арифметика, приведения, примитивные массивы.
  Стандартная библиотека Kotlin **не размечена** — это открытый тикет JetBrains
  [KT-70994](https://youtrack.jetbrains.com/issue/KT-70994). Пока он открыт, из
  `@NoAlloc`-функции нельзя позвать `println`, `Exception`, коллекции — только то, что
  в whitelist или помечено само.
- **Escape analysis локальный**: один кадр. Межфункциональный escape не отслеживается —
  там всегда error. Консерватизм осознанный: ошибиться в сторону «запретить» можно,
  в сторону «разрешить» — нельзя.
- **Проверка обещания, а не доказательство.** Плагин статически доказывает отсутствие
  аллокаций в теле. Что соседний поток не дёрнет `GC.collect()` посреди твоей функции —
  он не гарантирует: это рантайм-свойство, лечится `GC.disable()` на критическом участке.
- **Только `-opt`.** В дебажной сборке Kotlin/Native escape analysis не работает вовсе —
  объект честно уйдёт в кучу, и никакая аннотация этого не изменит.
- **IDE-подсветки нет** — нужен отдельный IntelliJ-плагин с тем же чекером.

## Как проверить, что функция действительно честная

Плагин проверяет статически, но оракул — рантайм. Собрать с выключенным GC и смотреть RSS:

```bash
konanc -opt -Xbinary=gc=noop -o app App.kt
./app.kexe          # RSS стоит на месте -> аллокаций нет
                    # RSS линейно растёт -> аллокация есть, плагин пропустил
```

## Сборка из исходников

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
./gradlew :noalloc-plugin:test
./gradlew publish -Pversion=<tag> -Pbinom.repo.user=$USER -Pbinom.repo.password=$PASS
```

## Статус

`0.0.2` — alpha. API аннотации стабильно, набор проверок будет расширяться по мере
разметки stdlib.

## Лицензия

MIT

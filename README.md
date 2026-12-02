# noalloc — проверка отсутствия аллокаций на этапе компиляции

Компиляторный плагин K2 для Kotlin: помечаешь функцию как «здесь нет аллокаций в кучу под GC» —
компилятор проверяет обещание и **падает с ошибкой**, если найдёт аллокацию.

Работает в JVM-компиляторе (`kotlinc`) и в **Kotlin/Native** (`konanc`).

```
error: конструктор Point создаёт объект в куче (не value class и не inline)
       val p = Point(n, n)
               ^^^^^^^^^^^
```

## Зачем

Горячий такт (аудио-колбэк, AR-кадр, realtime-обработка) не терпит пауз сборщика мусора.
Kotlin/Native уже умеет класть объекты на стек (escape analysis), но **молча и best-effort**:
в дебажной сборке не кладёт, гарантий не даёт, диагностик не выдаёт. Плагин превращает это
из оптимизации в **контракт**.

## Три способа пометить функцию

Ни один не требует тащить артефакт в рантайм.

| Способ | Пример | Что в рантайме |
|---|---|---|
| Суффикс имени | `fun hotNoAlloc(...)` | ничего, вообще без зависимостей |
| `@Suppress` | `@Suppress("NoAlloc")` | ничего (штатный `kotlin.Suppress`) |
| Аннотация | `@NoAlloc` | ничего (`Retention.BINARY`) |

Проверено: `strings` на собранном `kexe` — **0 вхождений** «NoAlloc»; бинарник с плагином
и без плагина **побитово идентичен** (`sha256` совпадает). Плагин не меняет кодогенерацию.

## Подключение

### JVM

```kotlin
repositories {
    maven {
        url = "http://nexus.xx/repository/caffeine/"   // nexus.xx = 192.168.76.117
        isAllowInsecureProtocol = true                 // plain HTTP
    }
}

dependencies {
    compileOnly("pw.binom.noalloc:noalloc-api:0.0.1")   // только аннотация, в рантайм не едет
}
```

Подключение плагина к компилятору:

```bash
kotlinc -Xplugin=noalloc-plugin-0.0.1.jar \
        -classpath noalloc-api-0.0.1.jar \
        src -d out
```

Gradle (Kotlin DSL):

```kotlin
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.freeCompilerArgs.addAll(
        "-Xplugin=${configurations.getByName("plugin").singleFile.absolutePath}",
    )
}
```

### Kotlin/Native

```bash
# аннотация как klib — собрать один раз из noalloc-api
konanc -p library -o noalloc-api noalloc-api/src/main/kotlin/noalloc/NoAlloc.kt

# прогон
konanc -Xplugin=noalloc-plugin-0.0.1.jar \
       -l noalloc-api.klib \
       -opt -o app App.kt
```

Или режим «без зависимостей вообще» — просто суффикс `NoAlloc` в имени, без `-l`:

```bash
konanc -Xplugin=noalloc-plugin-0.0.1.jar -opt -o app App.kt
```

Версия в примерах — `0.0.1`; актуальную смотреть в реестре:

```bash
curl -s "http://nexus.xx/service/rest/v1/search?repository=caffeine&group=pw.binom.noalloc" \
  | grep -oE '"version":"[^"]+"'
```

## Что проверяется

| Конструкция | Вердикт |
|---|---|
| `Point(a, b)` — объект **не** покидает кадр (только чтение полей) | молчим — бэкенд положит на стек |
| `Point(a, b)` → передан аргументом / возвращён / записан в глобал | **error** |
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
  `@NoAlloc`-функции нельзя позвать `println`, `Exception`, коллекции — только то, что в
  whitelist или помечено само.
- **Escape analysis локальный**: смотрим один кадр. Межфункциональный escape не отслеживается —
  там всегда error. Консерватизм осознанный: ошибиться в сторону «запретить» можно, в сторону
  «разрешить» — нельзя.
- **Не доказательство, а проверка обещания.** Плагин статически доказывает отсутствие
  аллокаций в теле. Что соседний поток не дёрнет `GC.collect()` посреди твоей функции —
  он не гарантирует: это рантайм-свойство, лечится `GC.disable()` на критическом участке.
- **Проверка только в `-opt`.** В дебажной сборке Kotlin/Native escape analysis не работает
  вовсе — объект честно уйдёт в кучу, и никакая аннотация этого не изменит.
- **IDE-подсветки нет** — нужен отдельный IntelliJ-плагин с тем же чекером.

## Как проверить, что функция действительно честная

Плагин проверяет статически, но оракул — рантайм. Собрать с выключенным GC и посмотреть RSS:

```bash
konanc -opt -Xbinary=gc=noop -o app App.kt
./app.kexe          # RSS стоит на месте -> аллокаций нет
                    # RSS линейно растёт    -> аллокация есть, плагин её пропустил
```

Это единственная приёмка, которой можно верить: `gc=noop` не собирает ничего, память только
растёт, и рост виден в `Maximum resident set size`.

## Сборка из исходников

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
./gradlew :noalloc-plugin:test          # 7 тестов: чекер на настоящем K2JVMCompiler
./gradlew publish -Pversion=<тег> \
  -Pbinom.repo.user=$USER -Pbinom.repo.password=$PASS
```

## Статус

`0.0.1` — alpha. API аннотации стабильно, набор проверок будет расширяться по мере
разметки stdlib.

## Лицензия

MIT

# noalloc — проверка отсутствия аллокаций на этапе компиляции

Компиляторный плагин K2 для Kotlin: помечаешь функцию как «здесь нет аллокаций в кучу под GC» —
компилятор проверяет обещание и **валит сборку**, если найдёт аллокацию.

Работает в JVM-компиляторе (`kotlinc`) и в **Kotlin/Native** (`konanc`).

```
error: конструктор Point создаёт объект в куче (не value class и не inline)
       val p = Point(n, n)
               ^^^^^^^^^^^
```

> **Язык**: Русский | [English](./README.md)

## ⚠️ Сначала — про версию компилятора. Плагин к компилятору, и это важно

**Вы понимаете правильно: плагин жёстко привязан к версии компилятора.** Он работает через
`FIR` (Frontend Intermediate Representation) — внутренний API JetBrains, который **не является
стабильным** и меняется между минорными версиями.

Что это значит на практике (проверено, не предположение):

| Версия Kotlin | Поведение плагина |
|---|---|
| **2.4.21** (целевая) | работает: ловит нарушения, валит сборку |
| 2.4.20 | работает (проверено на реальной сборке) |
| 2.4.10 | **молча не работает** — exit 0, ноль диагностик |
| 2.4.0 | **молча не работает** — exit 0, ноль диагностик |
| 2.3.10 | падает при загрузке: `NoClassDefFoundError: ExtensionPointDescriptor` |

**Худший случай — не падение, а тишина.** На 2.4.0/2.4.10 плагин загружается без ошибки, но
`FirAdditionalCheckersExtension` не вызывается. Сборка зелёная, гарантии нет. Именно поэтому
в плагин встроен версионный страж: при несовпадении он печатает в stderr компилятора

```
noalloc: ВНИМАНИЕ — плагин собран под Kotlin 2.4.21, а компилятор — 2.4.0.
FIR-API нестабилен: проверки @NoAlloc могут НЕ ВЫПОЛНЯТЬСЯ.
Сборка пройдёт зелёной, но гарантии не будет.
```

**Правило:** версия Kotlin в проекте должна **точно совпадать** с версией, под которую собран
плагин. Обновляете Kotlin — пересоберите плагин и прогоните его тесты. Версия, под которую
собран конкретный jar, написана в его `pom.xml` и в поле `NoAllocBuildInfo.BUILT_FOR`.

## Зачем

Горячий такт (аудио-колбэк, AR-кадр, realtime-DSP) не терпит пауз сборщика мусора.
Kotlin/Native уже умеет класть объекты на стек через escape analysis, но делает это
**молча и best-effort**: в дебажной сборке не делает вовсе, гарантий не даёт, диагностик
не выдаёт. Плагин превращает эту оптимизацию в **контракт**.

## Подключение

Опубликовано в домашний **Nexus** (`caffeine`), версия `0.0.9`. Группа — `pw.binom.noalloc`.

```kotlin
// build.gradle.kts
plugins { kotlin("jvm") version "2.4.21" }   // версия ОБЯЗАНА совпасть с версией плагина

repositories {
    maven {
        url = uri("http://nexus.xx/repository/caffeine/")   // nexus.xx = 192.168.76.117
        isAllowInsecureProtocol = true                       // plain HTTP
    }
    mavenCentral()
}

// Отдельная конфигурация для jar-а плагина: он нужен компилятору, а не рантайму.
val noallocPlugin: Configuration by configurations.creating

dependencies {
    // Аннотация — только для компиляции, в рантайм не едет (Retention.BINARY).
    compileOnly("pw.binom.noalloc:noalloc-api:0.0.9")
    // Сам плагин — тоже только для компилятора.
    noallocPlugin("pw.binom.noalloc:noalloc-plugin:0.0.9")
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    dependsOn(noallocPlugin)
    compilerOptions.freeCompilerArgs.addAll(
        noallocPlugin.files.map { "-Xplugin=${it.absolutePath}" },
    )
}
```

**Проверено на живом проекте:** с этим блоком `./gradlew compileKotlin` падает на нарушениях
и проходит на чистом коде. Никаких `kotlinCompilerPluginClasspath` — такой конфигурации
в Kotlin-плагине нет, `-Xplugin` с явным путём работает везде.

Проверка, что плагин реально подключился и версия совпала:

```bash
./gradlew compileKotlin --rerun-tasks 2>&1 | grep -i "noalloc:"
# пусто            -> версия совпала, плагин жив
# "ВНИМАНИЕ ..."   -> версии разошлись, проверки могут не выполняться
```

Проверка, что чекер действительно ловит нарушения (обязательный шаг при обновлении версии):

```kotlin
// киньте это в проект — сборка ОБЯЗАНА упасть
class Probe(val x: Int)
fun sink(p: Probe): Int = p.x
fun probeNoAlloc(n: Int): Long { val p = Probe(n); return sink(p).toLong() }
```

Если сборка не упала — плагин не работает, версии разошлись.

### Без Gradle — чистый kotlinc

```bash
kotlinc -Xplugin=noalloc-plugin-0.0.8.jar \
        -classpath noalloc-api-0.0.8.jar \
        src -d out
```

### Kotlin/Native

```bash
# аннотация как klib — собрать один раз из noalloc-api
konanc -p library -o noalloc-api noalloc-api/src/main/kotlin/noalloc/NoAlloc.kt

# прогон
konanc -Xplugin=noalloc-plugin-0.0.8.jar \
       -l noalloc-api.klib \
       -opt -o app App.kt
```

Или режим «без зависимостей вообще» — просто суффикс `NoAlloc` в имени, без `-l`:

```bash
konanc -Xplugin=noalloc-plugin-0.0.8.jar -opt -o app App.kt
```

Актуальная версия в реестре:

```bash
curl -s "http://nexus.xx/service/rest/v1/search?repository=caffeine&group=pw.binom.noalloc" \
  | grep -oE '"version":"[^"]+"'
```

## Три способа пометить функцию — ни один не требует артефакта в рантайме

| Способ | Пример | Что в рантайме |
|---|---|---|
| Суффикс имени | `fun hotNoAlloc(...)` | ничего, вообще без зависимостей |
| `@Suppress` | `@Suppress("NoAlloc")` | ничего (штатный `kotlin.Suppress`) |
| Аннотация | `@NoAlloc` | ничего (`Retention.BINARY`) |

> **⚠️ `@Suppress("NoAlloc")` НЕ отключает проверку — он её ВКЛЮЧАЕТ.**
>
> Название обманчиво, потому что совпадает со штатной аннотацией подавления. В этом плагине
> она означает «проверь меня»: `@Suppress("NoAlloc")` — третий способ **пометить функцию как
> гарантирующую отсутствие аллокаций**, наравне с `@NoAlloc` и суффиксом имени. Есть отдельный
> тест `Suppress NoAlloc тоже включает проверку`.
>
> Практическое следствие, на котором легко обжечься: попытка «заглушить» плагин через
> `@Suppress("NoAlloc")` подписывает метод под проверку и даёт обратный эффект.

Проверено: `strings` на собранном `kexe` — **0 вхождений** «NoAlloc»; бинарник с плагином
и без плагина **побитово идентичен** (`sha256` совпадает). Плагин не меняет кодогенерацию.

---

# Правила написания функций без аллокаций

Это главный раздел. Правила делятся на три группы: **что можно**, **что нельзя**,
**что делать вместо нельзя**.

## ✅ РАЗРЕШЕНО — пишите так

### 1. Арифметика и приведения примитивов

```kotlin
fun mixNoAlloc(n: Int, seed: Long): Long {
    var s = seed
    var i = 0
    while (i < n) {
        s = (s * 31L + i.toLong()) or 1L    // plus, times, or, toLong — всё на стеке
        s = s xor (s ushr 13)               // xor, ushr — на стеке
        i++                                 // это вызов Int.inc — тоже на стеке
    }
    return s
}
```

Разрешены: `+ - * / %`, `and or xor shl shr ushr`, `inc dec`, `compareTo`, `unaryMinus`,
приведения `toInt toLong toByte toShort toDouble toFloat toChar`, `Char.code`,
`floorDiv`, `mod`. Полный список — `AllocAnalysis.SAFE_CALLS` в исходниках.

### 2. Примитивные массивы: `get` / `set`

```kotlin
fun bufferNoAlloc(src: IntArray, dst: IntArray): Int {
    var acc = 0
    var i = 0
    while (i < src.size) {
        dst[i] = src[i] * 2      // IntArray.get / set — без боксинга
        acc += dst[i]
        i++
    }
    return acc
}
```

⚠️ **Массив должен быть создан СНАРУЖИ** функции: сам `IntArray(n)` — это аллокация.
Создавайте буферы заранее, на старте, и передавайте в горячую функцию аргументом.

### 3. `value class` — не аллокация

```kotlin
@JvmInline
value class Sample(val raw: Int)

fun scaleNoAlloc(s: Sample, k: Int): Int = s.raw * k    // нет заголовка объекта
```

Value class не имеет заголовка объекта и живёт на стеке (или в регистре). Конструктор
value class разрешён.

### 4. Локальный объект, который НЕ покидает кадр

```kotlin
class Point(val x: Int, val y: Int)

fun sumNoAlloc(n: Int): Long {
    var s = 0L
    var i = 0
    while (i < n) {
        val p = Point(i, i * 2)     // ← разрешено: p не убегает
        s += p.x.toLong() + p.y     // читаем только поля
        i++
    }
    return s
}
```

Плагин делает мини-escape-analysis: если объект создан в локальной `val` и дальше только
читаются его поля/вызываются методы, объект **не убегает** и бэкенд положит его на стек.
Проверено оракулом `-Xbinary=gc=noop`: RSS не растёт.

### 5. Вызов другой помеченной функции

```kotlin
fun innerNoAlloc(n: Int): Long = n.toLong() * 2

fun outerNoAlloc(n: Int): Long = innerNoAlloc(n) + 1   // маркер → маркер: законно
```

Отношение **одностороннее**: `@NoAlloc` может звать `@NoAlloc`, обычная функция может звать
`@NoAlloc`. Обратное — нельзя.

### 6. `inline`-функция с чистым телом

```kotlin
inline fun addOne(x: Int): Int = x + 1        // тело разберётся рекурсивно

fun useNoAlloc(n: Int): Int = addOne(n)       // вызова не останется — ошибки нет
```

Плагин разбирает тело inline-функции сам. Если тело чистое — молчит. Если аллоцирует —
ругается. Глубина рекурсии по inline ограничена 8.

### 7. Конкатенация только из литералов

```kotlin
fun constNoAlloc(n: Int): Long {
    var s = 0L; var i = 0
    while (i < n) { val t = "abc" + "def"; s += t.length; i++ }   // свернётся в константу
    return s
}
```

Если **все** куски конкатенации — литералы, компилятор свернёт строку на этапе компиляции,
аллокации не будет. Как только появляется переменная — это уже `StringBuilder`.

## ❌ ЗАПРЕЩЕНО — плагин завалит сборку

### 1. Конструктор обычного класса, объект которого убегает

```kotlin
fun badNoAlloc(n: Int): Long {
    val p = Point(n, n)
    return sink(p).toLong()           // ← объект передан наружу: ERROR
}

fun bad2NoAlloc(n: Int): Point = Point(n, n)     // ← возврат наружу: ERROR

var global: Point? = null
fun bad3NoAlloc(n: Int) { global = Point(n, n) } // ← запись в глобал: ERROR
```

Что считается «убеганием»: передача аргументом, возврат, запись в поле/глобал/чужую переменную.

### 2. Интерполяция строк и конкатенация с переменной

```kotlin
fun badNoAlloc(n: Int): Int {
    val s = "value=$n"        // ← StringBuilder: ERROR
    return s.length           // и length не поможет — аллокация уже случилась
}
```

Вместо этого: не форматировать строки в горячем такте. Числа возвращать как числа, логировать
снаружи.

### 3. Лямбды

```kotlin
fun badNoAlloc(n: Int): Int {
    val f = { x: Int -> x + n }    // ← объект-замыкание: ERROR
    return f(n)
}
```

Лямбда, захватывающая переменную, — это объект. Без захвата inline-функция может её
«съесть», но плагин консервативен: любой `FirAnonymousFunction` в теле — ошибка.

Вместо этого: `while` вместо `forEach`, явный цикл вместо `map`/`filter`, top-level функция
вместо замыкания.

### 4. Вызов непомеченной функции

```kotlin
fun helper(n: Int): Long = n.toLong() * 2

fun badNoAlloc(n: Int): Long = helper(n)     // ← helper не помечен: ERROR
```

Это самый частый случай и самая главная причина, почему плагин живой, но неудобный:
**стандартная библиотека не размечена** (тикет [KT-70994](https://youtrack.jetbrains.com/issue/KT-70994)).
Поэтому `println`, `Exception`, коллекции, `toString` — всё под запретом.

Что делать: пометить `helper` маркером (если он действительно чистый) либо вынести вызов за
пределы горячей функции.

### 5. Создание массива внутри функции

```kotlin
fun badNoAlloc(n: Int): Int {
    val tmp = IntArray(n)      // ← аллокация в куче: ERROR
    return tmp.size
}
```

Буферы создаются заранее и передаются аргументом.

### 6. `toString()`, `Pair`, `Triple`, боксинги

```kotlin
fun badNoAlloc(n: Int): Long {
    val p = Pair(n, n)          // ← ERROR
    return p.first.toLong() + n.toString().length.toLong()   // ← ERROR (toString)
}
```

`Int?` в дженерике, `Pair`, `Triple`, `toString` — всё это объекты в куче. В горячем такте
их нет.

## 🔧 Как переписать типичный код

| Плохо (аллоцирует) | Хорошо (без аллокаций) |
|---|---|
| `list.forEach { acc += it }` | `var i = 0; while (i < list.size) { acc += list[i]; i++ }` |
| `"value=$n"` | передать `n` числом, форматировать снаружи |
| `IntArray(n)` внутри | буфер аргументом, создан при инициализации |
| `val p = Pair(a, b)` | два отдельных параметра или `value class` |
| `helper()` непомеченный | пометить `helper` как `helperNoAlloc` или `@NoAlloc` |
| `map { it * 2 }` | цикл с записью в готовый `dst[i]` |
| `obj.toString()` | вернуть примитив, логировать снаружи |

## Как проверить, что функция действительно честная

Плагин проверяет статически, но оракул — рантайм. Собрать с выключенным GC и смотреть RSS:

```bash
konanc -opt -Xbinary=gc=noop -o app App.kt
./app.kexe          # RSS стоит на месте -> аллокаций нет
                    # RSS линейно растёт -> аллокация есть, плагин пропустил
```

Это единственная приёмка, которой можно верить: `gc=noop` не собирает ничего, память только
растёт, и рост виден в `Maximum resident set size`:

```bash
/usr/bin/time -f "RSS=%MkB" ./app.kexe
```

## Что проверяется — сводная таблица

| Конструкция | Вердикт |
|---|---|
| `Point(a, b)` не покидает кадр (только чтение полей) | молчим — стек |
| `Point(a, b)` → аргументом / возвратом / в глобал | **error** |
| `value class`, примитив, `IntArray.get/set` | молчим — стек |
| `IntArray(n)` внутри функции | **error** |
| `"v=$n"` (интерполяция) | **error** |
| `"abc" + "def"` (только литералы) | молчим — константа |
| лямбда | **error** |
| `inline fun f(x) = x + 1` (чистое тело) | молчим |
| `inline fun f(x) = x to x` (аллоцирует) | **error** |
| вызов без метки | **error** |
| `@NoAlloc` → `@NoAlloc` | молчим |
| `i++`, `toLong`, `xor`, `ushr`, `Int.plus` | молчим (whitelist) |

## Границы — читать обязательно

- **Whitelist ручной** (~60 функций): арифметика, приведения, примитивные массивы.
  Стандартная библиотека Kotlin **не размечена** — открытый тикет
  [KT-70994](https://youtrack.jetbrains.com/issue/KT-70994). Пока он открыт, из
  `@NoAlloc`-функции нельзя позвать `println`, `Exception`, коллекции.
- **Escape analysis локальный**: один кадр. Межфункциональный escape не отслеживается —
  там всегда error. Консерватизм осознанный: ошибиться в сторону «запретить» можно,
  в сторону «разрешить» — нельзя.
- **Проверка обещания, а не доказательство.** Плагин статически доказывает отсутствие
  аллокаций в теле. Что соседний поток не дёрнет `GC.collect()` посреди твоей функции —
  он не гарантирует: это рантайм-свойство, лечится `GC.disable()` на критическом участке.
- **Только `-opt`.** В дебажной сборке Kotlin/Native escape analysis не работает вовсе —
  объект честно уйдёт в кучу, и никакая аннотация этого не изменит.
- **IDE-подсветки нет** — нужен отдельный IntelliJ-плагин с тем же чекером.

## Сборка из исходников

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
./gradlew :noalloc-plugin:test
./gradlew publish -Pversion=<tag> -Pbinom.repo.user=$USER -Pbinom.repo.password=$PASS
```

## Статус

`0.0.8` — alpha. Собран под **Kotlin 2.4.21**. API аннотации стабильно, набор проверок будет
расширяться по мере разметки stdlib.

## Лицензия

MIT

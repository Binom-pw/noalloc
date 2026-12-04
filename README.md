# noalloc — compile-time no-allocation checks

K2 compiler plugin for Kotlin: mark a function as "no heap allocations for GC" — the compiler
verifies the promise and **fails the build** if it finds an allocation.

Works in the JVM compiler (`kotlinc`) and in **Kotlin/Native** (`konanc`).

```
error: конструктор Point создаёт объект в куче (не value class и не inline)
       val p = Point(n, n)
               ^^^^^^^^^^^
```

> ⚠️ Diagnostics and the version-guard warning are printed **in Russian** — the plugin's
> audience is a Russian-speaking team. The message text is stable, the diagnostic ID is
> `NO_ALLOC_VIOLATION` if you need to match it programmatically.

> **Language**: English | [Русский](./README.ru.md)

## ⚠️ First — about the compiler version. This is a compiler plugin, and it matters

**You understand it correctly: the plugin is tightly bound to the compiler version.** It works
through `FIR` (Frontend Intermediate Representation) — an internal JetBrains API that is **not
stable** and changes between minor releases.

What this means in practice (measured, not guessed):

| Kotlin version | Plugin behaviour |
|---|---|
| **2.4.21** (target) | works: catches violations, fails the build |
| 2.4.20 | works (verified on a real build) |
| 2.4.10 | **silently does nothing** — exit 0, zero diagnostics |
| 2.4.0 | **silently does nothing** — exit 0, zero diagnostics |
| 2.3.10 | fails to load: `NoClassDefFoundError: ExtensionPointDescriptor` |

**The worst case is not a crash, it is silence.** On 2.4.0/2.4.10 the plugin loads without error,
but `FirAdditionalCheckersExtension` is never invoked. Green build, no guarantee. That is why the
plugin has a built-in version guard: on mismatch it prints to the compiler's stderr

```
noalloc: ВНИМАНИЕ — плагин собран под Kotlin 2.4.21, а компилятор — 2.4.0.
FIR-API нестабилен: проверки @NoAlloc могут НЕ ВЫПОЛНЯТЬСЯ.
Сборка пройдёт зелёной, но гарантии не будет.
```

**Rule:** the Kotlin version in your project must **exactly match** the version the plugin was
built for. Upgrading Kotlin — rebuild the plugin and run its tests. The version a given jar was
built for is recorded in `pom.xml` and in `NoAllocBuildInfo.BUILT_FOR`.

## Why

A hot path (audio callback, AR frame, realtime DSP) cannot tolerate GC pauses. Kotlin/Native
already places objects on the stack via escape analysis, but it does so **silently and
best-effort**: debug builds don't do it at all, no guarantees, no diagnostics. The plugin turns
that optimization into a **contract**.

## Installation

Published to the internal **Nexus** (`caffeine`), version `0.0.7`. Group — `pw.binom.noalloc`.

```kotlin
// build.gradle.kts
plugins { kotlin("jvm") version "2.4.21" }   // version MUST match the plugin build

repositories {
    maven {
        url = uri("http://nexus.xx/repository/caffeine/")   // nexus.xx = 192.168.76.117
        isAllowInsecureProtocol = true                       // plain HTTP
    }
    mavenCentral()
}

// Dedicated configuration for the plugin jar: needed by the compiler, not the runtime.
val noallocPlugin: Configuration by configurations.creating

dependencies {
    // Annotation — compile-time only, never reaches runtime (Retention.BINARY).
    compileOnly("pw.binom.noalloc:noalloc-api:0.0.7")
    // The plugin itself — compiler-only too.
    noallocPlugin("pw.binom.noalloc:noalloc-plugin:0.0.7")
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    dependsOn(noallocPlugin)
    compilerOptions.freeCompilerArgs.addAll(
        noallocPlugin.files.map { "-Xplugin=${it.absolutePath}" },
    )
}
```

**Verified on a live project:** with this block `./gradlew compileKotlin` fails on violations
and passes on clean code. There is no `kotlinCompilerPluginClasspath` — no such configuration
exists in the Kotlin plugin; an explicit `-Xplugin` path works everywhere.

Confirming the plugin is actually wired up and the version matches:

```bash
./gradlew compileKotlin --rerun-tasks 2>&1 | grep -i "noalloc:"
# empty            -> versions match, plugin alive
# "ВНИМАНИЕ ..."   -> versions diverged, checks may not run
```

Confirming the checker catches violations (mandatory step on every version bump):

```kotlin
// drop this into the project — the build MUST fail
class Probe(val x: Int)
fun sink(p: Probe): Int = p.x
fun probeNoAlloc(n: Int): Long { val p = Probe(n); return sink(p).toLong() }
```

If the build did not fail, the plugin is not working — versions diverged.

### Without Gradle — plain kotlinc

```bash
kotlinc -Xplugin=noalloc-plugin-0.0.7.jar \
        -classpath noalloc-api-0.0.7.jar \
        src -d out
```

### Kotlin/Native

```bash
# annotation as klib — build once from noalloc-api
konanc -p library -o noalloc-api noalloc-api/src/main/kotlin/noalloc/NoAlloc.kt

# run
konanc -Xplugin=noalloc-plugin-0.0.7.jar \
       -l noalloc-api.klib \
       -opt -o app App.kt
```

Or the "zero dependencies" mode — just the `NoAlloc` name suffix, no `-l`:

```bash
konanc -Xplugin=noalloc-plugin-0.0.7.jar -opt -o app App.kt
```

Latest version in the registry:

```bash
curl -s "http://nexus.xx/service/rest/v1/search?repository=caffeine&group=pw.binom.noalloc" \
  | grep -oE '"version":"[^"]+"'
```

## Three ways to mark a function — none needs a runtime artifact

| Way | Example | Runtime footprint |
|---|---|---|
| Name suffix | `fun hotNoAlloc(...)` | none, zero dependencies |
| `@Suppress` | `@Suppress("NoAlloc")` | none (stock `kotlin.Suppress`) |
| Annotation | `@NoAlloc` | none (`Retention.BINARY`) |

Verified: `strings` on the produced `kexe` — **0 occurrences** of "NoAlloc"; the binary built
with and without the plugin is **bit-for-bit identical** (matching `sha256`). The plugin does
not touch codegen.

---

# Rules for writing allocation-free functions

This is the main section. Rules fall into three groups: **allowed**, **forbidden**,
**what to do instead**.

## ✅ ALLOWED — write it this way

### 1. Primitive arithmetic and conversions

```kotlin
fun mixNoAlloc(n: Int, seed: Long): Long {
    var s = seed
    var i = 0
    while (i < n) {
        s = (s * 31L + i.toLong()) or 1L    // plus, times, or, toLong — all on the stack
        s = s xor (s ushr 13)               // xor, ushr — on the stack
        i++                                 // this is Int.inc — also on the stack
    }
    return s
}
```

Allowed: `+ - * / %`, `and or xor shl shr ushr`, `inc dec`, `compareTo`, `unaryMinus`,
conversions `toInt toLong toByte toShort toDouble toFloat toChar`, `Char.code`,
`floorDiv`, `mod`. Full list — `AllocAnalysis.SAFE_CALLS` in the sources.

### 2. Primitive arrays: `get` / `set`

```kotlin
fun bufferNoAlloc(src: IntArray, dst: IntArray): Int {
    var acc = 0
    var i = 0
    while (i < src.size) {
        dst[i] = src[i] * 2      // IntArray.get / set — no boxing
        acc += dst[i]
        i++
    }
    return acc
}
```

⚠️ **The array must be created OUTSIDE** the function: `IntArray(n)` itself is an allocation.
Pre-allocate buffers at startup and pass them into the hot function as arguments.

### 3. `value class` — not an allocation

```kotlin
@JvmInline
value class Sample(val raw: Int)

fun scaleNoAlloc(s: Sample, k: Int): Int = s.raw * k    // no object header
```

A value class has no object header and lives on the stack (or in a register). Its constructor
is allowed.

### 4. A local object that does NOT escape the frame

```kotlin
class Point(val x: Int, val y: Int)

fun sumNoAlloc(n: Int): Long {
    var s = 0L
    var i = 0
    while (i < n) {
        val p = Point(i, i * 2)     // ← allowed: p does not escape
        s += p.x.toLong() + p.y     // reading fields only
        i++
    }
    return s
}
```

The plugin runs a mini escape analysis: if an object is created in a local `val` and only its
fields are read / methods called, the object **does not escape** and the backend puts it on the
stack. Verified with the `-Xbinary=gc=noop` oracle: RSS stays flat.

### 5. Calling another marked function

```kotlin
fun innerNoAlloc(n: Int): Long = n.toLong() * 2

fun outerNoAlloc(n: Int): Long = innerNoAlloc(n) + 1   // marked → marked: legal
```

The relation is **one-way**: `@NoAlloc` may call `@NoAlloc`, a regular function may call
`@NoAlloc`. The reverse is forbidden.

### 6. An `inline` function with a clean body

```kotlin
inline fun addOne(x: Int): Int = x + 1        // body is analysed recursively

fun useNoAlloc(n: Int): Int = addOne(n)       // no call remains — no error
```

The plugin analyses the inline body itself. Clean body — silent. Allocates — error. Inline
recursion depth is capped at 8.

### 7. Concatenation of literals only

```kotlin
fun constNoAlloc(n: Int): Long {
    var s = 0L; var i = 0
    while (i < n) { val t = "abc" + "def"; s += t.length; i++ }   // folded into a constant
    return s
}
```

If **all** parts are literals, the compiler folds the string at compile time — no allocation.
As soon as a variable appears, it becomes a `StringBuilder`.

## ❌ FORBIDDEN — the plugin fails the build

### 1. A regular class constructor whose object escapes

```kotlin
fun badNoAlloc(n: Int): Long {
    val p = Point(n, n)
    return sink(p).toLong()           // ← object passed out: ERROR
}

fun bad2NoAlloc(n: Int): Point = Point(n, n)     // ← returned out: ERROR

var global: Point? = null
fun bad3NoAlloc(n: Int) { global = Point(n, n) } // ← stored in a global: ERROR
```

What counts as "escaping": passing as an argument, returning, storing into a field/global/foreign
variable.

### 2. String interpolation, concatenation with a variable

```kotlin
fun badNoAlloc(n: Int): Int {
    val s = "value=$n"        // ← StringBuilder: ERROR
    return s.length           // and length does not help — the allocation already happened
}
```

Instead: do not format strings in the hot path. Return numbers as numbers, log outside.

### 3. Lambdas

```kotlin
fun badNoAlloc(n: Int): Int {
    val f = { x: Int -> x + n }    // ← closure object: ERROR
    return f(n)
}
```

A lambda that captures a variable is an object. Without capture an inline function may swallow
it, but the plugin is conservative: any `FirAnonymousFunction` in the body is an error.

Instead: `while` instead of `forEach`, an explicit loop instead of `map`/`filter`, a top-level
function instead of a closure.

### 4. Calling an unmarked function

```kotlin
fun helper(n: Int): Long = n.toLong() * 2

fun badNoAlloc(n: Int): Long = helper(n)     // ← helper is not marked: ERROR
```

This is the most common case and the main reason the plugin is alive but not always convenient:
**the standard library is not annotated** ([KT-70994](https://youtrack.jetbrains.com/issue/KT-70994)).
So `println`, `Exception`, collections, `toString` are all off-limits.

What to do: mark `helper` (if it really is clean) or move the call out of the hot function.

### 5. Allocating an array inside the function

```kotlin
fun badNoAlloc(n: Int): Int {
    val tmp = IntArray(n)      // ← heap allocation: ERROR
    return tmp.size
}
```

Buffers are pre-allocated and passed as arguments.

### 6. `toString()`, `Pair`, `Triple`, boxing

```kotlin
fun badNoAlloc(n: Int): Long {
    val p = Pair(n, n)          // ← ERROR
    return p.first.toLong() + n.toString().length.toLong()   // ← ERROR (toString)
}
```

`Int?` in a generic, `Pair`, `Triple`, `toString` — all heap objects. No place for them in a hot
path.

## 🔧 Rewriting typical code

| Bad (allocates) | Good (allocation-free) |
|---|---|
| `list.forEach { acc += it }` | `var i = 0; while (i < list.size) { acc += list[i]; i++ }` |
| `"value=$n"` | pass `n` as a number, format outside |
| `IntArray(n)` inside | buffer as an argument, created at init |
| `val p = Pair(a, b)` | two separate parameters or a `value class` |
| unmarked `helper()` | mark it `helperNoAlloc` or `@NoAlloc` |
| `map { it * 2 }` | a loop writing into a ready `dst[i]` |
| `obj.toString()` | return a primitive, log outside |

## Verifying a function really is clean

The plugin checks statically; the oracle is runtime. Build with GC disabled and watch RSS:

```bash
konanc -opt -Xbinary=gc=noop -o app App.kt
./app.kexe          # flat RSS    -> no allocations
                    # growing RSS -> an allocation slipped through
```

The only acceptance test worth trusting: `gc=noop` collects nothing, memory only grows, and the
growth shows up in `Maximum resident set size`:

```bash
/usr/bin/time -f "RSS=%MkB" ./app.kexe
```

## What is checked — summary

| Construct | Verdict |
|---|---|
| `Point(a, b)` does not escape (fields read only) | silent — stack |
| `Point(a, b)` → argument / return / global | **error** |
| `value class`, primitive, `IntArray.get/set` | silent — stack |
| `IntArray(n)` inside a function | **error** |
| `"v=$n"` (interpolation) | **error** |
| `"abc" + "def"` (literals only) | silent — constant |
| lambda | **error** |
| `inline fun f(x) = x + 1` (clean body) | silent |
| `inline fun f(x) = x to x` (allocates) | **error** |
| call without a mark | **error** |
| `@NoAlloc` → `@NoAlloc` | silent |
| `i++`, `toLong`, `xor`, `ushr`, `Int.plus` | silent (whitelist) |

## Limitations — must read

- **Hand-written whitelist** (~60 functions): arithmetic, conversions, primitive arrays. The
  Kotlin standard library is **not annotated** — open ticket
  [KT-70994](https://youtrack.jetbrains.com/issue/KT-70994). While it is open, an `@NoAlloc`
  function cannot call `println`, `Exception`, or collections.
- **Local escape analysis only**: a single frame. Cross-function escape is not tracked — always
  an error there. Deliberate conservatism: false negatives are acceptable, false positives are not.
- **Promise verification, not proof.** The plugin statically proves absence of allocations in the
  body. It does not guarantee that another thread won't trigger `GC.collect()` mid-function —
  that is a runtime property, handled by `GC.disable()` on the critical section.
- **`-opt` only.** In debug builds Kotlin/Native does no escape analysis at all — the object goes
  to the heap and no annotation changes that.
- **No IDE highlighting** — needs a separate IntelliJ plugin with the same checker.

## Building from source

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
./gradlew :noalloc-plugin:test
./gradlew publish -Pversion=<tag> -Pbinom.repo.user=$USER -Pbinom.repo.password=$PASS
```

## Status

`0.0.7` — alpha. Built for **Kotlin 2.4.21**. The annotation API is stable; the checker set will
grow as stdlib gets annotated.

## License

MIT

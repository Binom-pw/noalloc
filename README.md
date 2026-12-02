# noalloc — compile-time no-allocation checks for Kotlin

K2 compiler plugin: mark a function as "no heap allocations for GC" — the compiler verifies the
promise and **fails the build** if it finds an allocation.

Works in the JVM compiler (`kotlinc`) and in **Kotlin/Native** (`konanc`).

```
error: конструктор Point создаёт объект в куче (не value class и не inline)
       val p = Point(n, n)
               ^^^^^^^^^^^
```

> **Language**: English | [Русский](./README.ru.md)

## Why

A hot path (audio callback, AR frame, realtime DSP) cannot tolerate GC pauses. Kotlin/Native
already places objects on the stack via escape analysis, but it does so **silently and
best-effort**: debug builds don't do it at all, no guarantees, no diagnostics. This plugin turns
that optimization into a **contract**.

## Installation

Published to the internal **Nexus** (`caffeine`), version `0.0.2`. Group — `pw.binom.noalloc`.

```kotlin
repositories {
    maven {
        url = "http://192.168.76.117/repository/caffeine/"   // 192.168.76.117
        isAllowInsecureProtocol = true                 // plain HTTP
    }
}

dependencies {
    compileOnly("pw.binom.noalloc:noalloc-api:0.0.2")   // annotation only, never reaches runtime
}
```

Plugin wiring (Kotlin DSL):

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

## Three ways to mark a function — none needs a runtime artifact

| Way | Example | Runtime footprint |
|---|---|---|
| Name suffix | `fun hotNoAlloc(...)` | none, zero dependencies |
| `@Suppress` | `@Suppress("NoAlloc")` | none (stock `kotlin.Suppress`) |
| Annotation | `@NoAlloc` | none (`Retention.BINARY`) |

Verified: `strings` on the produced `kexe` — **0 occurrences** of "NoAlloc"; the binary built
with and without the plugin is **bit-for-bit identical** (matching `sha256`). The plugin does
not touch codegen.

## What is checked

| Construct | Verdict |
|---|---|
| `Point(a, b)` that does **not** escape the frame (fields read only) | silent — backend puts it on the stack |
| `Point(a, b)` passed as argument / returned / stored in a global | **error** |
| `value class`, primitives, `IntArray.get/set` | silent — stack |
| `"v=$n"` (string interpolation) | **error** |
| `"abc" + "def"` (literals only) | silent — constant-folded |
| lambda | **error** |
| `inline fun f(x) = x + 1` (clean body) | silent — body analysed recursively |
| `inline fun f(x) = x to x` (allocates) | **error** |
| call to an unmarked function | **error** |
| `@NoAlloc` → `@NoAlloc` | silent, one-way relation |
| `i++`, `toLong`, `xor`, `ushr`, `Int.plus` | silent (whitelist) |

## Limitations — must read

- **Hand-written whitelist** (~60 functions): arithmetic, conversions, primitive arrays. The
  Kotlin standard library is **not annotated** — that is the open JetBrains ticket
  [KT-70994](https://youtrack.jetbrains.com/issue/KT-70994). While it is open, an
  `@NoAlloc` function cannot call `println`, `Exception`, or collections — only whitelisted or
  self-marked code.
- **Local escape analysis only**: a single frame. Cross-function escape is not tracked — always
  an error there. Deliberate conservatism: false negatives are acceptable, false positives are not.
- **Promise verification, not proof.** The plugin statically proves absence of allocations in the
  body. It does not guarantee that another thread won't trigger `GC.collect()` in the middle of
  your function — that is a runtime property, handled by `GC.disable()` on the critical section.
- **`-opt` only.** In debug builds Kotlin/Native does no escape analysis at all — the object
  goes to the heap and no annotation changes that.
- **No IDE highlighting** — needs a separate IntelliJ plugin with the same checker.

## Verifying a function really is clean

The plugin checks statically; the oracle is runtime. Build with GC disabled and watch RSS:

```bash
konanc -opt -Xbinary=gc=noop -o app App.kt
./app.kexe          # flat RSS   -> no allocations
                    # growing RSS -> allocation slipped through
```

## Building from source

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
./gradlew :noalloc-plugin:test
./gradlew publish -Pversion=<tag> -Pbinom.repo.user=$USER -Pbinom.repo.password=$PASS
```

## Status

`0.0.2` — alpha. The annotation API is stable; the checker set will grow as stdlib gets annotated.

## License

MIT

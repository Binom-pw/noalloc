# noalloc — compile-time no-allocation checks

A K2 compiler plugin for Kotlin. You mark a function as "no heap allocations under GC
in this body" — the compiler verifies the promise and **fails the build** if it finds
an allocation.

Works in the JVM compiler (`kotlinc`) and in **Kotlin/Native** (`konanc`).

```
error: constructor Point creates a heap object (not a value class, not inline)
       val p = Point(n, n)
               ^^^^^^^^^^^
```

> **Language**: [Русский](./README.ru.md) | English

---

## Table of contents

- [What this is](#what-this-is)
- [Why](#why)
- [⚠️ Read this first: the plugin is bound to a Kotlin version](#-read-this-first-the-plugin-is-bound-to-a-kotlin-version)
- [Which artifact do I need?](#which-artifact-do-i-need)
- [Connecting (consumer)](#connecting-consumer)
- [Kotlin/Native](#kotlin-native)
- [Three ways to mark a function](#three-ways-to-mark-a-function)
- [Rules for writing allocation-free functions](#rules-for-writing-allocation-free-functions)
- [How to verify the function is truly honest](#how-to-verify-the-function-is-truly-honest)
- [Releasing (maintainer)](#releasing-maintainer)
- [Multi-version support](#multi-version-support)
- [Status](#status)
- [License](#license)

---

## What this is

Two artifacts:

| Artifact | What it is | Who needs it |
|---|---|---|
| `noalloc-gradle-plugin` | Gradle wrapper: applies the compiler plugin to every Kotlin compilation automatically. | **you**, in `plugins { }` |
| `noalloc-plugin` | The compiler plugin itself. The Gradle wrapper injects it via `-Xplugin=`; with plain `kotlinc`/`konanc` you pass it yourself. | pulled in by the wrapper, never by hand |

There is **no annotation artifact**: the check is enabled by the `NoAlloc` name suffix,
by `@Suppress("NoAlloc")`, or — for code written against the old `noalloc-api` (≤ 0.0.12) —
by the `@NoAlloc` annotation, which the checker still recognises by class id.

The plugin is **not** a runtime dependency. It is not needed by the consumers of your
library, and it does not belong in their classpath. It is a build-time instrument.

## Why

A hot loop (audio callback, AR frame, realtime DSP) cannot tolerate GC pauses.
Kotlin/Native already places objects on the stack via escape analysis, but it does so
**silently and best-effort**: it does not do it at all in debug builds, gives no
guarantees, and emits no diagnostics. The plugin turns that optimisation into a
**contract**.

The most common case where this pays off in practice: a getter or a bind method in a
hot loop that allocates a capturing lambda on every call. One extra object per row of
a result set, six or seven per inserted row. Under `@NoAlloc` such code stops
compiling, and you rewrite it without the lambda. That is the whole point.

## ⚠️ Read this first: the plugin is bound to a Kotlin version

The plugin works through `FIR` (Frontend Intermediate Representation) — a JetBrains
internal API that is **not stable** and changes between minor versions.

What this means in practice (measured, not assumed):

| Kotlin version | Plugin behaviour |
|---|---|
| matched to the build | works: catches violations, fails the build |
| one minor off | **silently does nothing** — exit 0, zero diagnostics |
| older major | crashes on load: `NoClassDefFoundError: ExtensionPointDescriptor` |

**The worst case is not a crash, it is silence.** The plugin loads without an error,
`FirAdditionalCheckersExtension` is never called, the build goes green, and there is no
guarantee. That is why the plugin carries a version guard: on mismatch it prints to the
compiler's stderr

```
noalloc: WARNING — plugin built for Kotlin 2.4.20, compiler is 2.5.0.
FIR API is unstable: @NoAlloc checks may NOT RUN.
The build will pass green, but there will be no guarantee.
```

**Rule:** the Kotlin version in the project must **match exactly** the version the
artifact was built for. See [Multi-version support](#multi-version-support) for the
version scheme.

## Which artifact do I need?

| Artifact | Audience | Where |
|---|---|---|
| `noalloc-gradle-plugin` | **every consumer** — one line in `plugins { }` | Maven Central |
| `noalloc-plugin` | **only you**, if you are building the plugin itself, or drive `kotlinc` by hand | this repository |

## Connecting (consumer)

One line. The Gradle wrapper makes the compiler plugin part of every Kotlin
compilation — jvm, native, metadata — with no configurations and no
`freeCompilerArgs`:

```kotlin
plugins {
    kotlin("jvm") version "<kotlin>"
    id("pw.binom.noalloc") version "<noalloc>"
}
```

The version of the injected `noalloc-plugin` artifact is generated from the same
number as the wrapper itself at build time — the two can never diverge.

<details>
<summary>Plain kotlinc / konanc, without Gradle</summary>

```bash
kotlinc -Xplugin=noalloc-plugin-<version>.jar App.kt
```

Or the "no dependencies at all" mode — just the `NoAlloc` suffix in the name.
Marking by name suffix works **without any artifact on the classpath**.
</details>

**Verified on a live project:** with this line `./gradlew compileKotlin` fails on
violations and passes on clean code.

### Verifying the plugin actually loaded

```bash
./gradlew compileKotlin --rerun-tasks 2>&1 | grep -i "noalloc:"
# empty            -> versions match, plugin is alive
# "WARNING ..."    -> versions diverged, checks may not run
```

### Verifying the checker actually catches violations (mandatory when updating)

Throw this into the project — the build **must** fail:

```kotlin
class Probe(val x: Int)
fun sink(p: Probe): Int = p.x
fun probeNoAlloc(n: Int): Long { val p = Probe(n); return sink(p).toLong() }
```

If the build does not fail, the plugin is not working and the versions diverged.
Connecting a plugin without this step proves nothing.

## Kotlin/Native

The Gradle wrapper covers native targets automatically (the same compiler plugin
runs in `konanc`). By hand:

```bash
konanc -Xplugin=noalloc-plugin-<version>.jar -opt -o app App.kt
```

Marking by name suffix works **without any artifact on the classpath**. That is the
cheapest way to use the plugin in a project that cannot add dependencies.

## Three ways to mark a function

| Way | Example | What ends up in the runtime |
|---|---|---|
| Name suffix | `fun hotNoAlloc(...)` | nothing, no dependencies at all |
| `@Suppress` | `@Suppress("NoAlloc")` | nothing (the standard `kotlin.Suppress`) |
| Annotation | `@NoAlloc` | nothing — legacy of `noalloc-api` (≤ 0.0.12), still recognised |

> **⚠️ `@Suppress("NoAlloc")` does NOT disable the check — it ENABLES it.**
>
> The name is misleading because it matches the standard suppression annotation. In this
> plugin it means "check me": `@Suppress("NoAlloc")` is the third way to **mark a function
> as guaranteeing no allocations**, on par with `@NoAlloc` and the name suffix. There is a
> dedicated test `Suppress NoAlloc also enables the check`.
>
> A practical consequence that is easy to trip over: trying to "mute" the plugin via
> `@Suppress("NoAlloc")` signs the method up for the check and does the opposite.

Verified: `strings` on a built `kexe` shows **0 occurrences** of "NoAlloc"; the binary
with and without the plugin is **bit-identical** (`sha256` matches). The plugin does not
change code generation.

---

# Rules for writing allocation-free functions

This is the main section. The rules split into three groups: **what is allowed**,
**what is forbidden**, **what to do instead**.

## ✅ ALLOWED — write like this

### 1. Primitive arithmetic and casts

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
casts `toInt toLong toByte toShort toDouble toFloat toChar`, `Char.code`,
`floorDiv`, `mod`. The full list is `AllocAnalysis.SAFE_CALLS` in the sources.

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

⚠️ **The array must be created OUTSIDE the function**: `IntArray(n)` itself is an
allocation. Create buffers up front, at init time, and pass them into the hot function.

### 3. `value class` — not an allocation

```kotlin
@JvmInline
value class Sample(val raw: Int)

fun scaleNoAlloc(s: Sample, k: Int): Int = s.raw * k    // no object header
```

A value class has no object header and lives on the stack (or in a register). Its
constructor is allowed.

### 4. A local object that does NOT escape the frame

```kotlin
class Point(val x: Int, val y: Int)

fun sumNoAlloc(n: Int): Long {
    var s = 0L
    var i = 0
    while (i < n) {
        val p = Point(i, i * 2)     // ← allowed: p does not escape
        s += p.x.toLong() + p.y     // we only read its fields
        i++
    }
    return s
}
```

The plugin does a mini escape analysis: if an object is created in a local `val` and
afterwards only its fields are read / methods called, the object **does not escape** and
the backend puts it on the stack. Verified with the `-Xbinary=gc=noop` oracle: RSS does
not grow.

### 5. Calling another marked function

```kotlin
fun innerNoAlloc(n: Int): Long = n.toLong() * 2

fun outerNoAlloc(n: Int): Long = innerNoAlloc(n) + 1   // marker → marker: legal
```

The relation is **one-directional**: `@NoAlloc` may call `@NoAlloc`, an ordinary function
may call `@NoAlloc`. The reverse is not allowed.

### 6. An `inline` function with a clean body

```kotlin
inline fun addOne(x: Int): Int = x + 1        // body is analysed recursively

fun useNoAlloc(n: Int): Int = addOne(n)       // no call remains — no error
```

The plugin analyses the inline body itself. Clean body — silence. Allocating body — an
error. Inline recursion depth is capped at 8.

### 7. Concatenation of literals only

```kotlin
fun constNoAlloc(n: Int): Long {
    var s = 0L; var i = 0
    while (i < n) { val t = "abc" + "def"; s += t.length; i++ }   // folded into a constant
    return s
}
```

If **every** piece of the concatenation is a literal, the compiler folds the string at
compile time and there is no allocation. As soon as a variable appears, it is a
`StringBuilder`.

## ❌ FORBIDDEN — the plugin fails the build

### 1. A constructor of a regular class whose object escapes

```kotlin
fun badNoAlloc(n: Int): Long {
    val p = Point(n, n)
    return sink(p).toLong()           // ← object passed outside: ERROR
}

fun bad2NoAlloc(n: Int): Point = Point(n, n)     // ← returned outside: ERROR

var global: Point? = null
fun bad3NoAlloc(n: Int) { global = Point(n, n) } // ← written to a global: ERROR
```

What counts as escaping: passing as an argument, returning, writing to a field / global /
someone else's variable.

### 2. String interpolation and concatenation with a variable

```kotlin
fun badNoAlloc(n: Int): Int {
    val s = "value=$n"        // ← StringBuilder: ERROR
    return s.length           // length does not help — the allocation already happened
}
```

Instead: do not format strings in the hot loop. Return numbers as numbers, log outside.

### 3. Lambdas

```kotlin
fun badNoAlloc(n: Int): Int {
    val f = { x: Int -> x + n }    // ← closure object: ERROR
    return f(n)
}
```

A lambda that captures a variable is an object. Without capture an inline function can
"swallow" it, but the plugin is conservative: any `FirAnonymousFunction` in the body is
an error.

Instead: `while` instead of `forEach`, an explicit loop instead of `map`/`filter`, a
top-level function instead of a closure.

### 4. Calling an unmarked function

```kotlin
fun helper(n: Int): Long = n.toLong() * 2

fun badNoAlloc(n: Int): Long = helper(n)     // ← helper is not marked: ERROR
```

This is the most frequent case and the main reason the plugin is alive but inconvenient:
**the standard library is not annotated** (ticket
[KT-70994](https://youtrack.jetbrains.com/issue/KT-70994)). So `println`, `Exception`,
collections, `toString` — all forbidden.

What to do: mark `helper` with the marker (if it is genuinely clean) or move the call out
of the hot function.

### 5. Creating an array inside a function

```kotlin
fun badNoAlloc(n: Int): Int {
    val tmp = IntArray(n)      // ← heap allocation: ERROR
    return tmp.size
}
```

Buffers are created up front and passed as arguments.

### 6. `toString()`, `Pair`, `Triple`, boxing

```kotlin
fun badNoAlloc(n: Int): Long {
    val p = Pair(n, n)          // ← ERROR
    return p.first.toLong() + n.toString().length.toLong()   // ← ERROR (toString)
}
```

`Int?` in a generic, `Pair`, `Triple`, `toString` — all heap objects. They have no place
in a hot loop.

### 7. Throwing an exception

```kotlin
fun guardedNoAlloc(n: Int): Long {
    if (n < 0) throw IllegalArgumentException("negative")   // ← ERROR
    return n.toLong()
}
```

Creating an exception is an allocation. This means **safety checks cannot live inside a
marked function**: validate arguments outside, mark the pure part. This is a real
limitation, not a bug: there is no way to both throw and allocate nothing.

## 🔧 How to rewrite typical code

| Bad (allocates) | Good (no allocations) |
|---|---|
| `list.forEach { acc += it }` | `var i = 0; while (i < list.size) { acc += list[i]; i++ }` |
| `"value=$n"` | pass `n` as a number, format outside |
| `IntArray(n)` inside | buffer as an argument, created at init |
| `val p = Pair(a, b)` | two separate parameters or a `value class` |
| unmarked `helper()` | mark `helper` as `helperNoAlloc` or `@NoAlloc` |
| `map { it * 2 }` | a loop writing into a prepared `dst[i]` |
| `obj.toString()` | return a primitive, log outside |
| a capturing lambda as an argument | hoist the check/params out, call the primitive directly |

## How to verify the function is truly honest

The plugin checks statically, but the oracle is the runtime. Build with GC disabled and
watch RSS:

```bash
konanc -opt -Xbinary=gc=noop -o app App.kt
./app.kexe          # RSS flat -> no allocations
                    # RSS grows linearly -> there is an allocation the plugin missed
```

This is the only acceptance check you can trust: `gc=noop` collects nothing, memory only
grows, and the growth is visible in `Maximum resident set size`:

```bash
/usr/bin/time -f "RSS=%MkB" ./app.kexe
```

## Releasing (maintainer)

Publication goes to **Maven Central**, triggered by a tag.

```bash
./gradlew test                                       # fixtures through a real K2JVMCompiler
git tag 0.1.0
git push origin 0.1.0
```

The workflow `.github/workflows/release.yml` runs tests, verifies the test count from
XML, imports the GPG key, and publishes both artifacts (`noalloc-plugin` and
`noalloc-gradle-plugin` + its plugin marker).

Required repository secrets:

| Secret | What it is |
|---|---|
| `CENTRAL_USERNAME` | Sonatype / Central Portal username |
| `CENTRAL_PASSWORD` | Sonatype / Central Portal token |
| `GPG_PRIVATE_KEY` | armoured private key |
| `GPG_PASSWORD` | key passphrase |
| `GPG_KEY_ID` | key ID |

## Multi-version support

**The plugin must exist for every Kotlin version you use.** The FIR API is unstable,
so one artifact cannot serve several compiler versions.

Supported versions are set by the CI matrix: **2.4.20, 2.4.21, 2.5.0**.

### One codebase, many builds — no branches

The plugin code does **not** depend on the Kotlin version: the same source passes all
tests under all three versions (verified). Only the compiler version the plugin is built
against matters.

So branches are unnecessary. The version comes as a build parameter:

```bash
./gradlew :noalloc-plugin:test -PkotlinVersion=2.4.20
./gradlew publish -PkotlinVersion=2.4.20 -Pversion=0.0.10-kotlin2.4.20
```

`-PkotlinVersion` does two things at once:

1. substitutes the compiler version into `libs.versions.toml`;
2. generates `NoAllocBuildInfo.BUILT_FOR` from the same value.

**A mismatch between "built for" and "declared" is physically impossible** — one number
sets both. Previously this was a constant in the source, and it could be forgotten;
now it is not there.

### Hotfix — one commit

```bash
# fix in main
git commit -am "fix: ..."
git push

# CI runs the matrix and publishes every artifact
git tag 0.0.11 && git push origin 0.0.11
```

A single release run publishes all of them:

```
0.0.11-kotlin2.4.20
0.0.11-kotlin2.4.21
0.0.11               <- for the newest (2.5.0), no suffix
```

No cherry-picks, no "don't forget the second branch".

### Adding a new Kotlin version

One line in the matrix of `.github/workflows/build.yml` and `release.yml`:

```yaml
matrix:
  kotlin:
    - 2.4.20
    - 2.4.21
    - 2.5.0
    - 2.6.0     # <- added
```

Plus `LATEST` in release.yml if the new version should publish without a suffix.
No code changes.

### If the FIR API does break

The matrix assumes the code compiles under every version. If some version renames an API
and the code stops building, CI shows it immediately on the matrix job. Then there are two
options:

1. **Version-dependent code generation**: the source is generated with substitution, as
   it is now, but with different fragments. More complex, still no branches.
2. **A `kotlin-<X.Y.Z>` branch** — the last resort, when the divergence is too large.

A branch appears **after an actual break**, not in advance "just in case". Keeping a
branch that differs by two lines is paying attention for nothing.

### Which version works with which Kotlin

The authoritative source is the `pom.xml` of the published artifact: the `kotlin.version`
property names the exact compiler the plugin was built for.

| Plugin version | Kotlin |
|---|---|
| `0.0.9` | 2.5.0 |
| `0.0.10-kotlin2.4.20` | 2.4.20 |
| `0.0.10-kotlin2.4.21` | 2.4.21 |
| `0.0.10` | 2.5.0 |
| `0.0.11-kotlin2.4.20` | 2.4.20 |
| `0.0.11-kotlin2.4.21` | 2.4.21 |
| `0.0.11` | 2.5.0 |
| `0.0.12-kotlin2.4.20` | 2.4.20 |
| `0.0.12-kotlin2.4.21` | 2.4.21 |
| `0.0.12` | 2.5.0 |
| `0.1.0-kotlin2.4.20` | 2.4.20 |
| `0.1.0-kotlin2.4.21` | 2.4.21 |
| `0.1.0` | 2.5.0 |

### Checking which versions are in Central

```bash
curl -s "https://repo1.maven.org/maven2/pw/binom/noalloc/noalloc-plugin/maven-metadata.xml" \
  | grep -oE "<version>[^<]+" | sed 's/<version>//'
```

## What is checked — summary table

| Construct | Verdict |
|---|---|
| `Point(a, b)` does not escape the frame (field reads only) | silent — stack |
| `Point(a, b)` → argument / return / global | **error** |
| `value class`, primitive, `IntArray.get/set` | silent — stack |
| `IntArray(n)` inside a function | **error** |
| `"v=$n"` (interpolation) | **error** |
| `"abc" + "def"` (literals only) | silent — constant |
| lambda | **error** |
| `inline fun f(x) = x + 1` (clean body) | silent |
| `inline fun f(x) = x to x` (allocates) | **error** |
| call without a marker | **error** |
| `@NoAlloc` → `@NoAlloc` | silent |
| `throw` | **error** |
| `i++`, `toLong`, `xor`, `ushr`, `Int.plus` | silent (whitelist) |
| `u shr 7`, `u and 0x7FuL`, `u >= 0x80uL`, `i.toULong()` (`UInt`/`ULong`/`UShort`/`UByte`) | silent (whitelist) |
| `dst.fill(0, len)` on an array | silent (whitelist) |

## Boundaries — must read

- **The whitelist is manual** (~150 functions): arithmetic (signed and unsigned),
  casts, primitive arrays.
  The Kotlin standard library is **not annotated** — open ticket
  [KT-70994](https://youtrack.jetbrains.com/issue/KT-70994). While it is open, a
  `@NoAlloc` function cannot call `println`, `Exception`, or collections.
- **Escape analysis is local**: one frame. Cross-function escape is not tracked — there
  it is always an error. The conservatism is deliberate: erring towards "forbid" is
  acceptable, towards "allow" it is not.
- **It verifies a promise, it does not prove one.** The plugin statically proves the
  absence of allocations in the body. It does not guarantee that another thread will not
  call `GC.collect()` in the middle of your function: that is a runtime property, cured
  with `GC.disable()` on the critical section.
- **`-opt` only.** In a debug Kotlin/Native build escape analysis does not work at all —
  the object honestly goes to the heap and no annotation changes that.
- **No IDE highlighting** — that needs a separate IntelliJ plugin with the same checker.
- **`throw` cannot be inside a marked function** — creating an exception is an
  allocation. Validate outside.

## Building from sources

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
./gradlew :noalloc-plugin:test
./gradlew publish -Pversion=<tag>
```

## Status

`0.1.0` — alpha. The marking API is stable (suffix, `@Suppress`; the old `@NoAlloc`
annotation is recognised for compatibility), the set of checks will expand as the
stdlib gets annotated. `noalloc-api` was removed in `0.1.0`: the annotation was the
only reason the plugin dragged `kotlin-stdlib` into the consumer's classpath.

## License

MIT

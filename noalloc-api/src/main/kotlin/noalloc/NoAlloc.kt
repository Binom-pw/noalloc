package noalloc

/**
 * Обещание компилятору: в теле этой функции нет ни одной аллокации в кучу под GC.
 *
 * Плагин `noalloc-plugin` проверяет обещание на этапе компиляции и падает с ошибкой,
 * если найдёт конструктор объекта, интерполяцию строк, лямбду или вызов непомеченной
 * функции.
 *
 * Аннотация имеет [AnnotationRetention.BINARY] — в рантайм она не попадает, в бинарнике
 * её нет. Если тащить артефакт не хочется вообще, есть два равнозначных способа пометки:
 *
 *  - суффикс имени функции: `fun hotNoAlloc(...)`;
 *  - `@Suppress("NoAlloc")` — штатная аннотация stdlib.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
public annotation class NoAlloc

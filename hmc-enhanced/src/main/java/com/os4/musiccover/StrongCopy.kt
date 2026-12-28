package com.os4.musiccover

/**
 * For collections over weak keys. Kotlin's own toList and toMap ask for the size first and, told
 * one, take the first element without looking: collected in between, that threw
 * NoSuchElementException and took SystemUI with it.
 */
internal fun <T> Collection<T>.strongCopy(): List<T> = ArrayList(this)

internal fun <K, V> Map<K, V>.strongCopy(): Map<K, V> = LinkedHashMap(this)
package dev.carlink.launcher

import java.util.Collections
import java.util.IdentityHashMap

/** Distinct provider objects can be structurally equal while carrying different callbacks. */
internal fun <T : Any> providerIdentitySet(): MutableSet<T> =
    Collections.newSetFromMap(IdentityHashMap<T, Boolean>())

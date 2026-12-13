package dev.droidpilot.core

import android.content.Context

/** Non-null system service lookup (Context.getSystemService(Class) is annotated @Nullable). */
inline fun <reified T : Any> Context.sys(): T =
    requireNotNull(getSystemService(T::class.java)) { "System service ${T::class.java.simpleName} unavailable" }

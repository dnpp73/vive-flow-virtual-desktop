package org.dnpp.viveflowdesktop

/**
 * Dependency-free marker annotation matched by `proguard-rules.pro` so R8 minification preserves
 * JNI entry points and native upcall targets without pulling in `androidx.annotation`.
 */
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.PROPERTY,
)
@Retention(AnnotationRetention.BINARY)
annotation class KeepForJni

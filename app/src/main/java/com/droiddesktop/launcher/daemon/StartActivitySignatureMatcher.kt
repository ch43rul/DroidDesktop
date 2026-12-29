package com.droiddesktop.launcher.daemon

import java.lang.reflect.Method

/**
 * Pure JVM-testable matcher for AOSP 13-15 `IActivityManager` and `IActivityTaskManager`
 * `startActivity*` Binder signatures.
 */
object StartActivitySignatureMatcher {

    data class StartActivityMethodRef(
        val method: Method,
        val hasCallingFeatureId: Boolean,
        val hasUserId: Boolean
    )

    fun resolve(
        clazz: Class<*>,
        intentClass: Class<*>,
        binderClass: Class<*>,
        bundleClass: Class<*>
    ): StartActivityMethodRef? {
        val methods = clazz.methods
        return find(methods, "startActivityAsUserWithFeature", hasFeature = true, hasUserId = true, intentClass, binderClass, bundleClass)
            ?: find(methods, "startActivityAsUser", hasFeature = true, hasUserId = true, intentClass, binderClass, bundleClass)
            ?: find(methods, "startActivityAsUser", hasFeature = false, hasUserId = true, intentClass, binderClass, bundleClass)
            ?: find(methods, "startActivityWithFeature", hasFeature = true, hasUserId = false, intentClass, binderClass, bundleClass)
            ?: find(methods, "startActivity", hasFeature = true, hasUserId = false, intentClass, binderClass, bundleClass)
            ?: find(methods, "startActivity", hasFeature = false, hasUserId = false, intentClass, binderClass, bundleClass)
    }

    private fun find(
        methods: Array<Method>,
        name: String,
        hasFeature: Boolean,
        hasUserId: Boolean,
        intentClass: Class<*>,
        binderClass: Class<*>,
        bundleClass: Class<*>
    ): StartActivityMethodRef? = methods.firstOrNull { m ->
        m.name == name && matches(
            paramTypes = m.parameterTypes,
            hasFeature = hasFeature,
            hasUserId = hasUserId,
            intentClass = intentClass,
            binderClass = binderClass,
            bundleClass = bundleClass
        )
    }?.let { StartActivityMethodRef(it, hasCallingFeatureId = hasFeature, hasUserId = hasUserId) }

    fun matches(
        paramTypes: Array<Class<*>>,
        hasFeature: Boolean,
        hasUserId: Boolean,
        intentClass: Class<*>,
        binderClass: Class<*>,
        bundleClass: Class<*>
    ): Boolean {
        val expectedSize = 10 + (if (hasFeature) 1 else 0) + (if (hasUserId) 1 else 0)
        if (paramTypes.size != expectedSize) return false
        val offset = if (hasFeature) 1 else 0

        // paramTypes[0]: IApplicationThread caller (must be a non-primitive, non-array reference type)
        val callerType = paramTypes[0]
        if (callerType.isPrimitive || callerType.isArray || callerType == String::class.java || callerType == intentClass) {
            return false
        }
        if (paramTypes[1] != String::class.java) return false
        if (hasFeature && paramTypes[2] != String::class.java) return false
        if (paramTypes[2 + offset] != intentClass) return false
        if (paramTypes[3 + offset] != String::class.java) return false
        if (paramTypes[4 + offset] != binderClass) return false
        if (paramTypes[5 + offset] != String::class.java) return false
        if (paramTypes[6 + offset] != Int::class.javaPrimitiveType) return false
        if (paramTypes[7 + offset] != Int::class.javaPrimitiveType) return false
        // paramTypes[8 + offset]: ProfilerInfo (must be a non-primitive, non-array reference type)
        val profilerType = paramTypes[8 + offset]
        if (profilerType.isPrimitive || profilerType.isArray || profilerType == String::class.java || profilerType == bundleClass) {
            return false
        }
        if (paramTypes[9 + offset] != bundleClass) return false
        if (hasUserId && paramTypes[10 + offset] != Int::class.javaPrimitiveType) return false
        return true
    }
}

package eu.hxreborn.discoveradsfilter.hook

import android.util.Log
import eu.hxreborn.discoveradsfilter.discovery.ResolvedTargets
import eu.hxreborn.discoveradsfilter.module
import eu.hxreborn.discoveradsfilter.util.Logger
import java.lang.reflect.Field
import java.lang.reflect.Method
import kotlin.math.ceil

object FeedWindowHook {
    @Volatile
    private var lastLoggedSize = 0

    fun install(
        loader: ClassLoader,
        targets: ResolvedTargets,
        processName: String,
    ): Boolean {
        val ref = (targets as? ResolvedTargets.Resolved)?.feedWindow
        if (ref == null) {
            Logger.log(Log.WARN, "no feed window in cache proc=$processName, run Verify")
            return false
        }
        val method: Method
        val sizeField: Field
        try {
            method = ref.method.resolve(loader)
            sizeField =
                loader
                    .loadClass(ref.requestClassName)
                    .getDeclaredField(ref.sizeFieldName)
                    .apply { isAccessible = true }
        } catch (e: ReflectiveOperationException) {
            Logger.log(Log.WARN, "failed to rehydrate $ref: ${e.message}")
            return false
        } catch (e: LinkageError) {
            Logger.log(Log.WARN, "failed to rehydrate $ref: ${e.message}")
            return false
        }
        val requestClass = sizeField.declaringClass
        module.hook(method).intercept { chain ->
            val request = chain.proceed()
            val scale = StreamSliceFilterHook.windowScale
            if (request != null && scale > 1f &&
                requestClass.isInstance(request)
            ) {
                widen(request, sizeField, scale)
            }
            request
        }
        Logger.log(Log.INFO, "hooked feed window $ref proc=$processName")
        return true
    }

    private fun widen(
        request: Any,
        sizeField: Field,
        scale: Float,
    ) {
        val size = sizeField.getInt(request)
        val widened = ceil(size * scale).toInt()
        sizeField.setInt(request, widened)
        if (widened != lastLoggedSize) {
            lastLoggedSize = widened
            Logger.debug { "feed window $size -> $widened scale=$scale" }
        }
    }
}

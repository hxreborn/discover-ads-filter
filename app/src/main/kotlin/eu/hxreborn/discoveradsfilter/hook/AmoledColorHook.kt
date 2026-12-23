package eu.hxreborn.discoveradsfilter.hook

import android.content.res.ColorStateList
import android.content.res.Resources
import android.content.res.TypedArray
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.Log
import eu.hxreborn.discoveradsfilter.module
import eu.hxreborn.discoveradsfilter.util.Logger

object AmoledColorHook {
    private val SURFACE_COLORS =
        intArrayOf(
            0xFF131314.toInt(),
            0xFF16171A.toInt(),
            0xFF171717.toInt(),
            0xFF1B1B1C.toInt(),
            0xFF1F1F1F.toInt(),
            0xFF202124.toInt(),
            0xFF22242A.toInt(),
            0xFF2C2E35.toInt(),
        )

    fun install(): Boolean {
        val int = Int::class.javaPrimitiveType
        val theme = Resources.Theme::class.java
        val colorGetters =
            listOf(
                Resources::class.java.getDeclaredMethod("getColor", int, theme),
                Resources::class.java.getDeclaredMethod("getColorStateList", int, theme),
                Resources::class.java.getDeclaredMethod("getDrawableForDensity", int, int, theme),
                TypedArray::class.java.getDeclaredMethod("getColor", int, int),
                TypedArray::class.java.getDeclaredMethod("getColorStateList", int),
                TypedArray::class.java.getDeclaredMethod("getDrawableForDensity", int, int),
            )
        colorGetters.forEach { method ->
            module.hook(method).intercept { chain ->
                val source = chain.thisObject
                val resources = source as? Resources ?: (source as TypedArray).resources
                blacken(chain.proceed(), resources)
            }
        }
        Logger.log(Log.INFO, "hooked amoled colors")
        return true
    }

    private fun blacken(
        value: Any?,
        resources: Resources,
    ): Any? {
        val color =
            when (value) {
                is Int -> value
                is ColorStateList -> if (value.isStateful) return value else value.defaultColor
                is ColorDrawable -> value.color
                else -> return value
            }
        if (color !in SURFACE_COLORS || !resources.configuration.isNightModeActive) return value
        return when (value) {
            is ColorStateList -> ColorStateList.valueOf(Color.BLACK)
            is ColorDrawable -> ColorDrawable(Color.BLACK)
            else -> Color.BLACK
        }
    }
}

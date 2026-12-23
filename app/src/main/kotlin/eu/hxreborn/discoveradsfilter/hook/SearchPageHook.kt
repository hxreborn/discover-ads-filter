package eu.hxreborn.discoveradsfilter.hook

import android.content.Context
import android.util.AttributeSet
import android.util.Log
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import eu.hxreborn.discoveradsfilter.module
import eu.hxreborn.discoveradsfilter.util.Logger

object SearchPageHook {
    private val ANY_ORIGIN = setOf("*")
    private const val IS_SEARCH_PAGE =
        "window === top && location.pathname === '/search' && " +
            "/^https:\\/\\/www\\.google\\.(com|[a-z]{2}|com?\\.[a-z]{2})$/.test(location.origin)"

    fun install(
        filterSearchAds: Boolean,
        amoledBlack: Boolean,
    ): Boolean {
        val scripts =
            buildList {
                if (filterSearchAds) add(readScript("hide-ads.js"))
                if (amoledBlack) add(readScript("amoled.js"))
            }
        WebView::class.java.constructors.forEach { module.deoptimize(it) }
        val constructor =
            WebView::class.java.getConstructor(
                Context::class.java,
                AttributeSet::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
        module.hook(constructor).intercept { chain ->
            val result = chain.proceed()
            addScripts(chain.thisObject as WebView, scripts)
            result
        }
        Logger.log(Log.INFO, "hooked search page scripts=${scripts.size}")
        return true
    }

    private fun addScripts(
        webView: WebView,
        scripts: List<String>,
    ) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            Logger.log(Log.WARN, "WebView has no document start scripts, search page unchanged")
            return
        }
        scripts.forEach { WebViewCompat.addDocumentStartJavaScript(webView, it, ANY_ORIGIN) }
    }

    private fun readScript(name: String): String {
        val resource =
            checkNotNull(SearchPageHook::class.java.getResourceAsStream("/search/$name")) {
                "missing script $name"
            }
        val body = resource.bufferedReader().use { it.readText() }
        return "if ($IS_SEARCH_PAGE) {\n$body}"
    }
}

package eu.hxreborn.discoveradsfilter.prefs

object SettingsPrefs {
    const val GROUP = "discover_adsfilter_prefs"

    val verbose = boolPref("verbose", false)

    val filterAds = boolPref("filter_ads", true)

    val filterSearchAds = boolPref("filter_search_ads", true)

    val hideAiOverviews = boolPref("hide_ai_overviews", false)

    val hideThreads = boolPref("hide_threads", true)

    val expressiveLoadingIndicator = boolPref("expressive_loading_indicator", false)

    val amoledBlack = boolPref("amoled_black", false)

    val autoRecoveryOnUpdate = boolPref("auto_recovery_on_update", false)

    val shareOriginalLink = boolPref("share_original_link", false)

    val shareStripSourceLine = boolPref("share_strip_source_line", false)

    val shareCustomLine = nullableStringPref("share_custom_line")

    val newsRules = nullableStringPref("news_rules")

    val adsHidden = longPref("ads_hidden", 0L)
    val newsHidden = longPref("news_hidden", 0L)
    val lastRemoteWrite = longPref("_last_remote_write", 0L)

    val fingerprintCurrent = nullableStringPref("fp_v4_current")
    val fingerprintCurrentVersion = longPref("fp_v4_current_version", 0L)
    val fingerprintCurrentModuleVersion = intPref("fp_v4_current_module_version", 0)

    /** Prefs synced to remote (excludes adsHidden and lastRemoteWrite). */
    val all: List<PrefSpec<*>> =
        listOf(
            verbose,
            filterAds,
            filterSearchAds,
            hideAiOverviews,
            hideThreads,
            expressiveLoadingIndicator,
            amoledBlack,
            autoRecoveryOnUpdate,
            shareOriginalLink,
            shareStripSourceLine,
            shareCustomLine,
            newsRules,
            fingerprintCurrent,
            fingerprintCurrentVersion,
            fingerprintCurrentModuleVersion,
        )

    const val KEY_FINGERPRINT_PREFIX = "fp_v4_"

    fun fingerprintKey(
        agsaVersionCode: Long,
        moduleVersionCode: Int,
    ): String = "${KEY_FINGERPRINT_PREFIX}${agsaVersionCode}_m$moduleVersionCode"
}

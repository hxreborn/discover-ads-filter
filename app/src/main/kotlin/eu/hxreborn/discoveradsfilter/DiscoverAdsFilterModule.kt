package eu.hxreborn.discoveradsfilter

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import eu.hxreborn.discoveradsfilter.discovery.DexKitCache
import eu.hxreborn.discoveradsfilter.discovery.DexKitCache.isUsableHookCache
import eu.hxreborn.discoveradsfilter.discovery.ResolvedTargets
import eu.hxreborn.discoveradsfilter.hook.AmoledColorHook
import eu.hxreborn.discoveradsfilter.hook.AmoledDoodleHook
import eu.hxreborn.discoveradsfilter.hook.FeedContentStore
import eu.hxreborn.discoveradsfilter.hook.FeedWindowHook
import eu.hxreborn.discoveradsfilter.hook.HookRecovery
import eu.hxreborn.discoveradsfilter.hook.HookToast
import eu.hxreborn.discoveradsfilter.hook.LoadingIndicatorHook
import eu.hxreborn.discoveradsfilter.hook.SearchPageHook
import eu.hxreborn.discoveradsfilter.hook.ShareLinkHook
import eu.hxreborn.discoveradsfilter.hook.StreamSliceFilterHook
import eu.hxreborn.discoveradsfilter.hook.loadHookPrefs
import eu.hxreborn.discoveradsfilter.hook.unregisterHookPrefs
import eu.hxreborn.discoveradsfilter.prefs.SettingsPrefs
import eu.hxreborn.discoveradsfilter.util.CurrentApp
import eu.hxreborn.discoveradsfilter.util.Logger
import eu.hxreborn.discoveradsfilter.util.ProcessName
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

@PublishedApi
internal lateinit var module: DiscoverAdsFilterModule
    private set

class DiscoverAdsFilterModule : XposedModule() {
    @Volatile
    private var hostLoader: ClassLoader? = null

    @Volatile
    private var processName: String? = null

    @Volatile
    private var hostContext: Context? = null

    @Volatile
    private var installedTargets: ResolvedTargets? = null

    @Volatile
    private var retired = false

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        module = this
        Logger.log(Log.INFO, "v${BuildConfig.VERSION_NAME} loaded in ${param.processName}")
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!param.isFirstPackage && param.packageName != AGSA_PKG) return

        val proc =
            ProcessName.current() ?: run {
                Logger.log(Log.WARN, "could not read /proc/self/cmdline, aborting")
                return
            }

        hookApplicationAttach(param.classLoader, proc)
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        retired = true
        unregisterHookPrefs()
        FeedContentStore.close()
        val loader = hostLoader ?: return true
        param.setSavedInstanceState(
            arrayOf(
                loader,
                processName,
                hostContext,
                installedTargets?.let(DexKitCache::encode),
                StreamSliceFilterHook.countedAdKeysCopy(),
                StreamSliceFilterHook.countedNewsKeysCopy(),
            ),
        )
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        module = this
        super.onHotReloaded(param)
        Logger.log(Log.INFO, "v${BuildConfig.VERSION_NAME} reloaded in ${param.processName}")
        val state = param.savedInstanceState as? Array<*> ?: return
        val loader = state[0] as ClassLoader
        val proc = state[1] as String
        val ctx =
            state[2] as Context? ?: CurrentApp.get() ?: run {
                hookApplicationAttach(loader, proc)
                return
            }
        StreamSliceFilterHook.restoreCountedKeys(
            (state[4] as Collection<*>).filterIsInstance<String>(),
            (state[5] as Collection<*>).filterIsInstance<String>(),
        )
        val prefs = loadSessionPrefs(loader, proc)
        val installed =
            installHooks(ctx, loader, prefs, proc, decodePreviousTargets(state[3] as String?))
        check(installed > 0) { "no hooks installed after hot reload in $proc" }
    }

    private fun hookApplicationAttach(
        loader: ClassLoader,
        proc: String,
    ) {
        val prefs = loadSessionPrefs(loader, proc)
        val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
        attach.isAccessible = true
        deoptimize(attach)
        hook(attach).intercept(BootstrapHooker(loader, prefs, proc))
    }

    private fun loadSessionPrefs(
        loader: ClassLoader,
        proc: String,
    ): SharedPreferences {
        hostLoader = loader
        processName = proc
        return getRemotePreferences(SettingsPrefs.GROUP).also(::loadHookPrefs)
    }

    private fun decodePreviousTargets(raw: String?): ResolvedTargets? =
        try {
            raw?.let(DexKitCache::decode)
        } catch (e: IllegalArgumentException) {
            Logger.log(Log.WARN, "previous targets unreadable: ${e.message}")
            null
        }

    private inner class BootstrapHooker(
        private val loader: ClassLoader,
        private val prefs: SharedPreferences,
        private val proc: String,
    ) : XposedInterface.Hooker {
        @Volatile
        private var installed = false

        override fun intercept(chain: XposedInterface.Chain): Any? {
            chain.proceed()
            if (installed || retired) return null
            installed = true
            installHooks(chain.args[0] as Context, loader, prefs, proc, previousTargets = null)
            return null
        }
    }

    private fun installHooks(
        ctx: Context,
        loader: ClassLoader,
        prefs: SharedPreferences,
        proc: String,
        previousTargets: ResolvedTargets?,
    ): Int {
        hostContext = ctx
        return try {
            val versionCode =
                ctx.packageManager
                    .getPackageInfo(AGSA_PKG, 0)
                    .longVersionCode

            FeedContentStore.init(ctx.filesDir)

            val cached = DexKitCache.load(versionCode, BuildConfig.VERSION_CODE, prefs)
            val fallback =
                previousTargets?.takeIf {
                    cached is ResolvedTargets.Missing && it.isUsableHookCache()
                }
            if (fallback != null) {
                Logger.log(
                    Log.WARN,
                    "no cache for this module build, reusing the previous targets until a rescan",
                )
            }
            val targets = fallback ?: cached
            installedTargets = targets

            if (targets is ResolvedTargets.Resolved && SettingsPrefs.verbose.read(prefs)) {
                Logger.log(
                    Log.DEBUG,
                    "[resolved] stream=${targets.streamRenderableListMethod} " +
                        "adMeta=${targets.adMetadataClass} card=${targets.feedCardClass} " +
                        "processors=${targets.cardProcessorMethods.size}",
                )
            }

            if (cached is ResolvedTargets.Missing) {
                val lastRemoteWrite =
                    runCatching { SettingsPrefs.lastRemoteWrite.read(prefs) }.getOrDefault(0L)
                val fields =
                    buildList {
                        add("skipped")
                        add("proc=$proc")
                        add("v=$versionCode")
                        add("reason=${cached.reason}")
                        add("lastRemoteWrite=$lastRemoteWrite")
                        if (SettingsPrefs.verbose.read(prefs)) {
                            val keys =
                                runCatching { prefs.all.keys.sorted() }.getOrDefault(emptyList())
                            add("allKeys=$keys")
                        }
                    }
                Logger.log(Log.WARN, fields.joinToString(" "))

                if (versionCode > 0L) {
                    val autoRecovery = SettingsPrefs.autoRecoveryOnUpdate.read(prefs)
                    if (autoRecovery) {
                        Logger.log(
                            Log.INFO,
                            "update detected pkg=$AGSA_PKG " +
                                "v=$versionCode requesting rescan",
                        )
                    }
                    if (HookRecovery.request(ctx, versionCode)) {
                        HookToast.show(ctx, if (autoRecovery) TOAST_RESCAN else TOAST_VERIFY)
                    }
                }
            }

            val amoledBlack = SettingsPrefs.amoledBlack.read(prefs)
            val filterSearchAds = SettingsPrefs.filterSearchAds.read(prefs)
            val hideAiOverviews = SettingsPrefs.hideAiOverviews.read(prefs)
            val hooks =
                listOfNotNull(
                    "StreamSliceFilterHook" to {
                        StreamSliceFilterHook.install(loader, prefs, targets, proc)
                    },
                    "FeedWindowHook" to { FeedWindowHook.install(loader, targets, proc) },
                    "ShareLinkHook" to { ShareLinkHook.install(loader, targets, proc) },
                    "LoadingIndicatorHook" to {
                        LoadingIndicatorHook.install(loader, targets, ctx)
                    },
                    (
                        "SearchPageHook" to {
                            SearchPageHook.install(filterSearchAds, hideAiOverviews, amoledBlack)
                        }
                    ).takeIf { filterSearchAds || hideAiOverviews || amoledBlack },
                    ("AmoledColorHook" to { AmoledColorHook.install() }).takeIf { amoledBlack },
                    ("AmoledDoodleHook" to { AmoledDoodleHook.install() }).takeIf { amoledBlack },
                )
            val failed =
                hooks.mapNotNull { (name, install) ->
                    name.takeUnless { installHook(name, install) }
                }
            val installed = hooks.size - failed.size
            val status =
                if (failed.isEmpty()) {
                    "$installed/${hooks.size}"
                } else {
                    "$installed/${hooks.size} failed:${failed.joinToString(",")}"
                }
            Logger.log(
                Log.INFO,
                "installed proc=$proc agsaV=$versionCode hooks=$status ${targets.summary()}",
            )
            installed
        } catch (e: Exception) {
            Logger.log(Log.ERROR, "failed: deferred install", e)
            0
        } catch (e: LinkageError) {
            Logger.log(Log.ERROR, "failed: deferred install", e)
            0
        }
    }

    companion object {
        const val AGSA_PKG = "com.google.android.googlequicksearchbox"
        const val TAG = "DiscoverAdsFilter"
    }
}

private const val TOAST_RESCAN = "Removing ads, please wait"
private const val TOAST_VERIFY = "Google app updated. Open Discover Ads Filter and tap Verify"

private inline fun installHook(
    name: String,
    install: () -> Boolean,
): Boolean =
    try {
        install()
    } catch (e: Exception) {
        Logger.log(Log.ERROR, "failed: install $name", e)
        false
    } catch (e: LinkageError) {
        Logger.log(Log.ERROR, "failed: install $name", e)
        false
    }

package eu.hxreborn.discoveradsfilter.ui.viewmodel

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import eu.hxreborn.discoveradsfilter.App
import eu.hxreborn.discoveradsfilter.BuildConfig
import eu.hxreborn.discoveradsfilter.DiscoverAdsFilterModule
import eu.hxreborn.discoveradsfilter.R
import eu.hxreborn.discoveradsfilter.discovery.DexKitResolver
import eu.hxreborn.discoveradsfilter.discovery.ResolvedTargets
import eu.hxreborn.discoveradsfilter.filter.NewsRule
import eu.hxreborn.discoveradsfilter.filter.NewsRules
import eu.hxreborn.discoveradsfilter.prefs.Counters
import eu.hxreborn.discoveradsfilter.prefs.PrefSpec
import eu.hxreborn.discoveradsfilter.prefs.SettingsPrefs
import eu.hxreborn.discoveradsfilter.ui.state.FrameworkInfo
import eu.hxreborn.discoveradsfilter.ui.state.HomeActions
import eu.hxreborn.discoveradsfilter.ui.state.HomeUiState
import eu.hxreborn.discoveradsfilter.ui.state.ModuleStatus
import eu.hxreborn.discoveradsfilter.ui.state.ScanOrigin
import eu.hxreborn.discoveradsfilter.ui.state.ScanStep
import eu.hxreborn.discoveradsfilter.ui.state.VerifyPhase
import eu.hxreborn.discoveradsfilter.ui.state.VerifyResult
import eu.hxreborn.discoveradsfilter.ui.state.VerifyUiState
import eu.hxreborn.discoveradsfilter.util.RootShell
import eu.hxreborn.discoveradsfilter.util.agsaApkPath
import eu.hxreborn.discoveradsfilter.util.agsaVersionCode
import eu.hxreborn.discoveradsfilter.util.isLauncherIconVisible
import eu.hxreborn.discoveradsfilter.util.setLauncherIconVisible
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class HomeViewModel(
    private val app: Application,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val appInstance = App.from(app)
    private val repo = appInstance.prefsRepository

    private val verboseFlow = MutableStateFlow(false)
    private val filterAdsFlow = MutableStateFlow(true)
    private val hideThreadsFlow = MutableStateFlow(true)
    private val filterSearchAdsFlow = MutableStateFlow(true)
    private val hideAiOverviewsFlow = MutableStateFlow(false)
    private val expressiveLoadingIndicatorFlow = MutableStateFlow(false)
    private val amoledBlackFlow = MutableStateFlow(false)
    private val autoRecoveryFlow = MutableStateFlow(false)
    private val shareOriginalLinkFlow = MutableStateFlow(false)
    private val shareStripSourceLineFlow = MutableStateFlow(false)
    private val shareCustomLineFlow = MutableStateFlow<String?>(null)
    private val newsRulesFlow = MutableStateFlow<List<NewsRule>>(emptyList())
    private val launcherIconHiddenFlow = MutableStateFlow(false)
    private val verifyFlow = MutableStateFlow<VerifyUiState?>(null)
    private val moduleStatusFlow = MutableStateFlow(ModuleStatus.Inactive)
    private val frameworkFlow = MutableStateFlow<FrameworkInfo?>(null)
    private val googleAppCloseMutex = Mutex()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private val serviceListener =
        object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(service: XposedService) {
                frameworkFlow.value =
                    FrameworkInfo(service.frameworkName, service.frameworkVersion, service.apiVersion)
                moduleStatusFlow.value = ModuleStatus.Active
            }

            override fun onServiceDied(service: XposedService) {
                frameworkFlow.value = null
                moduleStatusFlow.value = ModuleStatus.Inactive
            }
        }

    private val countersFlow = repo.countersFlow().catch { emit(Counters(0L, 0L)) }

    private val verifyWithStatusFlow =
        combine(verifyFlow, moduleStatusFlow, frameworkFlow) { verify, status, framework ->
            verify?.copy(moduleStatus = status, framework = framework)
        }

    private val shareTogglesFlow =
        combine(
            shareOriginalLinkFlow,
            shareStripSourceLineFlow,
            shareCustomLineFlow,
        ) { shareOriginalLink, shareStripSourceLine, shareCustomLine ->
            ShareToggles(shareOriginalLink, shareStripSourceLine, shareCustomLine)
        }

    private val feedTogglesFlow =
        combine(
            filterAdsFlow,
            filterSearchAdsFlow,
            hideAiOverviewsFlow,
            hideThreadsFlow,
        ) { filterAds, filterSearchAds, hideAiOverviews, hideThreads ->
            FeedToggles(filterAds, filterSearchAds, hideAiOverviews, hideThreads)
        }

    private val appearanceTogglesFlow =
        combine(
            expressiveLoadingIndicatorFlow,
            amoledBlackFlow,
        ) { expressiveLoadingIndicator, amoledBlack ->
            AppearanceToggles(expressiveLoadingIndicator, amoledBlack)
        }

    private val togglesFlow =
        combine(
            verboseFlow,
            feedTogglesFlow,
            autoRecoveryFlow,
            shareTogglesFlow,
            appearanceTogglesFlow,
        ) { verbose, feed, autoRecovery, share, appearance ->
            Toggles(
                verbose = verbose,
                filterAds = feed.filterAds,
                filterSearchAds = feed.filterSearchAds,
                hideAiOverviews = feed.hideAiOverviews,
                hideThreads = feed.hideThreads,
                expressiveLoadingIndicator = appearance.expressiveLoadingIndicator,
                amoledBlack = appearance.amoledBlack,
                autoRecovery = autoRecovery,
                shareOriginalLink = share.shareOriginalLink,
                shareStripSourceLine = share.shareStripSourceLine,
                shareCustomLine = share.shareCustomLine,
            )
        }

    val uiState: StateFlow<HomeUiState> =
        combine(
            togglesFlow,
            launcherIconHiddenFlow,
            verifyWithStatusFlow,
            countersFlow,
            newsRulesFlow,
        ) { toggles, launcherIconHidden, verify, counters, rules ->
            if (verify == null) {
                HomeUiState.Loading
            } else {
                HomeUiState.Ready(
                    verbose = toggles.verbose,
                    filterAds = toggles.filterAds,
                    filterSearchAds = toggles.filterSearchAds,
                    hideAiOverviews = toggles.hideAiOverviews,
                    hideThreads = toggles.hideThreads,
                    expressiveLoadingIndicator = toggles.expressiveLoadingIndicator,
                    amoledBlack = toggles.amoledBlack,
                    autoRecoveryOnUpdate = toggles.autoRecovery,
                    shareOriginalLink = toggles.shareOriginalLink,
                    shareStripSourceLine = toggles.shareStripSourceLine,
                    shareCustomLine = toggles.shareCustomLine,
                    newsRules = rules,
                    isLauncherIconHidden = launcherIconHidden,
                    verify =
                        verify.copy(
                            adsHidden = counters.adsHidden,
                            newsHidden = counters.newsHidden,
                        ),
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState.Loading)

    val actions: HomeActions =
        HomeActions(
            onVerboseChange = { value ->
                repo.save(SettingsPrefs.verbose, value)
                verboseFlow.value = value
            },
            onFilterAdsChange = { value ->
                repo.save(SettingsPrefs.filterAds, value)
                filterAdsFlow.value = value
            },
            onFilterSearchAdsChange = { value ->
                saveAndCloseGoogleApp(SettingsPrefs.filterSearchAds, filterSearchAdsFlow, value)
            },
            onHideAiOverviewsChange = { value ->
                saveAndCloseGoogleApp(SettingsPrefs.hideAiOverviews, hideAiOverviewsFlow, value)
            },
            onHideThreadsChange = { value ->
                repo.save(SettingsPrefs.hideThreads, value)
                hideThreadsFlow.value = value
            },
            onAutoRecoveryChange = { value ->
                if (!value) {
                    autoRecoveryFlow.value = false
                    repo.save(SettingsPrefs.autoRecoveryOnUpdate, false)
                } else {
                    autoRecoveryFlow.value = true
                    viewModelScope.launch(ioDispatcher) {
                        if (RootShell.probe().getOrDefault(false)) {
                            Log.i(TAG, "auto-recovery enabled, root granted")
                            repo.save(SettingsPrefs.autoRecoveryOnUpdate, true)
                        } else {
                            Log.w(TAG, "auto-recovery off, root denied")
                            autoRecoveryFlow.value = false
                            repo.save(SettingsPrefs.autoRecoveryOnUpdate, false)
                            _messages.trySend(app.getString(R.string.auto_recovery_needs_root))
                        }
                    }
                }
            },
            onExpressiveLoadingIndicatorChange = ::setExpressiveLoadingIndicator,
            onAmoledBlackChange = { value ->
                saveAndCloseGoogleApp(SettingsPrefs.amoledBlack, amoledBlackFlow, value)
            },
            onShareOriginalLinkChange = { value ->
                repo.save(SettingsPrefs.shareOriginalLink, value)
                shareOriginalLinkFlow.value = value
            },
            onShareStripSourceLineChange = { value ->
                repo.save(SettingsPrefs.shareStripSourceLine, value)
                shareStripSourceLineFlow.value = value
            },
            onShareCustomLineChange = { value ->
                repo.save(SettingsPrefs.shareCustomLine, value)
                shareCustomLineFlow.value = value
            },
            onNewsRuleSaved = ::saveNewsRule,
            onNewsRuleDeleted = ::deleteNewsRule,
            onLoadPresets = ::loadPresets,
            onImportRules = ::importRules,
            onExportRules = ::exportRules,
            onSetAllRulesEnabled = { value ->
                persistNewsRules(newsRulesFlow.value.map { it.copy(enabled = value) })
            },
            onDeleteAllRules = { persistNewsRules(emptyList()) },
            onLauncherIconHiddenChange = { hidden ->
                setLauncherIconVisible(app, !hidden)
                launcherIconHiddenFlow.value = hidden
            },
            onVerify = ::verify,
            onClearCacheOnly = ::clearCacheOnly,
            onRestartGoogleApp = ::restartGoogleApp,
            onResetAdsCounter = ::resetAdsCounter,
        )

    init {
        appInstance.addServiceListener(serviceListener)
        viewModelScope.launch(ioDispatcher) {
            runCatching { initialize() }.onFailure { t ->
                Log.e(TAG, "initialization failed", t)
                verifyFlow.update { it ?: VerifyUiState(phase = VerifyPhase.Idle) }
            }
        }
        viewModelScope.launch { observeScanCache() }
    }

    private fun saveNewsRule(rule: NewsRule) {
        val existing = newsRulesFlow.value
        val updated =
            if (existing.any { it.id == rule.id }) {
                existing.map { if (it.id == rule.id) rule else it }
            } else {
                existing + rule
            }
        persistNewsRules(updated)
    }

    private fun deleteNewsRule(id: String) {
        persistNewsRules(newsRulesFlow.value.filterNot { it.id == id })
    }

    private fun loadPresets() {
        val existing = newsRulesFlow.value
        val known = existing.mapTo(HashSet()) { it.id }
        persistNewsRules(existing + NewsRules.defaults().filterNot { it.id in known })
    }

    private fun importRules(uri: Uri) {
        viewModelScope.launch(ioDispatcher) {
            val raw =
                runCatching {
                    app.contentResolver
                        .openInputStream(uri)
                        ?.bufferedReader()
                        ?.use { it.readText() }
                }.getOrNull()
            val imported = NewsRules.decode(raw)
            if (imported.isEmpty()) {
                _messages.trySend(app.getString(R.string.news_rules_import_failed))
                return@launch
            }
            val result = NewsRules.merge(newsRulesFlow.value, imported)
            val changed = result.added + result.updated
            if (changed == 0) {
                _messages.trySend(app.getString(R.string.news_rules_import_nothing_new))
                return@launch
            }
            persistNewsRules(result.rules)
            _messages.trySend(
                app.resources.getQuantityString(R.plurals.news_rules_imported_count, changed, changed),
            )
        }
    }

    private fun exportRules(uri: Uri) {
        viewModelScope.launch(ioDispatcher) {
            val written =
                runCatching {
                    app.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                        it.write(NewsRules.encode(newsRulesFlow.value))
                    } ?: error("no output stream")
                }.isSuccess
            _messages.trySend(
                app.getString(
                    if (written) R.string.news_rules_exported else R.string.news_rules_export_failed,
                ),
            )
        }
    }

    private fun persistNewsRules(rules: List<NewsRule>) {
        newsRulesFlow.value = rules
        repo.save(SettingsPrefs.newsRules, NewsRules.encode(rules))
    }

    private fun restartGoogleApp() {
        viewModelScope.launch(ioDispatcher) {
            closeGoogleApp()
        }
    }

    private fun setExpressiveLoadingIndicator(value: Boolean) {
        saveAndCloseGoogleApp(
            SettingsPrefs.expressiveLoadingIndicator,
            expressiveLoadingIndicatorFlow,
            value,
        ) {
            if (value && repo.readLastScan()?.targets?.refreshProgressMethod == null) {
                if (transitionToManualScan()) runScanAndUpdate()
                verifyFlow.first { it?.phase != VerifyPhase.Running }
            }
        }
    }

    private fun saveAndCloseGoogleApp(
        spec: PrefSpec<Boolean>,
        flow: MutableStateFlow<Boolean>,
        value: Boolean,
        beforeClose: suspend () -> Unit = {},
    ) {
        if (flow.value == value) return
        flow.value = value
        repo.save(spec, value, commit = true)
        viewModelScope.launch {
            googleAppCloseMutex.withLock {
                if (flow.value != value) return@withLock
                withContext(ioDispatcher) {
                    beforeClose()
                    closeGoogleApp(failedMessage = R.string.google_app_force_close_failed)
                }
            }
        }
    }

    private suspend fun closeGoogleApp(
        @StringRes failedMessage: Int = R.string.restart_agsa_failed,
    ) {
        val stopped =
            RootShell.forceStop(DiscoverAdsFilterModule.AGSA_PKG).getOrElse {
                Log.w(TAG, "force stop failed", it)
                null
            } != null
        _messages.trySend(
            app.getString(
                if (stopped) R.string.restart_agsa_done else failedMessage,
            ),
        )
    }

    private suspend fun observeScanCache() {
        repo.lastScanFlow().collect { cached ->
            if (cached == null) return@collect
            verifyFlow.update { current ->
                if (current == null || current.phase == VerifyPhase.Running) return@update current
                val shown = current.lastResult
                val unchanged =
                    shown is VerifyResult.Success &&
                        shown.versionCode == cached.versionCode &&
                        current.scanModuleVersion == cached.moduleVersionCode
                if (unchanged) {
                    current
                } else {
                    current.copy(
                        lastResult = VerifyResult.Success(cached.versionCode, cached.targets),
                        scanModuleVersion = cached.moduleVersionCode,
                        lastRefreshError = null,
                    )
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        appInstance.removeServiceListener(serviceListener)
    }

    private suspend fun initialize() {
        launcherIconHiddenFlow.value =
            runCatching { !isLauncherIconVisible(app) }
                .onFailure { Log.w(TAG, "launcher icon state read failed", it) }
                .getOrDefault(false)
        verboseFlow.value = repo.read(SettingsPrefs.verbose)
        filterAdsFlow.value = repo.read(SettingsPrefs.filterAds)
        filterSearchAdsFlow.value = repo.read(SettingsPrefs.filterSearchAds)
        hideAiOverviewsFlow.value = repo.read(SettingsPrefs.hideAiOverviews)
        hideThreadsFlow.value = repo.read(SettingsPrefs.hideThreads)
        expressiveLoadingIndicatorFlow.value = repo.read(SettingsPrefs.expressiveLoadingIndicator)
        amoledBlackFlow.value = repo.read(SettingsPrefs.amoledBlack)
        autoRecoveryFlow.value = repo.read(SettingsPrefs.autoRecoveryOnUpdate)
        shareOriginalLinkFlow.value = repo.read(SettingsPrefs.shareOriginalLink)
        shareStripSourceLineFlow.value = repo.read(SettingsPrefs.shareStripSourceLine)
        shareCustomLineFlow.value = repo.read(SettingsPrefs.shareCustomLine)
        newsRulesFlow.value = NewsRules.decode(repo.read(SettingsPrefs.newsRules))

        val lastScan = repo.readLastScan()
        val result = lastScan?.let { VerifyResult.Success(it.versionCode, it.targets) }

        verifyFlow.value =
            VerifyUiState(
                phase = VerifyPhase.Idle,
                lastResult = result,
                scanModuleVersion = lastScan?.moduleVersionCode ?: 0,
            )

        val agsaPkg = currentAgsaPackageInfo()
        val agsaUpdated = result != null && agsaPkg != null && agsaPkg.versionCode != result.versionCode
        val moduleUpdated = lastScan != null && lastScan.moduleVersionCode != BuildConfig.VERSION_CODE
        val needsScan = result == null || agsaUpdated || moduleUpdated
        val origin = if (result != null) ScanOrigin.Background else ScanOrigin.Startup

        if (agsaUpdated) {
            Log.i(TAG, "AGSA updated ${result.versionCode} -> ${agsaPkg.versionCode}, rescanning")
        }
        if (moduleUpdated) {
            Log.i(TAG, "module updated ${lastScan.moduleVersionCode} -> ${BuildConfig.VERSION_CODE}, rescanning")
        }

        verifyFlow.update { current ->
            current?.copy(
                phase = if (needsScan) VerifyPhase.Running else VerifyPhase.Idle,
                scanOrigin = if (needsScan) origin else null,
                installedAgsaVersion = agsaPkg?.versionCode,
                installedAgsaVersionName = agsaPkg?.versionName,
                installedAgsaLastUpdateTime = agsaPkg?.lastUpdateTime ?: 0L,
            )
        }

        if (needsScan) runScanAndUpdate()
    }

    private fun resetAdsCounter() {
        viewModelScope.launch(ioDispatcher) {
            repo.resetAdsCounter()
        }
    }

    private fun clearCacheOnly() {
        viewModelScope.launch(ioDispatcher) {
            repo.clearScanCache()
            verifyFlow.update {
                it?.copy(
                    lastResult = null,
                    scanProgress = emptyList(),
                    scanModuleVersion = 0,
                )
            }
        }
    }

    private fun verify() {
        if (!transitionToManualScan()) return
        viewModelScope.launch { runScanAndUpdate() }
    }

    private fun transitionToManualScan(): Boolean {
        val current = verifyFlow.value ?: return false
        if (current.phase == VerifyPhase.Running) return false
        verifyFlow.update {
            it?.copy(
                phase = VerifyPhase.Running,
                scanOrigin = ScanOrigin.Manual,
                scanProgress = emptyList(),
            )
        }
        return true
    }

    private suspend fun runScanAndUpdate() {
        if (verboseFlow.value) Log.d(TAG, "scan started")
        val steps = mutableListOf<ScanStep>()
        val startTime = System.currentTimeMillis()
        val result =
            runCatching { scan(steps) }.getOrElse { t ->
                Log.e(TAG, "scan threw", t)
                VerifyResult.Failure("Unexpected exception", t.message)
            }
        val elapsed = System.currentTimeMillis() - startTime
        val installed = withContext(ioDispatcher) { currentAgsaPackageInfo() }
        val origin = verifyFlow.value?.scanOrigin
        verifyFlow.update { current ->
            val preserved =
                when (result) {
                    is VerifyResult.Success -> result
                    is VerifyResult.Failure -> current?.lastResult ?: result
                }
            val refreshError =
                if (origin == ScanOrigin.Background && result is VerifyResult.Failure) {
                    result.reason
                } else {
                    null
                }
            current?.copy(
                phase = VerifyPhase.Idle,
                lastResult = preserved,
                scanDurationMs = elapsed,
                lastRefreshError = refreshError,
                installedAgsaVersion = installed?.versionCode,
                installedAgsaVersionName = installed?.versionName,
                installedAgsaLastUpdateTime = installed?.lastUpdateTime ?: 0L,
                scanModuleVersion = if (result is VerifyResult.Success) BuildConfig.VERSION_CODE else current.scanModuleVersion,
            )
        }
    }

    private suspend fun scan(steps: MutableList<ScanStep>): VerifyResult =
        withContext(ioDispatcher) {
            val pm = app.packageManager
            val apkPath =
                pm.agsaApkPath()
                    ?: return@withContext VerifyResult.Failure("AGSA not installed on this device")
            val versionCode = pm.agsaVersionCode()

            if (verboseFlow.value) {
                Log.d(TAG, "DexKit scan: agsaV=$versionCode apk=$apkPath")
            }

            val resolved =
                DexKitResolver.resolveAll(apkPath) { name, value ->
                    steps.add(ScanStep(name, value, value != null))
                    verifyFlow.update {
                        it?.copy(scanProgress = steps.toList())
                    }
                }

            if (verboseFlow.value) {
                Log.d(TAG, "DexKit finished: ${resolved.summary()}")
            }

            when (resolved) {
                is ResolvedTargets.Resolved -> {
                    repo.writeResolvedTargets(versionCode, resolved)
                    VerifyResult.Success(versionCode, resolved)
                }

                is ResolvedTargets.Missing -> {
                    VerifyResult.Failure(
                        reason = "Signatures not resolved",
                        detail = resolved.reason,
                    )
                }
            }
        }

    private data class AgsaPackageInfo(
        val versionCode: Long,
        val versionName: String?,
        val lastUpdateTime: Long,
    )

    private fun currentAgsaPackageInfo(): AgsaPackageInfo? {
        val pm = app.packageManager
        return runCatching {
            val info = pm.getPackageInfo(DiscoverAdsFilterModule.AGSA_PKG, 0)
            AgsaPackageInfo(
                versionCode = info.longVersionCode,
                versionName = info.versionName,
                lastUpdateTime = info.lastUpdateTime,
            )
        }.getOrNull()
    }

    companion object {
        private const val TAG = "DiscoverAdsFilter"

        val Factory =
            viewModelFactory {
                initializer { HomeViewModel(this[APPLICATION_KEY] as Application) }
            }
    }
}

private data class Toggles(
    val verbose: Boolean,
    val filterAds: Boolean,
    val filterSearchAds: Boolean,
    val hideAiOverviews: Boolean,
    val hideThreads: Boolean,
    val expressiveLoadingIndicator: Boolean,
    val amoledBlack: Boolean,
    val autoRecovery: Boolean,
    val shareOriginalLink: Boolean,
    val shareStripSourceLine: Boolean,
    val shareCustomLine: String?,
)

private data class FeedToggles(
    val filterAds: Boolean,
    val filterSearchAds: Boolean,
    val hideAiOverviews: Boolean,
    val hideThreads: Boolean,
)

private data class AppearanceToggles(
    val expressiveLoadingIndicator: Boolean,
    val amoledBlack: Boolean,
)

private data class ShareToggles(
    val shareOriginalLink: Boolean,
    val shareStripSourceLine: Boolean,
    val shareCustomLine: String?,
)

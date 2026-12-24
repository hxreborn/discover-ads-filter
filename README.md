<div align="center">

<h1 align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/banner_dark.png">
    <img src="assets/banner_light.png" alt="Discover Feed Filter">
  </picture>
</h1>

<p>An Xposed module that removes ads, sponsored cards and clickbait from the Google Discover feed, in the Pixel Launcher -1 screen and inside the Google app itself. It also hides sponsored results in the Google app's search, and AI Overviews if you turn that on. Hide stories by headline or source with your own filters, share articles with their real link instead of Google's redirect, and turn the Google app pure black with an optional AMOLED theme.</p>

<p><img src="https://raw.githubusercontent.com/hxreborn/discover-ads-filter/assets/showcase.gif" width="640" alt="Animated tour: sponsored cards and clickbait leave the Discover feed, custom filters, hidden Threads posts, real share links, Material 3 loading indicator and auto-repair"></p>


<img src="https://img.shields.io/badge/Android-11%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 11+">
<img src="https://img.shields.io/badge/libxposed-API_101%2B-ff69b4?style=for-the-badge" alt="libxposed API 101+">

</div>

## Requirements

- Android 11+
- An Xposed manager with libxposed API 101 support, such as [LSPosed](https://github.com/LSPosed/LSPosed) or [Vector](https://github.com/JingMatrix/Vector)

## Installation

1. Grab the APK:

    <a href="../../releases"><img src="https://github.com/user-attachments/assets/d18f850c-e4d2-4e00-8b03-3b0e87e90954" height="60" alt="GitHub Releases" /></a>
    <a href="https://f-droid.org/es/packages/eu.hxreborn.discoveradsfilter/"><img src=".github/assets/badge_fdroid.png" height="60" alt="Get it on F-Droid" /></a>

2. Enable the module in LSPosed and scope it to `com.google.android.googlequicksearchbox`.
3. Open the Discover Feed Filter app and tap Scan to resolve hook targets.
4. Force-stop Google App and relaunch.

## Filter packs

Starter filters you can import from News filters, menu, Import:

- [clickbait-en.json](presets/clickbait-en.json), general English clickbait, the same set as the in-app presets but switched on
- [clickbait-es.json](presets/clickbait-es.json), general Spanish clickbait
- [clickbait-de.json](presets/clickbait-de.json), general German clickbait, contributed by [@hanschke](https://github.com/hanschke)

Clickbait looks different in every language. If yours is missing, open a PR with a pack and I'll include it.

## How It Works

The app scans the installed Google App with DexKit, resolving hook targets via protobuf extension field numbers and type signatures, and stores the result in a versioned cache. The hooked process uses the cached targets to filter ad items from the Discover feed.

In Google search, scripts added to the results page hide the sponsored blocks and, if enabled, AI Overviews.

## Related

Also dislike ads in the Google Play Store? Try <a href="https://github.com/hxreborn/playstore-adblock"><img src=".github/assets/playstore-adblock.png" height="16" alt=""> playstore-adblock</a>, a sister module.

## License

<a href="LICENSE"><img src=".github/assets/gplv3.svg" height="90" alt="GPLv3" /></a>

This project is licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE) for details.

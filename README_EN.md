# X AdFree

[简体中文](README.md)

An LSPosed ad-removal module for the X Android app, built with libxposed Modern API 102 and DexKit runtime resolution.

## Features

- Removes ads from the Home timeline (For You / Following).
- Removes ads from post detail pages and replies.
- Filters ads inside nested conversation modules: all-ad modules are removed, while mixed modules retain normal content. PostDetail and Compose filtering preserve the opened focal post even when it is promoted.
- Identifies ads through the target app's data models (URT promoted metadata, entryId prefixes, and the app's own ad predicate) with tri-state verdicts; anything uncertain is passed through, minimizing the chance of normal posts being dropped (not an absolute guarantee).
- Filters at the URT data layer, with additional PostDetail and Compose hooks for paths that bypass that convergence point.
- Locates target methods at runtime with DexKit using multi-feature fingerprints (string usage, method signature, type shape) and caches results per installed target identity; subsequent launches hit the cache without re-resolving.
- The URT emit hook has a runtime witness: filtering starts only after a real URT entry shape is observed. Startup wrappers and non-List signals receive bounded grace windows; persistent mismatches unhook that target and invalidate its cache entry.
- Does not modify the X APK, intercept network requests, run background services or polling, acquire wake locks, or use Frida. The only bundled native library is DexKit's own `libdexkit.so`, used only during resolution.

## Compatibility

| Component | Requirement |
| --- | --- |
| Target app | Dynamically adapted to X 12.x minor versions; adds support for 12.48.0-prod.01 (versionCode 312480001), with device results provided by Costben in PR #1; 12.17.0-release.0 is the historical verification baseline |
| Android | Android 9.0 (API 28) or later |
| Framework | Official LSPosed with libxposed Modern API 102 support |
| Module version | 2.1.0 (versionCode 22) |

The contributor verified 12.48.0 on a device before the final code cleanup. This 2.1.0 release preparation covers local builds and automated checks only, without a fresh device regression run. 12.17.0 has not been re-tested for this release; 12.3.1 remains a historical compatibility seed only.

The module resolves its targets through feature fingerprints, shape verification, and a runtime witness instead of hard-coded class tables. **Engineering definition of "minor-version agnostic"**: ordinary X minor upgrades need no per-version hook table; while business semantics and call structure remain recognizable, runtime DexKit + Verifier + Witness relocate targets automatically; a generational redesign may require re-analysis and a Resolver update. Zero-maintenance compatibility with arbitrary future versions is not promised. If a future X refactor invalidates every fingerprint, the module fails open — X keeps working unfiltered — until an updated module release.

X releases after 11.82.0 include `libpairipcore.so`. Before using this module, select X (`com.twitter.android`) under **LSPosed Settings → Restore inline hooks**. Without this option, X may terminate during a cold start.

## How it works (short version)

1. When the X main process starts, the module records the installed target identity (package, APK and split sizes, signing certificate hash, versionCode) as a stable token; versionCode is a cache-invalidation factor only, never a behavior branch.
2. On first run, DexKit discovers emit candidates through seven entries (five high-entropy business strings, a structural entry, and a historical seed) and scores them on orthogonal features. Early stopping requires both ad-removal reasons and metric semantics. Ambiguous or weak tops receive up to five read-only probes and are promoted only after at least two real invocations with a healthy shaped-element ratio.
3. Model resolution tries semantic names first. For obfuscated models, accessor return types and implementation counts identify the URT interface; `toString()` string fingerprints identify promoted metadata and nested module types, whose values are read through accessors or field types. PostDetail and Compose targets are resolved separately through strings and method signatures.
4. The app's own boolean ad predicate only contributes a weight below the removal threshold until a runtime semantic witness correlates it with independent evidence on real items — a single mis-resolved helper can never delete normal content, and a contradicting helper is disabled outright.
5. Results, including the new model and UI targets, are cached per identity (atomic replace, at most 5 identities, LRU eviction) and checked individually on load. The upgraded cache format automatically invalidates old entries after installation; clearing X's app data is unnecessary.
6. Once the URT emit witness passes, that hook replaces ArrayList outputs only; unknown List implementations pass through. Separate PostDetail and Compose hooks handle state objects and persistent lists. Only confirmed ads are removed; uncertain content and mixed modules that cannot be rebuilt safely remain unchanged.
7. The bootstrap state machine is serialized on one worker thread; READY/DEGRADED are frozen terminal states. The 20s bootstrap watchdog covers the resolve phase only, and the probe window has its own independent 30s deadline.

See [X 12.48.0 model obfuscation and PostDetail filtering](docs/analysis-12.48.0.md) for the latest adaptation analysis, and [the historical X 12.17.0 analysis](docs/analysis-12.17.0.md) for the earlier architecture, state machine, and discovery matrix.

## Installation

1. Download and install the APK from GitHub Releases.
2. Confirm that X is selected under the LSPosed inline-hook restoration setting described above.
3. Enable X AdFree in LSPosed. Its static scope contains only X.
4. Force-stop X and open it again. The first launch, or a launch after cache invalidation, performs DexKit resolution; timing depends on the device and X version. Later launches reuse valid cached targets.

The module has no settings screen. Its enabled state, scope, and inline-hook restoration option are managed through the LSPosed GUI.

## Building

The project requires JDK 17 and Android SDK 35. Gradle must be able to download `io.github.libxposed:api:102.0.0` and `org.luckypray:dexkit:2.0.6` from Maven Central.

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

Test APKs are written to `app/build/outputs/apk/debug/`. Signed builds for general users are available from GitHub Releases.

For a local signed release, use your own `signing-private/signing.properties` and signing key, then run under JDK 17:

```powershell
.\gradlew.bat --no-daemon clean :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease
```

Release APKs are written to `app/build/outputs/apk/release/`; a signed release requires the signing configuration. Do not commit signing material, `local.properties`, or build outputs.

## Updates and acknowledgements

The functionality in 2.1.0 comes from **[PR #1](https://github.com/yylsping/x-adfree/pull/1), contributed by [Costben](https://github.com/Costben) and merged into this project**: X 12.48.0 model obfuscation support, PostDetail and Compose filtering, nested module handling, and the accompanying tests and analysis. Special thanks to Costben for the implementation, analysis, and verification.

See the [2.1.0 Release Notes](docs/release-notes/22-2.1.0.md).

## License

This project is licensed under the [MIT License](LICENSE).

## Disclaimer

This project is intended for learning, research, and personal-device use only. It is not affiliated with or endorsed by X Corp., Twitter, or the LSPosed project. Ensure that your use complies with applicable law and relevant terms of service.

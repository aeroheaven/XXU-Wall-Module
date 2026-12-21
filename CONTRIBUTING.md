# Contributing

## Development Setup

1. Fork the repository
2. Clone locally: `git clone https://github.com/<your-user>/XXU-Wall-Module.git`
3. Open in Android Studio (Hedgehog+) or use CLI with JDK 17
4. Build: `./gradlew assembleDebug`
5. Test on a real device with LSPosed installed

## Important Guidelines

### QQ Version Compatibility

All reflection-based class/method references **must** be annotated with:
```kotlin
// ⚠ VERIFY on device: <jadx search hint>
```

If you confirm a path works for a specific version, update `VersionBridge.kt` with the boundary.

### No Breaking Protocol Changes

- Do not alter Qzone CGI field names without a fallback
- Do not change p_skey extraction without testing both paths
- Add new paths as fallbacks; do not replace existing ones

### PR Checklist

- [ ] `./gradlew assembleDebug` passes
- [ ] New reflection paths have `⚠ VERIFY` comments
- [ ] No WebView.CookieManager primary dependency (only as last fallback)
- [ ] README updated if new milestone implemented
- [ ] No content that facilitates spam, fraud, or platform rule evasion

### Testing

Since this is an Xposed module, testing requires:
1. A device/emulator with Root + LSPosed, or
2. LSPatch-patched QQ APK

Run `adb logcat -s XXUWall` and verify expected output appears.

# BatteryLens Changelog

## v3.5 (versionCode 9)
- **Fast-charge wattage & power trends** *(pending first Gradle build after folder move)*: battery-side W tier classification (`Slow` / `Standard` / `Fast` / `Super fast`), Android negotiated charger ceiling, signed power trend chart, and SQLite power column.
- **Bypass charging** *(pending first Gradle build after folder move)*: automatic mid-level bypass detection avoiding false positives on 80%/85%/90%/95% charge-protection holds, manual Gaming Bypass Mode toggle, calibration protection during bypass, 24h bypass duration tracking, and blue ring/badge/widget/tile/notification states.
- **Phase 12 — Charger & cable profiles + report cards**: automatic bucketing by plug type, negotiated watts, and voltage; user naming; ranking by real peak watts delivered; underperforming cable/charger warnings; session report cards with `0→50%` / `50→80%` splits, average/peak watts, fast-charge time, and bypass time.
- **Phase 13 — Deeper battery health**: internal resistance estimate (`ΔV/ΔI` on plug/unplug jumps), confidence bands on the health chart, projected months to 80% health, and daily battery stress score (0–100).
- **Phase 14 — Gaming & bypass insights**: automatic screen-on plugged gaming session logging, peak heat comparison (`bypass` vs `normal`), optional bypass start/stop and gaming heat notifications, and 24h bypass totals on the Quick Settings tile and widgets.
- **Phase 15 — Smarter alerts**: overnight charging detection, charger throttle warning, quiet hours (muting non-heat alerts), charge-by reminder, and SQLite alert history viewer.
- **Phase 16 — UI, accessibility & localization**: Material You dynamic colors on Android 12+, responsive two-pane tablet layout (`>=720dp`), first-run onboarding dialog, Simplified Chinese (`zh-rCN`) and Malay (`ms`) translations, and shareable PNG charge report cards via read-only `ReportFileProvider`.
- **Phase 17 — Data & backup**: weekly SAF auto-backup keeping the latest 4 copies, configurable history retention (`7d`/`30d`/`90d`/`1y`), manual purge button, `BackupCodec` v2 (backwards-compatible with v1), and full CSV export combining charges and gaming sessions.
- **Phase 18 — Architecture & diagnostics**: extracted `MainExportHelper`, `MainPermissionsHelper`, `BatteryDiagnostics`, and `AppSettings`; debug `StrictMode`; local bounded crash logger + viewer; in-app self-test runner; expanded GitHub Actions artifact upload.
- **Phase 19 — App's own battery use**: `SelfMetrics` tracks samples, wakeups, DB writes, notification/widget updates, and worker CPU time; bypass charging relaxes background polling to 3 minutes.
- **Phase 20 — Release readiness**: optional external release signing configuration, explicit R8 keep rules, `PRIVACY.md`, `docs/RELEASE_SIGNING.md`, in-app What's New dialog, and refined `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` wording.

## v3.4 (versionCode 8)
- Android 17 (`compileSdk 37` / `targetSdk 37`) compliance, `minSdk 24`, auto-monitoring enabled by default, reboot/update recovery + persisted `JobScheduler` watchdog, SQLite WAL + session migration, zero-allocation custom charts, and R8 shrinking.

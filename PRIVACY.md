# Privacy Policy — BatteryLens

BatteryLens is designed to be **completely offline**.

- **No network access**: BatteryLens does not request `INTERNET` permission and never sends battery readings, device info, crash logs, or analytics to any server.
- **Local storage only**: Readings, charging sessions, charger profiles, gaming sessions, alert history, and local crash logs stay strictly on your device inside app-private storage (excluded from cloud backup and device transfer via `data_extraction_rules.xml` and `backup_rules.xml`).
- **User-controlled exports**: CSV exports, JSON backups, weekly auto-backups, and shared charge report card PNG images are written only when and where you explicitly choose using Android's system file picker or share sheet.
- **Foreground monitoring**: When Automatic monitoring is enabled, BatteryLens keeps a silent persistent notification solely to observe charging transitions, charge-counter checkpoints, bypass status, and optional battery alerts. You can turn it off at any time inside the app, from the notification action, or from the Quick Settings tile.
- **Deletion**: You can delete individual sessions, purge old readings, clear live history, clear calibration history, clear crash logs, or uninstall the app to erase all stored data.

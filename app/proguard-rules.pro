# Keep line numbers so CrashLogger produces readable offline stack traces.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Manifest components (Activities, Services, Receivers, Providers, Widgets)
-keep public class com.darren.batterylens.MainActivity { *; }
-keep public class com.darren.batterylens.BatteryMonitorService { *; }
-keep public class com.darren.batterylens.MonitorWatchdogJobService { *; }
-keep public class com.darren.batterylens.BatteryLensTileService { *; }
-keep public class com.darren.batterylens.PowerEventReceiver { *; }
-keep public class com.darren.batterylens.ReportFileProvider { *; }
-keep public class com.darren.batterylens.BatteryWidgetCompactProvider { *; }
-keep public class com.darren.batterylens.BatteryWidgetSquareProvider { *; }
-keep public class com.darren.batterylens.BatteryWidgetWideProvider { *; }
-keep public class com.darren.batterylens.BatteryWidgetDashboardProvider { *; }
-keep public class com.darren.batterylens.BatteryWidgetProvider { *; }

# Keep BackupCodec/Session model classes safe during optimization
-keep class com.darren.batterylens.BackupCodec$BackupData { *; }
-keep class com.darren.batterylens.CalibrationStore$Session { *; }

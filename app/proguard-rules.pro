# GameTime
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, Exception

# Componentes declarados no Manifest já são mantidos pelo AGP, mas estas regras são seguras
-keep class com.marinov.gametime.logic.bluetooth.ControllerService { *; }
-keep class com.marinov.gametime.logic.bluetooth.ControllerEventReceiver { *; }
-keep class com.marinov.gametime.logic.BootReceiver { *; }
-keep class com.marinov.gametime.logic.apps.PackageEventReceiver { *; }

# Root
-keep class com.marinov.gametime.logic.root.RootShell { *; }

# JSON/org.json já é mantido pelo framework, mas evitar otimizações agressivas em modelos simples
-keepclassmembers class com.marinov.gametime.logic.settings.** { *; }
-keepclassmembers class com.marinov.gametime.logic.power.** { *; }
-keepclassmembers class com.marinov.gametime.logic.display.** { *; }

-dontwarn org.jetbrains.annotations.**
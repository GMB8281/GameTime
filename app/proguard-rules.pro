# GameTime — regras de release
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, Exception

# =====================================================================
# Correção do crash:
# java.lang.IllegalAccessError:
#   Class kotlin.collections.i extended by class y7 is inaccessible
#
# As partes multifile do Kotlin stdlib (CollectionsKt__*, ArraysKt__* etc.)
# são package-private e herdam umas das outras. Se o R8 mantiver uma parte
# no pacote original e repackaged/mergear outra para fora, o ART rejeita.
#
# Estas regras prendem os nomes/pacotes das partes, mas ainda permitem
# shrinking e optimization, então o impacto nas métricas do Play é mínimo.
# =====================================================================
-keep,allowshrinking,allowoptimization class kotlin.**Kt__*
-keep,allowshrinking,allowoptimization class kotlin.collections.CollectionsKt__*
-keep,allowshrinking,allowoptimization class kotlin.collections.ArraysKt__*
-keep,allowshrinking,allowoptimization class kotlin.text.StringsKt__*
-keep,allowshrinking,allowoptimization class kotlin.io.FilesKt__*
-keep,allowshrinking,allowoptimization class kotlin.LazyKt__*

# Singletons de coleções vazias: evita merge/repackage cruzado.
-keep,allowshrinking class kotlin.collections.EmptyList
-keep,allowshrinking class kotlin.collections.EmptySet
-keep,allowshrinking class kotlin.collections.EmptyMap

# =====================================================================
# AndroidX Startup / Lifecycle
# O InitializationProvider instancia Initializers via meta-data do Manifest.
# =====================================================================
-keep class androidx.startup.** { *; }
-keep class * extends androidx.startup.Initializer { *; }
-keep class androidx.lifecycle.ProcessLifecycleInitializer { *; }

# =====================================================================
# Componentes do app
# =====================================================================
-keep class com.marinov.gametime.logic.bluetooth.ControllerService { *; }
-keep class com.marinov.gametime.logic.bluetooth.ControllerEventReceiver { *; }
-keep class com.marinov.gametime.logic.BootReceiver { *; }
-keep class com.marinov.gametime.logic.apps.PackageEventReceiver { *; }

# Root
-keep class com.marinov.gametime.logic.root.RootShell { *; }

-dontwarn org.jetbrains.annotations.**
# Código do app fica intacto (evita surpresas com reflexão/serviços); as bibliotecas são reduzidas.
-keep class com.xtreamtv.** { *; }
-keepclassmembers class * extends android.app.Activity { *; }

# libmpv: o código nativo chama métodos Java por nome (reflexão JNI); sem isto o release quebra
-keep class dev.jdtech.mpv.** { *; }

# NanoHTTPD (servidor local de configuração por QR code)
-keep class fi.iki.elonen.** { *; }
-dontwarn fi.iki.elonen.**

# OkHttp/Okio: provedores TLS opcionais
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**

# trailer do destaque: o WebView chama estes métodos pelo nome
-keepclassmembers class com.xtreamtv.home.HeroTrailer$Bridge { @android.webkit.JavascriptInterface <methods>; }

# WorkManager: o worker é criado por reflexão pelo nome da classe
-keep class * extends androidx.work.ListenableWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }

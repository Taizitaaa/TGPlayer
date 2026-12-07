# Código do app fica intacto (evita surpresas com reflexão/serviços); as bibliotecas são reduzidas.
-keep class com.xtreamtv.** { *; }
-keepclassmembers class * extends android.app.Activity { *; }

# NanoHTTPD (servidor local de configuração por QR code)
-keep class fi.iki.elonen.** { *; }
-dontwarn fi.iki.elonen.**

# OkHttp/Okio: provedores TLS opcionais
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**

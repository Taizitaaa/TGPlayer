import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.xtreamtv"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.xtreamtv"
        minSdk = 26          // o libmpv (mpv) exige Android 8.0+
        targetSdk = 35
        // No GitHub Actions o número sobe a cada build (VERSION_CODE); é com ele que o app sabe se há versão nova
        val code = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 3
        versionCode = code
        versionName = "2.0.${System.getenv("BUILD_NUMBER") ?: code.toString()}"
        // "dono/repositório" do GitHub: o Actions preenche sozinho; é de onde o app busca as atualizações
        // mpv traz bibliotecas nativas grandes: só as arquiteturas de TV/celular reais (sem x86)
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        // endereço do Worker que guarda a chave do TMDB (variável TMDB_PROXY no GitHub); a chave em si nunca entra no APK
        buildConfigField("String", "TMDB_PROXY", "\"${System.getenv("TMDB_PROXY")?.trim() ?: ""}\"")
        buildConfigField("String", "UPDATE_REPO", "\"${System.getenv("GITHUB_REPOSITORY") ?: ""}\"")
    }

    buildFeatures { buildConfig = true }

    // Chave FIXA: todo build sai assinado igual, então o Android aceita atualizar por cima (sem desinstalar).
    // A keystore NÃO fica no repositório: o GitHub Actions a restaura dos secrets e passa o caminho/senhas por ambiente.
    signingConfigs {
        create("fixed") {
            val ks = System.getenv("KEYSTORE_FILE")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8 + remoção de recursos não usados: app menor e mais rápido
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Só assina se a keystore veio do ambiente (GitHub Actions); em build local o release sai sem assinatura
            if (System.getenv("KEYSTORE_FILE") != null) {
                signingConfig = signingConfigs.getByName("fixed")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    // instala o Baseline Profile (src/main/baseline-prof.txt) no primeiro uso: menos travadas
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt.coil3:coil:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")   // Coil 3: rede em artefato separado
    implementation("androidx.work:work-runtime-ktx:2.10.0")       // atualização da lista em segundo plano
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-datasource-okhttp:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    // mpv: player de reserva para os canais que o ExoPlayer não abre
    implementation("dev.jdtech.mpv:libmpv:1.0.0")
}

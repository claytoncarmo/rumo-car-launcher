plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Versão e chave vêm do CI (ver android/README.md): -PrumoVersionName=1.2.3 -PrumoVersionCode=1234 e as variáveis
// RUMO_KEYSTORE, RUMO_KEYSTORE_PASSWORD, RUMO_KEY_ALIAS e RUMO_KEY_PASSWORD. Sem elas (build local), a versão é
// "0.0.0-dev" e o APK sai assinado com a chave de depuração do próprio Android SDK.
val rumoVersionName = providers.gradleProperty("rumoVersionName").orElse("0.0.0-dev").get()
val rumoVersionCode = providers.gradleProperty("rumoVersionCode").map(String::toInt).orElse(1).get()
// -PrumoDev (teste local pelo adb): a versão de celular sai como app.rumo.phone.dev, que convive com a instalada pelo
// CI (outra chave de assinatura: o Android recusa instalar por cima, e desinstalar apagaria os arquivos do app)
val rumoDev = providers.gradleProperty("rumoDev").isPresent
val rumoKeystore = System.getenv("RUMO_KEYSTORE")?.let(::file)?.takeIf { it.isFile }

android {
    namespace = "app.rumo"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.rumo"
        // O aparelho de referência é Android 9 (API 28), embora exiba "15"
        minSdk = 26
        targetSdk = 34
        versionCode = rumoVersionCode
        versionName = rumoVersionName
    }

    // Duas versões do mesmo app: a do multimídia (tela inicial, com os serviços do aparelho HCN: rádio FM, fonte de
    // áudio, farol, reinício) e a de celular (app comum, sem nada do multimídia; outro identificador, para as duas
    // poderem estar instaladas). O que muda no código é decidido por BuildConfig.PHONE; o manifesto da tela inicial e
    // as permissões do HCN ficam em src/headunit.
    flavorDimensions += "target"
    productFlavors {
        create("headunit") {
            dimension = "target"
            isDefault = true
            buildConfigField("boolean", "PHONE", "false")
            // Só o processador do aparelho (32 bits): o APK com o MapLibre fica bem menor
            ndk { abiFilters += "armeabi-v7a" }
        }
        create("phone") {
            dimension = "target"
            applicationIdSuffix = if (rumoDev) ".phone.dev" else ".phone"
            buildConfigField("boolean", "PHONE", "true")
            // Celulares novos já não rodam apps só de 32 bits
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
    }
    // No celular, o player do rádio online (o mesmo serviço do app à parte) vem dentro do Rumo: o motivo do app à parte
    // (o firmware do multimídia encerra quem tocou mídia na troca de fonte) não existe lá
    sourceSets["phone"].java.srcDir("../webradio/src/main/java")

    // Chave fixa do projeto (guardada como segredo do CI): as versões novas instalam por cima das antigas
    signingConfigs {
        if (rumoKeystore != null) {
            create("rumo") {
                storeFile = rumoKeystore
                storePassword = System.getenv("RUMO_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RUMO_KEY_ALIAS")
                keyPassword = System.getenv("RUMO_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            signingConfigs.findByName("rumo")?.let { signingConfig = it }
        }
        // O CI publica o release: sem "debuggable" o ART compila e roda o app bem mais rápido que no debug. Sem R8
        // (isMinifyEnabled = false): o app usa reflexão em serviços do fabricante e isso pede regras testadas no aparelho
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("rumo") ?: signingConfigs.getByName("debug")
        }
    }

    // O CI não roda o lint (o debug não rodava); sem isto o lintVital do release poderia barrar a publicação
    lint {
        checkReleaseBuilds = false
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // O protocolo com o app do rádio online (android/shared) entra nos dois apps
    sourceSets["main"].java.srcDir("../shared")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Só foundation (sem Material): o visual é próprio e o aparelho é modesto
    val compose = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(compose)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.13.1")
    // Mapa vetorial offline (PMTiles desde a 11.7). A linha 11 usa OpenGL ES 3 (o Mali-T720 tem 3.1);
    // a 13 passou a usar Vulkan por padrão.
    implementation("org.maplibre.gl:android-sdk:11.13.5")
    // Player do rádio online embutido na versão de celular (a mesma versão do app à parte)
    val media3 = "1.5.1"
    "phoneImplementation"("androidx.media3:media3-exoplayer:$media3")
    "phoneImplementation"("androidx.media3:media3-exoplayer-hls:$media3")

    testImplementation("junit:junit:4.13.2")
    // O org.json do Android é só um molde nos testes de JVM; com este os manifestos podem ser lidos neles
    testImplementation("org.json:json:20240303")
}

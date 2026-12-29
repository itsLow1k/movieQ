import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

val releaseVersion = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}
// Secrets stay in an ignored local file or environment variables, never in the build script.
val releaseSecrets = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
fun signingValue(name: String, environment: String): String? =
    providers.environmentVariable(environment).orNull?.takeIf { it.isNotBlank() }
        ?: releaseSecrets.getProperty(name)?.takeIf { it.isNotBlank() }
val releaseStoreFile = signingValue("storeFile", "RUTORRENT_STORE_FILE")
val releaseStorePassword = signingValue("storePassword", "RUTORRENT_STORE_PASSWORD")
val releaseKeyAlias = signingValue("keyAlias", "RUTORRENT_KEY_ALIAS")
val releaseKeyPassword = signingValue("keyPassword", "RUTORRENT_KEY_PASSWORD")
val hasReleaseSigning = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword).all { it != null }
val posterDefaults = Properties().apply {
    rootProject.file("poster-defaults.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
val defaultKinopoiskKey = providers.environmentVariable("RUTORRENT_KINOPOISK_KEY").orNull
    ?: posterDefaults.getProperty("kinopoiskApiKey", "")
require(defaultKinopoiskKey.length <= 4096 && defaultKinopoiskKey.all { it.code in 33..126 }) { "Invalid default poster credential" }

// Keep the document order and normalization identical to TermsActivity.readDocuments.
val legalDocuments = listOf("LICENSE", "docs/PRIVACY.md").map { rootProject.layout.projectDirectory.file(it) }
val legalText = legalDocuments.joinToString("\n\n") { document ->
    providers.fileContents(document).asText.get().removePrefix("\uFEFF").replace("\r\n", "\n")
}
val legalDigest = MessageDigest.getInstance("SHA-256").digest(legalText.toByteArray())
    .joinToString("") { "%02x".format(it) }

val reportKey = providers.environmentVariable("MOVIEQ_REPORT_KEY").orNull
    ?: File(gradle.gradleUserHomeDir, "movieq-count.key").takeIf { it.isFile }?.readText()?.trim().orEmpty()
require(reportKey.isEmpty() || reportKey.matches(Regex("[0-9a-f]{64}")))

android {
    namespace = "ru.movieq.tv"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        buildConfigField("String", "REPORT_KEY", "\"$reportKey\"")
        applicationId = "ru.movieq.tv"
        minSdk = 23
        targetSdk = 37
        versionCode = releaseVersion.getProperty("versionCode").toInt()
        versionName = releaseVersion.getProperty("versionName")
        buildConfigField("String", "DEFAULT_KINOPOISK_API_KEY", "\"" + defaultKinopoiskKey.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")

        buildConfigField("String", "LEGAL_DOCUMENTS_SHA256", "\"$legalDigest\"")
        testInstrumentationRunner = "ru.movieq.tv.MovieQTestRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) create("release") {
            storeFile = rootProject.file(releaseStoreFile!!)
            storePassword = releaseStorePassword
            keyAlias = releaseKeyAlias
            keyPassword = releaseKeyPassword
        }
    }
    buildTypes {
        debug {
            buildConfigField("String", "REPORT_KEY", "\"" + "0".repeat(64) + "\"")
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            resValue("string", "app_name", "movieQ (debug)")
        }
        release {
            // R8 code shrinking/optimization для release-сборки: убирает неиспользуемый
            // код (в т.ч. неиспользуемые части OkHttp/Compose/AndroidX), сокращает
            // количество загружаемых классов и методов — меньше APK, быстрее холодный
            // старт и ниже базовое потребление памяти процессом. Приложение не
            // использует рефлексию/сериализацию по именам полей (нет Gson/Moshi).
            // Методы поискового JavascriptInterface защищены отдельным правилом
            // в app/src/main/keepRules/rules.keep.
            optimization {
                enable = true
            }
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
        }
        // Isolated, optimized APK for emulator smoke checks, never a distribution artifact.
        create("releaseCheck") {
            initWith(getByName("release"))
            buildConfigField("String", "REPORT_KEY", "\"\"")
            applicationIdSuffix = ".releasecheck"
            versionNameSuffix = "-releasecheck"
            resValue("string", "app_name", "movieQ (release check)")
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    buildFeatures {
        compose = true
        resValues = true
        buildConfig = true
    }
    packaging.resources.excludes += setOf(
        "META-INF/services/java.net.spi.InetAddressResolverProvider",
        "META-INF/services/sun.net.spi.nameservice.NameServiceDescriptor"
    )
    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}

dependencies {
    constraints {
        implementation(libs.guava) {
            because("Media3 requests an older Guava affected by GHSA-xxph-c9ww-hj94")
        }
    }
    coreLibraryDesugaring(libs.desugar.jdk.nio)
    implementation("androidx.work:work-runtime:2.10.1")
    implementation(libs.jsoup)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.hls)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.okhttp)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.androidx.webkit)
    testImplementation(libs.junit)
    testImplementation(libs.json)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}

val legalAssets = tasks.register<Sync>("prepareLegalAssets") {
    from(legalDocuments)
    into(layout.buildDirectory.dir("generated/legalAssets"))
}
android.sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/legalAssets").get().asFile)
tasks.named("preBuild").configure { dependsOn(legalAssets) }

if (hasReleaseSigning && reportKey.isEmpty()) {
    tasks.matching { it.name == "preReleaseBuild" }.configureEach {
        doFirst { error("Signed movieQ release requires MOVIEQ_REPORT_KEY or movieq-count.key") }
    }
}

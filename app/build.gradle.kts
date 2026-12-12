import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
}

// Providers API so configuration cache tracks version.properties as an input
// instead of a silent raw file read at configuration time.
val versionPropsProvider = providers
    .fileContents(rootProject.layout.projectDirectory.file("version.properties"))
    .asText
    .map { text ->
        Properties().apply { load(text.byteInputStream()) }
    }

val versionCodeProp = versionPropsProvider
    .map { it.getProperty("VERSION_CODE", "1").toIntOrNull() ?: 1 }
    .orElse(1)
val versionNameProp = versionPropsProvider
    .map { it.getProperty("VERSION_NAME", "1.1.0") }
    .orElse("1.1.0")
// Signing secrets live in the macOS keychain. Retrieve them with
// `eval "$(./scripts/android signing-env)"` before running assembleRelease.
val releaseStorePassword = providers.environmentVariable("KUJIRA_MANGA_RELEASE_STORE_PASSWORD").orNull
val releaseKeyPassword = providers.environmentVariable("KUJIRA_MANGA_RELEASE_KEY_PASSWORD").orNull

// Lazy provider — do not .get()/getOrElse() at configuration time, or every
// commit invalidates the configuration cache for debug builds too.
fun gitHashProvider() = providers
    .exec {
        commandLine("git", "rev-parse", "--short", "HEAD")
        isIgnoreExitValue = true
    }
    .standardOutput
    .asText
    .map { it.trim().ifBlank { "unknown" } }


androidComponents {
    onVariants { variant ->
        val versionName = versionNameProp.get()
        variant.outputs.forEach { output ->
            if (output is com.android.build.api.variant.impl.VariantOutputImpl) {
                if (variant.buildType == "debug") {
                    output.outputFileName.set("kujira-manga_v${versionName}_debug.apk")
                } else {
                    output.outputFileName.set(
                        gitHashProvider().map { hash ->
                            "kujira-manga_v${versionName}_${hash}.apk"
                        }
                    )
                }
            }
        }
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
    }
}

android {
    namespace = "com.par9uet.jm"
    compileSdk = 37

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("release-key/Kujira-Manga-Key.p12")
            storePassword = releaseStorePassword
            keyAlias = "Kujira-Manga-Key"
            keyPassword = releaseKeyPassword
        }
    }

    defaultConfig {
        applicationId = "kujira.manga"
        minSdk = 30
        targetSdk = 37
        versionCode = versionCodeProp.get()
        versionName = versionNameProp.get()

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        // Aligned with the Eclipse Temurin 21 language level (see gradle.properties).
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures {
        compose = true
        buildConfig = true
        aidl = false
        renderScript = false
        shaders = false
    }
    lint {
        lintConfig = file("lint.xml")
        // lintVital on assembleRelease was a large fixed cost; run lint on demand
        // via ./gradlew lint / Android Studio instead of every release package.
        checkReleaseBuilds = false
        abortOnError = false
        htmlReport = false
        xmlReport = false
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Keep the standalone scanner and Gradle tests on the same dependency rules.
val checkArchitecture by tasks.registering(Exec::class) {
    group = "verification"
    description = "Check package boundaries and dependency cycles in the main Kotlin sources."
    workingDir(rootDir)
    commandLine("python3", "scripts/check-coupling.py", "--strict-cycles", "--boundaries")
}

tasks.withType<Test>().configureEach {
    dependsOn(checkArchitecture)
}

ksp {
    // Room: keep KSP incremental; emit Kotlin to avoid Java stub/descriptor detours.
    arg("room.incremental", "true")
    arg("room.generateKotlin", "true")
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(libs.androidx.work.runtime.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.navigation.runtime.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.okhttp)
    // 上游 jmcomic-core 把 okhttp-urlconnection 钉在 4.12.0，而它引用的 okhttp3.internal.Util
    // 在 OkHttp 5 已被删除。显式依赖把它拉齐到同一版本，避免 4/5 混装的 SDK 运行时崩溃。
    implementation(libs.okhttp.urlconnection)
    implementation(libs.gson)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.retrofit)
    implementation(libs.retrofit.converter.gson)
    implementation(libs.retrofit.converter.scalars)
    implementation(libs.material.icons.extended)
    implementation(libs.koin.androidx.compose)
    implementation(libs.koin.androidx.compose.navigation)
    implementation(libs.koin.androidx.workmanager)
    implementation(libs.okhttp.logging.interceptor)
    implementation(libs.paging3.runtime)
    implementation(libs.paging3.compose)
    implementation(libs.kizitonwose.calendar)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.paging)
    implementation(libs.jmcomic.api)
    implementation(libs.jmcomic.core) {
        exclude(group = "org.sejda.imageio", module = "webp-imageio")
    }
    implementation(libs.jmcomic.android.support)
    // Override the upstream parser version containing GHSA-pmhh-3w7g-xqp8.
    implementation(libs.jsoup)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver3)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}

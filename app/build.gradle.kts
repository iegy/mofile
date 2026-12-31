import java.io.ByteArrayOutputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

fun gitShortSha(): String = try {
    val out = ByteArrayOutputStream()
    val p = ProcessBuilder("git", "rev-parse", "--short=7", "HEAD").directory(rootDir).redirectErrorStream(true).start()
    p.inputStream.copyTo(out)
    p.waitFor()
    out.toString().trim().takeIf { p.exitValue() == 0 && it.isNotEmpty() } ?: "nogit"
} catch (e: Exception) { "nogit" }

val appVersionName = "1.0.0-beta4"
val shortSha = gitShortSha()

android {
    namespace = "net.iegy.mofile"
    compileSdk = 36

    defaultConfig {
        applicationId = "net.iegy.mofile"
        minSdk = 26
        targetSdk = 36
        versionCode = 6
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GIT_SHA", "\"$shortSha\"")
    }

    flavorDimensions += "access"
    productFlavors {
        create("scoped") {
            dimension = "access"
            applicationIdSuffix = ".scoped"
            versionNameSuffix = "-scoped"
            buildConfigField("boolean", "FULL_ACCESS", "false")
        }
        create("full") {
            dimension = "access"
            buildConfigField("boolean", "FULL_ACCESS", "true")
        }
    }

    signingConfigs {
        // Optional stable test-signing key provided only via CI secrets / local env. Never committed.
        val ks = System.getenv("MOFILE_KEYSTORE_FILE")
        if (!ks.isNullOrBlank() && file(ks).exists()) {
            create("mofile") {
                storeFile = file(ks)
                storePassword = System.getenv("MOFILE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("MOFILE_KEY_ALIAS")
                keyPassword = System.getenv("MOFILE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            signingConfigs.findByName("mofile")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("mofile")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets["main"].java.srcDirs("src/main/kotlin")
    sourceSets["test"].java.srcDirs("src/test/kotlin")
    androidResources {
        @Suppress("UnstableApiUsage")
        generateLocaleConfig = true
    }
    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/previous-compilation-data.bin",
            // Text files the encryption and archive libraries carry for desktop Java.
            "META-INF/versions/**", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES", "META-INF/maven/**", "org/bouncycastle/**.properties", "org/bouncycastle/**.bin*", "org/apache/commons/codec/language/**")
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = true
        disable += setOf("MissingTranslation", "AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable", "OldTargetApi")
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin { jvmToolchain(17) }

base.archivesName.set("MoFile-$appVersionName-$shortSha")

dependencies {
    implementation(project(":core"))
    implementation(project(":storage"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.documentfile)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.adaptive)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.coil.gif)
    implementation(libs.androidx.media3.exoplayer)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

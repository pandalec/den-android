import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "de.pandale.den.android"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "de.pandale.den.android"
        minSdk = 31
        targetSdk = 37
        versionCode = 28
        versionName = "0.4.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.cbssh.sshlib)
    implementation(libs.termlib)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}

afterEvaluate {
    val debugUnitTest = tasks.named<Test>("testDebugUnitTest") {
        exclude("**/*IntegrationTest.class")
        systemProperty(
            "robolectric.dependency.repo.url",
            "https://maven-central.storage-download.googleapis.com/maven2",
        )
        systemProperty("robolectric.dependency.repo.id", "mavenCentralMirror")
    }

    tasks.register<Test>("sshIntegrationTest") {
        group = "verification"
        description = "Run real SSH integration tests against the configured den VM."
        outputs.upToDateWhen { false }
        testClassesDirs = debugUnitTest.get().testClassesDirs
        classpath = debugUnitTest.get().classpath
        include("**/*IntegrationTest.class")
        exclude("**/CbsshPasswordIntegrationTest.class")
    }

    tasks.register<Test>("sshPasswordIntegrationTest") {
        group = "verification"
        description = "Run password SSH integration tests against the isolated password fixture."
        outputs.upToDateWhen { false }
        testClassesDirs = debugUnitTest.get().testClassesDirs
        classpath = debugUnitTest.get().classpath
        include("**/CbsshPasswordIntegrationTest.class")
    }

    tasks.register<Test>("sshMinimumIntegrationTest") {
        group = "verification"
        description = "Run the real SSH contract smoke lane against the minimum den version."
        outputs.upToDateWhen { false }
        testClassesDirs = debugUnitTest.get().testClassesDirs
        classpath = debugUnitTest.get().classpath
        include("**/DenMinimumVersionIntegrationTest.class")
        include("**/CbsshPasswordIntegrationTest.class")
    }
}

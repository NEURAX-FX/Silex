import dev.nucleusframework.desktop.application.dsl.NativeImageOptimization
import dev.nucleusframework.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.jetbrains.compose)
    alias(libs.plugins.nucleus)
}

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_25)
        freeCompilerArgs.addAll(
            "-Xjsr305=strict",
        )
    }
}

dependencies {
    implementation(project(":appstream"))
    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.coroutines.core)

    // Nucleus Framework 3.0.10 (Tao no-AWT windowing + Linux OS integration)
    implementation(libs.nucleus.application)
    implementation(libs.nucleus.window.core)
    implementation(libs.nucleus.window.runtime)
    implementation(libs.nucleus.darkmode.detector)
    implementation(libs.nucleus.system.color)
    implementation(libs.nucleus.fs.watcher)
    runtimeOnly(libs.nucleus.graalvm.runtime)

    // Miuix 0.9.5-rc07 (HyperOS 3 UI + Preference + Symbol Icons + Blur)
    implementation(libs.miuix.ui.desktop)
    implementation(libs.miuix.preference.desktop)
    implementation(libs.miuix.icons.symbol.desktop)
    implementation(libs.miuix.blur.desktop)
    implementation(libs.androidx.navigationevent.compose)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

nucleus.application {
    mainClass = "io.silex.desktop.MainKt"

    jvmArgs += listOf(
        "--enable-native-access=ALL-UNNAMED",
    )

    nativeDistributions {
        targetFormats(TargetFormat.Rpm, TargetFormat.Deb, TargetFormat.AppImage)
        packageName = "Silex"
        packageVersion = "0.1.0"
        description = "A simple package manager frontend."
    }

    graalvm {
        isEnabled = true
        javaLanguageVersion = 25
        imageName = "silex-desktop"
        optimization = NativeImageOptimization.SIZE
        buildArgs.addAll(
            "-H:+AddAllCharsets",
            "-J-Xmx1536m",
            "--parallelism=2",
        )
    }
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "512m"
    maxParallelForks = 1
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = false
    }
}

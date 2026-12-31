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
    implementation(project(":backend"))
    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)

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

val imageBuilderHeap = providers.gradleProperty("silex.imageBuilderHeap").orElse("1280m")
val imageBuilderThreads = providers.gradleProperty("silex.imageBuilderThreads").orElse("1")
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
        toolchain { autoDownload.set(false) }
        javaLanguageVersion = 25
        imageName = "silex-desktop"
        optimization = NativeImageOptimization.SIZE
        buildArgs.addAll(
            "-H:+AddAllCharsets",
            "-J-Xmx${imageBuilderHeap.get()}",
            "-J-XX:ActiveProcessorCount=${imageBuilderThreads.get()}",
            "--parallelism=${imageBuilderThreads.get()}",
            "-R:MaxHeapSize=64m",
            "-R:MaxNewSize=8m",
            "-R:MaxHeapFree=4m",
        )
    }
}

val nativeRoot = rootProject.layout.projectDirectory.dir("native")

tasks.register<Sync>("linuxNativeDistribution") {
    group = "distribution"
    description = "Stage a relocatable Linux native application with its transaction plugins"
    dependsOn("createGraalvmNativeDistributable", ":nativeBuild")
    into(layout.buildDirectory.dir("distributions/silex"))
    into("bin") {
        // Nucleus patches RPATH and places Skiko under lib/ relative to java.home.
        from({ (tasks.getByName("copyGraalvmBinaryToOutput") as Copy).destinationDir })
        from(nativeRoot.file("zig-out/bin/silex-appimage-worker"))
        filesMatching(listOf("silex-desktop", "silex-appimage-worker")) {
            permissions { unix("rwxr-xr-x") }
        }
    }
    into("lib") {
        from(nativeRoot.dir("zig-out/lib")) { include("libsilex.so", "libsx-dnf5.so", "libsx-appimage.so") }
    }
    doLast {
        for (name in listOf("silex-desktop", "silex-appimage-worker")) {
            check(destinationDir.resolve("bin/$name").canExecute()) { "Missing executable: bin/$name" }
        }
        check(destinationDir.resolve("bin/lib").listFiles().orEmpty().any { it.name.startsWith("libskiko-") }) {
            "Missing Skiko runtime in bin/lib"
        }
    }
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "256m"
    maxParallelForks = 1
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = false
    }
}

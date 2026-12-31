plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.jetbrains.compose) apply false
    alias(libs.plugins.nucleus) apply false
}

allprojects {
    group = "io.silex"
    version = "0.1.0"
}

fun nativeBuild(name: String, step: String) = tasks.register<Exec>(name) {
    val native = layout.projectDirectory.dir("native")
    workingDir(native)
    environment("JAVA_HOME", System.getProperty("java.home"))
    commandLine("zig", "build", step, "-Doptimize=ReleaseSmall", "-j1")
}

val nativeBuild = nativeBuild("nativeBuild", "install")
val nativeTestLibraries = nativeBuild("nativeTestLibraries", "test-libs")
val nativeTest = nativeBuild("nativeTest", "test")
val nativeOutput = layout.projectDirectory.dir("native/zig-out")

project(":backend") {
    tasks.withType<Test>().configureEach {
        dependsOn(nativeTestLibraries)
        systemProperty("silex.native.dir", nativeOutput.dir("lib").asFile.absolutePath)
        systemProperty("silex.plugin.dir", nativeOutput.dir("test").asFile.absolutePath)
    }
}

project(":desktop") {
    tasks.matching { it.name == "run" }.configureEach { dependsOn(nativeBuild) }
    tasks.withType<JavaExec>().configureEach {
        environment("SILEX_NATIVE_DIR", nativeOutput.dir("lib").asFile.absolutePath)
    }
}

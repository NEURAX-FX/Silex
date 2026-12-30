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

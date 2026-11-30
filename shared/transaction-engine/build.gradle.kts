plugins {
    alias(libs.plugins.kotlin.jvm)
}

group = "com.duewise"
version = "0.1.0"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(11))
    }
}

kotlin {
    jvmToolchain(11)
}

dependencies {
    implementation(libs.jsoup)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
}

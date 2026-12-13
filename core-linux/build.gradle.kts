plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":core-platform"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.dbus.core)
    implementation(libs.dbus.unixsocket)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    // D-Bus/MPRIS contracts are Linux-only; other platforms use NoOpMprisService.
    onlyIf { System.getProperty("os.name").lowercase().contains("linux") }
}

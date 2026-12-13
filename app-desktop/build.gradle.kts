plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":core-platform"))
    implementation(project(":core-vpn"))
    implementation(project(":core-music"))
    implementation(project(":core-lyrics"))
    implementation(project(":core-audio"))
    implementation(project(":core-storage"))
    implementation(project(":core-linux"))

    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.dbus.core)
    implementation(libs.dbus.unixsocket)

    runtimeOnly("org.slf4j:slf4j-nop:2.0.17")

    testImplementation(compose.desktop.uiTestJUnit4)
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.okhttp.mockwebserver)
    testRuntimeOnly(libs.junit.platform.launcher)
}

compose.desktop {
    application {
        mainClass = "io.prismy.app.MainKt"

        nativeDistributions {
            packageName = "Prismy"
            packageVersion = "1.0.0"
            description = "Prismy — YouTube Music + Happ VPN desktop client"
            vendor = "Prismy"
            modules(
                "jdk.httpserver",
                "java.sql",
                "java.naming",
                "java.management",
                "java.security.jgss",
                "jdk.security.auth",
                "jdk.unsupported",
                "java.net.http",
                "jdk.crypto.ec",
                "jdk.crypto.cryptoki",
                "java.logging",
                "java.instrument",
            )
            linux {
                iconFile.set(project.file("src/main/resources/icons/prismy.png"))
                menuGroup = "AudioVideo"
                shortcut = true
            }
            macOS {
                iconFile.set(project.file("src/main/resources/icons/prismy.icns"))
                bundleID = "io.prismy.desktop"
            }
            windows {
                iconFile.set(project.file("src/main/resources/icons/prismy.ico"))
                menuGroup = "Prismy"
                shortcut = true
                upgradeUuid = "9e2d1e7a-6e43-4e62-9f6d-7a4e2c3b1f10"
            }
        }
    }
}

tasks.test {
    useJUnitPlatform()
}

tasks.register("prepareRuntimeLauncher") {
    dependsOn("createDistributable")
    doLast {
        // Linux jpackage app-image strips the java launcher; restore it from the build JDK.
        // macOS/Windows layouts already contain a working runtime launcher.
        if (org.gradle.internal.os.OperatingSystem.current().isLinux) {
            val executableName = "java"
            val source = file("${System.getProperty("java.home")}/bin/$executableName")
            val targetDir = project.file("build/compose/binaries/main/app/Prismy/lib/runtime/bin")
            targetDir.mkdirs()
            val target = targetDir.resolve(executableName)
            source.copyTo(target, overwrite = true)
            target.setExecutable(true, false)
        }
    }
}

tasks.register<Exec>("verifyRuntime") {
    dependsOn("prepareRuntimeLauncher")
    commandLine(
        "bash",
        rootProject.file("scripts/verify-runtime.sh").absolutePath,
        project.file("build/compose/binaries/main/app/Prismy").absolutePath,
        System.getProperty("java.home"),
    )
}

tasks.register<Exec>("packageLinuxTar") {
    dependsOn("createDistributable", "verifyRuntime")
    workingDir = rootProject.projectDir
    doFirst { rootProject.file("dist").mkdirs() }
    commandLine(
        "tar",
        "-czf",
        rootProject.file("dist/prismy-linux.tar.gz").absolutePath,
        "-C",
        project.file("build/compose/binaries/main/app").absolutePath,
        "Prismy",
    )
}

tasks.configureEach {
    if (name == "run" && this is JavaExec) {
        workingDir = rootProject.projectDir
        systemProperty("prismy.projectDir", rootProject.projectDir.absolutePath)
    }
}

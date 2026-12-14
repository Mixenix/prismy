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

tasks.register("verifyRuntime") {
    dependsOn("createDistributable")
    doLast {
        val os = org.gradle.internal.os.OperatingSystem.current()
        val appRoot = project.file("build/compose/binaries/main/app")
        val bundle: File
        val launcher: File
        val releaseFile: File
        val classpath: String
        if (os.isMacOsX) {
            val candidate = appRoot.resolve("Prismy.app")
            bundle = if (candidate.isDirectory) candidate else appRoot.resolve("Prismy/Prismy.app")
            launcher = bundle.resolve("Contents/MacOS/Prismy")
            releaseFile = bundle.resolve("Contents/runtime/Contents/Home/release")
            classpath = bundle.resolve("Contents/app/*").path
        } else if (os.isWindows) {
            bundle = appRoot.resolve("Prismy")
            launcher = bundle.resolve("Prismy.exe")
            releaseFile = bundle.resolve("runtime/release")
            classpath = bundle.resolve("app/*").path
        } else {
            bundle = appRoot.resolve("Prismy")
            launcher = bundle.resolve("bin/Prismy")
            releaseFile = bundle.resolve("lib/runtime/release")
            classpath = bundle.resolve("lib/app/*").path
        }
        if (!bundle.isDirectory) throw GradleException("packaged bundle not found: ${bundle.absolutePath}")
        if (!launcher.isFile) throw GradleException("packaged launcher not found: ${launcher.absolutePath}")
        if (!releaseFile.isFile) throw GradleException("jlink release file not found: ${releaseFile.absolutePath}")
        val release = releaseFile.readText()
        val modulesLine = release.lineSequence().firstOrNull { it.trim().startsWith("MODULES=") }
            ?: throw GradleException("MODULES line missing in ${releaseFile.absolutePath}")
        val modules = modulesLine.substringAfter("MODULES=").trim().trim('"').split(Regex("\\s+")).filter { it.isNotBlank() }
        for (required in listOf("jdk.httpserver", "java.sql", "java.net.http", "jdk.crypto.ec")) {
            if (required !in modules) throw GradleException("jlink runtime is missing module $required (have: ${modules.joinToString()})")
        }
        println("Runtime modules: " + modules.joinToString(","))
        val currentJava = File(System.getProperty("java.home"), if (os.isWindows) "bin/java.exe" else "bin/java")
        if (!currentJava.isFile) throw GradleException("build JDK java not found: ${currentJava.absolutePath}")
        val process = ProcessBuilder(
            currentJava.absolutePath,
            "--limit-modules", modules.joinToString(","),
            "-cp", classpath,
            "io.prismy.app.RuntimeProbeMainKt",
        )
            .directory(bundle)
            .redirectErrorStream(true)
            .start()
        process.inputStream.bufferedReader().use { reader -> reader.lineSequence().forEach { println(it) } }
        val exit = process.waitFor()
        if (exit != 0) throw GradleException("RuntimeProbe failed with exit $exit")
    }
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

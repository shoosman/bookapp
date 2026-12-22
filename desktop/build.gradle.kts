import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.1.21"
    id("org.jetbrains.compose") version "1.8.2"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.21"
}
repositories { google(); mavenCentral() }
kotlin { jvmToolchain(21) }
dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.jsoup:jsoup:1.18.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20250107")
    implementation("net.sf.kxml:kxml2:2.3.0")
    testImplementation(kotlin("test"))
}

compose.desktop {
    application {
        mainClass = "MainKt"
        jvmArgs += listOf("-Djava.net.useSystemProxies=true")
        nativeDistributions {
            targetFormats(TargetFormat.Dmg)
            packageName = "Chtets"
            packageVersion = System.getenv("CHTETS_MAC_VERSION") ?: "1.0.4"
            modules("java.net.http", "java.logging", "java.naming", "jdk.crypto.ec", "jdk.charsets", "java.prefs", "jdk.unsupported")
            macOS {
                bundleID = "com.shoosman.chtets"
                iconFile.set(layout.buildDirectory.file("native/Chtets.icns"))
            }
        }
    }
}

dependencies {
    implementation("androidx.room:room-common-jvm:2.7.2")
    implementation("net.java.dev.jna:jna:5.16.0")
}
kotlin.sourceSets.main {
    kotlin.srcDir("../app/src/main/java")
    kotlin.include("*.kt", "com/shoosman/bookapp/text/*.kt",
        "com/shoosman/bookapp/data/Opds.kt", "com/shoosman/bookapp/data/BookSearch.kt",
        "com/shoosman/bookapp/data/LitresMeta.kt", "com/shoosman/bookapp/data/CoverFinder.kt",
        "com/shoosman/bookapp/data/Entities.kt",
        "com/shoosman/bookapp/ui/reader/ReaderSearch.kt",
        "com/shoosman/bookapp/sync/BookDoc.kt",
        "com/shoosman/bookapp/sync/GitHub.kt",
        "com/shoosman/bookapp/sync/SyncMapper.kt")
}

if (System.getProperty("os.name").startsWith("Mac")) {
    val artwork by tasks.registering(Exec::class) {
        inputs.files("native/Icon.swift", "native/Chtets.png")
        outputs.file(layout.buildDirectory.file("native/Chtets.icns"))
        commandLine("bash", "-ec", """
            mkdir -p build/native
            xcrun swift native/Icon.swift native/Chtets.png build/native/Chtets.iconset
            iconutil -c icns build/native/Chtets.iconset -o build/native/Chtets.icns
        """.trimIndent())
    }
    tasks.matching { it.name == "createDistributable" || it.name == "packageDmg" }.configureEach { dependsOn(artwork) }
    val player = layout.buildDirectory.file("native/libChtetsAudio.dylib")
    val compilePlayer by tasks.registering(Exec::class) {
        inputs.file("native/Player.swift")
        outputs.file(player)
        doFirst { player.get().asFile.parentFile.mkdirs() }
        commandLine("xcrun", "swiftc", "-O", "-emit-library", "native/Player.swift",
            "-o", player.get().asFile.absolutePath)
    }
    tasks.processResources {
        dependsOn(compilePlayer)
        from(player) {
            into(if (System.getProperty("os.arch") == "aarch64") "darwin-aarch64" else "darwin-x86-64")
        }
    }
}

tasks.test {
    if (System.getenv("CHTETS_CHECK_CATALOG") == "1") {
        filter.includeTestsMatching("CatalogSearchTest.liveSearchWhenEnabled")
        filter.includeTestsMatching("MetadataTest.liveLitresWhenEnabled")
        testLogging { showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    }
}
tasks.test {
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

tasks.test {
    inputs.property("updateImage", System.getenv("CHTETS_TEST_IMAGE") ?: "")
    inputs.property("checkChannel", System.getenv("CHTETS_TEST_CHANNEL") ?: "")
}

import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("org.jetbrains.compose")
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

// The running app reads its own version from this resource (used by the update check).
val generateVersionResource by tasks.registering {
    val version = findProperty("appVersion") as String
    val out = layout.buildDirectory.dir("generated/versionResource")
    inputs.property("version", version)
    outputs.dir(out)
    doLast { out.get().file("avvomika-version.txt").asFile.apply { parentFile.mkdirs(); writeText(version) } }
}

sourceSets {
    main {
        kotlin.srcDir(rootProject.file("ui-shared/src/main/kotlin"))
        resources.srcDir(generateVersionResource)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.desktop.windows_x64)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.apache.pdfbox:pdfbox:3.0.5")
    testImplementation(compose.desktop.uiTestJUnit4)
    testImplementation("junit:junit:4.13.2")
}

tasks.test { systemProperty("testdata.dir", rootProject.file("testdata").absolutePath); systemProperty("shots.dir", rootProject.file("docs/screenshots").absolutePath) }

compose.desktop {
    application {
        mainClass = "ru.avvomika.ts4.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb)
            packageName = "AVVOMIKA TS4 Translator"
            packageVersion = findProperty("appVersion") as String
            description = "Перевод модов The Sims 4"
            vendor = "AVVOMIKA"
            copyright = "AVVOMIKA. Основано на идеях Sims 4 Translator (voky1, MIT)."
            licenseFile.set(rootProject.file("LICENSE"))
            modules("java.naming", "java.sql", "jdk.unsupported")
            windows {
                iconFile.set(project.file("icons/avvomika.ico"))
                menuGroup = "AVVOMIKA"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "6f1d3c64-6a3e-4b0e-9a55-1c0e2f9a7a11"
            }
            linux { iconFile.set(project.file("icons/avvomika.png")) }
        }
    }
}

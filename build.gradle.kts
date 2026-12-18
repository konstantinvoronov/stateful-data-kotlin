plugins {
    kotlin("multiplatform") version "2.1.21"
    `maven-publish`
}

group = providers.gradleProperty("releaseGroup").getOrElse("dev.konstantinvoronov")
providers.gradleProperty("releaseVersion").orNull?.let { version = it }

repositories {
    mavenCentral()
}

kotlin {
    jvm()
    iosArm64()
    iosSimulatorArm64()
    iosX64()

    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")
            api("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        artifact(file("LICENSE")) {
            classifier = "license"
            extension = "txt"
        }
        pom {
            name.set("StatefulData")
            description.set("A Kotlin Multiplatform model for payload lifecycle and typed failures.")
            licenses {
                license {
                    name.set("MIT License")
                    url.set("https://opensource.org/license/mit")
                }
            }
            developers {
                developer {
                    id.set("konstantinvoronov")
                    name.set("Konstantin Voronov")
                }
            }
        }
    }
}

tasks.named<Jar>("jvmJar") {
    from("LICENSE") {
        into("META-INF")
    }
}

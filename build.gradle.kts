import org.gradle.api.attributes.java.TargetJvmVersion
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform") version "2.1.21"
    kotlin("plugin.serialization") version "2.1.21"
    `maven-publish`
}

group = providers.gradleProperty("releaseGroup").getOrElse("io.github.konstantinvoronov")
providers.gradleProperty("releaseVersion").orNull?.let { version = it }
val sourceRepository = "https://github.com/konstantinvoronov/stateful-data-kotlin"

repositories {
    mavenCentral()
}

kotlin {
    jvmToolchain(17)
    jvm {
        attributes {
            attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 17)
        }
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    iosArm64()
    iosSimulatorArm64()
    iosX64()

    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")
            api("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
        }
    }
}

val publicationDocs by tasks.registering(Jar::class) {
    archiveClassifier.set("javadoc")
    from("README.md", "API.md", "LICENSE")
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        artifact(publicationDocs)
        artifact(file("LICENSE")) {
            classifier = "license"
            extension = "txt"
        }
        pom {
            name.set("StatefulData")
            description.set("A Kotlin Multiplatform model for payload lifecycle and typed failures.")
            url.set(sourceRepository)
            scm {
                url.set(sourceRepository)
                connection.set("scm:git:$sourceRepository.git")
                developerConnection.set("scm:git:ssh://git@github.com/konstantinvoronov/stateful-data-kotlin.git")
            }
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

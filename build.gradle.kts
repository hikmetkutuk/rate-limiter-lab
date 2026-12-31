import com.diffplug.gradle.spotless.SpotlessExtension
import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    id("org.springframework.boot") version "4.2.1" apply false
    id("com.diffplug.spotless") version "8.12.0"
}

allprojects {
    group = "com.hikmetkutuk.ratelimiter"
    version = "1.0.0"

    repositories {
        mavenCentral()
    }
}

// Each module applies `java` and Spotless in its own `plugins` block. This script runs before the
// module scripts, so the shared settings wait for the plugins to be applied.
subprojects {
    pluginManager.withPlugin("java") {
        extensions.configure<JavaPluginExtension> {
            toolchain {
                languageVersion = JavaLanguageVersion.of(25)
            }
        }

        // Test-only: the Spring Boot BOM pins JUnit and AssertJ for every module,
        // so `core` and `client` stay free of runtime dependencies.
        val testImplementation = JavaPlugin.TEST_IMPLEMENTATION_CONFIGURATION_NAME
        dependencies {
            add(testImplementation, platform(SpringBootPlugin.BOM_COORDINATES))
            add(testImplementation, "org.junit.jupiter:junit-jupiter")
            add(testImplementation, "org.assertj:assertj-core")
            add(JavaPlugin.TEST_RUNTIME_ONLY_CONFIGURATION_NAME, "org.junit.platform:junit-platform-launcher")
        }

        tasks.withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
            options.compilerArgs.addAll(listOf("-Xlint:all", "-parameters"))
        }

        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
        }
    }

    pluginManager.withPlugin("com.diffplug.spotless") {
        extensions.configure<SpotlessExtension> {
            java {
                googleJavaFormat("2.0.0")
                removeUnusedImports()
                trimTrailingWhitespace()
                endWithNewline()
            }
        }
    }
}

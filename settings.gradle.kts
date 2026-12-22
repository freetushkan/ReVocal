pluginManagement {
    repositories {
        google()
        // Alternate Maven Central mirror to avoid transient 429 responses from repo.maven.apache.org.
        maven {
            name = "GoogleMavenCentralMirror"
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Jaudiotagger is published through JitPack. Resolve it there first so a
        // transient Maven Central 429 cannot prevent Gradle reaching its source repo.
        maven {
            name = "JitPack"
            url = uri("https://jitpack.io")
            content {
                includeGroup("com.github.Adonai")
            }
        }
        // Keep Maven Central mirror and Maven Central as fallbacks for other dependencies.
        maven {
            name = "GoogleMavenCentralMirror"
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
}

rootProject.name = "ReVocal"
include(":app")

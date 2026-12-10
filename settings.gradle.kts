pluginManagement {
    repositories {
        google()
        mavenCentral()
        // Maven Central 鍋跺皵瀵?GitHub Actions 闄愭祦/瓒呮椂锛孏CS 闀滃儚鍏滃簳
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Maven Central 鍋跺皵瀵?GitHub Actions 闄愭祦/瓒呮椂锛孏CS 闀滃儚鍏滃簳
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
    }
}
rootProject.name = "PainMod"
include(":core", ":app")

plugins {
    // AGP 9 ships built-in Kotlin support, so no kotlin-android plugin here.
    id("com.android.application") version "9.5.3" apply false
    // AGP 9.5.3 embeds Kotlin 2.2.10; the Compose compiler plugin must match it.
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
}
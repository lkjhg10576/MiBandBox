// Root build file for the BandBox Android companion app.
// Version catalog is inlined. Keep these in step with the Miuix / Compose
// toolchain: Kotlin 2.5.0 (KGP used by AGP 9 built-in Kotlin), Compose 1.13.0.
plugins {
    // AGP 9.x has built-in Kotlin. The kotlin-android plugin is declared only to
    // select the KGP version used by built-in Kotlin (AGP 9.5 defaults to 2.2.10);
    // it must NOT be applied in the app module.
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.android") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}

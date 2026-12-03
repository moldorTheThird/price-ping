plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.24" apply false
    id("org.jetbrains.kotlin.jvm") version "1.9.24" apply false
    id("com.google.devtools.ksp") version "1.9.24-1.0.20" apply false
}

// Build output can be kept outside a synced source folder (avoids sync churn / file locks).
// (Set dh.buildDir in gradle.properties to redirect output; by default Gradle uses the normal build/ folders.)
providers.gradleProperty("dh.buildDir").orNull?.let { dir ->
    subprojects { layout.buildDirectory.set(file("$dir/${project.name}")) }
}

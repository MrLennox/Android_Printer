plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.0.21" apply false
}

if (rootDir.absolutePath.contains("OneDrive", ignoreCase = true)) {
    val buildBase = File(
        System.getenv("LOCALAPPDATA") ?: System.getProperty("java.io.tmpdir"),
        "EcoPrintBuild"
    )
    allprojects {
        layout.buildDirectory.set(File(buildBase, name))
    }
}

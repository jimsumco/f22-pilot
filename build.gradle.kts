plugins { kotlin("jvm") version "2.2.21" }
repositories { mavenCentral(); google() }
val sdk by configurations.creating
val tools by configurations.creating
val aapt by configurations.creating
val androidJar = "org.robolectric:android-all:15-robolectric-13954326"
dependencies {
  compileOnly(androidJar); sdk(androidJar) { isTransitive = false }
  tools("com.android.tools:r8:9.6.3"); tools("com.android.tools.build:apksig:9.5.3")
  aapt("com.android.tools.build:aapt2:9.5.3-16666295:linux@jar")
  testCompileOnly(androidJar)
  testImplementation("org.robolectric:robolectric:4.18.1"); testImplementation("junit:junit:4.13.2")
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
tasks.register<Sync>("fetch") { from(sdk){into("sdk")}; from(tools){into("tools")}; from(aapt){into("aapt")}; from(configurations.runtimeClasspath){into("rt")}; into(layout.buildDirectory.dir("t")) }
tasks.test { testLogging { showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL; events("passed","failed") } ; outputs.upToDateWhen{false}
  systemProperty("robolectric.graphicsMode","NATIVE") }

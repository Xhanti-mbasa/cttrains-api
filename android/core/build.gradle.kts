plugins { kotlin("jvm"); kotlin("plugin.serialization") }
kotlin { jvmToolchain(17) }
dependencies {
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("com.google.openlocationcode:openlocationcode:1.0.4")
    compileOnly("org.jspecify:jspecify:1.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    testImplementation("junit:junit:4.13.2")
}
tasks.test { systemProperty("cttrains.assets", rootProject.file("app/src/main/assets").absolutePath) }

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "app.shair"
    compileSdk = 35
    defaultConfig { applicationId = "app.shair"; minSdk = 26; targetSdk = 35; versionCode = 1; versionName = "1.0" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*") }
}
dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation("org.apache.ftpserver:ftpserver-core:1.2.0")
    implementation("commons-net:commons-net:3.11.1")
}

import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.jetbrains.kotlin.android)
}

/**
 * Alert-server connection (step 2): the Directus address and THIS phone's token are baked in from a
 * file named by `siren.connectionFile` in local.properties (both git-ignored), like Harbour.
 * Keys: DIRECTUS_URL, DIRECTUS_TOKEN. Without the file the app builds but shows "not set up".
 */
val sirenConnection: Map<String, String> = run {
    val local = Properties()
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { local.load(it) }
    val path = local.getProperty("siren.connectionFile")?.trim() ?: return@run emptyMap()
    val f = file(path)
    if (!f.exists()) return@run emptyMap()
    f.readLines().map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && "=" in it }
        .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim().removeSurrounding("\"") }
}

/**
 * Siren server address for card sign-in (`siren.serverUrl` in local.properties, git-ignored), e.g.
 * http://<the PC running Siren/server>:8090. Empty: the sign-in screen says sign-in isn't set up.
 */
val sirenServerUrl: String = run {
    val local = Properties()
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { local.load(it) }
    val url = local.getProperty("siren.serverUrl")?.trim().orEmpty().trimEnd('/')
    if (url.isNotEmpty() && !Regex("^https?://[^/\\s]+$").matches(url)) {
        throw GradleException("Siren: siren.serverUrl in local.properties must look like http://host:port")
    }
    url
}

/**
 * Company settings (company-neutral, like Harbour): one siren-company.json per company, named by
 * `siren.companyFile` in local.properties, baked in as BuildConfig.COMPANY_JSON. Without it the build
 * uses siren-company.example.json (made-up values) and warns. Checked here so a bad file fails the
 * build; errors name the field, never its value. It must never hold a key, token or address.
 */
val sirenCompanyJson: String = run {
    val local = Properties()
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { local.load(it) }
    val named = local.getProperty("siren.companyFile")?.trim()?.takeIf { it.isNotEmpty() }
    val f = if (named != null) file(named) else rootProject.file("siren-company.example.json")
    if (named == null) logger.warn("Siren: siren.companyFile is not set in local.properties; building with the made-up example settings.")
    if (!f.exists()) throw GradleException("Siren: the company settings file named by siren.companyFile does not exist.")
    val text = f.readText()
    val root = try { groovy.json.JsonSlurper().parseText(text) } catch (e: Exception) { null } as? Map<*, *>
        ?: throw GradleException("Siren: the company settings file is not a valid JSON object.")
    val prefix = root["tablePrefix"] as? String
    if (prefix == null || !Regex("^[a-z][a-z0-9_]*_$").matches(prefix)) throw GradleException("Siren: tablePrefix must look like \"name_siren_\".")
    if ((root["company"] as? Map<*, *>)?.get("name") !is String) throw GradleException("Siren: company.name is required.")
    val banned = Regex("(token|password|secret|api_?key|url|host|address)|^ip$", RegexOption.IGNORE_CASE)
    fun walk(v: Any?, path: String) {
        when (v) {
            is Map<*, *> -> v.forEach { (k, x) ->
                if (banned.containsMatchIn(k.toString())) throw GradleException("Siren: field $path$k is not allowed in company settings (keys and addresses go in the connection file).")
                walk(x, "$path$k.")
            }
            is List<*> -> v.forEach { walk(it, path) }
            is String -> if (Regex("^(https?|wss?)://|^\\d{1,3}(\\.\\d{1,3}){3}").containsMatchIn(v)) throw GradleException("Siren: $path looks like an address; addresses go in the connection file.")
        }
    }
    walk(root, "")
    text
}

fun javaString(value: String?): String = "\"" + (value ?: "").replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "").replace("\n", "\\n") + "\""

android {
    namespace = "com.vertex.siren"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vertex.siren"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "0.3-signin"
        vectorDrawables { useSupportLibrary = true }
        buildConfigField("String", "DIRECTUS_URL", javaString(sirenConnection["DIRECTUS_URL"]))
        buildConfigField("String", "DIRECTUS_TOKEN", javaString(sirenConnection["DIRECTUS_TOKEN"]))
        buildConfigField("String", "COMPANY_JSON", javaString(sirenCompanyJson))
        buildConfigField("String", "SIREN_SERVER_URL", javaString(sirenServerUrl))
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions { jvmTarget = "1.8" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.1" }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.okhttp)
    implementation(libs.gson)
    debugImplementation(libs.androidx.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
}

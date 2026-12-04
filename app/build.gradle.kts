plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun config(name: String, fallback: String): String =
    providers.environmentVariable(name)
        .orElse(providers.gradleProperty(name))
        .orElse(fallback)
        .get()

fun quoted(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

val mqttBrokerUri = config("MQTT_BROKER_URI", "tcp://i.jatus.top:7904")
val mqttUsername = config("MQTT_USERNAME", "admin")
val mqttPassword = config("MQTT_PASSWORD", "")
val mqttClientId = config("MQTT_CLIENT_ID", "android")
val mqttStatusTopic = config("MQTT_STATUS_TOPIC", "gpscsv")
val mqttCarInfoTopic = config("MQTT_CARINFO_TOPIC", "carinfo")

android {
    namespace = "com.example.cartracker"
    compileSdk = 34

    // 版本号跟随发布标签：CI 通过 -PAPP_VERSION_NAME / -PAPP_VERSION_CODE 传入
    val appVersionName = (project.findProperty("APP_VERSION_NAME") ?: "0.2").toString()
    val appVersionCode = (project.findProperty("APP_VERSION_CODE") ?: "2").toString().toInt()

    defaultConfig {
        applicationId = "com.example.cartracker"
        minSdk = 23
        targetSdk = 23   // 实验: <24 才能在 Manifest 里静态收 CONNECTIVITY_CHANGE 等隐式广播; <26 不受后台服务限制
        versionCode = appVersionCode
        versionName = appVersionName

        // 构建时间，用于和 GitHub Release 的发布时间比较（没有标签版本的旧包回退用）
        buildConfigField("long", "BUILD_TIME", System.currentTimeMillis().toString() + "L")

        buildConfigField("String", "MQTT_BROKER_URI", quoted(mqttBrokerUri))
        buildConfigField("String", "MQTT_USERNAME", quoted(mqttUsername))
        buildConfigField("String", "MQTT_PASSWORD", quoted(mqttPassword))
        buildConfigField("String", "MQTT_CLIENT_ID", quoted(mqttClientId))
        buildConfigField("String", "MQTT_STATUS_TOPIC", quoted(mqttStatusTopic))
        buildConfigField("String", "MQTT_CARINFO_TOPIC", quoted(mqttCarInfoTopic))
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
}

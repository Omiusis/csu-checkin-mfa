pluginManagement {
    repositories {
        // GitHub Actions 共享出口访问 repo.maven.apache.org 时容易被 429 限流；
        // 优先走 Google 托管的 Maven Central 只读镜像，失败再由 Aliyun/Central 兜底。
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        google()
        mavenCentral()
    }
}

rootProject.name = "CsuCheckin"
include(":app")

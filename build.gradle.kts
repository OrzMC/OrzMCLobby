import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.jvm.toolchain.JavaLanguageVersion

plugins {
    java
}

group = "cn.jokerhub"

// 版本：默认取 gradle.properties 的 mod_version；发布流水线用 -Pversion=<tag> 覆盖。
// 注意 `@Plugin(version = ...)` 是编译期常量，CI 会校验它与本版本一致（scripts/inspect-jar.sh）。
version = providers.gradleProperty("version")
    .orElse(providers.gradleProperty("mod_version").get())
    .get()

repositories {
    mavenCentral()
    // velocity-api 在 PaperMC 仓库（Maven Central 没有）
    maven("https://repo.papermc.io/repository/maven-public/") { name = "papermc" }
}

val velocityApiVersion = providers.gradleProperty("velocity_api_version").get()

dependencies {
    // 运行时由 Velocity 代理提供 → 只编译期可见，绝不能打进 jar
    compileOnly("com.velocitypowered:velocity-api:$velocityApiVersion")
    annotationProcessor("com.velocitypowered:velocity-api:$velocityApiVersion")

    // config.json 反序列化（代理自身也带 gson，这里只用来编译）
    compileOnly("com.google.code.gson:gson:2.11.0")

    // LimboAPI 1.2.0 不在官方 maven（只到 1.1.27），用仓库内 jar：
    // 详见 docs/release.md「LimboAPI 依赖」与交接文档。
    compileOnly(files("libs/limboapi-1.2.0.jar"))

    // 纯逻辑单测（状态机 / 配置 / 脱敏），不依赖 Velocity 运行时
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // 测试里用 NopLogger（velocity-api 是 compileOnly，测试类路径上没有 slf4j）
    testImplementation("org.slf4j:slf4j-api:2.0.16")
    // gson 也是 compileOnly（运行时由代理提供），测试需要真的实现
    testImplementation("com.google.code.gson:gson:2.11.0")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

java {
    // Velocity 4.3.1 用 Java 25 字节码；JDK 25 是硬约束
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(25)
    options.encoding = "UTF-8"
}

tasks.jar {
    // 产物名固定，便于 tools/deploy.sh 与发布资产引用（OrzMCLobby-<version>.jar）
    archiveBaseName.set("OrzMCLobby")
    // 只装自己的类：@Plugin 注解处理器会把 velocity-plugin.json 写进来，其余一律不进 jar
    includeEmptyDirs = false
}

// 让 `./gradlew version` 能打印当前版本（CI/脚本用）
tasks.register("version") {
    doLast { println(project.version) }
}

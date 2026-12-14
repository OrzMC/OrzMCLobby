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

    // 配置用 YAML（Velocity 不自带 YAML 解析器，只带 NightConfig TOML）。
    // 这个依赖会被 **shade 进插件 jar**（见下面的 jar 任务），
    // 因为代理不会替我们提供它。
    implementation("org.yaml:snakeyaml:2.3")

    // 纯逻辑单测（状态机 / 配置 / 脱敏），不依赖 Velocity 运行时
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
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
    // shade：把 snakeyaml 打进插件 jar（代理不提供 YAML 解析器）。
    // 只收运行时依赖，且排除签名/多版本元数据 —— 否则 jar 会带 META-INF 冲突。
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) }) {
        exclude("META-INF/**", "module-info.class", "META-INF/versions/**", "license/**", "notice.md")
    }
    // 只装自己的类：@Plugin 注解处理器会把 velocity-plugin.json 写进来，其余一律不进 jar
    includeEmptyDirs = false
}

// 让 `./gradlew version` 能打印当前版本（CI/脚本用）
tasks.register("version") {
    doLast { println(project.version) }
}

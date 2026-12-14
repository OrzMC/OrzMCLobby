#!/usr/bin/env bash
# Velocity 插件 JAR 结构门禁。
#
# 与 Paper 模板版的差别（平台层替换，见 docs/release.md）：
#   - 没有 `plugin.yml`，改查 `@Plugin` 注解处理器生成的 `velocity-plugin.json`；
#   - 元数据里的版本必须等于 tag / mod_version（防止只改一处）；
#   - 禁止把代理/第三方 API 打进 jar（velocity、limboapi、gson、adventure 都由运行时提供）。
#
# 用法： scripts/inspect-jar.sh [jar 路径] [期望版本]
#   两个参数都可省略：jar 默认取 build/libs，版本默认取 gradle.properties 的 mod_version。
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

jar_file="${1:-}"
expected_version="${2:-}"
if [[ -z "$jar_file" ]]; then
  jar_file="$(find build/libs -maxdepth 1 -name 'OrzMCLobby-*.jar' ! -name '*-sources.jar' -print -quit 2>/dev/null || true)"
fi
if [[ ! -f "$jar_file" ]]; then
  echo "插件 JAR 不存在: ${jar_file:-<未找到>}" >&2
  echo "先跑 ./gradlew --no-daemon build" >&2
  exit 1
fi
if [[ -z "$expected_version" ]]; then
  expected_version="$(sed -n 's/^mod_version=//p' gradle.properties | head -1)"
fi

jar_bin="${JAVA_HOME:+${JAVA_HOME%/}/bin/jar}"
if [[ ! -x "$jar_bin" ]]; then
  jar_bin="$(command -v jar || true)"
fi
if [[ -z "$jar_bin" ]]; then
  echo "找不到 jar 命令：把 JDK 25 的 bin 放进 JAVA_HOME 或 PATH" >&2
  exit 127
fi

contents="$("$jar_bin" tf "$jar_file")"

# 1) 入口类必须在
main_class="cn/jokerhub/orzmclobby/OrzMCLobby.class"
grep -Fxq "$main_class" <<<"$contents" || {
  echo "JAR 缺少主类: $main_class" >&2
  exit 1
}

# 2) Velocity 元数据必须在（@Plugin 注解处理器生成）
grep -Fxq "velocity-plugin.json" <<<"$contents" || {
  echo "JAR 缺少 velocity-plugin.json（annotationProcessor 没生效？）" >&2
  exit 1
}

# 3) 禁止把运行时 API 打进 jar
for forbidden in "com/velocitypowered/" "net/elytrium/" "com/google/gson/" "net/kyori/adventure/"; do
  if grep -Fq "$forbidden" <<<"$contents"; then
    echo "运行时 API 被打进了插件 JAR: $forbidden" >&2
    exit 1
  fi
done

# 3b) shade 进来的 YAML 解析器必须在（代理不提供，漏了它插件就起不来）
grep -Fq "org/yaml/snakeyaml/Yaml.class" <<<"$contents" || {
  echo "JAR 里没有 shade 进来的 snakeyaml（配置是 YAML，缺它无法启动）" >&2
  exit 1
}

# 4) 版本一致性：velocity-plugin.json 的 version 必须等于期望版本
tmp_json="$(mktemp)"
trap 'rm -f "$tmp_json"' EXIT
"$jar_bin" xf "$jar_file" velocity-plugin.json
mv velocity-plugin.json "$tmp_json"
actual_version="$(sed -n 's/.*"version"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$tmp_json" | head -1)"
if [[ "$actual_version" != "$expected_version" ]]; then
  echo "版本不一致：jar 内 @Plugin(version=$actual_version)，期望 $expected_version（gradle.properties / tag）" >&2
  exit 1
fi

# 5) @Plugin 的 id/name 也钉住，防手滑改名导致 config 目录变化
grep -q '"id"[[:space:]]*:[[:space:]]*"orzmclobby"' "$tmp_json" || {
  echo "velocity-plugin.json 的 id 不是 orzmclobby（会改变 plugins/orzmclobby 配置目录）" >&2
  exit 1
}
grep -q '"name"[[:space:]]*:[[:space:]]*"OrzMC Lobby"' "$tmp_json" || {
  echo "velocity-plugin.json 的 name 不是 OrzMC Lobby" >&2
  exit 1
}

echo "JAR 校验通过: $(basename "$jar_file") version=$actual_version"

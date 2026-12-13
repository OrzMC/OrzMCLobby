# Changelog

本文件是**发版时面向用户**的版本说明来源：`release.yml` 在打 tag 时取出对应版本小节，
写入 GitHub Release notes。缺少小节或内容太空会让发版**直接失败**（fail-closed），
避免发出"没有说明"的版本。

格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)；版本号遵循语义化版本。
写的时候以"服主拿到这一版需要知道什么"为准：新增 / 变更 / 修复 / **升级须知**。

## [Unreleased]

## [1.0.0] - 2026-12-13

首个独立仓库版本（此前存在于测试服工程目录，未入库）。

### 新增

- **虚拟等待屋**：目标服（默认 `paper`）离线时，把进服玩家留在 LimboAPI 虚拟世界里
  （内存生成 19×19 小屋 + bossbar「服务器启动中」），目标服就绪后自动送过去。
- **自动回送**：玩家已落到兜底服（`fallbackServer` 非空时）而目标服恢复后，自动把玩家送回目标服。
- 目标服就绪判定走**协议层 status ping**（不是 TCP 连通性），避免玩家被送进还在加载插件的后端。
- `config.json` 全量可配：目标服/兜底服、轮询间隔与最大尝试、等待屋尺寸与材质、最长等待时间。

### 升级须知（从旧的内嵌工程迁过来的服主）

- 插件 id 仍是 `orzmclobby`，配置目录仍是 `plugins/orzmclobby/`，`config.json` 键名未变
  —— **直接替换 jar 即可**，不需要改配置。
- `waitingRoomMaxWaitSeconds` 同时决定 LimboAPI 的读超时；如果你把目标服启动时间调长过，
  记得把它也调大（默认 900 秒，足够覆盖 76 秒的 Paper 启动）。
- LimboAPI 需 **1.2.0**（编译期依赖，运行时由服务端插件目录提供），且与 EaglerXServer 共存时
  要开 `plugins/limboapi/config.yml` 的 `compatibility-mode: true`。

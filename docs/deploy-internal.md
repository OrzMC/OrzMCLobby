# 维护者的测试服回路（内部）

面向本组织自家的测试服（MCSManager 托管）。**陌生用户不需要看这里** —— 公开的安装/配置说明在
[`README.md`](../README.md) 与 [`examples.md`](examples.md)。

## 组件

| 项 | 值 |
|---|---|
| 面板 | `http://127.0.0.1:23333/api`（MCSManager 10.x） |
| Velocity 实例 | `e09d92431092412b940e1e77f307e946`（容器 `orzmc-velocity`） |
| Paper 实例 | `716c2fb712154c36ba5ab0f1480d3f87`（容器 `MCSM-716c2f`） |
| Folia 实例 | `8A932DD47F4D42AAAD6A6A9A5FAD2A91`（容器 `MCSM-8A932D`） |
| daemonId | `fbb3492c9622482f8465f2a77bbaa6d5` |
| 实例数据根 | `E:\orzmc\mcsmanager\daemon\data\InstanceData\<uuid>` |
| 插件目录 | `…\e09d92431092412b940e1e77f307e946\plugins\orzmclobby\` |
| 面板 apikey | 工程外文件 `MCSM_APIKEY_FILE`（默认 `%LOCALAPPDATA%\hermes\cache\scratch\mc_api_key.txt`） |

## 部署

```bash
cd tools/OrzMCLobby
PYTHON_BIN=/e/dev/OrzMC/python/.venv/Scripts/python.exe tools/deploy.sh
# 拷 jar → 面板 stop → 等 status==0 → open → 等 Listening → 校验插件加载行
```

⚠️ **不要 `docker restart`** 面板托管的实例容器（容器先停后删，restart 等于持久停服）；
一律走面板 `stop` → 等 `status==0` → `open`。docker 命令在宿主上一律 `wsl.exe -e docker …`。

⚠️ **不要在核心启动过程中手动 stop**：面板会停在 `status=1` 而进程仍在跑（状态漂移）。
复位用面板 `kill`（→ 0）再决定是否 `open`。插件自己不会踩：休眠只在「ping 成功且在线人数 0」时下发。

## 现场配置（2026-12-14 起）

`plugins/orzmclobby/config.yml`（带注释，睡/醒都走面板 API，`apikey=${secret:panelKey}` 在查询串里）
+ `secrets.yml`（`chmod 600`，键名 `panelKey`）。旧的 `config.json` / `secrets.json` 已删。

## 运维小抄

```bash
# 面板状态（0=停 1=停止中 2=启动中 3=运行）
curl -s "http://127.0.0.1:23333/api/instance?apikey=$KEY&daemonId=<daemon>&uuid=<uuid>" | jq .data.status

# 让插件重读配置（换密钥不用重启）
curl -s -X POST "http://127.0.0.1:23333/api/protected_instance/command?apikey=$KEY&daemonId=<daemon>&uuid=<velocity>&command=orzmclobby%20reload" \
  -H "Content-Type: application/json" -H "X-Requested-With: XMLHttpRequest" -d '{}'
# 说明：command 走查询参数（body 里的 command 不认）
```

⚠️ **MCSManager 不接受 `X-Api-Key` 请求头**（403），必须用 `?apikey=` 查询串 —— 这条同时适用于
面板调用与本插件的 `http` 出口配置。

## 验收步骤（改完必跑）

1. 面板确认目标实例 `status==0`；
2. `python3 tools/probe.py ProbeBot 127.0.0.1 25565 20` → Velocity 日志出现 `holding in the waiting room`
   与 `唤醒目标服（第 1 次尝试）`，面板 `status` 变 3；
3. 等后端 `Done (...)` → 日志 `目标服已就绪，开始交接排队玩家`；
4. 空载若干分钟后日志 `进入休眠：http POST …/stop`，面板 `3→1→0`；
5. `orzmclobby status` 两台都应回到 `SLEEPING`。

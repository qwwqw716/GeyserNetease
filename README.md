# GeyserNetease 扩展

让 **网易版 Minecraft（中国版基岩版）** 玩家连接到使用 Geyser 的服务器。

简单来说：如果你有一个 Java 版服务器并用 Geyser 让基岩版玩家进来玩，装上这个扩展之后，**网易版玩家也能进来**。

支持同时在线：

- ✅ Java 版玩家
- ✅ 国际版基岩版玩家
- ✅ **网易版基岩版玩家**（本扩展）

> 作者：EiluDick / ZDarkZ · 本分支（`geyser-2.12.1`）把扩展移植到 **Geyser 2.12.1**（build #1325），并新增 **网易 1.21.130 / 协议 898** codec
>
> 📌 **本分支面向 Geyser 2.12.1**（`extension.yml` 的 `api: 2.12.1`，同一 jar 也可在之后的 2.12.x 上加载）。
> 旧的 Geyser 2.9.4 版本在 `main` 分支，Geyser 2.11.3 版本在 [`2.11.3`](../../tree/2.11.3) 分支。
>
> 🔒 **已彻底移除远程调试日志上传（ZLog）**：不再连接 `log.4f4t.top` / `cdn.redstone.xin`，不再内置上传 API Key，
> 不再依赖 bouncycastle。日志只写本地。

### Geyser 2.12.x 的重要变化：扩展自带独立的 RakNet 端口

从 Geyser 2.12.1（build 1280 起）开始，Geyser **不再有“只开 RakNet”的模式**：`bedrock.transport`
只有 `nethernet`（默认，WebRTC）和 `both`（同时在另一个 UDP 端口开 RakNet v11）两种。
而网易客户端仍基于 Bedrock 1.21.x，走 **RakNet 协议 8**，Geyser 自己的 RakNet 监听只接受 v11（实测对 v8 回复 `0x19 incompatible`）。

因此本扩展**不再重绑 Geyser 的监听**，而是自己开一个独立的 RakNet 监听（默认 **UDP 19133**，配置项 `netease-port`），
无论 Geyser 用 `nethernet` 还是 `both` 都能工作：

- 网易客户端连 **`你的地址:19133`**（防火墙 / 端口映射要放行这个 UDP 端口）
- 国际版玩家照常连 Geyser 自己的端口（NetherNet；或 `both` 时的 RakNet 端口）
- `only-netease-clients: false`（默认）时，19133 也接受 RakNet v11 的国际版客户端，交给 Geyser 原生登录流程处理
- `netease-port` 不能和 Geyser 的 `bedrock.port` / RakNet 端口 / `webrtc-port` 相同

### 支持的网易客户端协议

| NetEase codec | 对应 Bedrock | 说明 |
|---|---|---|
| v630 | 1.20.50 | 保留 |
| v686 | 1.21.2 | 保留 |
| v766 | 1.21.50 | 保留 |
| v819 | 1.21.93 | 保留 |
| v860 | 1.21.124 | 保留 |
| **v898** | **1.21.130** | **新增**：2026 年 12 月网易手游 3.10.x / 基岩互通版 3.10.x 基于 1.21.130 |

Geyser 2.12.x 自己只支持 Bedrock 26.40+（协议 2168+），没有 1.21.x 的方块 / 物品映射。网易会话的线路编码仍用对应的网易 codec，
但 Geyser 内部的注册表（方块调色板、物品、标签）映射到 **Geyser 支持的最旧版本**（2.12.1 上为 26.40 / 协议 2168，内容最接近 1.21.x），
方块用状态哈希下发。可用 `-DGeyserNetease.SpoofedProtocol=<协议号>` 改成别的 Geyser 支持版本。

## 为什么需要它

网易版虽然也是基岩版，但与国际版有几处关键差异，默认 Geyser 接不了：

| 差异 | 扩展的处理 |
|---|---|
| RakNet 协议版本不同（网易 = **8**） | 扩展自带独立 RakNet 监听（`NeteaseRakListener` + `NeteaseServerInitializer`，默认 UDP 19133），识别 `rakVer=8` 走网易链路 |
| 协议版本自定义（630 / 686 / 766 / 819 / 860 …） | 自带 `NeteaseCodecRegistry`，按客户端上报的协议版本选择 codec |
| **不做 Bedrock 层加密** | 网易局域网数据通道本身由 DTLS 加密，客户端收到 `ServerToClientHandshake` 会静默忽略，因此跳过握手直接进入资源包阶段 |
| 方块哈希与官方不同 | `SpoofedUpstream` 重写方块运行时 ID、StartGame 调色板、`ConfirmSkin` |
| 客户端数据里 `ServerAddress` 为 `":0"` | **修正为真实地址**，否则 Geyser 会带空 hostname 连代理并被静默掐断（见「已知问题 1」） |

---

## 前置要求

1. 已安装 **Geyser 2.12.1+**（本扩展不能单独运行），扩展 API **2.12.1**；构建目标为 **Geyser core 2.12.1-SNAPSHOT build #1325**（bedrock-codec 3.0.0.Beta15-20261026.210753-2，netty-transport-raknet 2.0.0.CR6-20261203.181844-28），需要 **Java 21**
2. **Java 17**（扩展本身按 Java 17 编译，运行 Geyser 用的 JDK 17/21 都可以）
3. 平台：Geyser 各平台均可（Standalone / Velocity / BungeeCord / Spigot / Fabric / NeoForge）

---

## 直接下载（免编译）

不想装 JDK / Gradle 的话，直接用仓库里随源码提交的预编译 jar：

**[`dist/GeyserNeteaseExtension.jar`](dist/GeyserNeteaseExtension.jar)**

| 项 | 值 |
|---|---|
| 文件大小 | 3128025 字节（3054 KB） |
| 构建时间 | 2026-12-17（Geyser 2.12.1 移植） |
| SHA256 | `b2c439c3b8dc4b0b019dfb9930abe3426a24d474c335045908124fc7e20482ba` |
| 适配 Geyser | 2.12.1（构建与冒烟测试：Geyser Standalone 2.12.1 build #1325） |
| 扩展版本 | 2.0.0 |
| 包含修复 | 皮肤确认超时、`geyser:xxx` 提示、畸形包加固、独立网易 RakNet 端口、v898 codec、移除 ZLog |

`extension.yml` 元信息：

```yaml
id: geyser-netease
name: GeyserNetEase
main: nc.geyserext.netease.NeteaseExtension
api: 2.12.1
version: 2.0.0
```

> 该 jar 与源码一一对应：构建后 `dist/` 与 `build/libs/` 的文件哈希一致，
> 想自己核对可以 `sha256sum dist/GeyserNeteaseExtension.jar`。

> ⚠️ **jar 里的默认 `ServerAddress` 是脱敏示例值 `example.com:19132`，不是可用地址。**
> 启动 Geyser 时必须用 `-DGeyserNetease.ServerAddress=你的域名:端口` 覆盖，
> 否则会触发下文「已知问题 1」的静默断流。

> 注意 `dist/` 里若还有 `GeyserNeteaseExtension-hostnamefix.jar` / `-sniff.jar`，
> 那是早期调试用的变体，**不要使用**，请始终用 `GeyserNeteaseExtension.jar`。

## 构建

```bash
# Windows
gradlew.bat shadowJar

# Linux / macOS
./gradlew shadowJar
```

产物：`build/libs/GeyserNeteaseExtension.jar`

构建完成后建议同步到 `dist/`，让仓库里的预编译包与源码保持一致：

```bash
cp build/libs/GeyserNeteaseExtension.jar dist/GeyserNeteaseExtension.jar
```

> 若 gradle wrapper 下载失败（企业网络 / 证书问题），可直接用本机 Gradle 构建：
> `gradle shadowJar --offline`

## 安装

1. 把 jar 放进 Geyser 的**扩展目录**（不是 `plugins/` 根目录）：

   | 平台 | 路径 |
   |---|---|
   | Standalone | `extensions/GeyserNeteaseExtension.jar` |
   | Velocity | `plugins/Geyser-Velocity/extensions/GeyserNeteaseExtension.jar` |
   | BungeeCord | `plugins/Geyser-BungeeCord/extensions/GeyserNeteaseExtension.jar` |
   | Spigot / Paper | `plugins/Geyser-Spigot/extensions/GeyserNeteaseExtension.jar` |

2. 文件名必须是 `GeyserNeteaseExtension.jar`（与 `extension.yml` 的 id 对应）
3. 重启服务器，日志出现下面两行即加载成功：

   ```
   [geyser-netease] NetEase Extension starting... 
   [geyser-netease] NetEase Extension initialized — RakNet v8 clients supported.
   ```

## 配置

首次启动会在扩展目录生成 `config.yml`：

```yaml
# true = 只允许网易客户端（RakNet 协议版本 8），国际版基岩版会被拒绝
only-netease-clients: false

# only-netease-clients: true 时给国际版玩家显示的踢出消息
disconnect-message: "This server only accepts NetEase clients."

# 详细日志（网易认证与包处理），排查连接问题时打开
debug-mode: false

# 扩展自带的网易 RakNet 监听（RakNet v8），见上文「Geyser 2.12.x 的重要变化」
# 也可用 -DGeyserNetease.Port=<端口> 覆盖
netease-address: "0.0.0.0"
netease-port: 19133
```

### 可选 JVM 参数

| 参数 | 默认 | 说明 |
|---|---|---|
| `-DGeyserNetease.ServerAddress` | `example.com:19132` | ⚠️ **必须覆盖**。修正网易客户端 `ServerAddress`（`:0`）用的真实地址，填你自己的 `域名:端口` |
| `-DGeyserNetease.SkipEncryption` | `true` | 跳过 Bedrock 层加密握手（网易局域网流程本就不加密）；设 `false` 可强制走 `ServerToClientHandshake` |
| `-DGeyserNetease.AsciiJavaName` | `false` | `true` 时 java 侧使用纯 ASCII 登录名（`NE+uid`），Bedrock 侧显示名不变 |
| `-DGeyserNetease.Sniff` | `false` | `true` 时把 Geyser ↔ 代理 的双向包写入运行目录的 `geyser-netease-java.log`（排错用） |
| `-DGeyserNetease.Debug` | `false` | `true` 时输出逐连接的诊断日志（网易路径已激活 / 跳过加密握手 / `ServerAddress` 修正 / java 登录名等）。默认静默，只在排查时打开 |

**为什么 `ServerAddress` 必须设置**：网易局域网客户端上报的 `ServerAddress` 是 `":0"`，
Geyser 的 `GeyserSession.joinAddress()` 取「最后一个 `:` 之前」的部分会得到**空字符串**。
配合 `forward-hostname: true`，java 握手就会带着空 hostname 发给代理，
代理在登录阶段**静默关闭连接**（不打任何日志），客户端只显示「数据流终止」。

所以启动命令至少要长这样：

```bash
java -DGeyserNetease.ServerAddress=你的域名:19132 -jar geyser.jar
```

```ini
# 用 systemd / 启动脚本时，注意 -D 要放在 -jar 之前
ExecStart=/usr/bin/java -DGeyserNetease.ServerAddress=你的域名:19132 -jar /opt/geyser/geyser.jar
```

---

## 已知问题 / 排错

### 1. 客户端显示「数据流终止」；Geyser 日志只有「已因 §r数据流终止 与 Java 服务器断开了连接」；**代理（Velocity）一行日志都没有**

**原因**：网易客户端上报的客户端数据里 `"ServerAddress":":0"`，而 Geyser 的 `joinAddress()` 是把它按最后一个 `:` 截断：

```java
String combined = clientData.getServerAddress();   // ":0"
int index = combined.lastIndexOf(":");
return combined.substring(0, index);               // → ""
```

当 Geyser 配置了 `forward-hostname: true` 时，java 握手就会带上**空 hostname**。Velocity 在登录阶段遇到这种情况会**静默关闭连接**：
`MinecraftConnection.exceptionCaught` 对 `InitialLoginSessionHandler` / `HandshakeSessionHandler` 这类 frontline handler 不打任何日志，直接 `ctx.close()`；
而解码失败抛出的是 `QuietRuntimeException`。日志里的 `数据流终止` 其实是 Geyser 的 Java 协议库在通道关闭时合成的原版提示
（`Component.translatable("disconnect.endOfStream")`），**不是代理发的**。

**修复**：本版本在设置客户端数据时把 `ServerAddress` 修正为真实地址，并额外做了一次握手 hostname 兜底改写。修复后的嗅探日志：

```
出→ ClientIntentionPacket(protocolVersion=776, hostname=example.com, port=25565, intent=LOGIN)
出→ ServerboundHelloPacket(username=..., profileId=...)
入← ClientboundLoginFinishedPacket(profile=GameProfile{...})
入← ClientboundLoginPacket
入← ClientboundLevelChunkWithLightPacket × 377      ← 世界数据正常下发
```

记得把 `-DGeyserNetease.ServerAddress` 设成你自己的域名与端口。

### 2. 网易客户端连上了，但一个字节都不发，最后超时

这是**房主网关**侧的问题（NetherNet 数据通道丢首包），与本扩展无关，详见
[NeteaseBedrockGateway/docs/troubleshooting.md](../NeteaseBedrockGateway/docs/troubleshooting.md)。

### 3. 国际版玩家进不来

检查 `only-netease-clients` 是否为 `true`。国际版玩家应连 Geyser 自己的端口（NetherNet），而不是 `netease-port`。

### 4. 扩展没有加载

- 确认 jar 放在**扩展目录**而不是 `plugins/` 根目录（放错会报 `Did not find a valid velocity-plugin.json`）
- 确认文件名是 `GeyserNeteaseExtension.jar`
- 确认 Geyser 版本满足扩展 API 要求（`api: 2.12.1`；本版本针对 Geyser 2.12.1 build #1325 构建，需要 Java 21）
- 日志里应出现 `NetEase RakNet listener started on UDP 0.0.0.0:19133`；若提示端口占用，换一个 `netease-port`

---

## 仓库结构

```
GeyserNetease/
├── src/main/java/nc/geyserext/netease/
│   ├── NeteaseExtension.java                       扩展入口
│   ├── initializer/NeteaseServerInitializer.java   网易链路 pipeline（codec v3 + 不压缩）
│   ├── util/NeteaseRakListener.java                扩展自带的网易 RakNet 监听（默认 UDP 19133）
│   ├── util/HashAwareBlockRegistry.java            让 codec 认识哈希后的方块 ID（改编自 Celraw/GeyserNetease）
│   ├── util/protocol/NeteaseCodecRegistry.java     网易各协议版本 codec
│   ├── handler/NetEaseUpstreamHandler.java         网易登录流程（跳过加密 / 修 ServerAddress / 嗅探）
│   ├── session/SpoofedUpstream.java                方块哈希与 StartGame 伪装
│   └── config/                                     扩展配置
├── src/main/resources/{extension.yml,config.yml}
├── dist/
│   └── GeyserNeteaseExtension.jar                  ★ 随源码提交的构建产物，可直接安装
│                                                     SHA256 `b2c439c3b8dc4b0b019dfb9930abe3426a24d474c335045908124fc7e20482ba`
├── index.html / CNAME                              项目主页（GitHub Pages）
├── .gitignore / .gitattributes                     构建产物与换行符规则
└── build.gradle.kts / settings.gradle.kts / gradlew*
```

> 诊断版（逐包嗅探）不随仓库提交：自行 `gradlew shadowJar` 构建后，启动时加 `-DGeyserNetease.Sniff=true` 即可，日志写到运行目录的 `geyser-netease-java.log`。

## 常见问题

**Q：装了这个会影响国际版玩家吗？**
A：不会。默认配置下国际版与网易版都能正常游玩，互不影响。

**Q：网易玩家进来后能玩所有内容吗？**
A：大部分内容正常。网易版特有内容（部分皮肤、商城物品等）可能无法完全兼容。

**Q：这个扩展是官方的吗？**
A：不是，这是社区开发者制作的第三方扩展。

**Q：为什么要修正 `ServerAddress`？**
A：见「已知问题 1」——不修就会在 `Geyser → 代理` 这一跳被静默掐断。

---

## 配套项目

- [NeteaseBedrockGateway](../NeteaseBedrockGateway)：网易「本地联机」程序房主网关（4399 登录 → 开房 → 把玩家流量转到本扩展所在的 Geyser）
- [GeyserMC/Geyser](https://github.com/GeyserMC/Geyser)

## 许可

MIT（见 [LICENSE](LICENSE)）。作者：EiluDick / ZDarkZ。

## 致谢（Geyser 2.12 移植）

- 上游：[LoHJG/GeyserNetease](https://github.com/LoHJG/GeyserNetease)、[DHY0627/GeyserNetease](https://github.com/DHY0627/GeyserNetease)（含 `2.11.3` 分支的早期移植）
- [Celraw/GeyserNetease](https://github.com/Celraw/GeyserNetease) `geyser-2.12-compat`：Geyser 2.12 包结构变化、`HashAwareBlockRegistry`（哈希方块 ID 的 codec 注册表）
- [Ray20123315/GeyserNetease](https://github.com/Ray20123315/GeyserNetease) `port/geyser-2.12.1`：Geyser 2.12.1 依赖版本与 `GameProtocol` 包路径

## 中文昵称 / Java 用户名

Java 版用户名只允许 `A-Z a-z 0-9 _`，最长 16 位。网易昵称里有中文等字符时，扩展会自动把进服用户名改成 `NE_<网易uid>`，以免被 Velocity/Paper 或名字过滤插件拒绝；本来就合法的昵称保持不变。

| JVM 参数 | 默认 | 说明 |
|---|---|---|
| `-DGeyserNetease.NamePrefix=` | `NE_` | 改名前缀（只保留字母数字下划线） |
| `-DGeyserNetease.NameMode=` | `auto` | `auto` 只改不合法的；`uid` 所有网易玩家都用前缀+uid；`keep` 不改 |

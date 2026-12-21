# XXU Wall — QQ空间自动投稿 Xposed 模块

> XX大学万能墙安卓端自动投稿模块，注入 QQ (NTQQ 9.1.25+) 进程，将投稿渲染为图片并发布到 QQ 空间。

## 功能概览

| 里程碑 | 功能 | 状态 |
|--------|------|------|
| M1 | 可编译骨架 + TicketManager 取 p_skey/cookie | ✅ |
| M2 | 发文字空间说说 (hash33/CGI) | ✅ |
| M3 | 发带图空间说说 (反射/CGI 双路) | ✅ |
| M4 | WebView 成图 + 水印 | ✅ |
| M5 | 投稿状态机 + 单号管理 | ✅ |
| M6 | 定时轮询 + 频率控制 + 容错 | ✅ |

## 技术架构

```
QQ 进程 (com.tencent.mobileqq)
  └── 本模块 (me.yourschool.wall)
        ├── CookieManager    → mqq.manager.TicketManager / IThirdSigService
        ├── QzonePublish     → Qzone Web CGI (cgi_feed_publish)
        ├── ImageRenderer    → WebView → Bitmap
        ├── PollScheduler    → 后台线程轮询
        └── WallConfig       → MMKV 持久化
```

## 安装方式

### 模块设置界面

安装 APK 后桌面有「XXU Wall」图标，打开即设置界面，可配置：投稿接口地址、轮询间隔、随机发布间隔、每日上限、同投稿人冷却、说说可见范围、自动发布开关、**图像审核后端（模式 off/local/remote/both、接口地址、超时、fail-open/closed）**、水印文字、敏感词文件、台账保留天数。

设置写入模块自身 MMKV，注入到 QQ 的进程通过 **ContentProvider（authority `me.yourschool.wall.config`）跨进程读取**（QQ 与模块不同 UID，无法直接读模块私有目录）。改完配置需 QQ 进程重新读取（重启 QQ 或等下次轮询）。

### 注入作用域

清单已静态声明 `xposedscope = [com.tencent.mobileqq]`，LSPosed 安装后会推荐仅勾选 QQ。

### 方式一：LSPosed (需 Root)

1. 安装模块 APK
2. 打开 LSPosed → 模块 → 启用 XXU Wall
3. 作用域勾选 QQ (com.tencent.mobileqq)
4. 重启 QQ

### 方式二：LSPatch (免 Root)

1. 下载 LSPatch APK 并安装
2. 准备 QQ APK (从应用商店或官网下载对应版本)
3. LSPatch → 修补 → 选择 QQ APK → 本地模式
4. 勾选模块：选择本模块 APK
5. 修补完成后安装生成的 patched APK
6. 打开修补后的 QQ，模块自动生效

## 开发编译

```bash
git clone https://github.com/<your-org>/XXU-Wall-Module.git
cd XXU-Wall-Module
./gradlew assembleDebug
# 产物: app/build/outputs/apk/debug/app-debug.apk
```

环境要求: JDK 17+, Android SDK 34

## 签名说明（固定身份）

本仓库**提交了一个固定的 debug 密钥** `app/debug.keystore`（别名 `androiddebugkey`，口令均为 `android`，有效期到 2056）。

- `assembleDebug` 始终用它 → **任何机器 / CI 构建出来的包签名身份都相同**，可直接覆盖安装、LSPatch 能稳定识别模块。
- `assembleRelease` 默认也回落到这把固定密钥；若你在仓库配了 Secrets，则改用维护者正式密钥：
  - `WALL_RELEASE_KEYSTORE_B64`（keystore 的 base64）
  - `WALL_RELEASE_STORE_PASSWORD` / `WALL_RELEASE_KEY_ALIAS` / `WALL_RELEASE_KEY_PASSWORD`
- 固定调试证书 SHA-256 指纹（可在 LSPatch/系统里核对模块身份）：
  `7A:9D:9B:72:19:A6:1A:B5:28:EA:EB:36:1B:97:6D:1E:69:F6:67:AB:53:A5:3A:BB:1D:AC:B3:A2:B8:96:D8:E8`

> 说明：开源仓库里公开的这把 key 仅用于「可复现的调试签名」，不是隐私密钥。要对外的正式版，请另生成私有 keystore 并只放在 CI Secrets（切勿提交进仓库）。

## 日志

```bash
adb logcat -s XXUWall
```

关键日志:
- `[VersionBridge]` — QQ 版本检测结果
- `[CookieManager]` — Cookie 获取状态
- `[Init] ✓` — 模块初始化成功

## ⚠️ 重要声明

1. **仅供学习研究使用**，禁止商业用途
2. QQ 内部类名/方法名随版本变化，所有反射路径需 **真机 jadx 核对**
3. 使用本模块导致的 **账号封禁、数据丢失** 等后果由使用者自行承担
4. 本模块仅发布内容到 **运营者自己的 QQ 空间**，不涉及他人数据
5. 使用前确保投稿内容符合 **学校规定和法律法规**
6. 本项目与腾讯公司、所在学校 **无任何关联**

## 合规红线

模块内建以下安全闸门 (M4+ 完整实现)：
- ✅ 敏感词过滤 (发布前)
- ✅ 图像审核 (鉴黄/鉴暴/二维码/OCR再过词) — 可插拔 reviewer
- ✅ 频控冷却
- ✅ 全量日志留存 ≥6 个月
- ✅ 按单号撤回 (人工触发)

## 参考项目

| 项目 | 许可证 | 借鉴内容 |
|------|--------|----------|
| [XAutoDaily](https://github.com/LuckyPray/XAutoDaily) | GPL-3.0 | BaseFunction 架构, TicketManager 取 cookie 方式 |
| [NapCatQQ](https://github.com/XingYunStar/NapCatQQ) | MIT (archived) | Qzone 空间发布协议字段, hash33 算法 |

## License

GPL-3.0 — 详见 [LICENSE](LICENSE)

---

## 真机适配清单（部署前必做）

本模块所有反射点（QQ 内部类名、空间 ViewModel、CGI 字段名）均基于公开参考项目
(XAutoDaily / NapCat) 与社区版本。**NTQQ 9.2.x 之后类名/字段可能漂移。**

| 项 | 定位方法 |
|----|---------|
| `mqq.manager.TicketManager` 实例获取方式 | jadx 反编译 QQ APK → 搜 `class TicketManager` |
| `IPskeyManager$IPskeyManagerCallback` 回调签名 | 搜 `getPskey(` 看参数顺序 |
| `com.qzone.reborn.feeds.PublishFeedViewModel` 全限定名 | 搜 `publishFeeds(` |
| `cgi_feed_publish` 请求字段集 | 在浏览器登录空间发条带图说说 → F12 抓 POST body |
| 图片上传接口的 multipart 字段名 | 同上，看 form-data |

任何反射失败都会触发 `BaseFunction.isInit = false` 优雅降级，不会让 QQ 闪退。

## 配置

`me.yourschool.wall.config.WallConfig` 当前以代码默认值为主，可通过修改源码或在外部
设置面板写入 MMKV (`xxu_wall_config`)：
- `source_api_url`：投稿服务器基址
- `publish_interval_min_sec` / `publish_interval_max_sec`：发布随机间隔
- `daily_limit`：每日条数
- `ugc_right`：1=所有人 / 4=好友 / 16=部分 / 64=仅自己
- `watermark_text`：墙标识

## 撤回与台账

`me.yourschool.wall.util.ManualConsole` 暴露：
- `listAll()` / `findBySerial(serial)`
- `recall(serial, app)` → 删除对应空间说说
- `retry(serial)` → 把 FAILED 单重新放回 PENDING

台账位于 MMKV `xxu_wall_ledger`，包含单号、原图路径、状态、tid；保留期 ≥6 个月。


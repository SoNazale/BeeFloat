# BeeFloat

安卓悬浮球抓屏记账伴侣：点一下悬浮球，即刻截取当前屏幕并把截图直接分享给[蜜蜂记账（BeeCount）](https://github.com/TNT-Likely/BeeCount)等目标应用，配合记账凭证截图流程，省去"截屏 → 找图 → 分享"三步操作。

## 效果演示

点击右侧贴边悬浮球 → 抓取当前屏幕 → 自动分享给蜜蜂记账 → 由蜜蜂记账的 AI（智谱 GLM）解析账单内容：

![BeeFloat 演示](docs/demo.gif)

> [完整演示视频（mp4）](https://github.com/SoNazale/BeeFloat/releases/download/v36/BeeFloat-demo.mp4)

## 推荐搭配：蜜蜂记账

BeeFloat 是为 **[蜜蜂记账 BeeCount](https://github.com/TNT-Likely/BeeCount)** 设计的抓屏辅助工具——悬浮球抓到消费凭证截图后，直接分享给蜜蜂记账，由其内置的 **AI 记账**（自动解析截图金额、时间、类别）一键生成账单，闭环流程如下：

```
微信/支付宝支付完成 → 点悬浮球抓屏 → 分享给蜜蜂记账 → AI 解析入账
```

| 搭配应用 | 说明 | 获取 |
|---|---|---|
| [蜜蜂记账 BeeCount](https://github.com/TNT-Likely/BeeCount) | 本地优先的跨端记账，AI 记账 + 多端同步 | Google Play / 酷安 / [GitHub Releases](https://github.com/TNT-Likely/BeeCount/releases) |
| [Shizuku Next](https://github.com/rushiranpise/Shizuku-Next) | 可选，授权后抓屏免重复确认（Shizuku 增强版，配对更简单、支持多种启动方式） | [GitHub Releases](https://github.com/rushiranpise/Shizuku-Next/releases) |

> 不搭配蜜蜂记账也可以用：任何支持"从相册/分享接收图片"的应用都能作为抓屏目标。

## 功能特性

- **悬浮球常驻**：可拖动、半隐藏贴边、球大小可调，支持浅色 / 深色主题
- **一键抓屏**：点击悬浮球 → 截取当前真实画面 → 保存到应用私有目录 → 通过系统分享面板直发蜜蜂记账
- **记账方式可选**：「弹出确认」停在蜜蜂记账确认页手动入账；「后台自动」解析期间自动切回原应用，返回延时可调（0.1–10 秒）
- **Shizuku 优先**：授权 Shizuku 后使用 `screencap` 抓屏，授权一次长期有效，每帧都是当前真实画面；未授权 Shizuku 时自动回退 MediaProjection 方案
- **守护进程保活**：Shizuku 模式下由独立守护进程监视，应用被系统清理加速强杀后约 5 秒自动静默拉起（透明跳板优先，全程无界面）；设置页提供电池不限制一键设置、应用详情直达与守护日志查看
- **隐私友好**：截图全程不经过 MediaStore，系统相册零残留
- **应用内更新**：从本仓库 GitHub Releases 检查并下载新版本（tag 约定 `v<versionCode>`，首个 `.apk` 资产为安装包）
- **更新后自动恢复**：应用被更新替换后悬浮球自动恢复，无需重新开启服务

## 系统要求

- Android 8.0（API 26）及以上
- 推荐（非必须）安装 [Shizuku Next](https://github.com/rushiranpise/Shizuku-Next)（Shizuku 增强版，与原版 API 兼容）以获得免重复授权的稳定抓屏体验

## 构建

### 本地构建

```bash
# 直接构建（自动使用 debug 签名）
./gradlew assembleDebug
```

如需生成与你已安装版本签名一致、可覆盖安装的正式包：

1. 把 `beefloat.jks` 放到 `app/` 目录（不入库）
2. 在项目根目录创建 `keystore.properties`（已被 .gitignore 排除）：

```properties
storePassword=你的密码
keyAlias=beefloat
keyPassword=你的密码
```

3. 执行 `./gradlew assembleRelease`

### GitHub Actions 构建

仓库自带 `.github/workflows/build-apk.yml`，手动触发（workflow_dispatch）即可：
编译 → 上传 Artifact → 自动发布到 GitHub Releases。

> 说明：CI 会先从 Secrets（`KEYSTORE_BASE64` / `KEYSTORE_PWD`）还原签名密钥，配置正确时产出**正式签名 APK**，可直接覆盖安装；未配置密钥时回退 debug 签名，可独立安装但不能覆盖正式签名版本。

## 项目结构

```
app/src/main/java/com/beefloat/capture/
├── MainActivity.kt                  # 主界面与设置
├── CaptureService.kt                # 抓屏前台服务（Shizuku screencap / MediaProjection）+ 守护进程部署
├── FloatingOverlay.kt               # 悬浮球视图与交互
├── ShizukuCapture.kt                # Shizuku 抓屏封装
├── GuardTrampoline.kt               # 守护唤起透明跳板：后台拉起服务后立即退出，无界面
├── KeepAliveAccessibilityService.kt # 保活辅助空壳无障碍（伪装系统"屏幕朗读"，尝试进入厂商清理豁免名单）
└── UpdateManager.kt                 # 应用内更新（GitHub Releases）
```

## 免责声明

- 本项目仅供个人记账效率用途，与微信、支付宝、蜜蜂记账等应用官方均无关联
- 抓屏功能依赖 Android 系统提供的 MediaProjection / 无障碍能力，仅在用户主动点击时截取当前屏幕，不进行任何后台采集
- 请遵守所在地区法律法规及目标应用的用户协议，因使用本项目产生的任何后果由使用者自行承担

## 开源协议

[MIT](LICENSE)

# AssistBridge — 荣耀 90 GT：长按电源键 → ChatGPT 语音助手

把荣耀 MagicOS 的「长按电源键 1 秒」直接接到 **ChatGPT / Claude / Google / Muse** 的
VoiceInteractionService 上，不闪 YOYO 界面、不拉控制中心。

> 测试环境：荣耀 90 GT（MAG-AN00），MagicOS 10.0.0.175，Android 16 (SDK 36)。
> 其它机型/系统版本的行为可能不同，原理见下文「为什么需要这么绕」。

---

## 它解决什么问题

MagicOS 在 `PhoneWindowManager` 中把「长按电源键」写死成启动 `com.hihonor.magicvoice`：

```
WindowManager: PowerKey onLongPress
WindowManager: powerLongPress: ... mLongPressOnPowerBehavior=4
WindowManager: start launch VoiceAssist mHiVoiceKeyType: power
ActivityTaskManager: START u0 {act=com.hihonor.magicvoice.action.VOICE_ASSISTANT pkg=com.hihonor.magicvoice}
```

它不看「默认数字助手」是谁。同时 90 GT 无法解锁 Bootloader、没有 root，改不了 system_server。
本项目的做法：

1. 把 `settings put secure invoke_hivoice_keypress_type none` —— 荣耀这一步什么都不启动；
2. `BridgeService`（无障碍服务）通过 **Shizuku**（shell 身份）持续读
   `logcat -v brief -s WindowManager:I`；
3. 读到 `PowerKey onLongPress` → 用 Shizuku 执行 `input keyevent KEYCODE_ASSIST`；
4. 系统 `AssistManager` 把请求交给当前 **默认数字助手** 的 VoiceInteractionService
   → 打开 ChatGPT（或 Claude / Google / Muse）的语音助手界面。

```
AssistBridge: long press seen: I/WindowManager( 3006): PowerKey onLongPress
AssistBridge: injected KEYCODE_ASSIST
topResumedActivity = com.openai.chatgpt/com.openai.voice.assistant.AssistantActivity
```

## 原理图

![原理图](docs/flow.svg)

时序（Mermaid，GitHub 会直接渲染）：

```mermaid
sequenceDiagram
    autonumber
    participant U as 用户
    participant PWM as PhoneWindowManager (system_server)
    participant BS as BridgeService (AccessibilityService)
    participant SH as Shizuku (uid=shell)
    participant AM as AssistManager
    participant AI as 默认数字助手 VIS

    U->>PWM: 长按电源键 ~1s
    PWM-->>PWM: invoke_hivoice_keypress_type = none<br/>→ 不启动 YOYO，只打日志
    PWM->>SH: logcat "PowerKey onLongPress"
    BS->>SH: newProcess("logcat -v brief -s WindowManager:I")
    SH-->>BS: 持续回传日志行
    BS->>SH: newProcess("input keyevent KEYCODE_ASSIST")
    SH->>AM: KEYCODE_ASSIST
    AM->>AI: 启动语音会话
    AI-->>U: 语音助手界面（AssistantActivity 等）
```

纯文本版（复制到任何地方都能看）：

```
[长按电源键 1s]
      │  PhoneWindowManager: mLongPressOnPowerBehavior = 4
      ▼
  invoke_hivoice_keypress_type ?
      ├── power ──► START com.hihonor.magicvoice → YOYO 界面（原版）
      └── none  ──► 仅日志 "PowerKey onLongPress"
                        │
                        ▼
   BridgeService (AccessibilityService) ──Shizuku──► logcat -s WindowManager:I
                        │ 读到 PowerKey onLongPress
                        ▼
   Shizuku (uid=shell): input keyevent KEYCODE_ASSIST
                        │
                        ▼
   AssistManager → 当前默认数字助手 VoiceInteractionService
                        │
                        ▼
   ChatGPT AssistantActivity / Claude / Google / Muse
```

## 依赖

- **Shizuku**（v13.x，RikkaApps）—— 提供 shell 权限，需要用 adb 启动一次；
- 一个作为「默认数字助手」的 App（ChatGPT / Claude / Google / Muse…）；
- 无障碍服务权限（本 App 只需要这一个权限）。

本 App **不申请 INTERNET 权限**，不做任何网络请求、不上传数据。

## 安装（一次性配置）

```bash
# 1) 装 Shizuku 并启动它的服务（需要先用 adb 连上手机；重启后要重来）
adb install shizuku.apk
# 启动脚本在 App 里「通过连接电脑启动(使用 adb) → 查看指令」会给出，形如：
adb shell nohup /data/app/~~xxx/moe.shizuku.privileged.api-xxx/lib/arm64/libshizuku.so >/dev/null 2>&1 &

# 2) 装本 App
adb install -r prebuilt/assistbridge.apk

# 3) 打开无障碍服务
adb shell settings put secure enabled_accessibility_services com.littlesauce.assistbridge/com.littlesauce.assistbridge.BridgeService
adb shell settings put secure accessibility_enabled 1

# 4) 关掉荣耀的电源键助手分支
adb shell settings put secure invoke_hivoice_keypress_type none

# 5) 把 ChatGPT 设为默认数字助手（或换成别的，见下）
adb shell cmd role add-role-holder android.app.role.ASSISTANT com.openai.chatgpt
adb shell settings put secure voice_interaction_service com.openai.chatgpt/com.openai.feature.assistant.impl.AssistantVoiceInteractionService
adb shell settings put secure assistant com.openai.chatgpt/com.openai.feature.assistant.impl.AssistantVoiceInteractionService
```

首次运行后手机上会弹「要允许 助理桥接 使用 Shizuku 吗？」，点「始终允许」。

然后：**长按电源键 1 秒** → 直接进入 ChatGPT 语音助手。

## 切换成别的语音助手

只需要改「默认数字助手」：`cmd role ...` + 两个 `settings secure`（脚本 `honor-assistant-switch.ps1` 已封装）。

| 助手 | 包名 | VoiceInteractionService 组件 |
|---|---|---|
| ChatGPT | `com.openai.chatgpt` | `com.openai.chatgpt/com.openai.feature.assistant.impl.AssistantVoiceInteractionService` |
| Claude | `com.anthropic.claude` | `com.anthropic.claude/com.anthropic.claude.bell.assist.ClaudeVoiceInteractionService` |
| Google | `com.google.android.googlequicksearchbox` | `com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService` |
| Muse | `com.facebook.aura` | `com.facebook.aura/com.facebook.aura.assist.HatchVoiceInteractionService` |
| YOYO（自带） | `com.hihonor.magicvoice` | `com.hihonor.magicvoice/com.hihonor.magicvoice.voiceui.service.MagicVoiceInteractionService` |

切到 YOYO 时还要把 `invoke_hivoice_keypress_type` 改回 `power`（走荣耀原路）。
切其它助手时保持 `none`。

```powershell
.\honor-assistant-switch.ps1 status
.\honor-assistant-switch.ps1 claude
.\honor-assistant-switch.ps1 google
.\honor-assistant-switch.ps1 muse
.\honor-assistant-switch.ps1 chatgpt
.\honor-assistant-switch.ps1 yoyo
```

## 构建

不需要 Gradle。`build.ps1` 直接调 `aapt2 + javac + d8 + zipalign + apksigner`：

```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-17"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"   # 需有 build-tools 34+ 与 platform android-34
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

依赖库在 `libs/`：Shizuku API 13.1.5（`api`、`provider`、`aidl` 三个 jar，来自 Maven Central `dev.rikka.shizuku`）。

## 目录

```
app/AndroidManifest.xml                          清单（Shizuku 权限 + provider + 无障碍服务声明）
app/res/xml/accessibility_config.xml             无障碍配置（只订阅 com.hihonor.magicvoice 的窗口事件）
app/src/.../BridgeService.java                   全部逻辑（Shizuku 日志监听 + 注入 KEYCODE_ASSIST；含 YOYO 兜底）
libs/shizuku-*.jar                               Shizuku API 13.1.5
prebuilt/assistbridge.apk                        构建产物（debug 签名）
build.ps1                                        无 Gradle 构建脚本
honor-assistant-switch.ps1                       默认助手一键切换脚本
```

## 已知限制

- **Shizuku 服务靠 adb 启动，手机重启后会消失**：重启后长按电源键会无反应，
  重新打开 Shizuku App 点「启动」或用 adb 再拉起一次即可；
- 无障碍服务被系统/省电清掉后需要重新打开；
- 各助手需要各自账号与网络（Google 助手还依赖 Google 服务，国内需代理）；
- `invoke_hivoice_keypress_type` 只在荣耀 MagicOS 上存在，本 App 的电源键方案只适用于这类机型；
- 手动打开 YOYO App 界面时会被兜底逻辑顶掉（窗口事件只判断了包名）。

## 回滚

```bash
adb shell settings put secure enabled_accessibility_services ''
adb shell settings put secure accessibility_enabled 0
adb uninstall com.littlesauce.assistbridge
adb shell settings put secure invoke_hivoice_keypress_type power
```

## License

MIT（见 `LICENSE`）。与荣耀 / OpenAI / Anthropic / Google / Meta 无关。

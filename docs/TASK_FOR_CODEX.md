# 任务书：修复「替你点」安卓 AI 操控手机 App（交给 Codex 执行）

> 用法：把整份文件丢给 Codex，或让它直接读仓库里的 `docs/TASK_FOR_CODEX.md`。
> 仓库：https://github.com/ToprisePacking/phone-agent （当前 HEAD = v0.5.0，`main` 分支）
> 工作副本：`D:/workbuddy/2026-12-23-20-53-54/phone-agent`
> 本地参考源码（只读，别改）：`D:/workbuddy/2026-12-23-20-53-54/refs/skyphone`、`refs/freefall`、`refs/dsh-Go`（DSH-GO 仓库，参考其"可点行合并子节点文字""截图坐标需新鲜校验"等思路）

## 0. 给 Codex 的一句话

这是一个纯 Kotlin、原生 View、无 AndroidX/Compose 的安卓 App（包名 `com.phoneagent.app`，minSdk 26 / targetSdk 34 / compileSdk 34，JDK 17，AGP 8.5.2，Gradle 8.7）。核心链路：无障碍服务读 UI 文字树（或截屏）→ 发 DeepSeek/OpenAI 兼容接口 → 模型回一步 JSON 动作 → 无障碍服务执行。现在**语音输入完全不能用**，**连「打开微信发句你好」这种任务都跑不完**。请按下面任务单修，先做诊断与可观测性，再做修复；改完跑通验收清单，升版本号并推送触发 GitHub Actions 构建。

## 1. 代码地图（都在 `android/app/src/main/java/com/phoneagent/app/`）

| 文件 | 职责 |
|---|---|
| `MainActivity.kt` | 全部 UI（原生 View 代码构建）+ App 内语音按钮 + 设置存取。注意：`startRun()` 里才把 provider/key/model/baseUrl 写入 `Prefs`；`startVoice()` 只写 asr 三项 |
| `AgentAccessibilityService.kt` | 无障碍服务：`takeSnapshot()` 读文字树、`clickEntry/inputText/scroll/pressBack/pressHome/openApp` 执行动作、截图 `captureJpeg()`、顶部常驻悬浮条（状态 + 说/停）、`askConfirm()` 风险确认框 |
| `AgentEngine.kt` | 主循环 `runLoop()`：每步拼 user 消息（目标 + 补充要求 + 当前屏幕 + 最近 12 条动作 + 剩余步数）→ `LlmClient.chat/chatVision` → `parseAction()` → 分发 click/type/tap/swipe/scroll/back/home/open_app/wait/done/ask；`settleSnapshot()` 事件驱动等界面稳定；`systemPrompt(gateOn, visionOn)` |
| `LlmClient.kt` | `chat()`（文字，`max_tokens=160`，仅非 openai）与 `chatVision()`（image_url data URI，`max_tokens=200`） |
| `AsrClient.kt` | `transcribe()`（OpenAI 兼容 `/audio/transcriptions`）与 `transcribeDeepSeek()`（`POST {host}/v1/tools/asr`，multipart 字段 `file`） |
| `VoiceUtil.kt` | `route()`：0=自定义 ASR 接口(base+model) / 1=DeepSeek 官方 ASR(用主 Key) / -1=系统非谷歌引擎；`transcribe()`；`wavBytes()`；`pickComponent()`（枚举 RecognitionService，过滤 google/gms/vending） |
| `Prefs.kt` | SharedPreferences `agent_prefs`：provider/api_key/model/base_url/asr_base/asr_key/asr_model/voice_engine/bar_on/gate_on/vision_on |
| `res/xml/accessibility_service_config.xml` | 无障碍配置（含 `canTakeScreenshot="true"`、`flagRetrieveInteractiveWindows`、`flagIncludeNotImportantViews`） |

构建/发布：`.github/workflows/build.yml` —— push `main` 自动 `gradle -p android assembleDebug`，成功后 `gh release create <tag>` 上传 `phone-agent-debug.apk`；失败日志在 `build-log` release 的 `build.log`。升版本要同时改 `android/app/build.gradle` 的 `versionCode/versionName` 和 workflow 里的 tag/文案。

## 2. 现象（用户原话）

1. **「语音无法输入」**：点「语音」后说话、再点停止，输入框没有文字（或提示失败/听不清）。不依赖谷歌；用户是 DeepSeek Key，已按 v0.4.2 逻辑改走 DeepSeek 官方 ASR（`/v1/tools/asr`）。用户此前也反馈过"点语音只出现系统录音标识、没有界面"。
2. **「复杂任务做不了，连打开微信发句你好都不行」**：点「执行」后无法完成：打不开微信、或打开了停在首页没动作、或卡住/到 40 步上限/报错。没有真机日志。

## 3. 任务 A：语音输入（P0，按怀疑度从高到低排查）

**A1. 高概率根因：`startVoice()` 不保存主配置，路由读到空 Key。**
`startVoice()` 只 `Prefs.setAsrBase/Key/Model`，**没保存 provider/key/baseUrl/model**；而 `VoiceUtil.route()` 读的是 `Prefs.getProvider/getKey`。用户填完 Key 直接点「语音」（没先点过「执行」）→ `route()==-1` → 走系统引擎；国产系统引擎大多被裁或只有谷歌/不可用 → 静默失败。
要求：点「语音」前先像 `startRun()` 一样把 provider/key/model/baseUrl 落盘（或 `VoiceUtil.route` 直接接收 UI 当前值）。同时 `refreshVoiceStatus()` 要基于 UI 当前输入实时算（现在基于 Prefs，填了 Key 也显示"未配置"红色，误导用户）。语音结束后把状态恢复为当前方式。

**A2. 路由要唯一、可见、可诊断。**
- 语音卡片状态行必须显示：当前路由、实际请求 URL、录音字节数/时长、HTTP 状态码与响应体前 200 字、错误原因。
- 不要"系统引擎失败就只弹个 toast"。系统引擎分支 `onError(error)` 把 `SpeechRecognizer.ERROR_*` 映射成中文原因（无匹配、网络、音频、引擎忙、权限等），并把 `SpeechRecognizer.isRecognitionAvailable(ctx)` 纳入判断。
- ASR 失败时不要静默；`voiceStatus` 用红色保留到用户下次操作。

**A3. 录音链路加固（`MainActivity.startRecordingForApi / finishRecording`，以及服务里的 `startBarRecording / finishBarRecording` 同一逻辑，建议抽公共函数）。**
- 首次无录音权限：点「语音」后立即把状态改为"需要麦克风权限…"；用户拒绝/不再询问后，给"去系统设置开权限"的明确提示（可点，`ACTION_APPLICATION_DETAILS_SETTINGS`）。
- `AudioRecord` 用 `MediaRecorder.AudioSource.VOICE_RECOGNITION`，初始化失败再退回 `MIC`；检查 `state == STATE_INITIALIZED` 后再 `startRecording()`，并核对 `recordingState`；`read()` 返回负值、连续 0 字节要记录。
- 最短时长：目前 <16000 字节（0.5s）就报"太短"；保留但显示已录时长（录制中每 200ms 更新"正在听…已录 1.2 秒"）。
- 录音线程结束时**必须** join 或保证不再写 `pcmBuf` 之后再取数组（现在先 `recording=false` 再 `stop()/release()` 再同步读，问题不大，但确认无并发写入）。
- 上传前 `/audio/transcriptions` 与 `/v1/tools/asr` 两种 URL 构造、字段名（`file`，文件名 `voice.wav`，`Content-Type: audio/wav`；OpenAI 兼容还要 `model`）各自正确；DeepSeek 的 401/400/413/429/503/504 都给中文解释（已有，核对）。
- **自定义中转站场景**：若用户 `base_url` 不是 `api.deepseek.com`（中转/代理），`route1Base()` 会退回官方域名但 Key 是中转 Key → 401。要求：语音卡增加"ASR 官方地址"提示或允许单独填 ASR base；至少错误文案要提示"→ 可能你的 Key 属于中转站，请在 ASR 接口里单独填地址"。
- 顶部条语音与服务内录音共用修复后的函数；顶部条在 App 退后台时国产 ROM 可能限制录音，遇到 `AudioRecord` 读全 0 时提示"系统限制了后台录音，请保持 App 在最近任务或填 ASR 接口"。

**A4. 加一个"语音自检"入口**（可放在语音卡）：录 2 秒 → 显示"录到 N 字节 / 识别请求 URL / HTTP 200 或错误 / 识别文本"。让用户一键把结果截图发回，不用猜。

**A5. 保底**：若应用市场里常见国产引擎枚举不到也不报错，路由 -1 时状态显示"未配置：填 DeepSeek Key 或 ASR 接口"，不要尝试拉起谷歌。

## 4. 任务 B：UI 树与主循环（P0，「打开微信发句你好」跑不通）

**B1. 最高概率根因：可点击容器没文字 → 被 `gather()` 丢掉，文字节点又不带「点」→ 模型找不到可点目标。**
现状 `gather()`（`AgentAccessibilityService.kt`）只收录 `label.isNotEmpty() || editable || scrollable` 的节点，标记只看节点自身 `isClickable`。微信/淘宝/RN/Flutter/Compose 等大量界面是「可点击 LinearLayout/ViewGroup 包着一个 TextView」：容器没有 text/contentDescription → 不在列表里；TextView 有字但 `isClickable=false` → 输出 `[n] 搜索` 没有「点」。系统提示又写"只能使用带点标记的元素"，模型直接卡死。
参考 `refs/dsh-Go/.../phone/a11y/ScreenFormat.kt` 注释的规则（**自己写实现，不要复制 AGPL 代码**）：*a clickable row takes the text of its non-interactive descendants (TalkBack's reading unit)*。
要求改法（`gather`/候选构建阶段）：
- 对每个可见节点：`clickableNow = isClickable || isLongClickable || isContextClickable || isCheckable`；再向上找 ≤3 层祖先是否有 clickable/scrollable 作为 `inheritedClickable`。
- 可点击但自身无文字的容器：把其**非交互后代**的文字按顺序拼起来（`、`或空格，截 48 字）作为自己的标签（如 "搜索"、"更多"、"发送"），只保留一个可点候选，并抑制其内部纯文字重复项（已有 `covered` 去重逻辑，扩展为"可点候选覆盖同文字子节点"）。
- 纯文字节点找不到可点祖先/后代时照常输出但**不加「点」**；有可点祖先的纯文字节点可输出为可点（或统一指向合并后的容器标签），二选一，保证"屏幕上每个能点的东西在列表里都有一行带「点」"。
- 对模型提示同步说明：带「点」的行都能点，点它就等于点整行/按钮；没有「点」的是纯文字（可读不可点）。
- 验收用例（要有一份可复现的 UI dump 文本样例放在 `docs/` 或测试里）：微信首页（搜索、聊天列表项、底部 4 个 tab）、微信聊天页（输入框、表情、加号、发送按钮）、微信搜索结果页。每个都可从快照里找到带「点」的目标行。

**B2. `open_app` 后没有等目标 App 真正到前台。**
现在 `open_app` 执行后 `settleSnapshot(svc, true)` 最多等 2.2s，微信冷启动/广告/隐私弹窗可能 3–8 秒，下一次快照可能还是桌面或启动页 → 模型看到桌面包名以为没打开，反复 `open_app` → 4 次界面相同就"卡住停止"。
要求：`open_app` 动作里拿到目标包名（`openApp` 改返回解析到的 package），执行后轮询 `stableSnapshot`，直到 `snap.pkg == 目标包名`（上限 6 秒，每隔 250ms 取一次），再额外等 600ms 让页面首帧稳定。超时也继续但日志写清"打开后 6 秒内未检测到目标包，当前 pkg=xxx"。

**B3. `inputText()` 只在输入框已聚焦时可靠。**
现在 `ACTION_SET_TEXT` 失败才走剪贴板+`ACTION_PASTE`，但没先点输入框；且粘贴成功后没验证。
要求：type 动作顺序改为——`node.refresh()` → 若目标不可编辑先向上找 editable（`findEditable` 已有）→ 若 `!isFocused` 先 `performAction(ACTION_FOCUS)`（不行就 `clickEntry` 点它）→ `Thread.sleep(250)` → `ACTION_SET_TEXT` → 读回 `node.text` 校验等于目标文本，不相等再走剪贴板+`ACTION_PASTE` → 读回再校验；最后把"输入成功/回读内容"写进 result。剪贴板写入放主线程用 `ClipboardManager` 即可；Android 13+ 可加 `ClipDescription.EXTRA_IS_SENSITIVE` 避免敏感内容进剪贴板预览（用户输入的是普通文字可不加）。
微信聊天页的"发送"按钮本身是输入框右侧独立按钮，模型需在 type 后另点"发送"；确保快照里"发送"带「点」。

**B4. `parseAction()` 与模型输出健壮性。**
- `max_tokens=160` 对"type 5 个汉字 / 一句理由"偏小，截断即 JSON 解析失败。提到 `400`（非 openai 通道），`chatVision` 同步提到 400。
- `parseAction` 保留现有 ``` 处理；再加：只找第一个 `{` 后做括号配对（忽略字符串内花括号）取第一个完整对象，而不是 `lastIndexOf('}')`（回复带解释或后面有别的 `{}` 会炸）。
- 模型返回 `message.content` 为空但 `reasoning_content` 有内容时，优先从 `content` 取，不要拿 reasoning 当 JSON（当前 `chatVision` 会把 reasoning_content 混入，移除；统一只在 `content` 为空时把 reasoning 打进 `AgentLog` 供诊断）。
- 连续解析失败 ≥2：把"上次输出不是合法 JSON，请只输出一个 JSON 对象"写进下一轮 user 消息（现在只靠 done 列表，作用弱）。
- 给 DeepSeek 请求体加 `"thinking": {"type": "disabled"}`？**先不要臆改**：先用 curl 实测当前 key/模型（`deepseek-chat` / `deepseek-flash`）返回格式，再决定是否加；若返回慢或 `content` 为空再考虑该字段，并写进日志。

**B5. 卡住判定与预算。**
- `sameCount >= 4` 会把"连续等待/页面加载慢"误杀；改：仅当连续 4 步界面完全相同**且**上一动作不是 wait/open_app/scroll 时才停；`open_app` 后按 B2 已等待。
- `MAX_STEPS` 40 → 60（长流程）；`done.takeLast(12)` 可保留。
- 每步把"上一步动作 + 结果 + 当前屏幕摘要"写进日志，包含模型原始返回（截 500 字）。

**B6. 文本快照可读性复核。**
- 输出头部加"当前应用：<包名>（<应用名>）"（应用名用 `PackageManager` 取，模型更容易判断在哪个 App）。
- 最多 80 项可能截断微信首页；可提到 120 项、总字数 4200→5000，仍保证单行 ≤48 字。
- `dedupe/covered` 逻辑单测（纯 Kotlin，无需安卓）：同 label 的容器 + 子 TextView 只留带"点"的那条。

**B7. 模型往返延迟。**
- `LlmClient.chat` 保持非流式即可；确认每步耗时并写进日志（请求开始/结束毫秒），便于用户反馈"到底卡在哪"。
- 若用户用 DeepSeek V4 系列延迟高，提示可在模型名填 `deepseek-chat`，不要擅自换模型。

## 5. 横向要求：日志与可观测性（所有修复的前提）

1. **落盘日志**：`filesDir/agent.log` 追加写（单文件 ≤2MB，轮转一份 `.1`）。记录：时间、版本、每一步的完整 user 消息（屏幕文本 ≤6000 字）、模型原始返回 ≤500 字、解析结果、动作结果、`open_app` 等待的 pkg 轨迹、每次 HTTP 的 URL/状态码/耗时/错误体前 300 字、语音事件（权限、AudioRecord state、录制字节、路由、识别 URL、HTTP code、识别文本）。**绝不记录 API Key**（key 一律写成 `sk-***`）。
2. App 日志卡片里加"复制日志"和"导出日志文件"按钮（`share`/`FileProvider` 均可；没有 FileProvider 就写到 `getExternalFilesDir(null)/agent.log` 并 toast 路径）。
3. `AgentLog` 加 `logPersist()`，`AgentEngine`/`AsrClient`/`VoiceUtil`/`MainActivity` 关键路径全部走它。

## 6. 验收清单（做完逐条自测并写进 PR/提交说明）

**语音**
- [ ] 冷启动（清数据）→ 只填 DeepSeek Key、模型、不改其他 → 直接点「语音」→ 权限允许 → 说"打开微信给文件传输助手发你好" → 再点一次 → 5 秒内（不含说话）输入框出现识别文字、状态行绿色"已识别：…"。全程没点过「执行」。
- [ ] 故意填错 Key → 状态行红字含 `401` 与接口 URL，不卡死、不闪退。
- [ ] 拒绝麦克风权限 → 状态行提示去系统设置；授权后重试可录。
- [ ] 顶部条「说」：App 退后台时能录到非 0 字节并识别出字；失败时条上显示具体原因。
- [ ] 语音卡片有"语音自检"并能显示 录制字节/URL/状态码/文本。

**任务**
- [ ] 微信已登录、首页在聊天列表 → 输入"打开微信，给文件传输助手发你好" → 点执行 → 自动回桌面 → 打开微信 → 进入文件传输助手 → 输入"你好" → 发送成功 → `done`。总步数 ≤15，App 日志逐步可读。
- [ ] 截图 UI dump（微信首页/聊天页/搜索页）快照里，搜索框、聊天列表第一项、输入框、发送按钮都带「点」标记。
- [ ] 微信里未登录/出现"隐私保护指引"弹窗时，模型能按"允许/同意"类带点元素处理（gate 关闭场景实测）。
- [ ] `gateOn=true`（默认）：点「发送」时弹确认框，点取消 → 不发送并停；点继续 → 发送。
- [ ] 看图模式（vision_on=true，默认）：能用 `tap/swipe` 在微信里成功点中目标；若模型/接口不支持图片，第一轮自动退回纯文字且日志写明原因，后续步骤正常。
- [ ] 任意失败场景不闪退；`adb logcat -s PhoneAgent` 或 agent.log 能看到根因。

**构建**
- [ ] `android/app/build.gradle` versionCode +1、versionName 升到 `0.5.1` / `0.6.0`（任选，保持一致），workflow 的 tag 同步改；push `main` 后 Actions 成功；下载 `https://github.com/ToprisePacking/phone-agent/releases/download/<tag>/phone-agent-debug.apk` 验证 v2 签名与 dex 里包含新符号。

## 7. 边界（不要做）

- 不加 AndroidX / Compose / 第三方依赖（保持纯 Kotlin + 原生 View；若必须加，选可离线构建且体积极小的，并说明理由）。
- 不引入谷歌语音（`RecognizerIntent` 弹窗界面 / Google app 依赖）；语音只能走 DeepSeek ASR / 自定义 ASR / 系统非谷歌 `SpeechRecognizer`。
- 不删除顶部常驻条、不删除 `gate_on` 开关（默认 true）、不删除 `vision_on` 开关（默认 true）。
- 不伪造成绩数据、不写虚假测试通过记录；没真机验证的条目在提交说明里标"未在真机验证"。
- 不改 `refs/` 下的只读参考仓库。

## 8. 关键代码指针（省得全局搜）

- `MainActivity.startVoice()` / `startRecordingForApi()` / `finishRecording()` / `deliverVoiceText()` / `refreshVoiceStatus()` / `startRun()`（保存 Prefs 只在这里）
- `VoiceUtil.route()` / `transcribe()` / `pickComponent()`
- `AsrClient.transcribeDeepSeek()` / `deepSeekAsrUrl()` / `postMultipart()`
- `AgentAccessibilityService.gather()`（候选构建，B1 就改这里）、`takeSnapshot()`（输出）、`clickEntry()`、`inputText()`、`openApp()`、`settleSnapshot` 调用方 `AgentEngine.runLoop()` 的 `"open_app"` 分支
- `AgentEngine.runLoop()`（`sameCount`、`done`、`parseAction`、动作分发）、`systemPrompt(gateOn, visionOn)`
- `LlmClient.chat()`（`max_tokens=160`）/ `chatVision()`

## 9. 用户可直接给 Codex 的起步提示词

```
读仓库里的 docs/TASK_FOR_CODEX.md，按里面的任务 A（语音）和任务 B（UI 树/主循环）逐项修。
先做第 5 节日志可观测性，再改功能。每改一处说明根因与验证方式；没有真机验证的明确标注。
完成后升版本、更新 .github/workflows/build.yml 的 tag 并 push main，确认 Actions 成功、release 有 APK。
```

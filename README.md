# LocalVoice

[简体中文](#简体中文) · [English](#english)

隐私优先的 Android 语音输入法（离线 SenseVoice + 自定义大模型 / API） | Privacy-first Android voice keyboard with on-device SenseVoice ASR & custom LLM APIs.

> 🖥️ **Windows 桌面版**已拆为独立仓库：[poea13/LocalVoice-PC](https://github.com/poea13/LocalVoice-PC)（源码、测试与打包配置都在那边）。PC 版下载包暂见本仓 [pc-v0.1.0 Release](https://github.com/poea13/Localvoice/releases/tag/pc-v0.1.0)。
> Looking for the Windows desktop version? See [poea13/LocalVoice-PC](https://github.com/poea13/LocalVoice-PC).

---

## 简体中文

一款**数据完全由用户掌控**的 Android（ARM64）系统级语音输入法：既支持手机端纯离线模型识别（零联网、零费用、数据不出设备），也支持一键对接**中国开源大模型 / 国内直连 API**、**海外大模型**与**自建局域网服务**。

### 核心特性

1. **三档数据隐私防火墙（`NetworkPolicyGuard`）**
   - **纯本地离线（默认）**：硬性拦截一切语音与文本外发请求，录音仅驻留内存并在识别结束后清零；触发模型或语言包下载前会弹出二次确认。
   - **仅允许局域网**：只放行 `localhost`、`127.0.0.1`、`192.168.x.x`、`10.x.x.x`、`172.16-31.x.x` 私有局域网地址（已剔除运营商 CGNAT `100.64.0.0/10`），方便直连个人电脑/NAS 部署的 Faster-Whisper、Ollama。
   - **允许自定义 API / 外部大模型**：放行用户自行配置的外部 HTTPS 接口。
   - 支持在**主界面右上角盾牌**与**输入法键盘左上角**直接点按切换三档隐私模式。

2. **四档端侧离线模型 + 双线下载 + SHA-256 校验**
   - 内置 `sherpa-onnx` v2.0.4 四款离线引擎：
     - **SenseVoice Small int8**（226 MB，中/英/粤/日/韩，超低延迟）
     - **FunASR Paraformer int8**（227 MB，非自回归快速中英混说）
     - **FireRedASR2-CTC int8**（496 MB，2026 新版中英专精+多方言）
     - **Qwen3-ASR 0.6B int8**（838 MB，端侧 0.6B LLM 解码器，强语义中英混说）
   - 支持 **魔搭社区（ModelScope）国内直连下载**、**GitHub 官方下载**、系统文件导入（`.tar.bz2` / `.onnx` + `tokens.txt`）与 `adb push`。
   - 模型权重按独立目录存放于应用私有存储（`filesDir/models/`），官方与魔搭源下载均强制校验 SHA-256，防止文件被中途篡改。

3. **全链路安全与隐私防护**
   - **硬件级加密存储**：API Key、本机转写历史与剪贴板历史均通过 `AndroidKeyStore`（AES-256-GCM）加密存储；配置界面仅显示密钥末 4 位掩码，主界面启用 `FLAG_SECURE` 防截屏。
   - **克制的剪贴板快捷输入**：默认关闭，按需在设置页开启；开启后仅在输入法键盘前台弹出时读取，自动跳过系统敏感标记、4–8 位验证码、`sk-`/`AIza`/`ghp_`/`Bearer` 等密钥、12/24 词助记词及高熵字符串，非置顶条目 1 小时自动过期。
   - **网络安全与防注入**：通过 `network_security_config.xml` 仅信任系统根证书并禁用预设公网域名明文 HTTP；所有下载逐跳校验 HTTPS 重定向；大模型润色使用 `<transcript>` 标签隔离防止提示注入；外挂 JSON 语言包禁止覆盖安全提示文案并严格校验格式化占位符。

4. **现代语音交互体验**
   - 支持**按住说话松手识别（上滑取消）**与**轻点免手按持续录音**双模式，内置 **Gemini Live 风格实时声控流体光球**（低/中/高频 30ms 频谱联动形变与发光音柱）、独立音频通道的按住/松开/取消提示音（不受媒体/系统静音影响，可在设置页关闭）与触觉反馈、快速切换引擎与润色风格、撤回上一句、长按连删、回车/发送自适应。
   - 主程序内置深空黑 / 凝霜白 / 跟随系统三档主题、中英切换与可导可下载的多语种 JSON 语言包（见 [`lang-packs/`](lang-packs/)），以及 LLM 连通性与延迟基准测试。

### 支持的模型与 API 矩阵

#### 语音识别引擎
| 分类 | 引擎 / 平台 | 协议类型 | 默认模型示例 |
| :--- | :--- | :--- | :--- |
| **纯本地离线** | 手机端 `sherpa-onnx` 离线引擎 | 本地 C++ JNI | `SenseVoice Small` / `Paraformer` / `FireRedASR2` / `Qwen3-ASR 0.6B` |
| **国内直连 API** | 阿里通义（DashScope） | OpenAI Audio (`data:audio/wav;base64`) | `qwen3-asr-flash` |
| **国内直连 API** | 智谱清言（BigModel） | Whisper 兼容 | `glm-asr-2512` |
| **国内直连 API** | 硅基流动（SiliconFlow） | Whisper 兼容 | `FunAudioLLM/SenseVoiceSmall` / `TeleAI/TeleSpeechASR` |
| **局域网自建** | Faster-Whisper / Whisper.cpp Server | Whisper 兼容 | `Systran/faster-whisper-large-v3` |
| **海外 API** | Google Gemini | Gemini Native Audio | `gemini-2.5-flash` / `gemini-2.5-flash-lite` |
| **海外 API** | OpenAI / Groq | Whisper / Audio Chat | `whisper-1` / `gpt-4o-mini-audio-preview` / `whisper-large-v3-turbo` |

#### 大模型润色后处理（可选）
支持去口癖修标点、精简书面语、直接译为自然英文、自定义 System Prompt，并内置 HTTP 状态/延迟/Token 基准测试（接口失败时自动降级保留 ASR 原文）：
- **国内平台与开源模型**：`DeepSeek`（`deepseek-chat`）、`通义千问 Qwen`（`qwen-turbo` / Qwen3 自动关闭 `enable_thinking`）、`智谱 GLM-4-Flash`、`硅基流动 Qwen 开源`、`魔搭 ModelScope`、`Kimi (Moonshot)`
- **本地/内网部署**：`Ollama`、`LM Studio`
- **海外平台**：`Gemini 2.5 Flash`（OpenAI 兼容端点）、`OpenRouter`、`OpenAI 兼容`

### 快速编译与使用

```powershell
git clone https://github.com/poea13/Localvoice.git
cd Localvoice
```

1. **拉取原生推理库依赖（约 40MB）**  
   仓库不包含大体积二进制 `.aar` 文件，克隆后先运行一次带 SHA-256 校验的依赖脚本：
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\setup-deps.ps1
   ```
2. **编译并安装到 Android 手机（ARM64，Android 8.0+）**  
   确保已配置好 Android SDK（`local.properties`）与 JDK 17，并开启手机 USB 调试：
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\build-and-install.ps1
   ```
3. **可选：从电脑推送 SenseVoice 离线模型**
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\push-sensevoice-model.ps1
   ```
4. **构建正式签名 Release APK（已启用 R8 混淆与资源收缩）**  
   在项目根目录创建不提交至 Git 的 `keystore.properties`：
   ```properties
   storeFile=release.jks
   storePassword=your_store_password
   keyAlias=localvoice
   keyPassword=your_key_password
   ```
   随后运行 `gradle :app:assembleRelease`，产物位于 `app/build/outputs/apk/release/`。

---

## English

**LocalVoice** is a privacy-first Android (ARM64) system voice keyboard (`InputMethodService`) built so your voice and text stay under your control. It runs completely offline on-device via `sherpa-onnx` SenseVoice, or connects directly to your own LAN servers, Chinese open/commercial LLM APIs, or global multimodal endpoints.

### Key Features

1. **3-Tier Privacy Firewall (`NetworkPolicyGuard`)**
   - **Strict Local (Default)**: Hard-blocks all voice and text network requests; audio stays in RAM and is zeroed immediately after inference. Downloads ask for explicit confirmation when this mode is active.
   - **LAN Only**: Permits private LAN ranges (`localhost`, `127.0.0.1`, `192.168.x.x`, `10.x.x.x`, `172.16-31.x.x`), excluding carrier CGNAT (`100.64.0.0/10`), ideal for self-hosted Ollama / Faster-Whisper on your PC or NAS.
   - **Custom API / Cloud LLMs**: Permits HTTPS endpoints you configure yourself.
   - Cycle privacy modes directly with one tap from the **top-right shield pill** in the app or the **top-left shield badge** on the keyboard.

2. **Quad On-Device Offline Models + SHA-256 Verification**
   - Bundles `sherpa-onnx` v2.0.4 with 4 on-device engines (with 160ms trailing silence padding):
     - **SenseVoice Small int8** (226 MB, ZH/EN/Yue/JA/KO with punctuation & ITN, ultra-fast)
     - **FunASR Paraformer int8** (227 MB, non-autoregressive ZH-EN)
     - **FireRedASR2-CTC int8** (496 MB, 2026 bilingual ZH-EN & dialects)
     - **Qwen3-ASR 0.6B int8** (838 MB, on-device 0.6B LLM decoder for strong mixed-language technical accuracy)
   - Supports dual download mirrors (**ModelScope CN direct** and **GitHub Releases**), Android document picker import (`.tar.bz2` / `.onnx` + `tokens.txt`), and `adb push`.
   - Model weights reside strictly in isolated app-private directories (`filesDir/models/`), with SHA-256 verification enforced for pinned sources.

3. **End-to-End Security & Privacy Hardening**
   - **Hardware-Backed Encryption**: API keys, local transcript history, and clipboard history are encrypted via `AndroidKeyStore` (AES-256-GCM). Settings display masked last-4 key hints only, and `MainActivity` enables `FLAG_SECURE`.
   - **Restrained Clipboard Quick-Paste**: Off by default (opt-in in Settings); when enabled, reads clipboard only while the keyboard is foreground-visible, filters `EXTRA_IS_SENSITIVE`, 4–8 digit OTPs, secret prefixes (`sk-`, `AIza`, `ghp_`, `Bearer`), 12/24-word mnemonics, and high-entropy tokens, and expires non-pinned items after 1 hour.
   - **Network & Parser Hardening**: Uses `network_security_config.xml` (system CA trust anchors, cleartext disabled on preset public hosts), validates every download redirect hop over HTTPS, isolates LLM transcripts inside `<transcript>` tags against prompt injection, locks security UI strings against custom language pack overrides, and rejects unsafe `String.format` specifiers in language packs.

4. **Refined Voice Input Experience**
   - Hybrid **Hold-to-Speak (slide up to cancel)** and **Tap Hands-Free** recording with a **Gemini Live-inspired voice-reactive fluid orb** (30ms low/mid/high spectrum contour & live equalizer bars), distinct hold/release/cancel audio cues on an independent audio channel (audible even when media/system volumes are muted; toggleable in Settings) & haptics, quick engine/polish switcher on the keyboard bar, undo, long-press backspace, and adaptive Enter action.
   - Dark (*Obsidian*), Light (*Frost*), and System themes, dynamic JSON UI language packs (`lang-packs/`), and built-in LLM connectivity + latency benchmark diagnostics.

### Supported ASR & LLM Matrix

#### Speech Recognition Engines
| Category | Engine / Provider | Protocol | Example Model |
| :--- | :--- | :--- | :--- |
| **On-Device Offline** | `sherpa-onnx` On-Device | Local C++ JNI | `SenseVoice` / `Paraformer` / `FireRedASR2` / `Qwen3-ASR 0.6B` |
| **China Direct API** | Alibaba DashScope | OpenAI Audio (`data:audio/wav;base64`) | `qwen3-asr-flash` |
| **China Direct API** | Zhipu BigModel | Whisper-compatible | `glm-asr-2512` |
| **China Direct API** | SiliconFlow | Whisper-compatible | `FunAudioLLM/SenseVoiceSmall` / `TeleAI/TeleSpeechASR` |
| **Self-Hosted LAN** | Faster-Whisper / Whisper.cpp | Whisper-compatible | `Systran/faster-whisper-large-v3` |
| **Global API** | Google Gemini | Gemini Native Audio | `gemini-2.5-flash` / `gemini-2.5-flash-lite` |
| **Global API** | OpenAI / Groq | Whisper / Audio Chat | `whisper-1` / `gpt-4o-mini-audio-preview` / `whisper-large-v3-turbo` |

#### Optional LLM Post-Processing
Supports filler cleanup & punctuation, formal rewrites, direct English translation, and custom system prompts with live latency/token diagnostics (automatically falls back to raw ASR transcript on failure):
- **Open / CN Providers**: `DeepSeek` (`deepseek-chat`), `Alibaba Qwen` (`qwen-turbo` / auto `enable_thinking=false` on Qwen3), `Zhipu GLM-4-Flash`, `SiliconFlow`, `ModelScope`, `Kimi (Moonshot)`
- **Local / LAN**: `Ollama`, `LM Studio`
- **Global**: `Gemini 2.5 Flash` (OpenAI-compatible), `OpenRouter`, `OpenAI-compatible`

### Build & Usage

```powershell
git clone https://github.com/poea13/Localvoice.git
cd Localvoice
```

1. **Fetch Native Runtime Dependency (~40 MB, SHA-256 verified)**  
   Large `.aar` binaries are excluded from Git; run once after cloning:
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\setup-deps.ps1
   ```
2. **Build & Install on Android Device (ARM64, Android 8.0+)**  
   Configure `local.properties` (Android SDK) and JDK 17 with USB debugging enabled:
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\build-and-install.ps1
   ```
3. **Optional: Push SenseVoice Offline Model via ADB**
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\push-sensevoice-model.ps1
   ```
4. **Build Signed Release APK (R8 Minify & Resource Shrinking Enabled)**  
   Create an untracked `keystore.properties` in the project root:
   ```properties
   storeFile=release.jks
   storePassword=your_store_password
   keyAlias=localvoice
   keyPassword=your_key_password
   ```
   Then run `gradle :app:assembleRelease` (`app/build/outputs/apk/release/`).

---

## Project Structure / 目录结构

- `app/src/main/java/com/localvoice/ime/ime/`：`VoiceImeService`、光学光球 `LiquidPrismOrbView` 与声波控件 `WaveformView`
- `app/src/main/java/com/localvoice/ime/asr/`：离线模型下载/校验/导入 `LocalModelManager`、`LocalSherpaAsrEngine`、Whisper API、多模态 Audio LLM、识别管线
- `app/src/main/java/com/localvoice/ime/llm/`：`LlmPostProcessor` 润色与连通性/延迟基准测试
- `app/src/main/java/com/localvoice/ime/security/`：`NetworkPolicyGuard` 三档隐私防火墙与安全下载重定向守卫
- `app/src/main/java/com/localvoice/ime/data/`：`ConfigRepository`、`SecureKeyStore`（AES-256-GCM）、`HistoryRepository`、`ClipboardHistoryRepository`、预设模板
- `app/src/main/java/com/localvoice/ime/i18n/`：`UiI18n` 与多语种语言包管理（`lang-packs/`）
- `scripts/`：`setup-deps.ps1`、`build-and-install.ps1`、`push-sensevoice-model.ps1`

## License / 开源协议
Released under the [MIT License](LICENSE).

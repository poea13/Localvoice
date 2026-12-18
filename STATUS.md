# 项目进度（LocalVoice / `localvoice`）

- [x] 项目工程搭建与 `sherpa-onnx-static-link-onnxruntime-2.0.4.aar` 集成
- [x] `AndroidKeyStore` AES-GCM 密钥存储与 `NetworkPolicyGuard` 三档隐私防火墙（前端盾牌直切）
- [x] 16kHz PCM 内存录音、WAV 编码（含发送后零擦除）、本地 SenseVoice / Whisper API / 多模态音频 LLM / LLM 润色管线
- [x] `VoiceImeService` 系统输入法面板与 `MainActivity` 控制台（含 "Liquid Prism Orb" 图标、暗/亮双主题、柔和跨页动效、多语种 JSON 语言包、LLM 连通性与延迟基准测试）
- [x] 补充中国开源大模型预设与魔搭（ModelScope）国内免翻墙模型直连源
- [x] 全量完成安全审计整改（M1–M4、L1–L6、I1–I2）：剪贴板前台监听+1h过期+敏感串过滤、模型 SHA-256 校验+私有目录迁移、语言包安全键锁定+占位符校验、`network_security_config.xml` 禁用明文/剔除 CGNAT、历史记录 AES-GCM 加密、`FLAG_SECURE` + 密钥掩码、R8 混淆与 Release 签名支持
- [x] 单元测试（18/18 通过）、Debug/Release APK 编译与真机 `SM_G9900` 安装迁移验证
- [x] Git 本地仓库初始化（`main` 分支）与 GitHub 开源就绪（`.gitignore`、`LICENSE`、`scripts/setup-deps.ps1`、`README.md`）
- [x] 剪贴板默认关闭（`disableClipboardHistory = true` + 缺省键兜底，完成 M1 隐私默认值收口）
- [x] Gemini Live 风格 30ms 三频谱实时流体声波光球（`LiquidPrismOrbView` + `WaveformView` + `PcmAudioRecorder.AudioVisualFrame`）
- [x] 独立音频通道（`USAGE_ALARM` + 自适应音量补偿，备用回落无障碍通道）原创丝绒暖垫和弦提示音（`Dmaj9/A -> D5/A -> G/A`，`VoiceCuePlayer`）
- [x] 浅色模式 IME 图标与按键反差修复（`android:tint` + `setColorFilter` 双保险、冷灰底板与清晰边框）
- [x] 切「纯本地」自动切回本地引擎（`AppConfig.withPrivacyMode`），主界面/设置页/键盘前端三端同步
- [x] 集成 FunASR `Paraformer`、`FireRedASR2-CTC`（496 MB）与端侧 `Qwen3-ASR 0.6B int8`（838 MB，22 种中文方言 + 强语义中英混说）四档离线模型矩阵，官方 GitHub / 魔搭 SHA-256 校验 + 独立私有目录 + `largeHeap` + 160ms 尾音静音缓冲
- [x] 最终验证通过：26/26 单元测试全绿；R8 正式签名 `LocalVoice-v0.1.0-arm64.apk`（28.06 MB，V2 签名 `Verifies`，SHA-256 `B5CFCB9B1C3FFCD0BAC673E6F79B954AEB2AAEEE91BAA23E5BFCF67437BA83DA`），真机 `SM_G9900` 实测验收通过
- [x] 修复 `FireRedASR2-CTC` 与 `Qwen3-ASR 0.6B` 切换后「国内魔搭源」按钮消失的 Bug：补全全 4 款离线模型的 ModelScope `.tar.bz2` 国内直连镜像与官方同源 SHA-256 强制校验，保持「国内魔搭源 / 海外 GitHub」双线始终可见
- [ ] 可选后续：本地纠错语料采集（`16kHz WAV + JSONL`）+ Colab Pro LoRA 微调导出 `v0.2.0`

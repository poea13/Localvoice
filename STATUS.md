# 项目进度（LocalVoice / `localvoice`）

- [x] 项目工程搭建与 `sherpa-onnx-static-link-onnxruntime-2.0.4.aar` 集成
- [x] `AndroidKeyStore` AES-GCM 密钥存储与 `NetworkPolicyGuard` 三档隐私防火墙（前端盾牌直切）
- [x] 16kHz PCM 内存录音、WAV 编码（含发送后零擦除）、本地 SenseVoice / Whisper API / 多模态音频 LLM / LLM 润色管线
- [x] `VoiceImeService` 系统输入法面板与 `MainActivity` 控制台（含 "Liquid Prism Orb" 图标、暗/亮双主题、柔和跨页动效、多语种 JSON 语言包、LLM 连通性与延迟基准测试）
- [x] 补充中国开源大模型预设与魔搭（ModelScope）国内免翻墙模型直连源
- [x] 全量完成安全审计整改（M1–M4、L1–L6、I1–I2）：剪贴板前台监听+1h过期+敏感串过滤、模型 SHA-256 校验+私有目录迁移、语言包安全键锁定+占位符校验、`network_security_config.xml` 禁用明文/剔除 CGNAT、历史记录 AES-GCM 加密、`FLAG_SECURE` + 密钥掩码、R8 混淆与 Release 签名支持
- [x] 单元测试（18/18 通过）、Debug/Release APK 编译与真机 `SM_G9900` 安装迁移验证
- [x] Git 本地仓库初始化（`main` 分支）与 GitHub 开源就绪（`.gitignore`、`LICENSE`、`scripts/setup-deps.ps1`、`README.md`）

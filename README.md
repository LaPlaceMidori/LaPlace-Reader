# LaPlace Reader

**LaPlace Reader** 是一款原生跨平台电子书阅读器（**macOS** + **Android**），采用完全无 WebView 的原生排版与分页引擎，共享同级仓库 [LaPlace-DesignSystem](https://github.com/LaPlaceMidori/LaPlace-DesignSystem)（LDS 3.0）。

> 本仓库**仅包含纯净源代码与必要资源文件**，不包含任何书籍文件、签名密钥库（`.jks`）、本地数据库或编译产物。

## 核心特性

- **零 WebView 原生阅读引擎**：原生支持 `EPUB`、`TXT`、`PDF`、`MOBI`、`AZW3`、`FB2`、`CBZ` 等主流电子书与漫画格式，提供精准排版、中文字体与段首缩进、单/双栏自适应与平滑分页。
- **跨平台共享核心架构**：macOS（`LaPlaceCore` / `LaPlaceEngine` / `LaPlaceServices` / `LaPlaceApp`）与 Android（`:core` / `:engine` / `:services` / `:app`）保持 1:1 分层与数据模型对齐。
- **视觉与护眼模式**：完整支持浅色、深色、OLED 纯黑、墨水屏模式及 8 种共享品牌强调色。
- **笔记、统计与云同步**：高亮摘录、笔记导出（Markdown / JSON / CSV）、阅读热力图与时长统计、WebDAV 跨设备同步与全库 ZIP 备份迁移。
- **AI 伴读与翻译朗读**：本地直连 OpenAI 兼容模型（支持章节解析、思维导图、书架整理与标签建议）、划词/双语翻译与离线/在线 TTS 朗读。

## 目录结构

```text
LaPlace/                              # 建议工作区父目录
├── LaPlace-DesignSystem/             # 同级共享设计系统仓库（编译必需）
└── LaPlace-Reader/                   # 本仓库
    ├── README.md
    ├── .gitignore
    ├── macos/                        # 【macOS 端】Swift 6.2 + SwiftUI + AppKit
    │   ├── README.md
    │   ├── Package.swift             # 引用 ../../LaPlace-DesignSystem/apple
    │   ├── project.yml               # XcodeGen 工程描述
    │   ├── Resources/
    │   ├── Sources/
    │   └── Tests/
    └── android/                      # 【Android 端】Kotlin + Jetpack Compose + Material 3
        ├── README.md
        ├── settings.gradle.kts       # 引用 ../../LaPlace-DesignSystem/android/laplace-ui
        ├── core/ engine/ services/ app/
        └── scripts/audit_android.py
```

## 快速构建

```bash
mkdir LaPlace && cd LaPlace
git clone https://github.com/LaPlaceMidori/LaPlace-DesignSystem.git
git clone https://github.com/LaPlaceMidori/LaPlace-Reader.git
```

各端详细编译与测试步骤请参阅：
- **macOS 端**：[macos/README.md](macos/README.md)
- **Android 端**：[android/README.md](android/README.md)

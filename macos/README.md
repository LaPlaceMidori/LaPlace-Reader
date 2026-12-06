# LaPlace Reader · macOS 客户端

基于 **Swift 6.2 + SwiftUI + AppKit** 的原生 macOS 阅读器，依赖同级仓库 `../../LaPlace-DesignSystem/apple`（`LaPlaceUI`）。

## 环境要求

- **操作系统**：macOS 26.0+
- **开发工具**：Xcode 26+、Swift 6.2+；如需重新生成 `.xcodeproj` 可安装 `xcodegen`（`brew install xcodegen`）
- **同级依赖仓库**：确保 `LaPlace-DesignSystem` 与 `LaPlace-Reader` 位于同一父目录下。

## 运行测试与源码编译

```bash
cd LaPlace-Reader/macos

# 1. 运行全量单元测试（含源码卫生与架构约束检查）
swift test

# 2. 运行静态架构审计脚本
python3 Tests/audit.py

# 3. 使用 Xcode 构建 Release .app（如需刷新工程文件可先运行 xcodegen generate）
xcodebuild -project LaPlaceReader.xcodeproj \
  -scheme LaPlaceReader \
  -configuration Release \
  -derivedDataPath ../Build \
  build
```

编译产物位于 `../Build/Build/Products/Release/LaPlace Reader.app`。

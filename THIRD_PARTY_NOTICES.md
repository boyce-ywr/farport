# 第三方组件

Farport 自有代码采用 [MIT 许可证](LICENSE)。第三方组件仍遵循各自的许可证。

## SwiftTerm 1.20.0

- 用途：macOS 终端模拟与原生终端视图。
- 来源：`https://github.com/migueldeicaza/SwiftTerm`，由 `Package.resolved` 锁定。
- 许可证：MIT。上游许可文本包含 Miguel de Icaza、xterm.js authors、SourceLair、Christopher Jeffrey 的署名。
- 完整许可随应用位于 `Contents/Resources/ThirdParty/SwiftTerm-LICENSE.txt`；构建时从锁定版本的依赖中复制，不改写许可。

## IronRDP 0.18.0

macOS 通过 `farport-rdp-core` 静态链接 [Devolutions/IronRDP](https://github.com/Devolutions/IronRDP)。依赖版本见 `rdp-core/Cargo.lock`，动态分辨率补丁及来源见 `rdp-core/vendor/README.md`。IronRDP 采用 MIT 或 Apache-2.0 双许可，以下为使用的 MIT 许可：

> Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:
>
> The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.
>
> THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

## OpenSSH

客户端调用 macOS 系统自带的 `ssh`，未将另一份 OpenSSH 二进制打包到应用中。

## Swift Argument Parser

- 来源：`https://github.com/apple/swift-argument-parser`。
- 许可证：Apache 2.0，附 Swift Runtime Library Exception，详见上游 `LICENSE.txt`。
- 由 SwiftTerm 的工具目标引入并记录在 `Package.resolved`，Farport 的应用目标不直接链接此组件。

## Haven

Haven 仅用作功能和交互参考，未复制或链接其源码。其许可证不作为本项目第三方代码许可证声明。

## 安卓版第三方组件（`android/`）

安卓版自有代码与主仓一致采用 MIT。以下组件各自保留其许可证，明细见 [`android/THIRD_PARTY.md`](android/THIRD_PARTY.md)。

- **Termux `terminal-emulator`**（`termux/termux-app`，提交 8629e63）：VT100/xterm 终端解析层，Apache-2.0；以 fork 形式置于 `android/third_party/termux-terminal/`，保留上游 LICENSE/NOTICE 与改动说明。
- **FreeRDP 3.34.2**：RDP 协议栈，Apache-2.0；交叉编译为 `libwaypoint-rdp.so` 随仓库提交（来源与 sha256 见 `android/third_party/freerdp/out/jniLibs/arm64-v8a/PROVENANCE.md`）。
- **OpenSSL 3.5.10**：FreeRDP 的 TLS 依赖，Apache-2.0；静态链入上述 .so。
- **Apache MINA sshd**：SSH/SFTP 实现，Apache-2.0，以 Gradle 依赖引入。
- **Haven（`sh.haven.app`）**：安卓版仅作功能与交互参考，未复制其源码，与 macOS 版同一原则。

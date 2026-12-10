---
description: "Android 应用在设备上运行完整的 DSH 主机与 Web 客户端，并提供原生的连接、文件、下载、权限和窗口行为。"
---

# DeepSeek Harness for Android

[English](README.md) | 中文

## 摘要

Android 应用是手机上的完整 DSH 体验。它自带主机：应用启动与电脑相同的 `dsh --profile web` 进程，监听本机回环端口，并在 WebView 中显示其 Web 客户端——与浏览器和桌面应用相同的 HTML、CSS、JavaScript、图标、菜单、下拉框和设置。整个过程不需要电脑、终端，也不需要在第二台设备上做任何配置。

外壳负责浏览器标签页无法提供的部分：启动并监管主机、首次启动时解包运行时、Android 返回导航、系统文件选择器、下载、摄像头与麦克风权限桥接、边到边窗口内边距，以及启动器图标。电脑上运行的主机仍可通过连接界面使用。

## 要求

- 64 位 ARM Android 设备（arm64-v8a），Android 8.0（API 26）或更高版本。
- 约 400 MB 可用存储空间：运行时在每个应用版本首次启动时解包一次。
- 从源码构建需要 JDK 21，以及 Android SDK Platform 35 和 Build-Tools 35.0.0。

## 构建

运行时资源是生成产物而非提交内容，因此首次构建前先生成它们：

```sh
cd apps/android
node scripts/assemble-runtime.mjs --abi arm64-v8a   # 需要 node、npm、patchelf、zip、ar、tar、xz
printf 'sdk.dir=/path/to/android-sdk\n' > local.properties
./gradlew :app:assembleDebug
```

`assemble-runtime.mjs` 会下载对应 ABI 的 Termux Node 运行时，安装已发布的 `@deepseek-ai/dsh` Web 配置依赖闭包，写入 Android 所需的两个替身，修补 ELF 的 `NEEDED` 条目与 `RUNPATH`，把可执行文件放入 `app/src/main/jniLibs/<abi>/`，并生成 `app/src/main/assets/runtime/node_modules.zip` 及其清单。结果缓存在 `apps/android/.runtime-cache/`，后续运行是增量的；加 `--force` 可完整重建。

调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`，可用 `adb install -r app/build/outputs/apk/debug/app-debug.apk` 安装。

运行检查：`./gradlew :app:testDebugUnitTest :app:lintDebug`。

`versionName` 取自仓库根目录的 `package.json`，因此应用报告的版本与 Web 和桌面应用一致。

## 主机在设备上如何运行

应用首次启动时把运行时解包到自己的私有文件目录，然后用内置的 Node 二进制执行打包的 `dsh` 入口：

- Node 二进制及其共享库是 Termux 的 arm64 构建，以 `lib/arm64-v8a/libnode.so` 及其依赖的形式存放。Android 只允许执行应用原生库目录中的文件，因此它们使用 `lib*.so` 命名。`patchelf` 把它们的 `NEEDED` 条目改写为 Android 使用的无版本名，并把 `RUNPATH` 设为 `$ORIGIN`。
- `bash` 从运行时的 `bin` 目录链接而来，主机派生的 shell 工具因此能通过 `PATH` 找到它；同理，`LD_LIBRARY_PATH` 指向原生库目录。
- 运行时附带两个 Android 替身。`flock` 把唯一的宿主进程报告为无竞争，而不是通过没有 Android 构建的原生插件读取 `/proc`。`node-addon-require-builtin` 改为 JavaScript 替身，Node 以 `--expose-internals` 运行，从而提供原生插件原本给出的模块加载器访问能力。
- 子进程设置了 `DSH_PERMISSION_MODE=danger-full-access`：它以本应用的用户身份运行在应用的私有目录中，文件效果沙箱在那里没有需要限制的对象，其原生插件也没有 Android 构建。
- `HOME` 和 `TMPDIR` 是应用私有目录，进程在应用私有的 `workspace` 目录中启动，客户端会把它作为工作区提供。

主机监听由系统分配的回环端口并打印 `dsh web: <url>`；应用加载该 URL（含令牌），因此本机主机无需登录步骤。应用进程结束时主机随之停止。

## 连接电脑上的主机

在启动或连接界面选择 **连接到电脑**。Web 服务器只绑定一个具体接口并拒绝通配地址，因此手机需要访问时请指定电脑的局域网地址：

```sh
pnpm dsh --profile web --host 192.168.1.10
```

输入该地址，或粘贴已登录设备上 **设置 → 远程连接** 中的登录链接。主机的登录页也接受令牌，并提供设备配对，由已登录的浏览器批准。最近的主机会保存在设备上；长按可移除。

应用接受 `dsh://open?url=<encoded>` 直接连接，以及 `dsh://connect?url=<encoded>` 打开已填好地址的连接界面。

## 原生行为

- `http` 与 `https` 链接的下载通过 Android 的 `DownloadManager` 并携带页面 Cookie；客户端自身保存动作产生的 blob 与 data URL 通过 `MediaStore` 写入 `Downloads/`。
- 文件输入打开系统文档选择器，支持多选。
- 页面的摄像头与麦克风请求只有在 Android 运行时权限获批后才会放行。
- 系统栏透明，页面内容按状态栏、导航栏、屏幕开孔和软键盘的内边距留白。
- 返回键依次走 Web 历史、退出错误、连接与启动界面，再次按下才退出应用。
- 启动器图标沿用桌面应用图标，采用自适应图标并提供主题图标所需的单色图层。

## 限制

回环源是纯 HTTP 源，因此 Web 客户端的摄像头、麦克风和异步剪贴板功能与任何浏览器在该源上的表现一致。需要这些功能时，请让电脑上的主机使用 HTTPS（`--tls-cert` 与 `--tls-key`），或在设备上安装部署的证书颁发机构。设备不信任的自签名证书会导致页面加载失败，错误界面会报告它。

内置运行时仅支持 arm64-v8a。终端面板的 `node-pty` 依赖没有 Android 预构建，因此应用内的交互式终端不可用；主机通过 `bash` 运行的工具不受影响。

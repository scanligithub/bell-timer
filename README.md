# 钟磬倒计时 (Bell Timer)

安卓倒计时应用：总时长数字输入（最长 5 小时），中途提示点为可增删的
剩余时间点（分:秒，最多 10 个），第 N 个提示点敲 N 下钟磬声
（单下 2 秒含淡入淡出、多下间隔 2 秒），到 0 长响 5 秒。
只有开始/停止重置，纯声音走媒体通道、音量可调，设置自动保存，
深色大数字 + 圆形进度环，熄屏靠前台服务 + 系统闹钟继续。

单文件 Kotlin 实现（`src/com/li/belltimer/Main.kt`），无 Gradle/AndroidX，
用 kotlinc + d8 + aapt2 直接打包。

## 本地构建

需要 JDK 17、Android SDK（platform android-34、build-tools 34.0.0）、
Kotlin 编译器。`build.sh` 是本地版（工具路径写死在本机 workspace）；
`ci/build-ci.sh` 是通用版（从环境变量取路径），CI 和其他 Linux 机器用它。

## GitHub Actions

每次推送自动：

1. 调度逻辑回归测试（`ci/test_schedule.py`，镜像 `AlarmScheduler`
   的闹钟编码与敲击时刻计算）
2. 编译打包 APK 并上传为 artifact，可在 Actions 页面下载
3. 安卓 13 模拟器冒烟测试（`ci/emulator-smoke.sh`）：安装、启动、
   熄屏 + 强制 Doze 后进程存活、无崩溃

边界：模拟器是原生安卓，没有努比亚 MyOS 的后台冻结策略。
Actions 能证明代码逻辑和原生安卓行为没问题；真机熄屏无声问题
仍靠真机测试 + 应用内诊断日志定位。

### 签名

为保证 CI 构建的 APK 能覆盖安装到手机上（不丢设置），签名必须与
手机上现有版本一致。把项目 `debug.keystore` 的 base64 存为仓库
secret `DEBUG_KEYSTORE_BASE64`（Settings → Secrets and variables →
Actions）。未设置时构建仍成功，但用临时密钥签名，APK 需卸载重装。

## 熄屏可靠性设计

- 每一声铃单独注册精确闹钟（`setExactAndAllowWhileIdle`）
- 最近一个事件另注册系统闹钟（`setAlarmClock`）双保险，重复触发去重
- 闹钟接收器同步响铃，不依赖后台启动服务
- 运行状态持久化，进程被杀后可恢复
- 界面底部诊断日志记录注册/触发/响铃全过程

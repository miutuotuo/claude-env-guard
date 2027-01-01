# Claude Env Guard

启动 Claude 前检查手机环境的小工具：系统时区（目标 America/Los_Angeles）、出口 IP 位置、VPN 状态、系统语言。有问题弹窗警告，检查通过后一键启动 Claude App。

注：普通 Android 应用无权直接改系统时区（SET_TIME_ZONE 不开放给第三方），所以时区不对时应用会引导打开系统日期设置手动改，改完切回来自动复查。

构建：GitHub Actions 自动编译 debug APK，产物在 Actions 的 artifact 里。

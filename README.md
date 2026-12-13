# PhotoShow 电子相册 APP

专为**老旧闲置安卓平板（Android 7.0+，API 24+）24 小时挂墙/桌面摆台**打造的原生电子相册应用，支持家庭 NAS、国内主流云盘及本地相册的照片与视频沉浸式混播。

## 核心特性

- **多协议数据源接入**
  - **家庭 NAS / 局域网**：`SMB2/SMB3`（群晖、飞牛 fnOS、威联通、极空间、绿联等，支持大视频随机偏移流式播放）、`WebDAV`、`MT Photos`、`Immich`、`群晖 Synology Photos`。
  - **国内主流云盘**：
    - **中国移动云盘 (139)**：支持 `Authorization` 令牌直连与自动续期。
    - **天翼云盘 (189)**：支持网页 Cookie 直连（免验证码推荐）与账号密码 RSA 自动登录。
    - **阿里云盘 / 百度网盘 / 115 网盘**：内置官方开放平台 OpenAPI 直连器。
    - **Alist / OpenList 一键预设**：通过家庭 NAS 部署的 Alist WebDAV 聚合挂载夸克、移动、天翼等全部网盘。
  - **平板本地 / SD 卡**：离线直读本机或 TF 卡相册目录。
- **老旧平板专项优化**
  - **防 OOM 内存控制**：按平板屏幕物理分辨率降采样解码（`lowRam` 内存比例自动收缩，250MB 磁盘缓存）。
  - **跨版本毛玻璃与竖图双拼**：自研 `128px` 微缩图 CPU `StackBlurTransformation`，在 Android 7.0+ 全版本实现柔光背景填充，并支持连续两张竖图自动左右双拼展示。
  - **零落地视频混播**：基于 `Media3 ExoPlayer` 自定义流式 `DataSource`，无需下载整部视频即可播放，Android 7.0~8.1 自动使用 `TextureView` 防止切换黑屏。
  - **Android 7.0 现代 HTTPS 兼容**：内置 Let's Encrypt `ISRG Root X1` 根证书与单数据源“允许局域网自签名证书”开关。
- **桌面挂件与无人值守**
  - 时钟、中国农历、Open-Meteo 免 Key 实时城市天气、前 256KB 流式 EXIF 拍摄时间与地点反查（支持离线坐标缓存）。
  - 夜间定时休眠/唤醒（支持跨零点时段，提供「释放常亮真息屏 + 定时唤醒」和「极暗背光纯黑遮罩」双模式）、防烧屏挂件微位移、开机自启与原生安卓系统屏保（`Daydream`）。

## 云盘与自建相册配置小贴士

- **MT Photos 自建相册（默认端口 `8063`）**：
  - **三种鉴权模式**：推荐在 MT Photos 管理后台生成 **API Key** 长期挂机；也支持**账号密码**（自动申请 365 天长效会话，支持两步验证 OTP），或直接粘贴**公开分享链接**（单相册分享、分享主页多相册与文件链接均可，长辈端无需保存主账号密码）。
  - **六大筛选维度**：支持勾选**我的相册 / 收藏夹**、**文件夹视图**（递归 NAS 目录）、**人物相册**、**地点相册**（按城市/国家并自动同步位置信息）、**按月时间线**与**分享内容**。
  - **原图原画优先**：照片默认拉取 `type=ori` 原图、视频优先直连原画串流；当运行于 Android 7.0–8.1（API < 28）老旧平板且遇到 HEIC 或相机 RAW 时，自动透明回退转码流防止黑屏。
- **中国移动云盘 (139)**：电脑浏览器登录 `https://yun.139.com/`，按 F12 打开开发者工具 -> 网络（Network），任意点击一个目录后找到 `/file/list` 请求，复制请求头中的 `Authorization`（含或不含 `Basic ` 前缀均可）粘贴到 APP 即可。
- **天翼云盘 (189)**：可在 APP 中直接填写天翼账号密码；如账号开启登录验证或遇到图形验证码，建议在电脑浏览器登录 `https://cloud.189.cn/` 后在 F12 请求头复制整段 `Cookie`（包含 `COOKIE_LOGIN_USER=...`）粘贴使用，长期稳定免验证。

## 编译构建

需要 JDK 17+ 与 Android SDK (API 35)：

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug assembleRelease
```

输出安装包位于：
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

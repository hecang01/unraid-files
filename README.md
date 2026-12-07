# Unraid Files

一个极小体积的 Android 客户端（原名 Unraid 快传），解决两件事：

1. **浏览 Unraid 上的文件** —— 通过 Alist 暴露的 WebDAV，走你自己的 HTTPS 域名；
2. **微信/QQ/浏览器一键转发入库** —— 在任意 App 里「分享 → Unraid 快传」，文件直传到你指定的固定目录，全程无二次确认。

编译目标：`compileSdk = 37` / `targetSdk = 37`（Android 17），`minSdk = 26`（Android 8.0）。

---

## 一、为什么是 WebDAV

| 方案 | 可行性 | 结论 |
|---|---|---|
| Unraid WebGUI | 只有网页界面，无文件 API | 不可用 |
| Unraid GraphQL API | 面向阵列/容器/VM 管理，无文件读写 | 不可用 |
| SMB | 公网暴露 445 风险高，且 Android 端库笨重 | 不推荐 |
| **Alist WebDAV** | 你已部署 Alist 并用于 HA 备份，`/dav` 开箱可用 | **采用** |

App 只实现 6 个 WebDAV 动词（PROPFIND / MKCOL / PUT / GET / DELETE / MOVE），约 250 行，无第三方 WebDAV 库依赖，避免版本漂移。

---

## 二、Unraid 侧准备

### 1. Alist 里挂载本机目录

Alist 后台 → 存储 → 添加 → **本地存储**：

- 挂载路径：`/unraid`
- 根文件夹路径：`/mnt/user`
- WebDAV 策略：**本机代理**（读写均正常）

这样 App 的「远程根目录」填 `unraid`，就能看到 `/mnt/user` 下的所有共享目录（appdata、domains、你的下载目录等）。

### 2. 反向代理必须放开上传体积

这一步不做，微信发来的视频/压缩包会在 90% 处失败：

**Nginx Proxy Manager** → 你的 Proxy Host → Advanced：

```nginx
client_max_body_size 0;
proxy_request_buffering off;
proxy_read_timeout 3600s;
proxy_send_timeout 3600s;
```

若走 Cloudflare 橙云，单文件上限 100MB，大文件请关闭橙云（灰云直连）或改用非 CF 链路。

### 3. 确认 WebDAV 可用

浏览器或 curl 验证（返回 207 即正常）：

```bash
curl -u 用户名:密码 -X PROPFIND -H "Depth: 1" https://你的域名/dav/unraid/
```

---

## 三、App 内配置

首次打开 → 右上角「设置」：

| 字段 | 填写示例 | 说明 |
|---|---|---|
| 服务器地址 | `https://alist.你的域名/dav` | 必须带 `/dav`，末尾斜杠可省略 |
| 用户名 / 密码 | Alist 账号 | Basic 认证 |
| 远程根目录 | `unraid` | 对应上一步 Alist 的挂载路径，留空即 WebDAV 根 |
| 转发文件存放目录 | `wechat-in` | 相对上面的根目录；不存在会自动逐级创建 |
| 允许自签名证书 | 关闭 | 仅证书自签时开启 |

点「测试连接」，看到「连接成功，目录内 N 项」即可。

### 修改默认转发保存目录（三种方式）

1. **可视化选择（推荐）**：设置 → 「默认转发保存目录」→ 点「浏览远程目录选择…」，在弹出的目录树里逐级点选，点「保存到此目录」回填，再点页面底部「保存」。
2. **手动输入**：直接在输入框里写相对路径，如 `wechat-in/2026`，不存在会自动逐级创建。
3. **在当前浏览位置设定**：在文件列表里进到目标文件夹，右上角菜单 → 「设为默认转发目录」，即时生效，无需再进设置。

留空表示直接把文件传到「远程根目录」本身。

---

## 四、两种用法

**浏览**：进入 App 即列出目录；点文件夹进入，点文件下载到 `下载/UnraidFiles/` 并可直接打开；长按可下载 / 重命名 / 删除；右上角新建文件夹；右下角按钮把手机文件上传到当前目录。

**转发**：微信里长按文件 → 分享 → 选「Unraid Files」。文件先落到 App 缓存，再由前台服务上传，通知栏显示 `2/5 文件名 67%`，完成后通知「成功 N 个，失败 M 个」并给出目标目录。同名文件不覆盖，自动追加 `_MMdd_HHmmss` 后缀。目标目录由「默认转发保存目录」决定，可随时按上一节三种方式修改。

---

## 五、编译

### 已构建产物

`unraid-files-1.2.0.apk`，直接侧载安装（需允许「安装未知来源应用」）。

### 变更记录

- **1.2.0**：启动图标改为黑底 + 橙色竖条波浪（9 根胶囊竖条，双峰对称，收敛在 66dp 安全区内，支持单色主题图标）。
- **1.1.1**：修复 WebDAV 响应解析——元素前缀（`<D:response>`）未剥离导致「连接成功但 0 项」；修复 `stat()` 复用「跳过自身」逻辑导致同名检测失效（会静默覆盖文件）；新增解析层 JVM 单元测试。
- **1.1.0**：应用更名 Unraid Files；「默认转发保存目录」支持目录树可视化选择与「当前位置一键设定」。
- **1.0.0**：首版。

### 本地重新编译

```bash
# 需要 JDK 17 与 Android SDK Platform 37
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:assembleRelease
```

### 免本地环境

推到 GitHub，`.github/workflows/build.yml` 会自动装 SDK 37 并产出 APK artifact。

---

## 六、排错

| 现象 | 原因 | 处理 |
|---|---|---|
| 「认证失败」 | Alist 账号密码错，或该用户对路径无权限 | 用 Alist 后台确认权限，或改用 admin |
| 「路径不存在」 | 远程根目录名与 Alist 挂载路径不一致 | 去 Alist 存储列表核对 |
| 上传 413 | 反代 `client_max_body_size` 太小 | 见第二节第 2 步 |
| 上传卡在末尾 | 反代缓冲/超时 | 加 `proxy_request_buffering off` 与长超时 |
| 目录列表为空但 Web 端有文件 | Alist 存储的「WebDAV 策略」为「重定向」 | 改为「本机代理」 |
| 证书校验失败 | 自签名证书 | 设置里开启「允许自签名证书」 |

---

## 七、设计取舍

- **先落盘再上传**：share intent 的 URI 读权限随接收 Activity 结束而失效，后台直接流式上传会偶发 `SecurityException`；落盘换取稳定性与可重试性。
- **前台服务而非 WorkManager**：分享链路要求「立刻开始 + 可见进度」，WorkManager 的调度延迟与配额不可控。
- **密码用 EncryptedSharedPreferences**：Keystore 派生密钥加密；若设备 Keystore 异常则退化为普通存储并在设置页可感知。
- **未引入 dav4jvm / sardine**：Alist 只需标准动词，自实现可省 ~1MB 依赖并规避 API 漂移。

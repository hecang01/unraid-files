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

**浏览**：**打开 App 直接落在「默认转发保存目录」**。工具栏从左到右是「根目录」「默认转发目录」「刷新」三个按钮，用来在两处之间快速跳转。右下角上下两个按钮分别对应「新建文件夹」与「上传文件到当前目录」。点文件夹进入，点文件下载到 `下载/UnraidFiles/` 并可直接打开。

**长按任意条目进入多选**：再点其他条目可增减选择，工具栏切换为「转发 / 删除 / 下载」+ 溢出菜单里的「重命名（单选可用）」「全选」，标题显示「已选 N 项」，左上角 × 或返回键退出多选。批量转发走系统分享面板，微信、QQ、飞书等可直接选中多张图片或文件。

单文件仍可直接点按下载；长按进入多选后点「转发」即等同于之前的单文件转发。

**转发**：微信里长按文件 → 分享 → 选「Unraid Files」。文件先落到 App 缓存，再由前台服务上传，通知栏显示 `2/5 文件名 67%`，完成后通知「成功 N 个，失败 M 个」并给出目标目录。同名文件不覆盖，自动追加 `_MMdd_HHmmss` 后缀。目标目录由「默认转发保存目录」决定，可随时按上一节三种方式修改。

---

## 五、编译

### 已构建产物

`unraid-files-1.2.0.apk`，直接侧载安装（需允许「安装未知来源应用」）。

### CI

每次 push 到 `main` 由 GitHub Actions 在干净环境构建：JDK 17 → Android SDK → 单元测试 → `assembleRelease` → 上传产物 `unraid-files-apk`。
注意 runner 镜像里 `ANDROID_SDK_ROOT` 存在但 `sdkmanager` 不一定在 PATH（报 `command not found`、exit 127），workflow 按「绝对路径探测 → 现场装 cmdline-tools → AGP 自动下载」三级兜底，勿再依赖 `setup-android`。

### 发版流程

1. 改 `app/build.gradle.kts` 的 `appVersionName` 与 `versionCode`（后者必须递增，否则无法覆盖安装）
2. 提交后打 tag：`git tag -a v1.4.7 -m "..." && git push origin v1.4.7`
3. GitHub Actions 自动构建，并用内置 `GITHUB_TOKEN`（`permissions: contents: write`）创建 Release，附上 `unraid-files-<版本>.apk`；产物文件名由 `appVersionName` 自动决定，不用手改 workflow

### 变更记录

- **1.4.6**：界面按「直角紧凑」重做（行高 56dp、图标 20dp、字号 14/11sp、单线分隔、工具栏 16/11sp）；右下角两个按钮统一为 **44dp 同款同尺寸**（橙底白图标、方角、无阴影）；「默认转发目录」图标改为**图钉**；主题铺满 M3 语义色（品牌橙 #F15A24）并补齐整套暗色配色，修复未定义角色落回基线紫造成的「蓝图标灰底 / 深紫图标紫底」。
- **1.4.5**：修复左上角返回无响应、点「根目录」闪退——改为自行驱动 Toolbar（图标 + 点击 + 菜单），不再依赖 ActionBar 的 home 分发与 `invalidateOptionsMenu`；图标统一为同一套 Material 实心风格与单一着色规则；设置新增「关于」显示版本号与仓库地址；「上传日志」升级为「运行日志」，同时收录崩溃堆栈。
- **1.4.4**：WAF 侧放行后回退 1.4.3 的兼容逻辑——上传恢复发送扩展名对应的真实 Content-Type，不再伪装表单类型。
- **1.4.3**：修复前置 WAF 导致的上传 403——Coraza/CRS 规则 920420 只放行表单类型请求体，WebDAV PUT 带 `application/octet-stream`、无 Content-Type 或具体文件 MIME 都会被拦。App 首次遇到 403 自动改用表单类型重试并记住结论，后续上传直接走兼容模式。
- **1.4.2**：HTML 错误页只提取标题并给出存储侧提示；上传按扩展名带 Content-Type。
- **1.4.1**：分享上传失败不再「静默」——上传结束无论成败都弹 Toast 兜底（通知权限被拒时也能看到），失败原因带上服务端返回的错误正文；设置页新增「测试写入权限」（真实建目录 + PUT 探针 + 删除）与「上传日志」查看，用于定位「提示已开始上传但没有文件」这类问题。
- **1.4.0**：文件与文件夹支持多选（长按进入），提供批量转发 / 删除 / 下载与全选；右下角两个按钮改为直角方框并去掉阴影。
- **1.3.0**：新建文件夹改为右下角上传按钮上方的独立小按钮；工具栏新增「根目录」「默认转发目录」两个跳转按钮（刷新左侧）；启动默认进入默认转发目录；长按文件新增「转发到…」，可发往微信 / QQ / 飞书等任意注册了分享接收的应用。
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
| 提示「已开始上传」但目录里没有文件 | 读取权限正常≠写入权限正常；Alist 存储被设为只读，或账号对该目录无上传权限 | 设置页点「测试写入权限」，失败会直接显示 HTTP 错误；再点「上传日志」看完整链路 |
| 上传返回 403，且响应是 HTML 错误页 | 前置 WAF（如 Lucky + Coraza / OWASP CRS 920420）拦截非表单类型的请求体。判断方法：`curl -X PUT -H "Content-Type: application/octet-stream" --data x https://域名/dav/` 得 403，而 `-H "Content-Type: application/x-www-form-urlencoded"` 得 401 | 在 WAF 里对 `/dav` 放行：`SecRule REQUEST_URI "@beginsWith /dav/" "id:9000101,phase:1,pass,nolog,ctl:ruleRemoveById=920420"`，再加一条 `ctl:requestBodyAccess=Off` 避免二进制内容被 SQLi 规则误报。App 不伪装 Content-Type，必须服务端放行 |
| 界面操作闪退 | 已修复于 1.4.5（工具栏 home 分发与菜单重建） | 若仍出现：设置 →「运行日志」最上方的「崩溃」段即完整堆栈 |
| 上传卡在末尾 | 反代缓冲/超时 | 加 `proxy_request_buffering off` 与长超时 |
| 目录列表为空但 Web 端有文件 | Alist 存储的「WebDAV 策略」为「重定向」 | 改为「本机代理」 |
| 证书校验失败 | 自签名证书 | 设置里开启「允许自签名证书」 |

---

## 七、设计取舍

- **先落盘再上传**：share intent 的 URI 读权限随接收 Activity 结束而失效，后台直接流式上传会偶发 `SecurityException`；落盘换取稳定性与可重试性。
- **前台服务而非 WorkManager**：分享链路要求「立刻开始 + 可见进度」，WorkManager 的调度延迟与配额不可控。
- **密码用 EncryptedSharedPreferences**：Keystore 派生密钥加密；若设备 Keystore 异常则退化为普通存储并在设置页可感知。
- **未引入 dav4jvm / sardine**：Alist 只需标准动词，自实现可省 ~1MB 依赖并规避 API 漂移。

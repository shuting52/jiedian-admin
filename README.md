# 节点管理

管理 CFNext 节点（shuting-2ov.pages.dev）的使用时效：查看状态与倒计时、
时效档位（5分钟体验卡 / 1小时 / 1天 / 1个月 / 1个季度 / 1年 / 5年 / 永久，
从现在起算，点选后确认到期时刻）、立即失效、自定义到期时间
（日期选择器，或直接输入时长：0.1=1分钟、0.5=5分钟、纯数字按分钟，
也支持 5分钟/2小时/7天/1个月/半年/一年/1季度，实时预览到期时刻）、
自定义到期公告（标题+内容，到期后更新订阅在 VPN 软件节点列表显示，
留空用默认文案）、打开控制台、复制订阅链接。

原生 Kotlin 单 Activity，包名 `top.jiedian.admin`，debug 签名可直接安装，
可覆盖升级（已保存的管理密钥不丢）。
管理密钥在 App 内填写，只保存在本机，不写进代码。

时效由 Cloudflare Pages 上的动态到期包装（KV 存储到期时间）执行，
本 App 通过管理 API 读写。到期后订阅与节点连接停用，管理面板仍可登录。

## 应用内更新与统一签名（v0.3.0 起）

- 固定 release 签名（v1+v2+v3 全开），所有版本同一证书，可直接覆盖安装。
  keystore 只存本地 `signing/`（不进仓库）与 GitHub Actions Secrets
  （`SIGNING_KEYSTORE_BASE64` / `SIGNING_STORE_PASSWORD` / `SIGNING_KEY_ALIAS` /
  `SIGNING_KEY_PASSWORD`），工作流构建时解码使用；Secret 缺失时构建直接失败，
  不会产出 debug 签名包。
- v0.1.0/v0.2.0 是每次构建新生成的 debug 签名（两版证书不一致），
  升 v0.3.0 需先卸载旧版再装，管理密钥重填一次；之后走应用内更新。
- App 启动自动检查
  `https://github.com/shuting52/jiedian-admin/releases/latest/download/version.json`，
  发现新版弹窗显示更新内容，应用内下载（进度条）→ 校验大小与 SHA-256 →
  直接调系统安装器替换安装，不跳浏览器。设置区也有「检查更新」按钮。

## 发版流程（每次照做，否则旧版检测不到更新）

1. 改 `app/build.gradle.kts` 的 versionCode（+1）/ versionName。
2. 改 `.github/workflows/build-apk.yml` 顶部 env 的
   RELEASE_TAG / VERSION_CODE / VERSION_NAME，与上一步一致。
3. 写 `release-notes.txt`（就是 App 更新弹窗里显示的更新内容）。
4. 推送到 main，Actions 自动构建、验签（v1/v2/v3 必须全 true）、
   生成 version.json 并发布 Release（APK + version.json 两个附件缺一不可）。

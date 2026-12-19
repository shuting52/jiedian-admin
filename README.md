# 节点管理

管理 CFNext 节点（shuting-2ov.pages.dev）的使用时效：查看状态与倒计时、
解开时效（永久）、立即失效、续期 +7/+30/+90 天、自定义到期时间、
打开控制台、复制订阅链接。

原生 Kotlin 单 Activity，包名 `top.jiedian.admin`，debug 签名可直接安装。
管理密钥在 App 内填写，只保存在本机，不写进代码。

时效由 Cloudflare Pages 上的动态到期包装（KV 存储到期时间）执行，
本 App 通过管理 API 读写。到期后订阅与节点连接停用，管理面板仍可登录。

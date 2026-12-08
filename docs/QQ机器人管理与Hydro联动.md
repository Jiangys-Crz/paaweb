# QQ 机器人管理与 Hydro 联动

官网后台入口为 `/admin/qq-bot`。账号状态正常的 `super_admin` / `supper_admin` 可配置机器人、查看连接状态和管理定时任务。

## 更新官网与连接机器人

1. 新安装使用 `SQL/schema.sql`。从上一开源版本升级时，执行 `SQL/migration_qq_bot_official.sql`，将投递记录的群标识字段扩展到官方 OpenID 的长度。启用群管理页面还需要执行 `SQL/migration_qq_bot_identities.sql`、`SQL/migration_qq_bot_governance.sql` 和 `SQL/migration_qq_bot_audit_sender.sql`。
2. 更新官网前后端。一个后端实例负责同一 AppID 的 WebSocket 会话。后端通过 HTTPS 出站访问 `api.bot.qq.com` 并连接腾讯返回的官方 WSS 网关。
3. 在 QQ 开放平台进入机器人「开发基础设置 → 事件订阅与回调地址」，选择「WebSocket」。在机器人服务范围打开需要使用的 QQ 群和单聊场景，并将机器人添加到测试群。启用了服务器 IP 白名单时，填官网后端访问腾讯时使用的公网出口 IPv4。 [QQ 官方接入指南](https://bot.q.qq.com/wiki/)
4. 在官网 `/admin/qq-bot` 填写该机器人的 AppID 和 AppSecret，启用并保存。状态显示「已连接」后，在目标群发送 `@机器人 /help`，也可私聊发送 `/help`。AppSecret 由超级管理员录入，后台接口只展示配置状态。用同一 AppID 更新其他设置时，可以将 AppSecret 留空。
5. 群成员发送 `@机器人 /help` 后，到官网后台「已识别的群 OpenID」复制群标识，用于配置查询群、推送群及定时任务。查询群留空时，已添加机器人的群均可查询；推送群留空时暂停分类推送。旧配置会以停用状态载入。首次连接可保留原查询群号，官网仍会识别测试群的 OpenID，待替换旧群号后允许该群查询。原定时任务可在列表中更换目标和首次时间后重新启用。
6. 按录入清单配置 QQ 客户端的指令菜单。 [官方后台命令配置](QQ机器人官方后台命令配置.md)

官网使用 AppID 和 AppSecret 自动获取和刷新 Access Token，订阅群消息与单聊事件。群聊仅在 @ 机器人并发送斜杠指令时回复，单独发送 `/help` 保持静默。使用已有 Hydro 只读接口时，官网后台沿用原 Hydro 地址和 API-key。首次开通 Hydro 查询时，从本仓库部署完整的 `hydro-api/rating-system/` 目录，在 Hydro 启用 `botApiEnabled`，设置至少 32 位的随机 `botApiKey`，再到官网后台填写 `https://oj.example.com` 和相同的 API-key。 [QQ 官方鉴权](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/access-token.html) · [QQ 官方 WebSocket](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/interface-framework/event-emit.html#websocket方式) · [Hydro 插件部署源说明](../hydro-api/README.md)

## 群聊和私聊指令

发送 `/help` 可查看全部十一条指令及其简要说明。群聊文本以 `@机器人 /help` 为例，单聊直接发送 `/help`。机器人对斜杠指令解析指令名和参数，未知指令会提示 `/help`。查询结果使用相应会话及原始消息 ID 被动回复。队列会串行处理请求，并限制短时间内的重复发送。 [QQ 群消息事件](https://bot.q.qq.com/wiki/develop/api-v2/autogen/event/group_at_message_create.html) · [QQ 单聊消息事件](https://bot.q.qq.com/wiki/develop/api-v2/autogen/event/c2c_message_create.html)

三条资料卡指令都使用官网注册账号，账号大小写须与注册时一致。指令名支持大小写混用。

- `/Rating alice` 从官网外榜积分记录读取当前积分、历史最高分和计分场次，与官网 Rating 排行榜同源。打星选手计入官网赛事积分。还没有计分记录的账号显示 Unrated。此指令可在 Hydro 离线时使用。
- `/OJRating alice` 使用官网账号绑定的邮箱，在本站 Hydro OJ 的 system 域匹配用户。卡片展示 OJ 的当前和最高积分、计分场次、解题总数及难度分布。OJ 用户尚未创建时，通过官网账号在本站 Hydro OJ 登录一次，再重试此指令。
- `/tracker alice` 按 Codeforces、AtCoder、牛客、洛谷、学校 OJ 的顺序展示各平台的去重解题数、总数和占比。

三种卡片都使用官网头像和站点 Logo，两张 Rating 卡的积分数字、等级标签和头像边框使用对应等级的颜色。

`/news`、`/notice` 和 `/publicity` 按发布时间从新到旧展示最近五条。`/training` 和 `/offline` 沿用官网的报名阶段顺序，正在报名的项目优先，同一阶段内按报名开始时间从新到旧排列。`/online` 将符合查询条件的本站 Hydro OJ 和第三方比赛按开赛时间从早到晚排列，最多展示 30 场。`/board` 取官网默认赛季公开榜单的前五项。

这七条列表指令每次回复一页。机器人将单条正文限制为 1500 个 UTF-8 字节，标题、换行、链接和翻页提示都计入上限。超过一页时，机器人在条目之间分页，页尾给出下一页的完整指令，如 `/online 2`。定时任务的长文本也会在发送前分段。腾讯的群聊和单聊接口列出了消息过长的错误码，未公布统一的正文字节上限。 [QQ 官方群聊接口](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_groups_group_openid_messages.post.html) · [QQ 官方单聊接口](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_users_user_openid_messages.post.html)

第三方比赛数据沿用 CP Tracker 抓取链，增加 CF 时长、AtCoder 时长、牛客结束时间与可取得的报名范围。平台没有公开提供的数据会明确标为“平台未提供”，不会编造报名时间。已有比赛需要在下一次抓取后补齐新增字段。

## 推送与定时消息

| 分类 | 触发时间 | 群内消息内容 |
| --- | --- | --- |
| 线下赛 | 官网赛事报名开始前 1 天 | 比赛名称、比赛类型、报名时间、比赛时间、报名上限和报名链接 |
| 培训 | 培训报名开始前 1 天 | 培训名称、讲师、报名时间、培训时间和报名链接 |
| 本站 Hydro OJ 线上赛 | System 域比赛开始前 24 小时、3 小时各一次 | 比赛名称、比赛时间、报名链接和开始倒计时 |
| 外榜 | 比赛开始前 10 分钟 | `榜单名称 - 外榜链接：https://…` |

这四类提醒发送到后台已启用的推送群，并使用 QQ 官方的 @全体成员能力。机器人须为该群管理员，腾讯给每个群每天一次 @全体成员的额度。当日后续提醒以普通群消息发送。指令回复和自定义定时任务沿用各自的发送方式。按事件、时间和群持久化去重，到期提醒在 30 分钟内补发。群主动消息及链接还受 QQ 开放平台权限限制。[QQ 官方 @全体成员规则](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/trans/text-chain.html) · [QQ 官方群聊消息接口](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_groups_group_openid_messages.post.html)

定时任务支持一次、每天、每周、每隔 N 分钟。首次时间和循环均为北京时间 `Asia/Shanghai`。循环以上一次计划时间为基准，长时间停机恢复后发送一次并跳至下一次未来时间，避免积压群发。任务可编辑、删除、启停；修订版本会隔离原来的排队消息，发送前再次核验任务状态。

任务文本最多 5000 字，每条最多 5 张图片。图片须使用本站或 `QQ_BOT_IMAGE_HOSTS` 允许的公开 HTTPS 图片链接，可含查询参数。后端逐张下载，限制单图 10 秒、5 MiB，校验后重新编码为 PNG，通过官方富媒体接口上传并发送。 [QQ 官方富媒体说明](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/rich-media.html)

定时任务把文本和图片拆成多条消息，记录已送达的部分，重试从未确认的一条继续。如果腾讯已接收消息、后端在保存进度前中断，该条消息可能重复。后台连接状态和任务的最近错误显示接口返回的可排查信息。

## 群管理

在部署配置中将 `QQ_BOT_ASSOCIATION_SIGNATURE` 设为本组织的署名，重新创建后端容器后生效。机器人据此识别署名通知和被拆为多条的组织名称。

在后台「群管理策略」按群分别开启「入群审批」和「推广消息撤回」。新群默认关闭两项。群名从 QQ 官方接口同步。与机器人直接交互时，QQ 返回的昵称和本群名片会随 OpenID 展示，管理员也可添加备注。群能力显示 QQ 最近一次查询到的角色、收信范围及查询时间。

入群审批使用该群填写的通过或拒绝条件，以及腾讯随本次申请返回的验证消息或问题与回答。存在风险提示、证据不足或无法确定时，申请保留给群管理员。AI 使用官网身份审核所配置的模型、接口和密钥。[QQ 入群申请列表](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_groups_group_openid_join_request_list.get.html)

开启撤回后，该群普通成员新发的文字和图片都可送交 AI 审核。无需出现特定关键词、群号、链接或联系方式。同一成员在同一群 90 秒内的最多 6 条消息可一起送审，便于理解分条发布的广告和前后的讨论。未 @ 机器人的消息也可进入审核，只有表情符号时跳过。

原生群名片可以作为入群去向。同一人随后发送“欢迎加入”，审核时会关联名片和邀请语。单发名片、旁人打招呼，或名片目标无法与该群的放行名单核对时，保留消息。群内回复只取能明确归属发送者的新写部分。空格、括号和短横线分隔的数字可作为一个候选编号，超过群号长度的整串数字不会被截取当作群号。[腾讯官方群消息与卡片字段](https://bot.q.qq.com/wiki/develop/api-v2/autogen/event/group_message_create.html)

系统可从正文、分享卡片和腾讯提供的语音转写取得线索。单发图片也可送审。服务器将可读取的图片内容发给模型，附件缺失或内容截断时保留原消息。图片下载凭据和普通聊天内容均不写入审核记录。后台服务日志按分钟输出累计计数，`aiRequests` 计入审核调用与重试，`skippedNoReviewableContent` 和 `skippedProtected` 分别记录因缺少可审核内容、因消息受保护而跳过的消息数。

AI 结合上下文判断发送者是否在群里主动推广。以下是可以撤回的消息示例。

- 推广外部社群并邀请成员加入。邀请语、群名和群号可以出现在同一条消息，也可以拆开发送。
- 为家教、兼职或其他岗位发布招聘广告。例如，招募上门英语家教并安排试课，或发布面向群友的兼职招工启事。
- 推销商品或服务、招生或揽客。例如，向群友推销收费课程。

普通作业讨论、求职咨询、公益答疑、日常联络及协会活动通知会保留。普通成员自称“已经向管理员报备”不构成放行依据。

只有 AI 的置信度至少为 0.95，且明确选中了应撤回的原消息，机器人才执行撤回。通用推广审核还会逐条核对 AI 引用的原文或附图。活动场地报备等普通通知继续保留。群主、管理员、角色未知者、转发引用、明确的组织署名和放行群受保护。活动编号、个人联系方式、举报及玩梗等上下文用于防止误撤。证据不足、图片无从辨认或审核服务不可用时保留原消息。AI 能指出疑似推广的原消息时，管理员可在处理记录中查看待人工核对的项目。[QQ 群内机器人状态](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_groups_group_openid_bot_state.get.html)

广告处理记录保存群成员 OpenID 和腾讯在该条消息返回的 QQ 昵称、群名片。历史记录缺少昵称或群名片时，后台对匹配到的官方目录字段标注“历史资料”。群名片只在原群内匹配。腾讯普通群消息接口未提供发送者的数字 QQ 号。[QQ 官方群消息字段](https://bot.q.qq.com/wiki/develop/api-v2/autogen/event/group_message_create.html)

## 接口与验证

官网管理接口均要求有效超级管理员会话：

```text
GET/PUT     /admin/qq-bot/config
GET         /admin/qq-bot/status
PUT         /admin/qq-bot/identities/{kind}/{openId}
GET         /admin/qq-bot/governance
PUT         /admin/qq-bot/governance/{groupId}
POST        /admin/qq-bot/reconnect
GET/POST    /admin/qq-bot/tasks
PUT/DELETE  /admin/qq-bot/tasks/{id}
```

Hydro 插件只读接口仅接受 `X-API-Key` 请求头，不接受 query 中的 Key，也不能通过管理员登录会话绕过：

```text
GET /rating-system/bot/contests
GET /rating-system/bot/profile?email=URL_ENCODED_EMAIL
```

接口采用共享限流、固定域选择、严格参数校验和私有字段投影。官网调用限制完整响应 10 秒、2 MiB，并禁止重定向。具体返回字段参见 [Rating 插件 README](../hydro-api/rating-system/README.md)。

运行 `bash scripts/test-qq-bot.sh` 可执行官网的指令、权限、消息队列、图片与临时 PostgreSQL 持久化测试；脚本只创建隔离临时数据库，退出时清理，不访问现有数据或发送真实 QQ 消息。前端另有 `npm run test:qq-bot-security`，Hydro 回归使用 `node -r @hydrooj/register --test plugins/rating-system/tests/*.spec.ts`。

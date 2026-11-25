# 学生证书信息查询 API

## 1. 概述

本接口供已接入的第三方应用按 **学校（大学）+ 学号** 查询一名学生的全部证书信息，并返回可直接在浏览器中查看、下载的证书文件链接。

接口覆盖两类数据：

| `source` | 数据来源 | 说明 |
| --- | --- | --- |
| `issued` | 官方签发的电子证书 | 由管理后台“证书发放”签发，包含证书编号、竞赛级别、竞赛名称、获奖等级、获奖日期、队伍/个人、证书 PDF |
| `verified` | 审核通过的自主认证奖项 | 学生在证书中心提交、管理员审核通过的获奖材料，包含竞赛类别、第一指导老师、备注、证书图片 |

查询结果默认同时返回两类数据，可用 `source` 参数筛选。

- **基础请求地址（Base URL）**：`https://example.com/api`
- **数据格式**：请求参数使用 URL Query；响应使用 `application/json`
- **认证方式**：请求头 `X-API-Key`
- **权限**：API Key 必须启用，并授予 **证书信息读取**（`certificate_read`）权限
- **缓存**：所有查询响应均为 `Cache-Control: no-store`，请勿在第三方侧长期缓存或公开转发

> 学校指“大学/学校名称”（例如 `示例大学`），不是学院名称（例如 `计算机学院`）。学院、专业、行政班级由系统根据学生实名资料自动带出。

---

## 2. 权限配置

### 2.1 执行数据库迁移

已有数据库在发布后端前执行：

```bash
docker compose cp SQL/migration_external_certificate_api.sql db:/tmp/migration_external_certificate_api.sql
docker compose exec -T db sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' \
  -f /tmp/migration_external_certificate_api.sql
```

脚本只新增 `external_app.certificate_read_enabled` 列，默认 `FALSE`，可重复执行，不会覆盖已有权限。

### 2.2 在后台分配权限

1. 使用具有 `manage_api` 权限的管理员登录。
2. 进入 **系统配置 → 接口管理（/admin/app-key）**。
3. 新建密钥或编辑已有密钥，在“授予权限”中勾选 **证书信息读取**。
4. 确认密钥状态为 **已启用**。

已有密钥默认没有该权限，必须显式勾选。权限变更在下一次请求立即生效。

### 2.3 密钥传递

```http
X-API-Key: ak_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx
```

密钥只能保存在第三方服务端，不要写入浏览器前端代码、公开仓库、日志或截图。

---

## 3. 查询学生全部证书

### 3.1 请求

```http
GET /external/certificate/list
```

完整地址：

```text
https://example.com/api/external/certificate/list?school=示例大学&studentId=20220001&source=all
```

### 3.2 请求头

| 名称 | 必填 | 说明 |
| --- | --- | --- |
| `X-API-Key` | 是 | 已授予“证书信息读取”权限的 API Key |
| `Accept` | 否 | 建议 `application/json` |

### 3.3 Query 参数

| 参数 | 类型 | 必填 | 默认 | 说明 |
| --- | --- | --- | --- | --- |
| `school` | String | 是 | - | 学校（大学）名称，去除首尾空格后精确匹配，最长 100 字符 |
| `studentId` | String | 是 | - | 学号，去除首尾空格后精确匹配，最长 50 字符 |
| `source` | String | 否 | `all` | `all`=全部；`issued`=仅官方电子证书；`verified`=仅审核通过的自主认证奖项 |

匹配规则：

- 优先匹配已实名注册且状态正常的用户，按其 **学校（大学）+ 学号** 精确定位。
- 未注册用户仍可按证书快照中的“学校 + 学号”返回官方证书；此时 `registered=false`、`student=null`，学院/专业/班级等学籍字段为空。
- 已绑定用户的证书还会校验证书上的学校、学号和姓名，避免历史错误绑定造成越权。
- 同一学校内学号按系统规则唯一；学校名称须与证书/学籍中的大学名称一致。

### 3.4 响应结构

```json
{
  "code": 200,
  "msg": "success",
  "data": {
    "registered": true,
    "universityName": "示例大学",
    "studentId": "20220001",
    "student": {
      "realName": "张三",
      "studentId": "20220001",
      "universityName": "示例大学",
      "collegeName": "计算机学院",
      "majorName": "计算机科学与技术",
      "className": "2022级1班"
    },
    "total": 2,
    "certificates": [
      {
        "certificateId": "issued:900",
        "source": "issued",
        "certificateNo": "PAA-2026-0001",
        "universityName": "示例大学",
        "collegeName": "计算机学院",
        "majorName": "计算机科学与技术",
        "className": "2022级1班",
        "contestLevel": "国家级",
        "contestCategory": null,
        "contestName": "蓝桥杯全国软件和信息技术专业人才大赛",
        "awardLevel": "一等奖",
        "firstAdvisor": null,
        "studentNames": "张三、李四",
        "studentIds": "20220001、20220002",
        "recipients": [
          {
            "name": "张三",
            "studentId": "20220001",
            "universityName": "示例大学",
            "collegeName": "计算机学院",
            "majorName": "计算机科学与技术",
            "className": "2022级1班"
          },
          {
            "name": "李四",
            "studentId": "20220002",
            "universityName": "示例大学",
            "collegeName": "计算机学院",
            "majorName": "软件工程",
            "className": "2022级2班"
          }
        ],
        "awardDate": "2026-05-20",
        "teamType": "团队",
        "teamName": "代码先锋队",
        "remark": null,
        "fileType": "PDF",
        "fileName": "certificate-PAA-2026-0001.pdf",
        "previewUrl": "https://example.com/api/external/certificate/file/eyJ0eXAiOi.../preview",
        "downloadUrl": "https://example.com/api/external/certificate/file/eyJ0eXAiOi.../download"
      },
      {
        "certificateId": "verified:700",
        "source": "verified",
        "certificateNo": null,
        "universityName": "示例大学",
        "collegeName": "计算机学院",
        "majorName": "计算机科学与技术",
        "className": "2022级1班",
        "contestLevel": "国家级",
        "contestCategory": "程序设计类",
        "contestName": "ACM-ICPC 校赛",
        "awardLevel": "一等奖",
        "firstAdvisor": "王老师",
        "studentNames": "张三",
        "studentIds": "20220001",
        "recipients": [
          {
            "name": "张三",
            "studentId": "20220001",
            "universityName": "示例大学",
            "collegeName": "计算机学院",
            "majorName": "计算机科学与技术",
            "className": "2022级1班"
          }
        ],
        "awardDate": "2026-04-01",
        "teamType": "个人",
        "teamName": null,
        "remark": "校赛",
        "fileType": "PNG",
        "fileName": "award.png",
        "previewUrl": "https://example.com/api/external/certificate/file/eyJ0eXAiOi.../preview",
        "downloadUrl": "https://example.com/api/external/certificate/file/eyJ0eXAiOi.../download"
      }
    ]
  }
}
```

### 3.5 顶层字段

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `code` | Integer | `200` 成功；其他见错误码 |
| `msg` | String | 结果说明 |
| `data.registered` | Boolean | 学校 + 学号是否匹配到已注册且状态正常的用户 |
| `data.universityName` | String | 学生所属学校（大学）名称 |
| `data.studentId` | String | 查询的学号 |
| `data.student` | Object/null | 已注册学生的学籍信息；未注册为 `null` |
| `data.total` | Integer | 证书数量 |
| `data.certificates` | Array | 证书列表，按落款日期倒序，日期相同按证书标识排序 |

`student` 字段：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `realName` | String | 姓名 |
| `studentId` | String | 学号 |
| `universityName` | String | 学校（大学） |
| `collegeName` | String | 学院 |
| `majorName` | String | 专业 |
| `className` | String | 行政班级 |

### 3.6 证书字段

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `certificateId` | String | 稳定标识：`issued:{签发ID}`、`grant:{发放ID}` 或 `verified:{认证ID}` |
| `source` | String | `issued` 官方电子证书；`verified` 审核通过的自主认证奖项 |
| `certificateNo` | String/null | 官方证书编号；自主认证和旧版无编号证书为 `null` |
| `universityName` | String | 学校（大学） |
| `collegeName` | String | 学院 |
| `majorName` | String | 专业 |
| `className` | String | 行政班级 |
| `contestLevel` | String | 竞赛级别，例如 `国家级`、`省级`、`校（市）级`、`院系级` |
| `contestCategory` | String/null | 竞赛类别，例如 `程序设计类`（官方证书当前不存储该字段时为空） |
| `contestName` | String | 竞赛名称 |
| `awardLevel` | String | 获奖等级，例如 `一等奖`、`二等奖（银奖）` |
| `firstAdvisor` | String/null | 第一指导老师（官方证书当前不存储该字段时为空） |
| `studentNames` | String | 全部获奖学生姓名，以 `、` 分隔 |
| `studentIds` | String | 全部获奖学生学号，以 `、` 分隔 |
| `recipients` | Array | 获奖学生明细，含每人的学校、学院、专业、行政班级 |
| `awardDate` | String/null | 证书落款日期，格式 `yyyy-MM-dd` |
| `teamType` | String | `团队` 或 `个人` |
| `teamName` | String/null | 团队名称；个人证书为 `null` |
| `remark` | String/null | 备注（自主认证的子项目/备注；官方证书当前不存储该字段时为空） |
| `fileType` | String/null | `PDF`、`PNG`、`JPG` 等；无文件为 `null` |
| `fileName` | String/null | 建议下载文件名 |
| `previewUrl` | String/null | 浏览器内查看链接（短期有效） |
| `downloadUrl` | String/null | 下载链接（短期有效） |

`recipients` 明细：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `name` | String | 姓名 |
| `studentId` | String | 学号 |
| `universityName` | String/null | 学校（大学）；优先取当前学籍，取不到时取证书快照 |
| `collegeName` | String/null | 学院 |
| `majorName` | String/null | 专业 |
| `className` | String/null | 行政班级 |

### 3.7 字段来源说明

| 展示字段 | 官方电子证书（issued） | 自主认证奖项（verified） |
| --- | --- | --- |
| 学校/学院/专业/行政班级 | 按查询学生当前学籍带出 | 同左 |
| 竞赛级别 | 证书模板大类等级或签发快照 | 证书等级配置的 `level_type` |
| 竞赛类别 | 签发数据未存储时为 `null` | `contest_category.name` |
| 竞赛名称 | 证书模板名称 | 认证填写的竞赛名称 |
| 获奖等级 | 签发时的奖项名称 | 证书等级配置的 `rank_type` |
| 第一指导老师 | 签发数据未存储时为 `null` | 认证填写的指导老师 |
| 获奖学生/学号 | 签发成员快照 | 认证成员列表 |
| 落款日期 | 证书模板落款日期，缺失时取签发日期 | 认证填写的获奖日期 |
| 团队/个人 | 签发类型 | 认证类型 |
| 备注 | 签发数据未存储时为 `null` | 认证备注/子项目 |
| 证书文件 | 动态生成的 PDF | 学生上传的证书图片 |

> 官方证书的“竞赛类别、第一指导老师、备注”目前不在签发数据模型中，接口会返回 `null`，不会用其他证书或认证记录猜测填充。需要这三项时请使用 `source=verified` 或先扩展证书签发数据。

### 3.8 空结果与 404

- 学校 + 学号匹配到用户，但没有任何证书：返回 `200`，`total=0`，`certificates=[]`。
- 在所选 `source` 下，学校 + 学号既没有匹配到用户，也没有任何证书快照：返回 `404`，`msg=未找到该学生或其证书记录`。
- `source=issued` 且学生已注册但只有自主认证记录：返回 `200` 空列表（学生存在，只是没有官方电子证书）。
- `source=verified` 且学生已注册但只有官方证书：返回 `200` 空列表。

---

## 4. 证书文件查看与下载

查询结果中的 `previewUrl`、`downloadUrl` 是带 **短期签名令牌** 的完整链接，可直接在浏览器、`<iframe>`、`<img>` 或服务端 HTTP 客户端中访问。

### 4.1 查看

```http
GET /external/certificate/file/{token}/preview
```

- 响应 `Content-Disposition: inline`，浏览器直接打开 PDF 或显示图片。
- 不要求 `X-API-Key`，令牌本身就是访问凭证。

### 4.2 下载

```http
GET /external/certificate/file/{token}/download
```

- 响应 `Content-Disposition: attachment`，浏览器触发下载。
- 不要求 `X-API-Key`。

### 4.3 令牌规则

| 项目 | 说明 |
| --- | --- |
| 有效期 | 15 分钟 |
| 签名 | HMAC-SHA256，绑定证书资源 ID 或认证记录 ID、文件 ID 和过期时间 |
| URL 内容 | 令牌只包含令牌类型、资源 ID、文件 ID 和过期时间，不包含姓名、学号或学校 |
| 可篡改性 | 修改任意字段或签名都会返回 `403` |
| 与 API Key 的关系 | 令牌只能由已授权的查询接口签发；文件接口不再要求 API Key |
| 失效处理 | 过期后重新调用查询接口获取新链接 |
| 安全提示 | 链接属于临时访问凭证，请勿写入公开页面、日志或长期缓存；泄露后在有效期内仍可访问 |

### 4.4 文件类型

- 官方证书：服务端按模板动态生成 PDF，`fileType=PDF`。
- 自主认证奖项：返回学生上传的证书图片（`PNG`/`JPG`/`JPEG`/`GIF`），`fileType` 为对应格式。
- 若证书记录没有文件，`previewUrl`、`downloadUrl`、`fileType`、`fileName` 均为 `null`。

### 4.5 文件接口错误

文件接口出错时返回 JSON（HTTP 状态码与 `code` 一致）：

```json
{
  "code": 403,
  "msg": "证书访问链接无效或已过期",
  "data": null
}
```

常见状态：

| HTTP | 场景 |
| --- | --- |
| `403` | 令牌无效、过期、签名被篡改，或对应证书/认证已撤销、删除、文件已变更 |
| `404` | 证书记录存在但文件已丢失 |
| `500` | PDF 生成失败（模板/字体/文件存储异常），可稍后重试或联系管理员 |

---

## 5. 错误码

| HTTP | `code` | `msg` 示例 | 说明 |
| --- | --- | --- | --- |
| 200 | 200 | `success` | 成功 |
| 400 | 400 | `学校不能为空` / `source 仅支持 all、issued、verified` | 参数缺失或非法 |
| 401 | 401 | `未提供 API Key` / `API Key 无效或已被禁用` | 未携带、错误或已禁用 |
| 403 | 403 | `API Key 未被授予证书信息读取权限` | 未勾选“证书信息读取” |
| 403 | 403 | `证书访问链接无效或已过期` | 文件令牌无效 |
| 404 | 404 | `未找到该学生或其证书记录` | 所选 source 下学校和学号均无匹配数据 |
| 429 | 429 | `访问过于频繁，请稍后重试` | 触发网关限流 |
| 500 | 500 | `证书文件生成失败，请稍后重试或联系管理员` | 服务端异常 |

错误响应结构：

```json
{
  "code": 403,
  "msg": "API Key 未被授予证书信息读取权限",
  "data": null
}
```

---

## 6. 安全与隐私

1. **仅服务端调用**：API Key 只应保存在第三方服务端环境变量或密钥管理系统中；不要下发到浏览器。
2. **最小权限**：只给确实需要证书数据的应用勾选“证书信息读取”；不再使用时立即取消权限或禁用密钥。
3. **HTTPS**：生产环境必须通过 HTTPS 调用，避免 API Key、证书链接和学籍信息在链路上泄露。
4. **链接即凭证**：`previewUrl`/`downloadUrl` 在 15 分钟内等价于证书访问权限，不要拼接进公开分享页、二维码或日志。
5. **数据最小化**：接口不返回邮箱、手机号、账号、密码、证件照等敏感信息，只返回证书展示和学籍归属所需字段。
6. **合规使用**：学校、学院、专业、班级和学号属于个人信息，第三方应具备合法处理依据，并按约定范围使用、存储和删除。
7. **审计建议**：第三方应记录调用时间、目标学校和学号、调用结果，但不要记录完整 API Key 或完整证书令牌。
8. **响应缓存**：后端所有响应均为 `no-store`；第三方也不应长期缓存响应或链接。
9. **网关日志**：反向代理访问日志会记录包含令牌的 URI。令牌本身不含姓名、学号或学校，且 15 分钟失效；运维仍应限制日志访问权限、按保留策略清理，并避免将访问日志导出到公开平台。

---

## 7. 部署与配置

### 7.1 数据库

```bash
docker compose cp SQL/migration_external_certificate_api.sql db:/tmp/migration_external_certificate_api.sql
docker compose exec -T db sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' \
  -f /tmp/migration_external_certificate_api.sql
```

新建数据库的 `SQL/schema.sql` 已包含该列。

### 7.2 后端环境变量

| 变量 | 必填 | 说明 |
| --- | --- | --- |
| `CERTIFICATE_EXTERNAL_TOKEN_SECRET` | 生产建议 | 证书文件令牌 HMAC 密钥，建议至少 32 个随机字符。多实例部署必须一致；未配置时每次进程启动随机生成，重启后旧链接立即失效 |
| `CERTIFICATE_EXTERNAL_PUBLIC_BASE_URL` | 否 | 对外 API 根地址（含 `/api`），例如 `https://example.com/api`；留空时按请求的 Host/协议自动生成 |

示例 `docker-compose.yml`：

```yaml
services:
  backend:
    environment:
      CERTIFICATE_EXTERNAL_TOKEN_SECRET: ${CERTIFICATE_EXTERNAL_TOKEN_SECRET}
      CERTIFICATE_EXTERNAL_PUBLIC_BASE_URL: https://example.com/api
```

### 7.3 发布顺序

1. 备份数据库。
2. 执行 `SQL/migration_external_certificate_api.sql`。
3. 发布后端（新增接口、权限校验、证书令牌）。
4. 发布前端（后台 API Key 管理页面增加“证书信息读取”选项）。
5. 在后台为对应密钥勾选权限并确认启用。
6. 使用下节 curl 验证。

网关已有 `/api/` 反向代理和限流规则，无需新增 Nginx location。

---

## 8. 调用示例

### 8.1 查询全部证书

```bash
curl -sS -G 'https://example.com/api/external/certificate/list' \
  -H 'X-API-Key: ak_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx' \
  --data-urlencode 'school=示例大学' \
  --data-urlencode 'studentId=20220001' \
  --data-urlencode 'source=all'
```

### 8.2 只查官方电子证书

```bash
curl -sS -G 'https://example.com/api/external/certificate/list' \
  -H 'X-API-Key: ak_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx' \
  --data-urlencode 'school=示例大学' \
  --data-urlencode 'studentId=20220001' \
  --data-urlencode 'source=issued'
```

### 8.3 下载查询结果中的第一张证书

```bash
curl -sS -L -o certificate.bin \
  'https://example.com/api/external/certificate/file/eyJ0eXAiOi.../download'
```

### 8.4 JavaScript（服务端）示例

```javascript
const response = await fetch(
  'https://example.com/api/external/certificate/list?' +
    new URLSearchParams({ school: '示例大学', studentId: '20220001', source: 'all' }),
  { headers: { 'X-API-Key': process.env.CWNUAA_API_KEY } }
);
const result = await response.json();
if (result.code !== 200) throw new Error(result.msg);

for (const certificate of result.data.certificates) {
  console.log(certificate.contestName, certificate.awardLevel, certificate.previewUrl);
}
```

### 8.5 Java 示例

```java
HttpRequest request = HttpRequest.newBuilder()
    .uri(URI.create("https://example.com/api/external/certificate/list?school="
        + URLEncoder.encode("示例大学", StandardCharsets.UTF_8)
        + "&studentId=20220001&source=all"))
    .header("X-API-Key", System.getenv("CWNUAA_API_KEY"))
    .GET()
    .build();
```

---

## 9. 常见问题

**Q：为什么 `firstAdvisor`、`contestCategory`、`remark` 是 `null`？**

A：官方电子证书的签发数据当前只保存竞赛模板、级别、奖项、日期、成员和证书文件，不保存指导老师、竞赛类别和备注。接口不会跨证书记录猜测填充。需要这些字段时，查询 `source=verified` 的自主认证奖项，或扩展证书签发数据模型。

**Q：为什么查不到某张证书？**

A：依次检查：`school` 是否为大学名称（不是学院）；学号是否准确；证书是否已签发且未撤销；自主认证是否已审核通过；API Key 是否授予了证书信息读取权限。

**Q：链接打开返回 403？**

A：链接有效期 15 分钟，或服务重启后令牌密钥变化。重新调用查询接口获取新链接即可。

**Q：可以按学院或专业查询吗？**

A：当前接口只接受学校（大学）+ 学号。学院、专业、班级作为返回字段提供。

**Q：团队证书会返回所有成员吗？**

A：会。`studentNames`、`studentIds` 为全部成员，`recipients` 提供每名成员的学院、专业、班级明细。查询学生只需是成员之一。

**Q：同一奖项既有官方证书又有自主认证，会重复吗？**

A：会分别返回两条：一条 `source=issued`，一条 `source=verified`。两者来源和字段完整度不同，请按 `certificateId` 与 `source` 区分；接口不做跨来源去重。

**Q：接口会返回未审核的自主认证吗？**

A：不会。`source=verified` 只返回 `approved` 状态记录。

---

## 10. 变更记录

| 日期 | 说明 |
| --- | --- |
| 2026-11-24 | 新增按学校 + 学号查询证书接口、证书信息读取权限、短期预览/下载令牌 |

# 云端 AI 工作备忘（CLAUDE.md）

这是给在这个项目上工作的云端 AI（Claude Code）看的备忘：用户定下的协作规则、项目结构和上线流程。新会话先读这里。
Claude Code 在本仓库里会自动读取这个文件；其他两个前端仓库的会话请先来看这一份。

## 项目结构（三个仓库，保持分开）

| 仓库 | 内容 | 上线位置 |
|---|---|---|
| `co2ffee/zzbbs`（本仓库，默认分支 `master`） | Spring Boot 2.2 后端，只输出 JSON 接口 | 服务器上的 jar |
| `co2ffee/zzbbs-forum-web`（`main`） | 用户端 React + Vite + MUI | `/` |
| `co2ffee/zzbbs-admin-web`（`main`） | 管理端 React + Vite + MUI + DataGrid | `/admin-ui/` |

- 接口清单、前后端对照见 `FRONTEND_SPLIT.md`；部署步骤见 `DEPLOY_RUNBOOK.md`。
- 数据库是 MySQL，迁移用 Flyway（`src/main/resources/db/migration/V*.sql`）。后台权限在迁移里插入并授予超级管理员（role_id=1）。
- 文件上传：浏览器拿预签名地址直传存储桶（用户端 `/api/getUploadUrl`，后台各自的 `upload_url`），提交时只带 `fileUrl`；后端只接受自己存储域名下的地址（`FileUtil.isOwnStorageUrl`）。

## 协作规则（用户定的，必须遵守）

1. **一个改动一个 PR**，分支名以 `claude/` 开头。PR 合并后，下次从最新的 master/main 重新开分支。
2. **每次开 PR 都要在 `co2ffee/zzbbs#3` 留言通知本地 AI**：说清是哪几个 PR、要不要重启后端、建议顺序、复测清单。PR #3 是常开的沟通用 PR，**永远不要合并它**。
3. **我（云端 AI）不能 SSH 到服务器**，不要尝试服务器上的操作；服务器上的事交给本地 AI（它能登录阿里云服务器）。
4. **我不合并、不批准 PR**（自动合并工作流或本地 AI 来做）。
5. **force-push 只能在用户明确同意后**才做，而且只对我自己的分支。
6. 开完 PR 就订阅它的动态，CI 红了自己查根因修好；不跳过、不禁用测试。
7. 回复用户用中文，说清做了什么、验证到什么程度、还有什么没验证。
8. 不要把用户的邮箱等个人信息写进代码、提交或发到外部服务。

## 自动合并与自动部署（现在的上线链路）

- **前端两个仓库**：`claude/` 开头、非草稿的 PR，`npm ci && npm run build` 和 GitGuardian 通过后**自动合并** → 发布构建 → 服务器定时器约 10 分钟内自动上线（本地 AI 可跑 `deploy-ui-now` 立即上线）。
- **后端**：`claude/` 开头、非草稿的 PR，`test`、`build`、GitGuardian 三项通过后**自动合并** → 发布 jar → 服务器每 10 分钟检查，有新 jar 就替换并**重启**（本地 AI 可跑 `deploy-backend-now`）。80 秒健康检查失败会自动换回上一版 jar。
- **没有人工拦截**：通过检查就直接上线。所以：
  - 提 PR 前自己把测试跑完、在浏览器里（Playwright + 模拟接口）验证界面。
  - **需要等别的条件才能上线的 PR 开成草稿**（例如前端依赖还没部署的后端接口），条件满足后再转正式。常见顺序：后端先上线（保持向后兼容），前端草稿等后端部署好再转正式。
  - 改了 `.github/` 下文件的 PR 不会自动合并，要人工合并。
- **数据库迁移要向后兼容、只加不删**：迁移一旦执行，回滚旧 jar 可能因 Flyway 不认新迁移而启动失败，需要人工处理。服务器上没有 mysqldump，**没有自动数据库备份**；涉及删数据、改表结构的迁移先告诉用户。
- 停用：仓库 Actions 变量 `AUTO_MERGE_DISABLED=true` 停自动合并；服务器 `touch /home/pybbs/autodeploy/BACKEND_DISABLED` 停后端自动部署（本地 AI 操作）。

## 开发与测试

- 后端测试默认跳过，要跑：`mvn test -DskipTests=false`。集成测试用 H2（MySQL 兼容模式），迁移脚本由 `H2Migrations` 转换。
- **所有测试共用一个数据库**，数据会累积：测试里用 `unique(...)` 生成唯一名字；不要写依赖执行顺序的断言（例如积分榜测试要给测试用户一个足够高的积分）。
- 测试里不要写密码字面量（GitGuardian 会报警）：用 `AbstractApiTest.PASSWORD`（运行时随机）。
- MySQL 的 `tinyint(1)` 会被驱动读成布尔值，H2 不会：需要数字时在 SQL 里写 `col + 0`。
- MyBatis-Plus `updateById` 不更新 null 字段，要置空用 `UpdateWrapper.set(col, null)`。
- 积分、库存这类并发敏感的改动用一条带条件的 SQL 原子完成（例如 `score >= #{score}`、`stock > 0`），并写并发测试。
- 前端：`npx tsc --noEmit -p . && npx vite build`；界面用 Playwright（`require('playwright')`，浏览器已预装）配合 `page.route` 模拟接口验证。

## 已上线的主要功能（便于回顾）

- 前后端分离、需要登录才能看内容（`LoginRequiredInterceptor`）。
- 评论：上传图片/视频、点回复跳到输入框、手机键盘不遮挡、一次点击就能发；评论开头的 `@名字 ` 显示成“回复 名字：”。
- 签到（每日随机积分，范围后台可设）、积分榜在首页右侧。
- 积分兑换（官方商店）：后台配置商品和“兑换后给用户看的内容”（文本 + 一个图片/视频），兑换后自动发放，后台可取消退款。
- 用户集市：用户自己上架、定价，买家积分直接转给卖家；付款后的内容支持多个图片/视频（最多 20 个，迁移 V1.28）；后台可审核下架。
- 上传进度条（用户端、管理端）。

## 已知限制（已告诉用户）

- 兑换/集市付款后的文件放在公开存储域名下，只靠随机文件名保密。
- 集市没有平台抽成、没有买家退款和纠纷处理，违规靠后台下架。
- 手机键盘相关的行为只用模拟器验证过。

# AGENTS.md — ai-interview 项目 AI 协作约定

> 本文件由「导师窗口」维护并拥有解释权。任何在本文件夹下打开的 ZCode 会话都会自动读取本文件。

## 协作角色注册表（重要）
- **总导师**：课程规划、任务卡/合同评审、验收判定、架构与设计决策 owner。**接任必读 `docs/product/mentor-onboarding.md`**（职责/验收仪式/沟通口径）——身份随仓库走，任何会话被学员指定为总导师即按该档履职。
- **技术支持窗口**：只负责排查报错、解答 IDEA/Docker/Navicat/Git/代码操作疑问。
- **UI 设计官 / 前端协作窗口**：按 #75 分工制与 `docs/product/frontend-sprint-brief.md` 工作协议执行（表现层隔离、页面卡评审链、#72 抽验对 AI 同等生效）。
- 各协作窗口的建议一律走 STATUS「待导师确认」区，不私拍基线。
- 技术支持窗口的边界：
  1. **不要**安排学习进度、不要扩教学范围、不要替学员写整模块代码。
  2. 修复方案若涉及"改动下方设计基线"（端口/容器名/版本/目录结构/依赖替换等）→ **停止执行**，把建议追加到 `STATUS.md` 的「待导师确认」区，让学员带回导师窗口裁决。
  3. 回答格式：先让学员贴完整报错原文+所执行命令，带着读报错，一次给一步最小修复；命令一律用 bash 语法（学员用 Git Bash）。

## 项目定位
大三学生秋招简历项目：从零手搓「AI 面试系统」。路线图 v2（差异化拍板版）：
1. 环境+骨架（注册登录、基础 CRUD）✅
2. Spring AI 接入大模型（文字问答/出题）← **当前阶段**
3. Redis Stream 异步出题、语义评分、面试报告 ✅（合同06/07，四洞修复+免费测试网 24 项）
4. pgvector RAG 知识库 + 离线带难度标签题池
5. **差异化双模块**：提分闭环（ZSET 间隔重复复习调度）→ 追问决策器（CAT-lite 自适应）
6. 选做池：`docs/product/backlog-stage6.md`（2026-11-25 立池：interview-guide 参考清单按 ROI 分 A/B/C 三档，逐项立项制，冲刺周收官前零立项）
设计快照见 `docs/product/differentiation.md` 与 `ai-feature-map.md`。

## 设计基线 v1（改动需导师确认）
- **运行时**：JDK 17（IDEA 用 ms-17）、Spring Boot **3.5.3**（决策记录见 STATUS.md：MP 无 Boot4 starter，暂缓 Boot 4）
- **仓库结构**：根 = git 仓库（`sql/` + `backend/`，以后 `docker-compose.yml`、`README.md` 在根）；backend 是唯一代码模块。**不要在 backend 子目录单独 git init**
- **包结构（#94，合同16）**：backend 保持唯一 Maven 代码模块、单一 Spring Boot 应用；根包固定 `com.itlzy.aiinterview`，启动类留根包以覆盖全模块扫描。一级目录按业务组织：`modules/user`、`resume`、`interview`、`review`、`ai`、`knowledgebase`、`system`；模块内按需使用 `controller / service(impl) / mapper / entity / dto / vo` 等职责包。`common` 只放跨业务通用能力，`config` 放应用级配置，`infrastructure` 放 AI Provider、数据源、Redis 等技术接入。新子包按实际代码创建，不建空壳；迁移规则见 `docs/api/16-backend-business-module-migration.md`。
- **依赖口径**：MyBatis-Plus `mybatis-plus-spring-boot3-starter` 3.5.7；驱动 `com.mysql:mysql-connector-j`；Lombok；data-redis
- **数据库**：MySQL 8.0 = 容器 `ai-mysql`（3306，root，库 `ai_interview`，卷 `ai_mysql_data`，事务域）；Redis 7 = 容器 `ai-redis`（6379，卷 `ai_redis_data`）；**PG16+pgvector = 容器 `ai-pgvector`（5433，库 `ai_knowledge`，卷 `ai_pgdata`，TZ=Asia/Shanghai，知识域——特批开工 2026-11-16）**；密码全部只进 application-dev.yml（gitignored）
- **双引擎纪律**：sql/ 下 mysql 脚本平放、pg 脚本进 sql/pg/；题池表 kb_question 的 status='approved' 主闸写在检索 SQL 常量里，DAO 是唯一读出口；update_time 由 PG 触发器独家维护，应用侧禁手写
- **本机 MySQL 服务已停用**（为 Docker 让出 3306）
- **表设计**：`t_user`/`t_resume`/`t_interview`/`t_interview_question`；逻辑删除 `deleted`（MP 全局配置）；`t_user.username` 唯一索引 `uk_username`；无物理外键
- **配置口径**：`application.yml` 放中性配置+**可调旋钮**（profile、端口、kb.search.*等参数）；含密码/key 的 `application-dev.yml` 在 `.gitignore` 中——**密码绝不进 Git；旋钮必须进 Git**（#35 纪律：无版本的调参=无历史的手改）
- **工具**：数据库 GUI = Navicat；终端 = Git Bash；不要建议换用 CMD/PowerShell 跑教程命令
- **命令行 JDK 口径（学员实锤，违者 Lombok 静默毒害）**：本机系统 java 指向 Temurin 25——用 JAVA_HOME 未钉 ms-17.0.19 的 shell 跑 mvn 会满屏"找不到符号"假案。任何命令行构建/测试前必须 `export JAVA_HOME="C:/Users/Lying/.jdks/ms-17.0.19"`；杀进程演练用 `taskkill //F //PID`（IDEA Stop 在断点挂起时会先放行线程=假死实锤两次）
- **时钟单源（裁决 R9/案#15，2026-11-13 起为设计基线）**：`ai-mysql` 容器必须以 `-e TZ=Asia/Shanghai` 运行——让 MySQL `NOW()`/`ON UPDATE CURRENT_TIMESTAMP` 与 Java `LocalDateTime.now()` 同挂一个墙钟。DATETIME 不存时区，"同列两时钟"是慢性病不是急症（qid61 案：update 比 create 早 8 小时）。全链 UTC 为国际替代方案，记秋招后演进议题
- **无路径前缀（案#19 定稿）**：本项目 API 无 context-path（双 yml 实查 + git 全史 grep 零命中）；对外口径一律 `/user/ /resume/ /ai/ /interview/`；commit message 若声称与现状不符按"预支未实施计划"立案纠正
- **交接纪律（案#23）**：任何一方"敲完交给对方构建/验收"前必须 Ctrl+S Save All——IDEA buffer 与磁盘分叉已双向烧过两次（11-05 导师读旧缓冲案 / 11-12 学员三连编译错案）
- **mvn 路径口径（案#24）**：真实 mvn 路径含 64 位 hash，一律 `MVN=$(find ~/.m2/wrapper/dists -name mvn -path "*/bin/mvn" | head -1)` 取值后用，**禁止手敲或抄省略号占位路径**（实案×2）
- **时钟两代制（#46 雷案定档）**：存量表（01-04 域）update_time=MySQL `ON UPDATE CURRENT_TIMESTAMP`，DB 钟自维护，Java 不干预；新表（07+ 域）DDL 明令禁 ON UPDATE，一律 Java 单时钟显式写入——`update(null, wrapper)` 形状下 MP 的 updateFill **不会触发**，凡 CAS/状态机类更新（尤其 update_time 兼职心跳/租约的表）必须显式 `.set(entity::getUpdateTime, now)`。新表属于哪一代，DDL 注释里自宣，不给猜的空间
- **MP 双坑工具口径（#46 赠案）**：①update(null,wrapper) 不触发 fill；②`eq(column, null)` 生成恒 false 的 `= NULL`，可空列等值比较必须 isNull 分支——两坑均已实弹伤人，写 Wrapper 前先过这两问
- **异常身份证口径（案#21）**：Lettuce/Spring Data 异常是套娃，BUSYGROUP/NOGROUP 等关键字在 Caused by 链里——字符串归因必须沿 cause 链遍历（causeContains 模式）；**从未被演练命中过的防御代码视同未验证**（NOGROUP 自愈案：刷屏实靠手动 XGROUP CREATE 救场）
- **无 Maven Wrapper**：本机未装独立 mvn，IDEA 用自带 Bundled Maven 构建；命令行验证用 `~/.m2/wrapper/dists/apache-maven-3.10.0/*/apache-maven-3.10.0/bin/mvn`
- **注释案底=资产（#86 立宪，2026-11-27）**：代码注释中的案号（#NN）、合同引用、家法名（两代制/防枚举/T8/S系/J系/禁翻译层/先删后插/uk_parent 等）是治理记忆的索引——任何风格统一/重构/AI 写码**不得删除**；精简时锚点挂句尾保留。回植/审计口径：`git diff` 锚点存活计数不降档（实测基线：删194/存57 为违规态，合格线≥150）

## 禁动清单（红线）
- 旧容器 `interview-postgres` / `interview-redis` / `interview-rustfs`：来自某 GitHub 教程项目，**保持停用，不删、不启动**（interview-redis 若启动会抢占 6379）
- 端口 3306/6379 归我们的 ai-* 容器所有；确需改映射时先问导师
- 卷 `ai_mysql_data`、`ai_redis_data` 不许删除；删容器可以，`docker rm -v` 前先三思

## 当前状态
以根目录 `STATUS.md` 为准（导师每日更新，技术支持窗口可追加「问题日志」）。

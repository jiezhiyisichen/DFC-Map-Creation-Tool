# 代码上传 GitHub 与 Gitee 完整指南

> 适用环境：Windows 10/11 · Git Bash（`bash` 命令行）· 任意语言的项目（示例以 Java/Gradle 为主）
> 本文覆盖三件事：**上传前准备** → **具体上传步骤** → **访问令牌（Token）的配置与使用**。
> 所有命令都可以直接复制执行，`<尖括号>` 里的内容按你自己的情况替换。

---

## 目录

1. [两个平台先搞清楚差异](#1-两个平台先搞清楚差异)
2. [上传前准备](#2-上传前准备)
3. [GitHub：从零到推送成功](#3-github从零到推送成功)
4. [Gitee：从零到推送成功](#4-gitee从零到推送成功)
5. [一套代码同时推两个平台](#5-一套代码同时推两个平台)
6. [Token（访问令牌）专题](#6-token访问令牌专题)
7. [日常提交与发布](#7-日常提交与发布)
8. [故障排查速查表](#8-故障排查速查表)
9. [命令速查卡](#9-命令速查卡)
10. [本项目实际用的上传 / 发布流程](#10-本项目实际用的上传--发布流程)
11. [下载站（dfc-hub）的标签体系](#11-下载站dfc-hub的标签体系)

---

## 1. 两个平台先搞清楚差异

| 项目 | GitHub | Gitee（码云） |
|---|---|---|
| 默认分支名 | `main` | `master`（可改成 `main`） |
| 密码推送 | **不支持**（2021-08 起），必须用 Token 或 SSH | **不支持**，必须用私人令牌或 SSH |
| 网页建仓 | 可建空仓，也可勾选 README 初始化 | 可建空仓，也可勾选初始化 |
| 单文件上限 | 100 MB 硬限制（>50 MB 警告），更大需 Git LFS | 100 MB 左右，具体以官网当前说明为准 |
| 仓库容量 | 建议 <1 GB，超过 5 GB 会警告 | 免费账号有容量上限，超限需清理或升级 |
| 镜像 | 无官方镜像（用 Actions / 第三方） | **自带仓库镜像管理**，可自动从 GitHub 同步 |
| 访问速度（国内） | 时快时慢，可能需要代理 | 通常更快 |

**结论**：两个都推是常见做法 —— GitHub 面向前台展示与 Release，Gitee 保证国内访问与备份。

---

## 2. 上传前准备

### 2.1 确认 Git 可用

```bash
git --version
```

没有的话去 <https://git-scm.com/download/win> 安装（安装时选 "Git Bash Here" 与 "Use Git from Windows Command Prompt" 都可以）。

确认当前目录是不是已经是一个仓库：

```bash
cd /d/你的项目目录
git rev-parse --is-inside-work-tree   # 输出 true = 已经是仓库
```

### 2.2 配置身份（只做一次，全局生效）

```bash
git config --global user.name  "你的名字或昵称"
git config --global user.email "你的邮箱@example.com"
```

> 邮箱建议与 GitHub/Gitee 账号主邮箱一致，提交记录才会正确归属到你名下。
> 只想对当前项目生效，去掉 `--global` 即可（配置写进 `.git/config`，不会跟仓库一起上传）。

查看当前配置：

```bash
git config --global --list
```

### 2.3 中文与换行（Windows 必做）

```bash
# 中文路径不要被转义成 \344\275\240 这种
git config --global core.quotepath false
# 提交信息按 UTF-8 存，避免中文乱码
git config --global i18n.commitEncoding utf-8
git config --global i18n.logOutputEncoding utf-8
# 换行：检出时保持 Windows 风格，提交时统一成 LF
git config --global core.autocrlf true
```

### 2.4 写 `.gitignore`（最重要的一步）

仓库里**不该出现**编译产物、IDE 配置、日志、本地缓存。Java/Gradle 项目可直接用：

```gitignore
# 构建产物
build/
out/
bin/
target/
*.class

# Gradle
.gradle/
!gradle/wrapper/gradle-wrapper.jar
!gradle/wrapper/gradle-wrapper.properties

# IDE
.idea/
*.iml
*.ipr
*.iws
.classpath
.project
.settings/
.vscode/

# 运行/日志
run/
logs/
*.log
*.log.gz

# 系统
Thumbs.db
.DS_Store

# 本地密钥与令牌（务必写进来）
*.token
*token*.txt
secrets.*
.env
.env.*
```

> ⚠️ **注意 `gradle-wrapper.jar`**：它是 Gralde Wrapper 的一部分，**必须提交**，
> 所以要用 `!gradle/wrapper/gradle-wrapper.jar` 把它从 `*.jar` 规则里救回来。
> 本项目根目录有 `bin/`（Eclipse 输出）、`run/`、`logs/`，都已在上面的规则里。

### 2.5 敏感信息自查（上传前必做）

```bash
# 1) 看看到底有哪些文件会被提交
git status --porcelain

# 2) 扫一遍代码里有没有硬编码的密钥
git grep -n -i -E "token|secret|password|api[_-]?key|access[_-]?key" -- . ":(exclude)*.md"

# 3) 扫已提交的历史（仓库大的话会慢）
git log -p --all | grep -i -n -E "ghp_|gho_|glpat-|access_token" | head -20
```

出现命中不要慌，先判断是不是占位符（`<your-token>`、`xxxx`）。
**真令牌绝不要提交**：一旦进了历史，即使后面删掉，历史里还在。

如果已经误提交，正确处理见 [6.4 令牌泄露了怎么办](#64-令牌泄露了怎么办)。

### 2.6 大文件自查

```bash
# 找出大于 20MB 的文件
find . -size +20M -not -path "./.git/*" -not -path "./build/*" -print
```

超过 100 MB 的单文件直接推不上去。三种处理方式：

1. 不要提交它（加进 `.gitignore`，改用网盘/Release 附件分发）；
2. 用 **Git LFS** 管理二进制大文件；
3. 先提交再清理历史（麻烦，尽量避免）。

### 2.7 初始化本地仓库（两种情形）

**情形 A：全新项目，还没有 `.git`**

```bash
cd /d/你的项目目录
git init
git branch -M main            # 统一用 main（想用 master 就跳过这行）
git add -A
git commit -m "initial commit"
```

**情形 B：已经有 `.git`（本项目就属于这种）**

```bash
git status                    # 确认干净，或先把该提交的提交掉
git log --oneline -3          # 看一眼历史
git branch --show-current     # 当前分支
```

> 本项目当前已配置两个远端：`origin` → GitHub、`gitee` → Gitee，分支为 `main`，
> 可直接用 `git remote -v` 核对，然后跳到「第 5 节」做双平台推送。

---

## 3. GitHub：从零到推送成功

### 3.1 网页建仓库

1. 登录 <https://github.com>，右上角 **+** → **New repository**。
2. 填 **Repository name**（建议英文、短横线分隔，例如 `DFC-Map-Creation-Tool`）。
3. **Description** 选填；**Public / Private** 按需选。
4. **不要勾选** "Add a README file / .gitignore / license" —— 本地已有内容时勾了会产生两条不相关的历史，
   后面第一次 push 会被拒（需要 `--allow-unrelated-histories` 合并）。
5. 点 **Create repository**，页面会给出仓库地址：
   - HTTPS：`https://github.com/<用户名>/<仓库名>.git`
   - SSH：`git@github.com:<用户名>/<仓库名>.git`

### 3.2 认证方式一：HTTPS + 个人访问令牌（PAT）

GitHub 已经不接受账号密码。要推送，必须生成一个 Token 当密码用。

#### 生成 Classic Token（最省事）

1. 右上角头像 → **Settings**
2. 左侧最下 → **Developer settings**
3. **Personal access tokens** → **Tokens (classic)**
4. **Generate new token** → **Generate new token (classic)**
5. 填写：
   - **Note**：给它起个能认出来的名字，例如 `win-pc-push`
   - **Expiration**：建议 30 / 90 天（永久令牌一旦泄露风险最大）
   - **Scopes**：至少勾 **`repo`**（读写仓库）；要改 GitHub Actions 再加 **`workflow`**；
     要发包到 GitHub Packages 再加 `write:packages`
6. 点 **Generate token** —— **令牌只显示这一次**，立刻复制保存到密码管理器。

#### 生成 Fine-grained Token（权限更细，推荐长期用）

1. 同上的 **Developer settings** → **Personal access tokens** → **Fine-grained tokens**
2. **Generate new token**
3. **Repository access**：`Only select repositories` → 选中目标仓库（最小权限）
4. **Permissions** → **Repository permissions**：
   - `Contents` → **Read and write**（推送代码必需）
   - `Metadata` → 自动为 Read-only
   - 需要操作 Actions 时：`Workflows` → Read and write
5. 生成后同样只显示一次，立刻保存。

#### 用令牌推送

第一次推送时，Git 会提示输入用户名与密码：

```bash
git remote add origin https://github.com/<用户名>/<仓库名>.git
git push -u origin main
# Username: 你的 GitHub 用户名
# Password: 粘贴 Token（不是账号密码，输入时不显示字符，属正常）
```

也可以把令牌直接写进一次性命令（**不推荐**，会留在 shell 历史里）：

```bash
git push https://<用户名>:<TOKEN>@github.com/<用户名>/<仓库名>.git main
```

#### 让 Git 记住令牌（推荐）

Git for Windows 自带 **Git Credential Manager (GCM)**，令牌会加密存进 Windows 凭据管理器：

```bash
git config --global credential.helper manager
```

之后第一次输入过就不再问。想改/删：控制面板 → **凭据管理器** → **Windows 凭据** →
找到 `git:https://github.com` 删除即可（下次推送会重新询问）。

> Linux 用 `credential.helper libsecret`（或 `cache --timeout=3600`），macOS 用 `osxkeychain`。
> **不要用 `credential.helper store`** —— 它把令牌明文写进 `~/.git-credentials`。

### 3.3 认证方式二：SSH 密钥（长期最省事，推荐）

```bash
# 1) 生成密钥（一路回车；想加密码就输入 passphrase）
ssh-keygen -t ed25519 -C "你的邮箱@example.com"

# 2) 查看公钥，整段复制
cat ~/.ssh/id_ed25519.pub
```

3. GitHub → **Settings** → **SSH and GPG keys** → **New SSH key** → 粘贴公钥 → 保存。

```bash
# 4) 测试连接（首次会问 yes/no，输入 yes）
ssh -T git@github.com
# 成功提示：Hi <用户名>! You've successfully authenticated...
```

如果 22 端口被网络阻断，走 443：

```bash
ssh -T -p 443 git@ssh.github.com
```

或在 `~/.ssh/config` 里固定：

```
Host github.com
  HostName ssh.github.com
  Port 443
  User git
```

用 SSH 地址作为远端：

```bash
git remote set-url origin git@github.com:<用户名>/<仓库名>.git
```

### 3.4 推送

```bash
git push -u origin main
```

- `-u` 表示把 `origin/main` 设为当前分支的上游，之后直接 `git push` 即可。
- 推送成功后会打印 `branch 'main' -> 'main'` 与一个对比链接。

---

## 4. Gitee：从零到推送成功

### 4.1 网页建仓库

1. 登录 <https://gitee.com>，右上角 **+** → **新建仓库**。
2. 填 **仓库名称**、**路径**（路径就是 URL 里的那段）、**是否开源**。
3. **不要勾选** "使用 Readme 文件初始化这个仓库"，理由同 GitHub。
4. 创建后得到地址：
   - HTTPS：`https://gitee.com/<用户名>/<仓库路径>.git`
   - SSH：`git@gitee.com:<用户名>/<仓库路径>.git`

> Gitee 会把 `master` 当默认分支。想让两边一致，建仓后在
> **管理 → 仓库设置 → 默认分支** 改成 `main`，或本地就用 `main` 推上去再改默认。

### 4.2 生成私人令牌（Gitee 的 Token）

1. 右上角头像 → **设置**
2. 左侧 **安全设置** → **私人令牌**
3. **生成新令牌**
4. 填写描述（例如 `win-pc-push`），勾选权限：
   - **`projects`** —— 仓库读写（推送必需）
   - 需要调 API 管理 Issue / PR 再按需勾选对应项
5. 提交后**令牌只显示一次**，立刻复制保存。

### 4.3 用令牌推送（HTTPS）

```bash
git remote add gitee https://gitee.com/<用户名>/<仓库路径>.git
git push -u gitee main
# Username: Gitee 用户名（或绑定的手机号/邮箱）
# Password: 私人令牌
```

同样可以用凭据管理器记住（与 GitHub 共用 `credential.helper manager`）。

### 4.4 用 SSH 推送

```bash
# 已有 ed25519 密钥的话跳过生成
ssh-keygen -t ed25519 -C "你的邮箱@example.com"
cat ~/.ssh/id_ed25519.pub
```

Gitee → **设置** → **SSH 公钥** → 粘贴 → 确定。

```bash
ssh -T git@gitee.com
# 成功提示：Hi <用户名>! You've successfully authenticated...
```

```bash
git remote set-url gitee git@gitee.com:<用户名>/<仓库路径>.git
git push -u gitee main
```

### 4.5 Gitee 独有：仓库镜像（自动同步）

适合"以 GitHub 为主、Gitee 只做国内镜像"的场景，不用每次手动推：

1. Gitee 仓库页 → **管理** → **仓库镜像管理**
2. **添加镜像** → 选择 **Pull（拉取）** 或 **Push（推送）**
3. 填 GitHub 仓库地址；私有仓库需要 GitHub 的 Token 作凭据
4. 可设置定时同步（例如每天一次）

> 镜像只同步分支与标签，**不会**同步 Issues、Wiki、Release 附件。

---

## 5. 一套代码同时推两个平台

推荐做法：一个 `origin`（主）+ 一个 `gitee`（备），分别推。

```bash
# 一次性配置
git remote add origin https://github.com/<用户名>/<仓库名>.git
git remote add gitee  https://gitee.com/<用户名>/<仓库路径>.git

# 首次推送
git push -u origin main
git push -u gitee  main

# 以后每次
git push origin main
git push gitee  main
```

嫌麻烦可以给 `origin` 挂第二个 push 地址，一条命令推两个：

```bash
git remote set-url --add --push origin https://github.com/<用户名>/<仓库名>.git
git remote set-url --add --push origin https://gitee.com/<用户名>/<仓库路径>.git
git push origin main          # 会依次推到两个地址
```

查看/撤销：

```bash
git remote -v                  # 会看到 origin 有两个 (push) 行
git remote set-url --delete --push origin https://gitee.com/...
```

> 也可以写成脚本 `push-all.sh`（放本地、加进 `.gitignore`）：
>
> ```bash
> #!/usr/bin/env bash
> set -e
> git push origin main
> git push gitee  main
> echo "both pushed"
> ```

---

## 6. Token（访问令牌）专题

### 6.1 令牌到底是什么

Token 是一串**代替密码**的字符串，能限定权限范围和有效期。它等价于"只读/只写某个仓库"的钥匙，
所以**泄露的后果比密码小、但仍然危险**：拿到 `repo` 权限的令牌等于能改你的代码。

### 6.2 四种存放方式（按推荐度排序）

| 方式 | 命令/位置 | 安全性 | 说明 |
|---|---|---|---|
| **凭据管理器**（推荐） | `git config --global credential.helper manager` | 高 | 加密存进系统凭据库，Git 自动取用 |
| **SSH 密钥**（推荐） | `~/.ssh/id_ed25519` | 高 | 根本不涉及令牌 |
| 环境变量 | `export GH_TOKEN=...` | 中 | 只对当前终端会话有效，适合临时脚本/CI |
| 明文文件 | `credential.helper store` → `~/.git-credentials` | **低** | 明文保存，仅限隔离环境 |

写入 remote URL（`https://user:token@host/...`）属于**反面做法**：令牌会同时出现在
`.git/config`（虽然不随仓库上传，但会被备份/截图带出去）和 shell 历史里。

### 6.3 在脚本 / CI 里用令牌

```bash
# 本地临时用（不落盘）
read -s GIT_TOKEN            # 输入不回显
git push "https://<用户名>:$GIT_TOKEN@github.com/<用户名>/<仓库名>.git" main
unset GIT_TOKEN
```

GitHub Actions 里用 Secrets：

```yaml
- uses: actions/checkout@v4
  with:
    token: ${{ secrets.GITHUB_TOKEN }}   # 内置，无需自建
```

要跨仓库操作才自建 PAT，并在仓库 **Settings → Secrets and variables → Actions** 里存成
`secrets.MY_PAT`，**绝不**写进 workflow 文件。

### 6.4 令牌泄露了怎么办

1. **立刻吊销**：
   - GitHub：Settings → Developer settings → 对应 Token → **Delete / Revoke**
   - Gitee：设置 → 安全设置 → 私人令牌 → 删除
2. 生成新令牌，替换本地凭据（Windows 凭据管理器里删掉旧条目）。
3. 如果令牌被提交进了仓库：仅删除文件**不够**，历史里仍在。
   ```bash
   # 需要 git-filter-repo（pip install git-filter-repo）
   git filter-repo --path path/to/leaked.txt --invert-paths
   git push --force --all
   git push --force --tags
   ```
   并且通知协作者重新 clone（历史已重写）。
4. 检查该令牌期间的异常操作记录（GitHub 的 Settings → Security log）。

### 6.5 有效期与轮换

- 给令牌设 **30~90 天**有效期，到期前重新生成并替换。
- 不同用途用**不同令牌**（家用 / 公司 / CI），泄露时只吊销一个。
- 命名带上用途与机器，例如 `home-pc-push`、`ci-release`，方便识别。

---

## 7. 日常提交与发布

### 7.1 标准三步

```bash
git status                  # 看改了什么
git add -A                  # 全部暂存（或 git add 具体文件）
git commit -m "说明这次改了什么"
git push                    # 有上游后直接推
```

### 7.2 提交信息别被引号截断

Windows 下引号/长度容易把命令截断，稳妥做法是写进文件：

```bash
printf '修复：xxx\n\n- 细节 1\n- 细节 2\n' > /tmp/msg.txt
git commit -F /tmp/msg.txt
```

### 7.3 分支

```bash
git switch -c feature/xxx    # 新建并切换
git push -u origin feature/xxx
git switch main
git merge feature/xxx
```

### 7.4 标签与 Release

```bash
git tag -a v1.0.0 -m "v1.0.0"
git push origin v1.0.0
git push gitee  v1.0.0
```

然后在网页端 **Releases → Draft a new release** 选择该标签、写说明、上传编译产物
（`.jar` / `.zip` 这类二进制**不要提交进仓库**，放 Release 附件）。

---

## 8. 故障排查速查表

| 现象 | 原因 | 处理 |
|---|---|---|
| `Authentication failed` / `Support for password authentication was removed` | 用了账号密码 | 改用 Token 或 SSH（第 3.2 / 3.3 节） |
| `remote: Invalid username or password` | 令牌过期或权限不足 | 重新生成，确认勾了 `repo` / `projects` |
| `Permission denied (publickey)` | SSH 公钥没加到平台 | 重新粘贴 `~/.ssh/id_ed25519.pub`，`ssh -T` 验证 |
| `error: failed to push some refs ... non-fast-forward` | 远端有你本地没有的提交 | `git pull --rebase origin main` 后再推 |
| `refusing to merge unrelated histories` | 建仓时勾了 README 初始化 | `git pull origin main --allow-unrelated-histories` |
| `fatal: remote origin already exists` | 远端名重复 | `git remote set-url origin <新地址>` |
| `502` / `schannel closed` / 连接超时 | 本地代理与应用层 TLS 冲突 | 见下方"代理问题" |
| `filename too long` | Windows 路径长度限制 | `git config --global core.longpaths true` |
| 中文文件名显示成 `\344\275\240` | 未关 quotepath | `git config --global core.quotepath false` |
| 中文提交信息乱码 | 编码不一致 | 见 2.3 的三条 `i18n.*` / `core.autocrlf` |
| 推送很慢或卡住 | 体积过大 | 检查 `build/`、`logs/` 是否被误提交；用 LFS |

**代理问题**（国内网络常见）：先确认是否设了代理：

```bash
git config --global --get http.proxy
env | grep -i proxy
```

临时绕过代理推送（Git Bash）：

```bash
git -c http.proxy= -c https.proxy= push origin main
# 或清掉环境变量再执行
env -u http_proxy -u https_proxy -u HTTP_PROXY -u HTTPS_PROXY git push origin main
```

只想给 GitHub 走代理、Gitee 直连，可以按域名设：

```bash
git config --global http.https://github.com.proxy http://127.0.0.1:7890
git config --global --unset http.https://github.com.proxy   # 取消
```

---

## 9. 命令速查卡

```bash
# —— 准备 ——
git --version
git config --global user.name  "名字"
git config --global user.email "邮箱"
git config --global core.quotepath false
git config --global credential.helper manager

# —— 初始化与首次推送 ——
cd /d/项目目录
git init
git branch -M main
git add -A
git commit -m "initial commit"
git remote add origin https://github.com/<用户名>/<仓库名>.git
git push -u origin main

# —— 加第二个平台 ——
git remote add gitee https://gitee.com/<用户名>/<路径>.git
git push -u gitee main

# —— 每次提交 ——
git status
git add -A
git commit -m "说明"
git push origin main
git push gitee  main

# —— 核对与排查 ——
git remote -v
git log --oneline -5
git config --global --list
ssh -T git@github.com
ssh -T git@gitee.com
```

---

## 10. 本项目实际用的上传 / 发布流程

> 这一节不是通用教程，是**本机（Windows + Git Bash）真实跑过并踩过坑的那套流程**，
> 换项目时照着替换仓库名与版本号即可。

### 10.1 固定的仓库与本机配置

| 项 | 实际值 |
|---|---|
| GitHub 代码仓库（`origin`） | `https://github.com/jiezhiyisichen/DFC-Map-Creation-Tool.git` |
| Gitee 代码仓库（`gitee`） | `https://gitee.com/yi-sichen-jiezhi/DFC-Map-Creation-Tool.git` |
| 分支 | `main`（两边一致） |
| 下载站仓库 | `https://github.com/jiezhiyisichen/dfc-hub.git`（本地在 `E:/pages-dfc-hub`） |
| 线上下载站 | <https://dfc-hub.pages.dev/>（Cloudflare Pages，项目名 `dfc-hub`） |
| Git 安装位置 | `E:/Program Files/workbuddy/resources/vendor/PortableGit`（不是 `~/.workbuddy/binaries`） |
| `gh` CLI | **没有装**，发 Release 一律走 Python 脚本 |

**仓库内必须设好的 Git 配置**（本机只设其中一条仍会失败）：

```bash
git config http.sslBackend schannel
git config http.schannelCheckRevoke false
# 不设会在 push 时报 CRYPT_E_NO_REVOCATION_CHECK
```

**提交署名**（踩过归属错人的大坑）：

```bash
git config user.name  "jiezhiyisichen"
git config user.email "210863655+jiezhiyisichen@users.noreply.github.com"
```

> ⚠️ **绝对不要用 `jiezhi@users.noreply.github.com`**。那是 2017-07-18 前注册账号的旧式无 id 形式，
> 现在恰好属于一位名叫 `Jiezhi` 的**陌生人**（id 3399929），写了就会把提交算到他头上。
> 判断归属：`curl -s https://api.github.com/repos/jiezhiyisichen/DFC-Map-Creation-Tool/commits`，
> 看顶层 `author.login` 是否为 `jiezhiyisichen`（`null` = 无归属）。

**凭据**：GitHub 与 Gitee 的令牌都缓存在 **Windows 凭据管理器**（Git Credential Manager），
所以 `git push origin main` / `git push gitee main` 不再交互登录。
Gitee 令牌另有一份本地备忘在 `.workbuddy/memory/gitee_token.txt`（整个 `.workbuddy/` 已被 `.gitignore` 排除，
永不进仓库 / jar）。**令牌原文绝不写进任何会被提交的文件，也不写进本文。**

### 10.2 发版时的完整顺序（我实际跑的 9 步）

#### 第 1 步：构建与校验（改过代码或资源都要跑）

```bash
cd /d/forge-1.12.2-14.23.5.2864-mdk
./gradlew.bat build --offline
java -jar tools/proguard-7.4.2/lib/proguard.jar @tools/proguard.pro
python tools/seal_inject.py tools/obf.jar build/libs/jiezhi-1.12.2-dfcmaptools-<版本>.jar
python tools/check_stackmap.py build/libs/jiezhi-1.12.2-dfcmaptools-<版本>.jar
cmd //c "tools\\testmain\\run_test.bat"
python tools/selftest/run_selftest.py
```

四道门全过才算可发：`check_stackmap` = OK、`TestMain` = `SEAL OK`、自测 `ALL GREEN 且 EXIT=0`、
seal 的 `self-check OK`。**纯资源改动也必须重跑**（jar 内置 H_rest 哈希，漏跑进游戏必崩 integrity check）。

#### 第 2 步：提交（不要用内联长消息）

```bash
git status
git add -A
printf 'release: v<版本> 说明\n\n- 改动 1\n- 改动 2\n' > /tmp/msg.txt
git commit -F /tmp/msg.txt
```

`git commit -m "很长的一句话…"` 在本机 Git Bash 里会被引号截断，导致提交失败但 tag 照打、
tag 落到错误的 commit 上 —— 所以发版提交**一律 `-F 文件`**。

#### 第 3 步：推代码与标签到两个平台

```bash
git push origin main
git push gitee  main

git tag -a v<版本> -m "v<版本>"
git push origin v<版本>
git push gitee  v<版本>
```

GitHub 走代理偶发 `CONNECT tunnel failed, response 502` / `schannel: server closed abruptly`，
绕开代理再推（Gitee 一直正常）：

```bash
env -u http_proxy -u https_proxy -u HTTP_PROXY -u HTTPS_PROXY \
  git -c http.proxy= push origin main
```

> **先推代码、再建 Release**：Release 里引用的 tag 必须已经在远端存在，否则 GitHub API 会报错或建出空壳。

#### 第 4 步：建 GitHub Release 并传 jar

本机没有 `gh` CLI，用 `tools/gh_release.py`（令牌从凭据管理器读，**不落盘、不打印**）：

```bash
python tools/gh_release.py <tag> <jar路径> "<标题>" <正文文件>
# 例：python tools/gh_release.py v3.9 build/libs/jiezhi-1.12.2-dfcmaptools-3.9.jar "v3.9 正式版" /tmp/body.md
```

它内部做的事：

1. `git credential fill` 取 `github.com` 的令牌（`gho_` / `ghp_` 开头，需 `repo` 权限）；
2. `GET /user` 先验证令牌有效并打印归属账号；
3. `POST /repos/<owner>/<repo>/releases` 建发行版（tag 含 `beta` 时自动 `prerelease=true`）；
4. `POST https://uploads.github.com/.../assets?name=<文件名>` 上传 jar。

不用脚本时的 curl 备选（本机证书链要加 `--ssl-no-revoke`）：

```bash
curl --ssl-no-revoke -H "Authorization: token $TOKEN" \
  -H "Accept: application/vnd.github+json" \
  --data-binary @release.json https://api.github.com/repos/jiezhiyisichen/DFC-Map-Creation-Tool/releases
```

#### 第 5 步：建 Gitee 发行版并传 jar

**Gitee OpenAPI v5 只认 OAuth2 的 `access_token`** —— 拿账号密码做 Basic Auth 会返回
`401 Unauthorized: Access token does not exist`。账号密码只能用于 `git push` 的 HTTPS 认证，
不能用于 API。

```bash
python tools/seal_tmp/gitee_release.py "$(cat .workbuddy/memory/gitee_token.txt)"
```

- 令牌只从 `GITEE_TOKEN` 环境变量或命令行参数读，**绝不落盘、绝不写进 `.git/config`**；
- 正文文件（例如 `tools/seal_tmp/gitee_body_3x.md`）里写这次的更新说明；
- 流程：`GET /releases/tags/<tag>` → 命中就复用，否则 `POST /releases` →
  `POST /releases/{id}/attach_files`（multipart，字段名固定 `file`）；
- **脚本默认按正式版发**（`prerelease=false`）。测试版要显式设：
  ```bash
  GITEE_TAG_SUFFIX="-beta" GITEE_RELEASE_NAME="v4.0 测试版" \
    python tools/seal_tmp/gitee_release.py "$TOKEN"
  ```
  以前脚本写死 `-beta`，3.9 转正时差点让正式版在 Gitee 上挂测试标。
- ★ Gitee API 的坑：`GET /releases/tags/<tag>` 在**该 tag 没有发行版时也回 200**，
  body 是字面量 `null`。判断"已存在"必须写 `isinstance(d, dict) and "id" in d`，
  否则 `rel.get()` 直接 `AttributeError`。

Gitee 发行版页面形如 `https://gitee.com/yi-sichen-jiezhi/DFC-Map-Creation-Tool/releases/tag/v3.9`。

#### 第 6 步：回取校验（不能省）

发完 Release 后，**从公开下载地址把 jar 再下一遍**：

```bash
sha256sum 本地.jar 下载的.jar        # 必须一致
cmd //c "tools\\testmain\\run_test.bat"   # 对下载件跑，必须 SEAL OK
```

只有这一步过了才算发布成功 —— 上传过程中损坏、传错文件、传成未封印版本，都能在这里拦住。

#### 第 7 步：同步下载站

```bash
cd /e/pages-dfc-hub          # Git Bash 路径；Python 脚本里要写 E:/pages-dfc-hub
GITHUB_TOKEN=... GITEE_TOKEN=... npm run sync
npm run smoke                # 必须 ALL GREEN（含 major 徽章顺序与不变式）
git add . && git commit -F /tmp/msg.txt && git push origin main
```

★ **两个令牌必须同时给**。只给 GitHub 令牌时，匿名额度一挂，脚本会退化成"只用 Gitee"，
页面就只剩 Gitee 线路，体积与说明也一起丢了。本地同步完成后，`git push origin main`
触发站点的 GitHub Actions。

#### 第 8 步：Cloudflare Pages 自动部署（无需手工操作）

站点仓库的 `.github/workflows/deploy.yml` 会做：拉 GitHub + Gitee 两边 Release（按 tag 合并）→
生成 `assets/data/releases.json` 和 `releases.js` → 数据有变化就自动提交回仓库（提交信息带 `[skip ci]`
防死循环）→ `npm run build` 生成 `dist/` → `wrangler pages deploy dist`。

- 触发：每小时一次（`cron: 7 * * * *` UTC）、推 `main`、或 Actions 页面手动 Run workflow；
- 站点仓库需要两个 Secret：`CLOUDFLARE_API_TOKEN`（权限 **Account · Cloudflare Pages · Edit**）与
  `CLOUDFLARE_ACCOUNT_ID`；可选 Variable `CLOUDFLARE_PROJECT_NAME`（默认 `dfc-hub`）；
- Cloudflare Pages 项目名必须是 `dfc-hub`，默认域名才是 `dfc-hub.pages.dev`；
- **单文件上限 25 MB**，超了部署失败；地图整合包走 123 云盘，不放 Release / 本站。

#### 第 9 步：文档收尾

README 徽章里的版本号、`CHANGELOG.md`、官网说明文字要一起更新；确认 `git push origin main`
已把这几个改动带上。

### 10.3 本机专属坑（都实际撞过）

| 坑 | 处理 |
|---|---|
| `git commit -m "长消息"` 被引号截断 | 改用 `git commit -F 文件` |
| Git Bash heredoc 把 `\/` 转成 `//`，正则全废 | 写 JS / 正则时用脚本文件，别走 heredoc |
| `E:\pages-dfc-hub` 在工作区外，`Write`/`Edit` **报成功但不落盘** | 一律走 Bash + python，每处替换 `assert old in s` |
| Python 打不开 `/e/pages-dfc-hub` | Python 里写 `E:/pages-dfc-hub`（Git Bash 路径只给 shell 用） |
| 代理 502 / schannel 证书吊销失败 | 见 10.2 第 3 步与第 8 节 |
| 历史里曾误提交敏感内容 | 已用**删库重建**解决（旧 commit 全 404），脚本 `tools/seal_tmp/rebuild_repo.py` 可复用；本项目 GitHub 凭据**没有 `delete_repo` 权限**，删库必须在网页 Settings → Danger Zone 手动做 |
| `/contributors` 数据不刷新 | 它是异步聚合 + CDN 缓存；`GET /repos/<R>/stats/contributors` 返回 202 = 已排队重算；WebFetch 同 URL 有 15 分钟缓存，重查要换参数 |
| 网页扫描"搜不到"的假阴性 | curl 可能失败而循环读到上一次的旧文件；每页先删旧文件，再校验 `HTTP 2xx + 体积 + 对照串命中 > 0`，否则标记"下载失败，不计入结论" |

---

## 11. 下载站（dfc-hub）的标签体系

下载站**不手填标签**。它从 GitHub Release 与 Gitee 发行版的
**tag、标题、说明前三部分**自动推断四类标记。规则只有一份：
站点仓库的 `scripts/release-labels.mjs`（`sync-releases.mjs` 与 `sync-mods.mjs` 共用），
本体和附属 mod 的判定完全一致。

### 11.1 四类标记

| 类别 | 取值 | 性质 | 作用 |
|---|---|---|---|
| `channel` | `release` / `beta` / `preview` | **三选一** | 决定卡片主色与筛选 |
| `hotfix` | true / false | 叠加，任意通道 | 红色「紧急修复」 |
| `major` | true / false | 叠加，**仅限正式版** | 蓝色「重大更新」 |
| `unstable` | true / false | 叠加，任意通道 | 橙色虚线「不稳定」 |

### 11.2 通道判定（`detectChannel`）

| Tag 形态 | 归类 | 站点标识 |
|---|---|---|
| `v3.6`、`3.6`、`v1.0-release` | 正式版 | 绿 · RELEASE |
| `v3.7-beta`、`v3.7-beta.2` | 测试版 | 琥珀 · BETA |
| `v3.7-preview`、`-alpha`、`-rc`、`-snapshot`、勾了 Pre-release | 预览版 | 紫 · PREVIEW |

Tag 没写通道后缀时，再看**标题结尾**的显式措辞：`… + 测试版` / `… beta` → 测试版，
`… 预览版` / `… preview` → 预览版，其余为正式版。只认结尾，避免正文里随口提到被带偏。

### 11.3 三个叠加标签的判定

| 标签 | Tag 命中 | 标题命中 | 说明命中 |
|---|---|---|---|
| **紧急修复** `hotfix` | `v3.9.1-hotfix`、`v3.9.1-hotfix-beta`、`v3.9.1-beta-hotfix`、`v3.9.1-fix` | 含「紧急修复」或 `hotfix` | 前 200 字含「紧急修复版」或 `hotfix` |
| **重大更新** `major` | `v3.10-major`、`v3.10-major-release` | 含「重大更新」「重大版本」或 `major` | 前 200 字含「重大更新」「重大版本」 |
| **不稳定** `unstable` | `v4.0-unstable`、`v4.0-experimental`、`exp`、`nightly`、`dev`（如 `v4.0-beta-dev`） | 含「不稳定」「实验版」「实验性」或 `unstable` / `experimental` | 前 200 字含「不稳定版」「实验性版本」 |

关键约束：

- **`major` 只在 `channel === "release"` 时生效**。`v3.10-major` 打蓝标；
  `v3.10-major-beta` 因为是测试版，**不会**打标。转正时直接发正式版并在 Tag / 标题写明即可。
- `hotfix` 的说明只认「紧急修复版」这类明确措辞；普通"修复了某个崩溃"不会误判。
- `-alpha` / `-snapshot` 已算预览版通道，`unstable` 再单独叠，两个标可以同时出现。

### 11.4 徽章顺序与显示

页面上的徽章**顺序固定**（`assets/js/downloads.js`）：

```
紧急修复 → 重大更新 → 不稳定 → 通道徽章（正式版/测试版/预览版） → 最新 → 本站上传
```

示例组合：

- `v3.9`（正式版 + 重大更新）→ `重大更新` `正式版`
- `v3.9.1-hotfix`（正式版 + 紧急修复）→ `紧急修复` `正式版`
- `v3.9.1-hotfix-beta`（测试版 + 紧急修复）→ `紧急修复` `测试版`
- `v4.0-beta-unstable`（测试版 + 不稳定）→ `不稳定` `测试版`

筛选 URL 互相叠加：`?nature=hotfix&channel=beta`、`?nature=major`、`?nature=unstable`。
旧的 `?hotfix=1` 仍然兼容。Release 标题开头重复的 tag 会被 `displayName()` 剥掉，不会显示两遍。

### 11.5 数据字段与验证

`sync-releases` 产出的数据里能直接核对：

```jsonc
{
  "counts": { "all": 17, "release": 6, "beta": 11, "preview": 0,
              "hotfix": 2, "major": 1, "unstable": 0 },
  "latest": {
    "release": { "tag": "v3.9", "channel": "release",
                 "hotfix": false, "major": true, "unstable": false,
                 "name": "v3.9 正式版 · 重大更新", "...": "..." }
  }
}
```

同步前后各跑一次：

```bash
npm run sync     # 终端会打印"[sync] 识别到 N 个重大更新版本 …"
npm run smoke    # 必须 ALL GREEN
```

`smoke-downloads.mjs` 会盯死这些不变式：

- 至少识别出一个 `major`，且**所有 major 的 channel 都是 release**；
- 最新正式版本身带 major 徽章；
- 页面渲染出 `badge--major` 与文案 `重大更新`，且**排在通道徽章之前**；
- `?nature=major` 结果里不含 beta 徽章；
- 默认主下载地址是 Gitee、GitHub 作为备用按钮；只有 Gitee 有时不凭空出现备用按钮。

### 11.6 附件与双源镜像

- 工具只认 `.jar`；`-sources.jar` / `-javadoc.jar` / `-dev.jar`、名字带 `src`/`源码` 的压缩包、
  Gitee 自动生成的源码包（URL 含 `/archive/refs/`）会被丢弃。
- GitHub 与 Gitee 的发行版**按 tag 合并**：同一个 jar 会挂上 `mirrors.gitee` 线路，
  站点上显示「线路 Gitee」并给「GitHub 备用」按钮；两边版本取并集。
- 后台手工上传的本地包在 `public/downloads/`，条目带 `LOCAL` 标记、不显示 GitHub 链接；
  Cloudflare Pages 单文件上限 25 MB。

---

## 附：检查清单（照着打勾就不会漏）

**上传前**
- [ ] `git config user.name / user.email` 已设
- [ ] `.gitignore` 已覆盖 `build/`、`.gradle/`、`run/`、`logs/`、IDE 文件
- [ ] `!gradle/wrapper/gradle-wrapper.jar` 例外规则已加
- [ ] 敏感信息自查无命中（令牌 / 密码 / 密钥）
- [ ] 无 >100 MB 单文件
- [ ] 平台建仓时**没有**勾选 README 初始化

**认证**
- [ ] GitHub：Token 勾了 `repo`（或已配 SSH）
- [ ] Gitee：私人令牌勾了 `projects`（或已配 SSH）
- [ ] 令牌已存进凭据管理器 / 密码管理器，**没有**写进代码或 remote URL

**推送后**
- [ ] 网页上能看到全部文件，`build/` 之类的没被带上去
- [ ] 提交记录里的作者名/邮箱正确
- [ ] 默认分支与本地一致（`main`）
- [ ] Release 附件已上传（如果这次是发版）

**发版与下载站**
- [ ] 四道校验全过：stackmap OK / `SEAL OK` / 自测 ALL GREEN / seal self-check OK
- [ ] 提交用 `git commit -F 文件`，没有用会截断的 `-m "长消息"`
- [ ] 先把代码和 tag 推到两个平台，再建 Release
- [ ] GitHub Release 与 Gitee 发行版都建了；测试版给了 `GITEE_TAG_SUFFIX="-beta"`
- [ ] 从**公开下载地址**回取 jar 比对 sha256，并对下载件跑 TestMain = `SEAL OK`
- [ ] 下载站同步时 `GITHUB_TOKEN` 与 `GITEE_TOKEN` **同时**提供，`npm run smoke` ALL GREEN
- [ ] 打了「重大更新」的版本**确实是正式版**（major 不能挂在 beta 上）
- [ ] README 徽章版本号 / CHANGELOG / 官网说明已同步

# OpenHarmony 平台壳（待生成）

当前仓库**尚未提交 OHOS 原生壳源码**。原因：OHOS 壳必须由社区 CPF-Flutter SDK 的 `flutter create --platforms=ohos` 生成，依赖 DevEco Studio / OHOS SDK；本项目当前验证环境（Linux x86_64）未安装该工具链，手工拼装 `hvigorfile.ts` / `build-profile.json5` / `EntryAbility.ets` 等文件无法验证可构建性，因此不提交未经验证的伪壳。

## 补齐步骤（在具备 CPF-Flutter 环境时执行）

1. 安装 CPF-Flutter `3.47.9+ohos-1.0.0`（GitCode `CPF-Flutter/flutter_flutter`）与 DevEco Studio / 对应 OHOS SDK。
2. 在临时目录生成 OHOS 壳：

   ```bash
   <cpf-flutter>/bin/flutter create --platforms=ohos --org com.yanliu --project-name yanting <tmp-dir>
   ```

3. 将 `<tmp-dir>/ohos` 复制到本目录 `platforms/ohos/`（保持 `oh-package.json5`、`build-profile.json5`、`hvigorfile.ts`、`entry/src/main/ets/` 等源码；不要复制 `oh_modules/`、`build/`、`.hvigor/`、`local.properties`，这些已在根 `.gitignore` 中忽略）。
4. 回到仓库根目录执行 `scripts/activate_platforms.sh`，然后按 `docs/Spike报告.md` 逐项验证构建与真机运行，再把结论写回 Spike 报告与迁移进度快照。

在 OHOS 壳补齐并验证前，CI 的 Android 构建检查与三端能力矩阵中的 OHOS 行均按「未验证」处理。

# NCGame 任务记录

## 2026-11-28 厨神(ChefM)箱子刷新漏洞修复 + 任务随机化

### 需求1 准备阶段跨阶段搬空物资箱后箱子不再刷新

- 现象: 准备阶段打开物资箱(GUI 可开但物品点不动, PrepareListener 在非 PLAYING 时 cancel 所有 InventoryClick), 一直开到准备结束, 开局瞬间把箱子搬空, 关闭后箱子永不刷新
- 根因链:
  1. ChefMGame.onInventoryOpen/onInventoryClose 首行 `isGameActive(this)` 为 false 直接 return, 准备阶段开箱不拍快照 chestSnapshots、不记 chestViewers
  2. GamePlayingTask 构造先 setCurrentStatus(PLAYING) 再调 start(), 此时旧 GUI 仍开着, 点击不再被 cancel, 整箱可搬走
  3. 关箱时 chestViewers=0 → left=-1 → else 分支, chestSnapshots.remove(loc) 为 null → snapshot==null → 不 refillChest
- 修复(联动两处, ChefMGame.java):
  - onInventoryOpen: 物资箱快照/viewers 维护移到 isGameActive 判断之前, 准备阶段开箱也拍快照; 熔炉逻辑仍在状态检查之后(行为不变)
  - onInventoryClose: 物资箱 viewers 递减+内容比对刷新同样移到状态检查之前; 熔炉逻辑不变
  - start(): 对所有存活玩家先 player.closeInventory(), 开局瞬间强制关掉准备阶段残留的箱子/熔炉 GUI, 堵死"瞬间搬箱", 所有人重新打开箱子走正常快照流程
- 影响: 箱子快照生命周期与游戏状态解耦, 多人同时开箱(旧逻辑已支持)不受影响; 游戏结束后 end() 已清空 chestConfigMap, 关箱不会误刷新

### 需求2 每回合从任务池随机抽取 8 个打乱顺序

- 原: tasks 按 chefm.yml 顺序全量加载, 所有任务直接当目标
- 修复:
  - ChefMConfig 新增 getTaskCount(), 读 game.task-count 默认 8
  - ChefMGame 构造函数: getTasks() 后 Collections.shuffle 全部打乱, 截取前 min(task-count, 总数) 个, Math.max(0,...) 防 task-count 配负数时 subList 越界炸服
  - 本回合所有玩家共用同一 tasks 列表(同一套随机目标), 排名按 taskIndex+scores 不受影响
  - getTasks() 对 matchMaterial 为 null 的任务 log warning 并跳过, 防止 getTaskItem 里 new ItemStack(null) NPE 炸 prepare
- 扩展方式: chefm.yml game.tasks 下追加 13, 14... 即可, 每回合自动随机抽 8 个
- 默认任务池扩到 12 个(生猪排/生牛肉/生鸡肉/生羊肉/生兔肉/熟猪排/熟牛排/烤鸡肉/熟羊肉/烤兔肉/面包/曲奇饼), 材质全部用 1.12.2 有效名; 原 PORKCHOP 是 1.13+ 名(1.12.2 为 PORK), 已修正
- 注意: 服务器 plugins/NCGame/games/chefm.yml 是首次生成的旧文件, 需手动同步本次模板改动(task-count/任务池/材质名)

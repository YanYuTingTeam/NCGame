package cn.nanchi765.ncgame.game;

import cn.nanchi765.ncgame.NCGame;
import cn.nanchi765.ncgame.config.game.ChefMConfig;
import cn.nanchi765.ncgame.manager.GameManager;
import cn.nanchi765.ncgame.utils.GameUtils;
import cn.nanchi765.ncgame.utils.RankUtils;
import lombok.Getter;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.block.Furnace;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;

import static cn.nanchi765.ncgame.utils.GameUtils.isGameActive;

public class ChefMGame implements Listener, IMinigame {

    // ==================== 常量 ====================

    private static final String ANIMAL_NAME_PREFIX = "chef_";
    private static final int CHEF_SWORD_SLOT = 0;
    private static final int TASK_DISPLAY_SLOT = 8;
    private static final long ANIMAL_SPAWN_INTERVAL = 20L;
    private static final int ANIMAL_SPAWN_BATCH = 3;

    // ==================== 字段 ====================

    private final JavaPlugin plugin;
    private final GameManager gameManager;
    @Getter
    private final ChefMConfig config;
    private final List<ChefMConfig.Task> tasks;
    private final List<ChefMConfig.ChestConfig> chestConfigs;
    private final Map<Player, Integer> scores = new HashMap<>();
    private final Map<Player, Integer> taskIndex = new HashMap<>();
    private final Map<Location, Player> furnaceUsers = new HashMap<>();
    private final Map<Location, ChefMConfig.ChestConfig> chestConfigMap = new HashMap<>();
    private final Map<Location, ItemStack[]> chestSnapshots = new HashMap<>();
    private final Map<Location, Integer> chestViewers = new HashMap<>();
    private final Random random = new Random();
    private BukkitTask animalSpawnTask;


    public ChefMGame(JavaPlugin plugin, ChefMConfig config) {
        this.plugin = plugin;
        this.config = config;
        this.gameManager = NCGame.getInstance().getGameManager();
        List<ChefMConfig.Task> allTasks = config.getTasks();
        Collections.shuffle(allTasks);
        int count = Math.max(0, Math.min(config.getTaskCount(), allTasks.size()));
        this.tasks = new ArrayList<>(allTasks.subList(0, count));
        this.chestConfigs = config.getChestConfigs();
    }

    @Override
    public void prepare() {
        Location spawn = config.getSpawnLocation();
        if (spawn == null) {
            plugin.getLogger().severe("厨神出生点未配置，游戏取消");
            return;
        }

        spawnVillagers();
        setupAllChests();

        for (Player p : gameManager.getAlivePlayers()) {
            p.teleport(spawn);
            scores.put(p, 0);
            taskIndex.put(p, 0);
        }

        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @Override
    public void start() {
        for (Player player : gameManager.getAlivePlayers()) {
            // 准备阶段开着箱子/熔炉的界面跨入游戏,开局先关闭,防止瞬间搬空物资
            player.closeInventory();
            player.getInventory().setItem(CHEF_SWORD_SLOT, getChefSword());
            player.getInventory().setItem(TASK_DISPLAY_SLOT, getTaskItem(player));
            int idx = taskIndex.getOrDefault(player, 0);
            if (idx < tasks.size()) {
                ChefMConfig.Task task = tasks.get(idx);
                player.sendTitle("§e§l开始！",
                        "§b下一个烹饪目标 §c§l" + task.getDisplayName() + " §b!",
                        10, 80, 10);
            }
        }
        startAnimalSpawning();
    }

    @Override
    public void end() {
        furnaceUsers.clear();
        chestConfigMap.clear();
        chestSnapshots.clear();
        chestViewers.clear();
        if (animalSpawnTask != null) {
            animalSpawnTask.cancel();
            animalSpawnTask = null;
        }
        clearChefAnimals();
        announceResults();
        HandlerList.unregisterAll(this);
    }

    private void clearChefAnimals() {
        World world = config.getWorld();
        if (world == null) return;
        for (Entity entity : world.getEntities()) {
            String name = entity.getCustomName();
            if (name != null && name.startsWith(ANIMAL_NAME_PREFIX)) {
                entity.remove();
            }
        }
    }

    private void spawnVillagers() {
        for (Location loc : config.getVillagerLocations()) {
            if (loc == null) continue;
            Villager villager = (Villager) loc.getWorld().spawnEntity(loc, EntityType.VILLAGER);
            villager.setRemoveWhenFarAway(false);
            villager.setAdult();
            villager.setCustomName("§2§l美食家");
        }
    }

    private void startAnimalSpawning() {
        RegionBounds bounds = RegionBounds.from(config.getAnimalRegionPos1(), config.getAnimalRegionPos2());
        if (bounds == null) return;
        Map<String, Integer> targets = config.getAnimals();
        int total = 0;
        for (int count : targets.values()) total += count;
        if (total <= 0) return;

        animalSpawnTask = new BukkitRunnable() {
            @Override
            public void run() {
                if (!isGameActive(ChefMGame.this)) {
                    cancel();
                    return;
                }
                Map<EntityType, Integer> current = countChefAnimals(bounds);
                int spawned = 0;
                for (Map.Entry<String, Integer> entry : targets.entrySet()) {
                    if (spawned >= ANIMAL_SPAWN_BATCH) break;
                    EntityType type;
                    try {
                        type = EntityType.valueOf(entry.getKey());
                    } catch (IllegalArgumentException e) {
                        continue;
                    }
                    int need = entry.getValue() - current.getOrDefault(type, 0);
                    for (int i = 0; i < need && spawned < ANIMAL_SPAWN_BATCH; i++) {
                        spawnAnimal(bounds, type);
                        spawned++;
                    }
                }
                if (spawned == 0) cancel();
            }
        }.runTaskTimer(plugin, ANIMAL_SPAWN_INTERVAL, ANIMAL_SPAWN_INTERVAL);
    }

    private Map<EntityType, Integer> countChefAnimals(RegionBounds bounds) {
        Map<EntityType, Integer> counts = new HashMap<>();
        for (Entity entity : bounds.getNearbyEntities()) {
            if (!entity.isValid() || entity.isDead()) continue;
            String name = entity.getCustomName();
            if (name != null && name.startsWith(ANIMAL_NAME_PREFIX)) {
                counts.merge(entity.getType(), 1, Integer::sum);
            }
        }
        return counts;
    }

    private void spawnAnimal(RegionBounds bounds, EntityType type) {
        Location loc = bounds.randomLocation(random);
        Entity entity = bounds.world.spawnEntity(loc, type);
        entity.setCustomName(ANIMAL_NAME_PREFIX + type.name().toLowerCase());
        entity.setCustomNameVisible(false);
    }

    private void setupAllChests() {
        for (ChefMConfig.ChestConfig cc : chestConfigs) {
            Location loc = cc.location;
            Block block = loc.getBlock();
            block.setType(Material.CHEST);

            if (!(block.getState() instanceof Chest)) continue;
            Chest chest = (Chest) block.getState();

            org.bukkit.material.Chest chestData = (org.bukkit.material.Chest) chest.getData();
            chestData.setFacingDirection(cc.facing);
            chest.setData(chestData);
            chest.update();
            chestConfigMap.put(loc, cc);
            refillChest(cc, chest.getBlockInventory());
        }
    }

    private ItemStack getChefSword() {
        ItemStack sword = new ItemStack(Material.IRON_SWORD);
        ItemMeta meta = sword.getItemMeta();
        meta.setDisplayName(ChatColor.GREEN + "厨刀");
        meta.spigot().setUnbreakable(true);
        sword.setItemMeta(meta);
        return sword;
    }

    // ==================== 煤炭补充 ====================

    private void ensureFurnaceCoal(Furnace furnace) {
        furnace.getInventory().setFuel(new ItemStack(Material.COAL, 64));
        furnace.update(true);
    }

    // ==================== 箱子逻辑 ====================

    private void refillChest(ChefMConfig.ChestConfig cc, Inventory inv) {
        if (cc.items.isEmpty()) return;
        int amount = cc.amountMin + random.nextInt(cc.amountMax - cc.amountMin + 1);
        inv.clear();

        List<Integer> emptySlots = new ArrayList<>();
        for (int i = 0; i < inv.getSize(); i++) {
            if (inv.getItem(i) == null || inv.getItem(i).getType() == Material.AIR) {
                emptySlots.add(i);
            }
        }
        Collections.shuffle(emptySlots);

        int toPlace = Math.min(amount, emptySlots.size());
        for (int i = 0; i < toPlace; i++) {
            ItemStack item = cc.items.get(random.nextInt(cc.items.size())).clone();
            inv.setItem(emptySlots.get(i), item);
        }
    }

    private ItemStack getTaskItem(Player p) {
        int idx = taskIndex.getOrDefault(p, 0);
        if (idx >= tasks.size()) {
            return new ItemStack(Material.AIR);
        }
        ChefMConfig.Task task = tasks.get(idx);
        ItemStack displayItem = new ItemStack(task.material);
        ItemMeta meta = displayItem.getItemMeta();
        meta.setDisplayName(ChatColor.RESET + task.getDisplayName());
        meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        displayItem.setItemMeta(meta);
        displayItem.addUnsafeEnchantment(Enchantment.DURABILITY, 1);
        return displayItem;
    }

    // ==================== 结算 ====================

    private void announceResults() {
        List<Player> sorted = new ArrayList<>(scores.keySet());
        sorted.sort((a, b) -> {
            int idxA = taskIndex.getOrDefault(a, 0);
            int idxB = taskIndex.getOrDefault(b, 0);
            if (idxB != idxA) return idxB - idxA;
            return scores.getOrDefault(b, 0) - scores.getOrDefault(a, 0);
        });

        Map<Player, Long> keys = new HashMap<>();
        for (Player p : sorted) {
            long idx = taskIndex.getOrDefault(p, 0);
            keys.put(p, idx * 1000000L + scores.getOrDefault(p, 0));
        }

        Map<Player, Integer> playerRank = RankUtils.buildCompetitionRanking(sorted,
                Comparator.comparingLong((Player p) -> keys.get(p)).reversed());

        Map<Player, Integer> scoreAdd = RankUtils.calculateScores(playerRank);

        if (plugin instanceof NCGame) {
            NCGame ncGame = (NCGame) plugin;
            scoreAdd.forEach(ncGame::addScore);
        }

        for (Player p : gameManager.getAlivePlayers()) {
            int myScore = scores.getOrDefault(p, 0);
            int myRank = playerRank.getOrDefault(p, 0);
            int myAdd = scoreAdd.getOrDefault(p, 0);
            String addMsg = myAdd > 0 ? " (+" + myAdd + "积分)" : "";
            p.sendMessage(ChatColor.GREEN + "你获得了 " + myScore + " 分，第 " + myRank + " 名！" + addMsg);
        }

        RankUtils.broadcastLeaderboard("厨神", playerRank, scoreAdd);
    }

    // ==================== 事件处理 ====================

    @EventHandler
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        Entity entity = event.getEntity();
        // 村民永远无敌
        if (entity instanceof Villager) {
            event.setCancelled(true);
            return;
        }
        if (entity instanceof ItemFrame) {
            event.setCancelled(true);
            return;
        }

        if (!isGameActive(this)) {
            event.setCancelled(true);
            return;
        }

        // 游戏中：玩家不可被任何东西伤害
        if (entity instanceof Player) {
            event.setCancelled(true);
            return;
        }

        // 游戏中：仅存活玩家可造成伤害（允许攻击动物）
        if (event.getDamager() instanceof Player) {
            Player player = (Player) event.getDamager();
            event.setCancelled(!GameUtils.isAlive(player));
            return;
        }

        event.setCancelled(true);
    }

    @EventHandler
    public void onDamage(EntityDamageEvent event) {
        if (!isGameActive(this)) return;
        if (event instanceof EntityDamageByEntityEvent) return;
        event.setCancelled(true);
    }

    // 背包锁定
    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        Player player = (Player) event.getWhoClicked();
        if (event.getClick() == ClickType.NUMBER_KEY && (event.getHotbarButton() == TASK_DISPLAY_SLOT || event.getHotbarButton() == CHEF_SWORD_SLOT)) {
            event.setCancelled(true);
            return;
        }
        ItemStack item = event.getCurrentItem();
        if (item == null) return;
        // 锁定任务展示格
        if (item.isSimilar(getTaskItem(player)) || item.isSimilar(getChefSword())) {
            event.setCancelled(true);
            return;
        }
        if (event.getClickedInventory() == null) return;

        // 禁止从熔炉燃料槽取出煤炭
        if (event.getClickedInventory().getHolder() instanceof Furnace && event.getSlot() == 1) {
            if (item.getType() == Material.COAL) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player)) return;

        // 物资箱的快照与人数不依赖游戏状态:准备阶段打开的箱子若不拍快照,
        // 开局瞬间搬空后关闭时因快照缺失将永远不再刷新
        if (event.getInventory().getHolder() instanceof Chest) {
            Chest chest = (Chest) event.getInventory().getHolder();
            Location loc = chest.getBlock().getLocation();
            if (chestConfigMap.containsKey(loc)) {
                int viewers = chestViewers.getOrDefault(loc, 0);
                // 只有第一个打开的人拍快照,后面的人打开时不覆盖
                if (viewers == 0) chestSnapshots.put(loc, event.getInventory().getContents().clone());
                chestViewers.put(loc, viewers + 1);
            }
        }

        if (!isGameActive(this)) return;

        if (event.getInventory().getHolder() instanceof Furnace) {
            Furnace furnace = (Furnace) event.getInventory().getHolder();
            Location loc = furnace.getBlock().getLocation();
            Player player = (Player) event.getPlayer();
            if (!GameUtils.isAlive(player) || player.getGameMode() == GameMode.SPECTATOR) {
                event.setCancelled(true);
                return;
            }

            // 打开熔炉时确保有煤炭
            ensureFurnaceCoal(furnace);

            // 熔炉锁定逻辑
            if (config.isFurnaceLockEnabled()) {
                Player currentUser = furnaceUsers.get(loc);
                if (currentUser != null && currentUser.isOnline() && !currentUser.equals(event.getPlayer())) {
                    event.setCancelled(true);
                    event.getPlayer().sendMessage(config.getFurnaceLockMessage());
                    return;
                }
                furnaceUsers.put(loc, (Player) event.getPlayer());
            }
            event.getPlayer().sendMessage("§e你占用了一个熔炉...");
        }
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player)) return;

        // 箱子关闭:与 open 一致不依赖游戏状态,内容变化则立即刷新
        Inventory inv = event.getInventory();
        if (inv.getHolder() instanceof Chest) {
            Chest chest = (Chest) inv.getHolder();
            Location loc = chest.getBlock().getLocation();
            ChefMConfig.ChestConfig cc = chestConfigMap.get(loc);
            if (cc != null) {
                int left = chestViewers.getOrDefault(loc, 0) - 1;
                if (left > 0) {
                    // 还有人开着这个箱子,只减少人数,不删快照也不刷新
                    chestViewers.put(loc, left);
                } else {
                    chestViewers.remove(loc);
                    ItemStack[] snapshot = chestSnapshots.remove(loc);
                    if (snapshot != null && !contentsEqual(snapshot, inv.getContents())) refillChest(cc, inv);
                }
            }
        }

        if (!isGameActive(this)) return;

        // 熔炉关闭：释放锁定 + 补充煤炭
        if (event.getInventory().getHolder() instanceof Furnace) {
            Furnace furnace = (Furnace) event.getInventory().getHolder();
            Location loc = furnace.getBlock().getLocation();
            Player currentUser = furnaceUsers.get(loc);
            if (currentUser != null && currentUser.equals(event.getPlayer())) {
                furnaceUsers.remove(loc);
            }
            // 关闭时补充煤炭
            ensureFurnaceCoal(furnace);
            event.getPlayer().sendMessage("§e你离开了熔炉,其他人可以使用它.");
        }
    }

    private boolean contentsEqual(ItemStack[] a, ItemStack[] b) {
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            ItemStack ai = a[i];
            ItemStack bi = b[i];
            if (ai == null && bi == null) continue;
            if (ai == null || bi == null) return false;
            if (ai.getType() != bi.getType() || ai.getAmount() != bi.getAmount()) return false;
        }
        return true;
    }

    // 阻止丢弃物品
    @EventHandler
    public void onPlayerDropItem(PlayerDropItemEvent event) {
        if (!isGameActive(this)) return;

        ItemStack dropStack = event.getItemDrop().getItemStack();
        if (dropStack == null) return;

        // 阻止丢弃厨刀
        if (dropStack.isSimilar(getChefSword())) {
            event.setCancelled(true);
            return;
        }

        // 阻止任务物品
        if (dropStack.isSimilar(getTaskItem(event.getPlayer()))) {
            event.setCancelled(true);
        }
    }


    @EventHandler
    public void onEntityDeath(EntityDeathEvent event) {
        if (!isGameActive(this)) return;
        if (animalSpawnTask != null && !animalSpawnTask.isCancelled()) return;

        Entity entity = event.getEntity();
        if (!(entity instanceof Animals)) return;
        String customName = entity.getCustomName();
        if (customName == null || !customName.startsWith(ANIMAL_NAME_PREFIX)) return;

        EntityType type = entity.getType();
        Integer targetCount = config.getAnimals().get(type.name());
        if (targetCount == null) return;

        // 延迟 1 tick 补充动物
        new BukkitRunnable() {
            @Override
            public void run() {
                if (!isGameActive(ChefMGame.this)) return;

                RegionBounds bounds = RegionBounds.from(
                        config.getAnimalRegionPos1(), config.getAnimalRegionPos2());
                if (bounds == null) return;

                long current = bounds.getNearbyEntities().stream()
                        .filter(e -> e.getType() == type
                                && e.isValid() && !e.isDead()
                                && e.getCustomName() != null
                                && e.getCustomName().startsWith(ANIMAL_NAME_PREFIX))
                        .count();

                int need = targetCount - (int) current;
                for (int i = 0; i < need; i++) {
                    Location loc = bounds.randomLocation(random);
                    Entity newEntity = bounds.world.spawnEntity(loc, type);
                    newEntity.setCustomName(ANIMAL_NAME_PREFIX + type.name().toLowerCase());
                    newEntity.setCustomNameVisible(false);
                }
            }
        }.runTask(plugin);
    }

    @EventHandler
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        if (!isGameActive(this)) return;

        Player player = event.getPlayer();
        if (!GameUtils.isAlive(player)) return;
        if (!(event.getRightClicked() instanceof Villager)) return;

        event.setCancelled(true);

        int idx = taskIndex.getOrDefault(player, 0);
        if (idx >= tasks.size()) {
            player.sendMessage(ChatColor.RED + "你已经完成了所有任务！");
            return;
        }

        ChefMConfig.Task task = tasks.get(idx);
        int totalCount = countMaterialInInventory(player, task.material);

        if (totalCount < task.amount) {
            player.sendMessage(ChatColor.RED + "你需要 " + task.amount
                    + " 个 " + task.getDisplayName() + " 来完成此任务");
            return;
        }

        // 消耗材料 -> 加分 -> 推进任务
        removeFromInventory(player, task.material, task.amount);
        player.updateInventory();

        int currentScore = scores.getOrDefault(player, 0) + task.amount;
        scores.put(player, currentScore);
        taskIndex.put(player, idx + 1);

        player.sendMessage("§a美食家非常满意,你获得了1个赞 ！");
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);

        String completeMsg = ChatColor.GREEN + player.getName() + " "
                + ChatColor.AQUA + "完成了 " + ChatColor.RED + task.getDisplayName()
                + ChatColor.AQUA + "！";

        player.getInventory().setItem(TASK_DISPLAY_SLOT, getTaskItem(player));

        for (Player p : gameManager.getPlayers()) {
            p.sendTitle("", completeMsg, 10, 70, 10);
        }
    }

    @Override
    public void eliminatePlayer(Player player) {
        gameManager.eliminatePlayer(player);
    }

    private int countMaterialInInventory(Player player, Material material) {
        int total = 0;
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            if (i == TASK_DISPLAY_SLOT) continue;
            ItemStack stack = inv.getItem(i);
            if (stack != null && stack.getType() == material) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    private void removeFromInventory(Player player, Material material, int amount) {
        int remaining = amount;
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getSize() && remaining > 0; i++) {
            if (i == TASK_DISPLAY_SLOT) continue;
            ItemStack stack = inv.getItem(i);
            if (stack != null && stack.getType() == material) {
                int remove = Math.min(stack.getAmount(), remaining);
                stack.setAmount(stack.getAmount() - remove);
                remaining -= remove;
            }
        }
    }

    // ==================== 区域辅助类 ====================

    private static class RegionBounds {
        final World world;
        final double minX, maxX, minY, maxY, minZ, maxZ;

        private RegionBounds(Location pos1, Location pos2) {
            this.world = pos1.getWorld();
            this.minX = Math.min(pos1.getX(), pos2.getX());
            this.maxX = Math.max(pos1.getX(), pos2.getX());
            this.minY = Math.min(pos1.getY(), pos2.getY());
            this.maxY = Math.max(pos1.getY(), pos2.getY());
            this.minZ = Math.min(pos1.getZ(), pos2.getZ());
            this.maxZ = Math.max(pos1.getZ(), pos2.getZ());
        }

        static RegionBounds from(Location pos1, Location pos2) {
            if (pos1 == null || pos2 == null || pos1.getWorld() == null) return null;
            return new RegionBounds(pos1, pos2);
        }

        Location randomLocation(Random random) {
            return new Location(world,
                    minX + random.nextDouble() * (maxX - minX),
                    minY + random.nextDouble() * (maxY - minY),
                    minZ + random.nextDouble() * (maxZ - minZ));
        }

        Collection<Entity> getNearbyEntities() {
            Location center = new Location(world,
                    (minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2);
            double dx = (maxX - minX) / 2 + 1;
            double dy = (maxY - minY) / 2 + 1;
            double dz = (maxZ - minZ) / 2 + 1;
            return world.getNearbyEntities(center, dx, dy, dz);
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        if (!isGameActive(this)) return;
        Player player = event.getPlayer();
        if (!GameUtils.isAlive(player)) return;
        if (event.getTo().getY() < 0) {
            Location spawn = config.getSpawnLocation();
            if (spawn != null) {
                player.teleport(spawn);
            }
        }
    }

    // 破坏画或展示框
    @EventHandler
    public void onEntityDestroy(HangingBreakByEntityEvent event) {
        Entity entity = event.getEntity();
        Entity player = event.getRemover();

        if (!(entity instanceof Painting || entity instanceof ItemFrame && player instanceof Player))
            return;
        if (Bukkit.getPlayer(player.getUniqueId()).getGameMode() == GameMode.CREATIVE)
            return;

        event.setCancelled(true);
    }
}

package cn.nanchi765.ncgame.game;

import cn.nanchi765.ncgame.NCGame;
import cn.nanchi765.ncgame.config.game.CleanupConfig;
import cn.nanchi765.ncgame.manager.GameManager;
import cn.nanchi765.ncgame.utils.GameUtils;
import cn.nanchi765.ncgame.utils.RankUtils;
import lombok.Getter;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;

public class CleanupGame implements Listener, IMinigame {

    private final JavaPlugin plugin;
    private final GameManager gameManager;
    @Getter
    private final CleanupConfig config;
    private final Map<Player, Integer> blockCounts = new HashMap<>();
    private static final Set<Material> ATTACHED_PLANTS = EnumSet.of(
            Material.RED_MUSHROOM, Material.BROWN_MUSHROOM, Material.RED_ROSE, Material.YELLOW_FLOWER,
            Material.LONG_GRASS, Material.SAPLING, Material.CROPS, Material.CARROT, Material.POTATO,
            Material.SUGAR_CANE_BLOCK, Material.TORCH, Material.NETHER_WARTS, Material.WATER_LILY,
            Material.PUMPKIN_STEM, Material.MELON_STEM, Material.DEAD_BUSH);

    public CleanupGame(JavaPlugin plugin, CleanupConfig config) {
        this.plugin = plugin;
        this.config = config;
        this.gameManager = NCGame.getInstance().getGameManager();
        for (Player p : gameManager.getPlayers()) {
            blockCounts.put(p, 0);
        }
    }

    @Override
    public void prepare() {
        Location spawn = config.getSpawnLocation();
        if (spawn == null) {
            plugin.getLogger().severe("大扫除出生点未配置，游戏取消");
            return;
        }

        for (Player p : gameManager.getAlivePlayers()) {
            p.teleport(spawn);
        }

        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    private ItemStack createItem(Material material, String name) {
        ItemStack item = new ItemStack(material, 1);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        meta.spigot().setUnbreakable(true);
        item.setItemMeta(meta);
        return item;
    }

    @Override
    public void start() {
        // 发放工具
        ItemStack shears = createItem(config.getShearsMaterial(), config.getShearsName());
        ItemStack axe = createItem(config.getAxeMaterial(), config.getAxeName());
        ItemStack shovel = createItem(config.getShovelMaterial(), config.getShovelName());

        for (Player player : gameManager.getAlivePlayers()) {
            player.setGameMode(GameMode.SURVIVAL);
            player.getInventory().setItem(0, shears);
            player.getInventory().setItem(1, axe);
            player.getInventory().setItem(2, shovel);
        }
    }

    @Override
    public void end() {
        // 按破坏数量排序：多的在前，数量相同并列
        Map<Player, Integer> playerRank = RankUtils.buildCompetitionRanking(
                new ArrayList<>(blockCounts.keySet()),
                Comparator.comparing((Player p) -> blockCounts.getOrDefault(p, 0)).reversed()
        );

        Map<Player, Integer> scoreAdd = RankUtils.calculateScores(playerRank);

        if (plugin instanceof NCGame) {
            NCGame ncGame = (NCGame) plugin;
            for (Map.Entry<Player, Integer> entry : scoreAdd.entrySet()) {
                ncGame.addScore(entry.getKey(), entry.getValue());
            }
        }


        Bukkit.broadcastMessage(" ");
        int count = 0;
        for (Map.Entry<Player, Integer> entry : playerRank.entrySet()) {
            if (count >= 4) break;
            Player p = entry.getKey();
            int r = entry.getValue();
            int add = scoreAdd.getOrDefault(p, 0);
            int blocks = blockCounts.getOrDefault(p, 0);
            Bukkit.broadcastMessage("第" + r + "名：" + ChatColor.WHITE + p.getName() + " (破坏 " + blocks + " 块) (+" + add + "积分)");
            count++;
        }

        HandlerList.unregisterAll(this);
    }

    @EventHandler
    public void onBlockBreak(BlockBreakEvent event) {
        if (!GameUtils.isGameActive(this)) {
            event.setCancelled(true);
            return;
        }
        Player player = event.getPlayer();
        if (!GameUtils.isAlive(player)) {
            event.setCancelled(true);
            return;
        }

        // 高度限制：低于或等于配置的 Y 轴禁止破坏
        int limitY = config.getBreakLimitY();
        if (limitY >= 0 && event.getBlock().getY() <= limitY) {
            event.setCancelled(true);
            if (config.isDebugEnabled()) {
                player.sendMessage("§c此高度禁止破坏 (Y ≤ " + limitY + ")");
            }
            return;
        }

        Material type = event.getBlock().getType();
        if (!config.getBreakableBlocks().contains(type.name())) {
            if (config.isDebugEnabled()) {
                player.sendMessage("§c无法破坏: " + type.name());
            }
            event.setCancelled(true);
        } else {
            Block above = event.getBlock().getRelative(BlockFace.UP);
            if (ATTACHED_PLANTS.contains(above.getType())) {
                above.breakNaturally();
            }
            event.setDropItems(false);
            blockCounts.merge(player, 1, Integer::sum);
            player.sendTitle("", ChatColor.GREEN + "你获得了 " + ChatColor.YELLOW + "1" + ChatColor.GREEN + " 分。", 5, 20, 5);
        }
    }

    @EventHandler
    public void onDamage(EntityDamageEvent event) {
        if (GameUtils.isGameActive(this)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        GameManager gm = NCGame.getInstance().getGameManager();
        if (gm.getCurrentGame() != this) return;
        if (event.getClickedBlock() == null) return;
        if (event.getClickedBlock().getType() == Material.FLOWER_POT) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        if (!GameUtils.isGameActive(this)) return;
        if (event.getTo().getY() < 0) {
            event.setTo(config.getSpawnLocation());
        }
    }

    /**
     * 淘汰玩家
     */
    @Override
    public void eliminatePlayer(Player player) {
        gameManager.eliminatePlayer(player);
    }
}
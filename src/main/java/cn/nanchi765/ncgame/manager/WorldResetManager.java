package cn.nanchi765.ncgame.manager;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;

public class WorldResetManager {

    private final JavaPlugin plugin;
    private final File backupFolder;

    public WorldResetManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.backupFolder = new File(plugin.getDataFolder(), "world_backups");
        if (!backupFolder.exists()) backupFolder.mkdirs();
    }

    private Path worldDirectory(World world, String worldName) throws IOException {
        File root = Bukkit.getWorldContainer().getCanonicalFile();
        File folder = world == null ? new File(root, worldName) : world.getWorldFolder();
        Path live = folder.getCanonicalFile().toPath();
        Path backups = backupFolder.getCanonicalFile().toPath();
        if (live.equals(root.toPath()) || !live.startsWith(root.toPath())
                || backups.startsWith(live) || live.startsWith(backups)) {
            throw new IOException("无效的世界目录");
        }
        return live;
    }

    private Path backupDirectory(String worldName) throws IOException {
        Path root = backupFolder.getCanonicalFile().toPath();
        Path backup = new File(backupFolder, worldName).getCanonicalFile().toPath();
        if (backup.equals(root) || !backup.startsWith(root)) throw new IOException("无效的备份目录");
        return backup;
    }

    public void backupWorld(String worldName) {
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            plugin.getLogger().warning("无法备份未加载的世界：" + worldName);
            return;
        }
        try {
            Path live = worldDirectory(world, worldName);
            Path backup = backupDirectory(worldName);
            world.save();
            snapshot(live, backup);
        } catch (IOException | RuntimeException failure) {
            plugin.getLogger().severe("备份世界 " + worldName + " 失败：" + failure.getMessage());
        }
    }

    private void snapshot(Path live, Path backup) throws IOException {
        Files.createDirectories(backup.getParent());
        Path stage = Files.createTempDirectory(backup.getParent(), ".ncgame-snapshot-");
        Path previous = stage.resolve("previous");
        Path snapshot = stage.resolve("snapshot");
        try {
            copyDirectory(live, snapshot);
            validateMap(snapshot);
            if (Files.exists(backup)) Files.move(backup, previous);
            try {
                Files.move(snapshot, backup);
            } catch (IOException failure) {
                if (Files.exists(previous)) Files.move(previous, backup);
                throw failure;
            }
            deleteDirectory(previous);
        } finally {
            if (!Files.exists(previous)) deleteDirectory(stage);
        }
    }

    /** Restore a saved arena, or take its first snapshot without removing the arena. */
    public void resetWorld(String worldName) {
        World world = Bukkit.getWorld(worldName);
        try {
            Path live = worldDirectory(world, worldName);
            Path backup = backupDirectory(worldName);
            if (!Files.isDirectory(backup)) {
                if (!Files.isDirectory(live)) {
                    plugin.getLogger().warning("未找到地图或备份：" + worldName);
                    return;
                }
                if (world != null) world.save();
                snapshot(live, backup);
                if (world == null && Bukkit.createWorld(new WorldCreator(worldName)) == null) {
                    throw new IOException("无法加载原地图");
                }
                return;
            }

            if (world != null && world.equals(Bukkit.getWorlds().get(0))) {
                plugin.getLogger().warning("无法卸载主世界进行重置：" + worldName);
                return;
            }
            Path stage = Files.createTempDirectory(live.getParent(), ".ncgame-restore-");
            Path previous = stage.resolve("previous");
            Path restored = stage.resolve("restored");
            try {
                copyDirectory(backup, restored);
                validateMap(restored);
                if (world != null) {
                    for (org.bukkit.entity.Player player : world.getPlayers()) {
                        player.teleport(Bukkit.getWorlds().get(0).getSpawnLocation());
                    }
                    if (!Bukkit.unloadWorld(world, false)) {
                        plugin.getLogger().warning("无法卸载世界：" + worldName);
                        return;
                    }
                }
                if (Files.exists(live)) {
                    try {
                        Files.move(live, previous);
                    } catch (IOException failure) {
                        if (world != null && Bukkit.getWorld(worldName) == null && Files.isDirectory(live)) {
                            Bukkit.createWorld(new WorldCreator(worldName));
                        }
                        throw failure;
                    }
                }
                try {
                    Files.move(restored, live);
                    World loaded = Bukkit.createWorld(new WorldCreator(worldName));
                    if (loaded == null) throw new IOException("无法加载还原的地图");
                    loaded.setAutoSave(true);
                } catch (IOException | RuntimeException failure) {
                    World partial = Bukkit.getWorld(worldName);
                    if (partial != null && !Bukkit.unloadWorld(partial, false)) {
                        throw new IOException("还原的世界仍在使用；原地图保存在 " + previous, failure);
                    }
                    if (Bukkit.getWorld(worldName) != null) {
                        throw new IOException("无法卸载还原的世界；原地图保存在 " + previous, failure);
                    }
                    if (Files.exists(live)) Files.move(live, stage.resolve("failed"));
                    if (Files.exists(previous)) {
                        Files.move(previous, live);
                        if (world != null) Bukkit.createWorld(new WorldCreator(worldName));
                    }
                    throw failure;
                }
                deleteDirectory(previous);
            } finally {
                // Preserve the original for recovery if replacing or loading the restored map failed.
                if (!Files.exists(previous)) deleteDirectory(stage);
            }
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().severe("地图 " + worldName + " 操作失败：" + e.getMessage());
        }
    }

    private void validateMap(Path directory) throws IOException {
        Path level = directory.resolve("level.dat");
        if (!Files.isRegularFile(level) || !Files.isReadable(level) || Files.size(level) == 0) {
            throw new IOException("地图缺少可读的 level.dat");
        }
    }

    private void copyDirectory(Path source, Path target) throws IOException {
        try (java.util.stream.Stream<Path> paths = Files.walk(source)) {
            for (java.util.Iterator<Path> it = paths.iterator(); it.hasNext();) {
                Path path = it.next();
                Path dest = target.resolve(source.relativize(path));
                if (Files.isDirectory(path)) Files.createDirectories(dest);
                else Files.copy(path, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private void deleteDirectory(Path directory) throws IOException {
        if (!Files.exists(directory)) return;
        try (java.util.stream.Stream<Path> paths = Files.walk(directory)) {
            for (java.util.Iterator<Path> it = paths.sorted(Comparator.reverseOrder()).iterator(); it.hasNext();) {
                Files.delete(it.next());
            }
        }
    }
}

package cn.nanchi765.ncgame.config;

import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;

import java.util.List;

public interface GameConfig {

    int getPrepareTime();

    int getGameTime();

    Location getSpectatorSpawn();

    default Location getSpectatorRegionCenter() {
        return getSpectatorSpawn();
    }

    static Location regionCenter(Location spawn, ConfigurationSection region) {
        if (spawn == null || region == null) return spawn;
        Location center = spawn.clone();
        center.setX(region.getDouble("x", spawn.getX()));
        center.setY(region.getDouble("y", spawn.getY()));
        center.setZ(region.getDouble("z", spawn.getZ()));
        return center;
    }

    double getSpectatorRegionRadius();

    boolean isCountdownSoundEnabled();

    String getScoreboardTitle();

    List<String> getScoreboardLines();

    String subtitle();

    boolean isCanBuild();

    boolean isCanBreak();
}

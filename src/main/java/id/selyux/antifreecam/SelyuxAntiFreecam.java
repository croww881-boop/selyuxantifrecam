package id.selyux.antifreecam;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import io.github.retrooper.packetevents.factory.spigot.SpigotPacketEventsBuilder;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public final class SelyuxAntiFreecam extends JavaPlugin {

    private CoverManager manager;

    @Override
    public void onLoad() {
        PacketEvents.setAPI(SpigotPacketEventsBuilder.build(this));
        PacketEvents.getAPI().getSettings().reEncodeByDefault(false).checkForUpdates(false);
        PacketEvents.getAPI().load();
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        manager = new CoverManager(this);
        manager.reload();

        PacketEvents.getAPI().getEventManager().registerListener(
                new ChunkPacketListener(manager), PacketListenerPriority.NORMAL);
        PacketEvents.getAPI().init();

        getServer().getPluginManager().registerEvents(new CoverListener(manager), this);

        PluginCommand cmd = getCommand("selyuxantifreecam");
        if (cmd != null) cmd.setExecutor(this);
        getLogger().info("SelyuxAntiFreecam aktif.");
    }

    @Override
    public void onDisable() {
        if (PacketEvents.getAPI() != null) PacketEvents.getAPI().terminate();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            manager.reload();
            sender.sendMessage("§a[SelyuxAntiFreecam] Config di-reload. Chunk yang sudah terkirim memakai aturan baru setelah di-load ulang (relog).");
            return true;
        }
        sender.sendMessage("§e/" + label + " reload");
        return true;
    }
}

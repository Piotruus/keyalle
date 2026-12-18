package pl.firestar.rozdajkeyall;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class RozdajKeyAll extends JavaPlugin implements Listener {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
            .character('&')
            .hexColors()
            .build();
    private static final Pattern TIME_PART = Pattern.compile("(\\d+)(h|min|m|s|sek)");
    private static final Pattern TIME_FULL = Pattern.compile("(\\d+(?:h|min|m|s|sek))+");
    private static final long MAX_SECONDS = 7L * 24 * 3600;
    private static final List<String> SUBCOMMANDS = List.of("stop", "status", "reload");

    private BossBar bar;
    private BukkitTask timer;
    private BukkitTask giveTask;
    private int remaining;
    private int total;
    private String activeId;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        PluginCommand cmd = getCommand("rozdajkeyall");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }
    }

    @Override
    public void onDisable() {
        if (timer != null) {
            timer.cancel();
            timer = null;
        }
        if (giveTask != null) {
            giveTask.cancel();
            giveTask = null;
        }
        hideBar();
        activeId = null;
    }

    // ------------------------------------------------------------
    //  Komenda
    // ------------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("rozdajkeyall.use")) {
            send(sender, "no-permission");
            return true;
        }
        if (args.length == 0) {
            send(sender, "usage");
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "stop" -> {
                if (activeId == null) {
                    send(sender, "not-running");
                    return true;
                }
                if (timer != null) {
                    timer.cancel();
                    timer = null;
                }
                hideBar();
                activeId = null;
                send(sender, "stopped");
                return true;
            }
            case "reload" -> {
                reloadConfig();
                send(sender, "reloaded");
                return true;
            }
            case "status" -> {
                if (activeId == null) {
                    send(sender, "not-running");
                } else {
                    sender.sendMessage(c(prefix() + rep(msg("status"),
                            "{name}", packName(activeId),
                            "{time}", words(remaining))));
                }
                return true;
            }
            default -> { }
        }

        ConfigurationSection pack = getConfig().getConfigurationSection("packages." + sub);
        if (pack == null) {
            ConfigurationSection packs = getConfig().getConfigurationSection("packages");
            String names = packs == null ? "-" : String.join(", ", packs.getKeys(false));
            sender.sendMessage(c(prefix() + rep(msg("unknown-package"), "{packages}", names)));
            return true;
        }
        if (args.length < 2) {
            send(sender, "usage");
            return true;
        }
        int seconds = parseSeconds(args[1]);
        if (seconds <= 0) {
            send(sender, "bad-time");
            return true;
        }
        if (activeId != null) {
            send(sender, "already-running");
            return true;
        }

        startGiveaway(sub, seconds);
        sender.sendMessage(c(prefix() + rep(msg("started"),
                "{name}", packName(sub),
                "{time}", words(seconds))));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("rozdajkeyall.use")) {
            return Collections.emptyList();
        }
        if (args.length == 1) {
            List<String> opts = new ArrayList<>();
            ConfigurationSection packs = getConfig().getConfigurationSection("packages");
            if (packs != null) {
                opts.addAll(packs.getKeys(false));
            }
            opts.addAll(SUBCOMMANDS);
            return filter(opts, args[0]);
        }
        if (args.length == 2 && !SUBCOMMANDS.contains(args[0].toLowerCase(Locale.ROOT))) {
            return filter(List.of("30s", "1m", "3m", "5m", "10m"), args[1]);
        }
        return Collections.emptyList();
    }

    // ------------------------------------------------------------
    //  Odliczanie i rozdawanie
    // ------------------------------------------------------------

    private void startGiveaway(String id, int seconds) {
        activeId = id;
        total = seconds;
        remaining = seconds;

        bar = BossBar.bossBar(title(), 1f, parseColor(), parseOverlay());
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.showBossBar(bar);
        }

        for (String line : getConfig().getStringList("messages.start-broadcast")) {
            Bukkit.getServer().sendMessage(c(rep(line,
                    "{name}", packName(id),
                    "{time}", words(seconds))));
        }
        playSound("sounds.start");

        timer = Bukkit.getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
    }

    private void tick() {
        remaining--;
        if (remaining <= 0) {
            finish();
            return;
        }
        bar.name(title());
        bar.progress(Math.max(0f, Math.min(1f, remaining / (float) total)));

        if (getConfig().getIntegerList("warning-seconds").contains(remaining)) {
            Bukkit.getServer().sendMessage(c(prefix() + rep(msg("warning"),
                    "{name}", packName(activeId),
                    "{time}", words(remaining))));
            playSound("sounds.warning");
        }
    }

    private void finish() {
        if (timer != null) {
            timer.cancel();
            timer = null;
        }
        final String id = activeId;
        hideBar();
        activeId = null;
        if (id == null) {
            return;
        }

        final String name = packName(id);
        final List<String> commands = getConfig().getStringList("packages." + id + ".commands");
        final List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
        final int batch = Math.max(1, getConfig().getInt("batch-size", 5));
        final String received = c(prefix() + rep(msg("received"), "{name}", name)).toString();

        for (String line : getConfig().getStringList("messages.end-broadcast")) {
            Bukkit.getServer().sendMessage(c(rep(line, "{name}", name)));
        }
        playSound("sounds.end");

        if (giveTask != null) {
            giveTask.cancel();
        }
        giveTask = Bukkit.getScheduler().runTaskTimer(this, new Runnable() {
            private int index = 0;

            @Override
            public void run() {
                int end = Math.min(index + batch, players.size());
                for (; index < end; index++) {
                    Player p = players.get(index);
                    if (!p.isOnline()) {
                        continue;
                    }
                    for (String cmd : commands) {
                        String line = cmd.replace("%player%", p.getName());
                        if (line.startsWith("/")) {
                            line = line.substring(1);
                        }
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), line);
                    }
                    p.sendMessage(c(prefix() + rep(msg("received"), "{name}", name)));
                }
                if (index >= players.size()) {
                    if (giveTask != null) {
                        giveTask.cancel();
                        giveTask = null;
                    }
                }
            }
        }, 1L, 1L);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (bar != null && activeId != null) {
            e.getPlayer().showBossBar(bar);
        }
    }

    private void hideBar() {
        if (bar != null) {
            for (Player p : Bukkit.getOnlinePlayers()) {
                p.hideBossBar(bar);
            }
            bar = null;
        }
    }

    // ------------------------------------------------------------
    //  Pomocnicze
    // ------------------------------------------------------------

    private Component title() {
        return c(rep(getConfig().getString("bossbar.format", "{name} ({time})"),
                "{name}", packName(activeId),
                "{time}", clock(remaining)));
    }

    private BossBar.Color parseColor() {
        try {
            return BossBar.Color.valueOf(getConfig().getString("bossbar.color", "YELLOW").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return BossBar.Color.YELLOW;
        }
    }

    private BossBar.Overlay parseOverlay() {
        try {
            return BossBar.Overlay.valueOf(getConfig().getString("bossbar.overlay", "PROGRESS").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return BossBar.Overlay.PROGRESS;
        }
    }

    private void playSound(String path) {
        String key = getConfig().getString(path, "");
        if (key == null || key.isBlank()) {
            return;
        }
        try {
            Bukkit.getServer().playSound(Sound.sound(Key.key(key), Sound.Source.MASTER, 1f, 1f));
        } catch (Exception ignored) {
            // zly klucz dzwieku - pomijamy
        }
    }

    private String packName(String id) {
        return getConfig().getString("packages." + id + ".name", String.valueOf(id));
    }

    private String msg(String key) {
        return getConfig().getString("messages." + key, "&cBrak wiadomości: " + key);
    }

    private String prefix() {
        return getConfig().getString("messages.prefix", "");
    }

    private void send(CommandSender sender, String key) {
        sender.sendMessage(c(prefix() + msg(key)));
    }

    private static Component c(String legacy) {
        return LEGACY.deserialize(legacy);
    }

    private static String rep(String text, String... kv) {
        for (int i = 0; i + 1 < kv.length; i += 2) {
            text = text.replace(kv[i], kv[i + 1]);
        }
        return text;
    }

    private static List<String> filter(List<String> opts, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return opts.stream()
                .filter(o -> o.toLowerCase(Locale.ROOT).startsWith(p))
                .collect(Collectors.toList());
    }

    /** 3m, 90s, 1h30m, 2min, 180 (sekundy). Zwraca -1 przy bledzie. */
    private static int parseSeconds(String input) {
        String s = input.toLowerCase(Locale.ROOT).trim();
        long sum = 0;
        if (s.matches("\\d{1,9}")) {
            sum = Long.parseLong(s);
        } else if (TIME_FULL.matcher(s).matches()) {
            Matcher m = TIME_PART.matcher(s);
            while (m.find()) {
                long n = Long.parseLong(m.group(1));
                switch (m.group(2)) {
                    case "h" -> sum += n * 3600;
                    case "m", "min" -> sum += n * 60;
                    default -> sum += n;
                }
            }
        } else {
            return -1;
        }
        if (sum <= 0 || sum > MAX_SECONDS) {
            return -1;
        }
        return (int) sum;
    }

    /** Zegar na bossbar: 2:59 albo 1:02:03. */
    private static String clock(int s) {
        int h = s / 3600;
        int m = (s % 3600) / 60;
        int sec = s % 60;
        if (h > 0) {
            return String.format("%d:%02d:%02d", h, m, sec);
        }
        return String.format("%d:%02d", m, sec);
    }

    /** Czas slownie do czatu: 1 h 30 min 5 s. */
    private static String words(int s) {
        int h = s / 3600;
        int m = (s % 3600) / 60;
        int sec = s % 60;
        StringBuilder sb = new StringBuilder();
        if (h > 0) {
            sb.append(h).append(" h ");
        }
        if (m > 0) {
            sb.append(m).append(" min ");
        }
        if (sec > 0 || sb.length() == 0) {
            sb.append(sec).append(" s");
        }
        return sb.toString().trim();
    }
}

package org.rexi.velocityUtilsLink;

import org.bukkit.Bukkit;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.rexi.velocityUtilsLink.utils.CommandAuth;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.rexi.velocityUtilsLink.commands.vualertCommand;

import java.io.*;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class VelocityUtilsLink extends JavaPlugin implements Listener, PluginMessageListener {

    private final Map<UUID, PendingChat> pendingMessages = new HashMap<>();
    private final ThreadLocal<Player> replaying = new ThreadLocal<>();

    private VelocityUtilsPlaceholders expansion;
    private CommandAuth commandAuth;
    private final Map<Player, CommandAuth.Receiver> receivers = new java.util.IdentityHashMap<>();

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        startSession(event.getPlayer());
    }

    private void startSession(Player player) {
        if (commandAuth == null) return;
        CommandAuth.Receiver receiver = commandAuth.new Receiver();
        receivers.put(player, receiver);
        retryHello(player, receiver, 0);
    }

    // Delays in ticks. Reuse the same session and anti-replay counter on every retry.
    private static final long[] RETRY_DELAYS = {5, 15, 40, 80, 160, 300};

    private void retryHello(Player player, CommandAuth.Receiver receiver, int attempt) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (receivers.get(player) != receiver || !player.isOnline() || receiver.confirmed()) return;
            player.sendPluginMessage(this, CommandAuth.CHANNEL, receiver.greeting());
            if (attempt + 1 < RETRY_DELAYS.length) {
                retryHello(player, receiver, attempt + 1);
            } else {
                Bukkit.getScheduler().runTaskLater(this, () -> {
                    if (receivers.get(player) != receiver || receiver.confirmed()) return;
                    boolean registered = player.getListeningPluginChannels().contains(CommandAuth.CHANNEL);
                    getLogger().warning(registered
                            ? "serverexecute: no signed reply from Velocity. Check secret, clocks and proxy logs."
                            : "serverexecute: channel not registered by proxy. Check VelocityUtils and reconnect.");
                }, 40L);
            }
        }, RETRY_DELAYS[attempt]);
    }

    @EventHandler
    public void onChannelReady(PlayerRegisterChannelEvent event) {
        if (!CommandAuth.CHANNEL.equals(event.getChannel())) return;
        Player player = event.getPlayer();
        CommandAuth.Receiver receiver = receivers.get(player);
        if (receiver != null && !receiver.confirmed()) {
            player.sendPluginMessage(this, CommandAuth.CHANNEL, receiver.greeting());
        }
    }

    @Override
    public void onEnable() {

        saveDefaultConfig();
        commandAuth = CommandAuth.from(getConfig().getString("serverexecute.secret"));
        if (commandAuth == null) {
            getLogger().warning("serverexecute disabled. Copy the complete 44-character Base64 serverexecute.secret from Velocity into plugins/VelocityUtilsLink/config.yml and restart.");
        } else {
            Bukkit.getMessenger().registerOutgoingPluginChannel(this, CommandAuth.CHANNEL);
            Bukkit.getMessenger().registerIncomingPluginChannel(this, CommandAuth.CHANNEL, this);
            Bukkit.getOnlinePlayers().forEach(this::startSession);
        }

        // vualert

        getCommand("vualert").setExecutor(new vualertCommand(this));
        getServer().getMessenger().registerOutgoingPluginChannel(this, "velocityutils:alerts");

        // Sounds
        Bukkit.getMessenger().registerOutgoingPluginChannel(this, "velocityutils:sounds");
        Bukkit.getMessenger().registerIncomingPluginChannel(this, "velocityutils:sounds", this);


        // Staffchat & Adminchat

        Bukkit.getPluginManager().registerEvents(this, this);

        Bukkit.getMessenger().registerOutgoingPluginChannel(this, "velocityutils:staffchat");
        Bukkit.getMessenger().registerIncomingPluginChannel(this, "velocityutils:staffchat", this);

        Bukkit.getMessenger().registerOutgoingPluginChannel(this, "velocityutils:adminchat");
        Bukkit.getMessenger().registerIncomingPluginChannel(this, "velocityutils:adminchat", this);

        // Placeholders

        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null &&
                Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {

            this.expansion = new VelocityUtilsPlaceholders(this);
            expansion.register();

            Bukkit.getMessenger().registerIncomingPluginChannel(this, "velocityutils:placeholders", expansion);
            Bukkit.getMessenger().registerOutgoingPluginChannel(this, "velocityutils:placeholders");

            expansion.startAutoRefresh();

            getLogger().info("PlaceholderAPI detectaded.");
        } else {
            getLogger().warning("PlaceholderAPI not detected.");
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        receivers.remove(event.getPlayer());
        pendingMessages.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAsyncPlayerChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        if (replaying.get() == player) return;

        boolean admin = player.hasPermission("velocityutils.adminchat");
        if (!admin && !player.hasPermission("velocityutils.staffchat")) return;

        event.setCancelled(true);
        String text = event.getMessage();
        if (!PendingChat.isChatText(text)) return;
        Bukkit.getScheduler().runTask(this, () ->
                requestToggleStatus(player, text, admin ? "adminchat" : "staffchat"));
    }

    private void requestToggleStatus(Player player, String message, String channelName) {
        UUID id = player.getUniqueId();
        if (Bukkit.getPlayer(id) != player || !player.hasPermission("velocityutils." + channelName)) return;

        PendingChat queue = pendingMessages.computeIfAbsent(id, key -> new PendingChat());
        PendingChat.Request request = queue.add(channelName, message);
        if (request == null) return;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            queue.expire(request);
            if (queue.isEmpty()) pendingMessages.remove(id, queue);
        }, 100L);

        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(out);

            data.writeUTF("toggle_request");
            data.writeUTF(player.getUniqueId().toString());
            data.writeUTF(message);

            player.sendPluginMessage(this, "velocityutils:" + channelName, out.toByteArray());
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (CommandAuth.CHANNEL.equals(channel)) {
            CommandAuth.Receiver receiver = receivers.get(player);
            if (receiver == null) return;
            if (receiver.acknowledge(message)) return;
            if (receiver.isProbe(message)) {
                player.sendPluginMessage(this, CommandAuth.CHANNEL, receiver.greeting());
                return;
            }
            String command = receiver.accept(message);
            if (command == null) return;
            Bukkit.getScheduler().runTask(this, () -> {
                if (receivers.get(player) == receiver && player.isOnline()) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
                }
            });
            return;
        }
        if (channel.equals("velocityutils:staffchat") || channel.equals("velocityutils:adminchat")) {
            String type = channel.endsWith("adminchat") ? "adminchat" : "staffchat";
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
                if (!"toggle_response".equals(in.readUTF())) return;
                UUID claimed = UUID.fromString(in.readUTF());
                int toggle = in.readUnsignedByte();
                String echo = in.readUTF();
                if (toggle > 1 || in.available() != 0) return;

                UUID id = player.getUniqueId();
                if (Bukkit.getPlayer(id) != player || !player.hasPermission("velocityutils." + type)) return;
                PendingChat queue = pendingMessages.get(id);
                if (queue == null) return;
                String original = queue.take(id, claimed, type, echo);
                if (original == null) return;
                if (queue.isEmpty()) pendingMessages.remove(id, queue);

                if (toggle == 1) {
                    sendToProxy(player, original, type);
                } else if (type.equals("adminchat") && player.hasPermission("velocityutils.staffchat")) {
                    requestToggleStatus(player, original, "staffchat");
                } else {
                    sendToNormalChat(player, original);
                }
            } catch (IOException | IllegalArgumentException ignored) {
                // Ignore malformed responses.
            }
        } else if (channel.equals("velocityutils:sounds")) {
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {

                String sub = in.readUTF();

                if (sub.equals("sound")) {
                    String target = in.readUTF();
                    String soundName = in.readUTF();

                    Bukkit.getScheduler().runTask(this, () -> {
                        if (target.equals("*")) {
                            for (Player online : Bukkit.getOnlinePlayers()) {
                                playSound(online, soundName);
                            }
                        } else {
                            Player targetPlayer = Bukkit.getPlayerExact(target);

                            if (targetPlayer != null) {
                                playSound(targetPlayer, soundName);
                            }
                        }
                    });
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
            return;
        }
    }


    private void sendToNormalChat(Player player, String msg) {
        if (!PendingChat.isChatText(msg)) return;
        Bukkit.getScheduler().runTask(this, () -> {
            if (Bukkit.getPlayer(player.getUniqueId()) != player) return;
            replaying.set(player);
            try {
                player.chat(msg);
            } finally {
                replaying.remove();
            }
        });
    }

    private void sendToProxy(Player player, String message, String channelName) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(out);

            data.writeUTF(channelName);
            data.writeUTF(player.getUniqueId().toString());
            data.writeUTF(player.getName());
            data.writeUTF(message);

            player.sendPluginMessage(this, "velocityutils:" + channelName, out.toByteArray());
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private void playSound(Player player, String soundName) {
        try {
            player.playSound(
                    player.getLocation(),
                    org.bukkit.Sound.valueOf(soundName.toUpperCase()),
                    1.0f,
                    1.0f
            );
        } catch (IllegalArgumentException e) {
            getLogger().warning("Unknown sound: " + soundName);
        }
    }
}

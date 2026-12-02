package com.eastcompany.eastsub.noban

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.plugin.java.JavaPlugin

class NoBan : JavaPlugin() {

    companion object {
        const val DEFAULT_WARNING =
            "<yellow>この /ban はこのサーバーだけのBANです。ネットワーク全体なら <gold>/vban</gold>、頭を冷やさせるなら <gold>/vjail</gold> を使ってください。</yellow>"
    }

    @Volatile
    var blocked: Set<String> = emptySet()
        private set

    @Volatile
    var message: Component = Component.empty()
        private set

    @Volatile
    var blockConsole = false
        private set

    @Volatile
    var blockCommandBlocks = true
        private set

    @Volatile
    var hideFromTab = true
        private set

    /** Velocity 側でこれらのコマンドを使える人は止めない */
    @Volatile
    var bypassPermissions: Set<String> = emptySet()
        private set

    /** 権限持ちが止める対象のコマンドを使ったときの注意。null なら出さない */
    @Volatile
    var bypassWarning: Component? = null
        private set

    lateinit var bypass: ProxyBypass
        private set

    override fun onDisable() {
        server.messenger.unregisterIncomingPluginChannel(this)
        server.messenger.unregisterOutgoingPluginChannel(this)
    }

    override fun onEnable() {
        saveDefaultConfig()
        loadSettings()

        bypass = ProxyBypass(this)
        server.messenger.registerOutgoingPluginChannel(this, ProxyBypass.CHANNEL)
        server.messenger.registerIncomingPluginChannel(this, ProxyBypass.CHANNEL, bypass)
        server.pluginManager.registerEvents(bypass, this)
        server.pluginManager.registerEvents(NoBanListener(this), this)

        // 権限の変更を拾うため、定期的に問い合わせ直す
        val refreshTicks = config.getLong("bypass-refresh-seconds", 30).coerceAtLeast(5) * 20
        server.scheduler.runTaskTimer(this, Runnable { bypass.queryAll() }, refreshTicks, refreshTicks)

        lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
            event.registrar().register(
                "noban",
                "NoBan の設定を再読み込みします",
                ReloadCommand(),
            )
        }
    }

    fun loadSettings() {
        reloadConfig()
        blocked = config.getStringList("blocked-commands")
            .map { normalize(it) }
            .filter { it.isNotEmpty() }
            .toSet()
        message = MiniMessage.miniMessage().deserialize(
            config.getString("message")
                ?: "<red>代わりに <yellow>/vjail</yellow>（隔離）か <yellow>/vban</yellow>（BAN）を使ってください。</red>"
        )
        blockConsole = config.getBoolean("block-console", false)
        blockCommandBlocks = config.getBoolean("block-command-blocks", true)
        hideFromTab = config.getBoolean("hide-from-tab-complete", true)
        val warning = config.getString("bypass-warning", DEFAULT_WARNING) ?: ""
        bypassWarning = if (warning.isBlank()) null else MiniMessage.miniMessage().deserialize(warning)
        bypassPermissions = config.getStringList("bypass-proxy-permissions")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    /** "/Minecraft:Ban" -> "ban" */
    fun normalize(label: String): String =
        label.trim().removePrefix("/").substringAfter(':').lowercase()

    /**
     * コマンド文字列（先頭 / の有無は問わない）が止める対象かどうか。
     * "execute ... run ban ..." のような execute 経由もチェックする。
     */
    fun isBlocked(commandLine: String): Boolean {
        val tokens = commandLine.trim().removePrefix("/").split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return false
        val root = normalize(tokens[0])
        if (root in blocked) return true
        if (root == "execute") {
            for (i in 0 until tokens.size - 1) {
                if (tokens[i].lowercase() == "run" && normalize(tokens[i + 1]) in blocked) return true
            }
        }
        return false
    }

    private inner class ReloadCommand : BasicCommand {
        override fun execute(source: CommandSourceStack, args: Array<String>) {
            val sender = source.sender
            if (args.firstOrNull()?.lowercase() != "reload") {
                sender.sendMessage(Component.text("使い方: /noban reload", NamedTextColor.YELLOW))
                return
            }
            loadSettings()
            bypass.clear()
            bypass.queryAll()
            // 補完候補を更新
            Bukkit.getOnlinePlayers().forEach { it.updateCommands() }
            sender.sendMessage(
                Component.text("NoBan の設定を再読み込みしました（${blocked.size} 件）", NamedTextColor.GREEN)
            )
        }

        override fun suggest(source: CommandSourceStack, args: Array<String>): Collection<String> =
            if (args.size <= 1) listOf("reload") else emptyList()

        override fun permission(): String = "noban.reload"
    }
}

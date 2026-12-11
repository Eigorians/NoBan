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

    /** bypassWarning を出すコマンド */
    @Volatile
    var warnCommands: Set<String> = emptySet()
        private set

    /** /kill を自分とプレイヤー以外の種類指定だけに制限するか */
    @Volatile
    var killOnlySelf = true
        private set

    @Volatile
    var killMessage: Component = Component.empty()
        private set

    lateinit var bypass: ProxyBypass
        private set

    enum class Kind { BLOCKED, KILL_OTHER }

    /** 止める対象に当たったとき、その種類と当たったコマンド名 */
    data class Hit(val kind: Kind, val label: String)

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
        // 古い config.yml に項目がない場合は ban 系だけ注意を出す
        warnCommands = (if (config.isSet("warn-commands")) config.getStringList("warn-commands") else listOf("ban", "ban-ip"))
            .map { normalize(it) }
            .filter { it.isNotEmpty() }
            .toSet()
        killOnlySelf = config.getBoolean("kill-only-self", true)
        killMessage = MiniMessage.miniMessage().deserialize(
            config.getString("kill-message") ?: "<red>他のプレイヤーを /kill することはできません。</red>"
        )
    }

    /** "/Minecraft:Ban" -> "ban" */
    fun normalize(label: String): String =
        label.trim().removePrefix("/").substringAfter(':').lowercase()

    /**
     * コマンド文字列（先頭 / の有無は問わない）が止める対象かどうか。止めないなら null。
     * "execute ... run ban ..." のような execute 経由もチェックする。
     * selfName は実行したプレイヤーの名前（コンソールやコマンドブロックなら null）。
     */
    fun check(commandLine: String, selfName: String?): Hit? {
        val line = commandLine.trim().removePrefix("/")
        val tokens = line.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val root = normalize(tokens[0])
        if (root in blocked) return Hit(Kind.BLOCKED, root)
        if (root == "execute") {
            for (i in 0 until tokens.size - 1) {
                if (tokens[i].lowercase() != "run") continue
                val sub = normalize(tokens[i + 1])
                if (sub in blocked) return Hit(Kind.BLOCKED, sub)
                // "execute as 他人 run kill @s" で他人を倒せるため、execute 経由の kill はすべて止める
                if (killOnlySelf && sub == "kill") return Hit(Kind.KILL_OTHER, sub)
            }
        }
        if (killOnlySelf && root == "kill") {
            val target = line.substringAfter(tokens[0]).trim()
            if (!isSafeKillTarget(target, selfName)) return Hit(Kind.KILL_OTHER, root)
        }
        return null
    }

    /** /kill の対象が自分、またはプレイヤーを含まない種類指定なら true */
    private fun isSafeKillTarget(target: String, selfName: String?): Boolean {
        if (target.isEmpty()) return true // "/kill" だけなら自分
        val t = target.lowercase()
        if (t == "@s" || t.startsWith("@s[")) return true
        if (selfName != null && t == selfName.lowercase()) return true
        if ((t.startsWith("@e[") || t.startsWith("@n[")) && t.endsWith("]")) {
            val inner = t.substring(3, t.length - 1)
            // NBT や文字列の中に "type=" を書いてごまかせないよう、複雑な指定は通さない
            if (inner.any { it == '{' || it == '"' || it == '\'' }) return false
            return inner.split(',').any { part ->
                val key = part.substringBefore('=', "").trim()
                val value = part.substringAfter('=', "").trim()
                key == "type" && value.isNotEmpty() &&
                    !value.startsWith("!") && !value.startsWith("#") &&
                    value != "player" && value != "minecraft:player"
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

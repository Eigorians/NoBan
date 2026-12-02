package com.eastcompany.eastsub.noban

import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.messaging.PluginMessageListener
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Velocity 側の Vjail に「このプレイヤーは指定の権限を持っているか」を問い合わせ、結果を覚えておく。
 * 権限の判定は Velocity 側の LuckPerms で行われるので、バックエンドの OP は関係ない。
 *
 * やり取り (チャンネル vjail:query):
 *   NoBan -> Velocity: HASPERM|vjail.command.jail,...
 *   Velocity -> NoBan: HASPERM|<持っている権限だけ>
 *
 * 返事がまだ来ていない人・Vjail が入っていない場合は「許可しない」扱いになる。
 */
class ProxyBypass(private val plugin: NoBan) : Listener, PluginMessageListener {

    companion object {
        const val CHANNEL = "vjail:query"
    }

    private val allowed = ConcurrentHashMap<UUID, Boolean>()

    fun isAllowed(player: Player): Boolean {
        if (plugin.bypassPermissions.isEmpty()) return false
        val v = allowed[player.uniqueId]
        if (v == null) query(player)
        return v == true
    }

    fun query(player: Player) {
        if (plugin.bypassPermissions.isEmpty() || !player.isOnline) return
        val msg = "HASPERM|" + plugin.bypassPermissions.joinToString(",")
        player.sendPluginMessage(plugin, CHANNEL, msg.toByteArray(Charsets.UTF_8))
    }

    fun queryAll() {
        plugin.server.onlinePlayers.forEach { query(it) }
    }

    fun clear() {
        allowed.clear()
    }

    override fun onPluginMessageReceived(channel: String, player: Player, message: ByteArray) {
        if (channel != CHANNEL) return
        val p = String(message, Charsets.UTF_8).split('|', limit = 2)
        if (p[0] != "HASPERM") return
        val usable = p.getOrElse(1) { "" }.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val now = usable.any { it in plugin.bypassPermissions }
        val before = allowed.put(player.uniqueId, now)
        // 結果が変わったらタブ補完を更新
        if (before != now) {
            plugin.server.scheduler.runTask(plugin, Runnable { if (player.isOnline) player.updateCommands() })
        }
    }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        // プロキシからのチャンネル登録が届くのを少し待ってから問い合わせる
        val player = e.player
        plugin.server.scheduler.runTaskLater(plugin, Runnable { query(player) }, 20L)
    }

    @EventHandler
    fun onQuit(e: PlayerQuitEvent) {
        allowed.remove(e.player.uniqueId)
    }
}

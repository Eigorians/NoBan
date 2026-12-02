package com.eastcompany.eastsub.noban

import org.bukkit.command.BlockCommandSender
import org.bukkit.command.CommandSender
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.command.RemoteConsoleCommandSender
import org.bukkit.entity.minecart.CommandMinecart
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.player.PlayerCommandSendEvent
import org.bukkit.event.server.ServerCommandEvent

/**
 * OP は全権限を持つため、権限ではなくイベントで直接止める。
 */
class NoBanListener(private val plugin: NoBan) : Listener {

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onPlayerCommand(e: PlayerCommandPreprocessEvent) {
        if (!plugin.isBlocked(e.message)) return
        if (plugin.bypass.isAllowed(e.player)) {
            // 権限持ちは通すが、/vban か /vjail を使うよう注意する
            plugin.bypassWarning?.let { e.player.sendMessage(it) }
            return
        }
        e.isCancelled = true
        e.player.sendMessage(plugin.message)
    }

    /** コンソール / RCON / コマンドブロック */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onServerCommand(e: ServerCommandEvent) {
        if (!shouldCheck(e.sender)) return
        if (!plugin.isBlocked(e.command)) return
        e.isCancelled = true
        e.sender.sendMessage(plugin.message)
    }

    private fun shouldCheck(sender: CommandSender): Boolean = when (sender) {
        is ConsoleCommandSender, is RemoteConsoleCommandSender -> plugin.blockConsole
        is BlockCommandSender, is CommandMinecart -> plugin.blockCommandBlocks
        else -> true
    }

    /** タブ補完・コマンド候補から隠す */
    @EventHandler(priority = EventPriority.HIGHEST)
    fun onCommandSend(e: PlayerCommandSendEvent) {
        if (!plugin.hideFromTab) return
        if (plugin.bypass.isAllowed(e.player)) return
        val blocked = plugin.blocked
        e.commands.removeIf { plugin.normalize(it) in blocked }
    }
}

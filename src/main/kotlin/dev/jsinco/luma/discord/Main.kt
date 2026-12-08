package dev.jsinco.luma.discord

import dev.jsinco.discord.framework.Framework
import dev.jsinco.discord.framework.console.ConsoleCommandManager
import dev.jsinco.luma.discord.console.RestartConsoleCommand
import dev.jsinco.luma.discord.moderation.Moderation
import dev.jsinco.luma.discord.suggestions.suggestionStore

object Main {
    @JvmStatic
    fun main(args: Array<String>) {
        Framework.start(Main::class.java)
        Moderation.load()
        suggestionStore.reconcile(Framework.getJda())
        ConsoleCommandManager.getInstance().registerCommand(RestartConsoleCommand())
    }
}
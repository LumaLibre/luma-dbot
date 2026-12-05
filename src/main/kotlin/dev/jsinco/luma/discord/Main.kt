package dev.jsinco.luma.discord

import dev.jsinco.discord.framework.FrameWork
import dev.jsinco.discord.framework.console.ConsoleCommandManager
import dev.jsinco.luma.discord.console.RestartConsoleCommand
import dev.jsinco.luma.discord.moderation.Moderation

object Main {
    @JvmStatic
    fun main(args: Array<String>) {
        FrameWork.start(Main::class.java)
        Moderation.load()
        ConsoleCommandManager.getInstance().registerCommand(RestartConsoleCommand())
    }
}
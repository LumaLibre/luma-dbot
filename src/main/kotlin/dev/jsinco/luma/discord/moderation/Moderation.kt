package dev.jsinco.luma.discord.moderation

import dev.jsinco.discord.framework.Framework
import dev.jsinco.discord.framework.logging.FrameWorkLogger
import dev.jsinco.discord.framework.settings.AbstractOkaeriConfig
import dev.jsinco.luma.discord.isHumanMessage
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.entities.UserSnowflake
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import java.util.concurrent.TimeUnit

object Moderation {
    private const val AUDIT_REASON_MAX = 512
    private val USER_ARG = Regex("^(?:<@!?(\\d{17,20})>|(\\d{17,20}))$")
    private val WHITESPACE = Regex("\\s+")

    val config: ModerationConfig by lazy {
        AbstractOkaeriConfig.createConfig(ModerationConfig::class.java, "moderation.yml")
    }
    private val store: PunishmentStore by lazy {
        AbstractOkaeriConfig.createConfig(PunishmentStore::class.java, "punishments.yml")
    }

    fun load() {
        config
        store
    }

    fun mute(guild: Guild, moderator: Member, targetId: String, length: PunishmentLength, reason: String?): String {
        val role = mutedRole(guild)
            ?: return "The muted role (`${config.mutedRoleId}`) doesn't exist in this server. Set `muted-role-id` in moderation.yml."
        val target = findMember(guild, targetId) ?: return "That user isn't in this server."
        checkHierarchy(guild, moderator, target, "mute")?.let { return it }
        if (!guild.selfMember.hasPermission(Permission.MANAGE_ROLES) || !guild.selfMember.canInteract(role)) {
            return "I can't assign **${role.name}**. I need Manage Roles and a role above it."
        }

        try {
            guild.addRoleToMember(target, role).reason(auditReason("Muted", moderator, length, reason)).complete()
        } catch (e: Exception) {
            return "Failed to mute **${target.user.name}**: ${e.message}"
        }

        updateStore {
            mutes[key(guild.id, target.id)] = (length as? PunishmentLength.Timed)?.let { expiryOf(it) } ?: 0L
        }

        dm(target.user, "You have been muted in **${guild.name}** ${length.describe()}.${reasonSuffix(reason)}")
        return "🔇 Muted **${target.user.name}** ${length.describe()}.${reasonSuffix(reason)}"
    }

    fun ban(guild: Guild, moderator: Member, targetId: String, length: PunishmentLength, reason: String?): String {
        val member = findMember(guild, targetId)
        if (member != null) {
            checkHierarchy(guild, moderator, member, "ban")?.let { return it }
        }

        val user = member?.user
            ?: runCatching { guild.jda.retrieveUserById(targetId).complete() }.getOrNull()
            ?: return "Couldn't find a user with that ID."

        if (member != null) {
            runCatching {
                user.openPrivateChannel().complete()
                    .sendMessage("You have been banned from **${guild.name}** ${length.describe()}.${reasonSuffix(reason)}")
                    .complete()
            }
        }

        try {
            guild.ban(user, 0, TimeUnit.SECONDS).reason(auditReason("Banned", moderator, length, reason)).complete()
        } catch (e: Exception) {
            return "Failed to ban **${user.name}**: ${e.message}"
        }

        updateStore {
            val key = key(guild.id, user.id)
            if (length is PunishmentLength.Timed) {
                tempBans[key] = expiryOf(length)
            } else {
                tempBans.remove(key)
            }
        }

        return "🔨 Banned **${user.name}** ${length.describe()}.${reasonSuffix(reason)}"
    }

    fun unmute(guild: Guild, moderator: Member, targetId: String, reason: String?): String {
        val key = key(guild.id, targetId)
        val hadRecord = synchronized(store) { store.mutes.containsKey(key) }
        val role = mutedRole(guild)
            ?: return "The muted role (`${config.mutedRoleId}`) doesn't exist in this server. Set `muted-role-id` in moderation.yml."
        val target = findMember(guild, targetId)

        if (target == null) {
            if (!hadRecord) {
                return "That user isn't in this server."
            }
            updateStore { mutes.remove(key) }
            return "🔊 That user isn't in this server, but their mute was cleared so it won't be re-applied if they rejoin."
        }
        checkHierarchy(guild, moderator, target, "unmute")?.let { return it }

        if (target.roles.none { it.id == role.id }) {
            if (hadRecord) {
                updateStore { mutes.remove(key) }
            }
            return "**${target.user.name}** isn't muted."
        }

        try {
            guild.removeRoleFromMember(target, role).reason(auditReason("Unmuted", moderator, null, reason)).complete()
        } catch (e: Exception) {
            return "Failed to unmute **${target.user.name}**: ${e.message}"
        }
        updateStore { mutes.remove(key) }

        dm(target.user, "You have been unmuted in **${guild.name}**.${reasonSuffix(reason)}")
        return "🔊 Unmuted **${target.user.name}**.${reasonSuffix(reason)}"
    }

    fun unban(guild: Guild, moderator: Member, targetId: String, reason: String?): String {
        val name = runCatching { guild.jda.retrieveUserById(targetId).complete().name }.getOrDefault(targetId)
        try {
            guild.unban(UserSnowflake.fromId(targetId)).reason(auditReason("Unbanned", moderator, null, reason)).complete()
        } catch (e: ErrorResponseException) {
            if (e.errorResponse == ErrorResponse.UNKNOWN_BAN) {
                updateStore { tempBans.remove(key(guild.id, targetId)) }
                return "**$name** isn't banned."
            }
            return "Failed to unban **$name**: ${e.message}"
        } catch (e: Exception) {
            return "Failed to unban **$name**: ${e.message}"
        }
        updateStore { tempBans.remove(key(guild.id, targetId)) }

        return "✅ Unbanned **$name**.${reasonSuffix(reason)}"
    }

    fun handlePrefixCommand(
        event: MessageReceivedEvent,
        command: String,
        permission: Permission,
        action: (Guild, Member, String, PunishmentLength, String?) -> String
    ) {
        val (moderator, parts) = matchPrefix(event, command, permission, 4) ?: return
        val reply = replier(event)
        val usage = "Usage: `$command <@user|id> <time> [reason]`. Time can be ${PunishmentLength.USAGE_HINT}."

        if (parts.size < 3) {
            return reply(usage)
        }
        val targetId = parseUserId(parts[1]) ?: return reply("`${parts[1]}` isn't a user mention or ID. $usage")
        val length = PunishmentLength.parse(parts[2]) ?: return reply("`${parts[2]}` isn't a valid time. $usage")
        val reason = parts.getOrNull(3)?.takeIf { it.isNotBlank() }

        reply(action(event.guild, moderator, targetId, length, reason))
    }

    fun handlePrefixRevokeCommand(
        event: MessageReceivedEvent,
        command: String,
        permission: Permission,
        action: (Guild, Member, String, String?) -> String
    ) {
        val (moderator, parts) = matchPrefix(event, command, permission, 3) ?: return
        val reply = replier(event)
        val usage = "Usage: `$command <@user|id> [reason]`."

        if (parts.size < 2) {
            return reply(usage)
        }
        val targetId = parseUserId(parts[1]) ?: return reply("`${parts[1]}` isn't a user mention or ID. $usage")
        val reason = parts.getOrNull(2)?.takeIf { it.isNotBlank() }

        reply(action(event.guild, moderator, targetId, reason))
    }

    private fun matchPrefix(event: MessageReceivedEvent, command: String, permission: Permission, limit: Int): Pair<Member, List<String>>? {
        if (!event.isFromGuild || !event.message.isHumanMessage()) {
            return null
        }
        val parts = event.message.contentRaw.trim().split(WHITESPACE, limit = limit)
        if (!parts[0].equals(command, ignoreCase = true)) {
            return null
        }
        val moderator = event.member ?: return null
        if (!moderator.hasPermission(permission)) {
            return null
        }
        return moderator to parts
    }

    private fun replier(event: MessageReceivedEvent): (String) -> Unit =
        { text -> event.message.reply(text).mentionRepliedUser(false).queue() }

    fun parseUserId(arg: String): String? {
        val match = USER_ARG.matchEntire(arg) ?: return null
        return match.groupValues[1].ifEmpty { match.groupValues[2] }
    }

    fun onMemberJoin(member: Member) {
        val expiry = synchronized(store) { store.mutes[key(member.guild.id, member.id)] } ?: return
        if (expiry != 0L && expiry <= System.currentTimeMillis()) {
            return
        }
        val role = mutedRole(member.guild) ?: return
        member.guild.addRoleToMember(member, role).reason("Re-applying active mute").queue(null) {
            FrameWorkLogger.error("Failed to re-apply mute to ${member.id}", it)
        }
    }

    fun onRoleRemoved(member: Member, roles: List<Role>) {
        if (roles.none { it.id == config.mutedRoleId }) {
            return
        }
        updateStore { mutes.remove(key(member.guild.id, member.id)) }
    }

    fun onUnban(guild: Guild, userId: String) {
        updateStore { tempBans.remove(key(guild.id, userId)) }
    }

    fun processExpired() {
        val jda = Framework.getJda() ?: return
        val now = System.currentTimeMillis()

        val (expiredMutes, expiredBans) = synchronized(store) {
            store.mutes.filterValues { it in 1..now }.keys.toList() to
                store.tempBans.filterValues { it <= now }.keys.toList()
        }

        for (key in expiredMutes) {
            val (guildId, userId) = key.split(":", limit = 2)
            val guild = jda.getGuildById(guildId) ?: continue
            updateStore { mutes.remove(key) }
            val role = mutedRole(guild) ?: continue
            guild.removeRoleFromMember(UserSnowflake.fromId(userId), role).reason("Temporary mute expired").queue(null) {
                FrameWorkLogger.info("Couldn't remove muted role from $userId (probably left the server): ${it.message}")
            }
        }

        for (key in expiredBans) {
            val (guildId, userId) = key.split(":", limit = 2)
            val guild = jda.getGuildById(guildId) ?: continue
            updateStore { tempBans.remove(key) }
            guild.unban(UserSnowflake.fromId(userId)).reason("Temporary ban expired").queue(null) {
                FrameWorkLogger.info("Couldn't unban $userId (probably already unbanned): ${it.message}")
            }
        }
    }

    private fun mutedRole(guild: Guild): Role? = config.mutedRoleId.toLongOrNull()?.let { guild.getRoleById(it) }

    private fun findMember(guild: Guild, id: String): Member? =
        guild.getMemberById(id) ?: runCatching { guild.retrieveMemberById(id).complete() }.getOrNull()

    private fun checkHierarchy(guild: Guild, moderator: Member, target: Member, action: String): String? {
        val name = target.user.name
        return when {
            target.id == moderator.id -> "You can't $action yourself."
            target.id == guild.selfMember.id -> "I can't $action myself."
            !moderator.canInteract(target) -> "You can't $action **$name**: their highest role is equal to or above yours."
            !guild.selfMember.canInteract(target) -> "I can't $action **$name**: their highest role is equal to or above mine."
            else -> null
        }
    }

    private fun auditReason(verb: String, moderator: Member, length: PunishmentLength?, reason: String?): String =
        "$verb by ${moderator.user.name}${length?.let { " ${it.describe()}" } ?: ""}: ${reason ?: "No reason given"}".take(AUDIT_REASON_MAX)

    private fun reasonSuffix(reason: String?) = reason?.let { "\n**Reason:** $it" } ?: ""

    private fun expiryOf(length: PunishmentLength.Timed): Long =
        runCatching { Math.addExact(System.currentTimeMillis(), length.duration.toMillis()) }.getOrDefault(Long.MAX_VALUE)

    private fun key(guildId: String, userId: String) = "$guildId:$userId"

    private fun dm(user: User, text: String) {
        user.openPrivateChannel().flatMap { it.sendMessage(text) }.queue(null) {}
    }

    private inline fun updateStore(block: PunishmentStore.() -> Unit) {
        synchronized(store) {
            store.block()
            store.save()
        }
    }
}

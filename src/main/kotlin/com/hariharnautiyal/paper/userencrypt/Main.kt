package com.hariharnautiyal.paper.userencrypt

import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.event.Listener
import com.comphenix.protocol.ProtocolLibrary
import com.comphenix.protocol.ProtocolManager
import com.comphenix.protocol.events.PacketAdapter
import com.comphenix.protocol.events.PacketEvent
import com.comphenix.protocol.events.ListenerPriority
import com.comphenix.protocol.PacketType
import com.comphenix.protocol.wrappers.WrappedChatComponent
import com.comphenix.protocol.wrappers.PlayerInfoData
import java.sql.Connection
import java.sql.DriverManager
import java.io.File
import java.util.UUID

/**
 * Safe wrapper for Floodgate
 */
object FloodgateSafe {
    private val floodgateApi: Any? = try {
        Class.forName("org.geysermc.floodgate.api.FloodgateApi")
        org.geysermc.floodgate.api.FloodgateApi.getInstance()
    } catch (_: Throwable) {
        null
    }

    fun isAvailable(): Boolean = floodgateApi != null

    fun isFloodgatePlayer(uuid: UUID): Boolean {
        return try {
            if (floodgateApi != null) {
                (floodgateApi as org.geysermc.floodgate.api.FloodgateApi).isFloodgatePlayer(uuid)
            } else false
        } catch (_: Throwable) {
            false
        }
    }
}

class Main: JavaPlugin() {
    lateinit var protocolManager: ProtocolManager
    lateinit var aliasDB: AliasDatabase

    override fun onEnable() {
        dataFolder.mkdirs()
        aliasDB = AliasDatabase(this)
        protocolManager = ProtocolLibrary.getProtocolManager()

        protocolManager.addPacketListener(object : PacketAdapter(this, ListenerPriority.NORMAL,
            PacketType.Play.Server.PLAYER_INFO,
            PacketType.Play.Server.NAMED_ENTITY_SPAWN
        ) {
            override fun onPacketSending(event: PacketEvent) {
                val packet = event.packet
                when (event.packetType) {
                    PacketType.Play.Server.PLAYER_INFO -> {
                        val infoList = packet.playerInfoDataLists.read(0) ?: return
                        val newList = infoList.map { entry ->
                            val profile = entry.profile ?: return@map entry
                            val uuid = profile.uuid
                            val player = plugin.server.getPlayer(uuid)

                            if (player != null) {
                                if (FloodgateSafe.isFloodgatePlayer(uuid)) {
                                    entry // don’t spoof Bedrock players
                                } else {
                                    val alias = aliasDB.getAlias(player.name)
                                    val display = WrappedChatComponent.fromText(alias)
                                    PlayerInfoData(
                                        entry.profileId,
                                        entry.latency,
                                        entry.isListed,
                                        entry.gameMode,
                                        entry.profile,
                                        display,
                                        entry.profileKeyData
                                    )
                                }
                            } else {
                                entry
                            }
                        }
                        packet.playerInfoDataLists.write(0, newList)
                    }

                    PacketType.Play.Server.NAMED_ENTITY_SPAWN -> {
                        val u = packet.uuiDs.read(0)
                        val player = plugin.server.getPlayer(u)
                        if (player != null) {
                            if (FloodgateSafe.isFloodgatePlayer(u)) return
                            val alias = aliasDB.getAlias(player.name)
                            val metadata = packet.watchableCollectionModifier.read(0)
                            metadata.forEach { mw ->
                                when (mw.index) {
                                    2 -> mw.value = WrappedChatComponent.fromText(alias).handle
                                    3 -> mw.value = true
                                }
                            }
                        }
                    }
                }
            }
        })

        server.pluginManager.registerEvents(PlayerJoinQuitListener(this), this)

        if (FloodgateSafe.isAvailable()) {
            logger.info("Hooked into Floodgate.")
        } else {
            logger.info("Floodgate not found — running in standalone mode.")
        }
    }

    override fun onDisable() {
        protocolManager.removePacketListeners(this)
        aliasDB.close()
    }
}

class AliasDatabase(val plugin: JavaPlugin) {
    private val conn: Connection

    init {
        Class.forName("org.sqlite.JDBC")
        val dbFile = File(plugin.dataFolder, "aliases.db")
        conn = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        val stmt = conn.prepareStatement(
            "CREATE TABLE IF NOT EXISTS aliases (" +
                    "original TEXT PRIMARY KEY, " +
                    "alias TEXT UNIQUE)"
        )
        stmt.executeUpdate()
        stmt.close()
    }

    /** Returns the alias for [original], creating and storing a new one if needed. */
    fun getAlias(original: String): String {
        val query = conn.prepareStatement("SELECT alias FROM aliases WHERE original = ?")
        query.setString(1, original)
        val rs = query.executeQuery()
        if (rs.next()) {
            val existing = rs.getString("alias")
            rs.close(); query.close()
            return existing
        }
        rs.close(); query.close()

        var alias: String
        val existsStmt = conn.prepareStatement("SELECT original FROM aliases WHERE alias = ?")
        do {
            alias = "User" + (1000..9999).random()
            existsStmt.setString(1, alias)
            val ers = existsStmt.executeQuery()
            val conflict = ers.next()
            ers.close()
        } while (conflict)
        existsStmt.close()

        val insert = conn.prepareStatement("INSERT INTO aliases(original, alias) VALUES(?,?)")
        insert.setString(1, original)
        insert.setString(2, alias)
        insert.executeUpdate()
        insert.close()

        return alias
    }

    /** Close the DB connection when disabling plugin */
    fun close() {
        conn.close()
    }
}

class PlayerJoinQuitListener(val plugin: JavaPlugin) : Listener {
    @org.bukkit.event.EventHandler
    fun onPlayerJoin(event: org.bukkit.event.player.PlayerJoinEvent) {
        val player = event.player
        if (FloodgateSafe.isFloodgatePlayer(player.uniqueId)) return
        val alias = (plugin as Main).aliasDB.getAlias(player.name)
        event.joinMessage = "$alias joined the game"
    }

    @org.bukkit.event.EventHandler
    fun onPlayerQuit(event: org.bukkit.event.player.PlayerQuitEvent) {
        val player = event.player
        if (FloodgateSafe.isFloodgatePlayer(player.uniqueId)) return
        val alias = (plugin as Main).aliasDB.getAlias(player.name)
        event.quitMessage = "$alias left the game"
    }
}

package com.wbb.questbridge

import android.util.Log
import androidx.lifecycle.MutableLiveData
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException

/** Receives Balance Board JSON packets from the PC bridge. */
class UdpBoardReceiver(private val port: Int) {
    val latestReading = MutableLiveData<BoardReading>()
    val lastPacketMillis = MutableLiveData(0L)

    @Volatile private var running = false
    @Volatile private var socket: DatagramSocket? = null
    private var thread: Thread? = null

    @Synchronized
    fun start() {
        if (running) return
        running = true
        thread = Thread({
            try {
                DatagramSocket(null).use { sock ->
                    socket = sock
                    sock.reuseAddress = false
                    sock.bind(InetSocketAddress(port))
                    sock.soTimeout = 1000
                    val buffer = ByteArray(512)
                    while (running) {
                        try {
                            val packet = DatagramPacket(buffer, buffer.size)
                            sock.receive(packet)
                            val json = JSONObject(String(packet.data, packet.offset, packet.length, Charsets.UTF_8))
                            val reading = BoardReading.fromJson(json)
                            if (reading.isValid()) {
                                latestReading.postValue(reading)
                                lastPacketMillis.postValue(System.currentTimeMillis())
                            } else {
                                Log.w(TAG, "Ignoring invalid or incomplete sensor packet")
                            }
                        } catch (_: SocketTimeoutException) {
                            // Periodically re-check the stop flag.
                        } catch (e: SocketException) {
                            if (running) throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Ignoring malformed UDP packet: ${e.message}")
                        }
                    }
                }
            } catch (e: Exception) {
                if (running) Log.e(TAG, "Could not listen on UDP port $port", e)
            } finally {
                socket = null
                running = false
            }
        }, "wii-board-udp").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        running = false
        socket?.close()
        thread?.interrupt()
        thread = null
    }

    companion object {
        private const val TAG = "UdpBoardReceiver"
    }
}

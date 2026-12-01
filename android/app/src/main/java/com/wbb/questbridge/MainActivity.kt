package com.wbb.questbridge

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import com.wbb.questbridge.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var receiver: UdpBoardReceiver
    private lateinit var config: MappingConfig
    private lateinit var publisher: OutputPublisher
    private var lastReading: BoardReading? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private var publishLoopStarted = false

    private val publishTick = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            val reading = lastReading
            val connected = System.currentTimeMillis() - (receiver.lastPacketMillis.value ?: 0L) < 1000L
            binding.connectionStatus.text = if (connected) "Bridge: connected" else "Bridge: waiting..."
            if (reading != null) {
                publisher.publish(
                    config.stickValue(config.stickXSource, reading),
                    config.stickValue(config.stickYSource, reading),
                    config.buttonPressed(config.buttonA, reading),
                    config.buttonPressed(config.buttonB, reading),
                    config.buttonPressed(config.buttonX, reading),
                    config.buttonPressed(config.buttonY, reading),
                )
            }
            uiHandler.postDelayed(this, 16L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        config = MappingConfig(this).apply { load() }
        receiver = UdpBoardReceiver(port = 50123)
        publisher = OutputPublisher(config.outputPort)

        binding.listenPortValue.text = "50123"
        binding.outputPortInput.setText(config.outputPort.toString())
        setupChannelSpinner(binding.stickXSpinner, config.stickXSource) { config.stickXSource = it }
        setupChannelSpinner(binding.stickYSpinner, config.stickYSource) { config.stickYSource = it }
        setupChannelSpinner(binding.buttonASpinner, config.buttonA.source) { config.buttonA.source = it }
        setupChannelSpinner(binding.buttonBSpinner, config.buttonB.source) { config.buttonB.source = it }
        setupChannelSpinner(binding.buttonXSpinner, config.buttonX.source) { config.buttonX.source = it }
        setupChannelSpinner(binding.buttonYSpinner, config.buttonY.source) { config.buttonY.source = it }

        binding.saveButton.setOnClickListener {
            val requestedPort = binding.outputPortInput.text.toString().toIntOrNull()
            if (requestedPort == null || requestedPort !in 1..65535) {
                binding.statusText.text = "Output port must be between 1 and 65535."
                return@setOnClickListener
            }
            config.outputPort = requestedPort
            config.save()
            publisher.close()
            publisher = OutputPublisher(config.outputPort)
            binding.statusText.text = "Mapping saved."
        }

        receiver.latestReading.observe(this) { reading ->
            lastReading = reading
            renderReading(reading)
        }
        receiver.start()
        startPublishLoop()
    }

    private fun setupChannelSpinner(
        spinner: android.widget.Spinner,
        initial: Channel,
        onSelected: (Channel) -> Unit,
    ) {
        val channels = Channel.values()
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, channels.map { it.label })
        spinner.setSelection(channels.indexOf(initial).coerceAtLeast(0))
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, pos: Int, id: Long) {
                channels.getOrNull(pos)?.let(onSelected)
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
    }

    private fun renderReading(r: BoardReading) {
        binding.rawValues.text = "TL %.1f  TR %.1f\nBL %.1f  BR %.1f\nTotal %.1f kg".format(
            r.topLeft, r.topRight, r.bottomLeft, r.bottomRight, r.total
        )
        binding.balanceValues.text = "Lean X %.2f   Lean Y %.2f".format(r.balanceX, r.balanceY)
    }

    private fun startPublishLoop() {
        if (publishLoopStarted) return
        publishLoopStarted = true
        uiHandler.post(publishTick)
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(publishTick)
        receiver.stop()
        publisher.close()
        super.onDestroy()
    }
}

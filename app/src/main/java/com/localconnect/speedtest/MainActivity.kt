package com.localconnect.speedtest

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.localconnect.speedtest.client.ClientActivity
import com.localconnect.speedtest.databinding.ActivityMainBinding
import com.localconnect.speedtest.host.HostActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.buttonHost.setOnClickListener {
            startActivity(Intent(this, HostActivity::class.java))
        }
        binding.buttonClient.setOnClickListener {
            startActivity(Intent(this, ClientActivity::class.java))
        }
        binding.buttonProfile.setOnClickListener {
            startActivity(Intent(this, ProfileActivity::class.java))
        }
    }
}

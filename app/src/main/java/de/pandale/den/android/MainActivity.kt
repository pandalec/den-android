package de.pandale.den.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.lifecycle.viewmodel.compose.viewModel
import de.pandale.den.android.ssh.SharedPreferencesDenHostKeyStore
import de.pandale.den.android.ui.DenScreen
import de.pandale.den.android.ui.DenViewModelFactory

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val factory = DenViewModelFactory(SharedPreferencesDenHostKeyStore(applicationContext))
        setContent {
            MaterialTheme {
                DenScreen(viewModel(factory = factory))
            }
        }
    }
}

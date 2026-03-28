package dev.animeshvarma.graeae

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import dev.animeshvarma.graeae.ui.screens.HomeScreen
import dev.animeshvarma.graeae.ui.theme.GraeaeTheme

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: GraeaeViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        viewModel = ViewModelProvider(this)[GraeaeViewModel::class.java]

        setContent {
            GraeaeTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    val uiState by viewModel.uiState.collectAsState()

                    HomeScreen(
                        viewModel = viewModel,
                        uiState = uiState,
                        // Pass the padding down as a modifier!
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }
    }
}
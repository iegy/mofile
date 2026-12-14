package net.iegy.mofile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import net.iegy.mofile.ui.theme.MoFileTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MoFileTheme {
                Scaffold { pad ->
                    Column(
                        Modifier.fillMaxSize().padding(pad).padding(24.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Image(painterResource(R.drawable.mofile_logo), null, Modifier.size(96.dp))
                        Text(stringResource(R.string.access_title), style = MaterialTheme.typography.headlineSmall)
                        Text(stringResource(R.string.access_body))
                        Button({}, Modifier.fillMaxWidth()) { Text(stringResource(R.string.access_pick_folder)) }
                        if (BuildConfig.FULL_ACCESS) OutlinedButton({}, Modifier.fillMaxWidth()) { Text(stringResource(R.string.access_all_files)) }
                        TextButton({}) { Text(stringResource(R.string.access_later)) }
                        Text(stringResource(R.string.credit), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

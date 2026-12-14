package net.iegy.mofile.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.iegy.mofile.R
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.rememberAllFilesRequest
import net.iegy.mofile.ui.rememberFolderPicker
import net.iegy.mofile.ui.rememberSingleFileOpener

/** S01: explains the access choices in plain words. Nothing is requested until the user taps. */
@Composable
fun AccessScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    fun goHome() = nav.navigate(Routes.HOME) { popUpTo(Routes.ACCESS) { inclusive = true } }
    val pick = rememberFolderPicker { goHome() }
    val allFiles = rememberAllFilesRequest { ok -> if (ok) goHome() }
    val openOne = rememberSingleFileOpener()
    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(painterResource(R.drawable.mofile_logo), null, Modifier.size(96.dp))
        Text(stringResource(R.string.access_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(stringResource(R.string.access_body), textAlign = TextAlign.Center)
        Button(pick, Modifier.fillMaxWidth()) { Text(stringResource(R.string.access_pick_folder)) }
        Text(stringResource(R.string.access_pick_folder_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (c.access.fullFlavor) {
            OutlinedButton(allFiles, Modifier.fillMaxWidth()) { Text(stringResource(R.string.access_all_files)) }
            Text(stringResource(R.string.access_all_files_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(openOne, Modifier.fillMaxWidth()) { Text(stringResource(R.string.access_open_one)) }
        TextButton({
            c.settings.update { it.copy(accessChoiceMade = true) }
            goHome()
        }) { Text(stringResource(R.string.access_later)) }
        Text(stringResource(R.string.access_later_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Text(stringResource(R.string.credit), style = MaterialTheme.typography.labelSmall)
    }
}

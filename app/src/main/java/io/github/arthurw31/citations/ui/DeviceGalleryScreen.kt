package io.github.arthurw31.citations.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.arthurw31.citations.DeviceGallery
import io.github.arthurw31.citations.DevicePhoto

/** Photos du téléphone avec recherche. Toucher une photo l'installe sur l'écran de verrouillage. */
@Composable
fun DeviceGalleryScreen(vm: MainViewModel, state: UiState) {
    val ctx = LocalContext.current
    var access by remember { mutableStateOf(DeviceGallery.access(ctx)) }
    var refused by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = DeviceGallery.access(ctx)
        refused = access == DeviceGallery.Access.NONE
        if (!refused) vm.loadDevicePhotos()
    }
    // Le sélecteur d'Android donne aussi accès aux photos en ligne et à sa propre recherche, s'il en a une.
    val smartPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.useDevicePhoto(uri)
    }
    fun openSmartPicker() =
        smartPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    // Au retour dans l'appli, l'autorisation ou les photos ont pu changer.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        access = DeviceGallery.access(ctx)
        if (access != DeviceGallery.Access.NONE) vm.loadDevicePhotos()
    }

    if (access == DeviceGallery.Access.NONE) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Pour chercher dans ta galerie, l'appli a besoin de voir tes photos. Elles restent sur ton téléphone.")
            Button(onClick = { ask.launch(DeviceGallery.permissions) }) { Text("Autoriser l'accès aux photos") }
            if (refused) {
                TextButton(onClick = {
                    ctx.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                    )
                }) { Text("Rien ne se passe ? Ouvrir les réglages de l'appli") }
            }
            OutlinedButton(onClick = ::openSmartPicker) { Text("Choisir une photo sans autorisation") }
        }
        return
    }

    var query by rememberSaveable { mutableStateOf("") }
    var album by rememberSaveable { mutableStateOf<String?>(null) }
    val all = state.devicePhotos
    val albums = remember(all) {
        all.orEmpty().groupingBy { it.album }.eachCount().filterKeys { it.isNotEmpty() }
            .entries.sortedByDescending { it.value }.map { it.key }
    }
    val months = remember(all, query, album) {
        DeviceGallery.search(all.orEmpty(), query, album).groupBy(DevicePhoto::month)
    }
    val grid = rememberLazyGridState()
    LaunchedEffect(query, album) { grid.scrollToItem(0) }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("Date ou album") },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Effacer") }
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        )
        if (albums.size > 1) {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(albums) { name ->
                    FilterChip(
                        selected = album == name, onClick = { album = if (album == name) null else name },
                        label = { Text(name) }
                    )
                }
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(3), state = grid,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    OutlinedButton(onClick = ::openSmartPicker, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.ImageSearch, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Ouvrir le sélecteur Android")
                    }
                    if (access == DeviceGallery.Access.SOME) {
                        Hint("Tu n'as autorisé que certaines photos.")
                        TextButton(onClick = { ask.launch(DeviceGallery.permissions) }) { Text("Autoriser plus de photos") }
                    }
                    if (all == null) Hint("Chargement de ta galerie...")
                    else if (months.isEmpty()) Hint("Aucune photo trouvée.")
                }
            }
            months.forEach { (month, photos) ->
                item(key = "mois $month", span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Spacer(Modifier.height(8.dp))
                        Text(month.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall)
                    }
                }
                items(photos, key = { it.uri.toString() }) { p ->
                    val key = p.uri.toString()
                    PhotoCell(
                        vm.cachedThumb(key), { vm.loadDeviceThumb(p.uri) }, key,
                        label = "Photo de $month, ${p.album}",
                        isSelected = p.uri == state.pickedUri,
                        modifier = Modifier.clickable(onClickLabel = "Mettre sur l'écran de verrouillage") {
                            vm.useDevicePhoto(p.uri)
                        }
                    )
                }
            }
        }
    }
}

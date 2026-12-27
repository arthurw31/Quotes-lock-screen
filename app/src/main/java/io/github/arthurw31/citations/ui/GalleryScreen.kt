package io.github.arthurw31.citations.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Onglet Photos : « Mes fonds » (photos de l'appli) ou « Toute ma galerie » (photos du téléphone). */
@Composable
fun GalleryScreen(vm: MainViewModel, state: UiState) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            listOf("Mes fonds", "Toute ma galerie").forEachIndexed { i, label ->
                SegmentedButton(
                    selected = page == i, onClick = { page = i },
                    shape = SegmentedButtonDefaults.itemShape(i, 2)
                ) { Text(label) }
            }
        }
        if (page == 0) MyPhotos(vm, state) else DeviceGalleryScreen(vm, state)
    }
}

/** Toucher une photo l'installe tout de suite sur l'écran de verrouillage. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MyPhotos(vm: MainViewModel, state: UiState) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
        if (uris.isNotEmpty()) vm.addPhotos(uris)
    }
    var toRemove by rememberSaveable { mutableStateOf<String?>(null) }
    // Les photos ajoutées en dernier apparaissent en premier.
    val photos = state.photos.asReversed()

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(horizontal = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when (photos.size) {
                            0 -> "Aucune photo"
                            1 -> "1 photo"
                            else -> "${photos.size} photos"
                        },
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }) {
                        Icon(Icons.Outlined.AddPhotoAlternate, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Ajouter")
                    }
                }
                if (photos.isEmpty()) {
                    Hint("Ajoute une ou plusieurs photos. L'écran d'accueil ne sera pas modifié.")
                } else {
                    Hint("Touche une photo pour la mettre sur l'écran de verrouillage. Appuie longuement pour la retirer.")
                }
                if (photos.size > 1) {
                    SwitchRow("Changer au hasard chaque nuit", state.rotatePhotos) { vm.setRotatePhotos(it) }
                }
            }
        }
        itemsIndexed(photos, key = { _, name -> name }) { index, name ->
            PhotoCell(
                vm.cachedThumb(name), { vm.loadThumb(name) }, name,
                label = "Photo ${index + 1}",
                isSelected = name == state.currentPhoto,
                modifier = Modifier.combinedClickable(
                    onClickLabel = "Mettre sur l'écran de verrouillage",
                    onLongClickLabel = "Retirer",
                    onLongClick = { toRemove = name },
                    onClick = { vm.usePhoto(name) }
                )
            )
        }
    }

    toRemove?.let { name ->
        AlertDialog(
            onDismissRequest = { toRemove = null },
            title = { Text("Retirer cette photo ?") },
            text = { Text("Elle disparaît de l'appli seulement. L'original reste dans ta galerie.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.removePhoto(name)
                    toRemove = null
                }) { Text("Retirer") }
            },
            dismissButton = { TextButton(onClick = { toRemove = null }) { Text("Annuler") } }
        )
    }
}

@Composable
fun PhotoCell(
    cached: Bitmap?, load: suspend () -> Bitmap?, key: String,
    label: String, isSelected: Boolean, modifier: Modifier
) {
    // Chaque miniature est chargée seulement quand elle arrive à l'écran.
    val thumb by produceState(cached, key) { if (value == null) value = load() }
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.fillMaxWidth().aspectRatio(0.75f).clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(modifier)
            .semantics {
                contentDescription = label
                selected = isSelected
            }
    ) {
        thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (isSelected) {
            Box(Modifier.fillMaxSize().border(4.dp, MaterialTheme.colorScheme.primary, shape))
            Box(
                Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimary)
            }
        }
    }
}

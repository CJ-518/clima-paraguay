package com.example.changewatcher

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * MainActivity.kt
 *
 * Actividad de entrada y pantalla principal, construidas con Jetpack Compose.
 *
 * La actividad elige los colores según los ajustes de apariencia y muestra una de dos pantallas:
 *  - [WatcherScreen]: el último aviso guardado (ya con formato) y su imagen (que se amplía al tocarla,
 *    ver [ImageViewerDialog]); en la esquina inferior derecha de la tarjeta del aviso van los iconos de
 *    abrir la página y copiar el aviso. Debajo del título "Avisos", en letra pequeña, se muestra la fecha y
 *    hora de la última actualización (o "Actualizando…" mientras se revisa). Para actualizar se arrastra
 *    el contenido hacia abajo (ver [PullToRefresh]).
 *  - [SettingsScreen]: notificaciones, pantalla, apariencia y acerca de (ver SettingsScreen.kt).
 *
 * Entre las pestañas de la barra inferior también se puede cambiar deslizando el dedo hacia los lados: las
 * pestañas están en un paginador, así que mientras se desliza se ve la página vecina entrar junto a la actual.
 * En Configuración el deslizamiento cambia entre sus propias secciones y, al llegar a la primera o a la
 * última, sigue con las pestañas.
 *
 *    Bajo los avisos se muestran, si están activados en Configuración, el pronóstico de las ciudades elegidas
 *    ([ForecastCard]) y el último comentario de «Palabras del Meteorólogo» ([CommentCard]); ambos los guarda
 *    [CheckWorker] y se leen con [ForecastParser].
 *
 * Cada vez que la app pasa a primer plano se lanza una revisión (refresh) y, al terminar,
 * se actualiza el último aviso mostrado. Con la app abierta no se envían notificaciones
 * (ver [Foreground] y [CheckWorker]).
 *
 * Al abrir la app también se busca una versión nueva (ver UpdateChecker.kt). Si hay una, se avisa con un
 * diálogo una sola vez por versión (queda anotada en [Prefs.notifiedUpdateVersion]); si el usuario lo
 * ignora, no se vuelve a mostrar.
 *
 * Esta pantalla no descarga nada por sí misma: lanza revisiones de [CheckWorker]
 * y lee el resultado desde [Prefs]. El formato del aviso lo aplica [AlertFormatter].
 */

/** Nombre único de la revisión al abrir la app o al pulsar Actualizar; si se lanza otra, reemplaza a la anterior. */
private const val REFRESH_WORK_NAME = "refresh_on_open"

/** Lanza una revisión de [CheckWorker] (al abrir la app o al arrastrar hacia abajo). Reemplaza a la anterior si sigue en curso. */
private fun enqueueRefresh(ctx: Context) {
    val request = OneTimeWorkRequestBuilder<CheckWorker>()
        .setInputData(workDataOf(CheckWorker.KEY_REFRESH to true))
        .build()
    WorkManager.getInstance(ctx).enqueueUniqueWork(REFRESH_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
}

/** Id de la pestaña de Configuración en la barra inferior (las demás pestañas usan el id de [Sections]). */
private const val SETTINGS_TAB = "settings"

/** Ids de las secciones que se muestran según los ajustes, en el orden elegido (los avisos siempre se muestran). */
private fun visibleSectionIds(cfg: WatchConfig): List<String> = cfg.sectionOrder.filter { id ->
    when (id) {
        "alerts" -> true
        "bulletin" -> cfg.watchBulletins
        "forecast" -> cfg.showForecast || cfg.showComment
        else -> false
    }
}

/** Actividad de entrada (la que se abre desde el icono o desde la notificación). */
class MainActivity : ComponentActivity() {

    /** Sube cada vez que la app pasa a primer plano; la pantalla reacciona lanzando una revisión. */
    private var refreshTick by mutableIntStateOf(0)

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val prefs = remember { Prefs(this) }
            // Ajustes de apariencia: al cambiarlos en Configuración, los colores se actualizan al instante
            var theme by remember { mutableStateOf(prefs.loadTheme()) }
            // Pestaña abierta: el id de una sección o SETTINGS_TAB (Configuración)
            var tab by rememberSaveable { mutableStateOf("alerts") }
            // Sección abierta dentro de Configuración (0 = Notificaciones); se conserva al ir a otra pestaña y volver
            var settingsPage by rememberSaveable { mutableIntStateOf(0) }
            // Versión nueva de la que se avisa con el diálogo (null = no hay nada que mostrar)
            var updateVersion by rememberSaveable { mutableStateOf<String?>(null) }

            // Al abrir la app se busca una versión nueva. Se avisa una sola vez por versión: se anota
            // antes de mostrar el diálogo, así que si el usuario lo ignora no vuelve a aparecer.
            LaunchedEffect(Unit) {
                if (updateVersion != null) return@LaunchedEffect
                val result = Updater.checkForUpdate(this@MainActivity)
                if (result is UpdateResult.Available &&
                    result.release.versionName != prefs.notifiedUpdateVersion
                ) {
                    prefs.notifiedUpdateVersion = result.release.versionName
                    updateVersion = result.release.versionName
                }
            }

            // Al entrar a la app (y cada vez que vuelve a primer plano) se hace un refresh con lo guardado en ajustes.
            LaunchedEffect(refreshTick) {
                if (refreshTick == 0) return@LaunchedEffect
                val cfg = prefs.load()
                if (cfg.departments.isEmpty() && !cfg.watchBulletins && !cfg.showForecast && !cfg.showComment) {
                    return@LaunchedEffect
                }
                enqueueRefresh(this@MainActivity)
            }

            MaterialTheme(colorScheme = appColorScheme(theme)) {
                // Botones de la barra inferior: las secciones activadas, en el orden elegido, y Configuración al final.
                // Se vuelven a leer de los ajustes cada vez que cambia la pestaña (así se ven los cambios hechos en Configuración).
                val tabs = remember(tab) { visibleSectionIds(prefs.load()) + SETTINGS_TAB }
                val currentTab = if (tab in tabs) tab else tabs.first()
                // Las pestañas están en un paginador: al deslizar se ve la página vecina entrar junto a la actual
                val pagerState =
                    rememberPagerState(initialPage = tabs.indexOf(currentTab).coerceAtLeast(0)) { tabs.size }
                val latestTabs by rememberUpdatedState(tabs)
                // Paginador -> pestaña: al terminar de deslizar se anota en cuál quedó
                LaunchedEffect(pagerState) {
                    snapshotFlow { pagerState.settledPage }.collect { p -> latestTabs.getOrNull(p)?.let { tab = it } }
                }
                // Pestaña -> paginador: toques en la barra inferior, botón Atrás, aviso de actualización o cambios en la lista
                LaunchedEffect(currentTab, tabs) {
                    val index = tabs.indexOf(currentTab)
                    if (index >= 0 && pagerState.currentPage != index) pagerState.animateScrollToPage(index)
                }
                // Pestaña que se está viendo (cambia a mitad de camino mientras se desliza)
                val shownTab = tabs.getOrNull(pagerState.currentPage) ?: currentTab
                Surface(Modifier.fillMaxSize()) {
                    // El botón Atrás del teléfono vuelve de Configuración a la primera sección
                    BackHandler(enabled = shownTab == SETTINGS_TAB) { tab = tabs.first() }
                    Column(Modifier.fillMaxSize()) {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            // Más ágil: asienta más rápido y cambia de página con menos recorrido (25 % en vez de 50 %);
                            // la página vecina ya está lista antes de empezar a arrastrar
                            flingBehavior = PagerDefaults.flingBehavior(
                                state = pagerState,
                                snapAnimationSpec = spring(stiffness = Spring.StiffnessMedium),
                                snapPositionalThreshold = 0.25f,
                            ),
                            beyondBoundsPageCount = 1,
                            key = { index -> tabs.getOrNull(index) ?: index },
                        ) { index ->
                            val id = tabs.getOrNull(index) ?: return@HorizontalPager
                            if (id == SETTINGS_TAB) {
                                SettingsScreen(
                                    theme = theme,
                                    onThemeChange = {
                                        theme = it
                                        prefs.saveTheme(it)
                                    },
                                    page = settingsPage,
                                    onPageChange = { settingsPage = it },
                                )
                            } else {
                                WatcherScreen(section = id)
                            }
                        }
                        NavigationBar {
                            tabs.forEach { id ->
                                NavigationBarItem(
                                    selected = id == shownTab,
                                    onClick = { tab = id },
                                    icon = {
                                        Icon(
                                            if (id == SETTINGS_TAB) Icons.Filled.Settings else sectionIcon(id),
                                            contentDescription = if (id == SETTINGS_TAB) "Configuración" else Sections.label(
                                                id
                                            ),
                                        )
                                    },
                                    // Con cinco botones el espacio es poco: letra pequeña, una sola línea y sin cortar palabras
                                    label = {
                                        Text(
                                            if (id == SETTINGS_TAB) "Ajustes" else Sections.label(id),
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            softWrap = false,
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }

                // Aviso de actualización disponible: "Ver" lleva a Configuración, donde se descarga e instala
                updateVersion?.let { version ->
                    AlertDialog(
                        onDismissRequest = { updateVersion = null },
                        title = { Text("Actualización disponible") },
                        text = { Text("Hay una versión nueva ($version). Puedes instalarla desde Configuración.") },
                        confirmButton = {
                            TextButton(onClick = {
                                updateVersion = null
                                settingsPage = SETTINGS_ABOUT_PAGE
                                tab = SETTINGS_TAB
                            }) { Text("Ver") }
                        },
                        dismissButton = {
                            TextButton(onClick = { updateVersion = null }) { Text("Ahora no") }
                        },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        refreshTick++
    }
}

/**
 * Pantalla principal: la sección elegida en la barra inferior, con la cabecera fija arriba.
 * Se actualiza arrastrando el contenido hacia abajo.
 *
 * @param section id de la sección que se muestra (ver [Sections]).
 */
@Composable
fun WatcherScreen(section: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { Prefs(ctx) }
    // Departamentos elegidos en Configuración; se usan para resaltarlos en el aviso
    val selected = remember { prefs.load().departments }
    // Qué se muestra en la sección de pronóstico y de qué ciudades (se leen al abrir la pantalla)
    val showForecast = remember { prefs.load().showForecast }
    val showComment = remember { prefs.load().showComment }
    val forecastCities = remember { prefs.load().forecastCities }

    var lastCheck by remember { mutableStateOf(prefs.lastCheckMillis) }       // hora de la última actualización (0 = ninguna)
    var error by remember { mutableStateOf<String?>(null) }                   // error visible
    var refreshing by remember { mutableStateOf(false) }                      // true = hay una revisión en curso (la informa WorkManager)
    var snapshotName by remember { mutableStateOf(prefs.lastSnapshot) }       // archivo del último aviso guardado
    var alertText by remember { mutableStateOf<String?>(null) }               // texto del último aviso (null = cargando)
    var imageName by remember { mutableStateOf(prefs.lastImage) }             // archivo de la imagen del último aviso
    var alertImage by remember { mutableStateOf<ImageBitmap?>(null) }         // imagen del aviso ya leída (null = sin imagen)
    var showImage by rememberSaveable { mutableStateOf(false) }               // true = imagen ampliada a pantalla completa
    var bulletinName by remember { mutableStateOf(prefs.lastBulletin) }       // archivo del último boletín especial guardado
    var bulletinText by remember { mutableStateOf<String?>(null) }            // texto del boletín (null = cargando o sin boletín)
    var bulletinImageName by remember { mutableStateOf(prefs.lastBulletinImage) } // archivo de la imagen del boletín
    var bulletinImage by remember { mutableStateOf<ImageBitmap?>(null) }      // imagen del boletín ya leída (null = sin imagen)
    var showBulletinImage by rememberSaveable { mutableStateOf(false) }       // true = imagen del boletín ampliada
    var forecastRaw by remember { mutableStateOf(prefs.lastForecast) }        // último pronóstico guardado (todas las ciudades)
    var commentRaw by remember { mutableStateOf(prefs.lastComment) }          // último comentario del meteorólogo guardado

    val askNotificationPermission = rememberNotificationPermissionAsker()

    /** Lanza una revisión (al arrastrar hacia abajo). Reemplaza a la anterior si sigue en curso. */
    fun startRefresh() = enqueueRefresh(ctx)

    // Carga el texto del último aviso guardado. Se repite cada vez que cambia el archivo.
    LaunchedEffect(snapshotName) {
        alertText = if (snapshotName.isBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                SnapshotStore.file(ctx, snapshotName)?.let { f ->
                    runCatching {
                        val content = f.readText()
                        // Lo guardado en versiones antiguas era HTML; lo nuevo ya es texto plano
                        if (snapshotName.endsWith(".html")) SnapshotStore.htmlToText(content) else content
                    }.getOrNull()
                } ?: ""
            }
        }
    }

    // Carga el texto del último boletín especial guardado. Se repite cada vez que cambia el archivo.
    LaunchedEffect(bulletinName) {
        bulletinText = if (bulletinName.isBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                SnapshotStore.file(ctx, bulletinName)?.let { f -> runCatching { f.readText() }.getOrNull() } ?: ""
            }
        }
    }

    // Carga la imagen del boletín (reducida si es enorme). Se repite cada vez que cambia el archivo.
    LaunchedEffect(bulletinImageName) {
        bulletinImage = if (bulletinImageName.isBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                SnapshotStore.imageFile(ctx, bulletinImageName)?.let { f ->
                    runCatching { SnapshotStore.decodeImage(f)?.asImageBitmap() }.getOrNull()
                }
            }
        }
    }

    // Carga la imagen del aviso (reducida si es enorme). Se repite cada vez que cambia el archivo.
    LaunchedEffect(imageName) {
        alertImage = if (imageName.isBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                SnapshotStore.imageFile(ctx, imageName)?.let { f ->
                    runCatching { SnapshotStore.decodeImage(f)?.asImageBitmap() }.getOrNull()
                }
            }
        }
    }

    // Se observa la revisión en WorkManager (la lance quien la lance: la app al abrirse o cualquier página con el
    // gesto de actualizar). Mientras corre se muestra "Actualizando…"; al terminar se lee lo que dejó CheckWorker.
    // Así cada página, aunque se cree después de empezar la revisión (al deslizar), muestra el resultado.
    LaunchedEffect(Unit) {
        WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow(REFRESH_WORK_NAME).collect { infos ->
            refreshing = infos.any { !it.state.isFinished }
            if (!refreshing) {
                lastCheck = prefs.lastCheckMillis
                snapshotName = prefs.lastSnapshot
                imageName = prefs.lastImage
                bulletinName = prefs.lastBulletin
                bulletinImageName = prefs.lastBulletinImage
                forecastRaw = prefs.lastForecast
                commentRaw = prefs.lastComment
            }
        }
    }

    /** Acción de arrastrar para actualizar: valida que haya departamentos, pide el permiso de notificaciones y revisa. */
    fun onRefreshClick() {
        val cfg = prefs.load()
        if (cfg.departments.isEmpty() && !cfg.watchBulletins && !cfg.showForecast && !cfg.showComment) {
            error = "Selecciona al menos un departamento en Configuración"
        } else {
            error = null
            askNotificationPermission()
            startRefresh()
        }
    }

    // Colores del aviso tomados del tema: título, fenómeno esperado y departamentos elegidos
    val alertColors = AlertColors(
        title = MaterialTheme.colorScheme.primary.toArgb(),
        alert = MaterialTheme.colorScheme.error.toArgb(),
        selected = MaterialTheme.colorScheme.tertiary.toArgb(),
        // Números de la fecha y hora de emisión: un violeta fijo, distinto del azul, el rojo y el verde del resto
        // del aviso, en versión clara u oscura según el fondo para que se lea bien en ambos modos
        emission = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
            Color(0xFFCE93D8)
        } else {
            Color(0xFF6A1B9A)
        }.toArgb(),
    )

    // Cabecera: título, hora de la última actualización y error. Siempre queda fija arriba.
    val header: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Título de la sección con la fecha y hora de la última actualización debajo, en letra pequeña
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(Sections.title(section), style = MaterialTheme.typography.titleLarge)
                val lastCheckText = when {
                    refreshing -> "Actualizando…"
                    lastCheck > 0L -> {
                        val formatted = SimpleDateFormat("d MMM, HH:mm", Locale.forLanguageTag("es-PY"))
                            .format(Date(lastCheck))
                        "Última actualización: $formatted"
                    }

                    else -> "Aún no se hizo ninguna actualización"
                }
                Text(lastCheckText, style = MaterialTheme.typography.bodySmall)
            }

            // Mensaje de error, si lo hay
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }

    // Aviso vigente
    val alertsSection: @Composable () -> Unit = {
        // Último aviso guardado, con formato: siempre visible al entrar; se actualiza solo al terminar el refresh
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    snapshotName.isBlank() -> Text(
                        "No hay ningún aviso meteorológico vigente. Aquí aparecerá cuando la página publique uno.",
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    alertText == null -> Text("Cargando…", style = MaterialTheme.typography.bodyMedium)

                    alertText.isNullOrBlank() -> Text(
                        "No se pudo leer el aviso guardado.",
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    else -> {
                        // El aviso con formato; los departamentos elegidos se resaltan con otro color de letra
                        val raw = alertText ?: ""
                        val formatted = remember(raw, selected, alertColors) {
                            AlertFormatter.format(raw, selected, alertColors)
                        }
                        // Color base del texto: el del contenido de la tarjeta, para que se lea en modo claro y oscuro
                        val textColor = LocalContentColor.current.toArgb()
                        AndroidView(
                            modifier = Modifier.fillMaxWidth(),
                            factory = { c ->
                                TextView(c).apply {
                                    textSize = 16f
                                    setLineSpacing(0f, 1.3f)
                                }
                            },
                            update = {
                                it.text = formatted
                                it.setTextColor(textColor)
                            },
                        )
                    }
                }

                // Imagen del aviso (si la página la trae); al tocarla se abre ampliada y con zoom
                val image = alertImage
                if (snapshotName.isNotBlank() && image != null) {
                    Image(
                        bitmap = image,
                        contentDescription = "Imagen del aviso. Toca para ampliar",
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showImage = true },
                    )
                    Text("Toca la imagen para ampliarla", style = MaterialTheme.typography.bodySmall)
                }

                // Iconos al final de la tarjeta, en la esquina inferior derecha: abrir la página y, en la esquina, copiar el aviso
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Abre la página de avisos en el navegador
                    IconButton(onClick = {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PAGE_URL)))
                    }) {
                        Icon(OpenInNewIcon, contentDescription = "Abrir página")
                    }
                    // Copia el aviso tal como se ve (sin colores ni tamaños) al portapapeles
                    IconButton(
                        enabled = !alertText.isNullOrBlank(),
                        onClick = {
                            val text = AlertFormatter.format(alertText ?: "", selected, alertColors).toString()
                            ctx.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("Aviso meteorológico", text))
                            Toast.makeText(ctx, "Aviso copiado al portapapeles", Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Icon(CopyIcon, contentDescription = "Copiar aviso")
                    }
                }
            }
        }
    }

    // Contenido de cada sección según su id
    val sectionContent: @Composable (String) -> Unit = { id ->
        when (id) {
            "alerts" -> alertsSection()
            "bulletin" -> BulletinCard(
                name = bulletinName,
                text = bulletinText,
                image = bulletinImage,
                onImageClick = { showBulletinImage = true },
                selected = selected,
                colors = alertColors,
            )
            // El pronóstico y las palabras del meteorólogo comparten sección
            "forecast" -> {
                if (showForecast) {
                    ForecastCard(raw = forecastRaw, cities = forecastCities, reloadKey = lastCheck.toString())
                }
                if (showComment) CommentCard(raw = commentRaw)
            }

            else -> Unit
        }
    }

    // Pantalla: cabecera fija y, debajo, el contenido de la sección (con scroll si es largo).
    // Arrastrar el contenido hacia abajo actualiza, igual que el botón de la cabecera.
    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)) { header() }
        PullToRefresh(
            refreshing = refreshing,
            onRefresh = { if (!refreshing) onRefreshClick() },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                sectionContent(section)
            }
        }
    }

    // Imagen ampliada a pantalla completa
    val fullImage = alertImage
    if (showImage && fullImage != null) {
        ImageViewerDialog(fullImage, onDismiss = { showImage = false })
    }

    // Imagen del boletín ampliada a pantalla completa
    val fullBulletinImage = bulletinImage
    if (showBulletinImage && fullBulletinImage != null) {
        ImageViewerDialog(fullBulletinImage, onDismiss = { showBulletinImage = false })
    }
}

/**
 * Actualizar arrastrando hacia abajo. Cuando el contenido está arriba del todo y el usuario sigue arrastrando
 * hacia abajo, aparece un círculo de progreso; al soltar pasado el umbral se llama a [onRefresh]. Mientras
 * [refreshing] es true se muestra el círculo girando. Funciona con un contenido que tenga scroll vertical.
 */
@Composable
private fun PullToRefresh(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val thresholdPx = with(density) { 72.dp.toPx() }
    var pull by remember { mutableFloatStateOf(0f) }
    val isRefreshing by rememberUpdatedState(refreshing)
    val doRefresh by rememberUpdatedState(onRefresh)

    val connection = remember(thresholdPx) {
        object : NestedScrollConnection {
            // Si se había estirado y el usuario vuelve a subir, primero se recoge el estiramiento
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.Drag && pull > 0f && available.y < 0f) {
                    val used = maxOf(available.y, -pull)
                    pull += used
                    return Offset(0f, used)
                }
                return Offset.Zero
            }

            // Lo que el contenido no pudo desplazar (ya está arriba del todo) estira el indicador
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.Drag && available.y > 0f && !isRefreshing) {
                    pull = (pull + available.y * 0.5f).coerceAtMost(thresholdPx * 1.5f)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            // Al soltar: si se pasó el umbral se actualiza; en todo caso el indicador vuelve a cero
            override suspend fun onPreFling(available: Velocity): Velocity {
                val stretched = pull > 0f
                if (pull >= thresholdPx && !isRefreshing) doRefresh()
                pull = 0f
                return if (stretched) available else Velocity.Zero
            }
        }
    }

    Box(modifier = modifier.nestedScroll(connection)) {
        content()
        if (pull > 0f || refreshing) {
            val shownPull = if (refreshing) maxOf(pull, thresholdPx * 0.6f) else pull
            Surface(
                shape = CircleShape,
                shadowElevation = 4.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset { IntOffset(0, (shownPull - 48.dp.toPx()).toInt()) },
            ) {
                Box(modifier = Modifier.padding(8.dp), contentAlignment = Alignment.Center) {
                    if (refreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
                    } else {
                        CircularProgressIndicator(
                            progress = { (pull / thresholdPx).coerceIn(0f, 1f) },
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 3.dp,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Tarjeta del último boletín meteorológico especial guardado, con el mismo formato que el aviso
 * (etiquetas en color de título, números de la fecha en rojo y departamentos elegidos resaltados),
 * y los iconos de abrir la página de boletines y copiar el texto.
 *
 * @param name archivo del boletín guardado (vacío = no hay ninguno).
 * @param text texto del boletín (null = cargando; vacío = no se pudo leer).
 * @param image imagen del boletín (el cartel con el mapa y la tabla de sectores); null = el boletín no trae imagen.
 * @param onImageClick se llama al tocar la imagen, para abrirla ampliada.
 */
@Composable
private fun BulletinCard(
    name: String,
    text: String?,
    image: ImageBitmap?,
    onImageClick: () -> Unit,
    selected: Set<String>,
    colors: AlertColors,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                name.isBlank() -> Text(
                    "No hay ningún boletín especial publicado. Aquí aparecerá cuando la página publique uno.",
                    style = MaterialTheme.typography.bodyMedium,
                )

                text == null -> Text("Cargando…", style = MaterialTheme.typography.bodyMedium)

                text.isBlank() -> Text(
                    "No se pudo leer el boletín guardado.",
                    style = MaterialTheme.typography.bodyMedium,
                )

                else -> {
                    val formatted = remember(text, selected, colors) { AlertFormatter.format(text, selected, colors) }
                    val textColor = LocalContentColor.current.toArgb()
                    AndroidView(
                        modifier = Modifier.fillMaxWidth(),
                        factory = { c ->
                            TextView(c).apply {
                                textSize = 16f
                                setLineSpacing(0f, 1.3f)
                            }
                        },
                        update = {
                            it.text = formatted
                            it.setTextColor(textColor)
                        },
                    )
                }
            }

            // Imagen del boletín (si la página la trae); al tocarla se abre ampliada y con zoom
            if (name.isNotBlank() && image != null) {
                Image(
                    bitmap = image,
                    contentDescription = "Imagen del boletín. Toca para ampliar",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onImageClick() },
                )
                Text("Toca la imagen para ampliarla", style = MaterialTheme.typography.bodySmall)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Abre la página de boletines especiales en el navegador (ahí está también el PDF)
                IconButton(onClick = {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BULLETIN_URL)))
                }) {
                    Icon(OpenInNewIcon, contentDescription = "Abrir página de boletines")
                }
                // Copia el boletín al portapapeles
                IconButton(
                    enabled = !text.isNullOrBlank(),
                    onClick = {
                        val plain = AlertFormatter.format(text ?: "", selected, colors).toString()
                        ctx.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Boletín meteorológico especial", plain))
                        Toast.makeText(ctx, "Boletín copiado al portapapeles", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Icon(CopyIcon, contentDescription = "Copiar boletín")
                }
            }
        }
    }
}

/** Icono de cada sección en la barra inferior. */
private fun sectionIcon(id: String): ImageVector = when (id) {
    "alerts" -> WarningIcon
    "bulletin" -> DocumentIcon
    "forecast" -> CloudIcon
    else -> ChatIcon
}

/**
 * Tarjeta del pronóstico: una sección por cada ciudad elegida (en el orden de la página de la DMH). Cada día
 * lleva su icono, el nombre del día en el color del tema, la descripción y, en una línea aparte, la mínima
 * (azul) y la máxima (rojo) en tamaño grande. Los días se separan con una línea fina.
 *
 * @param raw pronóstico guardado por [CheckWorker] (vacío = todavía no se descargó).
 * @param cities ciudades elegidas en Configuración.
 * @param reloadKey cambia con cada actualización, para volver a leer los iconos recién descargados.
 */
@Composable
private fun ForecastCard(raw: String, cities: Set<String>, reloadKey: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val parsed = remember(raw) { ForecastParser.deserialize(raw) }
    val chosen = remember(parsed, cities) {
        ForecastParser.CITIES.filter { it in cities }.map { name -> name to ForecastParser.find(parsed, name) }
    }
    // Azul para la mínima y rojo para la máxima, más claros en modo oscuro para que se lean bien
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val minColor = if (dark) Color(0xFF90CAF9) else Color(0xFF1565C0)
    val maxColor = if (dark) Color(0xFFEF9A9A) else Color(0xFFC62828)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            when {
                cities.isEmpty() -> Text(
                    "Elige al menos una ciudad en Configuración.",
                    style = MaterialTheme.typography.bodyMedium,
                )

                raw.isBlank() -> Text(
                    "Todavía no hay pronóstico guardado. Toca Actualizar para descargarlo.",
                    style = MaterialTheme.typography.bodyMedium,
                )

                else -> chosen.forEach { (name, forecast) ->
                    if (forecast == null) {
                        Text("No se encontró el pronóstico de $name.", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column {
                                Text(
                                    forecast.city,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                if (forecast.updated.isNotBlank()) {
                                    Text(
                                        "Actualizado el ${forecast.updated}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            forecast.days.forEachIndexed { i, day ->
                                if (i > 0) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(1.dp)
                                            .background(MaterialTheme.colorScheme.outlineVariant),
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    WeatherIcon(day.icon, reloadKey)
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            day.label,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                            Text(
                                                "↓ ${if (day.min.isNotEmpty()) day.min + "°" else "—"}",
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = minColor,
                                            )
                                            Text(
                                                "↑ ${if (day.max.isNotEmpty()) day.max + "°" else "—"}",
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = maxColor,
                                            )
                                        }
                                        Text(
                                            day.description,
                                            style = MaterialTheme.typography.bodyMedium,
                                            lineHeight = 22.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(FORECAST_URL)))
                }) {
                    Icon(OpenInNewIcon, contentDescription = "Abrir página de pronósticos")
                }
            }
        }
    }
}

/** Icono del clima guardado en el teléfono (lo descarga [CheckWorker]); si todavía no está, deja el hueco vacío. */
@Composable
private fun WeatherIcon(name: String, reloadKey: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var bitmap by remember(name, reloadKey) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(name, reloadKey) {
        bitmap = if (name.isBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                ForecastParser.iconFile(ctx, name)?.let { f ->
                    runCatching { SnapshotStore.decodeImage(f, 256)?.asImageBitmap() }.getOrNull()
                }
            }
        }
    }
    Box(modifier = Modifier.size(56.dp)) {
        bitmap?.let { Image(bitmap = it, contentDescription = null, modifier = Modifier.fillMaxSize()) }
    }
}

/**
 * Tarjeta del último comentario de «Palabras del Meteorólogo»: título destacado, texto en párrafos separados
 * y con interlineado amplio, y una línea final con el autor y la fecha. Con los iconos de abrir la página
 * y copiar el comentario.
 *
 * @param raw comentario guardado por [CheckWorker] (vacío = todavía no se descargó).
 */
@Composable
private fun CommentCard(raw: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val comment = remember(raw) { ForecastParser.deserializeComment(raw) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                "Palabras del Meteorólogo",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (comment == null) {
                Text(
                    "Todavía no hay ningún comentario guardado. Toca Actualizar para descargarlo.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text(
                    comment.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                // Un Text por párrafo, para que se vea el espacio entre ellos
                comment.body.split("\n\n").filter { it.isNotBlank() }.forEach { paragraph ->
                    Text(
                        paragraph.trim(),
                        style = MaterialTheme.typography.bodyLarge,
                        lineHeight = 26.sp,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
                Column {
                    Text(comment.author, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Publicado ${comment.published}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(METCOMMENT_URL)))
                }) {
                    Icon(OpenInNewIcon, contentDescription = "Abrir página del meteorólogo")
                }
                IconButton(
                    enabled = comment != null,
                    onClick = {
                        val c = comment ?: return@IconButton
                        val plain = "${c.title}\n\n${c.body}\n\n${c.author} - Publicado ${c.published}"
                        ctx.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Palabras del Meteorólogo", plain))
                        Toast.makeText(ctx, "Comentario copiado al portapapeles", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Icon(CopyIcon, contentDescription = "Copiar comentario")
                }
            }
        }
    }
}

/** Icono de aviso (triángulo con signo de exclamación), dibujado igual que [CopyIcon]. */
private val WarningIcon: ImageVector by lazy {
    materialIcon("Warning", "M1,21h22L12,2 1,21zM13,18h-2v-2h2v2zM13,14h-2v-4h2v4z")
}

/** Icono de boletín (hoja con líneas de texto). */
private val DocumentIcon: ImageVector by lazy {
    materialIcon(
        "Description",
        "M14,2H6c-1.1,0 -1.99,0.9 -1.99,2L4,20c0,1.1 0.89,2 1.99,2H18c1.1,0 2,-0.9 2,-2V8l-6,-6zM16,18H8v-2h8v2z" +
                "M16,14H8v-2h8v2zM13,9V3.5L18.5,9H13z"
    )
}

/** Icono del pronóstico (nube). */
private val CloudIcon: ImageVector by lazy {
    materialIcon(
        "Cloud",
        "M19.35,10.04C18.67,6.59 15.64,4 12,4 9.11,4 6.6,5.64 5.35,8.04 2.34,8.36 0,10.91 0,14c0,3.31 2.69,6 6,6h13" +
                "c2.76,0 5,-2.24 5,-5 0,-2.64 -2.05,-4.78 -4.65,-4.96z"
    )
}

/** Icono de las palabras del meteorólogo (globo de diálogo). */
private val ChatIcon: ImageVector by lazy {
    materialIcon(
        "Chat",
        "M20,2H4c-1.1,0 -2,0.9 -2,2v18l4,-4h14c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zM6,9h12v2H6V9z" +
                "M14,14H6v-2h8v2zM18,8H6V6h12v2z"
    )
}

/** Arma un icono de 24x24 a partir del trazo de un icono Material. */
private fun materialIcon(name: String, path: String): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black)).build()

/**
 * Icono de copiar (dos hojas). La librería de iconos que usa el proyecto no lo trae, así que se dibuja aquí
 * con el mismo trazo de los iconos Material.
 */
private val CopyIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "ContentCopy",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = addPathNodes(
            "M16,1L4,1C2.9,1 2,1.9 2,3v14h2L4,3h12L16,1zM19,5L8,5C6.9,5 6,5.9 6,7v14c0,1.1 0.9,2 2,2h11" +
                    "c1.1,0 2,-0.9 2,-2L21,7C21,5.9 20.1,5 19,5zM19,21L8,21L8,7h11L19,21z"
        ),
        fill = SolidColor(Color.Black),
    ).build()
}

/** Icono de abrir en el navegador (cuadro con flecha saliendo), dibujado igual que [CopyIcon]. */
private val OpenInNewIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "OpenInNew",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = addPathNodes(
            "M19,19H5V5h7V3H5C3.89,3 3,3.9 3,5v14c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2v-7h-2V19z" +
                    "M14,3v2h3.59l-9.83,9.83 1.41,1.41L19,6.41V10h2V3H14z"
        ),
        fill = SolidColor(Color.Black),
    ).build()
}

/**
 * Muestra la imagen del aviso a pantalla completa sobre fondo negro.
 * Se puede acercar con dos dedos, mover con un dedo cuando está ampliada, y volver al tamaño normal
 * con doble toque. Se cierra con la X o con el botón Atrás del teléfono.
 */
@Composable
fun ImageViewerDialog(image: ImageBitmap, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        var size by remember { mutableStateOf(IntSize.Zero) }

        /** Limita el desplazamiento para que la imagen ampliada no se salga de la pantalla. */
        fun clamp(o: Offset, s: Float): Offset {
            val maxX = size.width * (s - 1f) / 2f
            val maxY = size.height * (s - 1f) / 2f
            return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .onSizeChanged { size = it },
        ) {
            Image(
                bitmap = image,
                contentDescription = "Imagen del aviso ampliada",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = {
                            scale = 1f
                            offset = Offset.Zero
                        })
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = (scale * zoom).coerceIn(1f, 6f)
                            scale = newScale
                            offset = if (newScale == 1f) Offset.Zero else clamp(offset + pan, newScale)
                        }
                    }
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    ),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp),
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Cerrar", tint = Color.White)
            }
        }
    }
}

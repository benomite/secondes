package io.github.benomite.secondes

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import fr.bobl.secondes.export.ExportRoute
import fr.bobl.secondes.export.isReadable
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var showSettings by mutableStateOf(false)
    private var showExport by mutableStateOf(false)

    // The day whose second plays, with what its clip on this phone is; null while none does.
    private var watching by mutableStateOf<Pair<JournalDay, VideoInfo>?>(null)

    /**
     * The journal open on the screen: its days, kept on the phone first, sent to its own Drive folder and brought from
     * it outside the screen, and the seconds picked here for it. Held by the activity, not the composition, so the
     * notification's tap can close an open second picker.
     */
    private class OpenJournal(val folderId: String, val sync: JournalSync, val days: DayPicks = DayPicks())

    private var open: OpenJournal? = null
    private val syncScope = MainScope()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    // The journals of this phone (each a Drive folder), and the Google access that creates, joins, renames and checks them.
    private lateinit var selection: JournalSelection
    private lateinit var google: GoogleAuthorization
    private val drive = DriveFolders()

    /**
     * The journal of [folderId], with its own days file and its own Drive folder: only its days and its members are
     * shown. With no Google access granted without a screen, its days stay pending here.
     */
    private fun openJournal(folderId: String): OpenJournal = open?.takeIf { it.folderId == folderId }
        ?: OpenJournal(
            folderId,
            JournalSync(
                FileLocalJournal(journalDaysFile(filesDir, folderId)),
                DriveRemoteJournal(
                    folderId = { folderId },
                    token = ::driveToken,
                    // Each day's second goes with it, cut here into a file of its own, and comes back as that file.
                    // Each journal keeps its seconds apart: two journals may hold a day of the same date and member.
                    secondsDir = File(secondsDir(this), folderId),
                    cutter = TransformerSecondCutter(applicationContext),
                ),
            ),
        ).also { open = it }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app draws behind the system bars; each screen keeps its controls clear of them with the insets.
        enableEdgeToEdge()
        selection = JournalSelection(JournalPrefs.of(this))
        google = GoogleAuthorization(this)
        BehindReminderWorker.schedule(this)
        setContent {
            SecondesTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    // A phone with a journal opens the one it showed last; otherwise it signs in, then creates or joins one.
                    when (val start = selection.screen) {
                        is JournalScreen.Open -> {
                            val shown = remember(start.journal.folderId) { openJournal(start.journal.folderId) }
                            // Opening a journal brings its days and checks that its folder can still be opened, and
                            // its name in Drive; a lost one says so.
                            LaunchedEffect(start.journal.folderId) {
                                syncScope.launch { shown.sync.syncOnOpen() }
                                checkAccess(start.journal)
                            }
                            // Each journal's screen starts afresh: nothing of another journal's shows on it.
                            key(start.journal.folderId) { JournalHome(start.journal, shown) }
                        }
                        else -> JournalStart(start)
                    }
                }
            }
        }
    }

    /** A journal: its calendar, the second picker, the import, the settings, the film, and the way to the others. */
    @Composable
    private fun JournalHome(stored: StoredJournal, shown: OpenJournal) {
                    val journal = shown.sync
                    val days = shown.days
                    val safeArea = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                    // The reminder is on by default, so the notification permission is asked at launch.
                    val reminderOn = remember { ReminderPrefs.of(this@MainActivity).settings()?.enabled == true }
                    AskNotificationPermission(reminderOn)

                    val today = LocalDate.now()
                    val scope = rememberCoroutineScope()
                    var readingImport by remember { mutableStateOf(false) }
                    // The selected items are read, then shown on the calendar as a preview; nothing is saved yet.
                    val picker = rememberLauncherForActivityResult(
                        ActivityResultContracts.PickMultipleVisualMedia(),
                    ) { uris ->
                        if (uris.isNotEmpty()) {
                            readingImport = true
                            scope.launch {
                                val zone = ZoneId.systemDefault()
                                val read = withContext(Dispatchers.IO) {
                                    uris.mapIndexed { i, uri -> readForImport(this@MainActivity, i + 1, uri, zone) }
                                }
                                days.startImport(read, journal.days.value.keys)
                                readingImport = false
                            }
                        }
                    }

                    var message by remember { mutableStateOf<Int?>(null) }

                    // Opens the second picker on a day once the video is read; a photo or an unreadable video opens nothing and says so.
                    fun pickSecond(date: LocalDate, videoUri: String) {
                        // A closed journal takes no more days.
                        if (stored.closed) return
                        scope.launch {
                            val uri = Uri.parse(videoUri)
                            val notAVideo = withContext(Dispatchers.IO) { isNotAVideo(mimeTypeOf(this@MainActivity, uri)) }
                            val video = if (notAVideo) null else withContext(Dispatchers.IO) { readVideoInfo(this@MainActivity, uri) }
                            message = when {
                                notAVideo -> R.string.not_a_video
                                video == null -> R.string.video_unreadable
                                else -> null
                            }
                            if (video != null) days.open(date, videoUri, video)
                        }
                    }

                    var dayToFill by rememberSaveable { mutableStateOf<LocalDate?>(null) }
                    val pickOne = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                        val date = dayToFill
                        dayToFill = null
                        // The day's video is read again to cut its second, when the day is sent, maybe after the app closed.
                        uri?.let(::keepReadAccess)
                        if (date != null && uri != null) pickSecond(date, uri.toString())
                    }

                    val journalDays by journal.days.collectAsState()
                    var notSaved by remember { mutableStateOf(false) }

                    // Picks a video for a day, empty or filled by anyone; a member with no name yet types it first.
                    fun fillDay(date: LocalDate) {
                        if (stored.closed) return
                        if (MemberPrefs.of(this@MainActivity).name() == null) {
                            showSettings = true
                            return
                        }
                        message = null
                        dayToFill = date
                        pickOne.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    }

                    // A day of this member's whose video is still on this phone reopens it, on its second, to choose
                    // another one. Any other day plays its second, from its clip kept on this phone, whoever filled it.
                    // A day whose clip cannot be read here (filled on another phone before the seconds were sent to
                    // the folder) is replaced by a video picked here. In a closed journal, every readable day plays
                    // and nothing picks a video (see [dayTap]).
                    fun openDay(day: JournalDay, closed: Boolean) {
                        val own = day.author == MemberPrefs.of(this@MainActivity).name()
                        scope.launch {
                            val source = (day.source ?: day.clip).takeIf { own && !closed }
                            val ownReadable = source != null &&
                                withContext(Dispatchers.IO) { isReadable(this@MainActivity, source.videoUri) }
                            val video = if (ownReadable) {
                                null
                            } else {
                                withContext(Dispatchers.IO) { readVideoInfo(this@MainActivity, Uri.parse(day.clip.videoUri)) }
                            }
                            when (dayTap(filled = true, closed, importing = false, ownReadable, video != null)) {
                                DayTap.RESELECT -> pickSecond(day.date, source!!.videoUri)
                                DayTap.WATCH -> watching = day to video!!
                                DayTap.FILL -> fillDay(day.date)
                                DayTap.NOTHING -> message = R.string.video_unreadable
                            }
                        }
                    }

                    val picking = days.picking
                    // Only a day of this journal plays here: one left playing in another journal does not show.
                    val watched = watching?.takeIf { (day, _) -> journalDays[day.date] == day }
                    val importing = days.importing
                    if (showExport) {
                        // The film of this journal, at any time, a closed one's too.
                        ExportRoute(
                            days = journalDays.values,
                            today = today,
                            onBack = { showExport = false },
                            modifier = safeArea,
                            journalName = stored.name,
                        )
                    } else if (showSettings) {
                        // The days picked so far are held by the activity, so a visit to the settings keeps them.
                        ReminderSettingsScreen(onBack = { showSettings = false }, modifier = safeArea)
                    } else if (picking != null) {
                        BackHandler { days.cancel() }
                        // The frames of the strip are read off the main thread; blank tiles show until they are there.
                        // (remember + LaunchedEffect rather than produceState: lint's ProduceStateDoesNotAssignValue
                        // misread the assignment there and failed ./gradlew lint.)
                        var stripFrames by remember(picking.videoUri) { mutableStateOf(emptyList<ImageBitmap?>()) }
                        LaunchedEffect(picking.videoUri) {
                            val times = stripFrameTimes(picking.video.durationMs, STRIP_FRAME_COUNT)
                            stripFrames = withContext(Dispatchers.IO) { readStrip(this@MainActivity, Uri.parse(picking.videoUri), times) }
                        }
                        SecondPickerScreen(
                            date = picking.date,
                            author = MemberPrefs.of(this@MainActivity).name(),
                            video = picking.video,
                            initialWindow = picking.window,
                            stripFrames = stripFrames,
                            onConfirm = { window ->
                                scope.launch {
                                    val frame = withContext(Dispatchers.IO) {
                                        readFrame(this@MainActivity, Uri.parse(picking.videoUri), window.startMs)
                                    }
                                    // A frame that cannot be read leaves a black thumbnail: the day is filled all the same.
                                    days.confirm(window, frame ?: ImageBitmap(1, 1))
                                    // The day replaces whoever filled it, is saved here, then sent when the server answers.
                                    val author = MemberPrefs.of(this@MainActivity).name()
                                    notSaved = author == null ||
                                        !journal.fill(picking.date, SharedClip(picking.videoUri, window), author)
                                    if (!notSaved) syncScope.launch { journal.pushPending() }
                                }
                            },
                            // Another video for the same day: the picker closes and the video chooser opens on that day.
                            onOtherVideo = {
                                days.cancel()
                                fillDay(picking.date)
                            },
                            onBack = days::cancel,
                            player = { window, playing, modifier -> LoopingSecondPlayer(picking.videoUri, window, playing, modifier) },
                            modifier = safeArea,
                        )
                    } else if (watched != null) {
                        val (day, video) = watched
                        BackHandler { watching = null }
                        DaySecondScreen(
                            date = day.date,
                            author = day.author,
                            video = video,
                            // Another video for the day: the video chooser opens on it, as for an empty day; not in a
                            // closed journal, whose days are only read.
                            onOtherVideo = if (stored.closed) {
                                null
                            } else {
                                {
                                    watching = null
                                    fillDay(day.date)
                                }
                            },
                            onBack = { watching = null },
                            player = { modifier -> LoopingSecondPlayer(day.clip.videoUri, day.clip.window, true, modifier) },
                            modifier = safeArea,
                        )
                    } else {
                        if (importing != null) BackHandler { days.cancelImport() }
                        // The journal's days, this member's and the others', each in its author's color; during an
                        // import, with the previewed videos on their days.
                        JournalCalendarScreen(
                            clips = days.clips(journalDays.values, MemberPrefs.of(this@MainActivity).name().orEmpty()),
                            today = today,
                            journalName = stored.name,
                            // Not during an import preview: the days are being chosen there. A closed journal stays
                            // readable: its filled days play, but it takes no more days.
                            onPlay = { clip ->
                                val day = journalDays[clip.date]
                                if (importing == null) {
                                    if (day != null) {
                                        openDay(day, stored.closed)
                                    } else if (!stored.closed) {
                                        fillDay(clip.date)
                                    }
                                }
                            },
                            // An empty day takes the single video picked for it, as the user's explicit choice.
                            onFill = { if (dayTap(false, stored.closed, importing != null, false, false) == DayTap.FILL) fillDay(it) },
                            previewDays = importing?.byDay?.keys.orEmpty(),
                            modifier = safeArea.padding(horizontal = 16.dp),
                            top = {
                                if (importing != null) {
                                    Column(modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                                        ImportPreviewPanel(
                                            plan = importing,
                                            existing = journalClips(journalDays.values, days.picks).associate { it.date to it.thumbnail },
                                            onChoose = days::chooseForImport,
                                            onConfirm = {
                                                // The chosen days are saved here, signed with this member's name, then sent.
                                                val author = MemberPrefs.of(this@MainActivity).name()
                                                if (author == null) {
                                                    showSettings = true
                                                } else {
                                                    val saved = days.confirmImport(journal, author)
                                                    if (saved != null) {
                                                        notSaved = !saved
                                                        syncScope.launch { journal.pushPending() }
                                                    }
                                                }
                                            },
                                            onCancel = days::cancelImport,
                                        )
                                    }
                                }
                            },
                            bottom = {
                                if (notSaved) Text(stringResource(R.string.day_not_saved))
                                if (readingImport) Text(stringResource(R.string.import_reading))
                                message?.let { Text(stringResource(it)) }
                                if (importing == null) {
                                    HomeActions(
                                        // The system photo picker, restricted to videos: Google Photos' library shows there when it is the phone's cloud media app.
                                        // A member with no name yet types it first: the imported days are signed with it.
                                        onImport = {
                                            message = null
                                            if (MemberPrefs.of(this@MainActivity).name() == null) {
                                                showSettings = true
                                            } else {
                                                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                                            }
                                        },
                                        onFilm = { showExport = true },
                                        onSettings = { showSettings = true },
                                        importEnabled = !readingImport,
                                        onJournals = selection::showList,
                                        closed = stored.closed,
                                    )
                                }
                            },
                        )
                    }
    }

    /**
     * Around the journals: sign-in, then create (named, in a place of the user's Drive) or join one; after a creation,
     * how to share it; the journals of the phone, to open, rename, close, reopen or remove; and when a journal's
     * folder is lost, saying so. Each Drive action asks Google for the drive.file access first.
     */
    @Composable
    private fun JournalStart(start: JournalScreen) {
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<Int?>(null) }
        // The Drive picker, open to join a journal or to choose where a new one goes, with its access token.
        var picker by remember { mutableStateOf<Pair<StartAction, String>?>(null) }
        var waitingConsent by rememberSaveable { mutableStateOf<StartAction?>(null) }
        // The journal being created: its name, and the Drive folder it goes in (the root of My Drive while none).
        var newName by rememberSaveable { mutableStateOf("") }
        var placeId by rememberSaveable { mutableStateOf<String?>(null) }
        var placeName by rememberSaveable { mutableStateOf<String?>(null) }
        // The journal being renamed, and its new name, while Google's access is asked.
        var renaming by remember { mutableStateOf<Pair<StoredJournal, String>?>(null) }

        // Runs [action] once Google granted the access.
        fun run(action: StartAction, token: String) {
            when (action) {
                StartAction.SIGN_IN -> selection.signedIn()
                StartAction.CREATE -> scope.launch {
                    val name = newName.trim()
                    busy = true
                    // The folder carries the journal's name, in the place the user chose.
                    val folderId = try {
                        withContext(Dispatchers.IO) { drive.create(token, name, placeId) }
                    } catch (e: IOException) {
                        null
                    }
                    busy = false
                    message = when {
                        folderId == null -> R.string.journal_create_failed
                        !selection.created(folderId, name) -> R.string.journal_not_saved
                        else -> null
                    }
                    if (folderId != null && message == null) {
                        newName = ""
                        placeId = null
                        placeName = null
                        // The days kept from before a phone held several journals go to it now, if it is the first.
                        val created = openJournal(folderId)
                        syncScope.launch { created.sync.syncOnOpen() }
                    }
                }
                StartAction.JOIN, StartAction.PICK_PLACE ->
                    if (!GoogleCloud.pickerSetUp) {
                        message = R.string.picker_not_set_up
                    } else {
                        picker = action to token
                    }
                StartAction.RENAME -> {
                    val (journal, name) = renaming ?: return
                    renaming = null
                    scope.launch {
                        busy = true
                        // The Drive folder takes the new name first: the other members see it at their next sync.
                        val renamed = try {
                            withContext(Dispatchers.IO) { drive.rename(token, journal.folderId, name) }
                            true
                        } catch (e: IOException) {
                            false
                        }
                        busy = false
                        message = when {
                            !renamed -> R.string.rename_failed
                            !selection.renamed(journal.folderId, name) -> R.string.journals_not_saved
                            else -> null
                        }
                    }
                }
            }
        }

        val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val action = waitingConsent
            waitingConsent = null
            val token = if (result.resultCode == RESULT_OK) google.tokenFrom(result.data) else null
            if (token == null) message = R.string.sign_in_failed else if (action != null) run(action, token)
        }

        // Asks Google for the access, through its own sign-in and consent screen when needed, then runs [action].
        fun authorizeThen(action: StartAction) {
            message = null
            busy = true
            scope.launch {
                val authorization = google.authorize()
                busy = false
                when (authorization) {
                    is DriveAuthorization.Granted -> run(action, authorization.accessToken)
                    is DriveAuthorization.NeedsConsent -> {
                        waitingConsent = action
                        consent.launch(IntentSenderRequest.Builder(authorization.intentSender).build())
                    }
                    DriveAuthorization.Failed -> message = R.string.sign_in_failed
                }
            }
        }

        val picking = picker
        if (picking != null) {
            val (purpose, token) = picking
            DrivePickerScreen(token, GoogleCloud.PICKER_API_KEY, GoogleCloud.PROJECT_NUMBER) { answer ->
                picker = null
                message = when (answer) {
                    // The folder picked is where the new journal's folder goes.
                    is PickerAnswer.Picked -> if (purpose == StartAction.PICK_PLACE) {
                        placeId = answer.folderId
                        placeName = answer.name.ifBlank { answer.folderId }
                        null
                    } else if (selection.joined(answer.folderId, answer.name.ifBlank { answer.folderId })) {
                        // The family's days come in as soon as the folder is joined, and this phone's go out.
                        null
                    } else {
                        R.string.journal_not_saved
                    }
                    PickerAnswer.Cancelled -> null
                    PickerAnswer.Failed -> R.string.picker_failed
                }
            }
            return
        }

        // Moves to another screen, leaving the message of this one behind.
        fun go(move: () -> Unit) {
            message = null
            move()
        }
        when (start) {
            JournalScreen.SignIn, JournalScreen.Choose -> WelcomeScreen(
                signedIn = start == JournalScreen.Choose,
                busy = busy,
                message = message,
                onSignIn = { authorizeThen(StartAction.SIGN_IN) },
                onCreate = { go(selection::startCreating) },
                onJoin = { authorizeThen(StartAction.JOIN) },
            )
            JournalScreen.Create -> CreateJournalScreen(
                name = newName,
                onNameChange = { newName = it },
                placeName = placeName,
                busy = busy,
                message = message,
                onChoosePlace = { authorizeThen(StartAction.PICK_PLACE) },
                onCreate = { if (newName.isNotBlank()) authorizeThen(StartAction.CREATE) },
                onBack = { go(selection::back) },
            )
            JournalScreen.Journals -> JournalListScreen(
                journals = selection.journals,
                shown = open?.folderId,
                busy = busy,
                message = message,
                onOpen = { if (!selection.open(it.folderId)) message = R.string.journals_not_saved },
                onRename = { journal, name ->
                    renaming = journal to name
                    authorizeThen(StartAction.RENAME)
                },
                onSetClosed = { journal, closed ->
                    message = if (selection.setClosed(journal.folderId, closed)) null else R.string.journals_not_saved
                },
                // Forgotten on this phone only: no Drive call, the folder and every member's days stay.
                onRemove = { journal ->
                    if (selection.removed(journal.folderId)) {
                        message = null
                        if (open?.folderId == journal.folderId) open = null
                    } else {
                        message = R.string.journals_not_saved
                    }
                },
                onCreate = { go(selection::startCreating) },
                onJoin = { authorizeThen(StartAction.JOIN) },
                onBack = { go(selection::back) },
            )
            is JournalScreen.Share -> ShareJournalScreen(
                journal = start.journal,
                onOpenDrive = { openInDrive(start.journal) },
                onOpenJournal = selection::openShared,
            )
            is JournalScreen.AccessLost -> AccessLostScreen(
                journal = start.journal,
                busy = busy,
                message = message,
                onJoin = { authorizeThen(StartAction.JOIN) },
                onCreate = { go(selection::startCreating) },
                onJournals = { go(selection::showList) },
            )
            is JournalScreen.Open -> Unit
        }
    }

    /**
     * Asks Drive whether [journal]'s folder can still be opened. Without the access granted silently, or without an
     * answer from Drive, nothing is decided and the journal stays open, as it does offline.
     */
    private suspend fun checkAccess(journal: StoredJournal) {
        val authorization = google.authorize() as? DriveAuthorization.Granted ?: return
        val state = withContext(Dispatchers.IO) { drive.state(authorization.accessToken, journal.folderId) }
        selection.accessChecked(journal, state)
    }

    /** The journal shown, if one is: its days and the seconds picked for it. */
    private fun shownJournal(): OpenJournal? = (selection.screen as? JournalScreen.Open)?.let { openJournal(it.journal.folderId) }

    /**
     * The Drive access token for the journal's sync, called off the main thread. Only an access Google grants
     * without a screen: a sign-in or a consent to give fails with an [IOException], and the days stay pending.
     */
    private fun driveToken(): String =
        when (val authorization = runBlocking { google.authorize() }) {
            is DriveAuthorization.Granted -> authorization.accessToken
            else -> throw IOException("no Google access to Drive without the sign-in screen")
        }

    /** Opens the journal's folder in the Drive app, or the browser, where it is shared. */
    private fun openInDrive(journal: StoredJournal) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://drive.google.com/drive/folders/${Uri.encode(journal.folderId)}")))
        } catch (e: ActivityNotFoundException) {
            // Neither Drive nor a browser: the steps on the screen still say where to share it.
        }
    }

    override fun onStart() {
        super.onStart()
        // Opening the app sends the days filled offline to the journal's Drive folder, then brings the other members'
        // days, and its name as Drive has it now, renamed by any member.
        (selection.screen as? JournalScreen.Open)?.journal?.let { stored ->
            val shown = openJournal(stored.folderId)
            syncScope.launch {
                shown.sync.syncOnOpen()
                checkAccess(stored)
            }
        }
        // While the app is open, the network coming back sends the days filled offline.
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                syncScope.launch { open?.sync?.pushPending() }
            }
        }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(callback)
        networkCallback = callback
    }

    override fun onStop() {
        networkCallback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        networkCallback = null
        super.onStop()
    }

    override fun onDestroy() {
        syncScope.cancel()
        super.onDestroy()
    }

    /**
     * Keeps the right to read the picked video after the app closes. A picker that grants no lasting access
     * leaves it as it was: the video then reads until the app closes, and the export leaves its day out, saying so.
     */
    private fun keepReadAccess(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            // No lasting access offered: the video stays readable for as long as the app runs.
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The falling-behind notification's tap leaves the settings, or the second picker, for the calendar.
        if (intent.action == ACTION_OPEN_CALENDAR) {
            showSettings = false
            showExport = false
            watching = null
            shownJournal()?.days?.cancel()
        }
    }

    companion object {
        /** The action of the falling-behind notification's tap: it opens the calendar screen. */
        const val ACTION_OPEN_CALENDAR = "io.github.benomite.secondes.OPEN_CALENDAR"
    }
}

/**
 * What the user asked for around the journals, waiting for Google's access: sign in, create a journal, choose where
 * its folder goes, join one, or rename one.
 */
private enum class StartAction { SIGN_IN, CREATE, PICK_PLACE, JOIN, RENAME }

/** Asks for the notification permission (Android 13 and later) whenever [reminderOn] becomes true. */
@Composable
private fun AskNotificationPermission(reminderOn: Boolean) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(reminderOn) {
        if (reminderOn && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !canPostNotifications(context)) {
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** The reminder's off switch and threshold, saved as soon as the user changes them to a valid value. */
@Composable
private fun ReminderSettingsScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember { ReminderPrefs.of(context) }
    // Unreadable saved settings show the defaults, and are overwritten only once the user changes something.
    val saved = remember { prefs.settings() ?: ReminderSettings() }
    var enabled by remember { mutableStateOf(saved.enabled) }
    var thresholdText by remember { mutableStateOf(saved.threshold.toString()) }
    var touched by remember { mutableStateOf(false) }
    val threshold = parseThreshold(thresholdText)
    AskNotificationPermission(enabled && touched)
    LaunchedEffect(enabled, threshold, touched) {
        // The switch is saved even while the field holds an invalid number: the last valid threshold is kept.
        if (touched) prefs.save(settingsToSave(enabled, threshold, prefs.settings() ?: saved))
    }
    BackHandler(onBack = onBack)

    val member = remember { MemberPrefs.of(context) }
    var name by remember { mutableStateOf(member.name().orEmpty()) }

    Column(modifier = modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(R.string.settings), style = MaterialTheme.typography.titleLarge)
        // The name the days filled here are signed with, for the other members of the journal.
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                member.save(it)
            },
            label = { Text(stringResource(R.string.member_name)) },
            isError = name.isBlank(),
            supportingText = { if (name.isBlank()) Text(stringResource(R.string.member_name_missing)) },
            singleLine = true,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.reminder_switch), modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = {
                enabled = it
                touched = true
            })
        }
        OutlinedTextField(
            value = thresholdText,
            onValueChange = {
                thresholdText = it
                touched = true
            },
            label = { Text(stringResource(R.string.reminder_threshold)) },
            enabled = enabled,
            isError = threshold == null,
            supportingText = { if (threshold == null) Text(stringResource(R.string.reminder_threshold_invalid)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
        )
        SecondaryButton(text = stringResource(R.string.back), onClick = onBack)
    }
}

/** The MIME type of [uri]; null when the provider does not say it or cannot be asked. */
private fun mimeTypeOf(context: Context, uri: Uri): String? = try {
    context.contentResolver.getType(uri)
} catch (e: Exception) {
    null
}

/**
 * Reads what the import preview needs of one selected item: a photo is not read further; a video gives its
 * length and size, its shooting day (metadata creation date, else the picker's DATE_TAKEN) and its first frame.
 */
private fun readForImport(context: Context, position: Int, uri: Uri, zone: ZoneId): ImportRead {
    val mimeType = mimeTypeOf(context, uri)
    if (isNotAVideo(mimeType)) return ImportRead(position, uri.toString(), mimeType, null, null, null)
    val video = readVideoInfo(context, uri)
    val captureDate = toPickedVideos(listOf(readPickerItem(context, uri))).single().captureDate
    val shotOn = shootingDay(readCreationDate(context, uri), captureDate, zone)
    val thumbnail = if (video != null && shotOn != null) readFrame(context, uri, secondWindowAt(0, video.durationMs).startMs) else null
    return ImportRead(position, uri.toString(), mimeType, video, shotOn, thumbnail)
}

/** Reads DATE_TAKEN from the picker URI; a picker that does not expose it, or a failing query, gives no date. */
private fun readPickerItem(context: Context, uri: Uri): PickerItem {
    val date = try {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_TAKEN), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        }
    } catch (e: Exception) {
        null
    }
    return PickerItem(uri.toString(), date)
}

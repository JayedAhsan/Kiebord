package com.codepotro.borno.feature.ime.screenshot

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Gboard-style "recent screenshot" strip, local-only.
 *
 * When the user has opted in (Settings > Clipboard > Show Recent Screenshot)
 * and granted the Photos permission, [refresh] looks up the newest image in
 * the Screenshots bucket taken within the last [WINDOW_MINUTES] minutes and
 * exposes it as [pendingScreenshot] so the keyboard can show a thumbnail pill.
 * Tapping the pill inserts the image into the editor (handled by the service);
 * dismissing it persists the media id so the same screenshot is not shown
 * again, while a newer screenshot will be.
 *
 * Nothing here touches the network: the query and thumbnail decode happen
 * entirely on-device, and only the single latest screenshot is ever read.
 */
data class RecentScreenshot(
    val mediaId: Long,
    val uri: Uri,
    val mimeType: String,
    val thumbnail: Bitmap?
)

/**
 * Thumbnail resolution for the square clipboard card
 * (user 2026-12-16: screenshot cards look blurry).
 *
 * The old request was Size(256, 256): loadThumbnail fits
 * the WHOLE screenshot inside that box, so a 1080x2400
 * portrait screenshot came back about 115px wide, and the
 * square card (about 240px on screen at the default
 * 4 columns, about 500px at 2 columns / Separate 1-each)
 * upscaled it 2-4x. The card only ever shows a square
 * crop (ContentScale.Crop, TopCenter), so decode for the
 * SHORT side instead: request a box whose short side is
 * [thumbnailTargetPx] and whose long side has room for
 * the aspect ratio, then keep only the square crop the
 * card displays. 512px covers the largest card at about
 * 1:1 and the default 4-column card with 2x oversampling.
 *
 * Memory stays bounded two ways: the stored bitmap is
 * the square crop only (512x512 ARGB = 1 MB, not the
 * full 512x1138 portrait frame), and the target steps
 * down when many screenshots are held at once
 * (up to 15 held at once), so memory stays bounded.
 * Internal so unit tests can verify it.
 */
internal fun thumbnailTargetPx(count: Int): Int = when {
    count <= 16 -> 512
    count <= 32 -> 384
    else -> 320
}

/** loadThumbnail request box: short side = target, long
 *  side room for aspect ratios up to 4:1. A square
 *  512x512 request is what made portrait shots 115px
 *  wide; Size(512, 2048) returns them 512px wide. */
internal fun thumbnailRequestSize(
    width: Int,
    height: Int,
    targetPx: Int
): Pair<Int, Int> =
    if (height >= width) targetPx to targetPx * 4
    else targetPx * 4 to targetPx

/** Square crop the card displays: top-center, matching
 *  ScreenshotCard's Crop + TopCenter alignment (portrait:
 *  top square; landscape: centre square). Returns
 *  (x, y, side). The pill/chip show the same square, so
 *  pill and card now show the same region. */
internal fun thumbnailCropRect(
    width: Int,
    height: Int
): Triple<Int, Int, Int> {
    val side = minOf(width, height).coerceAtLeast(0)
    return Triple((width - side) / 2, 0, side)
}

/** Sample size for the fallback decode: keep the decoded
 *  SHORT side at or above the target (so the square crop
 *  is sharp), but never decode an extreme-aspect strip
 *  at full size (long side capped near 4x target, the
 *  2026-12-14 bug-hunt bound). 1080x2400 at target 512
 *  samples by 2 -> 540x1200, crop 540, scale to 512. */
internal fun thumbnailSampleSize(
    width: Int,
    height: Int,
    thumbPx: Int
): Int {
    if (width <= 0 || height <= 0 || thumbPx <= 0) return 1
    val minDim = minOf(width, height)
    val maxDim = maxOf(width, height)
    var sample = 1
    while (minDim / (sample * 2) >= thumbPx ||
        maxDim / sample > thumbPx * 4
    ) {
        sample *= 2
    }
    return sample
}

class RecentScreenshotManager(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var refreshJob: Job? = null
    private var lastQueryAtMs = 0L
    private var cachedDismissedIds: LinkedHashSet<Long>? = null

    /** Compose-observable Photos permission state, refreshed
     *  whenever the clipboard loads or the permission popup
     *  returns, so the panel card appears/disappears live. */
    var photoPermissionGranted by mutableStateOf(false)
        private set
    var photoPermissionPartial by mutableStateOf(false)
        private set

    var pendingScreenshot by mutableStateOf<RecentScreenshot?>(null)
        private set

    /** Latest screenshots for the clipboard panel (user count, no time window). */
    var clipboardScreenshots by mutableStateOf<List<RecentScreenshot>>(emptyList())
        private set
    private var autoHideJob: Job? = null
    private var pillVisible = true
    private var clipboardJob: Job? = null
    private var pillDurationSec = 15
    private var observer: ContentObserver? = null
    private var observeEnabled = false
    private var observePillDurationSec = 15
    private var observeClipboardCount = 5
    private var observeDebounceJob: Job? = null

    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun hasPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(appContext, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    /** Android 14+ "Select photos" partial access: new
     *  screenshots stay invisible, so it is NOT enough;
     *  the user must choose "Allow all". */
    fun hasPartialPermission(): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        return !hasPermission() && ContextCompat.checkSelfPermission(
            appContext, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun refreshPermissionState() {
        photoPermissionGranted = hasPermission()
        photoPermissionPartial = hasPartialPermission()
    }

    /** True once the in-panel permission popup has been
     *  shown automatically; after that the panel card's
     *  Allow button is the retry path (no nagging popup
     *  on every clipboard tap). */
    fun permissionAskedBefore(): Boolean =
        try { prefs.getBoolean(KEY_PERMISSION_ASKED, false) } catch (_: Exception) { false }

    /**
     * Show the system Photos permission popup in place
     * (user feedback 2026-12-16: first Clipboard tap should
     * ask here, not send the user to Settings first).
     * [onResult] runs on the main thread with the grant
     * state; partial "Select photos" counts as not granted.
     */
    fun requestPermission(context: Context, onResult: (Boolean) -> Unit) {
        refreshPermissionState()
        if (photoPermissionGranted) { onResult(true); return }
        try {
            prefs.edit().putBoolean(KEY_PERMISSION_ASKED, true).commit()
        } catch (_: Exception) {}
        permissionResultCallback = { granted ->
            refreshPermissionState()
            onResult(granted && hasPermission())
        }
        try {
            context.startActivity(
                Intent(context, PhotosPermissionActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
            )
        } catch (_: Exception) {
            permissionResultCallback = null
            onResult(false)
        }
    }

    /**
     * Re-check MediaStore for a fresh screenshot. Call when the keyboard opens.
     * Any failure (feature off, permission missing/revoked, no screenshot,
     * query error) simply leaves no strip showing.
     */
    fun refresh(enabled: Boolean, pillDurationSec: Int = 15, force: Boolean = false) {
        this.pillDurationSec = pillDurationSec
        if (!enabled || !hasPermission()) {
            // Cancel in-flight query too: it would resurrect the pill
            // after the feature was turned off / permission revoked.
            refreshJob?.cancel()
            autoHideJob?.cancel()
            pendingScreenshot = null
            return
        }
        // Throttle: keyboard can reopen several times a minute; a query
        // younger than 3s with a pill already showing needs no re-check.
        // Still restart the auto-hide timer: it was paused while hidden.
        val now = System.currentTimeMillis()
        if (!force && pendingScreenshot != null && now - lastQueryAtMs < 3_000L) {
            scheduleAutoHide(pendingScreenshot)
            return
        }
        lastQueryAtMs = now
        refreshJob?.cancel()
        refreshJob = scope.launch {
            // A screenshot the user already dismissed (or sent)
            // stays hidden; the newest NOT-dismissed one shows.
            // A bounded dismissed-id SET, not a high-water mark:
            // the HWM conflated identity with ordering, so a
            // never-shown older screenshot was suppressed after
            // the newest was dismissed+deleted, an older-by-date
            // higher-id screenshot resurrected, and after a
            // MediaStore id-space reset (storage cleared / new
            // profile) every new screenshot id sat below the
            // stored mark and the pill died permanently.
            val dismissed = dismissedMediaIds()
            val pending = withContext(Dispatchers.IO) {
                queryLatestScreenshot(dismissed)
            }
            if (!isActive) return@launch
            // Any image change anywhere (WhatsApp download, camera)
            // fires the observer: if the newest screenshot is the one
            // already showing, keep it and its running auto-hide timer
            // instead of resetting the timer on every photo (the pill
            // effectively never hid in a busy chat). Timer inactive
            // means it was paused while hidden: restart it.
            if (pending != null && pending.mediaId == pendingScreenshot?.mediaId) {
                // Adopt a recovered thumbnail / changed MIME
                // for the same id without resetting the timer:
                // a transient decode failure otherwise left
                // the placeholder pill until a different
                // screenshot arrived.
                val current = pendingScreenshot
                if (current != null &&
                    ((pending.thumbnail != null &&
                        current.thumbnail == null) ||
                        pending.mimeType != current.mimeType)
                ) {
                    pendingScreenshot = pending
                }
                if (autoHideJob?.isActive != true) scheduleAutoHide(pendingScreenshot)
                return@launch
            }
            pendingScreenshot = pending
            scheduleAutoHide(pending)
        }
    }

    /**
     * Auto-hide after the user's pill duration (0 = until dismissed);
     * dismiss() persists the id so the same screenshot never reappears as
     * a pill (it stays in the clipboard panel). The timer only runs while
     * the keyboard is up: [stopObserving] pauses it and the next [refresh]
     * restarts the full duration, so closing the keyboard quickly does
     * not permanently dismiss a pill the user barely saw.
     */
    /**
     * Pause/resume the auto-hide timer with pill visibility
     * (bug hunt 2026-12-14 08:44): the timer only paused on
     * keyboard hide, so opening clipboard/tools/translator
     * longer than the remaining duration expired the pill
     * unseen - and dismiss() persists the id, so it never
     * came back. A screenshot taken while a panel was open
     * likewise timed out unseen via the observer.
     */
    /** Live pill-duration change (split-screen Settings):
     *  update the observer's copy too and restart a showing
     *  pill's auto-hide on the new duration instead of the
     *  old timer running to its old deadline. */
    fun updatePillDuration(durationSec: Int) {
        pillDurationSec = durationSec
        observePillDurationSec = durationSec
        if (pendingScreenshot != null && pillVisible) {
            scheduleAutoHide(pendingScreenshot)
        }
    }

    fun setPillVisible(visible: Boolean) {
        pillVisible = visible
        if (!visible) {
            autoHideJob?.cancel()
        } else if (pendingScreenshot != null &&
            autoHideJob?.isActive != true
        ) {
            scheduleAutoHide(pendingScreenshot)
        }
    }

    private fun scheduleAutoHide(pending: RecentScreenshot?) {
        autoHideJob?.cancel()
        if (pending != null && pillDurationSec > 0 && pillVisible) {
            autoHideJob = scope.launch {
                delay(pillDurationSec * 1000L)
                if (pendingScreenshot?.mediaId == pending.mediaId) dismiss()
            }
        }
    }

    /**
     * Live-watch MediaStore while the keyboard is open: a screenshot taken
     * with the keyboard up shows the pill immediately, without needing to
     * close/reopen the keyboard.
     */
    fun startObserving(enabled: Boolean, pillDurationSec: Int = 15, clipboardCount: Int = 5) {
        observeEnabled = enabled
        observePillDurationSec = pillDurationSec
        observeClipboardCount = clipboardCount
        if (!enabled || !hasPermission()) { stopObserving(); return }
        if (observer != null) return
        val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                // MediaStore may fire several times while the file is
                // written; debounce, then force-refresh past the throttle.
                observeDebounceJob?.cancel()
                observeDebounceJob = scope.launch {
                    delay(600)
                    refresh(observeEnabled, observePillDurationSec, force = true)
                    refreshClipboard(observeEnabled, observeClipboardCount)
                }
            }
        }
        try {
            appContext.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, obs
            )
            observer = obs
        } catch (_: Exception) {
        }
    }

    fun stopObserving() {
        // Keyboard hidden: pause the pill auto-hide timer (see scheduleAutoHide).
        // Cancel an in-flight refresh as well, or it completes while
        // hidden, restarts the timer, and dismiss() persists an id the
        // user never saw.
        refreshJob?.cancel()
        autoHideJob?.cancel()
        observeDebounceJob?.cancel()
        // Clipboard-screenshot load too: it finished after
        // hide and repopulated thumbnails while hidden.
        clipboardJob?.cancel()
        observer?.let {
            try { appContext.contentResolver.unregisterContentObserver(it) } catch (_: Exception) {}
        }
        observer = null
    }

    private var clipboardLoadCount: Int = -1

    /** Load latest screenshots for clipboard panel (same opt-in gate). */
    fun refreshClipboard(enabled: Boolean, count: Int = 5) {
        refreshPermissionState()
        if (!enabled || !hasPermission()) {
            clipboardJob?.cancel()
            clipboardScreenshots = emptyList()
            return
        }
        // Panel-open refresh used to cancel the keyboard-show preload
        // and restart the same MediaStore query + thumbnail decodes
        // (cancellation does not interrupt the blocking IO), making
        // screenshots arrive later than the preload would have.
        if (clipboardJob?.isActive == true && clipboardLoadCount == count) return
        clipboardJob?.cancel()
        clipboardLoadCount = count
        clipboardJob = scope.launch {
            val reuse = clipboardScreenshots.associate { it.mediaId to it.thumbnail }
            val found = withContext(Dispatchers.IO) {
                queryScreenshots(
                    limit = count.coerceIn(1, 15),
                    windowMinutes = null, reuseThumbs = reuse
                )
            }
            // A query finishing after clear()/feature-off must not repopulate.
            // Same ids as before (unrelated image change): keep the
            // existing list instead of recomposing the panel grid.
            // Also republish same ids when a previously
            // failed thumbnail recovered.
            if (isActive &&
                (found.map { it.mediaId } !=
                    clipboardScreenshots.map { it.mediaId } ||
                    found.any { f ->
                        f.thumbnail != null &&
                            clipboardScreenshots.firstOrNull {
                                it.mediaId == f.mediaId
                            }?.thumbnail == null
                    })
            ) {
                clipboardScreenshots = found
            }
        }
    }

    /** Hide the strip and remember this screenshot so it is not shown again. */
    fun dismiss() {
        autoHideJob?.cancel()
        pendingScreenshot?.let { rememberDismissed(it.mediaId) }
        pendingScreenshot = null
    }

    /** Hide the strip after a successful insert/copy, same persistence as dismiss. */
    fun consume() = dismiss()

    fun clear() {
        stopObserving()
        refreshJob?.cancel()
        clipboardJob?.cancel()
        autoHideJob?.cancel()
        pendingScreenshot = null
        // Password/incognito fields must not show clipboard-panel
        // screenshots loaded in a previous field either.
        clipboardScreenshots = emptyList()
    }

    private fun dismissedMediaIds(): Set<Long> {
        cachedDismissedIds?.let { return it }
        val loaded = try {
            val stored = prefs.getString(KEY_DISMISSED_MEDIA_IDS, null)
            if (stored != null) {
                ScreenshotDismissal.parse(stored)
            } else {
                // Legacy high-water mark: honour that one id as
                // dismissed, but stop treating it as a floor.
                val legacy = prefs.getLong(KEY_DISMISSED_MEDIA_ID, -1L)
                if (legacy >= 0L) linkedSetOf(legacy) else linkedSetOf()
            }
        } catch (_: Exception) {
            // Do not cache the failure: the old code cached -1
            // forever, so one prefs hiccup resurrected every
            // dismissed screenshot for the process lifetime.
            return emptySet()
        }
        cachedDismissedIds = loaded
        return loaded
    }

    private fun rememberDismissed(mediaId: Long) {
        try {
            val kept = ScreenshotDismissal.withDismissed(dismissedMediaIds(), mediaId)
            cachedDismissedIds = kept
            // commit(), not apply(): death before the async
            // flush resurrected the dismissed pill.
            prefs.edit()
                .putString(KEY_DISMISSED_MEDIA_IDS, ScreenshotDismissal.serialize(kept))
                .commit()
        } catch (_: Exception) {
        }
    }

    private fun queryLatestScreenshot(dismissedIds: Set<Long>): RecentScreenshot? =
        queryScreenshots(
            limit = 1,
            windowMinutes = WINDOW_MINUTES,
            skipIds = dismissedIds
        ).firstOrNull()

    private fun queryScreenshots(
        limit: Int,
        windowMinutes: Long?,
        reuseThumbs: Map<Long, Bitmap?> = emptyMap(),
        skipIds: Set<Long> = emptySet()
    ): List<RecentScreenshot> {
        return try {
            val cutoffSeconds = System.currentTimeMillis() / 1000L - (windowMinutes ?: 0L) * 60L
            val projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.DATE_ADDED,
                // Orientation decides the thumbnail request
                // box (short side = target); without it a
                // square request shrinks portrait shots to
                // about 115px wide and the card looks blurry.
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT
            )
            val thumbTargetPx = thumbnailTargetPx(limit)
            // RELATIVE_PATH exists on API 29+; older versions rely on the bucket name.
            val selection: String
            val selectionArgs: Array<String>
            val dateClause = if (windowMinutes != null) " AND ${MediaStore.Images.Media.DATE_ADDED} >= ?" else ""
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                selection = "(${MediaStore.Images.Media.BUCKET_DISPLAY_NAME} = ? OR " +
                    "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ? OR " +
                    "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?)" + dateClause
                // Path SEGMENT match only: "%Screenshots%" also matched
                // ScreenshotsBackup/ and Screenshots-old/ folders.
                selectionArgs = if (windowMinutes != null)
                    arrayOf("Screenshots", "%/Screenshots/%", "Screenshots/%", cutoffSeconds.toString())
                else arrayOf("Screenshots", "%/Screenshots/%", "Screenshots/%")
            } else {
                selection = "${MediaStore.Images.Media.BUCKET_DISPLAY_NAME} = ?" + dateClause
                selectionArgs = if (windowMinutes != null)
                    arrayOf("Screenshots", cutoffSeconds.toString())
                else arrayOf("Screenshots")
            }
            appContext.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                // _ID tiebreak: same-second screenshots otherwise order
                // arbitrarily and limit-1 can pick the older/dismissed one.
                "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC"
            )?.use { cursor ->
                val results = mutableListOf<RecentScreenshot>()
                // Bounded scan: dismissed rows are skipped before
                // any thumbnail decode, but a gallery full of
                // dismissed screenshots must not scan forever.
                var scanned = 0
                // Bound covers dismissed rows on top of the
                // scan window: 64 dismissed newest screenshots
                // otherwise stopped the scan before the 65th,
                // undismissed one and no pill ever showed.
                while (cursor.moveToNext() && results.size < limit &&
                    scanned < MAX_SCAN_ROWS + skipIds.size
                ) {
                    scanned++
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID))
                    if (id in skipIds) continue
                    val dateAddedSec = cursor.getLong(
                        cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                    )
                    val mime = cursor.getString(
                        cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                    )?.takeIf { it.startsWith("image/") } ?: "image/png"
                    val uri = ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id
                    )
                    val srcWidth = try {
                        cursor.getInt(cursor.getColumnIndexOrThrow(
                            MediaStore.Images.Media.WIDTH))
                    } catch (_: Exception) { 0 }
                    val srcHeight = try {
                        cursor.getInt(cursor.getColumnIndexOrThrow(
                            MediaStore.Images.Media.HEIGHT))
                    } catch (_: Exception) { 0 }
                    // Reuse the already-decoded thumbnail for a known
                    // id: observer refreshes re-decoded up to 15
                    // bitmaps per unrelated image change.
                    // Never reuse a cached null: a transient
                    // decode failure showed the placeholder
                    // forever for that id. Also re-decode a
                    // reused bitmap that is smaller than the
                    // current target (decoded at a smaller tier, or by an
                    // older low-resolution request), so quality
                    // recovers instead of staying blurry.
                    val reused = reuseThumbs[id]
                    // Unknown source size: reuse whatever we
                    // have instead of re-decoding on every
                    // observer refresh.
                    val expectedShort = if (srcWidth > 0 && srcHeight > 0)
                        minOf(minOf(srcWidth, srcHeight), thumbTargetPx)
                    else 0
                    val thumb = if (reused != null &&
                        minOf(reused.width, reused.height) >= expectedShort * 9 / 10
                    ) reused else loadThumbnail(uri, srcWidth, srcHeight, thumbTargetPx)
                    results += RecentScreenshot(id, uri, mime, thumb)
                }
                results
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun loadThumbnail(
        uri: Uri,
        srcWidth: Int,
        srcHeight: Int,
        targetPx: Int
    ): Bitmap? {
        return try {
            val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                srcWidth > 0 && srcHeight > 0
            ) {
                // Short side = target, long side room for
                // the aspect ratio. The old square
                // Size(256, 256) fitted the whole portrait
                // screenshot inside 256px height, leaving it
                // about 115px wide in a 240-500px card.
                val (reqW, reqH) = thumbnailRequestSize(srcWidth, srcHeight, targetPx)
                appContext.contentResolver.loadThumbnail(uri, Size(reqW, reqH), null)
            } else {
                decodeSampled(uri, targetPx)
            }
            decoded?.let { cropThumbnailForCard(it, targetPx) }
        } catch (_: Exception) {
            try {
                decodeSampled(uri, targetPx)?.let { cropThumbnailForCard(it, targetPx) }
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                // OOM is an Error: it escaped and crashed
                // the IME instead of showing no thumbnail.
                null
            }
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    /**
     * Keep only the square crop the card displays (see
     * [thumbnailCropRect]), scaled down to [targetPx] with
     * filtering when the decode came back larger. Storing
     * the full portrait frame at this resolution would
     * cost 2.3 MB per screenshot instead of 1 MB, for
     * pixels no surface ever shows (card, pill and chip
     * are all square crops; inserting uses the original
     * Uri, untouched). On any failure the decoded bitmap
     * is returned as-is rather than losing the thumbnail.
     */
    private fun cropThumbnailForCard(bitmap: Bitmap, targetPx: Int): Bitmap {
        // result tracks the newest valid bitmap: after the
        // crop replaces (and recycles) the decode, a scale
        // failure must return the crop, not the recycled
        // original.
        var result = bitmap
        return try {
            val (x, y, side) = thumbnailCropRect(bitmap.width, bitmap.height)
            if (side <= 0) return bitmap
            if (side != bitmap.width || side != bitmap.height) {
                result = Bitmap.createBitmap(bitmap, x, y, side, side)
                if (result !== bitmap) bitmap.recycle()
            }
            if (side > targetPx) {
                val scaled = Bitmap.createScaledBitmap(
                    result, targetPx, targetPx, true
                )
                if (scaled !== result) result.recycle()
                result = scaled
            }
            result
        } catch (_: Exception) {
            result
        } catch (_: OutOfMemoryError) {
            result
        }
    }

    private fun decodeSampled(uri: Uri, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        appContext.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        // Bounds failure (-1) or an extreme-aspect image
        // (20000x400 strip in Screenshots) kept sample=1
        // under the old both-dims rule and decoded full
        // size (bug hunt 2026-12-14 17:44).
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null
        }
        val sample = thumbnailSampleSize(
            bounds.outWidth, bounds.outHeight, targetPx
        )
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return appContext.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
    }

    companion object {
        private const val PREFS_NAME = "kiebord_recent_screenshot"
        private const val KEY_DISMISSED_MEDIA_ID = "dismissed_media_id"
        private const val KEY_DISMISSED_MEDIA_IDS = "dismissed_media_ids"
        private const val KEY_PERMISSION_ASKED = "permission_asked_in_panel"

        /** Set by [requestPermission]; invoked once by
         *  [PhotosPermissionActivity] with the grant state. */
        @Volatile
        var permissionResultCallback: ((Boolean) -> Unit)? = null
        private const val MAX_SCAN_ROWS = 64
        private const val WINDOW_MINUTES = 60L
    }
}

/**
 * Bounded dismissed-screenshot id set (pure, unit-tested).
 * Insertion-ordered, oldest evicted past [MAX_DISMISSED]; stale
 * ids are harmless after a MediaStore id-space reset because
 * membership, not ordering, decides suppression.
 */
object ScreenshotDismissal {
    // Must cover the whole refresh scan window
    // (MAX_SCAN_ROWS = 64): at 32, dismissing 33 screenshots
    // within the hour evicted the first id while it was
    // still inside both the 1-hour window and the scan, so
    // its pill resurrected (bug hunt 2026-12-15).
    const val MAX_DISMISSED = 64

    fun parse(stored: String): LinkedHashSet<Long> {
        val out = LinkedHashSet<Long>()
        for (part in stored.split(',')) {
            part.trim().toLongOrNull()?.let { out.add(it) }
        }
        return trim(out)
    }

    fun serialize(ids: Collection<Long>): String = ids.joinToString(",")

    fun withDismissed(ids: Collection<Long>, mediaId: Long): LinkedHashSet<Long> {
        val out = LinkedHashSet(ids)
        out.remove(mediaId)
        out.add(mediaId)
        return trim(out)
    }

    private fun trim(ids: LinkedHashSet<Long>): LinkedHashSet<Long> {
        while (ids.size > MAX_DISMISSED) {
            ids.remove(ids.first())
        }
        return ids
    }
}

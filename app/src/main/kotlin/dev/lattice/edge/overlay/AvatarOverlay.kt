package dev.lattice.edge.overlay

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.Box
import android.graphics.PixelFormat
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.lattice.edge.avatar.AvatarMood
import dev.lattice.edge.avatar.AvatarSignal
import dev.lattice.edge.avatar.CompanionName
import dev.lattice.edge.avatar.DockEdge
import dev.lattice.edge.avatar.DragGate
import dev.lattice.edge.avatar.EdgeDock
import dev.lattice.edge.avatar.FrameClock
import dev.lattice.edge.avatar.OverlayGuard
import dev.lattice.edge.avatar.OverlayMacros
import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.graph
import dev.lattice.edge.tts.SpeechController
import dev.lattice.edge.ui.MainActivity
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * The companion everywhere ("Val" until renamed, #108): a floating avatar bubble drawn over other apps (TYPE_APPLICATION_OVERLAY) by
 * [dev.lattice.edge.service.AssistantService]. Tap opens the ask panel, drag (past touch slop) moves
 * the bubble and snaps it to the nearest edge, long-press opens the app. TalkBack gets the same tap
 * and long-press as button actions. All calls must be on the main thread.
 *
 * Without the "draw over other apps" grant nothing is added: [show] returns false. While
 * [ScreenGuard] reports a call, a focused password field or full-screen video, the windows are hidden.
 */
class AvatarOverlay(private val ctx: Context, private val scope: CoroutineScope) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val pm = ctx.getSystemService(PowerManager::class.java)
    private val atlasStore = AvatarAtlasStore(ctx)
    private val mood = AvatarMood(System.currentTimeMillis())

    private var bubbleView: BubbleFrame? = null
    private var bubbleOwner: OverlayLifecycleOwner? = null
    private var panelView: PanelFrame? = null
    private var panelOwner: OverlayLifecycleOwner? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var clockJob: Job? = null
    private var guardJob: Job? = null
    private var askJob: Job? = null
    private var atlasJob: Job? = null
    private var speechJob: Job? = null
    /** Full text of the current answer for read-aloud; the panel shows only a preview. */
    private var answerText: String? = null
    private var hidden = false
    private var lastOutsideCloseMs = 0L

    private var pose by mutableStateOf(mood.pose)
    private var poseStart by mutableLongStateOf(mood.poseStartMs)
    private var frame by mutableIntStateOf(0)
    private var atlas by mutableStateOf<AvatarSprite?>(null)
    private var themeMode by mutableStateOf(ThemeMode.SYSTEM)
    private var panel by mutableStateOf(PanelState())
    // Not "name": its generated setter would clash with setName(String) on the JVM.
    private var companionName by mutableStateOf(CompanionName.DEFAULT)
    private var sizeDp by mutableIntStateOf(EdgeDock.BUBBLE_DP)

    val isShowing: Boolean get() = bubbleView != null

    private val density get() = ctx.resources.displayMetrics.density
    private val bubblePx get() = (sizeDp * density).roundToInt()
    private val marginPx get() = (EdgeDock.MARGIN_DP * density).roundToInt()

    /** Screen on/off and Battery Saver restart the frame clock (it stops while the screen is off). */
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { restartClock() }
    }

    fun setTheme(mode: ThemeMode) { themeMode = mode }

    /** The companion's name (#108) for the panel, the TalkBack label and the clipboard label. */
    fun setName(raw: String) {
        companionName = CompanionName.normalize(raw)
        updateLabel()
    }

    /**
     * Bubble diameter in dp (clamped and snapped by [EdgeDock.bubbleDp]). While showing, the window is
     * resized in place: same edge, same relative height, kept on screen. An open panel closes, since it
     * was placed against the old bubble.
     */
    fun setSize(dp: Int) {
        val d = EdgeDock.bubbleDp(dp)
        if (d == sizeDp) return
        val v = bubbleView
        val p = bubbleParams
        if (v == null || p == null) { sizeDp = d; return }
        val (w, h, top, bottom) = screen()
        val edge = EdgeDock.snap(p.x + bubblePx / 2, w)
        val f = EdgeDock.toFraction(p.y, h, bubblePx)
        sizeDp = d
        p.width = bubblePx; p.height = bubblePx
        p.x = EdgeDock.dockedX(edge, w, bubblePx, marginPx)
        p.y = EdgeDock.clampY(EdgeDock.fromFraction(f, h, bubblePx), h, bubblePx, top, bottom)
        runCatching { wm.updateViewLayout(v, p) }
        closePanel()
    }

    /** Re-reads the imported atlas (after an import or a reset in the app). */
    fun reloadAtlas() {
        // A sheet can be up to 8.4 MP (about 33 MB decoded): decode off the main thread, publish on [scope].
        atlasJob?.cancel()
        atlasJob = scope.launch { atlas = withContext(Dispatchers.IO) { atlasStore.load() } }
    }

    fun signal(s: AvatarSignal) {
        mood.on(s, System.currentTimeMillis())
        sync()
    }

    private fun sync() {
        val changed = mood.pose != pose || mood.poseStartMs != poseStart
        pose = mood.pose; poseStart = mood.poseStartMs
        updateLabel()
        if (changed) restartClock()
    }

    /** TalkBack label follows the pose, whichever path changed it (signal or timeout). */
    private fun updateLabel() {
        val v = bubbleView ?: return
        val label = "$companionName, ${pose.label}. Tap to ask, long-press to open the app."
        if (v.contentDescription != label) v.contentDescription = label
    }

    /** Adds the bubble. Returns false without the overlay grant or if the system refuses the window. */
    fun show(edge: DockEdge, yFraction: Float): Boolean {
        if (bubbleView != null) return true
        if (!Settings.canDrawOverlays(ctx)) return false
        reloadAtlas()
        val (w, h, top, bottom) = screen()
        val y = EdgeDock.clampY(EdgeDock.fromFraction(yFraction, h, bubblePx), h, bubblePx, top, bottom)
        val params = overlayParams(focusable = false).apply {
            width = bubblePx; height = bubblePx
            x = EdgeDock.dockedX(edge, w, bubblePx, marginPx)
            this.y = y
        }
        val owner = OverlayLifecycleOwner()
        val compose = ComposeView(ctx).apply {
            owner.attachTo(this)
            // The frame around it is the one accessible node (a button); the drawing is decoration.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setContent { LatticeEdgeTheme(themeMode) { AvatarBubble(companionName, pose, frame, atlas, sizeDp.dp) } }
        }
        val frameView = BubbleFrame(ctx).apply {
            owner.attachTo(this)
            addView(compose)
        }
        if (runCatching { wm.addView(frameView, params) }.isFailure) { owner.destroy(); return false }
        owner.resume()
        bubbleView = frameView; bubbleOwner = owner; bubbleParams = params
        updateLabel()
        ContextCompat.registerReceiver(
            ctx, powerReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        "¢wV&D¦ö"Ò66÷RæÆVæ6‚°¢6öÖ&–æR…67&VVäwV&Bæ–ä6ÆÂÂ67&VVäwV&Bç77v÷&Df–VÆBÂ67&VVäwV&BægVÆÅ67&VVâ’²6ÆÂÂvBÂgVÆÂÓà¢÷fW&Æ”wV&Bæ†–FU&V6öâ†6ÆÂÂvBÂgVÆÂ¢Òæ6öÆÆV7B²&V6öâÓâ6WD†–FFVâ‡&V6öâÒçVÆÂ’Ğ¢Ğ¢òòF†RæVÂw27V²õ7F÷–ÆÂföÆÆ÷w2F†R6†&VB7VV6‚7FFR‚3"’à¢7VV6„¦ö"Ò66÷RæÆVæ6‚°¢7G‚æw&‚ç7VV6‚ç7FFRæ6öÆÆV7B²2Óà¢fÂöâÒ2æ—47F—fR…7VV6„6öçG&öÆÆW"äõdU$Ä•ô”B¢–b‡æVÂç7V¶–ærÒöâ’æVÂÒæVÂæ6÷’‡7V¶–ærÒöâ¢Ğ¢Ğ¢6–væÂ„fF%6–væÂäV&VB¢&W7F'D6Æö6²‚¢&WGW&âG'VP¢Ğ ¢gVâ†–FR‚’°¢6Æ÷6UæVÂ‚¢6Æö6´¦ö#òæ6æ6VÂ‚“²6Æö6´¦ö"ÒçVÆÀ¢wV&D¦ö#òæ6æ6VÂ‚“²wV&D¦ö"ÒçVÆÀ¢7VV6„¦ö#òæ6æ6VÂ‚“²7VV6„¦ö"ÒçVÆÀ¢–b†'V&&ÆUf–WrÒçVÆÂ’'Vä6F6†–ær²7G‚çVç&Vv—7FW%&V6V—fW"‡÷vW%&V6V—fW"’Ğ¢'V&&ÆUf–WsòæÆWB²bÓâ'Vä6F6†–ær²vÒç&VÖ÷fUf–Wt–ÖÖVF–FR‡b’ÒĞ¢'V&&ÆT÷væW#òæFW7G&÷’‚¢'V&&ÆUf–WrÒçVÆÃ²'V&&ÆT÷væW"ÒçVÆÃ²'V&&ÆU&×2ÒçVÆÀ¢Ğ ¢ò¢¢wV&C¢†–FR&÷F‚v–æF÷w2Böæ6R†æòæ–ÖF–öâ’Â6†÷rv–âv†VâF†R&V6öâ6ÆV'2â¢ğ¢&—fFRgVâ6WD†–FFVâ†ƒ¢&ööÆVâ’°¢–b†‚ÓÒ†–FFVâ’&WGW&à¢†–FFVâÒ€¢–b†‚’6Æ÷6UæVÂ‚¢'V&&ÆUf–Wsòçf—6–&–Æ—G’Ò–b†‚’f–WrätôäRVÇ6Rf–Wråd•4”$ÄP¢&W7F'D6Æö6²‚¢Ğ ¢ò¢¢&÷FF–öâ÷"F—7Æ’6†ævS¢¶VWF†RFö6¶VBVFvRæBF†R&VÆF—fR†V–v‡Bâ¢ğ¢gVâöä6öæf–wW&F–öä6†ævVB‚’°¢fÂbÒ'V&&ÆUf–Wró¢&WGW&à¢fÂÒ'V&&ÆU&×2ó¢&WGW&à¢fÂ†öÆErÂòÂòÂò’ÒÆ7E67&VVâó¢67&VVâ‚¢fÂVFvRÒVFvTFö6²ç6æ‡ç‚²'V&&ÆU‚ò"ÂöÆEr¢fÂöÆD‚ÒÆ7E67&VVãòæ‚ó¢67&VVâ‚’æ€¢fÂbÒVFvTFö6²çFôg&7F–öâ‡ç’ÂöÆD‚Â'V&&ÆU‚¢fÂ‡rÂ‚ÂF÷Â&÷GFöÒ’Ò67&VVâ‚¢ç‚ÒVFvTFö6²æFö6¶VE‚†VFvRÂrÂ'V&&ÆU‚ÂÖ&v–å‚¢ç’ÒVFvTFö6²æ6Æ×’„VFvTFö6²æg&öÔg&7F–öâ†bÂ‚Â'V&&ÆU‚’Â‚Â'V&&ÆU‚ÂF÷Â&÷GFöÒ¢'Vä6F6†–ær²vÒçWFFUf–WtÆ–÷WB‡bÂ’Ğ¢6Æ÷6UæVÂ‚¢Ğ ¢ò¢¢öæR7&—FR6Æö6²f÷"'V&&ÆRæBæVÃ²7F÷2v—F‚F†R67&VVâÂ6Æ÷w2f÷"&GFW'’6fW"â¢ğ¢&—fFRgVâ&W7F'D6Æö6²‚’°¢6Æö6´¦ö#òæ6æ6VÂ‚¢–b†'V&&ÆUf–WrÓÒçVÆÂÇÂ†–FFVâ’&WGW&à¢6Æö6´¦ö"Ò66÷RæÆVæ6‚²v†–ÆR†—47F—fR’°¢fÂæ÷rÒ7—7FVÒæ7W'&VçEF–ÖTÖ–ÆÆ—2‚¢–b†ÖööBçF–6²†æ÷r’Ò÷6R’²÷6RÒÖööBç÷6S²÷6U7F'BÒÖööBç÷6U7F'D×3²WFFTÆ&VÂ‚’Ğ¢fÂ&VGV6VBÒ&VGV6VDÖ÷F–öâ‚¢fÂ6fW"ÒÓòæ—5÷vW%6fTÖöFRÓÒG'VP¢fÂæ–ÖFRÒg&ÖT6Æö6²ææ–ÖFW2‡6fW"Â&VGV6VB¢g&ÖRÒ–b‚æ–ÖFR’VÇ6RFÆ3òæÆ–÷WCòæg&ÖTB‡÷6RÂæ÷rÒ÷6U7F'B’ó¢÷6Ræg&ÖTB†æ÷rÒ÷6U7F'B¢fÂg2ÒFÆ3òæÆ–÷WCòæg2‡÷6R’ó¢÷6Ræg0¢fÂv—BÒg&ÖT6Æö6²æ–çFW'fÄ×2‡÷6RÂÓòæ—4–çFW&7F—fRÒfÇ6RÂ6fW"Â&VGV6VBÂg2’ó¢'&V°¢FVÆ’‡v—B¢Ğ¢Ğ¢Ğ ¢ò¢¢æ–ÖF÷"÷"G&ç6—F–öâ66ÆR‚%&VÖ÷fRæ–ÖF–öç2"’6÷VçG22&VGV6VBÖ÷F–öââ¢ğ¢&—fFRgVâ&VGV6VDÖ÷F–öâ‚“¢&ööÆVâ°¢fÂ7"Ò7G‚æ6öçFVçE&W6öÇfW ¢&WGW&â6WGF–æw2ävÆö&ÂævWDfÆöB†7"Â6WGF–æw2ävÆö&Âää”ÔDõ%ôEU$D”ôåõ44ÄRÂb’ÓÒbÇÀ¢6WGF–æw2ävÆö&ÂævWDfÆöB†7"Â6WGF–æw2ävÆö&ÂåE$å4•D”ôåôä”ÔD”ôåõ44ÄRÂb’ÓÒ`¢Ğ ¢&—fFRgVâöåF‚’°¢òò&&vRÖ–â„C"“¢F÷V6†–ær†W"7F÷2ç’&WÇ’&V–ær&VBÆ÷VBà¢7G‚æw&‚ç7VV6‚ç7F÷ÆÂ‚¢6–væÂ„fF%6–væÂåF÷V6†VB¢òòFöâF†R'V&&ÆRf—'7B&V6†W2F†RæVÂ2â÷WG6–FRF÷V6ƒ²FöâwB&V÷Vâv†B—B§W7B6Æ÷6VBà¢–b…7—7FVÒæ7W'&VçEF–ÖTÖ–ÆÆ—2‚’ÒÆ7D÷WG6–FT6Æ÷6T×2ÂC’&WGW&à¢–b‡æVÅf–WrÒçVÆÂ’6Æ÷6UæVÂ‚’VÇ6R÷VåæVÂ‚¢Ğ ¢ò¢¢6æ2FòF†RæV&W7BVFvRÂ¶VW2F†R'V&&ÆRöâ67&VVâÂæB6fW2v†W&R—B&W7G2â¢ğ¢&—fFRgVâ6WGFÆR‚’°¢fÂbÒ'V&&ÆUf–Wró¢&WGW&à¢fÂÒ'V&&ÆU&×2ó¢&WGW&à¢fÂ‡rÂ‚ÂF÷Â&÷GFöÒ’Ò67&VVâ‚¢fÂVFvRÒVFvTFö6²ç6æ‡ç‚²'V&&ÆU‚ò"Âr¢ç‚ÒVFvTFö6²æFö6¶VE‚†VFvRÂrÂ'V&&ÆU‚ÂÖ&v–å‚¢ç’ÒVFvTFö6²æ6Æ×’‡Bç’Â‚Â'V&&ÆU‚ÂF÷Â&÷GFöÒ¢'Vä6F6†–ær²vÒçWFFUf–WtÆ–÷WB‡bÂ’Ğ¢fÂbÒVFvTFö6²çFôg&7F–öâ‡ç’Â‚Â'V&&ÆU‚¢òò66÷S¢F†R6fR7W'f—fW2F†R6W'f–6R7F÷–ær&–v‡BgFW"G&rà¢7G‚æw&‚æ66÷RæÆVæ6‚²7G‚æw&‚ç6WGF–æw2ç6WDfF$Fö6²†VFvRææÖRÂb’Ğ¢Ğ ¢&—fFRgVâ÷VåæVÂ‚’°¢fÂæ6†÷"Ò'V&&ÆU&×2ó¢&WGW&à¢fÂ‡rÂ‚ÂòÂò’Ò67&VVâ‚¢fÂ6–FRÒƒ"¢FVç6—G’’ç&÷VæEFô–çB‚¢fÂ&÷fRÒæ6†÷"ç’ãÒ‚ò ¢fÂ&×2Ò÷fW&Æ•&×2†fö7W6&ÆRÒG'VR’æÇ’°¢v–GF‚Ò‡rÒ"¢6–FR’æ6öW&6TDÆV7B†'V&&ÆU‚¢†V–v‡BÒv–æF÷tÖævW"äÆ–÷WE&×2åu$ô4ôåDTå@¢òòF÷†Æc¢F†RæVÂw2F÷VFvR6—G2§W7B&VÆ÷rF†R'V&&ÆRà¢òò&÷GFöÒ†Æc¢w&f—G’$õEDôÒÖV7W&W2’Wg&öÒF†R67&VVâ&÷GFöÒÂ6ò‚Òæ6†÷"ç’—2F†P¢òòF—7Fæ6Rg&öÒF†R&÷GFöÒFòF†R'V&&ÆRw2F÷VFvS²F†RæVÂw2&÷GFöÒ6—G2§W7B&÷fR—Bà¢w&f—G’Ò†–b†&÷fR’w&f—G’åDõÇÂ–b†&÷fR’w&f—G’ä$õEDôÒVÇ6Rw&f—G’åDõ’÷"w&f—G’ä4TåDU%ô„õ$•¤ôåDÀ¢‚Ò ¢’Ò–b†&÷fR’‚Òæ6†÷"ç’²Ö&v–å‚VÇ6Ræ6†÷"ç’²'V&&ÆU‚²Ö&v–å€¢fÆw2ÒfÆw2÷"v–æF÷tÖævW"äÆ–÷WE&×2ädÄuõtDDõôõUE4”DUõDõT4€¢6ögD–çWDÖöFRÒv–æF÷tÖævW"äÆ–÷WE&×2å4ôeEô”åUEôD¥U5Eõ$U5¤P¢Ğ¢fÂÖ„GÒ„VFvTFö6²çæVÄÖ„†V–v‡B†‚’òFVç6—G’’æG ¢fÂ÷væW"Ò÷fW&Æ”Æ–fV7–6ÆT÷væW"‚¢fÂ6ö×÷6RÒ6ö×÷6Uf–Wr†7G‚’æÇ’°¢÷væW"æGF6…Fò‡F†—2¢6WD6öçFVçB°¢ÆGF–6TVFvUF†VÖR‡F†VÖTÖöFR’°¢&÷‚°¢fF%æVÂ€¢6ö×æ–öäæÖRÂ÷6RÂg&ÖRÂFÆ2ÂæVÂÂÖ„†V–v‡BÒÖ„GÀ¢öä–çWBÒ²bÓà¢æVÂÒæVÂæ6÷’†–çWBÒbçF¶R„Ô…ô”åUB’¢–b‡bæ—4æ÷D&Ææ²‚’’°¢òò&&vRÖ–â„C"“¢G—–æræWrVW7F–öâ7F÷2&VBÖÆ÷VBà¢–b†7G‚æw&‚ç7VV6‚ç7FFRçfÇVRæ'W7’’7G‚æw&‚ç7VV6‚ç7F÷ÆÂ‚¢6–væÂ„fF%6–væÂåG—–ær¢Ğ¢ÒÀ¢öä6²Ò£¦6²À¢öä6æ6VÂÒ²6´¦ö#òæ6æ6VÂ‚’ÒÀ¢öä6÷’Ò£¦6÷”ç7vW"À¢öå7V²Ò£§FövvÆU7VV6‚À¢öä÷VäÒ£¦÷VäÀ¢öä†–FRÒ²7G‚æw&‚æ66÷RæÆVæ6‚²7G‚æw&‚ç6WGF–æw2ç6WDfF$÷fW&Æ’†fÇ6R’ÒÒÀ¢öä6Æ÷6RÒ£¦6Æ÷6UæVÂÀ¢öäÖ7&òÒ²ÒÓâæVÂÒæVÂæ6÷’‡6VÆV7FVDÖ7&òÒÒÂ7FGW2ÒçVÆÂ’ÒÀ¢¢Ğ¢Ğ¢Ğ¢Ğ¢fÂg&ÖUf–WrÒæVÄg&ÖR†7G‚ÂöäF—6Ö—72Ò²÷WG6–FRÓà¢–b†÷WG6–FR’Æ7D÷WG6–FT6Æ÷6T×2Ò7—7FVÒæ7W'&VçEF–ÖTÖ–ÆÆ—2‚¢6Æ÷6UæVÂ‚¢Ò’æÇ’²÷væW"æGF6…Fò‡F†—2“²FEf–Wr†6ö×÷6R’Ğ¢–b‡'Vä6F6†–ær²vÒæFEf–Wr†g&ÖUf–WrÂ&×2’Òæ—4f–ÇW&R’²÷væW"æFW7G&÷’‚“²&WGW&âĞ¢÷væW"ç&W7VÖR‚¢æVÅf–WrÒg&ÖUf–Ws²æVÄ÷væW"Ò÷væW ¢Ğ ¢&—fFRgVâ6Æ÷6UæVÂ‚’°¢æVÅf–WsòæÆWB²bÓâ'Vä6F6†–ær²vÒç&VÖ÷fUf–Wt–ÖÖVF–FR‡b’ÒĞ¢æVÄ÷væW#òæFW7G&÷’‚¢æVÅf–WrÒçVÆÃ²æVÄ÷væW"ÒçVÆÀ¢òò6Æ÷6–ærF†RæVÂ7F÷2—G2ç7vW"&V–ær&VBÆ÷VB„C"“²7VV6‚7F'FVB–âF†R¶VW2vö–ærà¢7G‚æw&‚ç7VV6‚ç7F÷…7VV6„6öçG&öÆÆW"äõdU$Ä•ô”B¢òòf–æ—6†VBç7vW"—27FÆRöæ6RF†RæVÂ6Æ÷6W3²'Vææ–ær6²¶VW2vö–æræB6†÷w2öâ&V÷Vâà¢–b‚æVÂæ'W7’’²æVÂÒæVÂæ6÷’†ç7vW"ÒçVÆÂÂ7FGW2ÒçVÆÂ“²ç7vW%FW‡BÒçVÆÂĞ¢Ğ ¢ò¢ ¢¢6VæG2F‡&÷Vv‚F†R6ÖR6†BF‚2F†RæBF†Ræ÷F–f–6F–öâ&WÇ’‡6†&VB†—7F÷'’’à¢¢v—F‚V–6²ÖÖ7&ò6†—6VÆV7FVB‚3R’F†RW‡æFVB&ö×B×W7B72F†R&RÖF—7F6‚vFR„s¢¢f—'7C²†&B7F÷6†÷w2—G26öFR–âF†R7FGW2Æ–æRæBæ÷F†–ær—26VçBâG—VB6·2&Ræ÷BvFVBà¢¢ğ¢&—fFRgVâ6²‚’°¢fÂFW‡BÒæVÂæ–çWBçG&–Ò‚¢–b‡FW‡Bæ—4V×G’‚’ÇÂæVÂæ'W7’’&WGW&à¢fÂÖ7&òÒæVÂç6VÆV7FVDÖ7&ğ¢fÂ–ç7G'V7F–öã¢7G&–æsòÒ–b†Ö7&òÓÒçVÆÂ’çVÆÂVÇ6Rv†Vâ‡fÂvFRÒ÷fW&Æ”Ö7&÷2æW‡æB†Ö7&òÂFW‡B’’°¢—2vFU&W7VÇBä†&E7F÷Óâ°¢æVÂÒæVÂæ6÷’‡7FGW2Ò÷fW&Æ”Ö7&÷2æ&Æö6¶VE7FGW2†vFRæf–ÇW&R’Âç7vW"ÒçVÆÂ¢&WGW&à¢Ğ¢—2vFU&W7VÇBå72ÓâvFRçfÇVRæ–ç7G'V7F–öà¢Ğ¢òò&&vRÖ–â„C"“¢æWr6²6–ÆVæ6W2F†RÆ7Bç7vW"à¢7G‚æw&‚ç7VV6‚ç7F÷ÆÂ‚¢ç7vW%FW‡BÒçVÆÀ¢fÂVWVVBÒ7G‚æw&‚æ6†Bç7G&VÖ–ærçfÇVRÒçVÆÀ¢æVÂÒæVÂæ6÷’†'W7’ÒG'VRÂç7vW"ÒçVÆÂÂç7vW$—4W'&÷"ÒfÇ6RÂ7FGW2Ò–b‡VWVVB’%v—F–ærf÷"F†R&WÇ’Ç&VG’'Vææ–æ~(
b"VÇ6RçVÆÂ¢6–væÂ„fF%6–væÂä'W7’¢6´¦ö"Ò66÷RæÆVæ6‚°¢G'’°¢fÂ&WÇ’Ò7G‚æw&‚æ6†Bç6VæB‡FW‡BÂ7—7FVÔW‡G&Ò–ç7G'V7F–öâ¢òò¶VWF†RVW7F–öâæBÖ7&òöâf–ÇW&R6ò—B6â&R&WG&–VBv—F†÷WB&WG—–æs°¢òòöâ7V66W726ÆV"&÷F‚Â6òF†RæW‡B6²—2æ÷B6–ÆVçFÇ’vFVBv—F‚F†RöÆBÖ7&òà¢æVÂÒæVÂæ6÷’€¢'W7’ÒfÇ6RÂ7FGW2ÒçVÆÂÂç7vW"Ò&WÇ’ç&Wf–Wr„Ô…ôå5tU"’Âç7vW$—4W'&÷"Ò&WÇ’æ—4W'&÷"À¢–çWBÒ–b‡&WÇ’æ—4W'&÷"’æVÂæ–çWBVÇ6R""À¢6VÆV7FVDÖ7&òÒ–b‡&WÇ’æ—4W'&÷"’æVÂç6VÆV7FVDÖ7&òVÇ6RçVÆÂÀ¢¢òòöæÇ’&VÂ&WÇ’6â&R&VBÆ÷VC²âW'&÷"&÷r¶VW2æò7V¶&ÆRFW‡Bà¢ç7vW%FW‡BÒ–b‡&WÇ’æ—4W'&÷"’çVÆÂVÇ6R&WÇ’æ6öçFVç@¢òòöfbVæÆW72F†RW6W"GW&æVBöâWFò×7V²„C’à¢7G‚æw&‚ç7VV6‚æWFõ7V²…7VV6„6öçG&öÆÆW"äõdU$Ä•ô”BÂ&WÇ’¢òòF†R÷6R‡FÆ²÷"W'&÷"’6öÖW2g&öÒ6†E&W÷6—F÷'’æf–æ—6†VBf–F†R6W'f–6Rà¢Ò6F6‚†S¢6æ6VÆÆF–öäW†6WF–öâ’°¢æVÂÒæVÂæ6÷’†'W7’ÒfÇ6RÂ7FGW2Ò$6æ6VÆÆVBâ"Âç7vW"ÒçVÆÂ¢F‡&÷rP¢Ò6F6‚†S¢W†6WF–öâ’°¢æVÂÒæVÂæ6÷’†'W7’ÒfÇ6RÂ7FGW2ÒçVÆÂÂç7vW"Ò$6÷VÆBæ÷Bç7vW#¢G¶RæÖW76vRó¢Ræ¦f6Æ72ç6–×ÆTæÖWÒ"Âç7vW$—4W'&÷"ÒG'VR¢6–væÂ„fF%6–væÂå&WÆ–VB†f–ÆVBÒG'VR’¢Ğ¢Ğ¢Ğ ¢ò¢¢7V²õ7F÷–ÆÃ¢&VG2F†Rv†öÆRç7vW"†æ÷B§W7BF†R&Wf–Wr’Â÷"7F÷2—Bâ¢ğ¢&—fFRgVâFövvÆU7VV6‚‚’°¢–b‡æVÂæç7vW$—4W'&÷"’&WGW&à¢fÂÒç7vW%FW‡Bó¢&WGW&à¢7G‚æw&‚ç7VV6‚çFövvÆR…7VV6„6öçG&öÆÆW"äõdU$Ä•ô”BÂ¢Ğ ¢&—fFRgVâ6÷”ç7vW"‚’°¢fÂÒæVÂæç7vW"ó¢&WGW&à¢7G‚ævWE7—7FVÕ6W'f–6R„6Æ—&ö&DÖævW#£¦6Æ72æ¦f“òç6WE&–Ö'”6Æ—„6Æ—FFææWuÆ–åFW‡B†6ö×æ–öäæÖRÂ’¢6–væÂ„fF%6–væÂä¶WB¢Ğ ¢&—fFRgVâ÷Vä‚’°¢6Æ÷6UæVÂ‚¢fÂ’Ò–çFVçB†7G‚ÂÖ–ä7F—f—G“£¦6Æ72æ¦f’æFDfÆw2„–çFVçBädÄuô5D•d•E•ôäUuõD4²÷"–çFVçBädÄuô5D•d•E•õ4”ätÄUõDõ¢'Vä6F6†–ær²7G‚ç7F'D7F—f—G’†’’Ğ¢Ğ ¢&—fFRgVâ÷fW&Æ•&×2†fö7W6&ÆS¢&ööÆVâ’Òv–æF÷tÖævW"äÆ–÷WE&×2€¢v–æF÷tÖævW"äÆ–÷WE&×2åu$ô4ôåDTåBÀ¢v–æF÷tÖævW"äÆ–÷WE&×2åu$ô4ôåDTåBÀ¢v–æF÷tÖævW"äÆ–÷WE&×2åE•UôÄ”4D”ôåôõdU$Ä’À¢òòF÷V6†W2÷WG6–FRF†R'V&&ÆR÷æVÂvòFòF†RVæFW&æVF‚âF†R'V&&ÆRæWfW"F¶W2fö7W2À¢òò6òF†R¶W–&ö&B–âF†R&VÆ÷r7F—2W²F†RæVÂF¶W2fö7W2öæÇ’f÷"—G2FW‡Bf–VÆBà¢†–b†fö7W6&ÆR’VÇ6Rv–æF÷tÖævW"äÆ–÷WE&×2ädÄuôäõEôdô5U4$ÄR’÷ ¢v–æF÷tÖævW"äÆ–÷WE&×2ädÄuôäõEõDõT4…ôÔôDÂ÷ ¢v–æF÷tÖævW"äÆ–÷WE&×2ädÄuôÄ”õUEô”åõ45$TTâÀ¢—†VÄf÷&ÖBåE$å4ÅT4TåBÀ¢’æÇ’²w&f—G’Òw&f—G’åDõ÷"w&f—G’å5D%BĞ ¢&—fFRFF6Æ7267&VVâ‡fÂs¢–çBÂfÂƒ¢–çBÂfÂF÷¢–çBÂfÂ&÷GFöÓ¢–çB¢&—fFRf"Æ7E67&VVã¢67&VVãòÒçVÆÀ ¢&—fFRgVâ67&VVâ‚“¢67&VVâ°¢fÂÒÒvÒæ7W'&VçEv–æF÷tÖWG&–70¢fÂ–ç2ÒÒçv–æF÷t–ç6WG2ævWD–ç6WG4–væ÷&–æuf—6–&–Æ—G’…v–æF÷t–ç6WG2åG—Rç7—7FVÔ&'2‚’÷"v–æF÷t–ç6WG2åG—RæF—7Æ”7WF÷WB‚’¢&WGW&â67&VVâ†Òæ&÷VæG2çv–GF‚‚’ÂÒæ&÷VæG2æ†V–v‡B‚’Â–ç2çF÷Â–ç2æ&÷GFöÒ’æÇ6ò²Æ7E67&VVâÒ—BĞ¢Ğ ¢ò¢ ¢¢F†R'V&&ÆRw2&ö÷C¢öæR66W76–&ÆR'WGFöââ†æFÆW2F÷V6‚—G6VÆbv—F‚&r67&VVâ6ö÷&F–æFW26ğ¢¢F†Rv–æF÷rÖ÷f–ærVæFW"F†Rf–ævW"FöW2æ÷BfVVB&6²–çFòF†RG&rÂæB6òFg2G&r—0¢¢FV6–FVB'’F†R7—7FVÒF÷V6‚6Æ÷…´G&tvFUÒ’à¢¢ğ¢7W&W74Æ–çB‚%f–Wt6öç7G'V7F÷""¢&—fFR–ææW"6Æ72'V&&ÆTg&ÖR†3¢6öçFW‡B’¢g&ÖTÆ–÷WB†2’°¢&—fFRfÂvFRÒG&tvFR…f–Wt6öæf–wW&F–öâævWB†2’ç66ÆVEF÷V6…6Æ÷çFôfÆöB‚’¢&—fFRf"7F'E‚Ò ¢&—fFRf"7F'E’Ò ¢&—fFRf"Æöæu&W76VBÒfÇ6P¢&—fFRfÂÆöæu&W72Ò'Vææ&ÆR²Æöæu&W76VBÒG'VS²W&f÷&ÔÆöæt6Æ–6²‚’Ğ ¢–æ—B°¢—46Æ–6¶&ÆRÒG'VP¢—4Æöæt6Æ–6¶&ÆRÒG'VP¢—4fö7W6&ÆRÒG'VP¢–×÷'FçDf÷$66W76–&–Æ—G’Ò”Õõ%DåEôdõ%ô44U54”$”Ä•E•õ”U0¢Ğ ¢÷fW'&–FRgVâvWD66W76–&–Æ—G”6Æ74æÖR‚“¢6†%6WVVæ6RÒ'WGFöã£¦6Æ72æ¦fææÖP ¢7W&W74Æ–çB‚$6Æ–6¶&ÆUf–Wt66W76–&–Æ—G’"¢÷fW'&–FRgVâF—7F6…F÷V6„WfVçB†S¢Ö÷F–öäWfVçB“¢&ööÆVâ°¢fÂÒ'V&&ÆU&×2ó¢&WGW&âfÇ6P¢v†Vâ†Ræ7F–öäÖ6¶VB’°¢Ö÷F–öäWfVçBä5D”ôåôDõtâÓâ°¢vFRæF÷vâ†Rç&u‚ÂRç&u’¢7F'E‚Òçƒ²7F'E’Òç¢Æöæu&W76VBÒfÇ6P¢÷7DFVÆ–VB†Æöæu&W72Âf–Wt6öæf–wW&F–öâævWDÆöæu&W75F–ÖV÷WB‚’çFôÆöær‚’¢Ğ¢Ö÷F–öäWfVçBä5D”ôåôÔõdRÓâ–b†vFRæÖ÷fR†Rç&u‚ÂRç&u’’’°¢&VÖ÷fT6ÆÆ&6·2†Æöæu&W72¢ç‚Ò7F'E‚²vFRæöfg6WE‚†Rç&u‚¢ç’Ò7F'E’²vFRæöfg6WE’†Rç&u’¢'Vä6F6†–ær²vÒçWFFUf–WtÆ–÷WB‡F†—2Â’Ğ¢Ğ¢Ö÷F–öäWfVçBä5D”ôåõUÓâ°¢&VÖ÷fT6ÆÆ&6·2†Æöæu&W72¢v†Vâ°¢vFRæG&vv–ærÓâ6WGFÆR‚¢Æöæu&W76VBÓâW&f÷&Ô6Æ–6²‚¢Ğ¢Ğ¢Ö÷F–öäWfVçBä5D”ôåô4ä4TÂÓâ°¢&VÖ÷fT6ÆÆ&6·2†Æöæu&W72¢–b†vFRæG&vv–ær’6WGFÆR‚¢Ğ¢Ğ¢&WGW&âG'VP¢Ğ ¢÷fW'&–FRgVâW&f÷&Ô6Æ–6²‚“¢&ööÆVâ²7WW"çW&f÷&Ô6Æ–6²‚“²öåF‚“²&WGW&âG'VRĞ¢÷fW'&–FRgVâW&f÷&ÔÆöæt6Æ–6²‚“¢&ööÆVâ²7WW"çW&f÷&ÔÆöæt6Æ–6²‚“²÷Vä‚“²&WGW&âG'VRĞ¢Ğ ¢ò¢¢F†RæVÂw2&ö÷C¢&6²æBF÷V6‚÷WG6–FRF†RæVÂ&÷F‚6Æ÷6R—Bâ¢ğ¢7W&W74Æ–çB‚%f–Wt6öç7G'V7F÷""¢&—fFR6Æ72æVÄg&ÖR†3¢6öçFW‡BÂ&—fFRfÂöäF—6Ö—73¢†÷WG6–FS¢&ööÆVâ’ÓâVæ—B’¢g&ÖTÆ–÷WB†2’°¢÷fW'&–FRgVâF—7F6„¶W”WfVçB†WfVçC¢¶W”WfVçB“¢&ööÆVâ°¢–b†WfVçBæ¶W”6öFRÓÒ¶W”WfVçBä´U”4ôDUô$4²’°¢–b†WfVçBæ7F–öâÓÒ¶W”WfVçBä5D”ôåõU’öäF—6Ö—72†fÇ6R¢&WGW&âG'VP¢Ğ¢&WGW&â7WW"æF—7F6„¶W”WfVçB†WfVçB¢Ğ ¢÷fW'&–FRgVâF—7F6…F÷V6„WfVçB†S¢Ö÷F–öäWfVçB“¢&ööÆVâ°¢–b†Ræ7F–öäÖ6¶VBÓÒÖ÷F–öäWfVçBä5D”ôåôõUE4”DR’²öäF—6Ö—72‡G'VR“²&WGW&âG'VRĞ¢&WGW&â7WW"æF—7F6…F÷V6„WfVçB†R¢Ğ¢Ğ ¢6ö×æ–öâö&¦V7B°¢6öç7BfÂÔ…ô”åUBÒ%ó ¢6öç7BfÂÔ…ôå5tU"ÒóS  ¢ò¢¢6WGF–æw267&VVâv†W&RF†RW6W"w&çG2&G&r÷fW"÷F†W"2"f÷"F†—26¶vRâ¢ğ¢gVâW&Ö—76–öä–çFVçB†7Gƒ¢6öçFW‡B“¢–çFVçBĞ¢–çFVçB…6WGF–æw2ä5D”ôåôÔätUôõdU$Ä•õU$Ô•54”ôâÂæG&ö–BææWBåW&’ç'6R‚'6¶vS¢"²7G‚ç6¶vTæÖR’¢æFDfÆw2„–çFVçBädÄuô5D•d•E•ôäUuõD4² ¢ò¢¢66W76–&–Æ—G’6WGF–æw2Âv†W&RF†RW6W"GW&ç2öâF†R6ö×æ–öâw267&VVâwV&Bâ¢ğ¢gVâ66W76–&–Æ—G”–çFVçB‚“¢–çFVçBĞ¢–çFVçB…6WGF–æw2ä5D”ôåô44U54”$”Ä•E•õ4UED”äu2’æFDfÆw2„–çFVçBädÄuô5D•d•E•ôäUuõD4²¢Ğ§Ğ 
package com.mlbb.draftassist

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlin.concurrent.thread

private data class ReviewedHero(val side: String, val name: String)

class OverlayService : Service() {
    companion object {
        const val CHANNEL_ID = "draft_assist_overlay"
        const val NOTIF_ID = 42
        const val ACTION_STOP = "com.mlbb.draftassist.STOP"
        const val ACTION_CAPTURE = "com.mlbb.draftassist.CAPTURE"
        const val ACTION_CAPTURE_CANCELLED = "com.mlbb.draftassist.CAPTURE_CANCELLED"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
    }

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private val allies = mutableListOf<String>()
    private val enemies = mutableListOf<String>()
    private val banned = mutableListOf<String>()
    private val history = mutableListOf<Pair<Int, String>>()
    private var heroes: List<HeroInfo> = emptyList()
    private var draftVersion = 0
    private var applyScanDraft: ((List<ReviewedHero>) -> Unit)? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, buildNotification())
        }
        heroes = HeroCatalog.load(this)
        showOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfFully()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CAPTURE) {
            val resultData = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_RESULT_DATA)
            }
            if (resultData != null) {
                beginScreenScan(intent.getIntExtra(EXTRA_RESULT_CODE, 0), resultData)
            } else {
                showScanStatus("Screen capture grant was missing")
            }
        } else if (intent?.action == ACTION_CAPTURE_CANCELLED) {
            showScanStatus("Screen scan cancelled")
            overlayView?.let { setPanelExpanded(it, true) }
        }
        return START_STICKY
    }

    private fun showScanStatus(message: String) {
        overlayView?.findViewById<TextView>(R.id.scanStatus)?.text = message
    }

    private fun setPanelExpanded(view: View, expanded: Boolean) {
        view.findViewById<View>(R.id.expandedScroll).visibility = if (expanded) View.VISIBLE else View.GONE
        view.findViewById<Button>(R.id.btnTogglePanel).text = if (expanded) "Close" else "Open"
        if (!expanded) setOverlayFocusable(false)
    }

    private fun setOverlayFocusable(focusable: Boolean) {
        val view = overlayView ?: return
        val params = layoutParams ?: return
        if (!focusable) {
            val keyboard = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            keyboard.hideSoftInputFromWindow(view.windowToken, 0)
            view.findViewById<AutoCompleteTextView>(R.id.searchHero).clearFocus()
        }
        val nextFlags = if (focusable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (nextFlags != params.flags) {
            params.flags = nextFlags
            windowManager?.updateViewLayout(view, params)
        }
    }

    private fun beginScreenScan(resultCode: Int, resultData: Intent) {
        val view = overlayView ?: return
        setOverlayFocusable(false)
        showScanStatus("Scanning screen...")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIF_ID, buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        }
        view.visibility = View.INVISIBLE
        view.postDelayed({
            ScreenCapture.capture(this, resultCode, resultData) { jpeg, error ->
                view.visibility = View.VISIBLE
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                }
                if (jpeg == null) {
                    showScanStatus("Scan failed: ${error ?: "unknown error"}")
                    setPanelExpanded(view, true)
                    return@capture
                }
                showScanStatus("Identifying heroes...")
                thread {
                    try {
                        val result = ApiClient.detectDraft(Prefs.getApiBase(this), jpeg)
                        view.post { if (overlayView === view) showDetections(view, result) }
                    } catch (ex: Exception) {
                        view.post {
                            if (overlayView === view) {
                                showScanStatus("Detection failed: ${ex.message}")
                                setPanelExpanded(view, true)
                            }
                        }
                    }
                }
            }
        }, 400)
    }

    private fun showDetections(view: View, result: DraftScanResult) {
        setPanelExpanded(view, true)
        val detections = result.detections
        val container = view.findViewById<LinearLayout>(R.id.detectedCandidates)
        val scroll = view.findViewById<View>(R.id.detectionScroll)
        val confirm = view.findViewById<Button>(R.id.btnConfirmScan)
        val panelScroll = view.findViewById<ScrollView>(R.id.expandedScroll)
        val scanStatus = view.findViewById<TextView>(R.id.scanStatus)
        container.removeAllViews()
        confirm.visibility = View.GONE
        if (detections.isEmpty()) {
            scroll.visibility = View.GONE
            showScanStatus(
                "No draft portraits recognized in this frame. Scan during the Ban/Pick " +
                    "countdown after a hero locks, or enter a name manually. " +
                    "${result.supportedHeroes} heroes supported."
            )
            scrollToPanelView(panelScroll, scanStatus)
            return
        }
        scroll.visibility = View.VISIBLE
        confirm.visibility = View.VISIBLE
        val blueBans = detections.count { it.side == "ban" && it.team == "blue" }
        val redBans = detections.count { it.side == "ban" && it.team == "red" }
        val allyCount = detections.count { it.side == "ally" }
        val enemyCount = detections.count { it.side == "enemy" }
        val named = detections.mapNotNull { detection ->
            detection.hero.takeIf { it.isNotBlank() }?.let { hero ->
                val group = when (detection.side) {
                    "ban" -> "${detection.team} ban"
                    "ally" -> "blue ally"
                    else -> "red enemy"
                }
                "$group ${detection.slot}: $hero"
            }
        }
        showScanStatus(
            "Proposed names: " +
                (named.joinToString("; ").ifEmpty { "none yet; enter names in the rows below" }) +
                ". Review $blueBans blue bans, $redBans red bans, $allyCount ally picks, " +
                "$enemyCount enemy picks; then confirm."
        )
        val rows = mutableListOf<Triple<HeroDetection, CheckBox, AutoCompleteTextView>>()
        detections.forEach { detection ->
            val label = when (detection.side) {
                "ban" -> "${detection.team.replaceFirstChar { it.uppercase() }} ban ${detection.slot}"
                "ally" -> "Blue ally pick ${detection.slot}"
                else -> "Red enemy pick ${detection.slot}"
            }
            val check = CheckBox(this).apply {
                text = "$label: ${detection.hero.ifBlank { "unknown" }}" +
                    if (detection.reviewNeeded) " - check name" else ""
                setTextColor(Color.WHITE)
                isChecked = true
            }
            val editor = AutoCompleteTextView(this).apply {
                setAdapter(ArrayAdapter(
                    this@OverlayService,
                    android.R.layout.simple_dropdown_item_1line,
                    heroes.map { it.name }
                ))
                threshold = 1
                hint = "Enter hero name"
                setTextColor(Color.WHITE)
                setHintTextColor(Color.LTGRAY)
                isSingleLine = true
                setText(detection.hero, false)
                setOnClickListener {
                    setOverlayFocusable(true)
                    requestFocus()
                    showDropDown()
                }
            }
            container.addView(check)
            container.addView(editor)
            if (detection.reviewNeeded && detection.alternatives.isNotEmpty()) {
                container.addView(TextView(this).apply {
                    text = "Other matches: ${detection.alternatives.joinToString()}"
                    setTextColor(Color.LTGRAY)
                    textSize = 11f
                })
            }
            rows.add(Triple(detection, check, editor))
        }
        confirm.setOnClickListener {
            val selected = rows.filter { it.second.isChecked }
            val missing = selected.firstOrNull { it.third.text.toString().trim().isEmpty() }
            if (missing != null) {
                showScanStatus("Enter the hero in ${missing.first.team} ${missing.first.side} " +
                    "slot ${missing.first.slot}, or uncheck that slot.")
                return@setOnClickListener
            }
            applyScanDraft?.invoke(selected.map { ReviewedHero(it.first.side, it.third.text.toString().trim()) })
        }
        scrollToPanelView(panelScroll, scanStatus)
    }

    private fun scrollToPanelView(panelScroll: ScrollView, targetView: View) {
        panelScroll.post {
            val target = Rect()
            targetView.getDrawingRect(target)
            panelScroll.offsetDescendantRectToMyCoords(targetView, target)
            panelScroll.smoothScrollTo(0, target.top)
        }
    }

    override fun onDestroy() {
        removeOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun stopSelfFully() {
        removeOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Draft Assist Overlay",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, OverlayService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val launch = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(getString(R.string.overlay_notification_text))
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(launch)
            .addAction(0, "Stop", stopPending)
            .setOngoing(true)
            .build()
    }

    private fun showOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.overlay_panel, null)
        overlayView = view

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        params.x = 16
        params.y = 80
        layoutParams = params

        val search = view.findViewById<AutoCompleteTextView>(R.id.searchHero)
        val spinner = view.findViewById<Spinner>(R.id.slotSpinner)
        val firstPickSpinner = view.findViewById<Spinner>(R.id.firstPickSpinner)
        val draftState = view.findViewById<TextView>(R.id.draftState)
        val adviceOutput = view.findViewById<TextView>(R.id.adviceOutput)

        val slotAdapter = ArrayAdapter(
            this,
            R.layout.spinner_item,
            listOf("Ally pick", "Enemy pick", "Ban")
        )
        slotAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = slotAdapter
        firstPickSpinner.adapter = ArrayAdapter(
            this,
            R.layout.spinner_item,
            listOf("First pick: Blue (your team)", "First pick: Red (enemy)")
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

        val heroAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_dropdown_item_1line,
            mutableListOf<String>()
        )
        search.setAdapter(heroAdapter)
        search.setOnClickListener {
            setOverlayFocusable(true)
            search.requestFocus()
            search.post {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
                search.showDropDown()
            }
        }
        search.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) setOverlayFocusable(false)
        }

        fun refreshHeroSuggestions() {
            val taken = (allies + enemies + banned).toSet()
            heroAdapter.clear()
            heroAdapter.addAll(heroes.map { it.name }.filterNot { it in taken })
            heroAdapter.notifyDataSetChanged()
        }
        refreshHeroSuggestions()

        fun renderState() {
            draftState.text = "Ally: ${allies.joinToString().ifEmpty { "—" }}\n" +
                "Enemy: ${enemies.joinToString().ifEmpty { "—" }}\n" +
                "Banned: ${banned.joinToString().ifEmpty { "—" }}"
        }

        val adviceButton = view.findViewById<Button>(R.id.btnGetAdvice)
        var latestAdviceRequest = 0
        fun requestAdvice() {
            adviceOutput.text = "Requesting advice..."
            adviceButton.isEnabled = false
            val api = Prefs.getApiBase(this)
            val a = allies.toList()
            val e = enemies.toList()
            val b = banned.toList()
            val firstPickSide = if (firstPickSpinner.selectedItemPosition == 0) "blue" else "red"
            val requestVersion = draftVersion
            val requestId = ++latestAdviceRequest
            thread {
                val result = try {
                    ApiClient.draftAdvice(api, a, e, b, firstPickSide)
                } catch (ex: Exception) {
                    "Request failed: ${ex.message}"
                }
                view.post {
                    if (requestId == latestAdviceRequest) adviceButton.isEnabled = true
                    if (overlayView === view && requestId == latestAdviceRequest && requestVersion == draftVersion) {
                        adviceOutput.text = result
                        scrollToPanelView(view.findViewById(R.id.expandedScroll), adviceOutput)
                    }
                }
            }
        }

        applyScanDraft = scan@{ reviewed ->
            if (reviewed.isEmpty()) {
                showScanStatus("Select at least one scanned hero before requesting advice.")
                return@scan
            }
            val stagedAllies = allies.toMutableList()
            val stagedEnemies = enemies.toMutableList()
            val stagedBanned = banned.toMutableList()
            val additions = mutableListOf<Pair<Int, String>>()
            for (entry in reviewed) {
                val hero = heroes.firstOrNull { it.name.equals(entry.name, ignoreCase = true) }?.name
                if (hero == null) {
                    showScanStatus("${entry.name} is not in the hero catalog. Edit it or uncheck its slot.")
                    return@scan
                }
                val side = when (entry.side) {
                    "ally" -> 0
                    "enemy" -> 1
                    else -> 2
                }
                val target = when (side) {
                    0 -> stagedAllies
                    1 -> stagedEnemies
                    else -> stagedBanned
                }
                if (hero in target) continue
                if (hero in stagedAllies || hero in stagedEnemies || hero in stagedBanned) {
                    showScanStatus("$hero appears on two sides. Correct or uncheck one scan row.")
                    return@scan
                }
                if (target.size >= if (side == 2) 10 else 5) {
                    showScanStatus("Too many ${entry.side} heroes. Uncheck an incorrect row.")
                    return@scan
                }
                target.add(hero)
                additions.add(side to hero)
            }
            additions.forEach { (side, hero) ->
                when (side) {
                    0 -> allies.add(hero)
                    1 -> enemies.add(hero)
                    else -> banned.add(hero)
                }
                history.add(side to hero)
            }
            draftVersion++
            setOverlayFocusable(false)
            refreshHeroSuggestions()
            renderState()
            showScanStatus("Confirmed ${reviewed.size} scan rows. Updating advice...")
            view.findViewById<Button>(R.id.btnConfirmScan).visibility = View.GONE
            requestAdvice()
        }

        view.findViewById<Button>(R.id.btnAddHero).setOnClickListener {
            val q = search.text?.toString()?.trim().orEmpty()
            val match = heroes.firstOrNull { it.name.equals(q, ignoreCase = true) }?.name
            if (match == null) {
                Toast.makeText(this, "Select an exact hero from the suggestions", Toast.LENGTH_SHORT).show()
                search.performClick()
                return@setOnClickListener
            }
            if (match in allies || match in enemies || match in banned) {
                Toast.makeText(this, "$match is already in this draft", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val side = spinner.selectedItemPosition
            val target = when (side) {
                0 -> allies
                1 -> enemies
                else -> banned
            }
            val limit = if (side == 2) 10 else 5
            if (target.size >= limit) {
                Toast.makeText(this, "This slot is full", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            target.add(match)
            history.add(side to match)
            draftVersion++
            setOverlayFocusable(false)
            search.setText("", false)
            refreshHeroSuggestions()
            adviceOutput.text = "Draft changed. Tap Get Advice."
            renderState()
            requestAdvice()
        }

        view.findViewById<Button>(R.id.btnUndoPick).setOnClickListener {
            if (history.isEmpty()) return@setOnClickListener
            val (side, hero) = history.removeAt(history.lastIndex)
            when (side) {
                0 -> allies.remove(hero)
                1 -> enemies.remove(hero)
                else -> banned.remove(hero)
            }
            draftVersion++
            refreshHeroSuggestions()
            adviceOutput.text = "Draft changed. Tap Get Advice."
            renderState()
        }

        view.findViewById<Button>(R.id.btnClearDraft).setOnClickListener {
            allies.clear()
            enemies.clear()
            banned.clear()
            history.clear()
            draftVersion++
            search.setText("", false)
            refreshHeroSuggestions()
            adviceOutput.text = "Draft cleared."
            view.findViewById<Button>(R.id.btnConfirmScan).visibility = View.GONE
            view.findViewById<View>(R.id.detectionScroll).visibility = View.GONE
            renderState()
        }

        view.findViewById<Button>(R.id.btnScanScreen).setOnClickListener {
            setOverlayFocusable(false)
            showScanStatus("Waiting for screen capture permission...")
            startActivity(Intent(this, CaptureConsentActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            })
        }

        view.findViewById<Button>(R.id.btnTogglePanel).setOnClickListener {
            setPanelExpanded(view, view.findViewById<View>(R.id.expandedScroll).visibility != View.VISIBLE)
        }

        firstPickSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, selected: View?, position: Int, id: Long) {
                draftVersion++
                adviceOutput.text = "First pick side changed. Tap Get Advice."
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        adviceButton.setOnClickListener {
            val scanConfirm = view.findViewById<Button>(R.id.btnConfirmScan)
            if (scanConfirm.visibility == View.VISIBLE) scanConfirm.performClick() else requestAdvice()
        }

        view.findViewById<Button>(R.id.btnOverlayStop).setOnClickListener {
            stopSelfFully()
        }

        // Drag to move
        view.findViewById<TextView>(R.id.dragHandle).setOnTouchListener(object : View.OnTouchListener {
            private var lastX = 0
            private var lastY = 0
            private var initX = 0
            private var initY = 0
            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                val lp = layoutParams ?: return false
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        lastX = event.rawX.toInt()
                        lastY = event.rawY.toInt()
                        initX = lp.x
                        initY = lp.y
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        lp.x = initX + (event.rawX.toInt() - lastX)
                        lp.y = initY + (event.rawY.toInt() - lastY)
                        windowManager?.updateViewLayout(overlayView, lp)
                        return true
                    }
                }
                return false
            }
        })

        renderState()
        windowManager?.addView(view, params)
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        applyScanDraft = null
        try {
            windowManager?.removeView(view)
        } catch (_: Exception) {
        }
        overlayView = null
    }
}

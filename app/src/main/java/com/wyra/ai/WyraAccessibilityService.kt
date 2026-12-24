
package com.wyra.ai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

class WyraAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: WyraAccessibilityService? = null

        private const val TAG = "WYRA_ACCESS"
        private const val ACTION_ACCESSIBILITY_COMMAND =
            "com.wyra.ai.JARVIS_ACCESSIBILITY_COMMAND"

        private const val WHATSAPP_PACKAGE = "com.whatsapp"
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private const val INSTAGRAM_PACKAGE = "com.instagram.android"
        private const val PLAY_STORE_PACKAGE = "com.android.vending"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var commandReceiver: BroadcastReceiver? = null
    private var receiverRegistered = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        WyraActionExecutor.bindService(this)
        registerCommandReceiver()
        Log.d(TAG, "Accessibility connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        unregisterCommandReceiver()
        handler.removeCallbacksAndMessages(null)
        WyraActionExecutor.unbindService(this)
        if (instance == this) instance = null
        super.onDestroy()
    }

    private fun registerCommandReceiver() {
        if (receiverRegistered) return

        val filter = IntentFilter(ACTION_ACCESSIBILITY_COMMAND)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val cmd = intent?.getStringExtra("command")
                    ?.trim().orEmpty()

                if (cmd.isEmpty()) return

                val normalized = when {
                    cmd.startsWith("search:", true) ->
                        "search " + cmd.substringAfter(":").trim()

                    cmd.startsWith("type:", true) ->
                        "type " + cmd.substringAfter(":").trim()

                    else -> cmd
                }

                performVoiceCommand(normalized)
            }
        }

        commandReceiver = receiver

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(receiver, filter)
            }
            receiverRegistered = true
        } catch (e: Exception) {
            Log.e(TAG, "Receiver registration failed", e)
            commandReceiver = null
            receiverRegistered = false
        }
    }

    private fun unregisterCommandReceiver() {
        if (!receiverRegistered) return

        try {
            commandReceiver?.let { unregisterReceiver(it) }
        } catch (_: Exception) {
        }

        commandReceiver = null
        receiverRegistered = false
    }

    fun getVisibleScreenText(): String {
        val root = rootInActiveWindow ?: return ""
        val collected = mutableListOf<String>()
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null || collected.size >= 45) return
            if (node.isVisibleToUser) {
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val value = if (text.isNotBlank()) text else desc
                if (value.length >= 2 && value !in collected) collected.add(value.take(140))
            }
            for (i in 0 until node.childCount) visit(node.getChild(i))
        }
        visit(root)
        return collected.joinToString(". ").take(1100)
    }

    fun getActivePackageName(): String {
        return rootInActiveWindow?.packageName?.toString().orEmpty()
    }

    fun launchPackage(packageName: String): Boolean {
        val launchIntent =
            packageManager.getLaunchIntentForPackage(packageName)
                ?: return false

        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )

        return try {
            startActivity(launchIntent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "App launch failed", e)
            false
        }
    }

    fun openChromeNewTab(): Boolean {
        val root = rootInActiveWindow ?: return false

        for (label in listOf("New tab", "Add tab", "Open a new tab")) {
            if (clickByText(label)) return true
        }

        val menuNode =
            findNode(root, "More options", true)
                ?: findNode(root, "Tab switcher", true)

        if (menuNode != null && clickNode(menuNode)) {
            handler.postDelayed({
                clickByText("New tab")
            }, 500L)
            return true
        }

        return false
    }

    /** Clears tasks from Android's Recents screen using the visible system UI.
     * Android does not allow apps to force-stop other apps; this only dismisses cards.
     */
    fun clearRecentApps(): Boolean {
        val opened = performGlobalAction(GLOBAL_ACTION_RECENTS)
        if (!opened) return false
        handler.postDelayed({
            val labels = listOf("Clear all", "Close all", "Clear all apps", "Close all apps")
            for (label in labels) {
                if (clickByText(label)) break
            }
        }, 650L)
        return true
    }

    /** Uses Chrome's visible tab UI; no hidden browser data is accessed. */
    fun closeChromeTab(closeAll: Boolean): Boolean {
        val activePackage = rootInActiveWindow?.packageName?.toString().orEmpty()
        if (activePackage != "com.android.chrome") return false

        val switcherOpened = listOf("Tab switcher", "Switch tabs", "Tabs")
            .any { clickByText(it) }
        if (!switcherOpened) return false

        handler.postDelayed({
            if (closeAll) {
                val menuOpened = clickByText("More options") || clickByText("More")
                if (menuOpened) {
                    handler.postDelayed({
                        if (!clickByText("Close all tabs")) {
                            Log.w(TAG, "Chrome did not expose Close all tabs")
                        }
                    }, 350L)
                } else {
                    Log.w(TAG, "Chrome tab menu was not available")
                }
            } else if (!clickByText("Close tab")) {
                Log.w(TAG, "Chrome did not expose a Close tab control")
            }
        }, 450L)
        return true
    }

    // Voice actions must target exactly one visible accessibility label.
    fun tapUniqueVisibleLabel(label: String): String {
        val wanted = label.trim()
        if (wanted.length !in 1..80) return "invalid"
        val root = rootInActiveWindow ?: return "unavailable"
        val pkg = root.packageName?.toString().orEmpty().lowercase()
        if (pkg.isBlank() || pkg.contains("systemui") || pkg.contains("permissioncontroller") ||
            pkg.contains("packageinstaller") || pkg.contains("settings") ||
            pkg.contains("bank") || pkg.contains("payment") || pkg.contains("phonepe") ||
            pkg.contains("gpay")) return "blocked"
        val normalized = wanted.lowercase()
        val sensitive = Regex("""\b(send|pay|buy|purchase|delete|erase|uninstall|allow|confirm|transfer|order|subscribe|password|pin|otp|lock|emergency|call)\b""")
        if (sensitive.containsMatchIn(normalized)) return "blocked"
        val matches = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || matches.size > 1) return
            if (node.isVisibleToUser && node.isEnabled &&
                (node.text?.toString()?.trim()?.equals(wanted, true) == true ||
                 node.contentDescription?.toString()?.trim()?.equals(wanted, true) == true)) {
                matches.add(node)
            }
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }
        visit(root, 0)
        if (matches.size != 1) return if (matches.isEmpty()) "not_found" else "ambiguous"
        return if (clickNode(matches.single())) "clicked" else "failed"
    }

    fun hasVisibleSearchQuery(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        var found = false
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || found) return
            val id = node.viewIdResourceName.orEmpty()
            val desc = node.contentDescription?.toString().orEmpty().trim()
            val text = node.text?.toString().orEmpty().trim()
            if (node.isVisibleToUser && id.contains("search", true) &&
                (text.equals(query, true) || desc.equals(query, true) ||
                 desc.equals("Search: $query", true))) found = true
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }
        visit(root, 0)
        return found
    }

    fun hasVisibleYouTubePlayer(): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != YOUTUBE_PACKAGE) return false
        var found = false
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || found) return
            val id = node.viewIdResourceName.orEmpty()
            if (node.isVisibleToUser && (id.endsWith("/player_view") ||
                id.endsWith("/watch_player") || id.endsWith("/player_fragment") ||
                id.endsWith("/fullscreen_player"))) found = true
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }
        visit(root, 0)
        return found
    }

    private fun findNode(
        node: AccessibilityNodeInfo?,
        target: String,
        partial: Boolean = false
    ): AccessibilityNodeInfo? {
        if (node == null) return null

        val wanted = target.trim().lowercase()
        val nodeText = node.text?.toString()?.trim()?.lowercase().orEmpty()
        val description =
            node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()

        val matches = if (partial) {
            nodeText.contains(wanted) || description.contains(wanted)
        } else {
            nodeText == wanted || description == wanted
        }

        if (wanted.isNotEmpty() && matches) return node

        for (i in 0 until node.childCount) {
            val result = findNode(node.getChild(i), target, partial)
            if (result != null) return result
        }

        return null
    }

    private fun clickNode(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false

        if (node.isClickable && node.isEnabled) {
            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
        }

        return clickNode(node.parent)
    }

    fun clickByText(target: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val cleanTarget = target.trim()

        if (cleanTarget.isEmpty()) return false

        val exact = findNode(root, cleanTarget, false)
        if (exact != null && clickNode(exact)) return true

        val partial = findNode(root, cleanTarget, true)
        if (partial != null && clickNode(partial)) return true

        Log.w(TAG, "Text not found: $cleanTarget")
        return false
    }

    private fun findEditableNode(
        node: AccessibilityNodeInfo?
    ): AccessibilityNodeInfo? {
        if (node == null) return null

        val className = node.className?.toString().orEmpty()

        if (
            node.isEditable &&
            node.isEnabled &&
            node.isVisibleToUser
        ) {
            return node
        }

        if (
            className.contains("EditText", true) &&
            node.isEnabled &&
            node.isVisibleToUser
        ) {
            return node
        }

        for (i in 0 until node.childCount) {
            val found = findEditableNode(node.getChild(i))
            if (found != null) return found
        }

        return null
    }

    fun typeIntoWhatsAppMessageBox(message: String): Boolean {
        val cleanMessage = message.trim()
        if (cleanMessage.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg != WHATSAPP_PACKAGE && pkg != "com.whatsapp.w4b") return false

        fun findComposer(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val id = node.viewIdResourceName?.lowercase().orEmpty()
            val isComposer = id.endsWith(":id/entry") ||
                id.contains("message_entry") || id.contains("chat_input")
            if (isComposer && node.isEditable && node.isEnabled && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) {
                val found = findComposer(node.getChild(i))
                if (found != null) return found
            }
            return null
        }

        val composer = findComposer(root)
            ?: root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf {
                it.isEditable && it.isEnabled && it.isVisibleToUser
            }
            ?: return false
        val existing = composer.text?.toString()?.trimEnd().orEmpty()
        val combined = if (existing.isBlank()) cleanMessage else "$existing $cleanMessage"
        return setText(composer, combined)
    }

    fun typeTextInFocusedOrAnyBox(message: String): Boolean {
        val cleanMessage = message.trim()
        if (cleanMessage.isEmpty()) return false

        val root = rootInActiveWindow ?: return false

        val editNode =
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: findEditableNode(root)
                ?: return false

        return setText(editNode, cleanMessage)
    }

    private fun setText(
        node: AccessibilityNodeInfo,
        value: String
    ): Boolean {
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)

            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    value
                )
            }

            node.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                args
            )
        } catch (e: Exception) {
            Log.e(TAG, "Text entry failed", e)
            false
        }
    }

    private fun findSearchButtonNode(
        node: AccessibilityNodeInfo?
    ): AccessibilityNodeInfo? {
        if (node == null) return null

        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        val text = node.text?.toString()?.lowercase().orEmpty()
        val id = node.viewIdResourceName?.lowercase().orEmpty()

        val searchMatch =
            desc.contains("search") ||
                text.contains("search") ||
                id.contains("search") ||
                id.contains("url_bar") ||
                desc.contains("శోధించ")

        if (
            searchMatch &&
            node.isEnabled &&
            (node.isClickable || node.isEditable)
        ) {
            return node
        }

        for (i in 0 until node.childCount) {
            val found = findSearchButtonNode(node.getChild(i))
            if (found != null) return found
        }

        return null
    }

    private var searchGeneration = 0
    fun cancelPendingSearch() { searchGeneration++ }

    fun searchInActiveApp(query: String): Boolean {
        val generation = ++searchGeneration
        val expectedPackage = getActivePackageName()
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return false

        val root = rootInActiveWindow ?: return false
        val activePackage = root.packageName?.toString().orEmpty()

        Log.d(TAG, "Search requested: $cleanQuery in $activePackage")

        val editNode = findEditableNode(root)

        if (editNode != null) {
            return setTextAndSubmit(editNode, cleanQuery, generation, expectedPackage)
        }

        val searchButton = findSearchButtonNode(root) ?: return false

        if (!clickNode(searchButton)) return false

        handler.postDelayed({
            if (generation != searchGeneration || getActivePackageName() != expectedPackage) return@postDelayed
            val updatedRoot = rootInActiveWindow ?: return@postDelayed
            val targetEdit = findEditableNode(updatedRoot)
                ?: return@postDelayed

            val success = setTextAndSubmit(targetEdit, cleanQuery, generation, expectedPackage)
            Log.d(TAG, "Delayed search text entry: $success")
        }, 800L)

        return true
    }

    private fun setTextAndSubmit(
        node: AccessibilityNodeInfo,
        query: String,
        generation: Int,
        expectedPackage: String
    ): Boolean {
        return try {
            if (!node.isEnabled) return false

            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)

            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    query
                )
            }

            val setOk = node.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                args
            )

            if (!setOk) return false

            handler.postDelayed({
                try {
                    if (generation != searchGeneration || getActivePackageName() != expectedPackage) return@postDelayed
                    val currentRoot = rootInActiveWindow
                        ?: return@postDelayed

                    val currentEdit =
                        currentRoot.findFocus(
                            AccessibilityNodeInfo.FOCUS_INPUT
                        ) ?: findEditableNode(currentRoot)
                            ?: return@postDelayed

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        currentEdit.performAction(
                            AccessibilityNodeInfo.AccessibilityAction
                                .ACTION_IME_ENTER.id
                        )
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Search submit failed", e)
                }
            }, 400L)

            true
        } catch (e: Exception) {
            Log.e(TAG, "Search failed", e)
            false
        }
    }

    private data class ResultCandidate(
        val node: AccessibilityNodeInfo,
        val top: Int,
        val left: Int,
        val text: String
    )

    private fun collectResultCandidates(
        node: AccessibilityNodeInfo?,
        out: MutableList<ResultCandidate>
    ) {
        if (node == null) return

        val bounds = Rect()
        node.getBoundsInScreen(bounds)

        val id = node.viewIdResourceName?.lowercase().orEmpty()
        val text = node.text?.toString()?.trim().orEmpty()
        val description =
            node.contentDescription?.toString()?.trim().orEmpty()

        val adNode =
            id.contains("ad_") ||
                id.contains("promo") ||
                id.contains("sponsored") ||
                text.contains("sponsored", true) ||
                description.contains("sponsored", true)

        val hasUsefulContent =
            text.length >= 3 || description.length >= 3

        if (
            !adNode &&
            node.isVisibleToUser &&
            node.isEnabled &&
            node.isClickable &&
            bounds.width() > 60 &&
            bounds.height() > 35 &&
            bounds.top >= 0 &&
            hasUsefulContent
        ) {
            out.add(
                ResultCandidate(
                    node = node,
                    top = bounds.top,
                    left = bounds.left,
                    text = if (text.isNotEmpty()) text else description
                )
            )
        }

        for (i in 0 until node.childCount) {
            collectResultCandidates(node.getChild(i), out)
        }
    }

    // Only accept an explicitly exposed web link, never a generic clickable Chrome control.
    fun clickFirstChromeWebResult(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != "com.android.chrome") return false
        val visible = getVisibleScreenText().lowercase()
        if (!visible.contains(query.lowercase()) ||
            !(visible.contains("google") || visible.contains("search results"))) return false
        val links = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo?, inWeb: Boolean) {
            if (node == null) return
            val web = inWeb || node.className?.toString()?.contains("WebView", true) == true
            val role = node.extras.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString().orEmpty()
            val text = listOf(node.text, node.contentDescription).joinToString(" ").trim()
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            if (web && node.isVisibleToUser && node.isClickable &&
                role.contains("link", true) && text.isNotBlank() &&
                !text.contains("sponsored", true) && !text.contains("google", true) &&
                !text.contains("images", true) && !text.contains("videos", true) &&
                bounds.top > 0 && bounds.height() > 0) links.add(node)
            for (i in 0 until node.childCount) visit(node.getChild(i), web)
        }
        visit(root, false)
        val first = links.minByOrNull { Rect().also { b -> it.getBoundsInScreen(b) }.top } ?: return false
        return clickNode(first)
    }

    private var selectedYouTubeTitle: String? = null

    fun hasSelectedYouTubeTitle(): Boolean {
        val title = selectedYouTubeTitle ?: return false
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != YOUTUBE_PACKAGE || !hasVisibleYouTubePlayer()) return false
        var found = false
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || found) return
            val id = node.viewIdResourceName.orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (node.isVisibleToUser && (id.contains("title", true) || id.contains("watch", true)) &&
                (text.equals(title, true) || desc.equals(title, true))) found = true
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }
        visit(root, 0)
        return found
    }

    // YouTube only: use visible video-title nodes, not arbitrary clickable controls.
    fun openVerifiedYouTubeResult(index: Int, query: String): Boolean {
        if (index !in 1..10) return false
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != YOUTUBE_PACKAGE || query.isBlank()) return false
        // Require the requested query to be exposed by the search toolbar.
        var queryVisible = false
        fun inspectSearch(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val id = node.viewIdResourceName.orEmpty()
            val text = node.text?.toString().orEmpty().trim()
            val desc = node.contentDescription?.toString().orEmpty().trim()
            if (node.isVisibleToUser && (id.contains("search", true) ||
                desc.contains("search", true)) &&
                (text.equals(query.trim(), true) || desc.equals(query.trim(), true) ||
                desc.equals("Search: ${query.trim()}", true))) queryVisible = true
            for (i in 0 until node.childCount) inspectSearch(node.getChild(i))
        }
        inspectSearch(root)
        if (!queryVisible) return false
        val titles = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val id = node.viewIdResourceName.orEmpty()
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            if (node.isVisibleToUser && node.isEnabled &&
                id.contains("video_title", true) &&
                !node.text.isNullOrBlank() && bounds.height() > 0) {
                titles.add(bounds.top to node)
            }
            for (i in 0 until node.childCount) visit(node.getChild(i))
        }
        visit(root)
        val title = titles.distinctBy { it.first }.sortedBy { it.first }
            .getOrNull(index - 1)?.second ?: return false
        selectedYouTubeTitle = null
        val expected = title.text?.toString()?.trim().orEmpty()
        if (expected.isBlank() || !clickNode(title)) return false
        selectedYouTubeTitle = expected
        return true
    }

    fun clickNthResult(indexOneBased: Int): Boolean {
        if (indexOneBased <= 0) return false

        val root = rootInActiveWindow ?: return false
        val activePackage = root.packageName?.toString().orEmpty()

        if (
            activePackage == YOUTUBE_PACKAGE &&
            indexOneBased == 1
        ) {
            if (clickFirstYouTubeResult()) return true
        }

        val candidates = mutableListOf<ResultCandidate>()
        collectResultCandidates(root, candidates)

        val sorted = candidates.sortedWith(
            compareBy<ResultCandidate> { it.top }
                .thenBy { it.left }
        )

        if (indexOneBased > sorted.size) {
            Log.w(TAG, "Result $indexOneBased not found")
            return false
        }

        val candidate = sorted[indexOneBased - 1]

        Log.d(
            TAG,
            "Opening result $indexOneBased: ${candidate.text}"
        )

        return clickNode(candidate.node)
    }

    private fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply {
            moveTo(x, y)
        }

        val gesture = GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(path, 0, 80)
            )
            .build()

        return try {
            dispatchGesture(gesture, null, handler)
        } catch (e: Exception) {
            Log.e(TAG, "Tap failed", e)
            false
        }
    }

    fun openWhatsAppChat(contactName: String): Boolean {
        val root = rootInActiveWindow ?: return false

        if (root.packageName?.toString() != WHATSAPP_PACKAGE) {
            return false
        }

        return clickByText(contactName)
    }

    fun typeWhatsAppMessage(message: String): Boolean {
        return typeIntoWhatsAppMessageBox(message)
    }

    fun clickFirstYouTubeResult(): Boolean {
        val root = rootInActiveWindow ?: return false

        if (root.packageName?.toString() != YOUTUBE_PACKAGE) {
            return false
        }

        val titleNode = findYouTubeTitleNode(root)

        if (titleNode != null && clickNode(titleNode)) {
            Log.d(TAG, "YouTube first result clicked")
            return true
        }

        val candidates = mutableListOf<ResultCandidate>()
        collectResultCandidates(root, candidates)

        val first = candidates
            .sortedBy { it.top }
            .firstOrNull()

        if (first != null) {
            val clicked = clickNode(first.node)
            Log.d(TAG, "YouTube fallback click: $clicked")
            return clicked
        }

        return false
    }

    private fun findYouTubeTitleNode(
        node: AccessibilityNodeInfo?
    ): AccessibilityNodeInfo? {
        if (node == null) return null

        val viewId = node.viewIdResourceName.orEmpty()
        val text = node.text?.toString().orEmpty()

        if (
            viewId.contains("video_title", true) &&
            text.isNotBlank() &&
            node.isVisibleToUser
        ) {
            return node
        }

        for (i in 0 until node.childCount) {
            val result = findYouTubeTitleNode(node.getChild(i))
            if (result != null) return result
        }

        return null
    }

    fun performVoiceCommand(command: String): Boolean {
        val original = command.trim()
        val text = HindiCommandTranslator.normalize(original).lowercase()

        if (text.isEmpty()) return false

        Log.d(TAG, "Voice command: $text")

        // Recents: dismiss visible task cards only; Android does not permit force-stopping apps here.
        if (text.contains("clear recent apps") || text.contains("clear all recent apps") ||
            text.contains("recent apps clear") || text.contains("close all recent apps")) {
            return clearRecentApps()
        }

        // Chrome tab management. The user must issue the close command explicitly.
        if (text.contains("close all chrome tabs") || text.contains("close all tabs")) {
            return closeChromeTab(closeAll = true)
        }
        if (text == "close tab" || text.contains("close current tab")) {
            return closeChromeTab(closeAll = false)
        }

        // Browser new tab
        if (
            text.contains("new tab") ||
            text == "open tab"
        ) {
            return openChromeNewTab()
        }

        // Back
        if (
            text == "back" ||
            text.contains("go back") ||
            text.contains("venakki vellu") ||
            text.contains("back ki vellu")
        ) {
            return performGlobalAction(GLOBAL_ACTION_BACK)
        }

        // Home
        if (
            text == "home" ||
            text.contains("go home") ||
            text.contains("home ki vellu")
        ) {
            return performGlobalAction(GLOBAL_ACTION_HOME)
        }

        // Recent apps
        if (
            text.contains("recent apps") ||
            text.contains("recent open cheyyi")
        ) {
            return performGlobalAction(GLOBAL_ACTION_RECENTS)
        }

        // Direct typing
        if (text.startsWith("type ")) {
            val message = original.substringAfter(" ", "").trim()
            return typeTextInFocusedOrAnyBox(message)
        }

        // Search
        val searchMatch = Regex(
            """(?i)(?:^|\s)search\s+(.+)$"""
        ).find(original)

        if (searchMatch != null) {
            val query = searchMatch.groupValues[1].trim()
            if (query.isNotEmpty()) {
                return searchInActiveApp(query)
            }
        }

        // First / second / third result
        if (
            text == "1" ||
            text == "one" ||
            text == "first" ||
            text.contains("first result") ||
            text.contains("first link") ||
            text.contains("first video") ||
            text == "play first" ||
            text == "open first" ||
            text.contains("modati result")
        ) {
            return clickNthResult(1)
        }

        if (
            text == "2" ||
            text == "two" ||
            text == "second" ||
            text.contains("second result") ||
            text.contains("second link") ||
            text == "play second"
        ) {
            return clickNthResult(2)
        }

        if (
            text == "3" ||
            text == "three" ||
            text == "third" ||
            text.contains("third result") ||
            text.contains("third link") ||
            text == "play third"
        ) {
            return clickNthResult(3)
        }

        // Instagram next reel
        if (
            text.contains("next reel") ||
            text.contains("next real") ||
            text.contains("next rail") ||
            text.contains("nxt reel") ||
            text.contains("nxt rail") ||
            text.contains("reel down") ||
            text.contains("next instagram reel")
        ) {
            return swipeVertical(0.80f, 0.20f)
        }

        // Instagram previous reel
        if (
            text.contains("previous reel") ||
            text.contains("prev reel") ||
            text.contains("reel up")
        ) {
            return swipeVertical(0.25f, 0.80f)
        }

        // Scroll down
        if (
            text.contains("scroll down") ||
            text.contains("kindaki scroll") ||
            text.contains("scroll forward")
        ) {
            return scrollActiveWindow() ||
                swipeVertical(0.80f, 0.20f)
        }

        // Scroll up
        if (
            text.contains("scroll up") ||
            text.contains("paiki scroll") ||
            text.contains("scroll backward")
        ) {
            return scrollBackward() ||
                swipeVertical(0.25f, 0.80f)
        }

        // Only explicit screen interaction commands reach text clicking.
        val isClickCommand =
            text.startsWith("open ") ||
                text.startsWith("go to ") ||
                text.startsWith("select ") ||
                text.startsWith("tap ") ||
                text.startsWith("click ") ||
                text.startsWith("press ") ||
                text.startsWith("choose ") ||
                text.startsWith("show me ") ||
                text.contains("nokku") ||
                text.contains("click cheyyi") ||
                text.contains("tap cheyyi") ||
                text.contains("press cheyyi")

        if (!isClickCommand) {
            Log.d(TAG, "Not an accessibility click command: $text")
            return false
        }

        var target = original

        val prefixes = listOf(
            "hey wyra ",
            "hello wyra ",
            "wyra ",
            "please ",
            "open ",
            "go to ",
            "select ",
            "tap ",
            "click ",
            "press ",
            "choose ",
            "show me "
        )

        for (prefix in prefixes) {
            if (target.startsWith(prefix, true)) {
                target = target.substring(prefix.length).trim()
                break
            }
        }

        val suffixes = listOf(
            " open cheyyi",
            " open chey",
            " tap cheyyi",
            " click cheyyi",
            " press cheyyi",
            " nokku",
            " cheyyi",
            " chey"
        )

        for (suffix in suffixes) {
            if (target.endsWith(suffix, true)) {
                target = target.dropLast(suffix.length).trim()
                break
            }
        }

        if (target.isEmpty()) return false

        // First try the complete requested label.
        if (clickByText(target)) return true

        Log.w(TAG, "Requested screen element not found: $target")
        return false
    }

    fun scrollActiveWindow(): Boolean {
        val root = rootInActiveWindow ?: return false
        return scrollNode(root, true)
    }

    fun scrollBackward(): Boolean {
        val root = rootInActiveWindow ?: return false
        return scrollNode(root, false)
    }

    private fun scrollNode(
        node: AccessibilityNodeInfo?,
        forward: Boolean
    ): Boolean {
        if (node == null) return false

        if (node.isScrollable) {
            val action = if (forward) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }

            if (node.performAction(action)) return true
        }

        for (i in 0 until node.childCount) {
            if (scrollNode(node.getChild(i), forward)) return true
        }

        return false
    }

    private fun swipeVertical(
        startFraction: Float,
        endFraction: Float
    ): Boolean {
        val metrics = resources.displayMetrics

        val centerX = metrics.widthPixels * 0.5f
        val startY = metrics.heightPixels * startFraction
        val endY = metrics.heightPixels * endFraction

        val path = Path().apply {
            moveTo(centerX, startY)
            lineTo(centerX, endY)
        }

        val gesture = GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(path, 0, 380)
            )
            .build()

        return try {
            dispatchGesture(gesture, null, handler)
        } catch (e: Exception) {
            Log.e(TAG, "Swipe failed", e)
            false
        }
    }

    fun performSwipe(direction: String): Boolean {
        return when (direction.trim().uppercase(Locale.ROOT)) {
            "UP" -> swipeVertical(0.80f, 0.20f)
            "DOWN" -> swipeVertical(0.20f, 0.80f)
            "LEFT" -> swipeHorizontal(0.80f, 0.20f)
            "RIGHT" -> swipeHorizontal(0.20f, 0.80f)
            else -> false
        }
    }

    private fun swipeHorizontal(startFraction: Float, endFraction: Float): Boolean {
        val metrics = resources.displayMetrics
        val centerY = metrics.heightPixels * 0.5f
        val startX = metrics.widthPixels * startFraction
        val endX = metrics.widthPixels * endFraction
        val path = Path().apply {
            moveTo(startX, centerY)
            lineTo(endX, centerY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 380))
            .build()
        return try {
            dispatchGesture(gesture, null, handler)
        } catch (e: Exception) {
            Log.e(TAG, "Horizontal swipe failed", e)
            false
        }
    }

    fun nextInstagramReel(): Boolean {
        return swipeVertical(0.80f, 0.20f)
    }

    fun clickWhatsAppSend(): Boolean {
        val root = rootInActiveWindow ?: return false

        if (root.packageName?.toString() != WHATSAPP_PACKAGE) {
            return false
        }

        val labels = listOf(
            "Send",
            "Send message",
            "సెండ్"
        )

        for (label in labels) {
            val node = findNode(root, label)
            if (node != null && clickNode(node)) {
                Log.d(TAG, "WhatsApp send clicked")
                return true
            }
        }

        return false
    }
}

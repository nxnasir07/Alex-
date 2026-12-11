package com.example.automation

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AutomationPhase {
    IDLE,
    OPENING_APP,
    OPENING_MESSAGES,
    SEARCHING_RECIPIENT,
    SELECTING_CHAT,
    TYPING_MESSAGE,
    COMPLETED,
    PAUSED_FOR_CONFIRM,
    TIMED_OUT
}

data class PendingMessagingTask(
    val targetPackage: String,
    val recipient: String,
    val message: String,
    val autoSend: Boolean,
    val createdAtMs: Long = System.currentTimeMillis(),
    val phase: AutomationPhase = AutomationPhase.OPENING_APP
) {
    fun isExpired(): Boolean = System.currentTimeMillis() - createdAtMs > 30_000L
}

data class AutomationLiveStatus(
    val isRunning: Boolean = false,
    val phase: AutomationPhase = AutomationPhase.IDLE,
    val statusMessage: String = ""
)

object AutomationCoordinator {
    private val _liveStatus = MutableStateFlow(AutomationLiveStatus())
    val liveStatus: StateFlow<AutomationLiveStatus> = _liveStatus.asStateFlow()

    @Volatile
    var pendingTask: PendingMessagingTask? = null
        private set

    fun enqueueTask(
        targetPackage: String,
        recipient: String,
        message: String,
        autoSend: Boolean
    ) {
        pendingTask = PendingMessagingTask(
            targetPackage = targetPackage,
            recipient = recipient.trim(),
            message = message,
            autoSend = autoSend
        )
        _liveStatus.value = AutomationLiveStatus(
            isRunning = true,
            phase = AutomationPhase.OPENING_APP,
            statusMessage = "Opening app to message $recipient…"
        )
    }

    fun updatePhase(phase: AutomationPhase, message: String, keepRunning: Boolean = true) {
        pendingTask = pendingTask?.copy(phase = phase)
        _liveStatus.value = AutomationLiveStatus(
            isRunning = keepRunning,
            phase = phase,
            statusMessage = message
        )
        if (!keepRunning) {
            pendingTask = null
        }
    }

    fun clear() {
        pendingTask = null
        _liveStatus.value = AutomationLiveStatus()
    }
}

class AlexAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastActionTimestamp = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val task = AutomationCoordinator.pendingTask ?: return
        if (task.isExpired()) {
            AutomationCoordinator.updatePhase(
                AutomationPhase.TIMED_OUT,
                "Hands-free step timed out.",
                keepRunning = false
            )
            return
        }

        val currentPkg = event?.packageName?.toString() ?: rootInActiveWindow?.packageName?.toString()
        if (currentPkg != task.targetPackage) return

        val now = System.currentTimeMillis()
        if (now - lastActionTimestamp < 700L) return

        val root = rootInActiveWindow ?: return
        try {
            when (task.targetPackage) {
                "com.instagram.android" -> handleInstagramFlow(root, task)
                "com.whatsapp", "com.whatsapp.w4b" -> handleWhatsAppFlow(root, task)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error during accessibility automation", e)
        }
    }

    private fun handleInstagramFlow(root: AccessibilityNodeInfo, task: PendingMessagingTask) {
        when (task.phase) {
            AutomationPhase.OPENING_APP -> {
                // Step 1: Look for Direct Messages / Messenger button on Instagram home
                val dmButton = findNodeByDescriptionOrText(
                    root,
                    listOf("Direct", "Message", "Messaging", "Chats", "No unread messages", "unread messages")
                )
                if (dmButton != null && clickNodeOrParent(dmButton)) {
                    lastActionTimestamp = System.currentTimeMillis()
                    AutomationCoordinator.updatePhase(
                        AutomationPhase.OPENING_MESSAGES,
                        "Opening Instagram messages…"
                    )
                    return
                }
                // Maybe already inside DM list with a Search box visible
                if (findEditText(root, listOf("Search", "Ask Meta AI")) != null) {
                    AutomationCoordinator.updatePhase(
                        AutomationPhase.SEARCHING_RECIPIENT,
                        "Searching for ${task.recipient}…"
                    )
                }
            }

            AutomationPhase.OPENING_MESSAGES -> {
                val searchInput = findEditText(root, listOf("Search"))
                if (searchInput != null) {
                    if (setText(searchInput, task.recipient)) {
                        lastActionTimestamp = System.currentTimeMillis()
                        AutomationCoordinator.updatePhase(
                            AutomationPhase.SELECTING_CHAT,
                            "Selecting ${task.recipient}…"
                        )
                    }
                } else {
                    // Check if recipient is already visible in recent chats
                    val chatRow = findNodeByDescriptionOrText(root, listOf(task.recipient))
                    if (chatRow != null && clickNodeOrParent(chatRow)) {
                        lastActionTimestamp = System.currentTimeMillis()
                        AutomationCoordinator.updatePhase(
                            AutomationPhase.TYPING_MESSAGE,
                            "Opening chat with ${task.recipient}…"
                        )
                    }
                }
            }

            AutomationPhase.SEARCHING_RECIPIENT -> {
                val searchInput = findEditText(root, listOf("Search"))
                if (searchInput != null && setText(searchInput, task.recipient)) {
                    lastActionTimestamp = System.currentTimeMillis()
                    AutomationCoordinator.updatePhase(
                        AutomationPhase.SELECTING_CHAT,
                        "Looking up ${task.recipient}…"
                    )
                }
            }

            AutomationPhase.SELECTING_CHAT -> {
                val recipientMatch = findNodeByExactOrPartialTextExcludingEdit(root, task.recipient)
                if (recipientMatch != null && clickNodeOrParent(recipientMatch)) {
                    lastActionTimestamp = System.currentTimeMillis()
                    AutomationCoordinator.updatePhase(
                        AutomationPhase.TYPING_MESSAGE,
                        "Typing '${task.message}'…"
                    )
                }
            }

            AutomationPhase.TYPING_MESSAGE -> {
                val messageBox = findEditText(root, listOf("Message", "Write a message", "Message…"))
                if (messageBox != null && setText(messageBox, task.message)) {
                    lastActionTimestamp = System.currentTimeMillis()
                    if (task.autoSend) {
                        mainHandler.postDelayed({
                            val latestRoot = rootInActiveWindow ?: return@postDelayed
                            val sendBtn = findNodeByDescriptionOrText(latestRoot, listOf("Send"))
                            if (sendBtn != null && clickNodeOrParent(sendBtn)) {
                                AutomationCoordinator.updatePhase(
                                    AutomationPhase.COMPLETED,
                                    "Sent '${task.message}' to ${task.recipient} on Instagram!",
                                    keepRunning = false
                                )
                            } else {
                                AutomationCoordinator.updatePhase(
                                    AutomationPhase.PAUSED_FOR_CONFIRM,
                                    "Message '${task.message}' filled for ${task.recipient}. Tap Send.",
                                    keepRunning = false
                                )
                            }
                        }, 450L)
                    } else {
                        AutomationCoordinator.updatePhase(
                            AutomationPhase.PAUSED_FOR_CONFIRM,
                            "Filled '${task.message}' for ${task.recipient}. Tap Send to deliver.",
                            keepRunning = false
                        )
                    }
                }
            }

            else -> Unit
        }
    }

    private fun handleWhatsAppFlow(root: AccessibilityNodeInfo, task: PendingMessagingTask) {
        when (task.phase) {
            AutomationPhase.OPENING_APP -> {
                val searchBtn = findNodeByDescriptionOrText(root, listOf("Search", "Search…"))
                val searchBox = findEditText(root, listOf("Search", "Ask Meta AI or Search"))
                if (searchBox != null && setText(searchBox, task.recipient)) {
                    lastActionTimestamp = System.currentTimeMillis()
                    AutomationCoordinator.updatePhase(
                        AutomationPhase.SELECTING_CHAT,
                        "Searching WhatsApp for ${task.recipient}…"
                    )
                } else if (searchBtn != null && clickNodeOrParent(searchBtn)) {
                    lastActionTimestamp = System.currentTimeMillis()
                    AutomationCoordinator.updatePhase(
                        AutomationPhase.SEARCHING_RECIPIENT,
                        "Searching WhatsApp for ${task.recipient}…"
                    )
                } else {
                    val messageBox = findEditText(root, listOf("Message", "Type a message"))
                    if (messageBox != null) {
                        AutomationCoordinator.updatePhase(
                            AutomationPhase.TYPING_MESSAGE,
                            "Typing message…"
                        )
                    }
                }
            }

            AutomationPhase.SEARCHING_RECIPIENT -> {
                val searchBox = findEditText(root, listOf("Search", "Ask Meta AI"))
                if (searchBox != null && setText(searchBox, task.recipient)) {
                    lastActionTimestamp = System.currentTimeMillis()
                    AutomationCoordinator.updatePhase(
                        AutomationPhase.SELECTING_CHAT,
                        "Selecting ${task.recipient}…"
                    )
                }
            }

            AutomationPhase.SELECTING_CHAT -> {
                val recipientMatch = findNodeByExactOrPartialTextExcludingEdit(root, task.recipient)
                if (recipientMatch != null && clickNodeOrParent(recipientMatch)) {
                    lastActionTimestamp = System.currentTimeMillis()
                    AutomationCoordinator.updatePhase(
                        AutomationPhase.TYPING_MESSAGE,
                        "Typing '${task.message}'…"
                    )
                }
            }

            AutomationPhase.TYPING_MESSAGE -> {
                val messageBox = findEditText(root, listOf("Message", "Type a message"))
                if (messageBox != null && setText(messageBox, task.message)) {
                    lastActionTimestamp = System.currentTimeMillis()
                    if (task.autoSend) {
                        mainHandler.postDelayed({
                            val latestRoot = rootInActiveWindow ?: return@postDelayed
                            val sendBtn = findNodeByDescriptionOrText(latestRoot, listOf("Send"))
                            if (sendBtn != null && clickNodeOrParent(sendBtn)) {
                                AutomationCoordinator.updatePhase(
                                    AutomationPhase.COMPLETED,
                                    "Sent '${task.message}' to ${task.recipient} on WhatsApp!",
                                    keepRunning = false
                                )
                            } else {
                                AutomationCoordinator.updatePhase(
                                    AutomationPhase.PAUSED_FOR_CONFIRM,
                                    "Filled '${task.message}' for ${task.recipient}. Tap Send.",
                                    keepRunning = false
                                )
                            }
                        }, 450L)
                    } else {
                        AutomationCoordinator.updatePhase(
                            AutomationPhase.PAUSED_FOR_CONFIRM,
                            "Filled '${task.message}' for ${task.recipient}. Tap Send to deliver.",
                            keepRunning = false
                        )
                    }
                }
            }

            else -> Unit
        }
    }

    private fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
            depth++
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun findEditText(
        root: AccessibilityNodeInfo,
        hintKeywords: List<String>
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var fallbackEdit: AccessibilityNodeInfo? = null
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isEditable || node.className?.toString()?.contains("EditText") == true) {
                val hint = (node.hintText?.toString() ?: "") + " " +
                    (node.text?.toString() ?: "") + " " +
                    (node.contentDescription?.toString() ?: "")
                if (hintKeywords.any { hint.contains(it, ignoreCase = true) }) {
                    return node
                }
                if (fallbackEdit == null) fallbackEdit = node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return fallbackEdit
    }

    private fun findNodeByDescriptionOrText(
        root: AccessibilityNodeInfo,
        keywords: List<String>
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val desc = node.contentDescription?.toString().orEmpty()
            val text = node.text?.toString().orEmpty()
            if (keywords.any { kw ->
                    desc.contains(kw, ignoreCase = true) || text.equals(kw, ignoreCase = true)
                }
            ) {
                return node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun findNodeByExactOrPartialTextExcludingEdit(
        root: AccessibilityNodeInfo,
        target: String
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (!node.isEditable) {
                val text = node.text?.toString().orEmpty()
                val desc = node.contentDescription?.toString().orEmpty()
                if ((text.contains(target, ignoreCase = true) || desc.contains(target, ignoreCase = true)) &&
                    (text.length <= target.length + 28 || desc.length <= target.length + 28)
                ) {
                    return node
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    override fun onInterrupt() {
        AutomationCoordinator.clear()
    }

    companion object {
        private const val TAG = "AlexAccessibility"

        fun isServiceEnabled(context: Context): Boolean {
            val expectedComponent = ComponentName(context, AlexAccessibilityService::class.java)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabledServices)
            while (splitter.hasNext()) {
                val componentName = ComponentName.unflattenFromString(splitter.next())
                if (componentName != null && componentName == expectedComponent) {
                    return true
                }
            }
            return false
        }
    }
}

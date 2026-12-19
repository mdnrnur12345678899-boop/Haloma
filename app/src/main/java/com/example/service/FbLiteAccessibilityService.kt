package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import com.example.data.DefaultNameBank
import com.example.data.OtpManager
import com.example.data.PasswordHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Random

class FbLiteAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var otpCollectorJob: Job? = null
    private var numberRequestJob: Job? = null
    private var agreeProxyJob: Job? = null
    @Volatile
    private var sessionGeneration: Long = 0L

    private var sessionFirstName: String = ""
    private var sessionLastName: String = ""
    private var sessionGender: String = "male"
    private var sessionPassword: String = ""
    private var sessionBirthYear: Int = 1999
    private var sessionRandomAge: Int = 24

    private var allocatedPhoneNumber: String = ""
    private var pendingOtpCode: String = ""
    private var baselineOtpSeq: Long = 0L

    private var sessionNameFirstFilled: Boolean = false
    private var sessionNameLastFilled: Boolean = false
    private var sessionBirthdayDone: Boolean = false
    private var sessionGenderSelected: Boolean = false
    private var sessionPhoneFilled: Boolean = false
    private var sessionFilledPassword: Boolean = false
    private var sessionSawPostOtpStage: Boolean = false
    private var isRequestingNumber: Boolean = false
    private var isConnectingAgreeProxy: Boolean = false
    private var proxyStartedByAgreeFlow: Boolean = false
    private var isPhoneLockActive: Boolean = false

    private var reverseYearScrollDirection: Boolean = false
    private var lastObservedYearVal: Int = -1
    private var lastGenderTapAtMs: Long = 0L
    private var lastYearEditCommitMs: Long = 0L
    private var yearEditAttemptCount: Int = 0
    private var phoneNextClickedAtMs: Long = 0L

    private var lastStageKey: String = ""
    private var lastActionAtMs: Long = 0L
    private var lastTextFillAtMs: Long = 0L
    private var textFillAttemptCount: Int = 0
    private var lastBirthdayScrollAtMs: Long = 0L

    private val pulseRunnable = object : Runnable {
        override fun run() {
            if (_isAutomationRunning.value) {
                evaluateCurrentScreen()
                if (_isAutomationRunning.value) {
                    handler.postDelayed(this, 420L)
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isServiceConnected.value = true
        if (_isAutomationRunning.value) {
            startPulseLoop()
            startOtpCollector()
        }
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        stopInternal("Auto Create", notify = false)
        _isServiceConnected.value = false
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopInternal("Auto Create", notify = false)
        _isServiceConnected.value = false
        if (instance === this) instance = null
        otpCollectorJob?.cancel()
        numberRequestJob?.cancel()
        agreeProxyJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onInterrupt() {
        stopInternal("Auto Create", notify = false)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!_isAutomationRunning.value) return
        handler.removeCallbacks(debouncedEvalRunnable)
        handler.postDelayed(debouncedEvalRunnable, 160L)
    }

    private val debouncedEvalRunnable = Runnable {
        if (_isAutomationRunning.value) {
            evaluateCurrentScreen()
        }
    }

    private fun startNewSessionInternal() {
        val sp = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val passCfg = PasswordHelper.readConfig(sp)
        if (!passCfg.isConfigured) {
            showToast("⚠️ অ্যাপের ভেতর থেকে আগে Password সেট করুন!")
            _isAutomationRunning.value = false
            _statusText.value = "Auto Create"
            FloatingOverlayManager.notifyAutoLiteStateChanged(this)
            return
        }

        val rnd = Random()
        sessionPassword = PasswordHelper.resolveAutomationPassword(this, forceNew = true)
        sessionGender = (sp.getString(KEY_AUTO_CREATE_GENDER, "male") ?: "male").lowercase()
        val customNamesRaw = (sp.getString(KEY_CUSTOM_NAMES_LIST, "") ?: "").trim()

        var pickedFirst = ""
        var pickedLast = ""
        if (customNamesRaw.isNotEmpty()) {
            val lines = customNamesRaw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isNotEmpty()) {
                val idx = sp.getInt(KEY_NAME_INDEX, 0) % lines.size
                sp.edit().putInt(KEY_NAME_INDEX, idx + 1).apply()
                val parts = lines[idx].split("|")
                pickedFirst = parts.getOrNull(0)?.trim().orEmpty()
                pickedLast = parts.getOrNull(1)?.trim().orEmpty()
            }
        }
        if (pickedFirst.isEmpty() || pickedLast.isEmpty()) {
            val idx = sp.getInt("bubble_name_idx", 0)
            val persistentRange = sp.getString("persistent_range_input", "") ?: ""
            val triple = DefaultNameBank.getName(sessionGender, idx, persistentRange)
            sp.edit()
                .putInt("bubble_current_pair_idx", idx)
                .putInt("bubble_name_idx", idx + 1)
                .apply()
            pickedFirst = triple.first
            pickedLast = triple.second
        }

        sessionFirstName = pickedFirst
        sessionLastName = pickedLast
        sessionBirthYear = 1994 + rnd.nextInt(11) // 1994..2004 (22..32 years old)
        sessionRandomAge = 19 + rnd.nextInt(12)   // 19..30 (18+ random age)

        allocatedPhoneNumber = ""
        pendingOtpCode = ""
        baselineOtpSeq = OtpManager.liveStatus.value?.eventSeq ?: 0L

        sessionNameFirstFilled = false
        sessionNameLastFilled = false
        sessionBirthdayDone = false
        sessionGenderSelected = false
        sessionPhoneFilled = false
        sessionFilledPassword = false
        sessionSawPostOtpStage = false
        isRequestingNumber = false
        isConnectingAgreeProxy = false
        proxyStartedByAgreeFlow = false
        activeClonePackage = ""
        lastObservedTargetPackage = ""
        hidePhoneShieldIfActive()

        sessionGeneration++
        reverseYearScrollDirection = false
        lastObservedYearVal = -1
        lastGenderTapAtMs = 0L
        lastYearEditCommitMs = 0L
        yearEditAttemptCount = 0
        phoneNextClickedAtMs = 0L
        lastStageKey = ""
        lastActionAtMs = 0L
        lastTextFillAtMs = 0L
        textFillAttemptCount = 0
        lastBirthdayScrollAtMs = 0L

        _isAutomationRunning.value = true
        _statusText.value = "Stop"
        FloatingOverlayManager.notifyAutoLiteStateChanged(this)
        startOtpCollector()
        startPulseLoop()
        showToast("🚀 Auto Create Started! (FB / Messenger / Via / Clone)")
        evaluateCurrentScreen()
    }

    private fun stopInternal(label: String = "Auto Create", notify: Boolean = true) {
        sessionGeneration++
        val wasRunning = _isAutomationRunning.value
        _isAutomationRunning.value = false
        handler.removeCallbacksAndMessages(null)
        otpCollectorJob?.cancel()
        otpCollectorJob = null
        numberRequestJob?.cancel()
        numberRequestJob = null
        agreeProxyJob?.cancel()
        agreeProxyJob = null
        isRequestingNumber = false
        isConnectingAgreeProxy = false
        isPhoneLockActive = false
        activeClonePackage = ""
        com.example.OtpForegroundService.cancelBubbleNumberRequests()
        FloatingOverlayManager.hidePhoneInputLock(this)
        _statusText.value = label
        FloatingOverlayManager.notifyAutoLiteStateChanged(this)
        if (notify && wasRunning) {
            showToast("⏹ Auto Create Stopped")
        }
    }

    private fun startPulseLoop() {
        handler.removeCallbacks(pulseRunnable)
        handler.postDelayed(pulseRunnable, 280L)
    }

    private fun startOtpCollector() {
        val myGen = sessionGeneration
        otpCollectorJob?.cancel()
        otpCollectorJob = serviceScope.launch {
            OtpManager.liveStatus.collect { live ->
                if (_isAutomationRunning.value &&
                    myGen == sessionGeneration &&
                    live != null &&
                    live.eventSeq > baselineOtpSeq &&
                    live.isReceived &&
                    live.otpCode.isNotBlank()
                ) {
                    val cleanCode = live.otpCode.filter { it.isDigit() }
                    if (cleanCode.length in 4..8 && cleanCode != pendingOtpCode) {
                        pendingOtpCode = cleanCode
                        showToast("📩 OTP Ready: $cleanCode")
                        evaluateCurrentScreen()
                    }
                }
            }
        }
    }

    private fun showPhoneShieldForNode(phoneNode: AccessibilityNodeInfo) {
        if (!_isAutomationRunning.value) {
            hidePhoneShieldIfActive()
            return
        }
        val rect = Rect()
        phoneNode.getBoundsInScreen(rect)
        val dm = resources.displayMetrics
        if (rect.width() <= 40 || rect.height() <= 24 ||
            rect.bottom <= 0 || rect.top >= dm.heightPixels ||
            rect.right <= 0 || rect.left >= dm.widthPixels
        ) {
            hidePhoneShieldIfActive()
            return
        }
        // Walk up to immediate bordered row wrapper if it snugly wraps the phone input
        var coverRect = Rect(rect)
        var cur: AccessibilityNodeInfo? = phoneNode.parent
        repeat(2) {
            val p = cur ?: return@repeat
            val pr = Rect()
            p.getBoundsInScreen(pr)
            if (pr.width() >= rect.width() &&
                pr.height() in rect.height()..(rect.height() * 2.6f).toInt()
            ) {
                coverRect = pr
            }
            cur = p.parent
        }
        val padX = 12
        val padY = 10
        val left = (coverRect.left - padX).coerceAtLeast(0)
        val top = (coverRect.top - padY).coerceAtLeast(0)
        val width = coverRect.width() + padX * 2
        val height = coverRect.height() + padY * 2
        if (width > 40 && height > 24) {
            isPhoneLockActive = true
            FloatingOverlayManager.showPhoneInputLock(this, left, top, width, height)
        } else {
            hidePhoneShieldIfActive()
        }
    }

    private fun hidePhoneShieldIfActive() {
        if (isPhoneLockActive) {
            isPhoneLockActive = false
            FloatingOverlayManager.hidePhoneInputLock(this)
        }
    }

    private var activeClonePackage: String = ""

    private fun findTargetWindowRoot(): AccessibilityNodeInfo? {
        try {
            val winList = windows
            if (!winList.isNullOrEmpty()) {
                val sorted = winList.sortedByDescending { it.layer }
                for (w in sorted) {
                    if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val root = w.root ?: continue
                    val p = root.packageName?.toString().orEmpty()
                    if (isPermissionPackage(p)) {
                        return root
                    }
                }
                for (w in sorted) {
                    if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val root = w.root ?: continue
                    val p = root.packageName?.toString().orEmpty()
                    if (isKnownTargetPackage(p) ||
                        (activeClonePackage.isNotEmpty() && p == activeClonePackage) ||
                        (p == "android" && (w.isActive || w.isFocused))
                    ) {
                        return root
                    }
                }
                val activeRoot = rootInActiveWindow
                if (activeRoot != null) {
                    val ap = activeRoot.packageName?.toString().orEmpty()
                    if (!isExcludedNonTargetPackage(ap, packageName)) {
                        return activeRoot
                    }
                }
                for (w in sorted) {
                    if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val root = w.root ?: continue
                    val p = root.packageName?.toString().orEmpty()
                    if (!isExcludedNonTargetPackage(p, packageName)) {
                        return root
                    }
                }
            }
        } catch (_: Throwable) {}
        return rootInActiveWindow
    }

    private fun looksLikeMetaTargetScreen(allLowerText: String): Boolean {
        return containsAny(allLowerText, CREATE_ACCOUNT_TEXTS) ||
            containsAny(allLowerText, NAME_SCREEN_KEYWORDS) ||
            containsAny(allLowerText, BIRTHDAY_SCREEN_KEYWORDS) ||
            containsAny(allLowerText, GENDER_SCREEN_KEYWORDS) ||
            containsAny(allLowerText, MOBILE_SCREEN_KEYWORDS) ||
            containsAny(allLowerText, PASSWORD_SCREEN_KEYWORDS) ||
            containsAny(allLowerText, OTP_SCREEN_KEYWORDS) ||
            containsAny(allLowerText, TERMS_SCREEN_KEYWORDS) ||
            containsAny(allLowerText, SAVE_LOGIN_KEYWORDS) ||
            containsAny(allLowerText, ONBOARDING_SKIP_KEYWORDS) ||
            containsAny(allLowerText, PRE_PERMISSION_KEYWORDS) ||
            containsAny(allLowerText, AGE_PROMPT_KEYWORDS) ||
            containsAny(allLowerText, AGE_CONFIRM_KEYWORDS) ||
            containsAny(allLowerText, SMS_CHANNEL_KEYWORDS) ||
            containsAny(allLowerText, JOIN_SCREEN_KEYWORDS) ||
            allLowerText.contains("facebook") ||
            allLowerText.contains("messenger") ||
            allLowerText.contains("meta account")
    }

    private fun evaluateCurrentScreen() {
        if (!_isAutomationRunning.value) {
            hidePhoneShieldIfActive()
            return
        }
        val root = findTargetWindowRoot()
        if (root == null) {
            hidePhoneShieldIfActive()
            return
        }
        val pkg = root.packageName?.toString().orEmpty()
        if (isExcludedNonTargetPackage(pkg, packageName)) {
            hidePhoneShieldIfActive()
            return
        }

        val rawNodes = collectAllNodes(root)
        if (rawNodes.isEmpty()) {
            hidePhoneShieldIfActive()
            return
        }

        // 1. Handle Android Permission Controller dialogs when triggered by target app
        if (isPermissionPackage(pkg)) {
            hidePhoneShieldIfActive()
            handlePermissionDialog(rawNodes)
            return
        }

        val isViaBrowser = isViaBrowserPackage(pkg)
        val nodes = if (isViaBrowser) {
            scopeBrowserNodes(rawNodes)
        } else {
            rawNodes
        }
        if (nodes.isEmpty()) {
            hidePhoneShieldIfActive()
            return
        }

        val allLowerText = buildScreenTextBlob(nodes)

        // Automate inside FB Lite, Official FB, Messenger, Messenger Lite, Via Browser, Clone Apps, or system dialogs
        val isKnownTarget = isKnownTargetPackage(pkg) || pkg == "android" ||
            (activeClonePackage.isNotEmpty() && pkg == activeClonePackage)
        if (!isKnownTarget) {
            if (looksLikeMetaTargetScreen(allLowerText)) {
                activeClonePackage = pkg
                lastObservedTargetPackage = pkg
            } else {
                hidePhoneShieldIfActive()
                return
            }
        } else if (pkg != "android") {
            lastObservedTargetPackage = pkg
        }
        val editFields = nodes.filter { isEditableField(it) }
        val nonPasswordEdits = editFields.filter { !isPasswordInput(it) }
        val passwordEdits = editFields.filter { isPasswordInput(it) }
        val now = System.currentTimeMillis()
        if (editFields.isEmpty() && isTargetLoadingScreen(nodes, allLowerText)) {
            hidePhoneShieldIfActive()
            return
        }
        val hasProgressFlag = sessionNameFirstFilled || sessionBirthdayDone ||
            sessionGenderSelected || sessionPhoneFilled || sessionFilledPassword
        if (isViaBrowser &&
            !looksLikeMetaTargetScreen(allLowerText) &&
            !looksLikeBrowserPickerOrDialog(nodes) &&
            !hasProgressFlag
        ) {
            hidePhoneShieldIfActive()
            return
        }
        val sp = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val liveGender = (sp.getString(KEY_AUTO_CREATE_GENDER, sessionGender) ?: sessionGender).lowercase()
        sessionGender = if (liveGender == "female") "female" else "male"
        val passCfg = PasswordHelper.readConfig(sp)
        val livePass = if (passCfg.isRandomPassword) {
            passCfg.activeSessionPassword.ifEmpty { sessionPassword }
        } else {
            passCfg.manualPassword.ifEmpty { sessionPassword }
        }
        if (livePass.isNotEmpty()) sessionPassword = livePass

        val looksLikeLoginScreen = computeLooksLikeLoginScreen(
            allLowerText = allLowerText,
            nodes = nodes,
            nonPasswordEditCount = nonPasswordEdits.size
        )

        // 2. DatePicker / Wheel dialog / Calendar DatePickerDialog or Web <select> Year/Month/Day dropdown popup
        if (handleBirthdayPickerIfVisible(nodes, editFields, allLowerText, now)) {
            hidePhoneShieldIfActive()
            return
        }
        if (handleYearDropdownPopupIfVisible(nodes, now)) {
            hidePhoneShieldIfActive()
            return
        }
        if (isViaBrowser && handleMonthOrDayDropdownIfVisible(nodes, now)) {
            hidePhoneShieldIfActive()
            return
        }

        // 3. Age Confirmation / Manual Age popup
        if (handleAgeDialogIfVisible(nodes, editFields, allLowerText, now)) {
            hidePhoneShieldIfActive()
            return
        }

        // 4. Welcome / Login screen -> Tap "Create new account"
        if ((looksLikeLoginScreen || editFields.isEmpty()) &&
            !containsAny(allLowerText, JOIN_SCREEN_KEYWORDS) &&
            !containsAny(allLowerText, GENDER_SCREEN_KEYWORDS) &&
            !containsAny(allLowerText, BIRTHDAY_SCREEN_KEYWORDS) &&
            containsAny(allLowerText, CREATE_ACCOUNT_TEXTS)
        ) {
            hidePhoneShieldIfActive()
            val createBtn = findMatchingButton(nodes, CREATE_ACCOUNT_TEXTS, requireClickableForContains = isViaBrowser)
            if (createBtn != null && canTriggerStage("create_account", 1250L, now)) {
                markStage("create_account", now)
                performSmartClick(createBtn, isBrowserContext = isViaBrowser)
                return
            }
        }

        // 5. "Join Facebook" / "Join Messenger" screen -> Tap "Get started" (only when no inputs/gender options on screen)
        val hasExactAgreeOnPage = findMatchingButton(nodes, AGREE_TEXTS, requireClickableForContains = true, exactOnly = true) != null
        if (editFields.isEmpty() &&
            !hasExactAgreeOnPage &&
            !containsAny(allLowerText, GENDER_SCREEN_KEYWORDS) &&
            !containsAny(allLowerText, BIRTHDAY_SCREEN_KEYWORDS) &&
            !containsAny(allLowerText, SMS_CHANNEL_KEYWORDS) &&
            !allLowerText.contains("whatsapp") &&
            (containsAny(allLowerText, GET_STARTED_TEXTS) || containsAny(allLowerText, JOIN_SCREEN_KEYWORDS))
        ) {
            hidePhoneShieldIfActive()
            val getStartedBtn = findMatchingButton(nodes, GET_STARTED_TEXTS, requireClickableForContains = false)
                ?: findMatchingButton(nodes, CREATE_ACCOUNT_TEXTS, requireClickableForContains = false)
                ?: findStructuralPrimaryButton(nodes, editFields)
            if (getStartedBtn != null && canTriggerStage("get_started", 1250L, now)) {
                markStage("get_started", now)
                performSmartClick(getStartedBtn, isBrowserContext = isViaBrowser)
                return
            }
        }

        // 6. Save login info -> Click "Not now" first whenever Save / Not now appears
        if (containsAny(allLowerText, SAVE_LOGIN_KEYWORDS) ||
            (hasExactButton(nodes, SAVE_BUTTON_WORDS) && hasExactButton(nodes, NOT_NOW_TEXTS))
        ) {
            hidePhoneShieldIfActive()
            val notNowBtn = findMatchingButton(nodes, NOT_NOW_TEXTS)
                ?: findMatchingButton(nodes, SKIP_ONLY_TEXTS)
            if (notNowBtn != null && canTriggerStage("save_login_not_now", 1300L, now)) {
                markStage("save_login_not_now", now)
                performSmartClick(notNowBtn, isBrowserContext = isViaBrowser)
                return
            }
        }

        // 7. Terms & Policies ("I agree" / "Agree") + Agree Proxy support
        // IMPORTANT: Must never trigger on signup forms that merely show "By clicking Sign Up, you agree to our Terms..." footer!
        val isExplicitTermsScreen = containsAny(
            allLowerText,
            listOf("agree to facebook", "agree to meta", "terms and policies", "finish signing up")
        )
        val hasExactAgreeBtn = findMatchingButton(nodes, AGREE_TEXTS, requireClickableForContains = true, exactOnly = true) != null
        val isTermsScreen = editFields.isEmpty() &&
            !looksLikeLoginScreen &&
            !containsAny(allLowerText, GENDER_SCREEN_KEYWORDS) &&
            !containsAny(allLowerText, BIRTHDAY_SCREEN_KEYWORDS) &&
            (hasExactAgreeBtn || isExplicitTermsScreen)
        if (isTermsScreen) {
            hidePhoneShieldIfActive()
            val agreeBtn = findMatchingButton(nodes, AGREE_TEXTS, requireClickableForContains = true)
                ?: if (isExplicitTermsScreen) {
                    findMatchingButton(nodes, listOf("create account", "continue", "next"), requireClickableForContains = true)
                } else null
            if (agreeBtn != null) {
                val proxyState = com.example.data.AppProxyEngine.runtimeState.value
                if (proxyState.agreeProxyEnabled && !proxyState.isConnected) {
                    if (!isConnectingAgreeProxy) {
                        connectAgreeProxyAndProceed()
                    }
                    return
                }
                if (canTriggerStage("agree_terms", 1600L, now)) {
                    markStage("agree_terms", now)
                    performSmartClick(agreeBtn, isBrowserContext = isViaBrowser)
                    return
                }
            }
        }

        // 8. Skip optional onboarding screens (Profile photo, Contacts, Add friends, Notifications)
        if (containsAny(allLowerText, ONBOARDING_SKIP_KEYWORDS)) {
            hidePhoneShieldIfActive()
            val skipBtn = findMatchingButton(nodes, SKIP_ONLY_TEXTS + NOT_NOW_TEXTS)
            if (skipBtn != null && canTriggerStage("onboarding_skip", 1300L, now)) {
                markStage("onboarding_skip", now)
                performSmartClick(skipBtn, isBrowserContext = isViaBrowser)
                return
            }
        }

        // 9. Pre-permission rationale screen ("Allow Facebook to access..." -> Skip / Continue)
        if (containsAny(allLowerText, PRE_PERMISSION_KEYWORDS)) {
            hidePhoneShieldIfActive()
            val btn = findMatchingButton(nodes, SKIP_ONLY_TEXTS + NOT_NOW_TEXTS)
                ?: findMatchingButton(nodes, CONTINUE_ALLOW_TEXTS)
            if (btn != null && canTriggerStage("pre_perm", 1200L, now)) {
                markStage("pre_perm", now)
                performSmartClick(btn, isBrowserContext = isViaBrowser)
                return
            }
        }

        // 9b. Combined single-page web signup form (e.g., limited.facebook.com/reg/ with Name + Mobile + Birthday + Gender + Password)
        val combinedFemaleNode = findExactOrPrefixOption(nodes, FEMALE_WORDS)
        val combinedMaleNode = findExactOrPrefixOption(nodes, MALE_WORDS)
        val isCombinedWebSignup = !looksLikeLoginScreen && editFields.isNotEmpty() && !containsAny(allLowerText, OTP_SCREEN_KEYWORDS) && (
            (nonPasswordEdits.size >= 2 && passwordEdits.isNotEmpty()) ||
                (nonPasswordEdits.isNotEmpty() && passwordEdits.isNotEmpty() &&
                    (containsAny(allLowerText, NAME_SCREEN_KEYWORDS) || containsAny(allLowerText, BIRTHDAY_SCREEN_KEYWORDS) || (combinedFemaleNode != null && combinedMaleNode != null))) ||
                (nonPasswordEdits.isNotEmpty() && combinedFemaleNode != null && combinedMaleNode != null)
            )
        if (isCombinedWebSignup && handleCombinedWebSignupFormIfPresent(
                nodes = nodes,
                editFields = editFields,
                nonPasswordEdits = nonPasswordEdits,
                passwordEdits = passwordEdits,
                allLowerText = allLowerText,
                femaleNode = combinedFemaleNode,
                maleNode = combinedMaleNode,
                isBrowserContext = isViaBrowser,
                now = now
            )
        ) {
            return
        }

        // 10. Create Password Screen (when NOT on login screen, and earlier fields on single-page web forms are filled!)
        val passwordField = passwordEdits.firstOrNull()
            ?: if (!looksLikeLoginScreen && containsAny(allLowerText, PASSWORD_SCREEN_KEYWORDS) && nonPasswordEdits.size == 1) {
                nonPasswordEdits.firstOrNull()
            } else null

        val hasUnfilledEarlierEdits = nonPasswordEdits.any { it != passwordField && isNodeEmpty(it) }
        if (passwordField != null && !looksLikeLoginScreen && !hasUnfilledEarlierEdits) {
            hidePhoneShieldIfActive()
            if (sessionPassword.isEmpty()) {
                showToast("⚠️ অ্যাপে স্থায়ী পাসওয়ার্ড সেট করুন!")
                return
            }
            val emptyPass = isNodeEmpty(passwordField)
            if (emptyPass) {
                if (now - lastTextFillAtMs >= 480L) {
                    lastTextFillAtMs = now
                    sessionFilledPassword = setNodeText(passwordField, sessionPassword, isBrowserContext = isViaBrowser) || !isNodeEmpty(passwordField)
                }
                return
            }
            sessionFilledPassword = true
            val nextBtn = findPrimaryActionButton(nodes, NEXT_TEXTS + SIGNUP_SUBMIT_TEXTS, editFields)
            if (nextBtn != null && canTriggerStage("password_next", 1300L, now)) {
                markStage("password_next", now)
                performSmartClick(nextBtn, isBrowserContext = isViaBrowser)
                return
            }
        }

        // 10b. Verification Channel Chooser in Official FB / Messenger (prefer SMS over WhatsApp)
        val hasWhatsappMention = allLowerText.contains("whatsapp")
        val hasSmsOption = containsAny(allLowerText, SMS_CHANNEL_KEYWORDS)
        if (!looksLikeLoginScreen && editFields.isEmpty() && (hasWhatsappMention || hasSmsOption)) {
            hidePhoneShieldIfActive()
            val smsOption = findMatchingButton(nodes, SMS_CHANNEL_KEYWORDS)
            if (smsOption != null) {
                val tapTarget = findBestOptionTapTarget(smsOption, nodes)
                if (!tapTarget.isChecked && canTriggerStage("sms_channel_pick", 700L, now)) {
                    markStage("sms_channel_pick", now)
                    performOptionTap(tapTarget)
                    return
                }
                val contBtn = findPrimaryActionButton(nodes, NEXT_CONFIRM_TEXTS + CONTINUE_ALLOW_TEXTS, editFields)
                if (contBtn != null && canTriggerStage("sms_channel_next", 900L, now)) {
                    markStage("sms_channel_next", now)
                    performSmartClick(contBtn, isBrowserContext = isViaBrowser)
                    return
                }
            }
            if (hasWhatsappMention) {
                val altBtn = findMatchingButton(nodes, TRY_ANOTHER_WAY_TEXTS)
                if (altBtn != null && canTriggerStage("sms_try_another", 900L, now)) {
                    markStage("sms_try_another", now)
                    performSmartClick(altBtn, isBrowserContext = isViaBrowser)
                    return
                }
            }
        }

        // 11. OTP Confirmation Code screen (check when OTP keywords OR numeric field AFTER password filled!)
        val isOtpScreen = editFields.isNotEmpty() && !looksLikeLoginScreen && (
            containsAny(allLowerText, OTP_SCREEN_KEYWORDS) ||
                (sessionFilledPassword && nonPasswordEdits.size == 1 && !containsAny(allLowerText, MOBILE_SCREEN_KEYWORDS))
            )
        if (isOtpScreen) {
            hidePhoneShieldIfActive()
            sessionSawPostOtpStage = true
            if (hasWhatsappMention && pendingOtpCode.isEmpty()) {
                val switchSmsBtn = findMatchingButton(nodes, SMS_CHANNEL_KEYWORDS + TRY_ANOTHER_WAY_TEXTS)
                if (switchSmsBtn != null && canTriggerStage("otp_switch_sms", 950L, now)) {
                    markStage("otp_switch_sms", now)
                    performSmartClick(switchSmsBtn, isBrowserContext = isViaBrowser)
                    return
                }
            }
            if (pendingOtpCode.isEmpty()) {
                val live = OtpManager.liveStatus.value
                val liveDigits = if (live != null && live.eventSeq > baselineOtpSeq && live.isReceived) {
                    live.otpCode.filter { it.isDigit() }
                } else ""
                val recordDigits = if (liveDigits.isEmpty() && allocatedPhoneNumber.isNotEmpty()) {
                    val allocClean = allocatedPhoneNumber.filter { it.isDigit() }
                    OtpManager.records.value.firstOrNull {
                        it.number == allocClean && it.otp.isNotBlank()
                    }?.otp?.filter { it.isDigit() }.orEmpty()
                } else ""
                val candidate = liveDigits.ifEmpty { recordDigits }
                if (candidate.length in 4..8) {
                    pendingOtpCode = candidate
                }
            }
            val codeInputs = if (nonPasswordEdits.isNotEmpty()) nonPasswordEdits else editFields
            if (pendingOtpCode.isNotEmpty()) {
                if (codeInputs.size in 4..8 && codeInputs.size == pendingOtpCode.length) {
                    var filledAnyBox = false
                    if (now - lastTextFillAtMs >= 160L) {
                        for (i in codeInputs.indices) {
                            val digit = pendingOtpCode[i].toString()
                            if (!isFieldFilledWith(codeInputs[i], digit)) {
                                lastTextFillAtMs = now
                                setNodeText(codeInputs[i], digit, isBrowserContext = isViaBrowser)
                                filledAnyBox = true
                            }
                        }
                    }
                    if (filledAnyBox) return
                } else {
                    val codeInput = codeInputs.first()
                    if (!isFieldFilledWith(codeInput, pendingOtpCode)) {
                        if (now - lastTextFillAtMs >= 220L) {
                            lastTextFillAtMs = now
                            setNodeText(codeInput, pendingOtpCode, isBrowserContext = isViaBrowser)
                        }
                        return
                    }
                }
                val nextBtn = findPrimaryActionButton(nodes, NEXT_CONFIRM_TEXTS, editFields)
                if (nextBtn != null && canTriggerStage("otp_next", 900L, now)) {
                    markStage("otp_next", now)
                    performSmartClick(nextBtn, isBrowserContext = isViaBrowser)
                }
            }
            return
        }

        // 12. Mobile Number Screen (MUST check BEFORE Name/Email screen!)
        val singleField = nonPasswordEdits.firstOrNull()
        val isExplicitMobileScreen = singleField != null && nonPasswordEdits.size == 1 && (
            isPhoneInputType(singleField) ||
                containsAny(allLowerText, MOBILE_SCREEN_KEYWORDS)
            )
        val isInferredMobileScreen = singleField != null && nonPasswordEdits.size == 1 &&
            !looksLikeLoginScreen && !sessionFilledPassword && !sessionPhoneFilled &&
            !containsAny(allLowerText, EMAIL_SCREEN_KEYWORDS) &&
            !containsAny(allLowerText, NAME_SCREEN_KEYWORDS) &&
            !containsAny(allLowerText, BIRTHDAY_SCREEN_KEYWORDS) &&
            !containsAny(allLowerText, OTP_SCREEN_KEYWORDS) &&
            !containsAny(allLowerText, PASSWORD_SCREEN_KEYWORDS) &&
            !containsAny(allLowerText, AGE_PROMPT_KEYWORDS) &&
            (sessionGenderSelected || sessionBirthdayDone || sessionNameFirstFilled)
        if (singleField != null && (isExplicitMobileScreen || isInferredMobileScreen)) {
            val suppressShieldAfterNext = phoneNextClickedAtMs > 0L && (now - phoneNextClickedAtMs) < 5000L
            if (allocatedPhoneNumber.isEmpty()) {
                if (!suppressShieldAfterNext) {
                    showPhoneShieldForNode(singleField)
                } else {
                    hidePhoneShieldIfActive()
                }
                val curManual = getEffectiveNodeText(singleField)
                if (curManual.isNotEmpty() && now - lastTextFillAtMs >= 200L) {
                    lastTextFillAtMs = now
                    setNodeText(singleField, "", isBrowserContext = isViaBrowser)
                }
                if (singleField.isFocused) {
                    singleField.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)
                }
                if (!isRequestingNumber) {
                    requestNumberForAutoLite()
                }
                return
            }
            val targetDigits = allocatedPhoneNumber.filter { it.isDigit() }
            val tailMatch = targetDigits.takeLast(minOf(6, targetDigits.length))
            val currentFieldDigits = getEffectiveNodeText(singleField).filter { it.isDigit() }
            val fieldHasNumber = tailMatch.isNotEmpty() && currentFieldDigits.contains(tailMatch)
            if (!fieldHasNumber) {
                sessionPhoneFilled = false
                if (!suppressShieldAfterNext) {
                    showPhoneShieldForNode(singleField)
                } else {
                    hidePhoneShieldIfActive()
                }
                if (now - lastTextFillAtMs >= 480L) {
                    lastTextFillAtMs = now
                    val formattedPhone = if (allocatedPhoneNumber.startsWith("+")) allocatedPhoneNumber else "+$allocatedPhoneNumber"
                    sessionPhoneFilled = setNodeText(singleField, formattedPhone, isBrowserContext = isViaBrowser)
                    singleField.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)
                }
                return
            }
            // Number is already filled into input -> drop curtain and press Next
            sessionPhoneFilled = true
            hidePhoneShieldIfActive()
            val nextBtn = findPrimaryActionButton(nodes, NEXT_TEXTS, editFields)
            if (nextBtn != null && canTriggerStage("phone_next", 1300L, now)) {
                phoneNextClickedAtMs = now
                markStage("phone_next", now)
                hidePhoneShieldIfActive()
                performSmartClick(nextBtn, isBrowserContext = isViaBrowser)
                return
            }
            return
        } else {
            hidePhoneShieldIfActive()
        }

        // 13. Email Screen -> Switch to "Sign up with mobile number"
        val looksLikeEmailField = nonPasswordEdits.size == 1 && isEmailInput(nonPasswordEdits[0])
        if (looksLikeEmailField || (containsAny(allLowerText, EMAIL_SCREEN_KEYWORDS) && !containsAny(allLowerText, MOBILE_SCREEN_KEYWORDS))) {
            val useMobileBtn = findMatchingButton(nodes, USE_MOBILE_TEXTS)
            if (useMobileBtn != null && canTriggerStage("switch_to_mobile", 1250L, now)) {
                hidePhoneShieldIfActive()
                markStage("switch_to_mobile", now)
                performSmartClick(useMobileBtn, isBrowserContext = isViaBrowser)
                return
            }
        }

        // 14. Name Screen: ANY language via screen keywords OR 2 non-password EditTexts
        val isNameScreen = !looksLikeLoginScreen && nonPasswordEdits.isNotEmpty() && (
            (nonPasswordEdits.size >= 2 && passwordEdits.isEmpty()) ||
                containsAny(allLowerText, NAME_SCREEN_KEYWORDS)
            )
        if (isNameScreen) {
            hidePhoneShieldIfActive()
            var filledNow = false
            if (nonPasswordEdits.size >= 2) {
                val fField = nonPasswordEdits[0]
                val lField = nonPasswordEdits[1]
                val needFirst = !isFieldFilledWith(fField, sessionFirstName)
                val needLast = !isFieldFilledWith(lField, sessionLastName)
                if ((needFirst || needLast) && now - lastTextFillAtMs >= 460L) {
                    lastTextFillAtMs = now
                    textFillAttemptCount++
                    val tapFirst = isViaBrowser && textFillAttemptCount > 1
                    if (needFirst) {
                        val setDirect = setNodeText(fField, sessionFirstName, isBrowserContext = isViaBrowser, forceTapBeforeSet = tapFirst)
                        sessionNameFirstFilled = setDirect || getEffectiveNodeText(fField).isNotEmpty()
                        filledNow = true
                        // On browser fallback, paste one field per pulse so clipboard isn't overwritten
                        if (isViaBrowser && needLast && isNodeEmpty(fField)) {
                            return
                        }
                    }
                    if (needLast) {
                        sessionNameLastFilled = setNodeText(lField, sessionLastName, isBrowserContext = isViaBrowser, forceTapBeforeSet = tapFirst) || getEffectiveNodeText(lField).isNotEmpty()
                        filledNow = true
                    }
                } else if (!needFirst && !needLast) {
                    textFillAttemptCount = 0
                }
            } else {
                val fullName = "$sessionFirstName $sessionLastName".trim()
                val singleNameField = nonPasswordEdits[0]
                if (!isFieldFilledWith(singleNameField, fullName)) {
                    if (now - lastTextFillAtMs >= 460L) {
                        lastTextFillAtMs = now
                        textFillAttemptCount++
                        val tapFirst = isViaBrowser && textFillAttemptCount > 1
                        sessionNameFirstFilled = setNodeText(singleNameField, fullName, isBrowserContext = isViaBrowser, forceTapBeforeSet = tapFirst) || getEffectiveNodeText(singleNameField).isNotEmpty()
                        filledNow = true
                    }
                } else {
                    textFillAttemptCount = 0
                }
            }
            if (filledNow) return

            val nextBtn = findPrimaryActionButton(nodes, NEXT_TEXTS, editFields)
            if (nextBtn != null && canTriggerStage("name_next", 1250L, now)) {
                markStage("name_next", now)
                performSmartClick(nextBtn, isBrowserContext = isViaBrowser)
                return
            }
        }

        // 15. Gender Screen (ANY language: multilingual option words OR radio/checkable nodes OR stacked layout rows)
        val femaleNode = findExactOrPrefixOption(nodes, FEMALE_WORDS)
        val maleNode = findExactOrPrefixOption(nodes, MALE_WORDS)
        val radioOptions = nodes.filter { n ->
            if (!n.isEnabled) return@filter false
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() <= 6 || r.height() <= 6) return@filter false
            val cls = n.className?.toString().orEmpty()
            n.isCheckable || cls.endsWith("RadioButton") || cls.endsWith("CompoundButton")
        }.sortedBy { n -> Rect().also { n.getBoundsInScreen(it) }.top }
        val nextBtnForGender = findPrimaryActionButton(nodes, NEXT_TEXTS, editFields)
        val layoutGenderRows = if (femaleNode == null || maleNode == null) {
            findGenderOptionRowsByLayout(nodes, nextBtnForGender)
        } else emptyList()

        val isGenderScreen = !looksLikeLoginScreen && editFields.isEmpty() && (
            (femaleNode != null && maleNode != null) ||
                radioOptions.size >= 2 ||
                (containsAny(allLowerText, GENDER_SCREEN_KEYWORDS) && (femaleNode != null || maleNode != null || layoutGenderRows.size >= 2))
            )
        if (isGenderScreen) {
            hidePhoneShieldIfActive()
            val rawTarget = if (sessionGender == "female") {
                femaleNode ?: radioOptions.getOrNull(0) ?: layoutGenderRows.getOrNull(0)
            } else {
                maleNode ?: radioOptions.getOrNull(1) ?: layoutGenderRows.getOrNull(1)
            }
            val tapTarget = rawTarget?.let { findBestOptionTapTarget(it, nodes) }
            val alreadyChecked = tapTarget != null && tapTarget.isCheckable && tapTarget.isChecked

            if (sessionGenderSelected && !alreadyChecked && lastStageKey == "gender_next" && now - lastActionAtMs > 1800L) {
                sessionGenderSelected = false
            }

            if (tapTarget != null && !alreadyChecked && !sessionGenderSelected && canTriggerStage("gender_pick", 650L, now)) {
                sessionGenderSelected = true
                lastGenderTapAtMs = now
                lastActionAtMs = now
                lastStageKey = "gender_pick"
                performOptionTap(tapTarget)
                return
            }
            if (nextBtnForGender != null &&
                (alreadyChecked || sessionGenderSelected || tapTarget == null) &&
                now - lastGenderTapAtMs >= 520L &&
                canTriggerStage("gender_next", 1300L, now)
            ) {
                markStage("gender_next", now)
                performSmartClick(nextBtnForGender, isBrowserContext = isViaBrowser)
                return
            }
        }

        // 16. Birthday Screen (fallback when no NumberPicker / DatePicker / Year Dropdown dialog is open yet)
        if (!looksLikeLoginScreen && containsAny(allLowerText, BIRTHDAY_SCREEN_KEYWORDS)) {
            val nodeTexts = nodes.mapNotNull { n ->
                val t = nodeDisplayText(n).trim()
                if (t.isEmpty()) null else normalizeUnicodeDigits(t.lowercase())
            }
            val stillShowsYoungYear = hasYoungBirthdayYearInTexts(nodeTexts)
            if (stillShowsYoungYear) {
                sessionBirthdayDone = false
            }

            // Support 3 numeric text boxes (Day / Month / Year) if rendered on web
            if (editFields.size >= 3 && editFields.any { isNodeEmpty(it) }) {
                if (now - lastTextFillAtMs >= 420L) {
                    lastTextFillAtMs = now
                    setNodeText(editFields[0], "14", isBrowserContext = isViaBrowser)
                    setNodeText(editFields[1], "5", isBrowserContext = isViaBrowser)
                    setNodeText(editFields[2], sessionBirthYear.toString(), isBrowserContext = isViaBrowser)
                }
                return
            }

            // Prefer Year <select> / spinner node first on limited.facebook.com / mbasic.facebook.com
            val yearSelectNode = findBirthdayYearSelectNode(nodes)
            val placeholderDateSelectNode = if (yearSelectNode == null && !stillShowsYoungYear) {
                findBirthdayMonthOrDayPlaceholderNode(nodes)
            } else null

            val clickableBirthdayField = yearSelectNode ?: placeholderDateSelectNode ?: nodes.firstOrNull { n ->
                if (isEditableField(n)) return@firstOrNull true
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() < 80 || r.height() < 30) return@firstOrNull false
                val t = normalizeUnicodeDigits(nodeDisplayText(n).lowercase().trim())
                if (t.isEmpty() || t.length > 60 || NEXT_TEXTS.any { t == it }) return@firstOrNull false
                if (t.contains("©") || t.contains("meta") || t.contains("copyright") || t.contains("facebook")) {
                    return@firstOrNull false
                }
                if (t.startsWith("what's your") || t.startsWith("quel est votre") || t.startsWith("quelle est votre")) {
                    return@firstOrNull false
                }
                val isClickableOrField = isNodeOrAncestorClickable(n) ||
                    n.className?.toString()?.endsWith("Spinner") == true
                if (!isClickableOrField) return@firstOrNull false
                Regex("\\b(19[4-9][0-9]|20[0-2][0-9])\\b").containsMatchIn(t) ||
                    t.contains("year old") || t.contains("years old") ||
                    t.contains("mm/dd") || t.contains("dd/mm") || t.contains("yyyy") ||
                    BIRTHDAY_SCREEN_KEYWORDS.any { t.contains(it) }
            }
            if (clickableBirthdayField != null &&
                (!sessionBirthdayDone || stillShowsYoungYear || yearSelectNode != null || placeholderDateSelectNode != null) &&
                canTriggerStage("birthday_open", 1100L, now)
            ) {
                markStage("birthday_open", now)
                performSmartClick(clickableBirthdayField, isBrowserContext = isViaBrowser)
                return
            }
            val nextBtn = findPrimaryActionButton(nodes, NEXT_TEXTS, editFields)
            if (nextBtn != null && !stillShowsYoungYear && placeholderDateSelectNode == null && canTriggerStage("birthday_next", 1250L, now)) {
                sessionBirthdayDone = true
                markStage("birthday_next", now)
                performSmartClick(nextBtn, isBrowserContext = isViaBrowser)
                return
            }
        }

        // 17. Home Feed / Messenger Chats reached after OTP/Agree -> Finish automation cleanly (+ auto-OFF agree proxy if used)
        val isMessengerHome = containsAny(allLowerText, MESSENGER_HOME_KEYWORDS) &&
            (allLowerText.contains("people") || allLowerText.contains("stories") || allLowerText.contains("search"))
        val isStillInSignupFlow = containsAny(allLowerText, CREATE_ACCOUNT_TEXTS) ||
            containsAny(allLowerText, OTP_SCREEN_KEYWORDS) ||
            containsAny(allLowerText, PASSWORD_SCREEN_KEYWORDS) ||
            containsAny(allLowerText, MOBILE_SCREEN_KEYWORDS) ||
            containsAny(allLowerText, TERMS_SCREEN_KEYWORDS)
        if ((sessionSawPostOtpStage || allocatedPhoneNumber.isNotEmpty()) &&
            (containsAny(allLowerText, HOME_FEED_KEYWORDS) || isMessengerHome) &&
            !isStillInSignupFlow
        ) {
            if (proxyStartedByAgreeFlow && com.example.data.AppProxyEngine.runtimeState.value.isConnected) {
                com.example.data.AppProxyEngine.stop(this)
                proxyStartedByAgreeFlow = false
            }
            stopInternal("Auto Create", notify = false)
            showToast("🎉 Account Ready!")
        }
    }

    private fun handlePermissionDialog(nodes: List<AccessibilityNodeInfo>): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastActionAtMs < 450L) return true
        val denyBtn = findMatchingButton(nodes, PERMISSION_DENY_WORDS)
        if (denyBtn != null) {
            lastActionAtMs = now
            performSmartClick(denyBtn)
            return true
        }
        val allowBtn = findMatchingButton(nodes, PERMISSION_ALLOW_WORDS)
        if (allowBtn != null) {
            lastActionAtMs = now
            performSmartClick(allowBtn)
            return true
        }
        return false
    }

    private fun normalizeUnicodeDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch in '0'..'9') {
                sb.append(ch)
            } else if (Character.isDigit(ch)) {
                val dv = Character.getNumericValue(ch)
                if (dv in 0..9) sb.append(('0' + dv)) else sb.append(ch)
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun parseLocalizedYear(raw: String): Int? {
        val digitsOnly = normalizeUnicodeDigits(raw).trim()
        return digitsOnly.toIntOrNull()?.takeIf { it in 1940..2030 }
    }

    private fun handleCombinedWebSignupFormIfPresent(
        nodes: List<AccessibilityNodeInfo>,
        editFields: List<AccessibilityNodeInfo>,
        nonPasswordEdits: List<AccessibilityNodeInfo>,
        passwordEdits: List<AccessibilityNodeInfo>,
        allLowerText: String,
        femaleNode: AccessibilityNodeInfo?,
        maleNode: AccessibilityNodeInfo?,
        isBrowserContext: Boolean,
        now: Long
    ): Boolean {
        val phoneField = nonPasswordEdits.firstOrNull { field ->
            val hintOrLabel = nodeDisplayText(field).lowercase()
            isPhoneInputType(field) ||
                MOBILE_FIELD_HINTS.any { hintOrLabel.contains(it) } ||
                (nonPasswordEdits.size >= 3 && field == nonPasswordEdits[2] && !isEmailInput(field))
        }
        val nameFields = nonPasswordEdits.filter { field ->
            if (field == phoneField) return@filter false
            val hint = nodeDisplayText(field).lowercase()
            !hint.contains("age") && !hint.contains("বয়স") && !hint.contains("বয়স")
        }

        // 1. First Name / Last Name
        if (nameFields.size >= 2) {
            val fField = nameFields[0]
            val lField = nameFields[1]
            val needFirst = !isFieldFilledWith(fField, sessionFirstName)
            val needLast = !isFieldFilledWith(lField, sessionLastName)
            if (needFirst || needLast) {
                hidePhoneShieldIfActive()
                if (now - lastTextFillAtMs >= 460L) {
                    lastTextFillAtMs = now
                    if (needFirst) {
                        sessionNameFirstFilled = setNodeText(fField, sessionFirstName, isBrowserContext = isBrowserContext) || getEffectiveNodeText(fField).isNotEmpty()
                        if (isBrowserContext && needLast && isNodeEmpty(fField)) return true
                    }
                    if (needLast) {
                        sessionNameLastFilled = setNodeText(lField, sessionLastName, isBrowserContext = isBrowserContext) || getEffectiveNodeText(lField).isNotEmpty()
                    }
                }
                return true
            }
        } else if (nameFields.size == 1 && (containsAny(allLowerText, NAME_SCREEN_KEYWORDS) || nameFields[0] != phoneField)) {
            val fullName = "$sessionFirstName $sessionLastName".trim()
            if (!isFieldFilledWith(nameFields[0], fullName) && isNodeEmpty(nameFields[0])) {
                hidePhoneShieldIfActive()
                if (now - lastTextFillAtMs >= 460L) {
                    lastTextFillAtMs = now
                    sessionNameFirstFilled = setNodeText(nameFields[0], fullName, isBrowserContext = isBrowserContext) || getEffectiveNodeText(nameFields[0]).isNotEmpty()
                }
                return true
            }
        }

        // 2. Mobile Number
        if (phoneField != null) {
            val suppressShieldAfterNext = phoneNextClickedAtMs > 0L && (now - phoneNextClickedAtMs) < 5000L
            if (allocatedPhoneNumber.isEmpty()) {
                if (!suppressShieldAfterNext) showPhoneShieldForNode(phoneField) else hidePhoneShieldIfActive()
                if (!isRequestingNumber) requestNumberForAutoLite()
                return true
            }
            val targetDigits = allocatedPhoneNumber.filter { it.isDigit() }
            val tailMatch = targetDigits.takeLast(minOf(6, targetDigits.length))
            val currentDigits = getEffectiveNodeText(phoneField).filter { it.isDigit() }
            if (tailMatch.isEmpty() || !currentDigits.contains(tailMatch)) {
                sessionPhoneFilled = false
                if (!suppressShieldAfterNext) showPhoneShieldForNode(phoneField) else hidePhoneShieldIfActive()
                if (now - lastTextFillAtMs >= 460L) {
                    lastTextFillAtMs = now
                    val formattedPhone = if (allocatedPhoneNumber.startsWith("+")) allocatedPhoneNumber else "+$allocatedPhoneNumber"
                    sessionPhoneFilled = setNodeText(phoneField, formattedPhone, isBrowserContext = isBrowserContext)
                }
                return true
            }
            sessionPhoneFilled = true
            hidePhoneShieldIfActive()
        } else {
            hidePhoneShieldIfActive()
        }

        // 3. Birthday (<select> year or placeholder)
        val yearSelect = findBirthdayYearSelectNode(nodes)
        val dayMonthSelect = if (yearSelect == null) findBirthdayMonthOrDayPlaceholderNode(nodes) else null
        val birthdayNodeToOpen = yearSelect ?: dayMonthSelect
        if (birthdayNodeToOpen != null) {
            if (canTriggerStage("birthday_open", 1100L, now)) {
                markStage("birthday_open", now)
                performSmartClick(birthdayNodeToOpen, isBrowserContext = isBrowserContext)
            }
            return true
        }

        // 4. Gender radios
        if (femaleNode != null && maleNode != null) {
            val rawTarget = if (sessionGender == "female") femaleNode else maleNode
            val tapTarget = findBestOptionTapTarget(rawTarget, nodes)
            val alreadyChecked = tapTarget.isCheckable && tapTarget.isChecked
            if (!alreadyChecked && !sessionGenderSelected) {
                if (canTriggerStage("gender_pick", 650L, now)) {
                    sessionGenderSelected = true
                    lastGenderTapAtMs = now
                    lastActionAtMs = now
                    lastStageKey = "gender_pick"
                    performOptionTap(tapTarget)
                }
                return true
            }
        }

        // 5. Password
        val passwordField = passwordEdits.firstOrNull()
        if (passwordField != null && isNodeEmpty(passwordField)) {
            if (sessionPassword.isEmpty()) {
                showToast("⚠️ অ্যাপে স্থায়ী পাসওয়ার্ড সেট করুন!")
                return true
            }
            if (now - lastTextFillAtMs >= 460L) {
                lastTextFillAtMs = now
                sessionFilledPassword = setNodeText(passwordField, sessionPassword, isBrowserContext = isBrowserContext) || !isNodeEmpty(passwordField)
            }
            return true
        }
        if (passwordField != null) {
            sessionFilledPassword = true
        }

        // 6. All fields & selections satisfied -> Tap Sign Up / Next
        val submitBtn = findPrimaryActionButton(nodes, SIGNUP_SUBMIT_TEXTS + NEXT_TEXTS, editFields)
        if (submitBtn != null && canTriggerStage("combined_submit", 1400L, now)) {
            markStage("combined_submit", now)
            performSmartClick(submitBtn, isBrowserContext = isBrowserContext)
            return true
        }
        return false
    }

    private fun findBirthdayYearSelectNode(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        return nodes.firstOrNull { n ->
            if (isEditableField(n)) return@firstOrNull false
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() < 36 || r.height() < 20) return@firstOrNull false
            val t = normalizeUnicodeDigits(nodeDisplayText(n).lowercase().trim())
            if (t.isEmpty() || NEXT_TEXTS.any { t == it } || SIGNUP_SUBMIT_TEXTS.any { t == it }) return@firstOrNull false
            val isSpinnerLike = n.isClickable ||
                n.className?.toString()?.endsWith("Spinner") == true ||
                n.className?.toString()?.endsWith("Button") == true
            val isYoungYear = Regex("^20(0[7-9]|1[0-9]|2[0-9]|30)$").matches(t) ||
                ((t.contains("year") || t.contains("সাল")) && Regex("\\b20(0[7-9]|1[0-9]|2[0-9]|30)\\b").containsMatchIn(t))
            val isPlaceholderYear = t == "year" || t == "yyyy" || t == "সাল" || t == "বছর" || t == "birth year"
            (isYoungYear || isPlaceholderYear) && (isSpinnerLike || isPlaceholderYear || isYoungYear)
        }
    }

    private fun findBirthdayMonthOrDayPlaceholderNode(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        return nodes.firstOrNull { n ->
            if (isEditableField(n)) return@firstOrNull false
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() < 36 || r.height() < 20) return@firstOrNull false
            val t = normalizeUnicodeDigits(nodeDisplayText(n).lowercase().trim())
            t == "day" || t == "dd" || t == "দিন" ||
                t == "month" || t == "mm" || t == "মাস"
        }
    }

    private fun handleBirthdayPickerIfVisible(
        nodes: List<AccessibilityNodeInfo>,
        editFields: List<AccessibilityNodeInfo>,
        allLowerText: String,
        now: Long
    ): Boolean {
        val pickers = nodes.filter {
            val cls = it.className?.toString().orEmpty()
            cls.endsWith("NumberPicker") || cls.contains("WheelPicker", ignoreCase = true)
        }
        val setButton = findMatchingButton(nodes, SET_OK_TEXTS, requireClickableForContains = true)
            ?: findMatchingButton(nodes, SET_OK_TEXTS)

        // Calendar DatePickerDialog support (used by Via Browser / Chromium WebView <input type="date">)
        val dm = resources.displayMetrics
        val yearHeaderNode = nodes.firstOrNull { n ->
            val resId = n.viewIdResourceName?.lowercase().orEmpty()
            val cls = n.className?.toString().orEmpty()
            val t = normalizeUnicodeDigits(nodeDisplayText(n)).trim()
            val isYearNum = t.toIntOrNull() in 1940..2030
            (resId.contains("date_picker_header_year") || (resId.contains("year") && cls.endsWith("TextView"))) && isYearNum
        } ?: nodes.firstOrNull { n ->
            if (isEditableField(n)) return@firstOrNull false
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top > dm.heightPixels * 0.48f || r.width() <= 10 || r.height() <= 10) return@firstOrNull false
            val t = normalizeUnicodeDigits(nodeDisplayText(n)).trim()
            t.toIntOrNull() in 2007..2030
        }
        val isCalendarDatePicker = pickers.isEmpty() && (
            yearHeaderNode != null ||
                (setButton != null && nodes.any { n ->
                    val cls = n.className?.toString().orEmpty()
                    val resId = n.viewIdResourceName?.lowercase().orEmpty()
                    cls.endsWith("DatePicker") || cls.endsWith("CalendarView") || cls.endsWith("DayPickerView") ||
                        resId.contains("date_picker")
                })
            )
        if (isCalendarDatePicker) {
            val headerYear = yearHeaderNode?.let { parseLocalizedYear(nodeDisplayText(it)) }
            if (headerYear != null && headerYear > 2006 && yearHeaderNode != null) {
                if (canTriggerStage("calendar_year_header", 800L, now)) {
                    markStage("calendar_year_header", now)
                    performSmartClick(yearHeaderNode)
                }
                return true
            }
            if (setButton != null && headerYear != null && headerYear <= 2006 && canTriggerStage("picker_set", 950L, now)) {
                sessionBirthdayDone = true
                yearEditAttemptCount = 0
                markStage("picker_set", now)
                performSmartClick(setButton)
                return true
            }
            if (setButton != null && yearHeaderNode == null && canTriggerStage("picker_set", 950L, now)) {
                sessionBirthdayDone = true
                yearEditAttemptCount = 0
                markStage("picker_set", now)
                performSmartClick(setButton)
                return true
            }
        }

        val hasYearDialog = pickers.isNotEmpty() || (setButton != null && containsAny(allLowerText, BIRTHDAY_SCREEN_KEYWORDS))
        if (!hasYearDialog) {
            yearEditAttemptCount = 0
            return false
        }

        val yearPicker = pickers.firstOrNull { picker ->
            collectAllNodes(picker).any { parseLocalizedYear(nodeDisplayText(it)) != null }
        } ?: pickers.lastOrNull()
        val yearPickerChildren = yearPicker?.let { collectAllNodes(it) } ?: emptyList()
        val editableYear = yearPickerChildren.firstOrNull(::isEditableField)
            ?: nodes.lastOrNull { isEditableField(it) && parseLocalizedYear(nodeDisplayText(it)) != null }

        val editableYearVal = editableYear?.let { parseLocalizedYear(nodeDisplayText(it)) }
        val neighborYears = yearPickerChildren.mapNotNull { child ->
            if (child == editableYear) null else parseLocalizedYear(nodeDisplayText(child))
        }
        val fallbackYearVal = neighborYears.firstOrNull()
            ?: nodes.firstNotNullOfOrNull { parseLocalizedYear(nodeDisplayText(it)) }

        // If neighbor wheel items (e.g. 2025 / 2027) are still far from editableYearVal (e.g. 1998),
        // the NumberPicker has NOT committed editableYearVal into its internal DatePicker value yet!
        val isTypedValueUncommitted = editableYearVal != null &&
            neighborYears.isNotEmpty() &&
            kotlin.math.abs(editableYearVal - neighborYears.average()) > 2.5

        val realWheelYear: Int? = when {
            isTypedValueUncommitted -> kotlin.math.round(neighborYears.average()).toInt()
            editableYearVal != null -> editableYearVal
            else -> fallbackYearVal
        }

        if (realWheelYear != null && realWheelYear > 2006) {
            if (now - lastBirthdayScrollAtMs < 340L) return true
            lastBirthdayScrollAtMs = now

            if (editableYear != null && yearEditAttemptCount < 2) {
                yearEditAttemptCount++
                if (setNodeText(editableYear, sessionBirthYear.toString())) {
                    commitNumberPickerEditText(editableYear, pickers, yearPicker)
                    lastYearEditCommitMs = now
                    return true
                }
            }

            if (lastObservedYearVal != -1 && realWheelYear > lastObservedYearVal) {
                reverseYearScrollDirection = !reverseYearScrollDirection
            }
            lastObservedYearVal = realWheelYear

            val scrollTarget = yearPicker ?: (editableYear ?: yearPickerChildren.firstOrNull())?.let(::findScrollableAncestor)
            if (scrollTarget != null) {
                val action = if (reverseYearScrollDirection) {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                }
                val steps = ((realWheelYear - sessionBirthYear).coerceIn(1, 5))
                var anyScrolled = false
                repeat(steps) {
                    if (scrollTarget.performAction(action)) {
                        anyScrolled = true
                    }
                }
                if (anyScrolled) return true
            }

            val swipeNode = yearPicker ?: editableYear
            if (swipeNode != null) {
                val rect = Rect()
                swipeNode.getBoundsInScreen(rect)
                if (rect.width() > 4 && rect.height() > 4) {
                    dispatchSwipe(
                        rect.centerX().toFloat(),
                        (rect.centerY() - 70).toFloat(),
                        rect.centerX().toFloat(),
                        (rect.centerY() + 180).toFloat()
                    )
                }
            }
            return true
        }

        // Wait briefly if EditText just committed and still shows focus without neighbor confirmation
        if (editableYear != null && editableYear.isFocused && isTypedValueUncommitted && now - lastYearEditCommitMs < 650L) {
            commitNumberPickerEditText(editableYear, pickers, yearPicker)
            return true
        }

        // Real wheel year is confirmed <= 2006 -> tap Set / Définir / OK
        if (setButton != null && canTriggerStage("picker_set", 950L, now)) {
            sessionBirthdayDone = true
            yearEditAttemptCount = 0
            markStage("picker_set", now)
            performSmartClick(setButton)
            return true
        }
        val nextBtn = findPrimaryActionButton(nodes, NEXT_TEXTS, editFields)
        if (nextBtn != null && canTriggerStage("picker_next", 1100L, now)) {
            sessionBirthdayDone = true
            yearEditAttemptCount = 0
            markStage("picker_next", now)
            performSmartClick(nextBtn)
            return true
        }
        return false
    }

    private fun handleYearDropdownPopupIfVisible(
        nodes: List<AccessibilityNodeInfo>,
        now: Long
    ): Boolean {
        val hasListPopup = nodes.any { n ->
            val cls = n.className?.toString().orEmpty()
            cls.contains("ListView") || cls.contains("RecyclerView") || cls.contains("YearPickerView")
        }
        val hasWebView = nodes.any { it.className?.toString()?.endsWith("WebView") == true }
        if (hasWebView && !hasListPopup) return false

        val yearEntries = nodes.mapNotNull { n ->
            if (isEditableField(n)) return@mapNotNull null
            val txt = normalizeUnicodeDigits(nodeDisplayText(n)).trim()
            val year = txt.toIntOrNull()?.takeIf { it in 1940..2030 } ?: return@mapNotNull null
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() <= 10 || r.height() <= 10) return@mapNotNull null
            year to n
        }.sortedBy { pair -> Rect().also { pair.second.getBoundsInScreen(it) }.top }
        if (yearEntries.size < 4) return false

        val exactTarget = yearEntries.firstOrNull { it.first == sessionBirthYear }
            ?: yearEntries.firstOrNull { it.first in 1990..2004 }
        if (exactTarget != null && canTriggerStage("year_dropdown_pick", 700L, now)) {
            sessionBirthdayDone = true
            markStage("year_dropdown_pick", now)
            performSmartClick(exactTarget.second)
            return true
        }

        val listScrollNode = nodes.firstOrNull { n ->
            n.isScrollable && (n.className?.toString()?.contains("ListView") == true ||
                n.className?.toString()?.contains("RecyclerView") == true ||
                n.className?.toString()?.contains("YearPickerView") == true)
        } ?: findScrollableAncestor(yearEntries.first().second)
        if (listScrollNode != null && now - lastBirthdayScrollAtMs >= 340L) {
            lastBirthdayScrollAtMs = now
            val isDescending = yearEntries.first().first > yearEntries.last().first
            val minVisible = yearEntries.minOf { it.first }
            val maxVisible = yearEntries.maxOf { it.first }
            val wantSmallerYear = sessionBirthYear < minVisible
            val wantLargerYear = sessionBirthYear > maxVisible
            val scrollForward = when {
                isDescending && wantSmallerYear -> true
                isDescending && wantLargerYear -> false
                !isDescending && wantLargerYear -> true
                !isDescending && wantSmallerYear -> false
                else -> true
            }
            val action = if (scrollForward) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            if (!listScrollNode.performAction(action)) {
                val r = Rect()
                listScrollNode.getBoundsInScreen(r)
                if (r.width() > 20 && r.height() > 80) {
                    val startY = if (scrollForward) (r.bottom - r.height() * 0.2f) else (r.top + r.height() * 0.2f)
                    val endY = if (scrollForward) (r.top + r.height() * 0.2f) else (r.bottom - r.height() * 0.2f)
                    dispatchSwipe(r.centerX().toFloat(), startY, r.centerX().toFloat(), endY)
                }
            }
            return true
        }
        return false
    }

    private fun handleMonthOrDayDropdownIfVisible(
        nodes: List<AccessibilityNodeInfo>,
        now: Long
    ): Boolean {
        val hasListPopup = nodes.any { n ->
            val cls = n.className?.toString().orEmpty()
            cls.contains("ListView") || cls.contains("RecyclerView")
        }
        if (!hasListPopup) return false

        val monthWords = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        val monthEntries = nodes.filter { n ->
            val t = nodeDisplayText(n).lowercase().trim()
            monthWords.any { t == it || t.startsWith(it) } && t.length <= 16
        }
        if (monthEntries.size >= 4) {
            val pick = monthEntries.firstOrNull { nodeDisplayText(it).lowercase().contains("may") }
                ?: monthEntries.getOrNull(monthEntries.size / 2)
            if (pick != null && canTriggerStage("month_dropdown_pick", 700L, now)) {
                markStage("month_dropdown_pick", now)
                performSmartClick(pick)
                return true
            }
        }

        val dayEntries = nodes.mapNotNull { n ->
            if (isEditableField(n)) return@mapNotNull null
            val num = normalizeUnicodeDigits(nodeDisplayText(n)).trim().toIntOrNull()
            if (num != null && num in 1..31) num to n else null
        }
        if (dayEntries.size >= 5) {
            val pick = dayEntries.firstOrNull { it.first in 10..24 }?.second ?: dayEntries.first().second
            if (canTriggerStage("day_dropdown_pick", 700L, now)) {
                markStage("day_dropdown_pick", now)
                performSmartClick(pick)
                return true
            }
        }
        return false
    }

    private fun scopeBrowserNodes(rawNodes: List<AccessibilityNodeInfo>): List<AccessibilityNodeInfo> {
        if (looksLikeBrowserPickerOrDialog(rawNodes)) {
            return rawNodes.filterNot { isBrowserChromeNode(it, insideWebView = false) }
        }
        val webViews = rawNodes.filter { n ->
            val cls = n.className?.toString().orEmpty()
            cls.endsWith("WebView") || cls.contains("WebView", ignoreCase = true)
        }
        if (webViews.isNotEmpty()) {
            val activeWebView = webViews
                .filter { n ->
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    n.isVisibleToUser && r.width() > 50 && r.height() > 100
                }
                .maxByOrNull { n ->
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    r.width().toLong() * r.height().toLong()
                }
                ?: webViews.maxByOrNull { n ->
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    r.width().toLong() * r.height().toLong()
                }
                ?: webViews.first()
            val inside = collectAllNodes(activeWebView)
            // If Chromium hasn't attached accessibility children to this WebView yet, wait instead of touching browser chrome!
            if (inside.size <= 1) {
                return emptyList()
            }
            return inside.filterNot { isBrowserChromeNode(it, insideWebView = true) }
        }
        return rawNodes.filterNot { isBrowserChromeNode(it, insideWebView = false) }
    }

    private fun isBrowserChromeNode(
        node: AccessibilityNodeInfo,
        insideWebView: Boolean = false
    ): Boolean {
        val resId = node.viewIdResourceName?.lowercase().orEmpty()
        val isNativeResId = resId.contains(":id/")
        if (isNativeResId && BROWSER_CHROME_ID_HINTS.any { resId.contains(it) }) {
            return true
        }
        if (!insideWebView && isEditableField(node)) {
            if (isNativeResId) return true
            val txt = nodeDisplayText(node).trim().lowercase()
            if (txt.startsWith("http://") ||
                txt.startsWith("https://") ||
                txt.contains("facebook.com") ||
                txt.contains("fb.com") ||
                txt.contains("search or type") ||
                txt.contains("search or enter") ||
                txt.contains("type url") ||
                txt.contains("web address")
            ) {
                return true
            }
        }
        return false
    }

    private fun looksLikeBrowserPickerOrDialog(nodes: List<AccessibilityNodeInfo>): Boolean {
        val hasPicker = nodes.any {
            val cls = it.className?.toString().orEmpty()
            val resId = it.viewIdResourceName?.lowercase().orEmpty()
            cls.endsWith("NumberPicker") ||
                cls.contains("WheelPicker", ignoreCase = true) ||
                cls.endsWith("DatePicker") ||
                cls.endsWith("CalendarView") ||
                cls.endsWith("DayPickerView") ||
                resId.contains("date_picker")
        }
        if (hasPicker) return true
        val yearCount = nodes.count { n ->
            val txt = normalizeUnicodeDigits(nodeDisplayText(n)).trim()
            txt.toIntOrNull() in 1940..2030
        }
        return yearCount >= 4
    }

    private fun computeLooksLikeLoginScreen(
        allLowerText: String,
        nodes: List<AccessibilityNodeInfo>,
        nonPasswordEditCount: Int
    ): Boolean {
        return shouldTreatAsLoginScreen(
            allLowerText = allLowerText,
            hasCreateAccountButton = findMatchingButton(nodes, CREATE_ACCOUNT_TEXTS) != null,
            nonPasswordEditCount = nonPasswordEditCount
        )
    }

    private fun commitNumberPickerEditText(
        editableYear: AccessibilityNodeInfo,
        pickers: List<AccessibilityNodeInfo>,
        yearPicker: AccessibilityNodeInfo?
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            editableYear.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        editableYear.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)
        // Shift focus AND dispatch a physical tap onto the Day/Month EditText so touch-mode OnFocusChangeListener commits NumberPicker
        val firstPickerChild = pickers.firstOrNull { it != yearPicker }
            ?.let { collectAllNodes(it).firstOrNull(::isEditableField) }
        if (firstPickerChild != null) {
            firstPickerChild.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val r = Rect()
            firstPickerChild.getBoundsInScreen(r)
            if (r.width() > 6 && r.height() > 6) {
                dispatchTap(r.centerX().toFloat(), r.centerY().toFloat())
            }
            firstPickerChild.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)
        }
    }

    private fun handleAgeDialogIfVisible(
        nodes: List<AccessibilityNodeInfo>,
        editFields: List<AccessibilityNodeInfo>,
        allLowerText: String,
        now: Long
    ): Boolean {
        val firstFieldHint = editFields.firstOrNull()?.let { nodeDisplayText(it).lowercase().trim() }.orEmpty()
        val hasAgeFieldHint = firstFieldHint == "age" ||
            firstFieldHint.contains("your age") ||
            firstFieldHint.contains("enter age") ||
            firstFieldHint.contains("বয়স") ||
            firstFieldHint.contains("বয়স")
        val isAgePrompt = containsAny(allLowerText, AGE_PROMPT_KEYWORDS) ||
            (editFields.size == 1 && !sessionFilledPassword && !sessionGenderSelected &&
                !containsAny(allLowerText, MOBILE_SCREEN_KEYWORDS) &&
                !containsAny(allLowerText, OTP_SCREEN_KEYWORDS) &&
                !isPhoneInputType(editFields[0]) &&
                (hasAgeFieldHint || (sessionNameFirstFilled && isNumberInputType(editFields[0]))))

        if (isAgePrompt) {
            val ageField = editFields.firstOrNull()
            if (ageField != null && isNodeEmpty(ageField)) {
                if (now - lastTextFillAtMs >= 220L) {
                    lastTextFillAtMs = now
                    setNodeText(ageField, sessionRandomAge.toString(), isBrowserContext = true)
                    sessionBirthdayDone = true
                }
                return true
            }
            val okBtn = findPrimaryActionButton(nodes, NEXT_TEXTS + SET_OK_TEXTS, editFields)
            if (okBtn != null && canTriggerStage("age_submit", 750L, now)) {
                sessionBirthdayDone = true
                markStage("age_submit", now)
                performSmartClick(okBtn)
                return true
            }
        }
        if (containsAny(allLowerText, AGE_CONFIRM_KEYWORDS)) {
            val yesBtn = findMatchingButton(nodes, YES_CONFIRM_WORDS)
            if (yesBtn != null && canTriggerStage("age_confirm", 750L, now)) {
                sessionBirthdayDone = true
                markStage("age_confirm", now)
                performSmartClick(yesBtn)
                return true
            }
        }
        return false
    }

    private fun requestNumberForAutoLite() {
        if (!_isAutomationRunning.value || isRequestingNumber) return
        val myGen = sessionGeneration
        isRequestingNumber = true
        baselineOtpSeq = OtpManager.liveStatus.value?.eventSeq ?: baselineOtpSeq
        val checkOn = ExternalNumberAllocator.isCheckEnabled(this)
        _statusText.value = if (checkOn) "Chk..." else "Get..."
        FloatingOverlayManager.notifyAutoLiteStateChanged(this)
        showToast(if (checkOn) "🔍 Checking & Getting Number..." else "⏳ Getting Number...")

        numberRequestJob?.cancel()
        numberRequestJob = serviceScope.launch {
            try {
                when (val outcome = ExternalNumberAllocator.requestNumber(this@FbLiteAccessibilityService)) {
                    is ExternalNumberOutcome.Success -> {
                        if (!_isAutomationRunning.value || myGen != sessionGeneration) return@launch
                        allocatedPhoneNumber = outcome.number
                        _statusText.value = "Stop"
                        FloatingOverlayManager.notifyAutoLiteStateChanged(this@FbLiteAccessibilityService)
                        evaluateCurrentScreen()
                    }
                    is ExternalNumberOutcome.Failure -> {
                        if (!_isAutomationRunning.value || myGen != sessionGeneration) return@launch
                        showToast(outcome.message)
                        _statusText.value = "Stop"
                        FloatingOverlayManager.notifyAutoLiteStateChanged(this@FbLiteAccessibilityService)
                    }
                }
            } finally {
                if (myGen == sessionGeneration) {
                    isRequestingNumber = false
                }
            }
        }
    }

    private fun connectAgreeProxyAndProceed() {
        if (!_isAutomationRunning.value || isConnectingAgreeProxy) return
        val myGen = sessionGeneration
        isConnectingAgreeProxy = true
        _statusText.value = "Proxy..."
        FloatingOverlayManager.notifyAutoLiteStateChanged(this)
        showToast("🛡️ Connecting Agree Proxy...")

        agreeProxyJob?.cancel()
        agreeProxyJob = serviceScope.launch {
            try {
                val sp = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                val phone = allocatedPhoneNumber.ifBlank { sp.getString("last_allocated_number_v1", "") ?: "" }
                val autoRes = kotlinx.coroutines.withTimeoutOrNull(6500L) {
                    com.example.data.AppProxyEngine.connectBestProxyForAgree(
                        context = this@FbLiteAccessibilityService,
                        phoneNumber = phone,
                        fallbackCountryIso = ""
                    )
                }
                if (!_isAutomationRunning.value || myGen != sessionGeneration) {
                    if (autoRes?.connected == true) {
                        com.example.data.AppProxyEngine.stop(this@FbLiteAccessibilityService)
                    }
                    return@launch
                }
                if (autoRes?.connected == true) {
                    proxyStartedByAgreeFlow = true
                    com.example.OtpForegroundService.ensureRunning(
                        this@FbLiteAccessibilityService,
                        "Agree Proxy ${autoRes.flag} ${autoRes.countryCode}"
                    )
                    if (!FbLiteVpnService.isPermissionGranted(this@FbLiteAccessibilityService)) {
                        showToast("⚠️ Proxy ধরতে Permission Manager থেকে VPN Allow দিন!")
                    } else {
                        showToast("🛡️ Agree Proxy ON (App VPN): ${autoRes.flag} ${autoRes.countryName} (${autoRes.source})")
                    }
                } else {
                    showToast("⚠️ ${autoRes?.message ?: "Proxy direct fallback"}")
                }
            } finally {
                if (myGen == sessionGeneration) {
                    isConnectingAgreeProxy = false
                    if (_isAutomationRunning.value) {
                        _statusText.value = "Stop"
                        FloatingOverlayManager.notifyAutoLiteStateChanged(this@FbLiteAccessibilityService)
                        evaluateCurrentScreen()
                    }
                }
            }
        }
    }

    private fun isTargetLoadingScreen(
        nodes: List<AccessibilityNodeInfo>,
        allLowerText: String
    ): Boolean {
        if (containsAny(allLowerText, listOf("creating your account", "loading...", "অ্যাকাউন্ট তৈরি হচ্ছে", "দয়া করে অপেক্ষা করুন", "দয়া করে অপেক্ষা করুন"))) {
            return true
        }
        val hasProgress = nodes.any { n ->
            val cls = n.className?.toString().orEmpty()
            (cls.endsWith("ProgressBar") || cls.contains("Progress", ignoreCase = true)) && n.isVisibleToUser
        }
        if (!hasProgress) return false
        val hasActionButton = findMatchingButton(
            nodes,
            NEXT_TEXTS + SIGNUP_SUBMIT_TEXTS + AGREE_TEXTS + CREATE_ACCOUNT_TEXTS + GET_STARTED_TEXTS + NOT_NOW_TEXTS + SKIP_ONLY_TEXTS,
            requireClickableForContains = true
        ) != null
        return !hasActionButton
    }

    private fun canTriggerStage(stage: String, cooldownMs: Long, now: Long): Boolean {
        if (lastStageKey != stage) return now - lastActionAtMs >= 420L
        return now - lastActionAtMs >= cooldownMs
    }

    private fun markStage(stage: String, now: Long) {
        lastStageKey = stage
        lastActionAtMs = now
    }

    private fun collectAllNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val result = ArrayList<AccessibilityNodeInfo>(192)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        while (queue.isNotEmpty() && result.size < 1200) {
            val (node, depth) = queue.removeFirst()
            // Do NOT skip subtrees if a parent ViewGroup reports !isVisibleToUser (FB / Messenger Bloks wrappers often do!)
            result.add(node)
            if (depth < 80) {
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    queue.add(child to depth + 1)
                }
            }
        }
        return result
    }

    private fun buildScreenTextBlob(nodes: List<AccessibilityNodeInfo>): String {
        val sb = StringBuilder()
        for (n in nodes) {
            val t = nodeDisplayText(n)
            if (t.isNotEmpty()) {
                sb.append(t.lowercase()).append(" | ")
            }
        }
        return sb.toString()
    }

    private fun nodeDisplayText(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) return text
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        if (desc.isNotEmpty()) return desc
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return node.hintText?.toString()?.trim().orEmpty()
        }
        return ""
    }

    private fun getEffectiveNodeText(node: AccessibilityNodeInfo): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText) {
            return ""
        }
        val text = node.text?.toString()?.trim().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim().orEmpty()
        } else ""
        if (text.isEmpty() || (hint.isNotEmpty() && text.equals(hint, ignoreCase = true))) {
            return ""
        }
        if (COMMON_FIELD_PLACEHOLDERS.any { text.equals(it, ignoreCase = true) }) {
            return ""
        }
        return text
    }

    private fun isNodeEmpty(node: AccessibilityNodeInfo): Boolean {
        return getEffectiveNodeText(node).isEmpty()
    }

    private fun isFieldFilledWith(node: AccessibilityNodeInfo, expected: String): Boolean {
        val cur = getEffectiveNodeText(node)
        if (cur.isEmpty()) return false
        return cur.equals(expected, ignoreCase = true) || cur.contains(expected, ignoreCase = true)
    }

    private fun isEditableField(node: AccessibilityNodeInfo): Boolean {
        if (!node.isEnabled) return false
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 6 || rect.height() <= 6) return false
        val cls = node.className?.toString().orEmpty()
        return node.isEditable || cls.endsWith("EditText")
    }

    private fun isPasswordInput(node: AccessibilityNodeInfo): Boolean {
        if (node.isPassword) return true
        val variation = node.inputType and InputType.TYPE_MASK_VARIATION
        val cls = node.inputType and InputType.TYPE_MASK_CLASS
        return cls == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            )
    }

    private fun isPhoneInputType(node: AccessibilityNodeInfo): Boolean {
        return (node.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_PHONE
    }

    private fun isNumberInputType(node: AccessibilityNodeInfo): Boolean {
        return (node.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER
    }

    private fun isEmailInput(node: AccessibilityNodeInfo): Boolean {
        val cls = node.inputType and InputType.TYPE_MASK_CLASS
        val variation = node.inputType and InputType.TYPE_MASK_VARIATION
        return cls == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
            )
    }

    private fun findScrollableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        repeat(5) {
            if (cur == null) return null
            if (cur.isScrollable) return cur
            cur = cur.parent
        }
        return null
    }

    private fun isNodeOrAncestorClickable(node: AccessibilityNodeInfo, maxDepth: Int = 6): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < maxDepth) {
            if (cur.isClickable && cur.isEnabled) return true
            val cls = cur.className?.toString().orEmpty()
            if ((cls.endsWith("Button") || cls.endsWith("ImageButton")) && cur.isEnabled) return true
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun findMatchingButton(
        nodes: List<AccessibilityNodeInfo>,
        keywords: List<String>,
        requireClickableForContains: Boolean = false,
        exactOnly: Boolean = false
    ): AccessibilityNodeInfo? {
        // 1. Clickable exact match first
        for (n in nodes) {
            val txt = nodeDisplayText(n).lowercase().trim()
            if (txt.isEmpty() || txt.length > 65) continue
            if (NEGATIVE_KEYWORDS.any { txt.contains(it) }) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() <= 4 || r.height() <= 4) continue
            if (keywords.any { txt == it } && isNodeOrAncestorClickable(n)) return n
        }
        // 2. Non-clickable exact match fallback
        for (n in nodes) {
            val txt = nodeDisplayText(n).lowercase().trim()
            if (txt.isEmpty() || txt.length > 65) continue
            if (NEGATIVE_KEYWORDS.any { txt.contains(it) }) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() <= 4 || r.height() <= 4) continue
            if (keywords.any { txt == it }) return n
        }
        if (exactOnly) return null

        // 3. Clickable contains match
        for (n in nodes) {
            val txt = nodeDisplayText(n).lowercase().trim()
            if (txt.isEmpty() || txt.length > 65) continue
            if (NEGATIVE_KEYWORDS.any { txt.contains(it) }) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() <= 4 || r.height() <= 4) continue
            if (keywords.any { txt.contains(it) } && isNodeOrAncestorClickable(n)) return n
        }
        if (requireClickableForContains) return null

        // 4. Fallback contains match
        for (n in nodes) {
            val txt = nodeDisplayText(n).lowercase().trim()
            if (txt.isEmpty() || txt.length > 65) continue
            if (NEGATIVE_KEYWORDS.any { txt.contains(it) }) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() <= 4 || r.height() <= 4) continue
            if (keywords.any { txt.contains(it) }) return n
        }
        return null
    }

    private fun findStructuralPrimaryButton(
        nodes: List<AccessibilityNodeInfo>,
        editFields: List<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        val dm = resources.displayMetrics
        val minWidth = (dm.widthPixels * 0.35f).toInt()
        val maxEditBottom = editFields.maxOfOrNull { f ->
            Rect().also { f.getBoundsInScreen(it) }.bottom
        } ?: 0

        val minH = (32 * dm.density).toInt().coerceAtLeast(48)
        val maxH = (110 * dm.density).toInt().coerceAtLeast(260)
        val candidates = nodes.filter { n ->
            if (!n.isEnabled) return@filter false
            val cls = n.className?.toString().orEmpty()
            val isBtnLike = n.isClickable || cls.endsWith("Button")
            if (!isBtnLike || isEditableField(n)) return@filter false

            val rect = Rect()
            n.getBoundsInScreen(rect)
            if (rect.width() < minWidth || rect.height() < minH || rect.height() > maxH) return@filter false
            if (maxEditBottom > 0 && rect.top < maxEditBottom - 10) return@filter false
            if (rect.top > dm.heightPixels * 0.88f) return@filter false // avoid bottom "Already have an account?" footer

            val txt = nodeDisplayText(n).lowercase().trim()
            if (NEGATIVE_KEYWORDS.any { txt.contains(it) }) return@filter false
            if (SECONDARY_SKIP_PHRASES.any { txt.contains(it) }) return@filter false
            true
        }
        return candidates.minByOrNull { c ->
            Rect().also { c.getBoundsInScreen(it) }.top
        }
    }

    private fun findPrimaryActionButton(
        nodes: List<AccessibilityNodeInfo>,
        keywords: List<String>,
        editFields: List<AccessibilityNodeInfo> = emptyList()
    ): AccessibilityNodeInfo? {
        return findMatchingButton(nodes, keywords) ?: findStructuralPrimaryButton(nodes, editFields)
    }

    private fun hasExactButton(nodes: List<AccessibilityNodeInfo>, keywords: List<String>): Boolean {
        return nodes.any { n ->
            val txt = nodeDisplayText(n).lowercase().trim()
            txt.isNotEmpty() && keywords.any { txt == it }
        }
    }

    private fun findExactOrPrefixOption(nodes: List<AccessibilityNodeInfo>, keywords: List<String>): AccessibilityNodeInfo? {
        return nodes.firstOrNull { n ->
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() <= 6 || r.height() <= 6) return@firstOrNull false
            val txt = nodeDisplayText(n).lowercase().trim()
            if (txt.isEmpty() || txt.length > 48) return@firstOrNull false
            val firstLine = txt.substringBefore('\n').trim()
            keywords.any { kw ->
                firstLine == kw ||
                    firstLine.startsWith("$kw ") ||
                    txt.startsWith("$kw\n") ||
                    txt.endsWith(" $kw")
            }
        }
    }

    private fun findBestOptionTapTarget(node: AccessibilityNodeInfo, allNodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo {
        var cur: AccessibilityNodeInfo? = node
        repeat(4) {
            if (cur == null) return@repeat
            if (cur!!.isCheckable) return cur!!
            if (cur!!.isClickable && cur!!.isEnabled) return cur!!
            cur = cur!!.parent
        }
        val nodeRect = Rect()
        node.getBoundsInScreen(nodeRect)
        val sameRowControl = allNodes.firstOrNull { candidate ->
            if (candidate == node) return@firstOrNull false
            val cr = Rect()
            candidate.getBoundsInScreen(cr)
            if (cr.width() <= 6 || cr.height() <= 6) return@firstOrNull false
            val sameBand = kotlin.math.abs(cr.centerY() - nodeRect.centerY()) < 55
            val cls = candidate.className?.toString().orEmpty()
            sameBand && (candidate.isCheckable || cls.endsWith("RadioButton") || cls.endsWith("CompoundButton"))
        }
        return sameRowControl ?: node
    }

    private fun performOptionTap(target: AccessibilityNodeInfo): Boolean {
        val clicked = performSmartClick(target)
        val rect = Rect()
        target.getBoundsInScreen(rect)
        val myGen = sessionGeneration
        if (rect.width() > 10 && rect.height() > 10 && rect.centerX() > 0 && rect.centerY() > 0) {
            handler.postDelayed({
                if (_isAutomationRunning.value && myGen == sessionGeneration) {
                    dispatchTap(rect.centerX().toFloat(), rect.centerY().toFloat())
                }
            }, 60L)
        }
        return clicked
    }

    private fun findGenderOptionRowsByLayout(
        nodes: List<AccessibilityNodeInfo>,
        nextButton: AccessibilityNodeInfo?
    ): List<AccessibilityNodeInfo> {
        val dm = resources.displayMetrics
        val minW = (dm.widthPixels * 0.45f).toInt()
        val nextTop = if (nextButton != null) {
            Rect().also { nextButton.getBoundsInScreen(it) }.top
        } else {
            (dm.heightPixels * 0.78f).toInt()
        }
        return nodes.filter { n ->
            if (!n.isEnabled || !n.isClickable || isEditableField(n)) return@filter false
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() < minW || r.height() !in 65..320) return@filter false
            if (r.top < dm.heightPixels * 0.18f || r.bottom > nextTop + 10) return@filter false
            val txt = nodeDisplayText(n).lowercase().trim()
            if (txt.isEmpty() || NEXT_TEXTS.any { txt == it }) return@filter false
            true
        }.sortedBy { n -> Rect().also { n.getBoundsInScreen(it) }.top }
    }

    private fun containsAny(blob: String, keywords: List<String>): Boolean {
        return keywords.any { blob.contains(it) }
    }

    private fun getImeWindowTopOrNull(): Int? {
        return try {
            val ime = windows?.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return null
            val r = Rect()
            ime.getBoundsInScreen(r)
            if (r.height() > 80) r.top else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun performSmartClick(
        node: AccessibilityNodeInfo,
        isBrowserContext: Boolean = false
    ): Boolean {
        val dm = resources.displayMetrics
        val imeTop = getImeWindowTopOrNull()
        val effectiveBottom = imeTop ?: dm.heightPixels
        val preRect = Rect()
        node.getBoundsInScreen(preRect)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            (preRect.bottom <= 0 || preRect.top >= effectiveBottom - 24)
        ) {
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val canGestureTap = rect.width() > 4 && rect.height() > 4 &&
            rect.centerX() > 0 && rect.centerX() < dm.widthPixels &&
            rect.centerY() > 0 && rect.centerY() < effectiveBottom - 8

        // In Chromium WebView / Via Browser (React / Bloks on m.facebook.com), ACTION_CLICK often hits a
        // delegated container or gets ignored by pointer handlers; a direct coordinate tap works reliably.
        if (isBrowserContext && canGestureTap) {
            if (dispatchTap(rect.centerX().toFloat(), rect.centerY().toFloat())) {
                return true
            }
        }
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.isClickable && cur.isEnabled) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            cur = cur.parent
            depth++
        }
        if (canGestureTap) {
            return dispatchTap(rect.centerX().toFloat(), rect.centerY().toFloat())
        }
        return false
    }

    private fun dispatchTap(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        return try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        } catch (_: Throwable) {
            false
        }
    }

    private fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        return try {
            val path = Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 210L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        } catch (_: Throwable) {
            false
        }
    }

    private fun setNodeText(
        node: AccessibilityNodeInfo,
        value: String,
        isBrowserContext: Boolean = false,
        forceTapBeforeSet: Boolean = false
    ): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        if (!forceTapBeforeSet) {
            // Focus first WITHOUT ACTION_CLICK so soft keyboard doesn't pop up and cover Next/SignUp buttons
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                return true
            }
        }
        if (isBrowserContext) {
            val dm = resources.displayMetrics
            val r = Rect()
            node.getBoundsInScreen(r)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                (r.bottom <= 0 || r.top >= dm.heightPixels - 40)
            ) {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
            }
            if (forceTapBeforeSet && r.width() > 6 && r.height() > 6 &&
                r.centerX() in 1 until dm.widthPixels && r.centerY() in 1 until dm.heightPixels
            ) {
                dispatchTap(r.centerX().toFloat(), r.centerY().toFloat())
            }
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                return true
            }
        }
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val existingLen = node.text?.length ?: 0
            if (existingLen > 0) {
                node.performAction(
                    AccessibilityNodeInfo.ACTION_SET_SELECTION,
                    Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
                    }
                )
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("RCAuto", value))
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } catch (_: Throwable) {
            false
        }
    }

    private fun isPermissionPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.contains("permissioncontroller") ||
            p.contains("packageinstaller") ||
            p.contains("securitycenter") ||
            p.contains("permissionmanager") ||
            p.contains("securitypermission")
    }

    private fun showToast(msg: String) {
        handler.post {
            Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val PREF_NAME = "FBToolSecretStore"
        private const val KEY_PASSWORD = "permanent_password"
        private const val KEY_AUTO_CREATE_GENDER = "auto_create_gender_v1"
        private const val KEY_CUSTOM_NAMES_LIST = "saved_custom_names_list_v1"
        private const val KEY_NAME_INDEX = "saved_custom_name_index_v1"

        const val PKG_FB_LITE = "com.facebook.lite"
        const val PKG_FB_KATANA = "com.facebook.katana"
        const val PKG_FB_ORCA = "com.facebook.orca"
        const val PKG_FB_MLITE = "com.facebook.mlite"
        const val PKG_VIA_GP = "mark.via.gp"
        const val PKG_VIA_BROWSER = "mark.via"

        val KNOWN_META_PACKAGES = listOf(PKG_FB_LITE, PKG_FB_KATANA, PKG_FB_ORCA, PKG_FB_MLITE)
        val VIA_BROWSER_PACKAGES = listOf(PKG_VIA_GP, PKG_VIA_BROWSER)

        private val CLONE_OR_FB_PKG_HINTS = listOf(
            "facebook", "katana", "orca", "mlite", "fblite", "fb.lite", "messenger",
            "clone", "dual", "parallel", "multi", "2accounts", "island", "shelter",
            "sandbox", "lbe", "excelliance", "polestar", "ludashi", "applisto", "appcloner",
            "do.multiple", "oasisfeng"
        )

        private val BROWSER_CHROME_ID_HINTS = listOf(
            "url", "address", "omnibox", "search_box", "location_bar", "toolbar",
            "tab_count", "bookmark", "back_btn", "forward_btn", "home_btn", "menu_btn"
        )

        private val EXCLUDED_NON_TARGET_HINTS = listOf(
            "launcher", "inputmethod", "keyboard", "gboard", "swiftkey",
            "chrome", "firefox", "opera", "browser", "emmx", "ucmobile",
            "miui.home", "trebuchet", "whatsapp"
        )

        @Volatile
        var lastObservedTargetPackage: String = ""
            private set

        fun isViaBrowserPackage(pkg: String): Boolean {
            val p = pkg.lowercase()
            return p == PKG_VIA_GP || p == PKG_VIA_BROWSER || p.startsWith("mark.via.")
        }

        fun hasYoungBirthdayYearInTexts(lowerNormalizedTexts: List<String>): Boolean {
            val youngYearRegex = Regex("\\b20(0[7-9]|1[0-9]|2[0-9]|30)\\b")
            val zeroAgeParenRegex = Regex("\\(\\s*0\\s+[^)]+\\)")
            val zeroYearsOldRegex = Regex("\\b0\\s+years?\\s+old\\b")
            for (raw in lowerNormalizedTexts) {
                val t = raw.trim()
                if (t.isEmpty() || t.length > 85) continue
                // Skip copyright footers like "Meta © 2026" or "© Facebook 2026"
                if (t.contains("©") || t.contains("copyright") || t.startsWith("meta ") || t.contains("meta ©")) {
                    continue
                }
                if (youngYearRegex.containsMatchIn(t) ||
                    zeroAgeParenRegex.containsMatchIn(t) ||
                    zeroYearsOldRegex.containsMatchIn(t) ||
                    t.contains("mm/dd") || t.contains("dd/mm") || t.contains("yyyy")
                ) {
                    return true
                }
            }
            return false
        }

        fun shouldTreatAsLoginScreen(
            allLowerText: String,
            hasCreateAccountButton: Boolean,
            nonPasswordEditCount: Int
        ): Boolean {
            val lower = allLowerText.lowercase()
            val isJoinGetStartedScreen = nonPasswordEditCount == 0 && (
                JOIN_SCREEN_KEYWORDS.any { lower.contains(it) } ||
                    GET_STARTED_TEXTS.any { lower.contains(it) }
                )
            val hasCombinedLoginFieldHint = lower.contains("mobile number or email") ||
                lower.contains("phone number or email") ||
                lower.contains("email or phone") ||
                lower.contains("মোবাইল নম্বর বা ইমেইল")
            val hasForgotPassword = lower.contains("forgotten password") ||
                lower.contains("forgot password") ||
                lower.contains("পাসওয়ার্ড ভুলে গেছেন") ||
                lower.contains("lupa kata sandi") ||
                lower.contains("mot de passe oublié") ||
                lower.contains("olvidaste tu contraseña")
            if ((hasForgotPassword || hasCombinedLoginFieldHint) &&
                nonPasswordEditCount <= 1 &&
                !isJoinGetStartedScreen &&
                !NAME_SCREEN_KEYWORDS.any { lower.contains(it) } &&
                !BIRTHDAY_SCREEN_KEYWORDS.any { lower.contains(it) } &&
                !GENDER_SCREEN_KEYWORDS.any { lower.contains(it) } &&
                !OTP_SCREEN_KEYWORDS.any { lower.contains(it) } &&
                !TERMS_SCREEN_KEYWORDS.any { lower.contains(it) }
            ) {
                return true
            }
            val hasExplicitSignupScreen = isJoinGetStartedScreen ||
                NAME_SCREEN_KEYWORDS.any { lower.contains(it) } ||
                BIRTHDAY_SCREEN_KEYWORDS.any { lower.contains(it) } ||
                GENDER_SCREEN_KEYWORDS.any { lower.contains(it) } ||
                (!hasCombinedLoginFieldHint && MOBILE_SCREEN_KEYWORDS.any { lower.contains(it) }) ||
                (!hasCombinedLoginFieldHint && EMAIL_SCREEN_KEYWORDS.any { lower.contains(it) }) ||
                OTP_SCREEN_KEYWORDS.any { lower.contains(it) } ||
                TERMS_SCREEN_KEYWORDS.any { lower.contains(it) } ||
                lower.contains("create a password") ||
                lower.contains("পাসওয়ার্ড তৈরি করুন") ||
                lower.contains("পাসওয়ার্ড তৈরি করুন") ||
                nonPasswordEditCount >= 2
            if (hasExplicitSignupScreen) {
                return false
            }
            return LOGIN_EXCLUDE_KEYWORDS.any { lower.contains(it) } || hasCreateAccountButton
        }

        fun isExcludedNonTargetPackage(pkg: String, ownPackage: String = ""): Boolean {
            if (pkg.isEmpty()) return true
            val p = pkg.lowercase()
            if (ownPackage.isNotEmpty() && p == ownPackage.lowercase()) return true
            if (isViaBrowserPackage(p)) return false
            if (p == "com.android.systemui" || p == "com.android.settings" || p == "com.android.vending") {
                return true
            }
            return EXCLUDED_NON_TARGET_HINTS.any { p.contains(it) }
        }

        fun isKnownTargetPackage(pkg: String): Boolean {
            if (pkg.isEmpty()) return false
            val p = pkg.lowercase()
            if (isExcludedNonTargetPackage(p)) return false
            if (isViaBrowserPackage(p)) return true
            if (p in KNOWN_META_PACKAGES || p.startsWith("com.facebook.") || p.startsWith("com.fb.")) {
                return true
            }
            return CLONE_OR_FB_PKG_HINTS.any { p.contains(it) }
        }

        fun discoverInstalledTargetPackages(context: Context): List<String> {
            val found = LinkedHashSet<String>()
            val pm = context.packageManager
            if (lastObservedTargetPackage.isNotEmpty() &&
                !isExcludedNonTargetPackage(lastObservedTargetPackage, context.packageName)
            ) {
                try {
                    if (pm.getLaunchIntentForPackage(lastObservedTargetPackage) != null) {
                        found.add(lastObservedTargetPackage)
                    }
                } catch (_: Throwable) {}
            }
            for (pkg in KNOWN_META_PACKAGES + VIA_BROWSER_PACKAGES) {
                try {
                    if (pm.getLaunchIntentForPackage(pkg) != null) {
                        found.add(pkg)
                    }
                } catch (_: Throwable) {}
            }
            try {
                val mainIntent = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
                    addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                }
                val infos = pm.queryIntentActivities(mainIntent, 0)
                for (ri in infos) {
                    val pkg = ri.activityInfo?.packageName ?: continue
                    if (isExcludedNonTargetPackage(pkg, context.packageName)) continue
                    val label = try {
                        ri.loadLabel(pm)?.toString()?.lowercase().orEmpty()
                    } catch (_: Throwable) {
                        ""
                    }
                    val labelLooksTarget = label.contains("facebook") ||
                        label.contains("fb lite") ||
                        label.contains("fblite") ||
                        label.contains("messenger")
                    if (isKnownTargetPackage(pkg) || labelLooksTarget) {
                        found.add(pkg)
                    }
                }
            } catch (_: Throwable) {}
            return found.toList()
        }

        @Volatile
        private var instance: FbLiteAccessibilityService? = null

        private val _isServiceConnected = MutableStateFlow(false)
        val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

        private val _isAutomationRunning = MutableStateFlow(false)
        val isAutomationRunning: StateFlow<Boolean> = _isAutomationRunning.asStateFlow()

        private val _statusText = MutableStateFlow("Auto Create")
        val statusText: StateFlow<String> = _statusText.asStateFlow()

        fun startAutomation(context: Context): Boolean {
            val svc = instance ?: return false
            svc.startNewSessionInternal()
            return true
        }

        fun stopAutomation(context: Context) {
            val svc = instance
            if (svc != null) {
                svc.stopInternal("Auto Create", notify = true)
            } else {
                _isAutomationRunning.value = false
                _statusText.value = "Auto Create"
                FloatingOverlayManager.hidePhoneInputLock(context)
                FloatingOverlayManager.notifyAutoLiteStateChanged(context)
            }
        }

        fun toggleAutomation(context: Context): Boolean {
            val svc = instance ?: return false
            if (_isAutomationRunning.value) {
                svc.stopInternal("Auto Create", notify = true)
            } else {
                svc.startNewSessionInternal()
            }
            return true
        }

        private val CREATE_ACCOUNT_TEXTS = listOf(
            "create new account", "create account", "create new facebook account",
            "create facebook account", "no, create new account", "not on facebook? sign up",
            "নতুন অ্যাকাউন্ট তৈরি করুন", "নতুন একাউন্ট তৈরি করুন", "নতুন অ্যাকাউন্ট বানান",
            "नया अकाउंट बनाएं", "नया खाता बनाएं", "نیا اکاؤنٹ بنائیں", "ساخت حساب جدید",
            "buat akun baru", "cipta akaun baharu", "gumawa ng bagong account",
            "crear cuenta nueva", "créer un nouveau compte", "criar nova conta",
            "neues konto erstellen", "crea nuovo account", "yeni hesap oluştur",
            "tạo tài khoản mới", "สร้างบัญชีใหม่", "إنشاء حساب جديد",
            "создать новый аккаунт", "створити новий обліковий запис",
            "utwórz nowe konto", "nieuw account maken", "skapa nytt konto",
            "opprett ny konto", "luo uusi tili", "vytvořit nový účet",
            "új fiók létrehozása", "creează un cont nou", "δημιουργία νέου λογαριασμού",
            "צור חשבון חדש", "新しいアカウントを作成", "새 계정 만들기", "新建账户", "建立新帳號",
            "புதிய கணக்கை உருவாக்கு", "కొత్త ఖాతాను సృష్టించండి", "নতুন অ্যাকাউন্ট",
            "नवीन खाते तयार करा", "નવું ખાતું બનાવો", "ਨਵਾਂ ਖਾਤਾ ਬਣਾਓ", "ಹೊಸ ಖాತೆ ರಚಿಸಿ",
            "പുതിയ അക്കൗണ്ട് സൃഷ്‌ടിക്കുക", "නව ගිණුමක් සාදන්න", "အကောင့်အသစ်ဖွင့်ရန်", "បង្កើតគណនីថ្មី"
        )

        private val JOIN_SCREEN_KEYWORDS = listOf(
            "join facebook", "join messenger", "create a facebook account",
            "we'll help you create", "create an account in a few easy steps",
            "ফেসবুকে যোগ দিন", "মেসেঞ্জারে যোগ দিন"
        )

        private val GET_STARTED_TEXTS = listOf(
            "get started", "get start", "start", "শুরু করুন", "शुरू करें", "شروع کریں", "شروع کنید",
            "mulai", "bermula", "magsimula", "empezar", "comenzar",
            "démarrer", "commencer", "começar", "los geht", "inizia",
            "başla", "bắt đầu", "เริ่มต้นใช้งาน", "بدء الاستخدام",
            "начать", "розпочати", "rozpocznij", "aan de slag", "kom igång",
            "kom i gang", "aloita", "začít", "kezdés", "începe", "ξεκινήστε",
            "התחל", "始める", "시작하기", "开始", "開始使用"
        )

        private val NEXT_TEXTS = listOf(
            "next", "continue", "পরবর্তী", "এগিয়ে যান", "চালিয়ে যান",
            "आगे", "जारी रखें", "آگے", "جاری رکھیں", "بعدی", "ادامه",
            "berikutnya", "lanjut", "lanjutkan", "seterusnya", "teruskan", "susunod", "magpatuloy",
            "siguiente", "continuar", "suivant", "avançar", "weiter", "fortfahren",
            "avanti", "continua", "ileri", "devam", "tiếp", "tiếp tục",
            "ถัดไป", "ดำเนินการต่อ", "التالي", "متابعة",
            "далее", "продолжить", "далі", "dalej", "volgende", "nästa", "neste", "næste",
            "seuraava", "další", "tovább", "înainte", "επόμενο", "הבא",
            "次へ", "次へ進む", "다음", "계속", "下一步", "继续", "繼續",
            "अर्को", "पुढे", "அடுத்து", "తదుపరి", "આગળ", "ਅੱਗੇ", "ಮುಂದೆ", "അടുത്തത്", "ඉදිරියට", "ရှေ့သို့", "បន្ទាប់"
        )

        private val NEXT_CONFIRM_TEXTS = NEXT_TEXTS + listOf(
            "confirm", "submit", "নিশ্চিত করুন", "पुष्टि करें", "konfirmasi", "confirmar",
            "confirmer", "bestätigen", "conferma", "onayla", "xác nhận", "ยืนยัน", "تأكيد", "подтвердить"
        )

        private val SIGNUP_SUBMIT_TEXTS = listOf(
            "sign up", "create account", "submit", "সাইন আপ", "সাইনআপ", "অ্যাকাউন্ট তৈরি করুন",
            "साइन अप", "daftar", "registrarte", "s'inscrire", "s’inscrire", "cadastrar", "cadastre-se",
            "registrieren", "iscriviti", "kaydol", "đăng ký", "สมัคร", "تسجيل", "регистрация",
            "سائن اپ", "ثبت نام", "登録", "가입", "註冊", "注册"
        )

        private val AGREE_TEXTS = listOf(
            "i agree", "agree", "আমি সম্মত", "সম্মত", "मैं सहमत हूँ", "सहमत",
            "متفق ہوں", "موافقم", "saya setuju", "setuju", "sumasang-ayon",
            "acepto", "j’accepte", "j'accepte", "concordo", "ich stimme zu",
            "accetto", "kabul ediyorum", "tôi đồng ý", "ฉันตกลง", "أوافق",
            "согласен", "принимаю", "погоджуюся", "zgadzam się", "akkoord",
            "동의", "同意", "同意する", "অ্যাগ্রি"
        )

        private val NOT_NOW_TEXTS = listOf(
            "not now", "এখন নয়", "এখন নয়", "अभी नहीं", "ابھی نہیں", "الان نه",
            "nanti saja", "bukan sekarang", "hindi ngayon", "ahora no", "pas maintenant",
            "agora não", "jetzt nicht", "non ora", "şimdi değil", "không phải bây giờ", "lúc khác",
            "ไม่ใช่ตอนนี้", "ليس الآن", "не сейчас", "не зараз", "nie teraz", "niet nu",
            "inte nu", "ikke nå", "ikke nu", "ei nyt", "nyní ne", "most nem",
            "nu acum", "όχι τώρα", "לא עכשיו", "後で", "나중에", "以后再说", "現在不要"
        )

        private val SKIP_ONLY_TEXTS = listOf(
            "skip", "এড়িয়ে যান", "এড়িয়ে যান", "ছাড়ুন", "छोड़ें", "स्किप", "چھوڑیں",
            "lewati", "langkau", "laktawan", "omitir", "saltar", "ignorer", "passer",
            "pular", "überspringen", "salta", "atla", "bỏ qua", "ข้าม", "تخطي",
            "пропустить", "pomiń", "overslaan", "hoppa över", "スキップ", "건너뛰기", "跳过", "略過"
        )

        private val SAVE_BUTTON_WORDS = listOf(
            "save", "সেভ", "সেভ করুন", "সংরক্ষণ", "सहेजें", "simpan", "guardar",
            "enregistrer", "salvar", "speichern", "salva", "kaydet", "lưu", "บันทึก", "حفظ", "сохранить"
        )

        private val CONTINUE_ALLOW_TEXTS = listOf(
            "continue", "allow", "চালিয়ে যান", "চালিয়ে যান", "অনুমতি দিন", "अनुमति दें",
            "lanjutkan", "continuar", "continuer", "weiter", "متابعة", "סماح"
        )

        private val PERMISSION_DENY_WORDS = listOf(
            "don't allow", "dont allow", "do not allow", "deny", "refuse", "reject",
            "অনুমতি দেবেন না", "বাতিল", "अनुमति न दें", "अस्वीकार", "tolak", "jangan izinkan",
            "no permitir", "ne pas autoriser", "refuser", "não permitir", "nicht zulassen",
            "non consentire", "izin verme", "từ chối", "ไม่อนุญาต", "عدم السماح", "رفض",
            "запретить", "відхилити", "許可しない", "허용 안 함", "不允许", "拒絕"
        )

        private val PERMISSION_ALLOW_WORDS = listOf(
            "while using the app", "only this time", "allow", "অনুমতি দিন", "अनुमति दें",
            "izinkan", "permitir", "autoriser", "zulassen", "consenti", "izin ver", "cho phép",
            "อนุญาต", "سماح", "разрешить", "дозволити", "許可", "허용", "允许", "允許"
        )

        private val USE_MOBILE_TEXTS = listOf(
            "sign up with mobile number", "sign up with phone", "use mobile number", "mobile number instead",
            "মোবাইল নম্বর দিয়ে সাইন আপ করুন", "মোবাইল নম্বর দিয়ে সাইন আপ করুন", "মোবাইল নম্বর ব্যবহার করুন",
            "मोबाइल नंबर से साइन अप करें", "daftar dengan nomor ponsel", "mendaftar dengan nombor mudah alih",
            "registrarte con tu número de celular", "s’inscrire avec un numéro de mobile", "s'inscrire avec un numéro",
            "cadastre-se com o número de celular", "التسجيل برقم الهاتف المحمول", "đăng ký bằng số di động",
            "зарегистрироваться по номеру телефона", "cep telefonu numarasıyla kaydol"
        )

        private val SET_OK_TEXTS = listOf(
            "set", "ok", "done", "সেট", "সেট করুন", "ঠিক আছে", "সম্পন্ন",
            "सेट करें", "ठीक", "हो गया", "tetapkan", "selesai", "establecer", "aceptar", "listo",
            "définir", "terminé", "definir", "festlegen", "fertig", "imposta", "fine",
            "ayarla", "tamam", "đặt", "xong", "ตั้งค่า", "ตกลง", "تعيين", "موافق", "تم",
            "установить", "готово", "設定", "完了", "설정", "확인", "确定", "設定", "完成"
        )

        private val YES_CONFIRM_WORDS = listOf(
            "yes", "ok", "confirm", "হ্যাঁ", "ঠিক আছে", "নিশ্চিত করুন", "हाँ", "ठीक",
            "ya", "sí", "oui", "sim", "ja", "sì", "evet", "có", "ใช่", "نعم", "да", "はい", "예", "是"
        )

        private val NAME_SCREEN_KEYWORDS = listOf(
            "what's your name", "whats your name", "first name", "surname", "last name", "full name",
            "তোমার নাম কী", "আপনার নাম কী", "প্রথম নাম", "পদবি", "শেষ নাম", "পুরো নাম",
            "आपका नाम क्या है", "पहला नाम", "अंतिम नाम", "उपनाम",
            "apa nama anda", "nama depan", "nama belakang",
            "cuál es tu nombre", "cuál es tu apellido", "primer nombre",
            "quel est votre nom", "prénom", "nom de famille",
            "qual é o seu nome", "primeiro nome", "sobrenome",
            "wie heißt du", "vorname", "nachname",
            "come ti chiami", "adın ne", "adın", "soyadın", "soyad",
            "bạn tên là gì", "tên của bạn",
            "คุณชื่ออะไร", "นามสกุล",
            "ما اسمك", "الاسم الأول", "اسم العائلة",
            "как вас зовут", "фамилия",
            "お名前", "性名", "이름을 입력", "你的名字", "请输入姓名"
        )

        private val BIRTHDAY_SCREEN_KEYWORDS = listOf(
            "what's your birthday", "birthday", "date of birth", "enter your birthday",
            "জন্মতারিখ", "জন্মদিন", "जन्मदिन", "जन्म तिथि", "تاریخ پیدائش", "تاریخ تولد",
            "tanggal lahir", "tarikh lahir", "fecha de nacimiento", "cumpleaños",
            "date de naissance", "quelle est votre date de naissance", "définir la date",
            "data de nascimento", "geburtsdatum", "data di nascita",
            "doğum tarihi", "ngày sinh", "วันเกิด", "تاريخ الميلاد",
            "дата рождения", "день рождения", "生年月日", "생일", "出生日期", "生日"
        )

        private val AGE_PROMPT_KEYWORDS = listOf(
            "enter your age", "how old are you", "use age", "what's your age", "whats your age", "your age", "type your age", "enter age",
            "বয়স লিখুন", "বয়স লিখুন", "আপনার বয়স কত", "আপনার বয়স কত", "বয়স ব্যবহার করুন", "বয়স ব্যবহার করুন", "আপনার বয়স", "আপনার বয়স",
            "अपनी उम्र दर्ज करें", "masukkan usia", "umur anda",
            "ingresa tu edad", "âge", "quel âge avez-vous", "idade", "alter", "età", "yaş", "tuổi", "อายุ", "عمرك", "возраст"
        )

        private val AGE_CONFIRM_KEYWORDS = listOf(
            "use this birthday", "are you sure you were born", "এই জন্মতারিখ", "জন্মসাল নিশ্চিত"
        )

        private val GENDER_SCREEN_KEYWORDS = listOf(
            "what's your gender", "what is your gender", "gender",
            "quel est votre genre", "quel est votre sexe", "votre genre", "sexe",
            "লিঙ্গ", "জেন্ডার", "আপনার লিঙ্গ", "लिंग", "جنس", "جنسیت",
            "jenis kelamin", "jantina", "género", "sexo", "genre", "gênero",
            "geschlecht", "genere", "cinsiyet", "giới tính", "เพศ", "الجنس", "пол", "性別", "성별"
        )

        private val FEMALE_WORDS = listOf(
            "female", "woman", "নারী", "মহিলা", "স্ত্রী", "महिला", "स्त्री",
            "عورت", "خاتون", "زن", "perempuan", "wanita", "babae",
            "mujer", "femme", "feminino", "weiblich", "donna", "femmina",
            "kadın", "nữ", "ผู้หญิง", "أنثى", "женский", "женщина", "жіноча",
            "kobieta", "vrouw", "kvinna", "kvinne", "kvinde", "nainen",
            "žena", "nő", "femeie", "γυναίκα", "נקבה", "mwanamke", "vroulik",
            "பெண்", "మహిళ", "સ્ત્રી", "ਔਰਤ", "ಮಹಿಳೆ", "സ്ത്രീ", "ස්ත්‍රී", "အမျိုးသမီး", "ស្រី",
            "女", "女性", "여", "여성"
        )

        private val MALE_WORDS = listOf(
            "male", "man", "পুরুষ", "ছেলে", "পুরুষ মানুষ", "पुरुष",
            "مرد", "آدمی", "laki-laki", "pria", "lelaki", "lalaki",
            "hombre", "masculino", "homme", "männlich", "uomo", "maschio",
            "erkek", "nam", "ผู้ชาย", "ذكر", "мужской", "мужчина", "чоловіча",
            "mężczyzna", "man", "mand", "mies", "muž", "férfi", "bărbat",
            "άνδρας", "זכר", "mwanamume", "manlik",
            "ஆண்", "పురుషుడు", "પુરુષ", "ਪੁਰਸ਼", "ಪುರುಷ", "പുരുഷൻ", "පුරුෂ", "အမျိုးသား", "ប្រុស",
            "男", "男性", "남", "남성"
        )

        private val MOBILE_SCREEN_KEYWORDS = listOf(
            "what's your mobile number", "mobile number", "phone number", "enter your mobile",
            "মোবাইল নম্বর", "মোবাইল নাম্বার", "ফোন নম্বর", "ফোন নাম্বার",
            "मोबाइल नंबर", "फ़ोन नंबर", "موبائل نمبر", "شماره موبایل",
            "nomor ponsel", "nomor telepon", "nombor telefon", "numero ng mobile",
            "número de celular", "número de teléfono", "numéro de mobile", "numéro de téléphone",
            "número de celular", "handynummer", "telefonnummer", "numero di cellulare",
            "cep telefonu numarası", "số di động", "số điện thoại", "หมายเลขโทรศัพท์", "เบอร์มือถือ",
            "رقم الهاتف المحمول", "رقم الهاتف", "номер телефона", "номер мобильного",
            "携帯電話番号", "휴대폰 번호", "手机号", "手機號碼"
        )

        private val EMAIL_SCREEN_KEYWORDS = listOf(
            "what's your email", "email address", "ইমেইল", "ই-মেইল", "ईमेल",
            "alamat email", "correo electrónico", "adresse e-mail", "e-mail", "البريد الإلكتروني"
        )

        private val PASSWORD_SCREEN_KEYWORDS = listOf(
            "create a password", "password", "পাসওয়ার্ড", "পাসওয়ার্ড", "পাসওয়ার্ড তৈরি করুন",
            "पासवर्ड", "पासवर्ड बनाएं", "پاس ورڈ", "رمز عبور",
            "kata sandi", "kata laluan", "contraseña", "mot de passe", "senha",
            "passwort", "parola", "şifre", "mật khẩu", "รหัสผ่าน", "كلمة السر", "пароль",
            "パスワード", "비밀번호", "密码", "密碼"
        )

        private val OTP_SCREEN_KEYWORDS = listOf(
            "confirmation code", "enter the code", "5-digit code", "6-digit code", "confirm your account",
            "didn't get the code", "send code again", "enter confirmation code",
            "নিশ্চিতকরণ কোড", "কোড লিখুন", "কোড দিন", "অ্যাকাউন্ট নিশ্চিত করুন", "কোড পাননি",
            "पुष्टिकरण कोड", "कोड दर्ज करें", "تصدیقی کوڈ", "کد تایید",
            "kode konfirmasi", "masukkan kode", "kod pengesahan", "código de confirmación",
            "code de confirmation", "código de confirmação", "bestätigungscode",
            "codice di conferma", "onay kodu", "mã xác nhận", "รหัสยืนยัน", "رمز التأكيد",
            "код подтверждения", "認証コード", "확인 코드", "验证码", "確認碼"
        )

        private val TERMS_SCREEN_KEYWORDS = listOf(
            "agree to facebook", "agree to meta", "terms and policies", "terms of service",
            "privacy policy", "cookies policy", "finish signing up",
            "শর্তাবলি", "নীতিমালা", "শর্তাবলী", "नियम और नीतियां", "ketentuan", "términos", "conditions", "termos"
        )

        private val SAVE_LOGIN_KEYWORDS = listOf(
            "save your login info", "save login info", "লগইন তথ্য সেভ", "লগইন তথ্য সংরক্ষণ",
            "लॉगिन जानकारी सहेजें", "simpan info login", "guardar tu información", "enregistrer vos informations"
        )

        private val ONBOARDING_SKIP_KEYWORDS = listOf(
            "add a profile picture", "add profile picture", "turn on contacts", "sync contacts",
            "upload contacts", "find your phone contacts", "add your friends", "find your friends",
            "find friends", "turn on notifications", "turn on sms", "sms in messenger",
            "default sms app", "people you may know", "save contacts",
            "প্রোফাইল ছবি যোগ", "কনট্যাক্টস চালু", "বন্ধু যোগ", "প্রোফাইল পিকচার"
        )

        private val PRE_PERMISSION_KEYWORDS = listOf(
            "allow facebook to access", "allow messenger to access", "access your contacts",
            "make and manage phone calls", "make calls"
        )

        private val SMS_CHANNEL_KEYWORDS = listOf(
            "send code via sms", "get code via sms", "confirm via sms",
            "text message (sms)", "via sms", "sms code", "send sms",
            "এসএমএসের মাধ্যমে", "এসএমএস দিয়ে", "এসএমএস দিয়ে"
        )

        private val TRY_ANOTHER_WAY_TEXTS = listOf(
            "try another way", "choose another way", "confirm another way",
            "more options", "অন্যভাবে চেষ্টা করুন", "অন্য উপায়"
        )

        private val LOGIN_EXCLUDE_KEYWORDS = listOf(
            "forgotten password", "forgot password", "already have an account", "পাসওয়ার্ড ভুলে গেছেন",
            "ইতিমধ্যেই একটি অ্যাকাউন্ট", "lupa kata sandi", "mot de passe oublié", "olvidaste tu contraseña"
        )

        private val HOME_FEED_KEYWORDS = listOf(
            "what's on your mind", "মনে কী আছে", "create story", "স্টোরি তৈরি করুন", "your story"
        )

        private val MESSENGER_HOME_KEYWORDS = listOf(
            "chats", "চ্যাটস", "চ্যাট"
        )

        private val NEGATIVE_KEYWORDS = listOf(
            "already have", "log in", "login", "forgotten password", "forgot password", "learn more",
            "লগ ইন", "ইতিমধ্যেই", "sign up with email", "ইমেইল দিয়ে", "ইমেইল দিয়ে"
        )

        private val SECONDARY_SKIP_PHRASES = listOf(
            "sign up with", "already have", "forgotten", "back", "cancel", "বাতিল", "ফিরে যান"
        )

        private val COMMON_FIELD_PLACEHOLDERS = listOf(
            "first name", "last name", "surname", "full name", "mobile number", "phone number",
            "mobile number or email", "enter mobile number", "new password",
            "enter your first name", "enter your last name", "enter your name",
            "age", "your age", "enter age", "enter your age", "birthday", "date of birth",
            "password", "email", "প্রথম নাম", "পদবি", "শেষ নাম", "আপনার নাম",
            "বয়স", "বয়স", "মোবাইল নম্বর", "পাসওয়ার্ড", "পাসওয়ার্ড"
        )

        private val MOBILE_FIELD_HINTS = listOf(
            "mobile", "phone", "মোবাইল", "ফোন", "নাম্বার", "নম্বর", "tel"
        )
    }
}

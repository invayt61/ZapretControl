package io.github.dovecoteescapee.byedpi.activities

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.*
import android.net.*
import android.os.Build
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.setPadding
import androidx.lifecycle.lifecycleScope
import io.github.dovecoteescapee.byedpi.BuildConfig
import io.github.dovecoteescapee.byedpi.R
import io.github.dovecoteescapee.byedpi.core.*
import io.github.dovecoteescapee.byedpi.data.*
import io.github.dovecoteescapee.byedpi.services.*
import io.github.dovecoteescapee.byedpi.utility.getPreferences
import kotlinx.coroutines.*
import kotlin.math.roundToInt
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    private val pref by lazy { getPreferences() }
    private val pixel by lazy { ResourcesCompat.getFont(this, R.font.pixel) ?: Typeface.MONOSPACE }
    private val black = Color.BLACK
    private val white = Color.WHITE
    private val yellow = Color.rgb(255, 252, 193)
    private val bg by lazy {
        val tile = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        tile.eraseColor(white)
        tile.setPixel(0, 0, black)
        tile.setPixel(1, 1, black)
        BitmapDrawable(resources, tile).apply {
            isFilterBitmap = false
            setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }
    }
    private val labels = listOf("Управление", "Стратегии", "Настройки", "Проверка", "Telegram", "Справка")
    private val icons = listOf(R.drawable.zc_computer, R.drawable.zc_profiles, R.drawable.zc_mixer,
        R.drawable.zc_loupe, R.drawable.zc_plane, R.drawable.zc_journal)
    private val tips = listOf("Для запуска нажми «Включить».", "У каждой сети своя стратегия.",
        "Нажми на значок лупы для проверки.", "Крестик закроет только это окно.")
    private var tip = 0
    private var page = 0
    private var type: String? = null
    private fun otherVpn() = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    private var checking = false
    private var results = emptyList<Pair<String, String>>()
    private var testJob: Job? = null
    private var selectedNetwork = NetworkPlan.WIFI
    private var waitingForConsent = false
    private lateinit var screen: LinearLayout
    private lateinit var scroll: ScrollView
    private var shown = false
    private val vpnResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        waitingForConsent = false
        if (it.resultCode == RESULT_OK) ServiceManager.start(this, Mode.VPN)
        else toast("Подключение отменено. Сеть не изменена.")
        paintPage()
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { paintPage() }
    private val events = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != TELEGRAM_STARTED_BROADCAST && intent.action != TELEGRAM_STOPPED_BROADCAST) {
                clearChecks()
            }
            if (shown) paintPage()
        }
    }
    private val networks = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = updateNetwork()
        override fun onLost(network: Network) = updateNetwork()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = updateNetwork()
    }
    private fun updateNetwork() = runOnUiThread {
        if (shown) {
            val current = NetworkPlan.current(cm)
            if (type != current) {
                type = current
                clearChecks()
                paintPage()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val state = savedInstanceState
        page = state?.getInt("page") ?: 0
        selectedNetwork = state?.getString("network") ?: NetworkPlan.current(cm) ?: NetworkPlan.WIFI
        val root = FrameLayout(this).apply { setBackgroundColor(black); setPadding(dp(4)) }
        scroll = ScrollView(this).apply {
            background = bg
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        screen = column()
        scroll.addView(screen, ViewGroup.LayoutParams(-1, -2))
        root.addView(scroll)
        setContentView(root)
        ContextCompat.registerReceiver(this, events, IntentFilter().apply {
            listOf(STARTED_BROADCAST, STOPPED_BROADCAST, FAILED_BROADCAST, ByeDpiVpnService.CHANGED,
                TELEGRAM_STARTED_BROADCAST, TELEGRAM_STOPPED_BROADCAST).forEach { addAction(it) }
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (page > 0) open(0) else finish()
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("page", page)
        outState.putString("network", selectedNetwork)
        super.onSaveInstanceState(outState)
    }
    override fun onStart() {
        super.onStart()
        shown = true
        type = NetworkPlan.current(cm)
        cm.registerDefaultNetworkCallback(networks)
        paintPage()
    }
    override fun onStop() {
        shown = false
        cm.unregisterNetworkCallback(networks)
        super.onStop()
    }
    override fun onDestroy() {
        unregisterReceiver(events)
        super.onDestroy()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_SHORT).show()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun LinearLayout.put(view: View, weight: Float = 0f, top: Int = 0, side: Int = 0, h: Int = -2) {
        val width = if (orientation == LinearLayout.VERTICAL) -1 else if (weight > 0f) 0 else -2
        addView(view, LinearLayout.LayoutParams(width, if (h >= 0) dp(h) else h, weight).apply {
            setMargins(dp(side), dp(top), dp(side), 0)
        })
    }
    private fun box(fill: Int = white, radius: Int = 0, line: Int = 2) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(line), black)
    }
    private fun label(value: String, size: Int = 16, bold: Boolean = false, regular: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(black)
            setTypeface(if (regular) Typeface.DEFAULT else pixel, if (bold) Typeface.BOLD else Typeface.NORMAL)
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
        }

    private fun image(res: Int, size: Int) = ImageView(this).apply {
        setImageResource(res)
        (drawable as? BitmapDrawable)?.isFilterBitmap = false
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private fun View.action(block: () -> Unit) {
        isFocusable = true
        setOnClickListener {
            if (Build.VERSION.SDK_INT < 26 || android.animation.ValueAnimator.areAnimatorsEnabled()) {
                alpha = 0.6f
                animate().alpha(1f).setDuration(125).start()
            }
            block()
        }
    }
    private fun button(value: String, primary: Boolean = false, small: Boolean = false, block: () -> Unit) =
        label(value, if (small) 15 else 18, primary).apply {
            gravity = Gravity.CENTER
            setPadding(dp(if (small) 10 else 14), dp(6), dp(if (small) 10 else 14), dp(7))
            minimumHeight = dp(if (small) 42 else 48)
            setTextColor(if (primary) white else black)
            background = RippleDrawable(android.content.res.ColorStateList.valueOf(0x66909090),
                box(if (primary) black else white, 5), null)
            action(block)
        }

    private fun open(id: Int) {
        if (id == 1) selectedNetwork = type?.takeIf { it != NetworkPlan.OTHER } ?: NetworkPlan.WIFI
        page = id
        paintPage(true)
        scroll.scrollTo(0, 0)
    }

    private fun paintPage(animate: Boolean = false) {
        screen.removeAllViews()
        val bar = row().apply {
            background = box(white, 0, 1)
            setPadding(dp(10), 0, dp(9), 0)
            addView(image(R.drawable.zc_logo, 23))
            put(label("Zapret Control", 18, true).apply { action { open(0) } }, 1f, side = 7)
            put(label(if (type == null && otherVpn()) "Другой VPN" else NetworkPlan.label(type), 13).apply { action { open(1) } })
        }
        screen.put(bar, h = 42)

        if (page <= 0) {
            for (first in listOf(0, 3)) {
                val line = row()
                for (id in first until first + 3) {
                    val shortcut = column().apply {
                        gravity = Gravity.CENTER
                        addView(image(icons[id], 54))
                        addView(label(labels[id], 15).apply {
                            setPadding(dp(3), 0, dp(3), dp(2))
                            setBackgroundColor(white)
                            gravity = Gravity.CENTER
                        }, LinearLayout.LayoutParams(-2,-2).apply { topMargin = dp(6) })
                        contentDescription = labels[id]
                        action { open(id) }
                    }
                    line.put(shortcut, 1f)
                }
                screen.put(line, top = 14)
            }
        }
        if (page >= 0) {
            val frame = column().apply { background = box(); setPadding(dp(2)) }
            val title = row().apply {
                setPadding(dp(4), 0, dp(4), 0)
                val stripes = object : View(this@MainActivity) {
                    private val ink = Paint().apply { color = black; strokeWidth = dp(1).toFloat() }
                    override fun onDraw(canvas: Canvas) {
                        for (i in -2..2) {
                            val y = height / 2f + i * dp(4)
                            canvas.drawLine(0f, y, width.toFloat(), y, ink)
                        }
                    }
                }
                val strip = FrameLayout(this@MainActivity).apply {
                    addView(stripes)
                    addView(label(labels[page], 18, true).apply {
                        setBackgroundColor(white)
                        setPadding(dp(9), 0, dp(9), dp(2))
                    }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                    addView(label("×", 20, true, true).apply {
                        background = box(white, 0, 1)
                        gravity = Gravity.CENTER
                        setPadding(0, 0, 0, dp(2))
                    }, FrameLayout.LayoutParams(dp(23),dp(23), Gravity.CENTER_VERTICAL))
                    addView(View(this@MainActivity).apply {
                        contentDescription = "Закрыть окно"
                        action { open(if (page == 0) -1 else 0) }
                    },FrameLayout.LayoutParams(dp(46),-1))
                }
                put(strip, 1f, h = 38)
            }
            frame.put(title)
            frame.put(View(this).apply { setBackgroundColor(black) }, h = 2)
            val content = column().apply { setPadding(dp(14), dp(12), dp(14), dp(15)) }
            when (page) {
                0 -> home(content)
                1 -> strategies(content)
                2 -> settings(content)
                3 -> diagnostics(content)
                4 -> telegram(content)
                5 -> info(content)
            }
            frame.put(content)
            screen.put(frame, top = if (page == 0) 23 else 14, side = 12)
            if (animate && (Build.VERSION.SDK_INT < 26 || android.animation.ValueAnimator.areAnimatorsEnabled())) {
                frame.scaleX = .96f
                frame.scaleY = .96f
                frame.animate().scaleX(1f).scaleY(1f).setDuration(165).start()
            }
        }
        screen.put(Space(this), weight = 1f, h = 0)
        val footer = row().apply {
            setPadding(dp(10), dp(20), dp(10), dp(12))
            val hint = when (page) {
                0 -> if (!ByeDpiVpnService.enabled) tips[tip] else "Проверить доступ можно через лупу."
                -1 -> "Выбери значок на рабочем столе."
                1 -> "Настройки Wi-Fi и SIM сохраняются отдельно."
                2 -> "Для экономии заряда оставь автоподбор с памятью."
                3 -> "Тест проверяет HTTPS. Видео и звонки проверь отдельно."
                4 -> "После запуска подтверди подключение в Telegram."
                else -> "Zapret Control  " + BuildConfig.VERSION_NAME
            }
            put(label(hint, 15).apply { background = box(yellow, 5, 1); setPadding(dp(10)) },1f,side=4)
            addView(image(R.drawable.zc_buddy, 59))
            if (page == 0 && !ByeDpiVpnService.enabled) action { tip = (tip + 1) % tips.size; paintPage() }
        }
        screen.put(footer)
    }
    private fun LinearLayout.note(text: String, top: Int = 8) {
        put(label(text, 14, regular = true).apply { setTextColor(0xff3d3d3d.toInt()) }, top = top)
    }

    private fun LinearLayout.rule() = put(View(this@MainActivity).apply { setBackgroundColor(black) }, top = 13, h = 1)

    private fun home(body: LinearLayout) = with(body) {
        val enabled = ByeDpiVpnService.enabled
        val network = ByeDpiVpnService.activeType ?: type
        val policy = network?.let { NetworkPlan.policy(pref, it) } ?: NetworkPlan.AUTO
        val profile = when {
            network == null && otherVpn() -> "Включён другой VPN"
            network == null -> "Нет прямого подключения"
            enabled && !ByeDpiVpnService.selecting -> NetworkPlan.name(NetworkPlan.profile(pref, network).id)
            else -> NetworkPlan.name(policy)
        }
        put(row().apply {
            addView(image(icons[0], 41))
            put(column().apply {
                put(label(ByeDpiVpnService.message, 19, true))
                put(label(profile, 15, regular = true).apply { paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG }, top = 3)
            }, 1f, side = 9)
            put(label("›", 24, regular = true))
            action { open(1) }
        })
        rule()
        put(row().apply {
            addView(image(icons[4], 41))
            put(column().apply {
                put(label("Telegram", 18, true))
                put(label(if (TelegramProxyService.running) "Прокси включён" else "Прокси выключен", 13, regular = true))
            }, 1f, side = 9)
            put(button("Открыть", small = true) { open(4) })
        }, top = 12)
        put(button(if (enabled) "Остановить" else if (waitingForConsent) "Ожидаю разрешения…" else "Включить",
            primary = true) { toggle() }.apply { isEnabled = !waitingForConsent }, top = 16)
        put(label("Локальный VPN  /  без root", 14).apply { gravity = Gravity.CENTER }, top = 8)
    }

    private fun toggle() {
        if (ByeDpiVpnService.enabled) {
            ServiceManager.stop(this)
            return
        }
        if (waitingForConsent) return
        val consent = VpnService.prepare(this)
        if (consent == null) ServiceManager.start(this, Mode.VPN)
        else {
            waitingForConsent = true
            vpnResult.launch(consent)
        }
    }

    private fun strategies(body: LinearLayout) = with(body) {
        put(row().apply {
            listOf(NetworkPlan.WIFI, NetworkPlan.MOBILE).forEach { kind ->
                put(button(if (kind == NetworkPlan.WIFI) "Wi-Fi" else "Мобильная",
                    selectedNetwork == kind, true) { selectedNetwork = kind; paintPage() }, 1f, side = 2)
            }
        })
        val selected = NetworkPlan.policy(pref, selectedNetwork)
        val choices = listOf(NetworkPlan.AUTO, "youtube", "balanced", "split", "automatic")
        put(label("Стратегия сети", 17, true), top = 16)
        choices.forEach { id ->
            val active = selected == id
            val choice = label((if (active) "[×]  " else "[  ]  ") + NetworkPlan.name(id), 17, active).apply {
                minimumHeight = dp(45)
                action {
                    if (id == selected) return@action
                    pref.edit().putString(NetworkPlan.policyKey(selectedNetwork),id).apply()
                    if (type == selectedNetwork) restartIfOn()
                    paintPage()
                }
            }
            put(choice)
        }
        rule()
        val saved = pref.getString("last_profile_$selectedNetwork", null)
        if (selected == NetworkPlan.AUTO) {
            note(if (saved != null && NetworkPlan.cached(pref, selectedNetwork))
                "Последняя проверенная стратегия — «" + NetworkPlan.name(saved) + "»."
            else "При запуске проверим YouTube, Discord и Google. Подходящий вариант запомним на 12 часов.")
            put(button("Подобрать заново", small = true) {
                pref.edit().remove("verified_$selectedNetwork").remove("last_profile_$selectedNetwork")
                    .remove(StoredStrategy.preferenceKey(selectedNetwork)).apply()
                if (type == selectedNetwork && ByeDpiVpnService.enabled) {
                    restartIfOn()
                    open(0)
                } else {
                    toast("Подбор начнётся при подключении к этой сети.")
                    paintPage()
                }
            }, top = 12)
        } else note("Ручной выбор применяется сразу для этой сети. Чтобы вернуть автоматическое переключение стратегий, выбери «Автоподбор».")
        put(button("Готово", true) { open(0) }, top = 15)
    }

    private fun restartIfOn() {
        if (ByeDpiVpnService.enabled && VpnService.prepare(this) == null) ServiceManager.start(this, Mode.VPN)
    }

    private fun settings(body: LinearLayout) = with(body) {
        put(label("Соединение", 18, true))
        fun option(key: String, title: String, initial: Boolean, help: String) {
            val value = pref.getBoolean(key, initial)
            put(label((if (value) "[×]  " else "[  ]  ") + title, 16, true).apply {
                minimumHeight = dp(45)
                action {
                    pref.edit().putBoolean(key, !value).apply()
                    restartIfOn()
                    paintPage()
                }
            }, top = 6)
            note(help, 0)
        }
        option("block_quic", "Переводить QUIC на TCP", true, "Блокирует UDP на порту 443. Отключи, если это мешает звонкам или видео.")
        option("ipv6_enable", "Поддержка IPv6", false, "Включи для сетей, где доступен IPv6. По умолчанию VPN работает через IPv4.")
        rule()
        put(label("DNS", 18, true), top = 12)
        val dns = pref.getString("dns_ip", "1.1.1.1")
        put(row().apply {
            listOf("1.1.1.1","").forEach { ip ->
                put(button(ip.ifEmpty { "Сетевой" }, dns == ip, true) {
                    if (ip != dns) {
                        pref.edit().putString("dns_ip", ip).apply()
                        restartIfOn()
                        paintPage()
                    }
                }, 1f, side = 2)
            }
        }, top = 8)
        note("По умолчанию для приложений используется DNS Cloudflare. «Сетевой» оставляет DNS текущего подключения.")
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            put(button("Разрешить уведомления", small = true) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }, top = 12)
        }
        put(button("Готово", true) { open(0) }, top = 15)
    }

    private fun telegram(body: LinearLayout) = with(body) {
        val running = TelegramProxyService.running
        put(label(if (running) "Прокси включён" else "Прокси выключен", 19, true))
        note("Отдельное локальное подключение MTProto для Telegram. Включай его только при необходимости.")
        note("Адрес  127.0.0.1  /  порт 1443")
        put(button(if (running) "Остановить прокси" else "Запустить прокси", !running) {
            if (running) ServiceManager.stopTelegram(this@MainActivity)
            else ServiceManager.startTelegram(this@MainActivity)
        }, top = 16)
        if (running) {
            put(button("Подключить Telegram", true) {
                val url = TelegramProxyService.proxyLink ?: return@button
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    .onFailure { toast("Не удалось открыть Telegram.") }
            }, top = 10)
            note("Перед остановкой отключи прокси в Telegram, чтобы клиент не потерял связь.")
        }
        put(button("К управлению", small = true) { open(0) }, top = 15)
    }

    private fun clearChecks() {
        testJob?.cancel()
        checking = false
        results = emptyList()
    }

    private fun diagnostics(body: LinearLayout) = with(body) {
        put(label(NetworkPlan.label(type), 19, true))
        val local = ByeDpiVpnService.enabled
        note(if (local) "Проверка через локальный прокси по HTTPS. Полный путь через системный VPN проверяется из других приложений."
            else "Прямая проверка по HTTPS без локального прокси.")
        results.forEach { (name,status) ->
            rule()
            put(row().apply {
                put(label(name, 16, true), 1f)
                put(label(status, 14, regular = true))
            }, top = 10)
        }
        val allowed = !checking && type != null && !ByeDpiVpnService.selecting
        put(button(if (checking) "Проверяю…" else "Проверить связь", true) { runChecks() }.apply {
            isEnabled = allowed
            alpha = if (allowed) 1f else .52f
        }, top = 17)
        put(button("К управлению", small = true) { open(0) }, top = 10)
    }

    private fun runChecks() {
        val useProxy = ByeDpiVpnService.enabled
        checking = true
        results = emptyList()
        paintPage()
        testJob = lifecycleScope.launch {
            val targets = listOf(
                Triple("YouTube","www.youtube.com","/generate_204"),
                Triple("Discord","discord.com","/api/v10/gateway"),
                Triple("Telegram","telegram.org","/"),
                Triple("Google","www.google.com","/generate_204")
            )
            results = targets.map { (name, host, path) ->
                async(Dispatchers.IO) {
                    val ok = runCatching {
                        if (useProxy) StrategyAutoSelector.request(host, path, NetworkPlan.PORT)
                        else {
                            val http = URL("https://" + host + path).openConnection() as HttpURLConnection
                            try {
                                http.connectTimeout = 4000
                                http.readTimeout = 4000
                                http.instanceFollowRedirects = false
                                if (path == "/generate_204") http.responseCode == 204 else http.responseCode in 200..399
                            } finally { http.disconnect() }
                        }
                    }.getOrDefault(false)
                    name to if (ok) "Доступен" else "Нет ответа"
                }
            }.awaitAll()
            checking = false
            if (shown) paintPage()
        }
    }

    private fun info(body: LinearLayout) = with(body) {
        put(label("Zapret Control  " + BuildConfig.VERSION_NAME, 18, true))
        note("Включи локальный VPN и подтверди запрос Android. После подключения можно свернуть приложение. Смена Wi-Fi и мобильной сети отслеживается автоматически.")
        note("Приложение не меняет внешний IP. Блокировки по адресу и ограничения на стороне самого сервиса могут сохраняться.")
        rule()
        put(label("Питание", 17, true), top = 12)
        note("Проверки запускаются при подборе стратегии или по кнопке. Нет постоянного опроса сети. Для остановки нажми кнопку на главном экране или в уведомлении.")
        rule()
        note("На основе Zapret Direct, ByeDPIAndroid, ByeDPI, hev-socks5-tunnel и TG WS Proxy Android. Код приложения распространяется по GPLv3. Шрифт Pixelify Sans — SIL OFL.")
        put(button("К управлению", true) { open(0) },top = 16)
    }
}

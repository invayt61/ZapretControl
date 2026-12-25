package io.github.invayt61.zapretcontrol.activities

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
import io.github.invayt61.zapretcontrol.BuildConfig
import io.github.invayt61.zapretcontrol.R
import io.github.invayt61.zapretcontrol.core.*
import io.github.invayt61.zapretcontrol.data.*
import io.github.invayt61.zapretcontrol.services.*
import io.github.invayt61.zapretcontrol.utility.getPreferences
import kotlinx.coroutines.*
import kotlin.math.roundToInt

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
    private val labels = listOf("Управление", "Стратегии", "Настройки", "Проверка", "Сеанс", "Справка")
    private val icons = listOf(R.drawable.zc_computer, R.drawable.zc_profiles, R.drawable.zc_mixer,
        R.drawable.zc_loupe, R.drawable.zc_plane, R.drawable.zc_journal)
    private val tips = listOf("Для запуска нажми «Включить».", "У каждой сети своя стратегия.",
        "Нажми на значок лупы для проверки.", "Крестик закроет только это окно.")
    private var tip = 0
    private var page = 0
    private var type: String? = null
    private fun otherVpn() = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    private var checking = false
    private var checkingPages = false
    private var results = emptyList<Pair<String, String>>()
    private var testJob: Job? = null
    private var selectedNetwork = NetworkPlan.WIFI
    private var waitingForConsent = false
    private lateinit var screen: LinearLayout
    private lateinit var scroll: ScrollView
    private var shown = false
    private val vpnResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        waitingForConsent = false
        if (it.resultCode == RESULT_OK) ServiceManager.start(this)
        else toast("Подключение отменено. Сеть не изменена.")
        paintPage()
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { paintPage() }
    private val events = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            clearChecks()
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
            listOf(STARTED_BROADCAST, STOPPED_BROADCAST, LocalVpnService.CHANGED,
                TelegramProxyService.CHANGED).forEach { addAction(it) }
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
                4 -> session(content)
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
                0 -> if (!LocalVpnService.enabled) tips[tip] else "Проверить доступ можно через лупу."
                -1 -> "Выбери значок на рабочем столе."
                1 -> "Настройки Wi-Fi и SIM сохраняются отдельно."
                2 -> "В фоне нет периодических проверок сайтов."
                3 -> "Результат подбора Discord смотри в «Сеансе»."
                4 -> "Статистика хранится только до смены сети."
                else -> "Zapret Control  " + BuildConfig.VERSION_NAME
            }
            put(label(hint, 15).apply { background = box(yellow, 5, 1); setPadding(dp(10)) },1f,side=4)
            addView(image(R.drawable.zc_buddy, 59))
            if (page == 0 && !LocalVpnService.enabled) action { tip = (tip + 1) % tips.size; paintPage() }
        }
        screen.put(footer)
    }
    private fun LinearLayout.note(text: String, top: Int = 8) {
        put(label(text, 14, regular = true).apply { setTextColor(0xff3d3d3d.toInt()) }, top = top)
    }

    private fun LinearLayout.rule() = put(View(this@MainActivity).apply { setBackgroundColor(black) }, top = 13, h = 1)

    private fun home(body: LinearLayout) = with(body) {
        val enabled = LocalVpnService.enabled
        val network = LocalVpnService.activeType ?: type
        val policy = network?.let { NetworkPlan.policy(pref, it) } ?: NetworkPlan.AUTO
        val profile = when {
            network == null && otherVpn() -> "Включён другой VPN"
            network == null -> "Нет прямого подключения"
            else -> NetworkPlan.name(policy)
        }
        put(row().apply {
            addView(image(icons[0], 41))
            put(column().apply {
                put(label(LocalVpnService.message, 19, true))
                put(label(profile, 15, regular = true).apply { paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG }, top = 3)
            }, 1f, side = 9)
            put(label("›", 24, regular = true))
            action { open(1) }
        })
        rule()
        put(row().apply {
            addView(image(icons[4], 41))
            put(column().apply {
                put(label("Сеанс", 18, true))
                put(label(if (enabled) NetworkPlan.label(network) else "Нет подключения VPN", 13, regular = true))
            }, 1f, side = 9)
            put(button("Открыть", small = true) { open(4) })
        }, top = 12)
        put(button(if (enabled) "Остановить" else if (waitingForConsent) "Ожидаю разрешения…" else "Включить",
            primary = true) { toggle() }.apply { isEnabled = !waitingForConsent }, top = 16)
        put(button(if (TelegramProxyService.proxy == null) "Прокси Telegram" else "Прокси Telegram · вкл.",
            small = true) { proxyDialog() }, top = 10)
        if (enabled) put(button("Открыть YouTube", small = true) { videoDialog() }, top = 10)
        put(label("Локальный VPN  /  без root", 14).apply { gravity = Gravity.CENTER }, top = 8)
    }

    private fun proxyDialog() {
        val proxy = TelegramProxyService.proxy
        val service = Intent(this, TelegramProxyService::class.java)
        val cf = pref.getBoolean(TelegramProxyService.MOBILE_OPT_IN, false)
        val plain = cf && pref.getBoolean(TelegramProxyService.WS_OPT_IN, false)
        val cfInfo = when {
            plain -> "Резерв Cloudflare · только SIM · WS без TLS"
            cf -> "Резерв Cloudflare · только SIM · WSS"
            else -> "Резерв Cloudflare выключен"
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this).setTitle("TG WS Proxy")
            .setNegativeButton("Закрыть", null)
        if (proxy == null) {
            dialog.setMessage(listOfNotNull(TelegramProxyService.error,
                "Telegram работает отдельно от VPN. Запусти локальный прокси и подключи его в самом Telegram.",
                "MTProto · 127.0.0.1:${TgWsProxy.PORT}\n$cfInfo").joinToString("\n\n"))
                .setPositiveButton("Запустить") { _, _ ->
                    try { ContextCompat.startForegroundService(this, service) }
                    catch (_: RuntimeException) { toast("Android запретил запуск службы") }
                }
        } else {
            val reply = proxy.lastReply?.let {
                val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(it.timestamp))
                "${it.transport} · $time"
            } ?: "пока нет"
            dialog.setMessage("MTProto · 127.0.0.1:${proxy.localPort}\n" +
                "Последние данные · $reply\n" +
                "Принято от клиента — ${proxy.authenticated.get()}\n" +
                "Подключено WSS — ${proxy.wsReady.get()} · TCP — ${proxy.tcpReady.get()}\n" +
                "Получено от Telegram — ${proxy.received.get()} Б\n" +
                "Последняя ошибка WSS — ${proxy.lastError.ifBlank { "нет" }}\n" +
                "$cfInfo\n" +
                (if (cf) "CF · ${proxy.cfReady.get()}/${proxy.cfAttempts.get()} · ${proxy.cfReceived.get()} Б\n" +
                    (if (plain) "WS 80 · ${proxy.plainReady.get()}/${proxy.plainAttempts.get()} · ${proxy.plainReceived.get()} Б\n" else "") +
                    "Последняя ошибка CF — ${proxy.cfError.ifBlank {
                        if (proxy.cfAttempts.get() > 0 && proxy.cfReady.get() == 0) "нет ответа" else "нет"
                    }}\n" else "") + "\n" +
                "Подтверди подключение в Telegram. Перед остановкой отключи прокси в Telegram.")
                .setPositiveButton("Подключить") { _, _ ->
                    val uri = Uri.parse(TgWsProxy.proxyLink(TelegramProxyService.secret(this)))
                    for (pkg in listOf(TelegramProxyService.CLIENT, "org.telegram.messenger.web")) {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))
                            return@setPositiveButton
                        } catch (_: ActivityNotFoundException) { /* try other official build */ }
                        catch (_: SecurityException) { /* do not send the link to an arbitrary app */ }
                    }
                    toast("Не удалось открыть Telegram")
                }.setNeutralButton("Остановить") { _, _ -> stopService(service) }
        }
        dialog.show()
    }

    private fun videoDialog() {
        val link = EditText(this).apply {
            hint = "https://youtu.be/…"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            isSaveEnabled = false
            filters = arrayOf(android.text.InputFilter.LengthFilter(2048))
        }
        val browser = CheckBox(this).apply {
            text = "В браузере вместо приложения"
            isChecked = false
        }
        val panel = column().apply {
            setPadding(dp(22), dp(10), dp(22), dp(5))
            put(label("Вставь ссылку на ролик. По умолчанию откроется приложение YouTube.", 15, regular = true))
            put(link, top = 5)
            put(browser, top = 6)
            put(label("«Таймер» открывает трёхминутное видео без звука для проверки воспроизведения.", 14, regular = true), top = 8)
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Открыть YouTube")
            .setView(panel)
            .setNeutralButton("Таймер") { _, _ -> showVideo(YouTubeLink.SAMPLE, browser.isChecked) }
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Открыть", null)
            .show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val url = YouTubeLink.mobile(link.text.toString())
            if (url == null) link.error = "Нужна ссылка HTTPS на видео YouTube"
            else { dialog.dismiss(); showVideo(url, browser.isChecked) }
        }
    }

    private fun showVideo(url: String, browser: Boolean) {
        if (!LocalVpnService.enabled || LocalVpnService.engine == null) {
            toast("Дождись подключения VPN")
            return
        }
        if (!browser) {
            val video = Intent(Intent.ACTION_VIEW, Uri.parse(url).buildUpon().authority("www.youtube.com").build())
                .setPackage("com.google.android.youtube")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            try {
                startActivity(video)
            } catch (_: ActivityNotFoundException) {
                toast("YouTube недоступен. Выбери открытие в браузере.")
            } catch (_: SecurityException) {
                toast("Android запретил запуск YouTube")
            }
            return
        }
        // Resolve an ordinary web link without starting it. Pin the real link to a browser
        // so Android's verified YouTube handler cannot take it back to the native client.
        val generic = Intent(Intent.ACTION_VIEW, Uri.parse("https://browser.invalid/"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val flags = android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
        val browsers = packageManager.queryIntentActivities(generic, flags)
            .map { it.activityInfo.packageName }.distinct()
        val preferred = packageManager.resolveActivity(generic, flags)?.activityInfo?.packageName
        val options = browsers.sortedByDescending { it == preferred }.map {
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(it).addCategory(Intent.CATEGORY_BROWSABLE)
        }
        if (options.isEmpty()) return toast("Не найден браузер для HTTPS")
        try {
            if (options.size == 1 || preferred in browsers) startActivity(options.first())
            else startActivity(Intent.createChooser(options.first(), "Выбери браузер")
                .putExtra(Intent.EXTRA_INITIAL_INTENTS, options.drop(1).toTypedArray()))
        } catch (_: ActivityNotFoundException) {
            toast("Браузер недоступен")
        } catch (_: SecurityException) {
            toast("Android запретил запуск браузера")
        }
    }

    private fun toggle() {
        if (LocalVpnService.enabled) {
            ServiceManager.stop(this)
            return
        }
        if (waitingForConsent) return
        val consent = VpnService.prepare(this)
        if (consent == null) ServiceManager.start(this)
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
        val choices = listOf(NetworkPlan.AUTO, "records", "tcp", "name", "plain")
        put(label("Стратегия сети", 17, true), top = 16)
        choices.forEach { id ->
            val active = selected == id
            val choice = label((if (active) "[×]  " else "[  ]  ") + NetworkPlan.name(id), 17, active).apply {
                minimumHeight = dp(45)
                action {
                    if (id == selected) return@action
                    pref.edit().putString(NetworkPlan.policyKey(selectedNetwork),id).apply()
                    if (LocalVpnService.activeType == selectedNetwork) {
                        LocalVpnService.engine?.changeMode(id)
                        clearChecks()
                    }
                    paintPage()
                }
            }
            put(choice)
        }
        rule()
        note(when (selected) {
            NetworkPlan.AUTO -> "Если сервер молчит, ядро может один раз повторить начало TLS другим способом. Запросы приложений не дублируются. Смена сети очищает память."
            "tcp" -> "Отправлять первое сообщение тремя частями без изменения записей TLS."
            "plain" -> "Передавать данные без изменения границ записей TLS. Настройки DNS и QUIC по-прежнему действуют."
            else -> "Использовать выбранное разбиение первого сообщения TLS на порту 443. Для остальных протоколов оно не применяется."
        })
        put(button("Готово", true) { open(0) }, top = 15)
    }

    private fun restartIfOn() {
        if (LocalVpnService.enabled && VpnService.prepare(this) == null) ServiceManager.start(this)
    }

    private fun settings(body: LinearLayout) = with(body) {
        put(label("Соединение", 18, true))
        fun option(key: String, title: String, initial: Boolean, help: String) {
            val value = pref.getBoolean(key, initial)
            put(label((if (value) "[×]  " else "[  ]  ") + title, 16, true).apply {
                minimumHeight = dp(45)
                action {
                    val change = pref.edit().putBoolean(key, !value)
                    if (key == TelegramProxyService.MOBILE_OPT_IN && value) {
                        change.remove(TelegramProxyService.WS_OPT_IN).remove(TelegramProxyService.PARTIAL_OPT_IN)
                    }
                    change.apply()
                    if (key == TelegramProxyService.MOBILE_OPT_IN || key == TelegramProxyService.WS_OPT_IN ||
                        key == TelegramProxyService.PARTIAL_OPT_IN)
                        TelegramProxyService.proxy?.resetNetwork()
                    else restartIfOn()
                    paintPage()
                }
            }, top = 6)
            note(help, 0)
        }
        option(TelegramProxyService.MOBILE_OPT_IN, "Telegram · резерв на SIM", false,
            "При сбое прямого соединения использует сторонние узлы Cloudflare из tg-ws-proxy. Узел видит IP и метаданные. На Wi-Fi резерв недоступен.")
        if (pref.getBoolean(TelegramProxyService.MOBILE_OPT_IN, false)) {
            option(TelegramProxyService.WS_OPT_IN, "Telegram · WS на SIM", false,
                "Если порт 443 недоступен, использует для резерва порт 80 без внешнего TLS. MTProto сохраняется. Оператор видит адрес узла и может вмешиваться в соединение.")
            option(TelegramProxyService.PARTIAL_OPT_IN, "Telegram · частичный доступ", false,
                "Пробовать резерв, даже если Android не подтвердил интернет на SIM. Поможет, только если доступен хотя бы один узел. Повторные попытки расходуют трафик.")
        }
        val legacyQuic = pref.getBoolean("block_quic", false)
        option(NetworkPlan.quicKey(NetworkPlan.MOBILE), "Отключить QUIC на SIM", legacyQuic, "Если видео зависает в мобильной сети, попробуй этот режим. Блокирует UDP 443 для всех приложений через VPN на SIM.")
        option(NetworkPlan.quicKey(NetworkPlan.WIFI), "Отключить QUIC на Wi-Fi", legacyQuic, "Блокирует UDP 443 через VPN только в Wi-Fi. При смене сети режим меняется автоматически.")
        option("video_dns", "Уточнять DNS видео", false, "В авторежиме при сбое проверяет имя Googlevideo через DNS Cloudflare по HTTPS. До 4 запросов в минуту, до двух TLS-проверок на имя. Только с DNS 1.1.1.1 без фиксированного частного DNS.")
        option("auto_discord", "Автоподбор Discord", false, "При запуске и смене сети в авторежиме проверяет до пяти адресов discord.com. До 320 КиБ данных страниц за один подбор, до двух подборов за 10 минут на тип сети.")
        option("adaptive_address", "Выбор адреса", true, "В авторежиме можно выбрать другой адрес из DNS того же сайта.")
        if (Build.VERSION.SDK_INT >= 29) {
            option("small_segments", "Короткие сегменты TCP", true, "В авторежиме с выбором адреса запрашивает сегменты до 1200 байт для HTTPS.")
        }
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
        note("По умолчанию используется DNS Cloudflare, в том числе для ручной проверки сервисов. «Сетевой» оставляет DNS текущего подключения.")
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            put(button("Разрешить уведомления", small = true) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }, top = 12)
        }
        put(button("Готово", true) { open(0) }, top = 15)
    }

    private fun session(body: LinearLayout) = with(body) {
        val relay = LocalVpnService.engine
        put(label("Текущая сеть", 18, true))
        note(NetworkPlan.label(LocalVpnService.activeType ?: type))
        if (relay != null) {
            rule()
            put(label("Соединения", 17, true), top = 12)
            note("Попытки / TCP подключён / есть данные · получено")
            note("YouTube · ${relay.flows.youtube.summary()}")
            note("Googlevideo · ${relay.flows.video.summary()}")
            note("Видео · незавершённых записей с тайм-аутом — ${relay.videoStalls}")
            note(if (relay.blockQuic) "QUIC · UDP 443 отключён" else "QUIC · UDP 443 разрешён")
            relay.flows.videoMethods().takeIf { it.isNotEmpty() }?.let { note("Видео · $it") }
            relay.mediaLookup?.let {
                note("Видео DNS · запросов ${it.checks}, ответов ${it.answers}, групп ${it.choices}")
                note("Видео · смена DNS ${it.stale}, подтверждено TLS ${it.verified}")
            }
            note("Счётчики относятся к TCP. Telegram исключён из VPN.")
            put(label("Начало соединений TLS", 17, true), top = 12)
            note("С изменёнными границами записей — " + relay.framed)
            note("Ответов ServerHello — " + relay.answers)
            note("Нет ответа или ошибка — " + relay.failures)
            note("Резервных попыток — " + relay.retries + ", из них с ответом — " + relay.recovered)
            if (relay.adaptive) {
                relay.discordStatus?.let { note("Discord · $it") }
                note("Ответов DNS — " + relay.dnsAnswers + ", смен адреса — " + relay.switched)
                note("Крупных передач — " + relay.learned + ", ответов UDP/443 — " + relay.udpResponses)
            }
            note("Ответ сервера означает начало обмена. Доступность страницы проверяется отдельно.")
            put(button("Обновить", small = true) { paintPage() }, top = 12)
        } else note("Статистика появится после включения VPN.")
        put(button("К управлению", true) { open(0) }, top = 15)
    }

    private fun clearChecks() {
        testJob?.cancel()
        checking = false
        results = emptyList()
    }

    private fun diagnostics(body: LinearLayout) = with(body) {
        put(label(NetworkPlan.label(type), 19, true))
        val local = LocalVpnService.enabled
        note(if (local) "Проверка через локальный прокси по HTTPS. Полный путь через системный VPN проверяется из других приложений."
            else "Прямая проверка по HTTPS без локального прокси.")
        if (checking || results.isNotEmpty()) {
            put(label(if (checkingPages) "Страницы" else "Связь с сервисами", 17, true), top = 14)
        }
        results.forEach { (name,status) ->
            rule()
            put(row().apply {
                put(label(name, 16, true), 1f)
                put(label(status, 14, regular = true))
            }, top = 10)
        }
        val allowed = !checking && type != null && !LocalVpnService.connecting && (!local || LocalVpnService.engine != null)
        fun checkButton(pages: Boolean, title: String) {
            val running = checking && checkingPages == pages
            put(button(if (running) "Проверяю…" else title, !pages) { runChecks(pages) }.apply {
                isEnabled = allowed
                alpha = if (allowed) 1f else .52f
            }, top = if (pages) 8 else 17)
        }
        checkButton(false, "Проверить связь")
        checkButton(true, "Проверить загрузку")
        note("Тест читает до 64 КБ страницы. При автовыборе сравнивает до шести адресов сайта по три за раз. Удачный адрес запоминается для этой сети. Это не проверка видео или звонков.")
        put(button("К управлению", small = true) { open(0) }, top = 10)
    }

    private fun runChecks(pages: Boolean) {
        val relay = LocalVpnService.engine
        if (LocalVpnService.enabled && relay == null) return
        val strictDns = Build.VERSION.SDK_INT >= 28 && cm.getLinkProperties(cm.activeNetwork)?.privateDnsServerName != null
        val resolver = PageProbe.resolver(relay?.adaptive == true && pref.getString("dns_ip", "1.1.1.1") == "1.1.1.1", strictDns)
        checking = true
        checkingPages = pages
        results = emptyList()
        paintPage()
        testJob = lifecycleScope.launch {
            val targets = if (pages) listOf(
                Triple("YouTube","www.youtube.com","/"),
                Triple("Discord","discord.com","/"),
                Triple("Google","www.google.com","/")
            ) else listOf(
                Triple("YouTube","www.youtube.com","/generate_204"),
                Triple("YouTube API","youtubei.googleapis.com","/generate_204"),
                Triple("Discord API","discord.com","/api/v10/gateway"),
                Triple("Google","www.google.com","/generate_204")
            )
            results = targets.map { (name, host, path) ->
                async(Dispatchers.IO) {
                    val answer = PageProbe.resolve(host, resolver)
                    ensureActive()
                    val records = answer.records
                    val candidates = PageProbe.candidates(answer)
                    val compare = pages && relay?.adaptive == true && ServiceAddresses.supported(host) &&
                        candidates.isNotEmpty()
                    val status = when {
                        records.isEmpty() -> "Ошибка DNS"
                        compare && relay != null -> {
                            relay.resolved(host, candidates, answer.ttlMillis)
                            // Cap concurrent requests, and stop after the first successful batch.
                            var checked = 0
                            var summary = "Нет ответа"
                            for (batch in candidates.take(6).chunked(3)) {
                                ensureActive()
                                val replies = batch.map { ip ->
                                    async { ip to probe(relay, host, path, ip, true) }
                                }.awaitAll()
                                ensureActive()
                                checked += replies.size
                                val good = replies.filter { it.second.complete }
                                for ((ip, result) in replies) {
                                    if (!result.complete) relay.measured(host, ip, false)
                                }
                                if (good.isNotEmpty()) {
                                    relay.measured(host, good.first().first, true)
                                    summary = "Доступно ${good.size} из $checked"
                                    break
                                }
                                summary = replies.first().second.message
                            }
                            summary
                        }
                        else -> probe(relay, host, path, records.first(), false).message
                    }
                    name to status
                }
            }.awaitAll()
            checking = false
            if (shown) paintPage()
        }
    }

    private data class Probe(val message: String, val complete: Boolean = false)

    private suspend fun probe(
        relay: Relay?, host: String, path: String, ip: java.net.InetAddress, exact: Boolean
    ): Probe {
        var phase = "TCP"
        return try {
            val target = java.net.InetSocketAddress(ip, 443)
            val socket = if (relay != null) relay.connect(target, exact) else java.net.Socket().apply {
                try { connect(target, 5000) } catch (e: Exception) { close(); throw e }
            }
            socket.use {
                currentCoroutineContext().ensureActive()
                phase = "TLS"
                val result = PageProbe.checkTls(socket, host, path) { phase = "HTTP" }
                val size = if (result.bytes < 1024) "${result.bytes} Б" else "${result.bytes / 1024} КБ"
                when {
                    result.state == DownloadCheck.State.HTTP_ERROR -> Probe("HTTP ${result.status}")
                    result.state == DownloadCheck.State.INCOMPLETE -> Probe("Обрыв · $size")
                    path == "/generate_204" -> if (result.status == 204) Probe("Доступен", true) else Probe("Ответ ${result.status}")
                    result.bytes == 0 -> Probe("Пустой ответ")
                    result.state == DownloadCheck.State.SAMPLE -> Probe("64 КБ и более", true)
                    result.state == DownloadCheck.State.END_OF_STREAM -> Probe("Получено $size")
                    else -> Probe("Готово · $size", true)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.net.SocketTimeoutException) {
            Probe("$phase · тайм-аут")
        } catch (e: javax.net.ssl.SSLPeerUnverifiedException) {
            Probe("Сертификат")
        } catch (e: Exception) {
            Probe("$phase · ошибка")
        }
    }

    private fun info(body: LinearLayout) = with(body) {
        put(label("Zapret Control  " + BuildConfig.VERSION_NAME, 18, true))
        note("Включи локальный VPN и подтверди запрос Android. После подключения можно свернуть приложение. Смена Wi-Fi и мобильной сети отслеживается автоматически.")
        note("Приложение не меняет внешний IP. Блокировки по адресу и ограничения на стороне самого сервиса могут сохраняться.")
        rule()
        put(label("Питание", 17, true), top = 12)
        note("Ручные тесты запускаются по кнопке. В настройках можно включить подбор Discord при подключении. Постоянного опроса сети нет. Для остановки нажми кнопку на главном экране или в уведомлении.")
        rule()
        note("Ядро Zapret Control. Интерфейс VPN основан на Zapret Direct и ByeDPIAndroid. Сетевой адаптер — hev-socks5-tunnel. Код приложения распространяется по GPLv3. Шрифт Pixelify Sans — SIL OFL.")
        put(button("К управлению", true) { open(0) },top = 16)
    }
}

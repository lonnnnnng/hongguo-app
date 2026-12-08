package com.duanju.player

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Switch
import androidx.fragment.app.Fragment
import com.duanju.player.core.VideoCache

class SettingsFragment : Fragment() {

    internal var updateChecker: (android.app.Activity) -> Unit = AppUpdateUi::check

    private val speeds = listOf(1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 3.0f, 4.0f)
    private val speedLabels = listOf("1.0 倍", "1.25 倍", "1.5 倍", "1.75 倍", "2.0 倍", "3.0 倍", "4.0 倍")
    private val themeLabels = listOf("跟随系统", "深色模式", "浅色模式")
    private var cacheSize: TextView? = null
    private var themeValue: TextView? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val autoNext = view.findViewById<Switch>(R.id.auto_next)
        autoNext.isChecked = AppSettings.autoNext(requireContext())
        autoNext.setOnCheckedChangeListener { _, checked ->
            AppSettings.setAutoNext(requireContext(), checked)
        }
        view.findViewById<View>(R.id.row_auto_next).setOnClickListener { autoNext.performClick() }

        val prefetch = view.findViewById<Switch>(R.id.prefetch_next)
        prefetch.isChecked = AppSettings.prefetchNext(requireContext())
        prefetch.setOnCheckedChangeListener { _, checked ->
            AppSettings.setPrefetchNext(requireContext(), checked)
        }
        view.findViewById<View>(R.id.row_prefetch).setOnClickListener { prefetch.performClick() }

        val pip = view.findViewById<Switch>(R.id.background_pip)
        val supportsPip = com.duanju.player.playback.PlaybackPip.supported(requireContext())
        pip.isChecked = supportsPip && AppSettings.backgroundPip(requireContext())
        pip.isEnabled = supportsPip
        if (!supportsPip) view.findViewById<TextView>(R.id.background_pip_summary).setText(R.string.setting_background_pip_unavailable)
        pip.setOnCheckedChangeListener { _, checked ->
            AppSettings.setBackgroundPip(requireContext(), checked)
            if (checked && !com.duanju.player.playback.PlaybackPip.systemAllowed(requireContext())) {
                AppDialog.Builder(requireContext()).setTitle("允许小窗播放")
                    .setMessage("请在系统设置中允许此应用使用画中画，返回后即可在切到后台时继续播放。")
                    .setNegativeButton("稍后", null).setPositiveButton("打开设置") { _, _ ->
                        runCatching { startActivity(android.content.Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS",
                            android.net.Uri.parse("package:${requireContext().packageName}"))) }.onFailure {
                            startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:${requireContext().packageName}")))
                        }
                    }.show()
            }
        }
        view.findViewById<View>(R.id.row_background_pip).setOnClickListener { if(pip.isEnabled) pip.performClick() }

        val speedValue = view.findViewById<TextView>(R.id.speed_value)
        renderSpeed(speedValue)
        view.findViewById<View>(R.id.row_speed).setOnClickListener {
            val current = speeds.indexOfFirst { it == AppSettings.speed(requireContext()) }.coerceAtLeast(0)
            AppDialog.Builder(requireContext())
                .setTitle("默认播放倍速")
                .setSingleChoiceItems(speedLabels.toTypedArray(), current) { dialog, which ->
                    AppSettings.setSpeed(requireContext(), speeds[which])
                    renderSpeed(speedValue)
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        // long: 点击当前版本后查询公开 GitHub Release，并按设备 ABI 提供对应 APK。
        val version = view.findViewById<TextView>(R.id.version)
        version.text = "v${BuildConfig.VERSION_NAME} · 检查更新"
        view.findViewById<View>(R.id.row_version).setOnClickListener { updateChecker(requireActivity()) }

        themeValue = view.findViewById(R.id.theme_value)
        renderTheme()
        view.findViewById<View>(R.id.row_theme).setOnClickListener { pickTheme() }

        cacheSize = view.findViewById(R.id.cache_size)
        view.findViewById<View>(R.id.row_cache).setOnClickListener { (activity as? MainActivity)?.showCache() ?: CacheActivity.open(requireContext()) }
        view.findViewById<View>(R.id.row_download_threads).setOnClickListener { DownloadSettingsUi.show(requireActivity()) { renderDownloadThreads() } }
        view.findViewById<View>(R.id.row_cache_retries).setOnClickListener { DownloadSettingsUi.showRetries(requireActivity()) { renderDownloadThreads() } }
        renderDownloadThreads()
        refreshCacheSize()
        view.findViewById<View>(R.id.row_cache_background).setOnClickListener { CacheBackgroundAccess.show(requireActivity()) }
    }

    override fun onResume() {
        super.onResume()
        renderDownloadThreads()
        view?.findViewById<TextView>(R.id.cache_background_value)?.text =
            if (CacheBackgroundAccess.unrestricted(requireContext())) "已允许后台运行" else "受电池优化限制"
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) {
            renderDownloadThreads()
            refreshCacheSize()
            view?.findViewById<TextView>(R.id.cache_background_value)?.text =
                if (CacheBackgroundAccess.unrestricted(requireContext())) "已允许后台运行" else "受电池优化限制"
        }
    }

    /** 统计缓存占用（后台线程，避免主线程遍历文件）。 */
    private fun refreshCacheSize() {
        val context = context ?: return
        val target = cacheSize ?: return
        val owner = view ?: return
        Thread {
            val size = VideoCache.sizeBytes(context)
            activity?.runOnUiThread {
                if (isAdded && view === owner) target.text = VideoCache.format(size)
            }
        }.start()
    }

    private fun renderDownloadThreads() {
        view?.findViewById<TextView>(R.id.download_threads_value)?.text = "${AppSettings.downloadThreads(requireContext())} 线程"
        view?.findViewById<TextView>(R.id.cache_retries_value)?.text = DownloadSettingsUi.retrySummary(requireContext())
    }

    private fun renderSpeed(target: TextView) {
        val current = AppSettings.speed(requireContext())
        val index = speeds.indexOfFirst { it == current }.takeIf { it >= 0 } ?: 0
        target.text = speedLabels[index]
    }

    private fun renderTheme() {
        themeValue?.text = themeLabels.getOrElse(AppSettings.themeMode(requireContext())) { themeLabels[0] }
    }

    /** 主题模式三选一，选中后立即应用到全局 night mode（Activity 自动重建换肤）。 */
    private fun pickTheme() {
        val context = context ?: return
        val current = AppSettings.themeMode(context)
        AppDialog.Builder(context)
            .setTitle("主题模式")
            .setSingleChoiceItems(themeLabels.toTypedArray(), current) { dialog, which ->
                dialog.dismiss()
                if (which != AppSettings.themeMode(context)) {
                    AppSettings.setThemeMode(context, which)
                    renderTheme()
                    (context.applicationContext as DuanjuApp).applyThemeMode()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun onDestroyView() {
        cacheSize = null
        themeValue = null
        super.onDestroyView()
    }
}

package com.example.notiflogger

import android.app.Dialog
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.notiflogger.databinding.ActivityMainBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var dao: NotificationDao
    private val adapter = NotificationAdapter(
        onItemClick = { entity -> onNotificationClicked(entity) },
        onImageClick = { entity -> showFullImageDialog(entity.imagePath) }
    )
    private var currentLiveData: LiveData<List<NotificationEntity>>? = null
    private var searchQuery: String = ""

    private val observer = Observer<List<NotificationEntity>> { flat ->
        adapter.submitList(buildGroupedList(flat, FilterSortState.sortMode))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dao = AppDatabase.getDatabase(applicationContext).notificationDao()

        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter

        binding.buttonGrantAccess.setOnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.privacy_title)
                .setMessage(R.string.privacy_message)
                .setNegativeButton(R.string.privacy_cancel, null)
                .setPositiveButton(R.string.privacy_continue) { _, _ ->
                    getSharedPreferences("privacy", MODE_PRIVATE).edit()
                        .putBoolean("logging_consent", true).apply()
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
                .show()
        }

        binding.buttonSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString().orEmpty()
                loadData()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    override fun onResume() {
        super.onResume()
        updatePermissionButton()
        // Filters/sort may have changed in SettingsActivity
        loadData()
    }

    private fun updatePermissionButton() {
        val notifGranted = isNotificationServiceEnabled() &&
            getSharedPreferences("privacy", MODE_PRIVATE).getBoolean("logging_consent", false)

        binding.buttonGrantAccess.text = if (notifGranted) {
            getString(R.string.notification_access_granted)
        } else {
            getString(R.string.grant_notification_access)
        }
        binding.buttonGrantAccess.isEnabled = !notifGranted
    }

    private fun isNotificationServiceEnabled(): Boolean {
        val listener = ComponentName(this, MyNotificationListenerService::class.java)
        return getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(listener)
    }

    private fun showFullImageDialog(imagePath: String?) {
        if (imagePath.isNullOrEmpty()) return
        val file = File(imagePath)
        if (!file.exists()) return

        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val imageView = ImageView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            val bitmap = BitmapFactory.decodeFile(imagePath)
            setImageBitmap(bitmap)
            setOnClickListener { dialog.dismiss() }
        }
        dialog.setContentView(imageView)
        dialog.show()
    }

    private fun loadData() {
        currentLiveData?.removeObserver(observer)
        val liveData = dao.getFiltered(FilterSortState.filterApp, FilterSortState.filterDate, searchQuery)
        currentLiveData = liveData
        liveData.observe(this, observer)
    }

    private fun onNotificationClicked(entity: NotificationEntity) {
        val pendingIntent: PendingIntent? = PendingIntentCache.get(entity.id)
        if (pendingIntent != null) {
            try {
                pendingIntent.send()
                return
            } catch (e: PendingIntent.CanceledException) {
                // Fall through to launching the app instead
            }
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(entity.packageName)
        if (launchIntent != null) {
            startActivity(launchIntent)
        } else {
            Toast.makeText(this, "Couldn't open ${entity.appName}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildGroupedList(flat: List<NotificationEntity>, sort: SortMode): List<ListItem> {
        val result = mutableListOf<ListItem>()
        val dayKeyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

        when (sort) {
            SortMode.DATE_DESC, SortMode.DATE_ASC -> {
                val groups = flat.groupBy { dayKeyFormat.format(Date(it.timestamp)) }
                var keys = groups.keys.sorted()
                if (sort == SortMode.DATE_DESC) keys = keys.reversed()
                for (key in keys) {
                    val items = groups[key]!!.sortedByDescending { it.timestamp }
                        .let { if (sort == SortMode.DATE_ASC) it.reversed() else it }
                    result.add(ListItem.Header(dateLabel(key), items.size))
                    items.forEach { result.add(ListItem.Row(it)) }
                }
            }
            SortMode.APP_NAME -> {
                val groups = flat.groupBy { it.appName }
                for (appName in groups.keys.sortedBy { it.lowercase(Locale.getDefault()) }) {
                    val items = groups[appName]!!.sortedByDescending { it.timestamp }
                    result.add(ListItem.Header(appName, items.size))
                    items.forEach { result.add(ListItem.Row(it)) }
                }
            }
            SortMode.APP_COUNT -> {
                val groups = flat.groupBy { it.appName }
                val sortedApps = groups.entries.sortedByDescending { it.value.size }
                for (entry in sortedApps) {
                    val items = entry.value.sortedByDescending { it.timestamp }
                    result.add(ListItem.Header(entry.key, items.size))
                    items.forEach { result.add(ListItem.Row(it)) }
                }
            }
        }
        return result
    }

    private fun dateLabel(key: String): String {
        val dayKeyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val today = dayKeyFormat.format(Date())
        val cal = Calendar.getInstance()
        cal.add(Calendar.DATE, -1)
        val yesterday = dayKeyFormat.format(cal.time)
        return when (key) {
            today -> "Today"
            yesterday -> "Yesterday"
            else -> {
                val outFmt = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                outFmt.format(dayKeyFormat.parse(key)!!)
            }
        }
    }
}

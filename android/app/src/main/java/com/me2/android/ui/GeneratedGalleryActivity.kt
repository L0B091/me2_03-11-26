package com.me2.android.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.me2.android.R
import com.me2.android.data.ChatImageHelper
import com.me2.android.data.GeneratedGalleryStore
import com.me2.android.data.GeneratedImageEntry
import com.me2.android.data.SessionStorage
import com.me2.android.databinding.ActivityGeneratedGalleryBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GeneratedGalleryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGeneratedGalleryBinding
    private lateinit var store: GeneratedGalleryStore
    private lateinit var userId: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGeneratedGalleryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val session = SessionStorage(this).loadUser()
        if (session == null) { finish(); return }
        userId = session.id
        store = GeneratedGalleryStore(this)

        binding.galleryBackButton.setOnClickListener { finish() }
        binding.galleryRecyclerView.layoutManager = GridLayoutManager(this, 2)
        reload()
    }

    private fun reload() {
        val items = store.list(userId)
        binding.galleryEmptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.galleryRecyclerView.adapter = GalleryAdapter(
            items,
            onClick = { entry -> openFullscreenDialog(entry) },
            onLongClick = { entry -> confirmDelete(entry, null) }
        )
    }

    private fun openFullscreenDialog(entry: GeneratedImageEntry) {
        val dp = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
        }
        val imageView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (320 * dp).toInt())
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            setImageBitmap(ChatImageHelper.loadBitmap(entry.localPath, 1024))
        }
        val promptView = TextView(this).apply {
            text = entry.prompt.ifBlank { "Imagen generada por ME2" }
            setTextColor(ContextCompat.getColor(this@GeneratedGalleryActivity, R.color.me2_text_primary))
            textSize = 12f
            setPadding(0, (12 * dp).toInt(), 0, (4 * dp).toInt())
        }
        val deleteView = TextView(this).apply {
            text = "BORRAR IMAGEN"
            setTextColor(ContextCompat.getColor(this@GeneratedGalleryActivity, R.color.me2_danger))
            textSize = 12f
            setPadding(0, (12 * dp).toInt(), 0, (4 * dp).toInt())
            isClickable = true
            isFocusable = true
        }
        container.addView(imageView)
        container.addView(promptView)
        container.addView(deleteView)

        val viewer = AlertDialog.Builder(this)
            .setView(container)
            .setPositiveButton("Pedir variación") { _, _ ->
                val basePrompt = entry.prompt.ifBlank { "esta imagen" }
                val data = Intent().putExtra(EXTRA_VARIATION_PROMPT, "Hacé una variación de esta imagen: $basePrompt")
                setResult(Activity.RESULT_OK, data)
                finish()
            }
            .setNeutralButton("Guardar en el celu") { _, _ ->
                val ok = ChatImageHelper.saveToDeviceGallery(this, entry.localPath)
                Toast.makeText(
                    this,
                    if (ok) "Imagen guardada en Fotos/ME2" else "No se pudo guardar la imagen",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Cerrar", null)
            .show()
        deleteView.setOnClickListener { confirmDelete(entry, viewer) }
    }

    private fun confirmDelete(entry: GeneratedImageEntry, viewer: AlertDialog?) {
        AlertDialog.Builder(this)
            .setTitle("Borrar imagen")
            .setMessage("¿Querés borrar esta imagen de la galería? No se puede deshacer.")
            .setPositiveButton("Borrar") { _, _ ->
                deleteEntry(entry)
                viewer?.dismiss()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun deleteEntry(entry: GeneratedImageEntry) {
        // Si un mensaje del chat todavía muestra esta imagen, se saca de la galería pero se conserva el archivo.
        val usedInChat = runCatching {
            com.me2.android.data.LocalMemoryStore(this).conversationUsesImage(userId, entry.localPath)
        }.getOrDefault(false)
        store.delete(userId, entry.id, keepFile = usedInChat)
        reload()
        Toast.makeText(this, "Imagen borrada", Toast.LENGTH_SHORT).show()
    }

    private inner class GalleryAdapter(
        private val items: List<GeneratedImageEntry>,
        private val onClick: (GeneratedImageEntry) -> Unit,
        private val onLongClick: (GeneratedImageEntry) -> Unit
    ) : RecyclerView.Adapter<GalleryAdapter.VH>() {

        private val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())

        inner class VH(val root: LinearLayout, val img: ImageView, val caption: TextView) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val dp = parent.resources.displayMetrics.density
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(parent.context, R.drawable.bg_widget_card)
                setPadding((6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt())
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    val m = (6 * dp).toInt()
                    setMargins(m, m, m, m)
                }
            }
            val img = ImageView(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (150 * dp).toInt())
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            val caption = TextView(parent.context).apply {
                setTextColor(ContextCompat.getColor(parent.context, R.color.me2_text_secondary))
                textSize = 10.5f
                maxLines = 2
                setPadding((2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt(), 0)
            }
            card.addView(img)
            card.addView(caption)
            return VH(card, img, caption)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val entry = items[position]
            holder.img.setImageBitmap(ChatImageHelper.loadBitmap(entry.localPath, 400))
            val dateStr = if (entry.timestamp > 0L) fmt.format(Date(entry.timestamp)) else ""
            holder.caption.text = listOf(entry.prompt.ifBlank { "Imagen ME2" }, dateStr).filter { it.isNotBlank() }.joinToString(" · ")
            holder.root.setOnClickListener { onClick(entry) }
            holder.root.setOnLongClickListener { onLongClick(entry); true }
        }

        override fun getItemCount(): Int = items.size
    }

    companion object {
        const val EXTRA_VARIATION_PROMPT = "extra_variation_prompt"
    }
}

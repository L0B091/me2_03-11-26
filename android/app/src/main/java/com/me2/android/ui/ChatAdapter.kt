package com.me2.android.ui

import android.os.Handler
import android.os.Looper
import android.text.util.Linkify
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.me2.android.R
import com.me2.android.data.ChatMessage
import com.me2.android.databinding.ItemChatMessageBinding
import kotlin.random.Random

/**
 * Burbujas del avatar: typewriter letra por letra a ritmo humano (pausas en comas/puntos + jitter)
 * la primera vez que aparecen; al terminar, tocar la burbuja reinicia la animación (también en mensajes viejos).
 * Burbujas del usuario: estáticas. Links (p. ej. pago) clickeables.
 */
class ChatAdapter(
    /** Carga un GIF (autenticado) en el ImageView; avisa true/false al terminar. */
    private val gifLoader: ((url: String, target: ImageView, onResult: (Boolean) -> Unit) -> Unit)? = null,
    /** Carga una imagen (ruta local o URL) en el ImageView inline; avisa true/false al terminar. */
    private val imageLoader: ((pathOrUrl: String, target: ImageView, onResult: (Boolean) -> Unit) -> Unit)? = null,
    /** Al tocar una imagen inline, abre vista previa a pantalla completa. */
    private val onImageClick: ((pathOrUrl: String) -> Unit)? = null,
    /** Long-press sobre una burbuja: abre el menú Comentar / Responder · Copiar · Borrar. */
    private val onMessageLongPress: ((message: ChatMessage) -> Unit)? = null
) : RecyclerView.Adapter<ChatAdapter.ChatViewHolder>() {
    private val items = mutableListOf<ChatMessage>()
    /** Mensajes ya animados (no se re-animan al hacer scroll; solo al tocarlos). */
    private val played = mutableSetOf<String>()
    private val expandedTraces = mutableSetOf<String>()

    private fun keyOf(position: Int, message: ChatMessage) = "$position:${message.text.hashCode()}"

    fun submitList(messages: List<ChatMessage>) {
        items.clear()
        items.addAll(messages)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChatViewHolder {
        val binding = ItemChatMessageBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ChatViewHolder(binding, gifLoader, imageLoader, onImageClick, expandedTraces, onMessageLongPress)
    }

    override fun onBindViewHolder(holder: ChatViewHolder, position: Int) {
        val message = items[position]
        val key = keyOf(position, message)
        val animate = TypewriterTiming.animateOnBind(message.fromMe2, message.animateTypewriter, key in played)
        if (animate) played.add(key)
        holder.bind(message, key, animate)
    }

    override fun onViewRecycled(holder: ChatViewHolder) {
        holder.onRecycled()
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = items.size

    class ChatViewHolder(
        private val binding: ItemChatMessageBinding,
        private val gifLoader: ((String, ImageView, (Boolean) -> Unit) -> Unit)? = null,
        private val imageLoader: ((String, ImageView, (Boolean) -> Unit) -> Unit)? = null,
        private val onImageClick: ((String) -> Unit)? = null,
        private val expandedTraces: MutableSet<String> = mutableSetOf(),
        private val onMessageLongPress: ((ChatMessage) -> Unit)? = null
    ) : RecyclerView.ViewHolder(binding.root) {
        private val typewriterHandler = Handler(Looper.getMainLooper())
        private var typewriterRunnable: Runnable? = null

        private var running = false
        /** Token de bind: callbacks de cargas viejas (vista reciclada o rebindeada) se descartan. */
        private var bindToken: Any = Any()

        /** Oculta o restaura la burbuja completa; con height 0 el RecyclerView no deja hueco. */
        private fun setBubbleVisible(visible: Boolean) {
            val params = binding.root.layoutParams
            if (visible) {
                binding.root.visibility = View.VISIBLE
                if (params != null && params.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                    params.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    binding.root.layoutParams = params
                }
            } else {
                binding.root.visibility = View.GONE
                if (params != null && params.height != 0) {
                    params.height = 0
                    binding.root.layoutParams = params
                }
            }
        }

        fun onRecycled() {
            stopTypewriter()
            bindToken = Any()
            binding.imageAttachmentView.tag = null
            binding.gifView.tag = null
        }

        fun bind(message: ChatMessage, key: String, animate: Boolean = false) {
            stopTypewriter()
            val token = Any()
            bindToken = token
            setBubbleVisible(true)
            val longPress = onMessageLongPress
            if (longPress != null) {
                val listener = View.OnLongClickListener { longPress(message); true }
                binding.root.setOnLongClickListener(listener)
                binding.messageContainer.setOnLongClickListener(listener)
                binding.messageText.setOnLongClickListener(listener)
                binding.imageAttachmentView.setOnLongClickListener(if (message.imagePath != null || message.imageUrl != null) listener else null)
                binding.gifView.setOnLongClickListener(if (message.gifUrl != null) listener else null)
            }
            val quoted = message.quotedText?.takeIf { it.isNotBlank() }
            binding.quoteContainer.visibility = if (quoted == null) View.GONE else View.VISIBLE
            if (quoted != null) {
                binding.quoteAuthor.text = message.quotedAuthor?.takeIf { it.isNotBlank() } ?: "Mensaje"
                binding.quoteText.text = quoted
            }
            binding.messageText.autoLinkMask = Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES
            binding.messageText.linksClickable = true
            val reaction = ChatMediaRouting.reactionFor(message.fromMe2, message.reaction)
            binding.reactionPill.text = reaction.orEmpty()
            binding.reactionPill.visibility = if (reaction == null) View.GONE else View.VISIBLE
            binding.reactionPill.animate().cancel()
            binding.reactionPill.alpha = 1f; binding.reactionPill.scaleX = 1f; binding.reactionPill.scaleY = 1f
            if (reaction != null && message.popReaction && ReactionPolicy.popped.add(System.identityHashCode(message))) {
                binding.reactionPill.alpha = 0f; binding.reactionPill.scaleX = 0.4f; binding.reactionPill.scaleY = 0.4f
                binding.reactionPill.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(ReactionPolicy.POP_MS)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
            }
            val imgRef = message.imagePath?.takeIf { it.isNotBlank() } ?: message.imageUrl?.takeIf { it.isNotBlank() }
            val gif = message.gifUrl?.takeIf { message.fromMe2 }
            val hasText = message.text.isNotBlank()
            val mediaOnly = !hasText && (imgRef != null || gif != null)
            binding.imageAttachmentView.setImageDrawable(null)
            binding.imageAttachmentView.visibility = View.GONE
            binding.imageAttachmentView.setOnClickListener(null)
            binding.gifView.setImageDrawable(null)
            binding.gifView.visibility = View.GONE
            binding.messageText.visibility = if (!hasText && (gif != null || imgRef != null)) View.GONE else View.VISIBLE
            if (mediaOnly) setBubbleVisible(false)
            var mediaLoaded = false
            fun onMediaResult(loaded: Boolean) {
                if (loaded) mediaLoaded = true
                if (mediaOnly) setBubbleVisible(mediaLoaded)
            }
            if (imgRef != null) {
                val imageView = binding.imageAttachmentView
                imageView.tag = token
                imageView.setOnClickListener { onImageClick?.invoke(imgRef) }
                val result: (Boolean) -> Unit = { ok ->
                    if (bindToken === token) {
                        if (ok) {
                            imageView.visibility = View.VISIBLE
                        } else {
                            imageView.setImageDrawable(null)
                            imageView.visibility = View.GONE
                        }
                        onMediaResult(ok)
                    }
                }
                if (imageLoader != null) imageLoader.invoke(imgRef, imageView, result) else result(false)
            }
            if (gif != null) {
                val gifView = binding.gifView
                gifView.tag = token
                val result: (Boolean) -> Unit = { ok ->
                    if (bindToken === token) {
                        if (ok) {
                            gifView.visibility = View.VISIBLE
                        } else {
                            gifView.setImageDrawable(null)
                            gifView.visibility = View.GONE
                        }
                        onMediaResult(ok)
                    }
                }
                if (gifLoader != null) gifLoader.invoke(gif, gifView, result) else result(false)
            }
            val traceSteps = if (message.fromMe2) message.trace else emptyList()
            if (traceSteps.isNotEmpty()) {
                val expanded = key in expandedTraces
                val webCount = traceSteps.count { it.tipo == "web" }
                val ghCount = traceSteps.count { it.tipo == "github" }
                val extras = buildList {
                    if (webCount > 0) add("$webCount web")
                    if (ghCount > 0) add("$ghCount GitHub")
                }.joinToString(" · ")
                val suffix = if (extras.isNotEmpty()) " ($extras)" else ""
                val arrow = if (expanded) "▴" else "▾"
                binding.traceToggle.text = "Pensó · ${traceSteps.size} pasos$suffix $arrow"
                binding.traceToggle.visibility = View.VISIBLE
                binding.traceContainer.visibility = if (expanded) View.VISIBLE else View.GONE
                if (expanded) {
                    com.me2.android.projects.TraceViewHelper.populateMiniCards(binding.root.context, binding.traceContainer, traceSteps, compact = false)
                } else {
                    binding.traceContainer.removeAllViews()
                }
                binding.traceToggle.setOnClickListener {
                    val nowExpanded = if (key in expandedTraces) { expandedTraces.remove(key); false } else { expandedTraces.add(key); true }
                    binding.traceToggle.text = "Pensó · ${traceSteps.size} pasos$suffix " + if (nowExpanded) "▴" else "▾"
                    binding.traceContainer.visibility = if (nowExpanded) View.VISIBLE else View.GONE
                    if (nowExpanded) {
                        com.me2.android.projects.TraceViewHelper.populateMiniCards(binding.root.context, binding.traceContainer, traceSteps, compact = false)
                    } else {
                        binding.traceContainer.removeAllViews()
                    }
                }
            } else {
                binding.traceToggle.visibility = View.GONE
                binding.traceContainer.visibility = View.GONE
                binding.traceContainer.removeAllViews()
                binding.traceToggle.setOnClickListener(null)
            }

            val rootParams = binding.messageContainer.layoutParams as FrameLayout.LayoutParams
            val containerParams = binding.messageText.layoutParams as LinearLayout.LayoutParams

            if (message.fromMe2) {
                rootParams.gravity = Gravity.START
                binding.labelText.text = binding.root.context.getString(R.string.me2_data_stream)
                binding.labelText.visibility = View.VISIBLE
                binding.messageText.background =
                    ContextCompat.getDrawable(binding.root.context, R.drawable.bg_message_me2)
                binding.messageText.setTextColor(
                    ContextCompat.getColor(binding.root.context, R.color.me2_text_primary)
                )
                containerParams.marginStart = 0
                binding.messageContainer.isClickable = true
                binding.messageContainer.isFocusable = true
                binding.messageText.isClickable = true
                // Tocar: si está escribiendo, completa; si terminó, reinicia la animación.
                val replay = View.OnClickListener {
                    when (TypewriterTiming.tapAction(running)) {
                        TypewriterTiming.TapAction.FINISH -> finish(message.text)
                        TypewriterTiming.TapAction.RESTART -> startTypewriter(message.text)
                    }
                }
                binding.messageContainer.setOnClickListener(replay)
                binding.messageText.setOnClickListener(replay)
                if (animate) startTypewriter(message.text) else binding.messageText.text = message.text
            } else {
                rootParams.gravity = Gravity.END
                binding.labelText.visibility = View.GONE
                binding.messageText.background =
                    ContextCompat.getDrawable(binding.root.context, R.drawable.bg_message_user)
                binding.messageText.setTextColor(
                    ContextCompat.getColor(binding.root.context, R.color.me2_text_secondary)
                )
                containerParams.marginStart = 0
                binding.messageContainer.setOnClickListener(null)
                binding.messageText.setOnClickListener(null)
                binding.messageContainer.isClickable = false
                binding.messageText.isClickable = false
                binding.messageText.text = message.text
            }

            binding.messageContainer.layoutParams = rootParams
            binding.messageText.layoutParams = containerParams
        }

        fun stopTypewriter() {
            typewriterRunnable?.let { typewriterHandler.removeCallbacks(it) }
            typewriterRunnable = null
            running = false
        }

        private fun finish(fullText: String) {
            stopTypewriter()
            binding.messageText.text = fullText
        }

        private fun startTypewriter(fullText: String) {
            stopTypewriter()
            binding.messageText.text = ""
            if (fullText.isEmpty()) return
            val delays = TypewriterTiming.schedule(fullText, Random(System.nanoTime()))
            var index = 0
            running = true
            val runnable = object : Runnable {
                override fun run() {
                    index += 1
                    binding.messageText.text = fullText.substring(0, index)
                    if (index < fullText.length) {
                        typewriterHandler.postDelayed(this, delays[index - 1])
                    } else {
                        running = false
                        typewriterRunnable = null
                    }
                }
            }
            typewriterRunnable = runnable
            typewriterHandler.post(runnable)
        }
    }
}

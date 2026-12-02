package com.cogopro.v2.ui

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.cogopro.v2.R
import com.cogopro.v2.databinding.ActivityMainBinding
import com.cogopro.v2.engine.DownloadState
import com.cogopro.v2.search.SearchMode
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private val chatAdapter = ChatAdapter()
    private var heroAnim: ObjectAnimator? = null

    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            viewModel.attachImageFromUri(uri)
        }
    }

    private val modelPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            viewModel.loadModelFromUri(uri)
        }
    }

    private val voiceLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val text = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!text.isNullOrBlank()) {
                viewModel.sendMessage(text)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupGlassEffectsAndAnimations()
        setupRecyclerView()
        setupControls()
        observeState()
    }

    private fun setupGlassEffectsAndAnimations() {
        // Real-time GPU blur on static ambient orbs (cached once by RenderNode: 0% idle GPU cost)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.ambientBackdrop.setRenderEffect(
                RenderEffect.createBlurEffect(90f, 90f, Shader.TileMode.CLAMP)
            )
        }

        // Gentle breathing animation on the Hero logo (paused/cancelled as soon as chat starts)
        heroAnim = ObjectAnimator.ofPropertyValuesHolder(
            binding.heroLogo,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 1.05f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 1.05f),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 0f, -10f)
        ).apply {
            duration = 2800L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun setupRecyclerView() {
        binding.chatRecyclerView.apply {
            layoutManager = LinearLayoutManager(this@MainActivity).apply {
                stackFromEnd = true
            }
            adapter = chatAdapter
            itemAnimator = null // Jitter-free live token streaming; entrance anim handled per new row
        }
    }

    private fun setupControls() {
        val pressables = listOf(
            binding.newChatBtn,
            binding.searchModeBtn,
            binding.loadModelBtn,
            binding.attachImageBtn,
            binding.voiceBtn,
            binding.sendBtn,
            binding.heroChip1,
            binding.heroChip2,
            binding.heroChip3,
            binding.downloadCoreBtn,
            binding.downloadVisionBtn,
            binding.cancelDownloadBtn
        )
        pressables.forEach { applySpringPress(it) }

        binding.downloadCoreBtn.setOnClickListener {
            viewModel.startModelDownload(includeVision = false)
        }
        binding.downloadVisionBtn.setOnClickListener {
            viewModel.startModelDownload(includeVision = true)
        }
        binding.cancelDownloadBtn.setOnClickListener {
            viewModel.cancelDownload()
        }

        binding.newChatBtn.setOnClickListener {
            chatAdapter.resetAnimations()
            viewModel.clearChat()
        }

        binding.searchModeBtn.setOnClickListener {
            viewModel.cycleSearchMode()
        }

        binding.loadModelBtn.setOnClickListener {
            modelPicker.launch(arrayOf("*/*"))
        }

        binding.attachImageBtn.setOnClickListener {
            imagePicker.launch("image/*")
        }

        binding.clearImageChip.setOnClickListener {
            viewModel.clearAttachment()
        }

        binding.heroChip1.setOnClickListener {
            viewModel.sendMessage("Explain quantum computing in short notes")
        }
        binding.heroChip2.setOnClickListener {
            viewModel.sendMessage("What is the weather today in Cuttack?")
        }
        binding.heroChip3.setOnClickListener {
            viewModel.sendMessage("Compare RTX 5080 and RTX 5090 specs")
        }

        binding.voiceBtn.setOnClickListener {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask CogoPro...")
            }
            voiceLauncher.launch(intent)
        }

        binding.sendBtn.setOnClickListener {
            if (viewModel.isGenerating.value) {
                viewModel.stopGeneration()
            } else {
                submitPrompt()
            }
        }

        binding.promptInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitPrompt()
                true
            } else {
                false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun applySpringPress(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(90L)
                        .setInterpolator(DecelerateInterpolator()).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(150L)
                        .setInterpolator(DecelerateInterpolator()).start()
                }
            }
            false
        }
    }

    private fun submitPrompt() {
        val text = binding.promptInput.text?.toString().orEmpty()
        if (text.isNotBlank()) {
            viewModel.sendMessage(text)
            binding.promptInput.setText("")
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.messages.collectLatest { list ->
                        updateHeroVisibility(list.isEmpty())
                        chatAdapter.submitList(list) {
                            if (list.isNotEmpty()) {
                                binding.chatRecyclerView.scrollToPosition(list.lastIndex)
                                if (binding.chatRecyclerView.canScrollVertically(1)) {
                                    binding.chatRecyclerView.scrollBy(0, 10000)
                                }
                            }
                        }
                    }
                }
                launch {
                    viewModel.speedText.collectLatest { speed ->
                        binding.speedBar.text = speed
                    }
                }
                launch {
                    viewModel.backendStatus.collectLatest { status ->
                        binding.backendStatusText.text = status
                    }
                }
                launch {
                    viewModel.isGenerating.collectLatest { generating ->
                        if (generating) {
                            binding.sendBtn.setBackgroundResource(R.drawable.bg_stop_circle)
                            binding.sendBtn.setImageResource(R.drawable.ic_stop_square)
                        } else {
                            binding.sendBtn.setBackgroundResource(R.drawable.bg_send_circle)
                            binding.sendBtn.setImageResource(R.drawable.ic_send_up)
                        }
                    }
                }
                launch {
                    viewModel.searchMode.collectLatest { mode ->
                        binding.searchModeBtn.text = when (mode) {
                            SearchMode.AUTO -> "Auto"
                            SearchMode.ALWAYS -> "Web"
                            SearchMode.OFF -> "Offline"
                        }
                    }
                }
                launch {
                    combine(
                        viewModel.isModelChecking,
                        viewModel.isModelLoaded,
                        viewModel.downloadState
                    ) { checking, loaded, dlState ->
                        Triple(checking, loaded, dlState)
                    }.collectLatest { (checking, loaded, dlState) ->
                        val showSetup = !checking && !loaded
                        binding.setupCard.visibility = if (showSetup) View.VISIBLE else View.GONE
                        binding.heroChipsContainer.visibility = if (showSetup) View.GONE else View.VISIBLE

                        when (dlState) {
                            is DownloadState.Downloading -> {
                                val doneMb = dlState.bytesDownloaded / (1024 * 1024)
                                val totalMb = (dlState.totalBytes / (1024 * 1024)).coerceAtLeast(1)
                                binding.setupTitleText.text = "${dlState.label} (${dlState.percent}%)"
                                binding.setupSubText.text = "$doneMb MB / $totalMb MB downloaded (resumable)"
                                binding.downloadProgressBar.visibility = View.VISIBLE
                                binding.downloadProgressBar.progress = dlState.percent
                                binding.downloadButtonsRow.visibility = View.GONE
                                binding.cancelDownloadBtn.visibility = View.VISIBLE
                            }
                            is DownloadState.Error -> {
                                binding.setupTitleText.text = "Download Interrupted"
                                binding.setupSubText.text = "${dlState.message} — tap below to resume"
                                binding.downloadProgressBar.visibility = View.GONE
                                binding.downloadButtonsRow.visibility = View.VISIBLE
                                binding.cancelDownloadBtn.visibility = View.GONE
                            }
                            else -> {
                                binding.setupTitleText.text = "Setup On-Device AI"
                                binding.setupSubText.text = "Download PrismML Ternary Bonsai 2B once to run 100% locally on your phone."
                                binding.downloadProgressBar.visibility = View.GONE
                                binding.downloadButtonsRow.visibility = View.VISIBLE
                                binding.cancelDownloadBtn.visibility = View.GONE
                            }
                        }
                    }
                }
                launch {
                    viewModel.attachedImagePath.collectLatest { imgPath ->
                        binding.clearImageChip.visibility = if (imgPath != null) View.VISIBLE else View.GONE
                    }
                }
            }
        }
    }

    private fun updateHeroVisibility(showHero: Boolean) {
        if (showHero && binding.heroContainer.visibility != View.VISIBLE) {
            binding.heroContainer.alpha = 0f
            binding.heroContainer.translationY = 20f
            binding.heroContainer.visibility = View.VISIBLE
            binding.heroContainer.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(260L)
                .setInterpolator(DecelerateInterpolator())
                .start()
            heroAnim?.start()
        } else if (!showHero && binding.heroContainer.visibility == View.VISIBLE) {
            heroAnim?.cancel()
            binding.heroContainer.animate()
                .alpha(0f)
                .translationY(-18f)
                .setDuration(180L)
                .withEndAction {
                    binding.heroContainer.visibility = View.GONE
                }
                .start()
        }
    }
}

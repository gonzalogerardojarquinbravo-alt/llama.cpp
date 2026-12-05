package com.example.llama

import android.net.Uri
import android.os.Bundle
import android.os.StatFs
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.arm.aichat.AiChat
import com.arm.aichat.InferenceEngine
import com.arm.aichat.UnsupportedArchitectureException
import com.arm.aichat.gguf.GgufMetadata
import com.arm.aichat.gguf.GgufMetadataReader
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var modelPicker: MaterialButton
    private lateinit var modelStatus: TextView
    private lateinit var modelProgress: ProgressBar
    private lateinit var messagesRv: RecyclerView
    private lateinit var emptyState: LinearLayout
    private lateinit var emptyMessage: TextView
    private lateinit var userInput: EditText
    private lateinit var sendButton: FloatingActionButton
    private lateinit var newChatButton: ImageButton

    private lateinit var engine: InferenceEngine
    private val messages = mutableListOf<Message>()
    private val messageAdapter = MessageAdapter(messages)
    private var engineInitialized = false
    private var modelReady = false
    private var isBusy = false
    private var generationJob: Job? = null
    private var currentModelFile: File? = null
    private var currentModelLabel: String? = null

    private val openModel = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let(::importModel)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        modelPicker = findViewById(R.id.model_picker)
        modelStatus = findViewById(R.id.model_status)
        modelProgress = findViewById(R.id.model_progress)
        messagesRv = findViewById(R.id.messages)
        emptyState = findViewById(R.id.empty_state)
        emptyMessage = findViewById(R.id.empty_message_text)
        userInput = findViewById(R.id.user_input)
        sendButton = findViewById(R.id.fab)
        newChatButton = findViewById(R.id.new_chat)

        messagesRv.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        messagesRv.adapter = messageAdapter

        modelPicker.setOnClickListener { openModel.launch(arrayOf("*/*")) }
        newChatButton.setOnClickListener { startNewChat() }
        sendButton.setOnClickListener {
            if (generationJob?.isActive == true) stopGeneration() else sendUserMessage()
        }
        userInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendUserMessage()
                true
            } else {
                false
            }
        }
        userInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = updateControls()
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })

        renderModelRequired(getString(R.string.engine_initializing))
        initializeEngine()
    }

    private fun initializeEngine() {
        isBusy = true
        updateControls()
        lifecycleScope.launch {
            try {
                engine = withContext(Dispatchers.IO) {
                    AiChat.getInferenceEngine(applicationContext)
                }
                var stableState = engine.state.first {
                    it is InferenceEngine.State.Initialized ||
                        it is InferenceEngine.State.ModelReady ||
                        it is InferenceEngine.State.Error
                }

                if (stableState is InferenceEngine.State.Error) {
                    val initializationError = stableState.exception
                    try {
                        withContext(Dispatchers.IO) { engine.cleanUp() }
                        stableState = engine.state.value
                    } catch (_: Exception) {
                        throw initializationError
                    }
                }

                engineInitialized = stableState is InferenceEngine.State.Initialized ||
                    stableState is InferenceEngine.State.ModelReady
                if (!engineInitialized) throw IllegalStateException(getString(R.string.engine_init_failed))

                val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
                val savedName = preferences.getString(KEY_MODEL_FILE, null)
                val savedLabel = preferences.getString(KEY_MODEL_LABEL, null)
                val savedFile = savedName?.let { File(ensureModelsDirectory(), it) }

                when (stableState) {
                    is InferenceEngine.State.ModelReady -> {
                        if (savedFile?.isFile == true) {
                            withContext(Dispatchers.IO) { engine.resetConversation(SYSTEM_PROMPT) }
                            currentModelFile = savedFile
                            currentModelLabel = savedLabel ?: savedFile.nameWithoutExtension
                            modelReady = true
                            renderModelReady()
                        } else {
                            withContext(Dispatchers.IO) { engine.cleanUp() }
                            renderModelRequired(getString(R.string.model_not_selected))
                        }
                    }
                    is InferenceEngine.State.Initialized -> {
                        if (savedFile?.isFile == true) {
                            currentModelFile = savedFile
                            currentModelLabel = savedLabel ?: savedFile.nameWithoutExtension
                            activateModel(savedFile, currentModelLabel!!)
                        } else {
                            preferences.edit().remove(KEY_MODEL_FILE).remove(KEY_MODEL_LABEL).apply()
                            renderModelRequired(getString(R.string.model_not_selected))
                        }
                    }
                    else -> throw IllegalStateException(getString(R.string.engine_init_failed))
                }
            } catch (error: Exception) {
                modelReady = false
                val message = getString(
                    if (engineInitialized) R.string.model_load_failed else R.string.engine_init_failed
                )
                if (!engineInitialized) currentModelFile = null
                renderModelRequired(message)
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                LogError.record(error)
            } finally {
                isBusy = false
                updateControls()
            }
        }
    }

    private fun importModel(uri: Uri) {
        if (!engineInitialized || isBusy || generationJob?.isActive == true) return

        lifecycleScope.launch {
            isBusy = true
            modelProgress.isIndeterminate = true
            modelProgress.visibility = android.view.View.VISIBLE
            modelStatus.text = getString(R.string.model_importing)
            updateControls()
            var importedFile: File? = null
            try {
                val source = withContext(Dispatchers.IO) { queryModelSource(uri) }
                if (source.sizeBytes != null) {
                    val available = StatFs(filesDir.absolutePath).availableBytes
                    if (source.sizeBytes > available) throw InsufficientStorageException()
                }

                val metadata = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { input ->
                        GgufMetadataReader.create().readStructuredMetadata(input)
                    } ?: throw IOException("No se pudo leer el archivo seleccionado.")
                }
                val modelName = safeModelName(source.displayName, metadata)
                val modelLabel = source.displayName
                    ?.removeSuffix(GGUF_EXTENSION)
                    ?.takeIf { it.isNotBlank() }
                    ?: metadata.filename()
                    ?: getString(R.string.local_model_fallback)

                importedFile = copyModel(uri, modelName, source.sizeBytes)
                modelProgress.isIndeterminate = true
                modelStatus.text = getString(R.string.model_loading)
                val activated = activateModel(importedFile, modelLabel)
                if (!activated) importedFile.delete()
            } catch (error: InsufficientStorageException) {
                renderOperationError(getString(R.string.not_enough_storage))
            } catch (error: Exception) {
                importedFile?.takeIf { it != currentModelFile }?.delete()
                renderOperationError(
                    if (error is UnsupportedArchitectureException) {
                        getString(R.string.model_load_failed)
                    } else {
                        getString(R.string.model_import_failed)
                    }
                )
                LogError.record(error)
            } finally {
                isBusy = false
                modelProgress.visibility = android.view.View.GONE
                updateControls()
            }
        }
    }

    private suspend fun activateModel(file: File, label: String): Boolean {
        val previousLabel = currentModelLabel
        val previousFile = currentModelFile?.takeIf { modelReady && it.isFile && it != file }
        if (modelReady && currentModelFile == file) {
            withContext(Dispatchers.IO) { engine.resetConversation(SYSTEM_PROMPT) }
            messageAdapter.clearMessages()
            currentModelLabel = label
            renderModelReady()
            return true
        }

        try {
            when (engine.state.value) {
                is InferenceEngine.State.ModelReady,
                is InferenceEngine.State.Error -> withContext(Dispatchers.IO) { engine.cleanUp() }
                else -> Unit
            }
            withContext(Dispatchers.IO) {
                engine.loadModel(file.absolutePath)
                engine.setSystemPrompt(SYSTEM_PROMPT)
            }
            currentModelFile = file
            currentModelLabel = label
            modelReady = true
            getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                .putString(KEY_MODEL_FILE, file.name)
                .putString(KEY_MODEL_LABEL, label)
                .apply()
            messageAdapter.clearMessages()
            previousFile?.delete()
            renderModelReady()
            return true
        } catch (loadError: Exception) {
            try {
                if (engine.state.value is InferenceEngine.State.Error) {
                    withContext(Dispatchers.IO) { engine.cleanUp() }
                }
                if (previousFile != null && previousFile.isFile) {
                    withContext(Dispatchers.IO) {
                        engine.loadModel(previousFile.absolutePath)
                        engine.setSystemPrompt(SYSTEM_PROMPT)
                    }
                    currentModelFile = previousFile
                    currentModelLabel = previousLabel ?: previousFile.nameWithoutExtension.substringAfter('-', previousFile.nameWithoutExtension)
                    modelReady = true
                    getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                        .putString(KEY_MODEL_FILE, previousFile.name)
                        .putString(KEY_MODEL_LABEL, currentModelLabel)
                        .apply()
                    messageAdapter.clearMessages()
                    Toast.makeText(this, getString(R.string.previous_model_restored), Toast.LENGTH_LONG).show()
                    renderModelReady()
                    return false
                }
            } catch (restoreError: Exception) {
                LogError.record(restoreError)
            }

            currentModelFile = null
            currentModelLabel = null
            modelReady = false
            getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                .remove(KEY_MODEL_FILE)
                .remove(KEY_MODEL_LABEL)
                .apply()
            try {
                if (engine.state.value is InferenceEngine.State.Error) {
                    withContext(Dispatchers.IO) { engine.cleanUp() }
                }
            } catch (cleanupError: Exception) {
                LogError.record(cleanupError)
            }
            throw loadError
        }
    }

    private suspend fun copyModel(uri: Uri, fileName: String, expectedSize: Long?): File =
        withContext(Dispatchers.IO) {
            val directory = ensureModelsDirectory()
            val destination = File(directory, "${UUID.randomUUID()}-$fileName")
            val partial = File(directory, "${destination.name}.partial")
            var copiedBytes = 0L
            var lastProgressAt = 0L
            try {
                val input = contentResolver.openInputStream(uri)
                    ?: throw IOException("No se pudo abrir el archivo seleccionado.")
                input.use { source ->
                    FileOutputStream(partial).use { output ->
                        val buffer = ByteArray(COPY_BUFFER_SIZE)
                        while (true) {
                            val count = source.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            copiedBytes += count
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastProgressAt >= PROGRESS_INTERVAL_MS) {
                                lastProgressAt = now
                                withContext(Dispatchers.Main) {
                                    updateImportProgress(copiedBytes, expectedSize)
                                }
                            }
                        }
                        output.fd.sync()
                    }
                }
                if (expectedSize != null && expectedSize > 0 && copiedBytes != expectedSize) {
                    throw IOException("El tamaño del archivo cambió durante la copia.")
                }
                if (!partial.renameTo(destination)) throw IOException("No se pudo guardar el modelo.")
                destination
            } catch (error: Exception) {
                partial.delete()
                throw error
            }
        }

    private fun queryModelSource(uri: Uri): ModelSource {
        var displayName: String? = null
        var sizeBytes: Long? = null
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameColumn >= 0) displayName = cursor.getString(nameColumn)
                    if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) {
                        cursor.getLong(sizeColumn).takeIf { it >= 0 }?.let { sizeBytes = it }
                    }
                }
            }
        return ModelSource(displayName, sizeBytes)
    }

    private fun safeModelName(displayName: String?, metadata: GgufMetadata): String {
        val rawName = displayName?.takeIf { it.isNotBlank() } ?: metadata.filename() ?: "melanie-model"
        val filename = rawName.substringAfterLast('/').substringAfterLast('\\')
        val withoutExtension = if (filename.endsWith(GGUF_EXTENSION, ignoreCase = true)) {
            filename.dropLast(GGUF_EXTENSION.length)
        } else {
            filename
        }
        val baseName = withoutExtension
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', '_')
            .take(MAX_MODEL_NAME_LENGTH)
            .ifBlank { "melanie-model" }
        return "$baseName$GGUF_EXTENSION"
    }

    private fun ensureModelsDirectory(): File = File(filesDir, DIRECTORY_MODELS).also { directory ->
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("No se pudo crear la carpeta privada de modelos.")
        }
    }

    private fun updateImportProgress(copiedBytes: Long, totalBytes: Long?) {
        modelProgress.visibility = android.view.View.VISIBLE
        if (totalBytes != null && totalBytes > 0) {
            modelProgress.isIndeterminate = false
            modelProgress.progress = ((copiedBytes.toDouble() / totalBytes) * 100).toInt().coerceIn(0, 100)
            modelStatus.text = getString(
                R.string.model_import_progress,
                formatBytes(copiedBytes),
                formatBytes(totalBytes)
            )
        } else {
            modelProgress.isIndeterminate = true
            modelStatus.text = getString(R.string.model_import_unknown_progress, formatBytes(copiedBytes))
        }
    }

    private fun formatBytes(value: Long): String =
        String.format(Locale.getDefault(), "%.1f MB", value / BYTES_PER_MEGABYTE)

    private fun renderModelRequired(status: String) {
        modelStatus.text = status
        modelPicker.text = getString(R.string.choose_model)
        emptyMessage.text = getString(R.string.empty_message)
        messagesRv.visibility = android.view.View.GONE
        emptyState.visibility = android.view.View.VISIBLE
        modelProgress.visibility = android.view.View.GONE
        updateControls()
    }

    private fun renderModelReady() {
        val label = currentModelLabel ?: getString(R.string.local_model_fallback)
        modelPicker.text = getString(R.string.change_model)
        modelStatus.text = getString(R.string.model_ready_named, label)
        emptyMessage.text = getString(R.string.empty_ready_message)
        modelProgress.visibility = android.view.View.GONE
        updateConversationVisibility()
        updateControls()
    }

    private fun renderOperationError(message: String) {
        modelStatus.text = message
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        if (modelReady) renderModelReady()
        else renderModelRequired(message)
    }

    private fun updateConversationVisibility() {
        val isEmpty = messages.isEmpty()
        messagesRv.visibility = if (isEmpty) android.view.View.GONE else android.view.View.VISIBLE
        emptyState.visibility = if (isEmpty) android.view.View.VISIBLE else android.view.View.GONE
        if (isEmpty) {
            emptyMessage.text = getString(
                if (modelReady) R.string.empty_ready_message else R.string.empty_message
            )
        }
    }

    private fun updateControls() {
        if (!this::modelPicker.isInitialized) return
        val generating = generationJob?.isActive == true
        val canInteract = engineInitialized && !isBusy

        modelPicker.isEnabled = canInteract && !generating
        newChatButton.isEnabled = modelReady && !isBusy && !generating
        userInput.isEnabled = modelReady && !isBusy && !generating
        if (generating) {
            sendButton.setImageResource(R.drawable.ic_stop)
            sendButton.contentDescription = getString(R.string.stop_generation)
            sendButton.isEnabled = true
        } else {
            sendButton.setImageResource(R.drawable.ic_send)
            sendButton.contentDescription = getString(R.string.send_message)
            sendButton.isEnabled = modelReady && !isBusy && userInput.text.isNotBlank()
        }
    }

    private fun sendUserMessage() {
        if (!modelReady || isBusy || generationJob?.isActive == true) return
        val prompt = userInput.text.toString().trim()
        if (prompt.isEmpty()) {
            Toast.makeText(this, getString(R.string.empty_input), Toast.LENGTH_SHORT).show()
            return
        }

        userInput.setText("")
        messageAdapter.addMessage(Message(UUID.randomUUID().toString(), prompt, isUser = true))
        val assistantPosition = messages.size
        messageAdapter.addMessage(Message(UUID.randomUUID().toString(), "", isUser = false))
        updateConversationVisibility()
        messagesRv.scrollToPosition(messages.lastIndex)

        generationJob = lifecycleScope.launch {
            updateControls()
            val assistantText = StringBuilder()
            try {
                engine.sendUserPrompt(prompt).collect { token ->
                    assistantText.append(token)
                    messageAdapter.updateMessage(
                        assistantPosition,
                        messages[assistantPosition].copy(content = assistantText.toString())
                    )
                    messagesRv.scrollToPosition(assistantPosition)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogError.record(error)
                val recovered = recoverModelAfterGenerationError()
                if (recovered) {
                    messageAdapter.clearMessages()
                    Toast.makeText(this@MainActivity, getString(R.string.generation_recovered), Toast.LENGTH_LONG).show()
                } else {
                    modelReady = false
                    Toast.makeText(this@MainActivity, getString(R.string.model_load_failed), Toast.LENGTH_LONG).show()
                }
            } finally {
                isBusy = false
                generationJob = null
                updateConversationVisibility()
                if (modelReady) renderModelReady()
                else renderModelRequired(getString(R.string.model_not_selected))
                updateControls()
            }
        }
        updateControls()
    }

    private suspend fun recoverModelAfterGenerationError(): Boolean {
        val modelFile = currentModelFile?.takeIf { it.isFile } ?: return false
        return try {
            withContext(Dispatchers.IO) {
                if (engine.state.value is InferenceEngine.State.Error) engine.cleanUp()
                engine.loadModel(modelFile.absolutePath)
                engine.setSystemPrompt(SYSTEM_PROMPT)
            }
            true
        } catch (error: Exception) {
            LogError.record(error)
            try {
                if (engine.state.value is InferenceEngine.State.Error) {
                    withContext(Dispatchers.IO) { engine.cleanUp() }
                }
            } catch (cleanupError: Exception) {
                LogError.record(cleanupError)
            }
            false
        }
    }

    private fun stopGeneration() {
        if (generationJob?.isActive != true) return
        isBusy = true
        generationJob?.cancel()
        updateControls()
    }

    private fun startNewChat() {
        if (!modelReady || isBusy || generationJob?.isActive == true) return
        isBusy = true
        modelStatus.text = getString(R.string.new_chat_loading)
        updateControls()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { engine.resetConversation(SYSTEM_PROMPT) }
                messageAdapter.clearMessages()
                updateConversationVisibility()
            } catch (error: Exception) {
                LogError.record(error)
                if (recoverModelAfterGenerationError()) {
                    messageAdapter.clearMessages()
                    Toast.makeText(this@MainActivity, getString(R.string.generation_recovered), Toast.LENGTH_LONG).show()
                } else {
                    modelReady = false
                    renderModelRequired(getString(R.string.new_chat_failed))
                    Toast.makeText(this@MainActivity, getString(R.string.new_chat_failed), Toast.LENGTH_LONG).show()
                }
            } finally {
                isBusy = false
                if (modelReady) renderModelReady()
                updateControls()
            }
        }
    }


    override fun onStop() {
        generationJob?.cancel()
        super.onStop()
    }

    override fun onDestroy() {
        generationJob?.cancel()
        if (isFinishing && this::engine.isInitialized) engine.destroy()
        super.onDestroy()
    }

    private data class ModelSource(val displayName: String?, val sizeBytes: Long?)

    private class InsufficientStorageException : IOException()

    companion object {
        private const val DIRECTORY_MODELS = "models"
        private const val GGUF_EXTENSION = ".gguf"
        private const val PREFERENCES = "melanie_preferences"
        private const val KEY_MODEL_FILE = "selected_model_file"
        private const val KEY_MODEL_LABEL = "selected_model_label"
        private const val MAX_MODEL_NAME_LENGTH = 80
        private const val COPY_BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_INTERVAL_MS = 180L
        private const val BYTES_PER_MEGABYTE = 1024.0 * 1024.0
        private const val SYSTEM_PROMPT =
            "Eres Melanie, una asistente útil, cercana y clara. Responde en español salvo que te pidan otro idioma."
    }
}

private object LogError {
    private const val TAG = "Melanie"
    fun record(error: Throwable) = android.util.Log.e(TAG, error.message ?: "Error", error)
}

private fun GgufMetadata.filename(): String? = when {
    basic.name != null -> {
        basic.name?.let { name ->
            basic.sizeLabel?.let { size -> "$name-$size" } ?: name
        }
    }
    architecture?.architecture != null -> {
        architecture?.architecture?.let { architectureName ->
            basic.uuid?.let { uuid -> "$architectureName-$uuid" }
                ?: "$architectureName-${System.currentTimeMillis()}"
        }
    }
    else -> null
}

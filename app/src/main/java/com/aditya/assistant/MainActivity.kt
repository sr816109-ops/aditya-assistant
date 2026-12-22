package com.aditya.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.telephony.SmsManager
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.*

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var tvStatus: TextView
    private lateinit var tvUserCommand: TextView
    private lateinit var tvAssistantReply: TextView
    private lateinit var btnMic: Button
    private lateinit var tts: TextToSpeech

    private val GEMINI_API_KEY = "AQ.Ab8RN6KsUWlJn2eX0fm6QvoKEh8Vq02gy6BBTUASuppeZ0bgtg"
    private val GEMINI_MODEL = "gemini-4-hydrogen"
    private val client = OkHttpClient()

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val command = matches?.get(0) ?: ""
            tvUserCommand.text = "\"$command\""
            processWithGemini(command)
        } else {
            tvStatus.text = "Aawaz nahi mili, phir se try karo."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvUserCommand = findViewById(R.id.tvUserCommand)
        tvAssistantReply = findViewById(R.id.tvAssistantReply)
        btnMic = findViewById(R.id.btnMic)

        tts = TextToSpeech(this, this)
        requestAllPermissions()

        btnMic.setOnClickListener {
            startVoiceInput()
        }
    }

    private fun requestAllPermissions() {
        val perms = arrayOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.SEND_SMS
        )
        val needed = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 101)
        }
    }

    private fun startVoiceInput() {
        tvStatus.text = "Sun raha hoon..."
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Bolo Aditya...")
        }
        try {
            speechLauncher.launch(intent)
        } catch (e: Exception) {
            tvStatus.text = "Speech recognizer available nahi hai."
        }
    }

    private fun processWithGemini(userText: String) {
        tvStatus.text = "Soch raha hoon..."
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val systemPrompt = """
                    You are Aditya's Assistant, an advanced Android AI agent.
                    Analyze the user's Hindi/Hinglish/English command and respond ONLY with a raw JSON object (no markdown, no backticks).
                    Supported actions:
                    1. {"action": "MAKE_CALL", "target": "contact name", "reply": "short Hinglish reply"}
                    2. {"action": "SEND_SMS", "target": "contact name", "message": "sms text", "reply": "short Hinglish reply"}
                    3. {"action": "OPEN_APP", "target": "app name like whatsapp, youtube, meesho, instagram", "reply": "short Hinglish reply"}
                    4. {"action": "OPEN_SETTING", "target": "WIFI|BLUETOOTH|DISPLAY|SOUND|BATTERY|LOCATION|AIRPLANE|HOTSPOT|APP|MAIN", "reply": "short Hinglish reply"}
                    5. {"action": "CHAT", "target": "", "reply": "helpful short Hinglish answer"}

                    User command: "$userText"
                """.trimIndent()

                val bodyJson = JSONObject().apply {
                    put("model", GEMINI_MODEL)
                    put("input", systemPrompt)
                }

                val url = "https://generativelanguage.googleapis.com/v1beta/interactions"
                val request = Request.Builder()
                    .url(url)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("x-goog-api-key", GEMINI_API_KEY)
                    .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                    .build()

                val response = client.newCall(request).execute()
                val resText = response.body?.string() ?: ""

                if (!response.isSuccessful) {
                    throw Exception("API Error ${response.code}: $resText")
                }

                val jsonRes = JSONObject(resText)
                var rawReply = extractTextFromResponse(jsonRes).trim()
                rawReply = rawReply.replace("```json", "").replace("```", "").trim()

                val actionJson = JSONObject(rawReply)

                withContext(Dispatchers.Main) {
                    executeAction(actionJson)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    tvStatus.text = "Error aaya"
                    tvAssistantReply.text = "Error: ${e.message}"
                }
            }
        }
    }

    private fun extractTextFromResponse(jsonRes: JSONObject): String {
        // Handle Interactions API response formats safely
        if (jsonRes.has("outputs")) {
            val outputs = jsonRes.optJSONArray("outputs")
            if (outputs != null && outputs.length() > 0) {
                val first = outputs.getJSONObject(0)
                if (first.has("text")) return first.getString("text")
            }
        }
        if (jsonRes.has("output")) {
            val out = jsonRes.opt("output")
            if (out is String) return out
            if (out is JSONObject && out.has("text")) return out.getString("text")
        }
        if (jsonRes.has("candidates")) {
            return jsonRes
                .getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
        }
        throw Exception("Unknown API response format: $jsonRes")
    }

    private fun executeAction(json: JSONObject) {
        val action = json.optString("action")
        val target = json.optString("target")
        val message = json.optString("message")
        val reply = json.optString("reply", "Ho gaya Aditya.")

        tvAssistantReply.text = reply
        tvStatus.text = "Done!"
        speak(reply)

        when (action) {
            "MAKE_CALL" -> makeCall(target)
            "SEND_SMS" -> sendSms(target, message)
            "OPEN_APP" -> openApp(target)
            "OPEN_SETTING" -> openSetting(target)
        }
    }

    @SuppressLint("Range")
    private fun findPhoneNumber(name: String): String? {
        val cursor = contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$name%"),
            null
        )
        cursor?.use {
            if (it.moveToFirst()) {
                return it.getString(it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER))
            }
        }
        return null
    }

    private fun makeCall(name: String) {
        val number = findPhoneNumber(name)
        if (number != null) {
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$number"))
            startActivity(intent)
        } else {
            val msg = "$name contact mein nahi mila."
            tvAssistantReply.text = msg
            speak(msg)
        }
    }

    private fun sendSms(name: String, message: String) {
        val number = findPhoneNumber(name)
        if (number != null && message.isNotEmpty()) {
            try {
                val smsManager = getSystemService(SmsManager::class.java)
                smsManager.sendTextMessage(number, null, message, null, null)
            } catch (e: Exception) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("sms:$number")).apply {
                    putExtra("sms_body", message)
                }
                startActivity(intent)
            }
        } else {
            val msg = "$name ko SMS bhejne ke liye number nahi mila."
            tvAssistantReply.text = msg
            speak(msg)
        }
    }

    private fun openApp(appName: String) {
        val pm = packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        val matched = apps.firstOrNull {
            pm.getApplicationLabel(it).toString().contains(appName, ignoreCase = true)
        }
        if (matched != null) {
            val launchIntent = pm.getLaunchIntentForPackage(matched.packageName)
            if (launchIntent != null) startActivity(launchIntent)
        } else {
            val msg = "$appName app phone mein nahi mila."
            tvAssistantReply.text = msg
            speak(msg)
        }
    }

    private fun openSetting(type: String) {
        val action = when (type.uppercase()) {
            "WIFI" -> Settings.ACTION_WIFI_SETTINGS
            "BLUETOOTH" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "DISPLAY" -> Settings.ACTION_DISPLAY_SETTINGS
            "SOUND" -> Settings.ACTION_SOUND_SETTINGS
            "BATTERY" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "LOCATION" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "AIRPLANE" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "APP" -> Settings.ACTION_APPLICATION_SETTINGS
            "HOTSPOT" -> Settings.ACTION_WIRELESS_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        startActivity(Intent(action))
    }

    private fun speak(text: String) {
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale("hi", "IN")
        }
    }

    override fun onDestroy() {
        tts.shutdown()
        super.onDestroy()
    }
}

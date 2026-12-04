package org.nayagram.platform.ai;

import android.content.Context;

import java.util.List;

/**
 * Lightweight local transcription storage wrapper.
 * Active voice transcription uses Telegram's native tinyasr engine with cloud Whisper fallback
 * in TranscribeButton, so the unused LiteRT/TensorFlow Lite native library (~4.3 MB arm64)
 * is no longer bundled.
 */
public class VoiceTranscriptionManager {

    private static final float CONFIDENCE_THRESHOLD = 0.75f;
    private static VoiceTranscriptionManager instance;
    private final VoiceTranscriptionDatabase database;

    public static synchronized VoiceTranscriptionManager getInstance(Context context) {
        if (instance == null) {
            instance = new VoiceTranscriptionManager(context.getApplicationContext());
        }
        return instance;
    }

    private VoiceTranscriptionManager(Context context) {
        this.database = VoiceTranscriptionDatabase.getInstance(context);
    }

    public TranscriptionResult transcribeVoiceMessage(String audioPath, long messageId, long dialogId) {
        return null;
    }

    public List<TranscriptionResult> searchTranscriptions(String query, long dialogId) {
        return database.searchTranscriptions(query, dialogId);
    }

    public TranscriptionResult getTranscription(long messageId) {
        return database.getTranscription(messageId);
    }

    public void deleteTranscription(long messageId) {
        database.deleteTranscription(messageId);
    }

    public void clearAllTranscriptions() {
        database.clearAll();
    }

    public static class TranscriptionResult {
        public long messageId;
        public long dialogId;
        public String text;
        public String languageCode;
        public float confidence;
        public long processingTime;
        public long timestamp;

        public TranscriptionResult(
                long messageId, long dialogId, String text,
                String languageCode, float confidence, long processingTime) {
            this.messageId = messageId;
            this.dialogId = dialogId;
            this.text = text;
            this.languageCode = languageCode;
            this.confidence = confidence;
            this.processingTime = processingTime;
            this.timestamp = System.currentTimeMillis();
        }

        public boolean isHighConfidence() {
            return confidence >= CONFIDENCE_THRESHOLD;
        }

        @Override
        public String toString() {
            return "TranscriptionResult{" +
                    "messageId=" + messageId +
                    ", text='" + text + "'" +
                    ", confidence=" + confidence +
                    ", language='" + languageCode + "'" +
                    ", processingTime=" + processingTime + "ms" +
                    '}';
        }
    }
}

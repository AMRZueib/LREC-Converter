package com.example.lrecconverter.persistence.room

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.lrecconverter.bridge.AttemptError
import com.example.lrecconverter.bridge.AttemptResult
import com.example.lrecconverter.bridge.AttemptSnapshot
import com.example.lrecconverter.bridge.AttemptState

@Entity(
    tableName = "attempts",
    indices = [
        Index(value = ["sequenceOrder"], unique = true),
        Index(value = ["state", "sequenceOrder"]),
    ],
)
data class AttemptEntity(
    @PrimaryKey
    val attemptId: String,
    val jobId: String,
    val sourceRef: String,
    val destinationRef: String,
    val format: String,
    val state: String,
    val stage: String,
    val revision: Long,
    val progress: Int?,
    val resultFormat: String?,
    val resultDurationMs: Long?,
    val resultSizeBytes: Long?,
    val resultOutputRef: String?,
    val errorCode: String?,
    val errorMessage: String?,
    val errorStage: String?,
    val sequenceOrder: Long,
) {
    fun toSnapshot(): AttemptSnapshot {
        val parsedState = AttemptState.fromWire(state)
        val result = if (
            resultFormat != null &&
            resultDurationMs != null &&
            resultSizeBytes != null &&
            resultOutputRef != null
        ) {
            AttemptResult(
                format = resultFormat,
                durationMs = resultDurationMs,
                sizeBytes = resultSizeBytes,
                outputRef = resultOutputRef,
            )
        } else {
            null
        }
        val error = if (errorCode != null && errorMessage != null) {
            AttemptError(
                code = errorCode,
                message = errorMessage,
                stage = errorStage,
            )
        } else {
            null
        }
        return AttemptSnapshot(
            jobId = jobId,
            attemptId = attemptId,
            sourceRef = sourceRef,
            destinationRef = destinationRef,
            format = format,
            state = parsedState,
            stage = stage,
            revision = revision,
            progress = progress,
            result = result,
            error = error,
        )
    }

    companion object {
        fun fromSnapshot(snapshot: AttemptSnapshot, sequenceOrder: Long): AttemptEntity =
            AttemptEntity(
                attemptId = snapshot.attemptId,
                jobId = snapshot.jobId,
                sourceRef = snapshot.sourceRef,
                destinationRef = snapshot.destinationRef,
                format = snapshot.format,
                state = snapshot.state.wireName,
                stage = snapshot.stage,
                revision = snapshot.revision,
                progress = snapshot.progress,
                resultFormat = snapshot.result?.format,
                resultDurationMs = snapshot.result?.durationMs,
                resultSizeBytes = snapshot.result?.sizeBytes,
                resultOutputRef = snapshot.result?.outputRef,
                errorCode = snapshot.error?.code,
                errorMessage = snapshot.error?.message,
                errorStage = snapshot.error?.stage,
                sequenceOrder = sequenceOrder,
            )
    }
}

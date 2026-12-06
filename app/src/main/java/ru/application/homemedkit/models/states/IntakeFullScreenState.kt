package ru.application.homemedkit.models.states

import ru.application.homemedkit.data.dto.Medicine
import ru.application.homemedkit.data.model.IntakeTakenFull

sealed interface IntakeFullScreenState {
    data object Loading : IntakeFullScreenState
    data object Missing : IntakeFullScreenState

    data class Ready(
        val intake: IntakeTakenFull,
        val medicine: Medicine,
        val image: String?
    ) : IntakeFullScreenState
}
package network.orion.app.tasks

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.util.UUID
import network.orion.app.MainActivity
import network.orion.core.commands.tasks.*
import network.orion.core.orchestrator.tasks.*
import network.orion.core.queries.tasks.*
import network.orion.feature.tasks.TasksScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class OrionCommandEditorTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun restoredFormConfirmsOnlyTheOriginallySubmittedTargetWithDisplayedVersion() {
        val requests = mutableListOf<CreateTask>()
        val approvals = mutableListOf<Pair<UUID, Long>>()
        val receipts = mutableListOf<UUID>()
        val actionId = UUID.randomUUID()
        val shown = mutableStateOf(true)
        val gateway = object : TaskGateway {
            override suspend fun create(command: CreateTask): CreateTaskResult {
                requests += command
                return CreateTaskResult.QUEUED
            }
            override suspend fun pending(): List<TaskConfirmation> {
                val request = requests.singleOrNull() ?: return emptyList()
                return listOf(TaskConfirmation(UUID.randomUUID(), 3L, TaskOperation.CREATE, request.title, UUID.randomUUID()),
                    TaskConfirmation(actionId, 9L, TaskOperation.CREATE, request.title, request.taskId))
            }
            override suspend fun confirm(actionId: UUID, displayedVersion: Long): TaskOperationOutcome {
                approvals += actionId to displayedVersion
                return TaskOperationOutcome.APPLIED
            }
            override suspend fun change(command: TaskStatusCommand): TaskStatusResult = error("Unexpected change")
            override suspend fun list(request: GetTasks): TaskPage? = error("Unexpected record listing")
            override suspend fun dismiss(actionId: UUID, displayedVersion: Long): TaskOperationOutcome = error("Unexpected dismissal")
            override suspend fun processPending(): Int = error("Unexpected queue drain")
        }
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    val holder = rememberSaveableStateHolder()
                    if (shown.value) holder.SaveableStateProvider("editor") {
                        TasksScreen(gateway, editor = true, onCreated = { receipts += it })
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Tarefa").performTextInput("Separar os livros")
        compose.onNodeWithText("Criar tarefa").performScrollTo().performClick()
        compose.onNodeWithTag("orion_bound_summary").assertTextContains("Separar os livros")
        compose.runOnIdle { assertTrue(approvals.isEmpty()); shown.value = false }
        compose.onNodeWithTag("orion_tasks_editor").assertDoesNotExist()
        compose.runOnIdle { shown.value = true }
        compose.onNodeWithTag("orion_bound_summary").assertTextContains("Separar os livros")
        compose.runOnIdle { assertTrue(approvals.isEmpty()) }
        compose.onNodeWithText("Confirmar criação").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(actionId to 9L), approvals)
            assertEquals(listOf(requests.single().taskId), receipts)
        }
    }
}

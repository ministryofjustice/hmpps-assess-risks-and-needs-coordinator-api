package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.junit.jupiter.api.BeforeEach
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.config.Clock
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.dto.OasysUserDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.CoordinatorEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventFactory
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventPublisher
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.VersionPayload
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.AAPApi
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Command
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.CreateAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.CommandPromise
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.QueryPromise
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.Query
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.CommandResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.CommandResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.CommandSuccessResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.CommandsResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.CreateAssessmentCommandResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.QueryResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.AAPAssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysVersionEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysVersionService
import java.time.LocalDateTime
import java.util.UUID

/** A fake AAP and mocked persistence shared by the OASys operation tests */
abstract class OperationTestBase {
  protected val now = LocalDateTime.parse("2026-01-09T12:00:00")
  protected val clock: Clock = mock { on { now() } doAnswer { now } }

  protected val aapApi: AAPApi = mock()
  protected val oasysAssociationsService: OasysAssociationsService = mock()
  protected val oasysVersionService: OasysVersionService = mock()

  protected val publishedEvents = mutableListOf<CoordinatorEvent>()
  protected val oasysEventPublisher = OasysEventPublisher { publishedEvents.add(it) }
  protected val oasysEventFactory = OasysEventFactory(clock)
  protected val userDetails = OasysUserDetails(id = "user-id", name = "User Name")
  protected val aapUser = AAPUser(id = "user-id", name = "User Name")
  protected val coordinatorUser = AAPUser(id = "COORDINATOR_API", name = "Coordinator API User")

  protected val oasysAssessmentPk = "1001"
  protected val planUuid: UUID = UUID.randomUUID()
  protected val sanUuid: UUID = UUID.randomUUID()

  // Fake AAP: create commands are answered with the UUID registered for their assessment type, and queries with
  // whatever the test registered for them. Each answer lines up with the request it came from, as AAP does.
  protected val createdUuids = mutableMapOf<String, UUID>()
  protected val queryResults = mutableListOf<(Query<*>) -> QueryResult?>()

  // Every query sent to AAP, whether sent on its own or as promises
  protected val sentQueries = mutableListOf<Query<*>>()

  // Every batch of commands sent to AAP, whether dispatched as plain commands or as promises
  protected val dispatchedBatches = mutableListOf<List<Command<*>>>()

  protected var nextVersion = 1_000_000L
  protected val createdVersions = mutableListOf<OasysVersionEntity>()

  @BeforeEach
  fun setup() {
    createdUuids[AAPAssessmentType.SENTENCE_PLAN.name] = planUuid
    createdUuids[AAPAssessmentType.STRENGTHS_AND_NEEDS.name] = sanUuid

    // Mockito can't tell the dispatch(List<Command>) and dispatch(List<CommandPromise>) overloads apart (they only differ
    // by return type), so one answer serves both, based on what the batch holds.
    whenever(aapApi.dispatch(any<List<Command<*>>>())).doAnswer { invocation ->
      val batch = invocation.getArgument<List<Any>>(0)
      val promises = batch.filterIsInstance<CommandPromise<*>>()
      if (promises.isNotEmpty()) {
        dispatchedBatches.add(promises.map { it.command })
        promises.forEach { it.resolve(resultFor(it.command)) }
        null
      } else {
        val commands = batch.filterIsInstance<Command<*>>().also(dispatchedBatches::add)
        CommandsResponse(commands.map { CommandResponse(request = it, result = resultFor(it)) })
      }
    }

    whenever(aapApi.query(any<List<QueryPromise<*>>>())).doAnswer { invocation ->
      invocation.getArgument<List<QueryPromise<*>>>(0).forEach { promise -> promise.resolve(resultFor(promise.query)) }
    }
    whenever(aapApi.query(any<Query<QueryResult>>())).doAnswer { invocation -> resultFor(invocation.getArgument<Query<*>>(0)) }

    whenever(oasysAssociationsService.save(any())).doAnswer { it.getArgument(0) }
    // Built on the finders the tests stub, so they're exercised for real
    whenever(oasysAssociationsService.associationsFor(any())).thenCallRealMethod()
    whenever(oasysAssociationsService.versionTo(any())).thenCallRealMethod()
    whenever(oasysAssociationsService.getExistingAssociationTypes(any())).thenReturn(emptyList())

    whenever(oasysVersionService.createVersionFor(any(), any())).doAnswer { invocation ->
      OasysVersionEntity(createdBy = invocation.getArgument(0), version = nextVersion++, entityUuid = invocation.getArgument(1))
        .also(createdVersions::add)
    }
    whenever(oasysVersionService.updateVersion(any(), any(), any())).doAnswer { invocation ->
      OasysVersionEntity(createdBy = invocation.getArgument(0), entityUuid = invocation.getArgument(1), version = invocation.getArgument(2))
    }
    whenever(oasysVersionService.softDeleteVersions(any(), any(), anyOrNull())).doAnswer { invocation ->
      OasysVersionEntity(createdBy = OasysEvent.CREATED, entityUuid = invocation.getArgument(0), version = invocation.getArgument(1), deleted = true)
    }
    whenever(oasysVersionService.undeleteVersions(any(), any(), anyOrNull())).doAnswer { invocation ->
      OasysVersionEntity(createdBy = OasysEvent.CREATED, entityUuid = invocation.getArgument(0), version = invocation.getArgument(1))
    }
  }

  protected fun association(
    entityType: EntityType,
    entityUuid: UUID = if (entityType == EntityType.AAP_PLAN) planUuid else sanUuid,
    oasysAssessmentPk: String = this.oasysAssessmentPk,
    baseVersion: Long = 0,
    createdAt: LocalDateTime = now.minusDays(1),
    deleted: Boolean = false,
  ) = OasysAssociationEntity(
    id = 1,
    entityType = entityType,
    entityUuid = entityUuid,
    oasysAssessmentPk = oasysAssessmentPk,
    baseVersion = baseVersion,
    createdAt = createdAt,
    regionPrisonCode = "MDI",
    deleted = deleted,
  )

  protected fun givenAssociations(vararg associations: OasysAssociationEntity) {
    whenever(oasysAssociationsService.findAssociationsByPk(oasysAssessmentPk)).thenReturn(associations.toList())
  }

  protected fun resultFor(command: Command<*>): CommandResult = when (command) {
    is CreateAssessmentCommand -> CreateAssessmentCommandResult(assessmentUuid = createdUuids.getValue(command.assessmentType))
    else -> CommandSuccessResult()
  }

  protected fun resultFor(query: Query<*>): QueryResult {
    sentQueries.add(query)
    return queryResults.firstNotNullOfOrNull { it(query) } ?: error("No AAP query result registered for $query")
  }

  protected fun dispatchedCommands(): List<Command<*>> = dispatchedBatches.single()

  protected fun givenAapIsDown() {
    // Also covers dispatch(List<CommandPromise>), as Mockito treats the two overloads as one method
    doThrow(CoordinatorException("AAP is down")).whenever(aapApi).dispatch(any<List<Command<*>>>())
  }

  protected fun dispatchedQueries(): List<Query<*>> = sentQueries.toList()

  protected fun versionPayloads() = publishedEvents.map { it.message as VersionPayload }
}

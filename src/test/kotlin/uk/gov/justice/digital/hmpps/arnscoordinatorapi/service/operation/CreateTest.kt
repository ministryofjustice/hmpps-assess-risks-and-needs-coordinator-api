package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.config.toAAPTimestamp
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.AssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysCreateRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.SanAssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.dto.OasysUserDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.dto.SubjectDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.ConflictException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsForEntityException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.ClearAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.CreateAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.IdentifierType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.PropertyValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Timeline
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateAssessmentPropertiesCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateFlagsCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.PrepopulateFromOasys
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.StartNewPeriodOfSupervision
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.UpdateOasysDataMapping
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.AssessmentVersionQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.AssessmentVersionQueryResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.SingleValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.AAPAssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.plan.PlanType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import java.util.UUID

class CreateTest : OperationTestBase() {
  private val operation = Create(oasysAssociationsService, oasysVersionService, oasysEventPublisher, oasysEventFactory, aapApi, clock)

  private val nowTimestamp = now.toAAPTimestamp()

  private fun request(
    assessmentType: AssessmentType = AssessmentType.SAN_SP,
    previousOasysSanPk: String? = null,
    previousOasysSpPk: String? = null,
    newPeriodOfSupervision: String? = null,
    sanAssessmentType: SanAssessmentType? = null,
    oasysData: Map<String, Any?>? = null,
  ) = OasysCreateRequest(
    oasysAssessmentPk = oasysAssessmentPk,
    previousOasysSanPk = previousOasysSanPk,
    previousOasysSpPk = previousOasysSpPk,
    regionPrisonCode = "MDI",
    planType = PlanType.INITIAL,
    assessmentType = assessmentType,
    userDetails = userDetails,
    newPeriodOfSupervision = newPeriodOfSupervision,
    sanAssessmentType = sanAssessmentType,
    oasysData = oasysData,
  )

  private fun savedAssociations(): List<OasysAssociationEntity> = argumentCaptor<OasysAssociationEntity>()
    .apply { verify(oasysAssociationsService, atLeast(0)).save(capture()) }
    .allValues

  private fun givenPreviousAssociation(entityType: EntityType, previousPk: String, entityUuid: UUID) {
    whenever(oasysAssociationsService.findAssociationsByPkAndType(previousPk, entityType))
      .thenReturn(listOf(association(entityType, entityUuid = entityUuid, oasysAssessmentPk = previousPk)))
  }

  private fun givenExistingSan(sanUuid: UUID, sanAssessmentType: SanAssessmentType?, formVersion: String = "v1.0") {
    queryResults.add { query ->
      AssessmentVersionQueryResult(
        assessmentUuid = sanUuid,
        aggregateUuid = UUID.randomUUID(),
        assessmentType = AAPAssessmentType.STRENGTHS_AND_NEEDS.name,
        formVersion = formVersion,
        createdAt = now.minusDays(1),
        updatedAt = now.minusHours(1),
        answers = emptyMap(),
        properties = listOfNotNull(sanAssessmentType?.let { "SAN_ASSESSMENT_TYPE" to SingleValue(it.name) }).toMap(),
        collections = emptyList(),
        collaborators = emptySet(),
        identifiers = emptyMap(),
      ).takeIf { query.assessmentIdentifier.uuid == sanUuid }
    }
  }

  private fun noQueriesWereSent() = assertThat(dispatchedQueries()).isEmpty()

  @Test
  fun `throws a conflict when the PK already has associations`() {
    whenever(oasysAssociationsService.getExistingAssociationTypes(oasysAssessmentPk)).thenReturn(listOf(EntityType.AAP_SAN))

    val exception = assertThrows<ConflictException> { operation.execute(request()) }

    assertThat(exception.message).isEqualTo("Cannot create due to conflicting associations: AAP_SAN")
    assertThat(dispatchedBatches).isEmpty()
    assertThat(publishedEvents).isEmpty()
  }

  @Test
  fun `creates a new SP and SAN when there are no previous PKs`() {
    val response = operation.execute(request())

    val commands = dispatchedCommands()
    assertThat(commands).hasSize(2)
    assertThat(commands.map { (it as CreateAssessmentCommand).assessmentType })
      .containsExactly(AAPAssessmentType.SENTENCE_PLAN.name, AAPAssessmentType.STRENGTHS_AND_NEEDS.name)
    assertThat(commands.map { it.user }).containsOnly(aapUser)
    commands.forEach { assertThat((it as CreateAssessmentCommand).flags).containsExactly("SAN_BETA") }

    assertThat(savedAssociations().map { Triple(it.entityType, it.entityUuid, it.oasysAssessmentPk) }).containsExactlyInAnyOrder(
      Triple(EntityType.AAP_PLAN, planUuid, oasysAssessmentPk),
      Triple(EntityType.AAP_SAN, sanUuid, oasysAssessmentPk),
    )
    assertThat(savedAssociations().map { it.regionPrisonCode }).containsOnly("MDI")

    val planVersion = createdVersions.single { it.entityUuid == planUuid }
    val sanVersion = createdVersions.single { it.entityUuid == sanUuid }
    assertThat(createdVersions.map { it.createdBy }).containsOnly(OasysEvent.CREATED)
    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(response.sentencePlanVersion).isEqualTo(planVersion.version)
    assertThat(response.sanAssessmentId).isEqualTo(sanUuid)
    assertThat(response.sanAssessmentVersion).isEqualTo(sanVersion.version)

    assertThat(publishedEvents).hasSize(1)
    assertThat(publishedEvents.single().entityUuid).isEqualTo(planUuid)
    assertThat(versionPayloads().single().oasysEvent).isEqualTo(OasysEvent.CREATED)
  }

  @Test
  fun `builds the SP create command with the plan type and subject identifiers`() {
    operation.execute(request().copy(subjectDetails = SubjectDetails(crn = "X123456", nomisId = "A1234BC")))

    val planCommand = dispatchedCommands().filterIsInstance<CreateAssessmentCommand>().first()
    assertThat(planCommand.formVersion).isEqualTo("v1.0")
    assertThat(planCommand.properties).isEqualTo(mapOf("PLAN_TYPE" to PropertyValue(type = "Single", value = "INITIAL")))
    assertThat(planCommand.identifiers?.mapKeys { it.key.name }).isEqualTo(mapOf("CRN" to "X123456", "NOMIS_ID" to "A1234BC"))
  }

  @Test
  fun `only creates a sentence plan for an SP assessment`() {
    val response = operation.execute(request(assessmentType = AssessmentType.SP))

    val commands = dispatchedCommands()
    assertThat(commands).hasSize(1)
    assertThat((commands.single() as CreateAssessmentCommand).assessmentType).isEqualTo(AAPAssessmentType.SENTENCE_PLAN.name)
    assertThat((commands.single() as CreateAssessmentCommand).flags).isEmpty()
    assertThat(savedAssociations().map { it.entityType }).containsExactly(EntityType.AAP_PLAN)
    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(response.sanAssessmentId).isEqualTo(UUID(0, 0))
  }

  @Test
  fun `ignores a previous SAN PK for an SP assessment`() {
    operation.execute(request(assessmentType = AssessmentType.SP, previousOasysSanPk = "999"))

    verify(oasysAssociationsService, never()).findAssociationsByPkAndType("999", EntityType.AAP_SAN)
    assertThat(savedAssociations().map { it.entityType }).containsExactly(EntityType.AAP_PLAN)
  }

  @Test
  fun `links an existing SP and creates a new SAN`() {
    val existingPlanUuid = UUID.randomUUID()
    givenPreviousAssociation(EntityType.AAP_PLAN, "999", existingPlanUuid)

    val response = operation.execute(request(previousOasysSpPk = "999"))

    val commands = dispatchedCommands()
    assertThat(commands.filterIsInstance<CreateAssessmentCommand>().map { it.assessmentType })
      .containsExactly(AAPAssessmentType.STRENGTHS_AND_NEEDS.name)
    assertThat(commands.filterIsInstance<UpdateFlagsCommand>().single())
      .isEqualTo(
        UpdateFlagsCommand(
          assessmentUuid = existingPlanUuid,
          user = aapUser,
          flags = listOf("SAN_BETA"),
          timeline = Timeline(type = "FLAGS_UPDATED"),
        ),
      )

    val clonedPlanVersion = createdVersions.single { it.entityUuid == existingPlanUuid }
    assertThat(clonedPlanVersion.createdBy).isEqualTo(OasysEvent.CLONED)

    val savedPlan = savedAssociations().single { it.entityType == EntityType.AAP_PLAN }
    assertThat(savedPlan.entityUuid).isEqualTo(existingPlanUuid)
    assertThat(savedPlan.oasysAssessmentPk).isEqualTo(oasysAssessmentPk)
    assertThat(savedPlan.baseVersion).isEqualTo(clonedPlanVersion.version)
    assertThat(savedAssociations().single { it.entityType == EntityType.AAP_SAN }.entityUuid).isEqualTo(sanUuid)

    assertThat(response.sentencePlanId).isEqualTo(existingPlanUuid)
    assertThat(response.sanAssessmentId).isEqualTo(sanUuid)
    assertThat(versionPayloads().single().oasysEvent).isEqualTo(OasysEvent.CLONED)
  }

  @Test
  fun `links an existing SAN and creates a new SP`() {
    val existingSanUuid = UUID.randomUUID()
    givenPreviousAssociation(EntityType.AAP_SAN, "999", existingSanUuid)

    val response = operation.execute(request(previousOasysSanPk = "999"))

    val commands = dispatchedCommands()
    assertThat(commands.filterIsInstance<CreateAssessmentCommand>().map { it.assessmentType })
      .containsExactly(AAPAssessmentType.SENTENCE_PLAN.name)
    assertThat(commands.filterIsInstance<UpdateFlagsCommand>().single().assessmentUuid).isEqualTo(existingSanUuid)
    assertThat(createdVersions.single { it.entityUuid == existingSanUuid }.createdBy).isEqualTo(OasysEvent.CLONED)
    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(response.sanAssessmentId).isEqualTo(existingSanUuid)
  }

  @Test
  fun `links both existing entities when both previous PKs are supplied`() {
    val existingPlanUuid = UUID.randomUUID()
    val existingSanUuid = UUID.randomUUID()
    givenPreviousAssociation(EntityType.AAP_PLAN, "998", existingPlanUuid)
    givenPreviousAssociation(EntityType.AAP_SAN, "999", existingSanUuid)

    val response = operation.execute(request(previousOasysSpPk = "998", previousOasysSanPk = "999"))

    val commands = dispatchedCommands()
    assertThat(commands.filterIsInstance<CreateAssessmentCommand>()).isEmpty()
    assertThat(commands.filterIsInstance<UpdateFlagsCommand>().map { it.assessmentUuid }).containsExactly(existingPlanUuid, existingSanUuid)
    assertThat(createdVersions.map { it.createdBy }).containsOnly(OasysEvent.CLONED)
    assertThat(response.sentencePlanId).isEqualTo(existingPlanUuid)
    assertThat(response.sanAssessmentId).isEqualTo(existingSanUuid)
  }

  @Test
  fun `clears the AAP flags when an SP assessment links an existing sentence plan`() {
    val existingPlanUuid = UUID.randomUUID()
    givenPreviousAssociation(EntityType.AAP_PLAN, "999", existingPlanUuid)

    operation.execute(request(assessmentType = AssessmentType.SP, previousOasysSpPk = "999"))

    assertThat(dispatchedCommands().single()).isInstanceOf(UpdateFlagsCommand::class.java)
    assertThat((dispatchedCommands().single() as UpdateFlagsCommand).flags).isEmpty()
  }

  @ParameterizedTest
  @EnumSource(EntityType::class)
  fun `throws not found when a previous PK has no association`(entityType: EntityType) {
    whenever(oasysAssociationsService.findAssociationsByPkAndType("999", entityType)).thenReturn(emptyList())

    val exception = assertThrows<NoAssociationsForEntityException> {
      operation.execute(
        when (entityType) {
          EntityType.AAP_PLAN -> request(previousOasysSpPk = "999")
          EntityType.AAP_SAN -> request(previousOasysSanPk = "999")
        },
      )
    }

    assertThat(exception.message).isEqualTo("No $entityType association found for PK 999")
    assertThat(dispatchedBatches).isEmpty()
    verify(oasysAssociationsService, never()).save(any())
    assertThat(publishedEvents).isEmpty()
  }

  @Test
  fun `resets an existing sentence plan for a new period of supervision`() {
    val existingPlanUuid = UUID.randomUUID()
    givenPreviousAssociation(EntityType.AAP_PLAN, "999", existingPlanUuid)

    val response = operation.execute(request(assessmentType = AssessmentType.SP, previousOasysSpPk = "999", newPeriodOfSupervision = "Y"))

    val commands = dispatchedCommands()
    assertThat(commands.size).isEqualTo(2)
    assertThat(commands.filterIsInstance<UpdateFlagsCommand>().single().assessmentUuid).isEqualTo(existingPlanUuid)
    commands.filterIsInstance<UpdateAssessmentPropertiesCommand>().single().let {
      assertThat(it.assessmentUuid).isEqualTo(existingPlanUuid)
      assertThat(it.hooks).isEqualTo(listOf(StartNewPeriodOfSupervision))
    }

    val planVersion = createdVersions.single()
    assertThat(planVersion.createdBy).isEqualTo(OasysEvent.CREATED)
    assertThat(response.sentencePlanVersion).isEqualTo(planVersion.version)
    assertThat(versionPayloads().single().oasysEvent).isEqualTo(OasysEvent.CREATED)
  }

  @Test
  fun `does not reset the plan when it is not a new period of supervision`() {
    givenPreviousAssociation(EntityType.AAP_PLAN, "999", UUID.randomUUID())

    operation.execute(request(assessmentType = AssessmentType.SP, previousOasysSpPk = "999", newPeriodOfSupervision = "N"))

    assertThat(dispatchedCommands().filterIsInstance<UpdateAssessmentPropertiesCommand>()).isEmpty()
    assertThat(createdVersions.single().createdBy).isEqualTo(OasysEvent.CLONED)
  }

  @Test
  fun `creates a new sentence plan for a new period of supervision when there is no previous SP`() {
    val response = operation.execute(request(assessmentType = AssessmentType.SP, newPeriodOfSupervision = "Y"))

    assertThat((dispatchedCommands().single() as CreateAssessmentCommand).assessmentType).isEqualTo(AAPAssessmentType.SENTENCE_PLAN.name)
    assertThat(response.sentencePlanId).isEqualTo(planUuid)
  }

  @Test
  fun `does not store associations or publish an event when AAP fails`() {
    givenPreviousAssociation(EntityType.AAP_PLAN, "999", UUID.randomUUID())
    givenAapIsDown()

    assertThrows<CoordinatorException> { operation.execute(request(previousOasysSpPk = "999")) }

    verify(oasysAssociationsService, never()).save(any())
    verify(oasysVersionService, never()).createVersionFor(any(), any())
    assertThat(publishedEvents).isEmpty()
  }

  @Test
  fun `sends OASys data only on the SAN create command`() {
    operation.execute(request(sanAssessmentType = SanAssessmentType.COMMUNITY, oasysData = mapOf("o3-4" to "2")))

    val creates = dispatchedCommands().filterIsInstance<CreateAssessmentCommand>().associateBy { it.assessmentType }
    assertThat(creates.getValue(AAPAssessmentType.STRENGTHS_AND_NEEDS.name).hooks).contains(PrepopulateFromOasys(mapOf("o3-4" to "2")))
    assertThat(creates.getValue(AAPAssessmentType.SENTENCE_PLAN.name).hooks).isNull()
    assertThat(creates.getValue(AAPAssessmentType.STRENGTHS_AND_NEEDS.name).properties?.get("OASYS_CREATED"))
      .isEqualTo(PropertyValue(type = "Single", value = nowTimestamp))
  }

  @Test
  fun `records the OASys link on a linked SAN but not on a linked SP`() {
    val existingPlanUuid = UUID.randomUUID()
    val existingSanUuid = UUID.randomUUID()
    givenPreviousAssociation(EntityType.AAP_PLAN, "998", existingPlanUuid)
    givenPreviousAssociation(EntityType.AAP_SAN, "999", existingSanUuid)

    operation.execute(request(previousOasysSpPk = "998", previousOasysSanPk = "999", oasysData = mapOf("o3-4" to "2")))

    val propertyUpdates = dispatchedCommands().filterIsInstance<UpdateAssessmentPropertiesCommand>()
    assertThat(propertyUpdates.single()).isEqualTo(
      UpdateAssessmentPropertiesCommand(
        assessmentUuid = existingSanUuid,
        user = aapUser,
        added = mapOf("OASYS_LINKED" to PropertyValue(type = "Single", value = nowTimestamp)),
      ),
    )
    assertThat(dispatchedCommands()).noneMatch { it.hooks.orEmpty().any { hook -> hook is PrepopulateFromOasys } }
  }

  @Test
  fun `records the OASys link and SAN assessment type on a linked SAN`() {
    val existingSanUuid = UUID.randomUUID()
    givenPreviousAssociation(EntityType.AAP_SAN, "999", existingSanUuid)
    givenExistingSan(existingSanUuid, SanAssessmentType.CUSTODY)

    operation.execute(request(previousOasysSanPk = "999", sanAssessmentType = SanAssessmentType.CUSTODY))

    assertThat(dispatchedCommands().filterIsInstance<UpdateAssessmentPropertiesCommand>().single()).isEqualTo(
      UpdateAssessmentPropertiesCommand(
        assessmentUuid = existingSanUuid,
        user = aapUser,
        added = mapOf(
          "OASYS_LINKED" to PropertyValue(type = "Single", value = nowTimestamp),
          "SAN_ASSESSMENT_TYPE" to PropertyValue(type = "Single", value = "CUSTODY"),
        ),
      ),
    )
  }

  @Nested
  inner class PathwayChange {
    private val existingSanUuid = UUID.randomUUID()

    @BeforeEach
    fun givenLinkedSan() {
      givenPreviousAssociation(EntityType.AAP_SAN, "999", existingSanUuid)
    }

    @Test
    fun `does not look up the SAN when no SAN assessment type is supplied`() {
      operation.execute(request(previousOasysSanPk = "999"))

      noQueriesWereSent()
      assertThat(dispatchedCommands().filterIsInstance<ClearAssessmentCommand>()).isEmpty()
    }

    @Test
    fun `does not clear the SAN when the pathway is unchanged`() {
      givenExistingSan(existingSanUuid, SanAssessmentType.CUSTODY)

      operation.execute(request(previousOasysSanPk = "999", sanAssessmentType = SanAssessmentType.CUSTODY))

      assertThat((dispatchedQueries().single() as AssessmentVersionQuery).assessmentIdentifier.uuid).isEqualTo(existingSanUuid)
      assertThat(dispatchedCommands().filterIsInstance<ClearAssessmentCommand>()).isEmpty()
    }

    @Test
    fun `treats a SAN without a pathway as COMMUNITY`() {
      givenExistingSan(existingSanUuid, sanAssessmentType = null)

      operation.execute(request(previousOasysSanPk = "999", sanAssessmentType = SanAssessmentType.COMMUNITY))

      assertThat(dispatchedCommands().filterIsInstance<ClearAssessmentCommand>()).isEmpty()
    }

    @Test
    fun `clears the SAN when it moves to a different pathway`() {
      givenExistingSan(existingSanUuid, sanAssessmentType = null, formVersion = "v1.0")

      val response = operation.execute(request(previousOasysSanPk = "999", sanAssessmentType = SanAssessmentType.CUSTODY))

      val commands = dispatchedCommands()
      val clear = commands.filterIsInstance<ClearAssessmentCommand>().single()
      assertThat(clear.assessmentUuid).isEqualTo(existingSanUuid)
      assertThat(clear.user).isEqualTo(aapUser)
      assertThat(clear.properties).containsExactly("*_section_complete", "is_user_submitted_*")
      assertThat(clear.collections).containsExactly("OFFENCE_ANALYSIS_VICTIM")
      assertThat(clear.timeline).isEqualTo(Timeline(type = "PATHWAY_CHANGE", data = mapOf("previousPathway" to "COMMUNITY", "newPathway" to "CUSTODY")))
      assertThat((clear.hooks?.single() as UpdateOasysDataMapping).formConfig.fields).isNotEmpty()

      // The SAN is cleared after its flags are updated, and the link is recorded last
      val sanCommands = commands.filter {
        it is UpdateFlagsCommand &&
          it.assessmentUuid == existingSanUuid ||
          it is ClearAssessmentCommand ||
          it is UpdateAssessmentPropertiesCommand
      }
      assertThat(sanCommands.map { it::class }).containsExactly(
        UpdateFlagsCommand::class,
        ClearAssessmentCommand::class,
        UpdateAssessmentPropertiesCommand::class,
      )
      assertThat((sanCommands.last() as UpdateAssessmentPropertiesCommand).added["SAN_ASSESSMENT_TYPE"])
        .isEqualTo(PropertyValue(type = "Single", value = "CUSTODY"))

      val sanVersion = createdVersions.single { it.entityUuid == existingSanUuid }
      assertThat(sanVersion.createdBy).isEqualTo(OasysEvent.CLONED)
      assertThat(response.sanAssessmentVersion).isEqualTo(sanVersion.version)
    }

    @Test
    fun `clears a custody SAN moving to community using its own form version`() {
      givenExistingSan(existingSanUuid, SanAssessmentType.CUSTODY, formVersion = "v2.0")

      operation.execute(request(previousOasysSanPk = "999", sanAssessmentType = SanAssessmentType.COMMUNITY))

      val clear = dispatchedCommands().filterIsInstance<ClearAssessmentCommand>().single()
      assertThat(clear.timeline.data).isEqualTo(mapOf("previousPathway" to "CUSTODY", "newPathway" to "COMMUNITY"))
    }

    @Test
    fun `does not change the pathway of a linked SP`() {
      givenPreviousAssociation(EntityType.AAP_PLAN, "998", UUID.randomUUID())

      operation.execute(request(assessmentType = AssessmentType.SP, previousOasysSpPk = "998", sanAssessmentType = SanAssessmentType.CUSTODY))

      noQueriesWereSent()
      assertThat(dispatchedCommands().single()).isInstanceOf(UpdateFlagsCommand::class.java)
    }
  }

  @Nested
  inner class PlanCommand {
    private val request = OasysCreateRequest(
      oasysAssessmentPk = "1001",
      planType = PlanType.REVIEW,
      assessmentType = AssessmentType.SAN_SP,
      userDetails = OasysUserDetails(id = "user-id", name = "User Name"),
    )

    @Test
    fun `builds a SENTENCE_PLAN create command`() {
      val command = Create.createPlanCommand(request)

      assertThat(command.assessmentType).isEqualTo("SENTENCE_PLAN")
      assertThat(command.formVersion).isEqualTo("v1.0")
      assertThat(command.properties).isEqualTo(mapOf("PLAN_TYPE" to PropertyValue(type = "Single", value = "REVIEW")))
      assertThat(command.flags).containsExactly("SAN_BETA")
      assertThat(command.user).isEqualTo(AAPUser(id = "user-id", name = "User Name"))
      assertThat(command.identifiers).isNull()
      assertThat(command.hooks).isNull()
    }

    @Test
    fun `has no flags for an SP assessment`() {
      assertThat(Create.createPlanCommand(request.copy(assessmentType = AssessmentType.SP)).flags).isEmpty()
    }

    @Test
    fun `includes the subject identifiers`() {
      val command = Create.createPlanCommand(request.copy(subjectDetails = SubjectDetails(crn = "X123456", nomisId = "A1234BC")))

      assertThat(command.identifiers).isEqualTo(mapOf(IdentifierType.CRN to "X123456", IdentifierType.NOMIS_ID to "A1234BC"))
    }

    @Test
    fun `reset builds a properties command for the plan`() {
      val entityUuid = UUID.randomUUID()

      val command = Create.resetPlanCommand(request, entityUuid)

      assertThat(command.assessmentUuid).isEqualTo(entityUuid)
      assertThat(command.user).isEqualTo(AAPUser(id = "user-id", name = "User Name"))
      assertThat(command.hooks).isEqualTo(listOf(StartNewPeriodOfSupervision))
    }
  }

  @Nested
  inner class SanCommand {
    private val request = OasysCreateRequest(
      oasysAssessmentPk = "1001",
      planType = PlanType.INITIAL,
      assessmentType = AssessmentType.SAN_SP,
      userDetails = OasysUserDetails(id = "user-id", name = "User Name"),
      subjectDetails = SubjectDetails(crn = "X123456"),
    )

    @Test
    fun `builds a v2 STRENGTHS_AND_NEEDS create command`() {
      val command = Create.createSanCommand(request, now)

      assertThat(command.assessmentType).isEqualTo("STRENGTHS_AND_NEEDS")
      assertThat(command.formVersion).isEqualTo("v2.0")
      assertThat(command.flags).containsExactly("SAN_BETA")
      assertThat(command.user).isEqualTo(AAPUser(id = "user-id", name = "User Name"))
      assertThat(command.identifiers).isEqualTo(mapOf(IdentifierType.CRN to "X123456"))
    }

    @Test
    fun `records the created timestamp and SAN assessment type as properties`() {
      val command = Create.createSanCommand(request.copy(sanAssessmentType = SanAssessmentType.COMMUNITY), now)

      assertThat(command.properties).isEqualTo(
        mapOf(
          "OASYS_CREATED" to PropertyValue(type = "Single", value = nowTimestamp),
          "SAN_ASSESSMENT_TYPE" to PropertyValue(type = "Single", value = "COMMUNITY"),
        ),
      )
    }

    @Test
    fun `omits the SAN assessment type property when it is not supplied`() {
      assertThat(Create.createSanCommand(request, now).properties?.keys).containsExactly("OASYS_CREATED")
    }

    @Test
    fun `attaches the OASys data mapping hook built from the v2 form config`() {
      val hook = Create.createSanCommand(request, now).hooks?.single() as UpdateOasysDataMapping

      assertThat(hook.formConfig.fields).isNotEmpty()
    }

    @Test
    fun `attaches the OASys data as a PrepopulateFromOasys hook`() {
      val oasysData = mapOf("o3-4" to "2", "o8-1" to "YES")

      val hooks = Create.createSanCommand(request.copy(sanAssessmentType = SanAssessmentType.COMMUNITY, oasysData = oasysData), now).hooks

      assertThat(hooks?.first()).isEqualTo(PrepopulateFromOasys(oasysData))
      assertThat(hooks?.last()).isInstanceOf(UpdateOasysDataMapping::class.java)
    }

    @Test
    fun `does not pre-populate a custody SAN from OASys`() {
      val hooks = Create.createSanCommand(request.copy(sanAssessmentType = SanAssessmentType.CUSTODY, oasysData = mapOf("o3-4" to "2")), now).hooks

      assertThat(hooks).noneMatch { it is PrepopulateFromOasys }
    }

    @Test
    fun `does not pre-populate when there is no OASys data`() {
      assertThat(Create.createSanCommand(request.copy(oasysData = emptyMap()), now).hooks).noneMatch { it is PrepopulateFromOasys }
    }
  }
}

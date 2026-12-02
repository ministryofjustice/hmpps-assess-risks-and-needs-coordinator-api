package uk.gov.justice.digital.hmpps.arnscoordinatorapi.e2e.entity

import org.springframework.http.MediaType
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.test.web.reactive.server.expectBody
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.VersionsResponse
import uk.gov.justice.hmpps.kotlin.common.ErrorResponse
import java.util.UUID

object GetEntityVersionsHelper {
  fun getEntityVersions(webTestClient: WebTestClient, assessmentUuid: UUID): VersionsResponse? {
    val getResponse = webTestClient.get().uri("/entity/versions/$assessmentUuid")
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().isOk
      .expectBody<VersionsResponse>()
      .returnResult().responseBody

    return getResponse
  }

  fun getEntityVersionsNotFound(webTestClient: WebTestClient, assessmentUuid: UUID): ErrorResponse? =
    webTestClient.get().uri("/entity/versions/$assessmentUuid")
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().isNotFound
      .expectBody<ErrorResponse>()
      .returnResult().responseBody
}

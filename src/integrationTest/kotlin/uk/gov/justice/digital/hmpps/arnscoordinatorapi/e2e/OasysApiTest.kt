package uk.gov.justice.digital.hmpps.arnscoordinatorapi.e2e

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.reactive.server.expectBody
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.e2e.oasys.CreateOasysHelper.createOasys
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.random.Random

@Tag("dev")
@Tag("test")
@DisplayName("Oasys API Tests")
class OasysApiTest : IntegrationTestBase() {

  @Test
  fun `create oasys association`() {
    val oasysPk = Random.nextInt(0, 1_000_000_000).toString()
    val crn = Random.nextInt(0, 100000).toString().padStart(5, '0')

    val createOasysResponse = createOasys(webTestClient, crn, oasysPk)

    val sanVersion = createOasysResponse
      ?.sanAssessmentVersion!!
      .run(Instant::ofEpochMilli)
      .atZone(ZoneId.systemDefault())
      .toLocalDateTime()

    assertThat(sanVersion).isCloseTo(LocalDateTime.now(), within(5, ChronoUnit.SECONDS))
  }

  @Test
  fun `modsec not acceptable`() {
      val errorResponse = webTestClient.post().uri("?q=<script>>alert(1)</script>")
        .accept(MediaType.APPLICATION_JSON)
        .exchange()
        .expectStatus().isEqualTo(406)
        .expectBody<String>()
        .returnResult().responseBody

      assertThat(errorResponse).contains("Not Acceptable")
  }
}

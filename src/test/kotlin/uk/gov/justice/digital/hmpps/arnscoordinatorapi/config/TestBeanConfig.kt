package uk.gov.justice.digital.hmpps.arnscoordinatorapi.config

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integration.AAPTestClient
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integration.RandomOasysPk
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.AAPApi

@TestConfiguration
class TestBeanConfig {
  @Bean
  fun randomOasysPk() = RandomOasysPk()

  @Bean
  fun aapTestClient(aapApi: AAPApi) = AAPTestClient(aapApi)
}

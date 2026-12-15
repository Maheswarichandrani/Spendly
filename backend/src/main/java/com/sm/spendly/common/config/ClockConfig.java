package com.sm.spendly.common.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * "Now" as a bean. Code that needs the current date asks the injected Clock instead of calling
 * LocalDate.now() directly, so a test can hand it a fixed Clock and know exactly which day
 * "this month" is. Always UTC here; the user's zone is applied where it matters.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

}

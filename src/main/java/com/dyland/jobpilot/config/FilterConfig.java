package com.dyland.jobpilot.config;

import com.dyland.jobpilot.filter.RuleFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

@Configuration
public class FilterConfig {

    @Bean
    public RuleFilter ruleFilter(JobPilotProperties properties) {
        return RuleFilter.fromFile(Path.of(properties.rulesFile()));
    }
}

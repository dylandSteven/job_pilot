package com.dyland.jobpilot.config;

import com.dyland.jobpilot.filter.FilterRulesLoader;
import com.dyland.jobpilot.filter.RuleFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

@Configuration
public class FilterConfig {

    @Bean
    public RuleFilter ruleFilter(JobPilotProperties properties) {
        return new RuleFilter(FilterRulesLoader.load(Path.of(properties.rulesFile())));
    }
}

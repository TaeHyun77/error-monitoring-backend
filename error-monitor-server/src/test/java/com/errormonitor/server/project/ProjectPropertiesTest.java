package com.errormonitor.server.project;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class ProjectPropertiesTest {

    // 프로젝트 정보의 원본이 설정 파일뿐이라, 실제 application.yml이 목록으로 바인딩되는지 확인한다
    @Test
    void application_yml의_프로젝트_목록을_읽는다() throws IOException {
        var sources = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));
        ProjectProperties properties = new Binder(ConfigurationPropertySources.from(sources))
                .bind("monitor", ProjectProperties.class)
                .get();

        assertThat(properties.getProjects())
                .extracting(MonitoredProject::getId, MonitoredProject::getGithubRepo, MonitoredProject::getAppPackage)
                .containsExactly(tuple("ecommerce", "TaeHyun77/ecommerce-msa-backend", "com.park.ecommerce"));
        assertThat(properties.find("ecommerce")).isPresent();
        assertThat(properties.find("ticketing")).isEmpty();
    }
}
